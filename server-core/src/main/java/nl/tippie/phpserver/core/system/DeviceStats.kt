package nl.tippie.phpserver.core.system

import android.app.ActivityManager
import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import nl.tippie.phpserver.core.process.ProcFs
import java.io.File

data class StorageStats(val label: String, val path: String, val totalBytes: Long, val freeBytes: Long) {
    val usedBytes: Long get() = totalBytes - freeBytes
}

data class DeviceStats(
    val memTotal: Long,
    val memAvailable: Long,
    val lowMemory: Boolean,
    /** Device-wide CPU % or null: /proc/stat is not readable by apps on Android 8+. */
    val deviceCpuPercent: Float?,
    /** CPU % (of one core) used by our server processes and their workers. */
    val serverCpuPercent: Float,
    val serverRssBytes: Long,
    val serverProcessCount: Int,
    val storage: List<StorageStats>,
)

/**
 * Samples device and server-process statistics. The flow only polls while it
 * is collected (the dashboard is visible), every [intervalMs].
 */
class DeviceStatsProvider(private val context: Context) {

    fun observe(serverPids: () -> List<Int>, storagePaths: () -> List<Pair<String, String>>, intervalMs: Long = 3000): Flow<DeviceStats> = flow {
        var lastTicks: Long? = null
        var lastTime = 0L
        var lastProcStat: Pair<Long, Long>? = null
        while (true) {
            val pids = serverPids().flatMap { listOf(it) + ProcFs.descendants(it) }.distinct()
            val ticks = pids.sumOf { ProcFs.cpuTicks(it) ?: 0L }
            val now = System.nanoTime()
            val serverCpu = lastTicks?.let { prev ->
                val dtSec = (now - lastTime) / 1e9
                if (dtSec <= 0) 0f else (((ticks - prev).coerceAtLeast(0) / ProcFs.ticksPerSecond.toDouble()) / dtSec * 100).toFloat()
            } ?: 0f
            lastTicks = ticks; lastTime = now

            val procStat = readProcStat()
            val deviceCpu = if (procStat != null && lastProcStat != null) {
                val dTotal = procStat.first - lastProcStat.first
                val dIdle = procStat.second - lastProcStat.second
                if (dTotal > 0) ((dTotal - dIdle) * 100f / dTotal) else null
            } else null
            lastProcStat = procStat

            val am = context.getSystemService(ActivityManager::class.java)
            val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }

            emit(
                DeviceStats(
                    memTotal = mi.totalMem,
                    memAvailable = mi.availMem,
                    lowMemory = mi.lowMemory,
                    deviceCpuPercent = deviceCpu,
                    serverCpuPercent = serverCpu,
                    serverRssBytes = pids.sumOf { ProcFs.rssBytes(it) ?: 0L },
                    serverProcessCount = pids.size,
                    storage = storagePaths().mapNotNull { (label, path) -> storage(label, path) },
                )
            )
            delay(intervalMs)
        }
    }.flowOn(Dispatchers.IO)

    private fun storage(label: String, path: String): StorageStats? = runCatching {
        var dir = File(path)
        while (!dir.exists()) dir = dir.parentFile ?: return null
        val sf = StatFs(dir.path)
        StorageStats(label, path, sf.totalBytes, sf.availableBytes)
    }.getOrNull()

    /** (total, idle) jiffies, or null when access is denied (the normal case on Android 8+). */
    private fun readProcStat(): Pair<Long, Long>? = runCatching {
        val parts = File("/proc/stat").bufferedReader().use { it.readLine() }.trim().split(Regex("\\s+")).drop(1)
            .map { it.toLong() }
        parts.sum() to (parts[3] + parts.getOrElse(4) { 0 })
    }.getOrNull()
}
