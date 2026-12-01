package nl.tippie.phpserver.core.logs

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import nl.tippie.phpserver.core.AppPaths
import nl.tippie.phpserver.core.server.ServiceId
import java.io.File
import java.io.RandomAccessFile

data class LogSource(val id: String, val label: String, val service: ServiceId?, val file: File)

class LogRepository(private val paths: AppPaths) {

    fun sources(): List<LogSource> =
        ServiceId.entries.flatMap { s ->
            s.logFiles.map { name ->
                val kind = when {
                    "access" in name -> "access"
                    "error" in name && s != ServiceId.PHP_FPM -> "error"
                    name == "php-error.log" -> "PHP errors"
                    else -> "log"
                }
                LogSource(name, "${s.displayName} · $kind", s, paths.logFile(name))
            }
        } + LogSource(APP_LOG, "Application", null, paths.logFile(APP_LOG))

    fun source(id: String): LogSource? = sources().firstOrNull { it.id == id }

    suspend fun read(source: LogSource, maxBytes: Long = 256 * 1024): List<LogLine> = withContext(Dispatchers.IO) {
        toLines(LogFiles.tailBytes(source.file, maxBytes), 0)
    }

    /**
     * Emits the initial tail, then newly appended lines. Polls the file length
     * once per second only while collected, so an unobserved log costs nothing.
     */
    fun follow(source: LogSource, initialBytes: Long = 256 * 1024): Flow<List<LogLine>> = flow {
        var lineNo = 0L
        val first = toLines(LogFiles.tailBytes(source.file, initialBytes), lineNo)
        lineNo += first.size
        emit(first)
        var offset = source.file.length()
        while (true) {
            delay(1000)
            val len = source.file.length()
            if (len < offset) offset = 0 // truncated or rotated
            if (len > offset) {
                val chunk = RandomAccessFile(source.file, "r").use { raf ->
                    raf.seek(offset)
                    val buf = ByteArray((len - offset).coerceAtMost(512 * 1024).toInt())
                    raf.readFully(buf)
                    String(buf, Charsets.UTF_8)
                }
                // Only consume complete lines; keep a partial trailing line for the next poll.
                val complete = chunk.substringBeforeLast('\n', "")
                if (complete.isNotEmpty()) {
                    offset += complete.toByteArray(Charsets.UTF_8).size + 1
                    val lines = toLines(complete, lineNo)
                    lineNo += lines.size
                    emit(lines)
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    suspend fun clear(source: LogSource) = withContext(Dispatchers.IO) { LogFiles.clear(source.file) }

    private fun toLines(text: String, startNo: Long): List<LogLine> =
        text.lineSequence().filter { it.isNotBlank() }.mapIndexed { i, l ->
            LogLine(startNo + i, redact(l), LogFiles.classify(l))
        }.toList()

    companion object {
        const val APP_LOG = "app.log"
        private val secretRx = Regex("""(?i)(password|passwd|pwd)(\s*[=:]\s*|\s+)(\S+)""")

        /** Defence in depth: never display anything that looks like a credential. */
        fun redact(line: String): String = secretRx.replace(line) { m -> "${m.groupValues[1]}${m.groupValues[2]}••••••" }
    }
}
