package nl.tippie.phpserver.core.logs

import java.io.File
import java.io.RandomAccessFile

enum class Severity { DEBUG, INFO, WARNING, ERROR }

data class LogLine(val number: Long, val text: String, val severity: Severity)

/** Efficient log helpers: everything reads from the end of the file, never the whole file. */
object LogFiles {
    private val errorRx = Regex("""\b(error|emerg|crit|alert|fatal|failed|exception)\b|\[(error|emerg|crit|alert)]|PHP (Fatal|Parse) error""", RegexOption.IGNORE_CASE)
    private val warnRx = Regex("""\b(warn|warning|notice|deprecated)\b|\[(warn|notice)]""", RegexOption.IGNORE_CASE)
    private val debugRx = Regex("""\b(debug|trace)\b|\[debug]""", RegexOption.IGNORE_CASE)

    fun classify(line: String): Severity = when {
        errorRx.containsMatchIn(line) -> Severity.ERROR
        warnRx.containsMatchIn(line) -> Severity.WARNING
        debugRx.containsMatchIn(line) -> Severity.DEBUG
        else -> Severity.INFO
    }

    /** Last [maxBytes] of a file, decoded; the first partial line is dropped. */
    fun tailBytes(file: File, maxBytes: Long): String {
        if (!file.exists()) return ""
        RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            val start = (len - maxBytes).coerceAtLeast(0)
            raf.seek(start)
            val buf = ByteArray((len - start).toInt())
            raf.readFully(buf)
            val text = String(buf, Charsets.UTF_8)
            return if (start > 0) text.substringAfter('\n') else text
        }
    }

    fun tail(file: File, lines: Int): String =
        tailBytes(file, 16 * 1024).lines().filter { it.isNotBlank() }.takeLast(lines).joinToString("\n")

    /** Content appended after byte [offset] (used to show only the current start attempt). */
    fun readFrom(file: File, offset: Long, maxBytes: Int = 16 * 1024): String {
        if (!file.exists() || file.length() <= offset) return ""
        RandomAccessFile(file, "r").use { raf ->
            val start = maxOf(offset, raf.length() - maxBytes)
            raf.seek(start)
            val buf = ByteArray((raf.length() - start).toInt())
            raf.readFully(buf)
            return String(buf, Charsets.UTF_8)
        }
    }

    fun firstErrorLine(output: String): String? =
        output.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && classify(it) == Severity.ERROR }
            ?: output.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() }

    /** Rotation happens before a server starts, while no process holds the file open. */
    fun rotateIfLarge(files: List<File>, maxBytes: Long) {
        for (f in files) {
            if (f.exists() && f.length() > maxBytes) {
                val old = File(f.path + ".1")
                old.delete()
                f.renameTo(old)
            }
        }
    }

    /** Truncates in place; servers open logs with O_APPEND so they keep writing correctly. */
    fun clear(file: File) {
        if (file.exists()) RandomAccessFile(file, "rw").use { it.setLength(0) }
        File(file.path + ".1").delete()
    }
}
