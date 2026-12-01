package nl.tippie.phpserver.core.logs

import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Application log: written to Logcat and to logs/app.log so it shows up in the
 * in-app log viewer next to the server logs. Never pass credentials to it.
 */
class AppLog(private val file: File) {
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    fun i(tag: String, msg: String) = write("INFO", tag, msg, null)
    fun w(tag: String, msg: String, t: Throwable? = null) = write("WARN", tag, msg, t)
    fun e(tag: String, msg: String, t: Throwable? = null) = write("ERROR", tag, msg, t)
    fun d(tag: String, msg: String) = write("DEBUG", tag, msg, null)

    @Synchronized
    private fun write(level: String, tag: String, msg: String, t: Throwable?) {
        when (level) {
            "ERROR" -> Log.e(TAG_PREFIX + tag, msg, t)
            "WARN" -> Log.w(TAG_PREFIX + tag, msg, t)
            "DEBUG" -> Log.d(TAG_PREFIX + tag, msg)
            else -> Log.i(TAG_PREFIX + tag, msg)
        }
        runCatching {
            file.parentFile?.mkdirs()
            if (file.length() > MAX_BYTES) file.renameTo(File(file.path + ".1"))
            val line = buildString {
                append(fmt.format(Date())).append(" [").append(level).append("] ").append(tag).append(": ").append(msg)
                if (t != null) append(" — ").append(t.javaClass.simpleName).append(": ").append(t.message)
                append('\n')
            }
            file.appendText(line)
        }
    }

    private companion object {
        const val TAG_PREFIX = "PhpServer/"
        const val MAX_BYTES = 2L * 1024 * 1024
    }
}
