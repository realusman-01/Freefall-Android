package com.freefall.android

object FrameRelay {
    @Volatile private var sender: ((ByteArray, Int, Int, Float) -> Boolean)? = null

    fun attach(callback: (ByteArray, Int, Int, Float) -> Boolean) { sender = callback }
    fun detach() { sender = null }
    fun sendJpeg(jpeg: ByteArray, width: Int, height: Int, scale: Float): Boolean =
        sender?.invoke(jpeg, width, height, scale) ?: false
}
