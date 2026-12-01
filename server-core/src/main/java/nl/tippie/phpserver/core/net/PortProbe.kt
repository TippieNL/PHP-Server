package nl.tippie.phpserver.core.net

import android.net.LocalSocket
import android.net.LocalSocketAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.BindException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL

object PortProbe {

    /** True when nothing (in any app) is bound to [port]. Bind-test on the wildcard address. */
    suspend fun isFree(port: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            ServerSocket().use { s ->
                s.reuseAddress = true
                s.bind(InetSocketAddress(port))
            }
            true
        } catch (_: BindException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    suspend fun isListening(host: String, port: Int, timeoutMs: Int = 500): Boolean = withContext(Dispatchers.IO) {
        try {
            Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun unixSocketAccepting(path: File): Boolean = withContext(Dispatchers.IO) {
        if (!path.exists()) return@withContext false
        try {
            LocalSocket().use { it.connect(LocalSocketAddress(path.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM)) }
            true
        } catch (_: Exception) {
            false
        }
    }

    data class HttpResult(val code: Int?, val bodySnippet: String, val error: String?, val server: String?) {
        val ok: Boolean get() = code != null && code in 200..399
    }

    suspend fun httpGet(url: String, timeoutMs: Int = 3000): HttpResult = withContext(Dispatchers.IO) {
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false
            c.useCaches = false
            try {
                val code = c.responseCode
                val stream = if (code >= 400) c.errorStream else c.inputStream
                val body = stream?.use { s ->
                    val buf = ByteArray(2048)
                    var n = 0
                    while (n < buf.size) {
                        val r = s.read(buf, n, buf.size - n)
                        if (r < 0) break
                        n += r
                    }
                    String(buf, 0, n, Charsets.UTF_8)
                } ?: ""
                HttpResult(code, body, null, c.getHeaderField("Server"))
            } finally {
                c.disconnect()
            }
        } catch (e: Exception) {
            HttpResult(null, "", e.message ?: e.javaClass.simpleName, null)
        }
    }
}
