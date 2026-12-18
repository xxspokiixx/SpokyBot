package com.openmausbot.test

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.openmausbot.test.spake2.Spake2Context
import com.openmausbot.test.spake2.Spake2Role
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** AOSP wireless-debugging pairing: TLS + SPAKE25519 + HKDF/AES-GCM over the pairing port. */
class AdbPairing(private val context: Context) {
    private data class Endpoint(val host: String, val port: Int)

    fun pair(code: String): String {
        if (!code.matches(Regex("\\d{6}"))) return "{\"error\":\"Enter the 6-digit pairing code\"}"
        val endpoint = discover() ?: return "{\"error\":\"Pairing server not found. Turn on Wireless debugging and open 'Pair device with pairing code'.\"}"
        return try {
            val keyStore = KeyStore.getInstance("PKCS12").apply {
                context.assets.open("omb/adb-host.p12").use { load(it, "spokybot".toCharArray()) }
            }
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
            socket.connect(java.net.InetSocketAddress(endpoint.host, endpoint.port), 10_000)
            socket.startHandshake()
            val conscrypt = Class.forName("com.android.org.conscrypt.Conscrypt")
            val visible = conscrypt.methods.filter { it.name == "exportKeyingMaterial" }
            val hidden = if (visible.isEmpty()) runCatching {
                val bypass = Class.forName("dalvik.system.HiddenApiBypass")
                @Suppress("UNCHECKED_CAST")
                (bypass.getMethod("getDeclaredMethods", Class::class.java).invoke(null, conscrypt) as Array<java.lang.reflect.Method>)
                    .filter { it.name == "exportKeyingMaterial" }
            }.getOrDefault(emptyList()) else emptyList()
            val candidates = visible + hidden
            val export = candidates.firstOrNull {
                it.parameterTypes.size == 4 && it.parameterTypes[0].isAssignableFrom(socket.javaClass)
            } ?: candidates.firstOrNull { it.parameterTypes.size == 4 }
            ?: throw IllegalStateException("export methods: ${candidates.joinToString { m -> m.parameterTypes.joinToString { t -> t.name } }}")
            export.isAccessible = true
            val exporter = export.invoke(null, socket, "adb-label", null, 64) as ByteArray
            val password = code.toByteArray() + exporter
            val spake = Spake2Context(Spake2Role.ALICE, "adb pair client\u0000".toByteArray(), "adb pair server\u0000".toByteArray())
            val output = socket.outputStream
            val input = socket.inputStream
            val ourMessage = spake.generateMessage(password)
            writePacket(output, 1, ourMessage)
            val (_, peerMessage) = readPacket(input)
            val shared = spake.processMessage(peerMessage)
            val aesKey = hkdf(shared)
            val peerInfo = ByteArray(8192)
            peerInfo[0] = 0 // ADB_RSA_PUB_KEY
            val publicBlob = AdbClient(context).publicKeyPem()
            val payload = publicBlob.toByteArray().copyOf(peerInfo.size - 1)
            payload.copyInto(peerInfo, 1)
            writePacket(output, 2, encrypt(aesKey, 0, peerInfo))
            val (type, encryptedPeer) = readPacket(input)
            if (type != 2) throw IllegalStateException("Unexpected pairing packet $type")
            val decrypted = decrypt(aesKey, 0, encryptedPeer)
            if (decrypted.size != 8192) throw IllegalStateException("Peer info size ${decrypted.size}")
            socket.close()
            "{\"ok\":true,\"host\":\"${endpoint.host}\",\"port\":${endpoint.port},\"peerType\":${decrypted[0]}}"
        } catch (e: Exception) {
            val detail = generateSequence<Throwable>(e) { it.cause }.map { it.toString() }.take(4).joinToString(" <- ")
            "{\"error\":${org.json.JSONObject.quote(detail)}}"
        }
    }

    private fun writePacket(output: java.io.OutputStream, type: Int, payload: ByteArray) {
        val header = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN)
            .put(1.toByte()).put(type.toByte()).putInt(payload.size).array()
        output.write(header)
        output.write(payload)
        output.flush()
    }

    private fun readPacket(input: java.io.InputStream): Pair<Int, ByteArray> {
        val header = ByteArray(6)
        var offset = 0
        while (offset < 6) {
            val read = input.read(header, offset, 6 - offset)
            if (read < 0) throw java.io.EOFException()
            offset += read
        }
        val type = header[1].toInt()
        val length = ByteBuffer.wrap(header, 2, 4).int
        val payload = ByteArray(length)
        offset = 0
        while (offset < length) {
            val read = input.read(payload, offset, length - offset)
            if (read < 0) throw java.io.EOFException()
            offset += read
        }
        return type to payload
    }

    private fun hkdf(shared: ByteArray): ByteArray {
        val extract = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        }.doFinal(shared)
        val expand = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(extract, "HmacSHA256"))
        }
        expand.update("adb pairing_auth aes-128-gcm key".toByteArray())
        expand.update(1.toByte())
        return expand.doFinal().copyOf(16)
    }

    private fun cipher(key: ByteArray, sequence: Int, mode: Int): Cipher {
        val nonce = ByteArray(12)
        ByteBuffer.wrap(nonce).order(ByteOrder.LITTLE_ENDIAN).putInt(sequence)
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        }
    }

    private fun encrypt(key: ByteArray, sequence: Int, data: ByteArray): ByteArray = cipher(key, sequence, Cipher.ENCRYPT_MODE).doFinal(data)

    private fun decrypt(key: ByteArray, sequence: Int, data: ByteArray): ByteArray = cipher(key, sequence, Cipher.DECRYPT_MODE).doFinal(data)

    private fun discover(): Endpoint? {
        val manager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
        val latch = CountDownLatch(1)
        var found: Endpoint? = null
        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) { latch.countDown() }
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) { latch.countDown() }
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onServiceLost(service: NsdServiceInfo?) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                manager.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(service: NsdServiceInfo?, errorCode: Int) { latch.countDown() }
                    override fun onServiceResolved(service: NsdServiceInfo) {
                        found = Endpoint(service.host?.hostAddress ?: return latch.countDown(), service.port)
                        latch.countDown()
                    }
                })
            }
        }
        return try {
            manager.discoverServices("_adb-tls-pairing._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
            if (latch.await(10, TimeUnit.SECONDS)) found else null
        } finally {
            runCatching { manager.stopServiceDiscovery(listener) }
        }
    }
}
