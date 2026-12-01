package nl.tippie.phpserver.core.config

import nl.tippie.phpserver.core.logs.AppLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * All configuration writes go through here. Rule: an existing file is never
 * overwritten without first copying it to the backup directory. Writes are
 * atomic (temp file + rename) so a crash cannot leave a half-written config.
 */
class ConfigFileManager(
    private val configRoot: File,
    private val backupRoot: File,
    private val log: AppLog,
    private val keepBackups: Int = 20,
) {
    private val stampFormat = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US)

    fun read(file: File): String = if (file.exists()) file.readText() else ""

    /** Writes [content]; backs up the previous version if it differs. Returns false when unchanged. */
    @Synchronized
    fun write(file: File, content: String): Boolean {
        if (file.exists()) {
            if (file.readText() == content) return false
            backup(file)
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, ".${file.name}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(file)) {
            tmp.delete()
            error("Could not replace ${file.name}")
        }
        return true
    }

    /** Creates [file] with [content] only if it does not exist yet (user-owned files). */
    fun ensure(file: File, content: String) {
        if (!file.exists()) write(file, content)
    }

    fun backup(file: File): File {
        val dir = backupDirFor(file).apply { mkdirs() }
        val target = File(dir, "${file.name}.${stampFormat.format(Date())}.bak")
        file.copyTo(target, overwrite = true)
        prune(file)
        log.i("config", "Backed up ${relative(file)} -> ${target.name}")
        return target
    }

    fun backups(file: File): List<File> =
        backupDirFor(file).listFiles { f -> f.name.startsWith(file.name + ".") && f.name.endsWith(".bak") }
            ?.sortedByDescending { it.name } ?: emptyList()

    /** Restores [backup] over [file] (the current version is itself backed up first). */
    fun restore(file: File, backup: File) {
        require(backup.parentFile?.canonicalFile == backupDirFor(file).canonicalFile) { "Not a backup of ${file.name}" }
        write(file, backup.readText())
        log.i("config", "Restored ${relative(file)} from ${backup.name}")
    }

    private fun prune(file: File) {
        backups(file).drop(keepBackups).forEach { it.delete() }
    }

    private fun backupDirFor(file: File): File {
        val rel = file.parentFile?.let { relative(it) } ?: ""
        return File(backupRoot, rel.ifEmpty { "_root" })
    }

    private fun relative(f: File): String =
        f.absoluteFile.relativeToOrNull(configRoot.absoluteFile)?.path ?: f.name
}
