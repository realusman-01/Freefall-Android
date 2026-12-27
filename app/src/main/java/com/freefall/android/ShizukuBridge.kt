package com.freefall.android

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

object ShizukuBridge {
    const val REQUEST_CODE = 7412

    fun isRunning(): Boolean = runCatching {
        Shizuku.pingBinder()
    }.getOrDefault(false)

    fun hasPermission(): Boolean {
        if (!isRunning()) return false
        return runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    fun requestPermission() {
        if (isRunning() && !hasPermission()) {
            Shizuku.requestPermission(REQUEST_CODE)
        }
    }

    fun runApprovedTap(x: Int, y: Int, callback: (Boolean, String) -> Unit) {
        if (!hasPermission()) { callback(false, "Shizuku permission is not available."); return }
        if (x !in 0..10000 || y !in 0..10000) { callback(false, "Tap coordinates were rejected."); return }
        Thread {
            val result = runCatching {
                val process = Shizuku.newProcess(arrayOf("input", "tap", x.toString(), y.toString()), null, null)
                val completed = process.waitFor(3, TimeUnit.SECONDS)
                if (!completed) { process.destroy(); throw IllegalStateException("Shizuku tap timed out.") }
                if (process.exitValue() == 0) "Approved tap completed through Shizuku." else throw IllegalStateException("Android shell rejected the tap.")
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback(result.isSuccess, result.getOrElse { it.message ?: "Shizuku tap failed." }) }
        }.start()
    }

    fun status(): String = when {
        !isRunning() -> "Shizuku is not running. Start Shizuku first."
        hasPermission() -> "Shizuku is connected and Freefall is authorized."
        else -> "Shizuku is running. Freefall still needs your approval."
    }
}
