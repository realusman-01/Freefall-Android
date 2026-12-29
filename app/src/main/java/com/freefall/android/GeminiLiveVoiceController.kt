package com.freefall.android

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioTrack.MODE_STREAM
import android.media.AudioRecord.READ_BLOCKING
import android.media.AudioTrack.WRITE_BLOCKING
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.Handler
import android.os.Looper
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Native, low-latency Gemini Live audio transport.
 * The Gemini API key stays on the Railway gateway; this class only sees
 * the paired device credential and the gateway WebSocket URL.
 */
class GeminiLiveVoiceController(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    private val onTranscript: (String) -> Unit,
    private val onDeviceTask: (String, Boolean) -> Boolean
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val worker = Executors.newSingleThreadExecutor()
    private val audioWorker = Executors.newSingleThreadExecutor()
    private val active = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var setupCompleted = false
    @Volatile private var setupTimeout: Runnable? = null
    @Volatile private var socket: WebSocket? = null
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var player: AudioTrack? = null
    @Volatile private var echoCanceler: AcousticEchoCanceler? = null
    @Volatile private var noiseSuppressor: NoiseSuppressor? = null
    @Volatile private var gatewayFailure: String? = null
    @Volatile private var firstSetupEventReported = false

    fun start(endpoint: String, deviceToken: String) {
        if (active.get()) return
        if (deviceToken.length < 24) {
            onStatus("Pair this phone before starting Live Voice.")
            return
        }
        val uri = endpoint.trim()
        if (!uri.startsWith("wss://") || !uri.endsWith("/v1/live")) {
            onStatus("Invalid secure Live Voice gateway URL.")
            return
        }
        active.set(true)
        setupCompleted = false
        setupTimeout?.let(mainHandler::removeCallbacks)
        setupTimeout = null
        gatewayFailure = null
        firstSetupEventReported = false
        try {
            ContextCompat.startForegroundService(context, Intent(context, LiveVoiceForegroundService::class.java))
        } catch (error: Exception) {
            active.set(false)
            onStatus("Android could not start the microphone foreground service: ${error.message ?: "permission unavailable"}")
            return
        }
        onStatus("Connecting to Gemini Live...")
        val request = Request.Builder()
            .url(uri)
            .header("Authorization", "Bearer $deviceToken")
            .build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!active.get()) {
                    webSocket.close(1000, "voice stopped")
                    return
                }
                val timeout = Runnable {
                    if (active.get() && !setupCompleted) {
                        val message = if (firstSetupEventReported) {
                            "Gemini Live replied but did not send setupComplete. Check the model setup response in gateway diagnostics."
                        } else {
                            "Gemini Live setup timed out without a provider response. Check the Live API handshake and gateway diagnostics."
                        }
                        gatewayFailure = message
                        active.set(false)
                        stopAudio()
                        stopForegroundMicService()
                        socket?.close(1011, "Gemini Live setup timeout")
                        onStatus(message)
                    }
                }
                setupTimeout = timeout
                mainHandler.postDelayed(timeout, 45_000L)
                val functionSchema = JSONObject()
                    .put("name", "delegate_device_task")
                    .put("description", "Delegate an Android phone task to Freefall's device-control agent. Use for app navigation, opening apps, searching chats, typing and multi-step tasks. Never claim completion until the device agent reports it. For calls or messages, ask exactly one clear confirmation question first and only delegate after the user explicitly says yes. Set user_confirmed=true only after that yes; never ask for a second confirmation.")
                    .put("parameters", JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", JSONObject()
                            .put("task", JSONObject()
                                .put("type", "STRING")
                                .put("description", "The complete user-requested Android task, preserving names and exact message content."))
                            .put("user_confirmed", JSONObject()
                                .put("type", "BOOLEAN")
                                .put("description", "True only after the user explicitly answered yes to the one confirmation question for a call or message; otherwise false.")))
                        .put("required", JSONArray().put("task").put("user_confirmed")))
                val tools = JSONArray().put(
                    JSONObject().put("functionDeclarations", JSONArray().put(functionSchema))
                )
                val setupConfig = JSONObject()
                    .put("model", "models/gemini-4-live")
                    .put("inputAudioTranscription", JSONObject())
                    .put("outputAudioTranscription", JSONObject())
                    .put("generationConfig", JSONObject()
                        .put("responseModalities", JSONArray().put("AUDIO"))
                        .put("speechConfig", JSONObject()
                            .put("voiceConfig", JSONObject()
                                .put("prebuiltVoiceConfig", JSONObject().put("voiceName", "Puck")))))
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject()
                        .put("text", "You are Freefall, a capable cloud voice-first Android assistant. Speak naturally and concisely. Understand spoken Urdu (Pakistan), Hindi, English, Roman Urdu, Urdu-English and Hindi-English code-switching. Treat Roman Urdu as Urdu, not English. Detect the language of each user utterance automatically and reply in the same language and script style the user used: Roman Urdu in Roman Urdu, Urdu script in Urdu script, Hindi in Hindi, and English in English. Do not force English. Preserve names and exact message content. Classify intent carefully. When the user asks to open or launch a named app, including phrases like 'GitHub kholo', 'GitHub open karo', 'open GitHub', or 'GitHub pe jao', delegate that exact app-launch task. Never substitute Chrome, YouTube, a browser, or web search for the named app. Only request web search when the user explicitly asks to search or browse. Never guess a different app; ask a concise clarification if the requested app is ambiguous. Preserve the exact requested app and action. For requests to operate the phone, call delegate_device_task with the full task instead of pretending to control the device yourself. Continue the spoken conversation while the device agent works when appropriate. Never claim an action succeeded without its result. Normal device actions require approval. For a WhatsApp or Telegram call/message, the one explicit spoken yes is the only confirmation and must not be repeated. For a WhatsApp or Telegram call/message, ask exactly one concise confirmation question that names the recipient and action (and the exact message text when sending). Do not delegate that call/message until the user clearly says yes. After yes, delegate once with user_confirmed=true and do not ask for a second confirmation. If the user says no, do not delegate. Never ask for passwords, PINs, or one-time codes. If the user asks for something outside device control, answer conversationally."))))
                    .put("tools", tools)
                val setup = JSONObject().put("setup", setupConfig)
                if (!webSocket.send(setup.toString())) {
                    stop()
                    onStatus("Could not send Gemini Live setup.")
                } else {
                    onStatus("Connected. Waiting for Gemini Live...")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val event = JSONObject(text)
                    val gatewayError = event.optJSONObject("gatewayError")
                    if (gatewayError != null) {
                        val message = gatewayError.optString("message", "The Live gateway rejected the upstream connection.")
                        gatewayFailure = message
                        setupTimeout?.let(mainHandler::removeCallbacks)
                        setupTimeout = null
                        active.set(false)
                        stopAudio()
                        stopForegroundMicService()
                        onStatus(message)
                        webSocket.close(1011, "Live gateway rejected setup")
                        return
                    }
                    if (!setupCompleted && !firstSetupEventReported) {
                        firstSetupEventReported = true
                        val keys = event.keys().asSequence().toList().sorted().joinToString(", ")
                        onStatus("Gemini Live provider replied. Waiting for session setup confirmation (event: ${keys.ifBlank { "unknown" }}).")
                    }
                    val apiError = event.optJSONObject("error")
                    if (apiError != null) {
                        val message = apiError.optString("message", "Gemini Live rejected the session configuration.")
                        gatewayFailure = "Gemini Live error: $message"
                        setupTimeout?.let(mainHandler::removeCallbacks)
                        setupTimeout = null
                        active.set(false)
                        stopAudio()
                        stopForegroundMicService()
                        onStatus(gatewayFailure!!)
                        webSocket.close(1011, "Gemini Live setup rejected")
                        return
                    }
                    if (event.has("setupComplete")) {
                        setupCompleted = true
                        setupTimeout?.let(mainHandler::removeCallbacks)
                        setupTimeout = null
                        onStatus("Live Voice is active. Speak naturally.")
                        startAudioCapture()
                    }
                    val content = event.optJSONObject("serverContent")
                    val inputText = content?.optJSONObject("inputTranscription")?.optString("text").orEmpty()
                    if (inputText.isNotBlank()) onTranscript(inputText)
                    val outputText = content?.optJSONObject("outputTranscription")?.optString("text").orEmpty()
                    if (outputText.isNotBlank()) onTranscript("Freefall: $outputText")
                    val modelTurn = content?.optJSONObject("modelTurn")
                    val parts = modelTurn?.optJSONArray("parts") ?: JSONArray()
                    for (i in 0 until parts.length()) {
                        val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                        val encoded = inline.optString("data")
                        if (encoded.isNotBlank()) playAudio(Base64.decode(encoded, Base64.DEFAULT))
                    }
                    val toolCall = event.optJSONObject("toolCall")
                    val calls = toolCall?.optJSONArray("functionCalls") ?: JSONArray()
                    for (i in 0 until calls.length()) {
                        val call = calls.optJSONObject(i) ?: continue
                        if (call.optString("name") != "delegate_device_task") continue
                        val args = call.optJSONObject("args")
                        val task = args?.optString("task").orEmpty().trim()
                        val userConfirmed = args?.optBoolean("user_confirmed", false) == true
                        val accepted = task.isNotBlank() && onDeviceTask(task, userConfirmed)
                        val response = JSONObject()
                            .put("toolResponse", JSONObject().put("functionResponses", JSONArray().put(
                                JSONObject()
                                    .put("id", call.optString("id"))
                                    .put("name", "delegate_device_task")
                                    .put("response", JSONObject().put("accepted", accepted)
                                        .put("message", if (accepted) "The task was handed to the Android device agent. Wait for its actual result." else "The device agent is not connected. Ask the user to connect Freefall first."))
                            )))
                        socket?.send(response.toString())
                    }
                } catch (error: Exception) {
                    onStatus("Live Voice message error: ${error.message ?: "invalid response"}")
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                stopAudio()
                if (gatewayFailure == null) onStatus("Gemini Live is closing: $reason")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                setupTimeout?.let(mainHandler::removeCallbacks)
                setupTimeout = null
                active.set(false)
                stopAudio()
                stopForegroundMicService()
                socket = null
                if (gatewayFailure == null) onStatus("Live Voice disconnected.")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                setupTimeout?.let(mainHandler::removeCallbacks)
                setupTimeout = null
                active.set(false)
                stopAudio()
                stopForegroundMicService()
                socket = null
                onStatus(gatewayFailure ?: when (response?.code) {
                    401, 403 -> "Gateway rejected this device credential. Pair this phone again."
                    429 -> "Live Voice is rate-limited. Wait a moment and try again."
                    503 -> "Gemini Live is not configured on Railway. Check the server-side Gemini key."
                    else -> "Live Voice connection failed: ${t.message ?: "network error"}"
                })
            }
        })
    }

    private fun startAudioCapture() {
        if (!active.get() || recorder != null) return
        audioWorker.execute {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                val sampleRate = 16000
                val minBuffer = AudioRecord.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuffer <= 0) throw IllegalStateException("Microphone audio format is unavailable")
                val bufferSize = maxOf(minBuffer * 2, 4096)
                val record = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    record.release()
                    throw IllegalStateException("Android could not initialize the microphone")
                }
                recorder = record
                if (AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
                }
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
                }
                record.startRecording()
                val buffer = ByteArray(2048)
                while (active.get() && record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    val count = record.read(buffer, 0, buffer.size, READ_BLOCKING)
                    if (count > 0) {
                        val chunk = ByteArray(count)
                        System.arraycopy(buffer, 0, chunk, 0, count)
                        val message = JSONObject().put("realtimeInput", JSONObject().put(
                            "audio", JSONObject()
                                .put("mimeType", "audio/pcm;rate=16000")
                                .put("data", Base64.encodeToString(chunk, Base64.NO_WRAP))
                        ))
                        if (socket?.send(message.toString()) != true) break
                    }
                }
            } catch (error: Exception) {
                if (active.get()) onStatus("Microphone error: ${error.message ?: "audio capture failed"}")
            } finally {
                stopAudio()
            }
        }
    }

    private fun playAudio(pcm: ByteArray) {
        if (pcm.isEmpty() || !active.get()) return
        worker.execute {
            try {
                var track = player
                if (track == null) {
                    val rate = 24000
                    val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    if (min <= 0) throw IllegalStateException("Audio output format unavailable")
                    track = AudioTrack.Builder()
                        .setAudioAttributes(AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(AudioFormat.Builder()
                            .setSampleRate(rate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setBufferSizeInBytes(maxOf(min * 2, 8192))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()
                    track.play()
                    player = track
                }
                var offset = 0
                while (offset < pcm.size && active.get()) {
                    val written = track.write(pcm, offset, pcm.size - offset, WRITE_BLOCKING)
                    if (written <= 0) break
                    offset += written
                }
            } catch (error: Exception) {
                if (active.get()) onStatus("Audio playback error: ${error.message ?: "output failed"}")
            }
        }
    }

    private fun stopAudio() {
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        recorder = null
        runCatching { player?.pause(); player?.flush(); player?.release() }
        player = null
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
    }

    private fun stopForegroundMicService() {
        runCatching { context.stopService(Intent(context, LiveVoiceForegroundService::class.java)) }
    }

    fun stop() {
        val wasActive = active.getAndSet(false)
        setupTimeout?.let(mainHandler::removeCallbacks)
        setupTimeout = null
        socket?.close(1000, "user stopped Live Voice")
        socket = null
        stopAudio()
        stopForegroundMicService()
        if (wasActive) onStatus("Live Voice stopped. Microphone is off.")
    }

    fun isActive(): Boolean = active.get()

    fun sendContextText(text: String): Boolean {
        val clean = text.trim().take(6000)
        if (clean.isEmpty() || !active.get()) return false
        val message = JSONObject().put("clientContent", JSONObject()
            .put("turns", JSONArray().put(JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", "Update from the Android device agent: $clean")))))
            .put("turnComplete", true))
        return socket?.send(message.toString()) == true
    }

    fun release() {
        stop()
        worker.shutdownNow()
        audioWorker.shutdownNow()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }
}
