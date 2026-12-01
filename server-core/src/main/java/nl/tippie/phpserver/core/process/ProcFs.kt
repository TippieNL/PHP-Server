package nl.tippie.phpserver.core.process

import android.system.Os
import android.system.OsConstants
import java.io.File

/**
 * Minimal /proc helpers. On Android an app can only see its own UID's processes
 * (and system-wide files like /proc/stat are blocked since Android 8), which is
 * exactly the scope we need: the servers we spawned.
 */
object ProcFs {
    private val clockTicks: Long by lazy { runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }.getOrDefault(100L) }
    private val pageSize: Long by lazy { runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(4096L) }

    fun isAlive(pid: Int): Boolean = pid > 0 && File("/proc/$pid").exists() && state(pid) != 'Z'

    fun cmdline(pid: Int): String? = runCatching {
        File("/proc/$pid/cmdline").readBytes().toString(Charsets.UTF_8).replace('\u0000', ' ').trim()
    }.getOrNull()

    private fun statFields(pid: Int): List<String>? = runCatching {
        val s = File("/proc/$pid/stat").readText()
        // comm (field 2) may contain spaces; it is wrapped in parentheses.
        s.substring(s.lastIndexOf(')') + 2).split(' ')
    }.getOrNull()

    private fun state(pid: Int): Char? = statFields(pid)?.getOrNull(0)?.firstOrNull()

    fun parentPid(pid: Int): Int? = statFields(pid)?.getOrNull(1)?.toIntOrNull()

    /** utime + stime in clock ticks. */
    fun cpuTicks(pid: Int): Long? = statFields(pid)?.let { f ->
        val u = f.getOrNull(11)?.toLongOrNull() ?: return null
        val s = f.getOrNull(12)?.toLongOrNull() ?: return null
        u + s
    }

    fun rssBytes(pid: Int): Long? = runCatching {
        File("/proc/$pid/statm").readText().trim().split(' ')[1].toLong() * pageSize
    }.getOrNull()

    val ticksPerSecond: Long get() = clockTicks

    /** All descendants of [root] visible to this UID (workers forked by nginx/php-fpm/httpd). */
    fun descendants(root: Int): List<Int> {
        val parents = HashMap<Int, Int>()
        File("/proc").listFiles()?.forEach { f ->
            val pid = f.name.toIntOrNull() ?: return@forEach
            parentPid(pid)?.let { parents[pid] = it }
        }
        val out = ArrayList<Int>()
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val p = queue.removeFirst()
            parents.forEach { (child, parent) -> if (parent == p) { out += child; queue += child } }
        }
        return out
    }

    /** Real binary of [pid] (resolves /proc/<pid>/exe), or null if not ours or gone. */
    fun executablePath(pid: Int): String? = runCatching { File("/proc/$pid/exe").canonicalPath }
        .getOrNull()?.takeIf { it != "/proc/$pid/exe" }

    /**
     * True when [pid] is a live process running [executable]. Checks /proc/<pid>/exe,
     * which is reliable even for servers that rewrite their process title
     * (php-fpm: "php-fpm: master process (...)") and protects against PID reuse.
     * Falls back to the command line when exe cannot be resolved.
     */
    fun isInstanceOf(pid: Int, executable: File): Boolean {
        if (!isAlive(pid)) return false
        val target = runCatching { executable.canonicalPath }.getOrDefault(executable.absolutePath)
        if (executablePath(pid) == target) return true
        // Interpreted wrappers report the interpreter as exe; the packaged name
        // (libpx_bin__…) is unique enough to identify our own process.
        return cmdline(pid)?.contains(executable.name) == true
    }

    /** Sends [signal] to [pid] (own-UID processes only, enforced by the kernel). */
    fun signal(pid: Int, signal: Int) {
        runCatching { signalSender(pid, signal) }
    }

    /** Test seam: Robolectric stubs android.os.Process.sendSignal as a no-op. */
    internal var signalSender: (Int, Int) -> Unit = { pid, sig -> android.os.Process.sendSignal(pid, sig) }

    /** Reads a pid file written by a server; null when missing or malformed. */
    fun readPidFile(file: File): Int? = runCatching { file.readText().trim().toInt() }.getOrNull()
}
