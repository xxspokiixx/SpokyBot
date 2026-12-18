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
    val reader = ImageReader.newInstance(720, 1280, ImageFormat.RGB_565, 2)

    val trusted = 1 shl 0 or (1 shl 3) or (1 shl 6) or (1 shl 7) or (1 shl 8) or
        (1 shl 10) or (1 shl 11) or (1 shl 12) or (1 shl 13) or (1 shl 14) or (1 shl 16)
    val basic = 1 shl 0 or (1 shl 3) or (1 shl 6) or (1 shl 7) or (1 shl 8)
    val display: VirtualDisplay = try {
        displayManager.createVirtualDisplay("omb-agent", 720, 1280, 320, reader.surface, trusted)
    } catch (_: SecurityException) {
        displayManager.createVirtualDisplay("omb-agent", 720, 1280, 320, reader.surface, basic)
    }
    val id = display.display.displayId
    File("/data/local/tmp/omb-agent.json").writeText("{\"displayId\":$id,\"pid\":${android.os.Process.myPid()}}\n")
    try {
        Thread.sleep(Long.MAX_VALUE)
    } catch (_: InterruptedException) {
        // released by the app
    } finally {
        display.release()
        File("/data/local/tmp/omb-agent.json").delete()
    }
}
