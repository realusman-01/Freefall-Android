package com.freefall.android

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import java.util.concurrent.TimeUnit

/**
 * Runs inside Shizuku's shell-identity UserService process.
 * The only exposed operation is a bounded, coordinate-only tap.
 */
class FreefallShizukuUserService : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == DESTROY_TRANSACTION) {
            Thread { System.exit(0) }.start()
            return true
        }
        if (code != TAP_TRANSACTION) return super.onTransact(code, data, reply, flags)

        data.enforceInterface(DESCRIPTOR)
        val x = data.readInt()
        val y = data.readInt()
        val outcome = runCatching {
            require(x in 0..10000 && y in 0..10000) { "Tap coordinates were rejected." }
            val process = ProcessBuilder("input", "tap", x.toString(), y.toString())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            val finished = process.waitFor(3, TimeUnit.SECONDS)
            if (!finished) {
                process.destroy()
                error("Shizuku tap timed out.")
            }
            check(process.exitValue() == 0) { "Android shell rejected the approved tap." }
            "Approved tap completed through Shizuku UserService."
        }
        reply?.writeNoException()
        reply?.writeInt(if (outcome.isSuccess) 1 else 0)
        reply?.writeString(outcome.getOrElse { it.message ?: "Shizuku tap failed." })
        return true
    }

    companion object {
        const val DESCRIPTOR = "com.freefall.android.IFreefallShizukuUserService"
        private const val TAP_TRANSACTION = IBinder.FIRST_CALL_TRANSACTION
        private const val DESTROY_TRANSACTION = 16777115
    }
}
