package com.openmausbot.test

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Finds the device's own adbd over mDNS, then starts the shell helper through a minimal ADB client. */
class BackgroundDisplay(private val context: Context) {
    private data class Endpoint(val host: String, val port: Int, val tls: Boolean = false)

    fun start(width: Int = 160, height: Int = 240, dpi: Int = 80): String {
        val endpoint = Endpoint("127.0.0.1", 5555)
        val adb = AdbClient(context)
        val apk = adb.shell(endpoint.host, endpoint.port, "pm path com.openmausbot.test", tls = endpoint.tls)
            .lineSequence().firstOrNull { it.startsWith("package:") }?.removePrefix("package:")
            ?: return "{\"error\":\"Could not find our APK path\"}"
        val safeWidth = width.coerceIn(120, 720)
        val safeHeight = height.coerceIn(180, 1280)
        val safeDpi = dpi.coerceIn(80, 480)
        val start = "CLASSPATH=$apk setsid app_process /system/bin com.openmausbot.test.ShellHelperKt $safeWidth $safeHeight $safeDpi " +
            ">/data/local/tmp/omb-agent.log 2>&1 </dev/null & sleep 2"
        adb.shell(endpoint.host, endpoint.port, start, 20_000, endpoint.tls)
        for (attempt in 0 until 20) {
            Thread.sleep(250)
            val state = File("/data/local/tmp/omb-agent.json")
            if (state.exists()) {
                val body = state.readText().trim()
                val id = Regex("\"displayId\":(\\d+)").find(body)?.groupValues?.get(1)?.toIntOrNull()
                if (id != null) {
                    adb.shell(endpoint.host, endpoint.port, "wm set-display-windowing-mode -d $id 1", 5_000, endpoint.tls)
                    return "{\"ok\":true,\"displayId\":$id,\"endpoint\":\"${endpoint.host}:${endpoint.port}\"}"
                }
            }
        }
        val log = runCatching { File("/data/local/tmp/omb-agent.log").readText().takeLast(500) }.getOrDefault("")
        return "{\"error\":\"Helper did not start\",\"log\":${org.json.JSONObject.quote(log)}}"
    }

    fun launch(packageName: String): String {
        val state = File("/data/local/tmp/omb-agent.json")
        if (!state.exists()) return "{\"error\":\"No agent display\"}"
        val id = Regex("\"displayId\":(\\d+)").find(state.readText())?.groupValues?.get(1)?.toIntOrNull()
            ?: return "{\"error\":\"No agent display id\"}"
        val endpoint = Endpoint("127.0.0.1", 5555)
        val adb = AdbClient(context)
        val activity = adb.shell(endpoint.host, endpoint.port,
            "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $packageName", 8_000, endpoint.tls)
            .lineSequence().map { it.trim() }.firstOrNull { it.contains("/") } ?: return "{\"error\":\"No launcher for $packageName\"}"
        val out = adb.shell(endpoint.host, endpoint.port, "am start --display $id -n $activity", 8_000, endpoint.tls)
        return "{\"ok\":true,\"displayId\":$id,\"activity\":$activity,\"result\":${org.json.JSONObject.quote(out.take(300))}}"
    }

    private fun discover(): Endpoint? {
        val manager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
        val latch = CountDownLatch(1)
        var found: Endpoint? = null
        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) { latch.countDown() }
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) { latch.countDown() }
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                manager.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(service: NsdServiceInfo?, errorCode: Int) = latch.countDown()
                    override fun onServiceResolved(service: NsdServiceInfo) {
                        val address = service.host?.hostAddress ?: return latch.countDown()
                        found = Endpoint("127.0.0.1", service.port)
                        latch.countDown()
                    }
                })
            }
            override fun onServiceLost(service: NsdServiceInfo?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
        }
        return try {
            manager.discoverServices("_adb-tls-connect._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
            if (latch.await(8, TimeUnit.SECONDS)) found else null
        } finally {
            runCatching { manager.stopServiceDiscovery(listener) }
        }
    }
}
