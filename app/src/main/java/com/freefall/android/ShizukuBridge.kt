package com.freefall.android

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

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

    fun status(): String = when {
        !isRunning() -> "Shizuku is not running. Start Shizuku first."
        hasPermission() -> "Shizuku is connected and Freefall is authorized."
        else -> "Shizuku is running. Freefall still needs your approval."
    }
}
