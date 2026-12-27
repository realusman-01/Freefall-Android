package com.freefall.android

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import rikka.shizuku.Shizuku
import java.util.ArrayDeque

object ShizukuBridge {
    const val REQUEST_CODE = 7412
    private const val USER_SERVICE_VERSION = 1
    private const val TAP_TRANSACTION = IBinder.FIRST_CALL_TRANSACTION

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var remote: IBinder? = null
    private var binding = false
    private var boundArgs: Shizuku.UserServiceArgs? = null
    private val waiting = ArrayDeque<Triple<Int, Int, (Boolean, String) -> Unit>>()

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            synchronized(lock) {
                remote = service
                binding = false
                while (waiting.isNotEmpty()) {
                    val (x, y, callback) = waiting.removeFirst()
                    executeTap(service, x, y, callback)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(lock) {
                remote = null
                binding = false
            }
        }
    }

    fun isRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean {
        if (!isRunning()) return false
        return runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    fun requestPermission() {
        if (isRunning() && !hasPermission()) Shizuku.requestPermission(REQUEST_CODE)
    }

    fun runApprovedTap(
        context: Context,
        x: Int,
        y: Int,
        callback: (Boolean, String) -> Unit
    ) {
        if (!hasPermission()) {
            callback(false, "Shizuku permission is not available.")
            return
        }
        if (x !in 0..10000 || y !in 0..10000) {
            callback(false, "Tap coordinates were rejected.")
            return
        }

        val current: IBinder?
        synchronized(lock) {
            current = remote?.takeIf { it.isBinderAlive }
            if (current == null) {
                waiting.addLast(Triple(x, y, callback))
                if (!binding) {
                    binding = true
                    try {
                        val args = Shizuku.UserServiceArgs(
                            ComponentName(context, FreefallShizukuUserService::class.java)
                        )
                            .daemon(false)
                            .tag("freefall-approved-tap")
                            .version(USER_SERVICE_VERSION)
                        boundArgs = args
                        Shizuku.bindUserService(args, serviceConnection)
                    } catch (error: Exception) {
                        binding = false
                        val callbacks = waiting.toList()
                        waiting.clear()
                        callbacks.forEach { item ->
                            mainHandler.post {
                                item.third(false, error.message ?: "Could not start Shizuku UserService.")
                            }
                        }
                    }
                }
                return
            }
        }
        executeTap(current, x, y, callback)
    }

    private fun executeTap(
        binder: IBinder?,
        x: Int,
        y: Int,
        callback: (Boolean, String) -> Unit
    ) {
        if (binder == null || !binder.isBinderAlive) {
            mainHandler.post { callback(false, "Shizuku UserService is not connected.") }
            return
        }
        Thread {
            val result = runCatching {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(FreefallShizukuUserService.DESCRIPTOR)
                    data.writeInt(x)
                    data.writeInt(y)
                    val handled = binder.transact(TAP_TRANSACTION, data, reply, 0)
                    if (!handled) error("Shizuku UserService did not handle the tap request.")
                    reply.readException()
                    val ok = reply.readInt() != 0
                    val detail = reply.readString().orEmpty()
                    if (!ok) error(detail.ifBlank { "Android shell rejected the approved tap." })
                    detail.ifBlank { "Approved tap completed through Shizuku UserService." }
                } finally {
                    data.recycle()
                    reply.recycle()
                }
            }
            mainHandler.post {
                callback(result.isSuccess, result.getOrElse { it.message ?: "Shizuku tap failed." })
            }
        }.start()
    }

    fun status(): String = when {
        !isRunning() -> "Shizuku is not running. Start Shizuku first."
        hasPermission() -> "Shizuku is connected and Freefall is authorized. UserService starts when a tap is approved."
        else -> "Shizuku is running. Freefall still needs your approval."
    }
}
