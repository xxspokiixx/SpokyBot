package com.openmausbot.test

import android.content.Context
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.Signature
import java.util.zip.CRC32
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** Minimal ADB wire client: CNXN / AUTH / OPEN "shell". Uses our own key from the APK, no desktop adb. */
class AdbClient(private val context: Context) {
    private val keyStore: KeyStore by lazy {
        KeyStore.getInstance("PKCS12").apply {
            context.assets.open("omb/adb-host.p12").use { load(it, "spokybot".toCharArray()) }
        }
    }
    private val privateKey by lazy { keyStore.getKey("spoky", "spokybot".toCharArray()) as java.security.PrivateKey }
    private val certificate by lazy { keyStore.getCertificate("spoky") }

    private data class Packet(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

    /** Runs one shell command and returns its output. TLS trust is all: the device authorizes OUR key, not vice versa. */
    fun shell(host: String, port: Int, command: String, timeoutMs: Int = 20_000, tls: Boolean = true): String {
        if (!tls) return plainShell(host, port, command, timeoutMs)
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, "spokybot".toCharArray())
        }
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, arrayOf<TrustManager>(trustAll), null) }
        val socket = ssl.socketFactory.createSocket() as SSLSocket
        socket.enabledProtocols = arrayOf("TLSv1.3")
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        socket.startHandshake()
        socket.soTimeout = timeoutMs
        return socket.use { peer -> talk(peer.inputStream, peer.outputStream, command, timeoutMs) }
    }

    private fun plainShell(host: String, port: Int, command: String, timeoutMs: Int): String {
        val socket = java.net.Socket()
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        socket.soTimeout = timeoutMs
        return socket.use { peer -> talk(peer.inputStream, peer.outputStream, command, timeoutMs) }
    }

    private fun talk(input: InputStream, out: OutputStream, command: String, timeoutMs: Int): String {
        return run {
            write(out, CNXN, VERSION, MAX_DATA, "host::features=cmd,stat_v2,ls_v2\u0000".toByteArray())
            var connected = false
            var challenges = 0
            while (true) {
                val packet = read(input) ?: break
                if (packet.command == AUTH && packet.arg0 == 1) {
                    challenges++
                    if (challenges > 2) {
                        write(out, AUTH, 3, 0, publicKeyBlob())
                    } else {
                        write(out, AUTH, 2, 0, signToken(packet.payload))
                    }
                } else if (packet.command == CNXN) {
                    connected = true
                    break
                }
            }
            if (!connected) throw IllegalStateException("ADB authentication was rejected or timed out")
            write(out, OPEN, 1, 0, ("shell:" + command + "\u0000").toByteArray())
            var remoteId = 0
            while (true) {
                val packet = read(input) ?: break
                if (packet.command == OKAY) { remoteId = packet.arg1; break }
                if (packet.command == CLSE) throw IllegalStateException("ADB refused the shell service")
            }
            if (remoteId == 0) throw IllegalStateException("ADB opened no shell stream")
            val text = StringBuilder()
            try {
                while (true) {
                    val packet = read(input) ?: break
                    when (packet.command) {
                        OKAY -> Unit
                        WRTE -> {
                            text.append(String(packet.payload))
                            write(out, OKAY, packet.arg0, packet.arg1, ByteArray(0))
                        }
                        CLSE -> break
                    }
                }
            } catch (_: java.net.SocketTimeoutException) {
                // The shell never closes after a background command; the idle timeout is the stop signal.
            }
            text.toString()
        }
    }

    /** adbd treats the 20-byte token as an already-computed SHA-1 digest: DigestInfo + token, raw RSA. */
    private fun signToken(token: ByteArray): ByteArray {
        val prefix = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)
        val body = prefix + token
        val n = (certificate.publicKey as java.security.interfaces.RSAPublicKey).modulus
        val d = (privateKey as java.security.interfaces.RSAPrivateKey).privateExponent
        val size = (n.bitLength() + 7) / 8
        val em = byteArrayOf(0, 1) + ByteArray(size - body.size - 3) { 0xff.toByte() } + byteArrayOf(0) + body
        val raw = java.math.BigInteger(1, em).modPow(d, n).toByteArray()
        return when {
            raw.size > size -> raw.copyOfRange(raw.size - size, raw.size)
            raw.size < size -> ByteArray(size - raw.size) + raw
            else -> raw
        }
    }

    /** adbd wants the old mincrypt struct, not an SPKI: len, -n^-1 mod 2^32, n[], rr[], exponent. */
    fun publicKeyPem(): String {
        val n = (certificate.publicKey as java.security.interfaces.RSAPublicKey).modulus
        val words = (n.bitLength() + 31) / 32
        val two32 = java.math.BigInteger.ONE.shiftLeft(32)
        val n0inv = two32.subtract(n.modInverse(two32)).mod(two32).toInt()
        val r = java.math.BigInteger.ONE.shiftLeft(32 * words)
        val rr = r.multiply(r).mod(n)
        val buffer = ByteBuffer.allocate(8 + words * 8 + 4).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(words).putInt(n0inv)
        val mask = java.math.BigInteger.valueOf(0xffffffffL)
        for (i in 0 until words) buffer.putInt(n.shiftRight(32 * i).and(mask).toInt())
        for (i in 0 until words) buffer.putInt(rr.shiftRight(32 * i).and(mask).toInt())
        buffer.putInt(65537)
        return android.util.Base64.encodeToString(buffer.array(), android.util.Base64.NO_WRAP)
    }

    private fun publicKeyBlob(): ByteArray = (publicKeyPem() + "\u0000").toByteArray()

    private fun write(out: OutputStream, command: Int, arg0: Int, arg1: Int, payload: ByteArray) {
        val crc = CRC32().apply { update(payload) }.value.toInt()
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command).putInt(arg0).putInt(arg1).putInt(payload.size).putInt(crc)
            .putInt(command xor 0xffffffff.toInt()).array()
        out.write(header)
        out.write(payload)
        out.flush()
    }

    private fun read(input: InputStream): Packet? {
        val header = ByteArray(24)
        var offset = 0
        while (offset < 24) {
            val read = input.read(header, offset, 24 - offset)
            if (read < 0) return null
            offset += read
        }
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = buffer.int; val arg0 = buffer.int; val arg1 = buffer.int
        val length = buffer.int; val crc = buffer.int; val magic = buffer.int
        if (command xor 0xffffffff.toInt() != magic || length !in 0..MAX_DATA) return null
        val payload = ByteArray(length)
        offset = 0
        while (offset < length) {
            val read = input.read(payload, offset, length - offset)
            if (read < 0) return null
            offset += read
        }
        // adb has not checked the legacy data_crc32 field in years; its value is not a standard zlib CRC.
        return Packet(command, arg0, arg1, payload)
    }

    companion object {
        private const val CNXN = 0x4e584e43
        private const val AUTH = 0x48545541
        private const val OPEN = 0x4e45504f
        private const val OKAY = 0x59414b4f
        private const val WRTE = 0x45545257
        private const val CLSE = 0x45534c43
        private const val VERSION = 0x01000001
        private const val MAX_DATA = 256 * 1024
    }
}
