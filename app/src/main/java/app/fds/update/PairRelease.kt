package app.fds.update

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey

/**
 * Security boundary for the existing Updater, not a second updater.
 * Strict ASCII signed bytes; no JSON ambiguity, remote-selected trust root,
 * arbitrary package/URL, or implicit fallback to the legacy installer.
 */
internal object PairRelease {
    const val HOST = "app.fds.android"
    const val WORKER = "app.fds.android.pythonworker.prod"
    const val PROTOCOL = 2
    private const val BASE = "https://github.com/sicufds/fds-releases/releases/download/"
    private val HEX = Regex("[0-9a-f]{64}")
    private val DEC = Regex("[1-9][0-9]{0,18}")
    private const val MIB = 1024L * 1024

    enum class Channel(val wire: String) { STABLE("stable"), PREVIEW("preview") }
    class Artifact internal constructor(val packageName: String, val versionCode: Long,
        val bytes: Long, val sha256: String, val url: String)
    class Manifest internal constructor(val channel: Channel, val sequence: Long,
        val digest: String, val host: Artifact, val worker: Artifact)

    /** Persist only after actual verified installation; separate floor per channel.
     * Same sequence is repair-only with identical signed bytes.
     * Floors are progress/rollback protection, never user installation consent.
     */
    class Floor(val sequence: Long, val digest: String,
        val hostVersion: Long, val workerVersion: Long)

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    fun verify(payload: ByteArray, signature: ByteArray, certificateDer: ByteArray,
        trustedPin: String, channel: Channel): Manifest? = try {
        require(HEX.matches(trustedPin))
        require(payload.size in 1..4096 && signature.size in 1..1024 &&
            certificateDer.size in 1..8192)
        // Freeze all caller-owned arrays before inspecting or authenticating them.
        val body = payload.copyOf()
        val sig = signature.copyOf()
        val der = certificateDer.copyOf()
        require(digest(der) == trustedPin)
        val input = ByteArrayInputStream(der)
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(input) as X509Certificate
        require(input.available() == 0 && cert.encoded.contentEquals(der))
        val key = cert.publicKey
        val algorithm = when (key) {
            is RSAPublicKey -> { require(key.modulus.bitLength() >= 2048); "SHA256withRSA" }
            is ECPublicKey -> { require(key.params.curve.field.fieldSize >= 256); "SHA256withECDSA" }
            else -> error("unsupported update signing key")
        }
        require(Signature.getInstance(algorithm).run {
            initVerify(key)
            update(body)
            verify(sig)
        })
        parse(body, channel)
    } catch (_: Exception) { null }

    private fun parse(body: ByteArray, expected: Channel): Manifest {
        require(body.all { it.toInt() == 10 || it.toInt() in 32..126 })
        val lines = body.toString(Charsets.US_ASCII).split('\n')
        // One canonical grammar; fixed order, no duplicate/extra fields or CRLF.
        require(lines.size == 13 && lines.last().isEmpty() && lines[0] == "FDS-PAIR-1")
        fun field(i: Int, key: String): String {
            val prefix = "$key="
            require(lines[i].startsWith(prefix))
            return lines[i].substring(prefix.length)
        }
        fun number(i: Int, key: String, max: Long): Long {
            val s = field(i, key)
            require(DEC.matches(s))
            return s.toLong().also { require(it in 1..max) }
        }
        require(field(1, "channel") == expected.wire)
        val sequence = number(2, "sequence", Long.MAX_VALUE)
        require(field(3, "protocol") == PROTOCOL.toString())
        require(field(4, "abi") == "arm64-v8a")
        require(field(5, "minSdk") == "29")
        val tag = "pair-${expected.wire}-$sequence"
        fun artifact(pkg: String, file: String, versionIndex: Int, prefix: String,
            maxSize: Long): Artifact {
            val version = number(versionIndex, "${prefix}Version", 2_100_000_000L)
            val bytes = number(versionIndex + 1, "${prefix}Bytes", maxSize)
            val hash = field(versionIndex + 2, "${prefix}Sha256")
            require(HEX.matches(hash))
            return Artifact(pkg, version, bytes, hash, "$BASE$tag/$file")
        }
        val host = artifact(HOST, "FDS.apk", 6, "host", 512 * MIB)
        val worker = artifact(WORKER, "FDS-PythonWorker.apk", 9, "worker", 128 * MIB)
        return Manifest(expected, sequence, digest(body), host, worker)
    }

    /** Must be called again before installation, with actual installed versions.
     * A missing worker is version 0. Persisted floors survive a missing package.
     * Never install older host/worker versions or a conflicting same sequence.
     */
    fun allowed(m: Manifest, floor: Floor?, installedHost: Long, installedWorker: Long,
        minimumSequence: Long, highestHostVersion: Long, highestWorkerVersion: Long): Boolean {
        if (minimumSequence <= 0 || installedHost < 0 || installedWorker < 0 ||
            highestHostVersion < 0 || highestWorkerVersion < 0 ||
            m.sequence < minimumSequence ||
            m.host.versionCode < maxOf(installedHost, highestHostVersion) ||
            m.worker.versionCode < maxOf(installedWorker, highestWorkerVersion)) return false
        if (floor == null) return true
        if (floor.sequence <= 0 || !HEX.matches(floor.digest) ||
            floor.hostVersion <= 0 || floor.workerVersion <= 0) return false
        return m.sequence >= floor.sequence &&
            (m.sequence != floor.sequence || m.digest == floor.digest) &&
            m.host.versionCode >= floor.hostVersion &&
            m.worker.versionCode >= floor.workerVersion
    }

    /**
     * Copy the exact verified stream into an UNCOMMITTED installer session.
     * Any exception means abandon the whole session, not commit or retry.
     * Output can contain unverified bytes until this returns normally.
     * Caller closes streams, fsyncs session, rechecks identity/versions and consent.
     */
    fun copyVerified(artifact: Artifact, input: InputStream, output: OutputStream) {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var remaining = artifact.bytes
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(remaining, buf.size.toLong()).toInt())
            if (n <= 0) throw SecurityException("Incomplete update package")
            md.update(buf, 0, n)
            output.write(buf, 0, n)
            remaining -= n
        }
        if (input.read() != -1) throw SecurityException("Oversized update package")
        val actual = md.digest().joinToString("") { "%02x".format(it) }
        if (actual != artifact.sha256) throw SecurityException("Update digest mismatch")
    }
}
