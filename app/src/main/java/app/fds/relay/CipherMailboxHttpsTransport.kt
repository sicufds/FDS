package app.fds.relay

import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Experimental outer HTTPS transport; inner mTLS remains the identity/data boundary. */
internal class CipherMailboxHttpsTransport(
    private val endpoint: HttpUrl,
    private val roleToken: String
) : CipherMailboxTransport {
    private val closed = AtomicBoolean(false)
    private val active = AtomicReference<Call?>(null)
    private val client = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(5, TimeUnit.SECONDS)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .writeTimeout(3, TimeUnit.SECONDS)
        .build()

    init {
        require(endpoint.isHttps && endpoint.username.isEmpty() && endpoint.password.isEmpty() &&
            endpoint.query == null && endpoint.fragment == null &&
            endpoint.encodedPath.matches(Regex("/cipher-v1/[a-f0-9]{64}")))
        require(roleToken.matches(Regex("[A-Za-z0-9_-]{43,128}")))
    }

    override fun exchange(request: ByteArray): ByteArray? {
        if (closed.get() || request.size !in 1..CipherMailboxWire.MAX_ENVELOPE) return null
        val call = client.newCall(Request.Builder().url(endpoint)
            .header("Authorization", "Bearer $roleToken")
            .header("Accept-Encoding", "identity")
            .post(request.copyOf().toRequestBody(TYPE)).build())
        if (!active.compareAndSet(null, call)) return null
        try {
            if (closed.get()) { call.cancel(); return null }
            call.execute().use { response ->
                if (closed.get() || response.code != 200 ||
                    response.header("Content-Type") != "application/octet-stream" ||
                    response.header("Content-Encoding")?.let { it != "identity" } == true)
                    return null
                val body = response.body ?: return null
                val length = body.contentLength()
                if (length == 0L || length > CipherMailboxWire.MAX_ENVELOPE) return null
                val buffer = ByteArray(CipherMailboxWire.MAX_ENVELOPE + 1)
                var used = 0
                body.byteStream().use { stream ->
                    while (used < buffer.size) {
                        if (closed.get()) return null
                        val n = stream.read(buffer, used, minOf(8192, buffer.size - used))
                        if (n < 0) return if (!closed.get() && used > 0 &&
                            (length < 0 || length == used.toLong())) buffer.copyOf(used) else null
                        if (n == 0) return null
                        used += n
                    }
                }
                return null
            }
        } catch (_: Exception) { return null }
        finally { active.compareAndSet(call, null) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        active.get()?.cancel()
        client.connectionPool.evictAll()
    }

    companion object {
        private val TYPE = "application/octet-stream".toMediaType()
    }
}
