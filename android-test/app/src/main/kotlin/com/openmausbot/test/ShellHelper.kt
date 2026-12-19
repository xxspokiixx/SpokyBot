package com.openmausbot.test

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import java.io.File

/**
 * Entry point for the shell helper: `CLASSPATH=<our apk> app_process /system/bin com.openmausbot.test.ShellHelperKt`.
 * Runs as uid 2000, owns the agent display, and stays alive until the app releases it.
 */
fun main(args: Array<String>) {
    android.os.Looper.prepare()
    val at = Class.forName("android.app.ActivityThread")
    val thread = at.getMethod("systemMain").invoke(null)
    val system = at.getMethod("getSystemContext").invoke(thread) as Context
    val shell = system.createPackageContext("com.android.shell", 0)
    val displayManager = shell.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    val width = args.getOrNull(0)?.toIntOrNull()?.coerceIn(240, 720) ?: 360
    val height = args.getOrNull(1)?.toIntOrNull()?.coerceIn(320, 1280) ?: 640
    val dpi = args.getOrNull(2)?.toIntOrNull()?.coerceIn(120, 480) ?: 240
    val reader = ImageReader.newInstance(width, height, ImageFormat.RGB_565, 2)

    // Own display group + own focus keep the person's screen untouched; ALWAYS_UNLOCKED lets agents
    // keep running while the main screen is locked. Both need a trusted display where the ROM allows it.
    val trusted = 1 shl 0 or (1 shl 3) or (1 shl 6) or (1 shl 7) or (1 shl 8) or
        (1 shl 10) or (1 shl 11) or (1 shl 12) or (1 shl 13) or (1 shl 14) or (1 shl 16)
    val unlocked = 1 shl 0 or (1 shl 3) or (1 shl 6) or (1 shl 7) or (1 shl 8) or (1 shl 12)
    val basic = 1 shl 0 or (1 shl 3) or (1 shl 6) or (1 shl 7) or (1 shl 8)
    var usedFlags = trusted
    val display: VirtualDisplay = try {
        displayManager.createVirtualDisplay("omb-agent", width, height, dpi, reader.surface, trusted)
    } catch (_: SecurityException) {
        usedFlags = unlocked
        try {
            displayManager.createVirtualDisplay("omb-agent", width, height, dpi, reader.surface, unlocked)
        } catch (_: SecurityException) {
            usedFlags = basic
            displayManager.createVirtualDisplay("omb-agent", width, height, dpi, reader.surface, basic)
        }
    }
    val id = display.display.displayId
    File("/data/local/tmp/omb-agent.json").writeText(
        "{\"displayId\":$id,\"pid\":${android.os.Process.myPid()},\"width\":$width,\"height\":$height,\"dpi\":$dpi,\"flags\":$usedFlags}\n"
    )
    // IPowerManager.userActivity(displayId, ...) keeps only this display group awake.
    runCatching {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "power")
        val power = Class.forName("android.os.IPowerManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
        val method = power.javaClass.methods.firstOrNull {
            it.name == "userActivity" && it.parameterTypes.firstOrNull() == Int::class.java && it.parameterTypes.getOrNull(1) == Long::class.java
        }
        if (method != null) {
            Thread {
                while (true) {
                    runCatching { method.invoke(power, id, android.os.SystemClock.uptimeMillis(), 0, 0) }
                    Thread.sleep(5000)
                }
            }.apply { isDaemon = true }.start()
        }
    }
    try {
        Thread.sleep(Long.MAX_VALUE)
    } catch (_: InterruptedException) {
        // released by the app
    } finally {
        display.release()
        File("/data/local/tmp/omb-agent.json").delete()
    }
}
