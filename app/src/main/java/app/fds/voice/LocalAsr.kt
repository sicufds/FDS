package app.fds.voice

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** 离线中文语音识别（SenseVoice，跑在手机上，录音不上传）。模型第一次用时单独下载，不在安装包里。 */
object LocalAsr {
    private const val REPO = "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17"
    private const val MODEL = "model.int8.onnx"
    private const val TOKENS = "tokens.txt"
    private val HOSTS = listOf("https://huggingface.co/", "https://hf-mirror.com/")

    private fun dir(c: Context): File = File(c.filesDir, "asr").apply { mkdirs() }

    /** 已移除：永远返回 false，顺手删掉以前下载的模型（几百 MB）。 */
    fun isReady(c: Context): Boolean { try { val d = dir(c); if (d.exists()) d.deleteRecursively() } catch (e: Throwable) { }; return false }

    fun delete(c: Context) {
        release()
        dir(c).listFiles()?.forEach { it.delete() }
    }

    private fun urlOf(host: String, name: String) = host + REPO + "/resolve/main/" + name

    /** 下载前先问一下总大小（字节），问不到返回 0。 */
    fun totalSize(): Long {
        for (h in HOSTS) {
            try {
                val conn = URL(urlOf(h, MODEL)).openConnection() as HttpURLConnection
                try {
                    conn.requestMethod = "HEAD"
                    conn.connectTimeout = 10_000
                    conn.readTimeout = 10_000
                    conn.instanceFollowRedirects = true
                    if (conn.responseCode == 200 && conn.contentLengthLong > 0) return conn.contentLengthLong
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                // 换下一个地址
            }
        }
        return 0L
    }

    /** 下载（可断点续传，直连失败换镜像）。成功返回 null，失败返回原因。onProgress 参数是已下载字节。 */
    fun download(c: Context, onProgress: (Long) -> Unit): String? {
        if (true) return "离线语音识别已移除，请用输入法的语音输入"
        var doneBefore = 0L
        for (name in listOf(TOKENS, MODEL)) {
            val target = File(dir(c), name)
            if (target.length() > 0) { doneBefore += target.length(); continue }
            val part = File(target.path + ".part")
            var ok = false
            for (attempt in 0 until 12) {
                val host = HOSTS[(attempt / 2) % HOSTS.size]
                try {
                    val have = if (part.exists()) part.length() else 0L
                    val conn = URL(urlOf(host, name)).openConnection() as HttpURLConnection
                    try {
                        conn.connectTimeout = 15_000
                        conn.readTimeout = 30_000
                        conn.instanceFollowRedirects = true
                        conn.setRequestProperty("User-Agent", "FDS-Android")
                        if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
                        val code = conn.responseCode
                        if (code == 416 && have > 0) { part.renameTo(target); ok = true; break }
                        if (code != 200 && code != 206) throw IOException("服务器返回 $code")
                        val append = code == 206
                        var got = if (append) have else 0L
                        conn.inputStream.use { ins ->
                            FileOutputStream(part, append).use { out ->
                                val buf = ByteArray(64 * 1024)
                                var last = 0L
                                while (true) {
                                    val n = ins.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    got += n
                                    val now = System.currentTimeMillis()
                                    if (now - last > 500) { last = now; onProgress(doneBefore + got) }
                                }
                            }
                        }
                        part.renameTo(target)
                        ok = true
                        break
                    } finally {
                        conn.disconnect()
                    }
                } catch (e: Exception) {
                    try { Thread.sleep(1500) } catch (t: InterruptedException) { return "已取消" }
                }
            }
            if (!ok) return "下载失败，网络不稳或下载地址打不开，稍后再点一次会接着下"
            doneBefore += target.length()
        }
        return null
    }

    // 1.9.191：离线语音识别（sherpa-onnx，装好后约 31MB）已移除——输入法都自带语音输入。
    // 悬浮球语音改走系统语音识别。
    fun release() {}
    fun transcribe(c: Context, pcm: FloatArray): String = throw IllegalStateException("离线语音识别已移除，请用输入法的语音输入")

    @Suppress("MissingPermission")
    fun record(seconds: Int, shouldStop: () -> Boolean = { false }): FloatArray? {
        val rate = 16000
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return null
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
        } catch (e: Exception) { return null }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return null }
        val out = FloatArray(rate * seconds)
        var n = 0
        val buf = ShortArray(minBuf)
        try {
            rec.startRecording()
            while (n < out.size && !shouldStop()) {
                val r = rec.read(buf, 0, minOf(buf.size, out.size - n))
                if (r <= 0) break
                for (i in 0 until r) out[n + i] = buf[i] / 32768f
                n += r
            }
        } finally {
            try { rec.stop() } catch (e: Exception) { /* ignore */ }
            rec.release()
        }
        return out.copyOf(n)
    }

    /**
     * 带“说完自动停”的录音：先量一下环境底噪，开口后安静约 1.2 秒就结束；6 秒内一直没开口返回空数组。
     * 返回 null = 录音失败。
     */
    @Suppress("MissingPermission")
    fun recordUntilSilence(maxSeconds: Int, shouldStop: () -> Boolean): FloatArray? {
        val rate = 16000
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return null
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
        } catch (e: Exception) { return null }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return null }
        val out = FloatArray(rate * maxSeconds)
        var n = 0
        val buf = ShortArray(rate / 10) // 0.1 秒一块
        var noise = 0.0
        var blocks = 0
        var spoke = false
        var quiet = 0
        try {
            rec.startRecording()
            while (n + buf.size <= out.size && !shouldStop()) {
                val r = rec.read(buf, 0, buf.size)
                if (r <= 0) break
                var sum = 0.0
                for (i in 0 until r) { val v = buf[i] / 32768f; out[n + i] = v; sum += v * v }
                n += r
                val level = Math.sqrt(sum / r)
                blocks++
                if (blocks <= 3) { noise = maxOf(noise, level); continue } // 前 0.3 秒当底噪
                val thr = maxOf(0.015, noise * 3)
                if (level > thr) { spoke = true; quiet = 0 } else if (spoke) quiet++
                if (spoke && quiet >= 12) break
                if (!spoke && blocks > 60) return FloatArray(0)
            }
        } finally {
            try { rec.stop() } catch (e: Exception) { /* ignore */ }
            rec.release()
        }
        return if (spoke) out.copyOf(n) else FloatArray(0)
    }
}
