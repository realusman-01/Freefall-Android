package com.freefall.android

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap
import okio.ByteString
import java.util.concurrent.TimeUnit

data class ConnectionState(
    val status: String = "Disconnected",
    val brain: String = "",
    val provider: String = "",
    val decider: String = "",
    val connected: Boolean = false
)

/**
 * Connects only to an authenticated gateway. The upstream Freefall brain's
 * own remote WebSocket listener is not authenticated and must stay private.
 */
class FreefallConnection(
    private val context: Context,
    private val onState: (ConnectionState) -> Unit,
    private val onAssistantText: (String) -> Unit,
    private val onPendingAction: (PendingDeviceAction) -> Unit
) {
    private val frameSequence = AtomicInteger(0)
    private val frameTimes = ConcurrentHashMap<Int, Long>()

    init {
        FrameRelay.attach { jpeg, width, height, scale ->
            sendJpegFrame(jpeg, width, height, scale)
        }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var latest = ConnectionState()

    @Volatile
    private var sessionId: String? = null

    @Volatile
    private var terminalError: String? = null

    @Volatile
    private var activeTaskTitle: String? = null

    @Volatile
    private var driveEnabled: Boolean = false

    @Volatile
    private var confirmedExternalActionKind: String? = null

    @Volatile
    private var awaitingExternalActionKind: String? = null

    private fun trackExternalConfirmationRequest(reply: String) {
        val asksForConfirmation = reply.contains("?") || reply.contains("؟") ||
            Regex("\\b(confirm|are you sure|would you like|do you want|shall i|should i)\\b", RegexOption.IGNORE_CASE).containsMatchIn(reply)
        if (!asksForConfirmation) return
        awaitingExternalActionKind = when {
            Regex("\\b(call|dial)\\b|کال", RegexOption.IGNORE_CASE).containsMatchIn(reply) -> "call"
            Regex("\\b(send|message|text|reply)\\b|میسج|پیغام|بھیج", RegexOption.IGNORE_CASE).containsMatchIn(reply) -> "message"
            else -> awaitingExternalActionKind
        }
    }

    private fun consumeConfirmedExternalAction(action: PendingDeviceAction): Boolean {
        if (action.kind != "click_text") return false
        val expected = confirmedExternalActionKind ?: return false
        val label = action.text.trim()
        val matches = when (expected) {
            "call" -> Regex("^(?:(?:voice|audio|video)\\s+)?call(?:\\s+now)?$", RegexOption.IGNORE_CASE).matches(label)
            "message" -> Regex("^(?:send|send message|send now)$", RegexOption.IGNORE_CASE).matches(label)
            else -> false
        }
        if (matches) confirmedExternalActionKind = null
        return matches
    }

    private fun publish(state: ConnectionState) {
        latest = state
        mainHandler.post { onState(state) }
    }

    fun connect(
        endpoint: String,
        accessToken: String,
        provider: String,
        controlEnabled: Boolean,
        screenWidth: Int,
        screenHeight: Int,
        density: Float
    ) {
        driveEnabled = controlEnabled
        disconnect(updateUi = false)
        FrameRelay.attach { jpeg, width, height, scale ->
            sendJpegFrame(jpeg, width, height, scale)
        }
        sessionId = null
        terminalError = null

        val uri = try {
            URI(endpoint.trim())
        } catch (_: Exception) {
            publish(ConnectionState(status = "The gateway URL is invalid."))
            return
        }

        if (uri.scheme != "wss" || uri.host.isNullOrBlank() ||
            uri.path != "/v1/session" || uri.userInfo != null || uri.query != null) {
            publish(ConnectionState(
                status = "Use a valid wss:// gateway URL ending exactly in /v1/session."
            ))
            return
        }

        if (accessToken.length < 24 || accessToken.any { it.isWhitespace() }) {
            publish(ConnectionState(status = "Enter the gateway access token."))
            return
        }

        publish(ConnectionState(status = "Connecting securely..."))

        val providerQuery = java.net.URLEncoder.encode(provider, Charsets.UTF_8.name())
        val request = Request.Builder()
            .url(endpoint.trim() + "?provider=" + providerQuery)
            .header("Authorization", "Bearer $accessToken")
            .build()

        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val selectedMode = if (controlEnabled) "drive" else "dry-run"
                val displays = JSONArray().put(
                    JSONObject()
                        .put("id", 1)
                        .put("width_pt", screenWidth / density.coerceAtLeast(1f))
                        .put("height_pt", screenHeight / density.coerceAtLeast(1f))
                        .put("scale", density.coerceAtLeast(1f))
                        .put("origin", JSONArray().put(0).put(0))
                )
                val modes = JSONArray().put("dry-run")
                if (controlEnabled) modes.put("drive")
                val data = JSONObject()
                    .put("client", "Freefall-Android/0.4.8")
                    // Freefall's protocol only accepts macos/windows/linux. Android
                    // uses the Linux-style Ctrl modifier convention for planner output.
                    .put("platform", "linux")
                    .put("mode", selectedMode)
                    .put("modes", modes)
                    .put("input_backend", "android-accessibility")
                    .put("capture", "screen")
                    .put("displays", displays)
                    .put("drive_consent", controlEnabled)
                    .put("capabilities", JSONArray().put("tap").put("type").put("open_app").put("click_text").put("scroll").put("back"))
                    .put("confirmations", true)
                    .put("app_notes", false)

                val envelope = JSONObject()
                    .put("type", "session.create")
                    .put("id", UUID.randomUUID().toString())
                    .put("ts", System.currentTimeMillis() / 1000.0)
                    .put("data", data)

                if (!webSocket.send(envelope.toString())) {
                    publish(ConnectionState(status = "Could not send the session handshake."))
                    webSocket.close(1000, "handshake send failed")
                } else {
                    publish(ConnectionState(status = "Gateway connected. Waiting for Freefall brain..."))
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val event = JSONObject(text)
                    val type = event.optString("type")
                    val data = event.optJSONObject("data") ?: JSONObject()

                    when (type) {
                        "computer.commands" -> {
                            val commands = data.optJSONArray("cmds") ?: JSONArray()
                            for (index in 0 until commands.length()) {
                                val command = commands.optJSONObject(index) ?: continue
                                val cmdId = command.optString("cmd_id")
                                val line = command.optString("line").trim()
                                val commandMode = command.optString("mode").takeIf { it.isNotBlank() } ?: if (controlEnabled) "drive" else "dry-run"
                                val isBack = line.equals("back", true) || line.equals("press_back", true) || line.equals("press back", true)
                                val isScroll = line.equals("scroll up", true) || line.equals("scroll down", true)
                                val sourceFrame = command.optInt("frame_seq", data.optInt("frame_seq", -1))
                                val click = Regex(
                                    "^click\\s+(-?\\d+(?:\\.\\d+)?)\\s+(-?\\d+(?:\\.\\d+)?)(?:\\s+(left|right|middle))?$",
                                    RegexOption.IGNORE_CASE
                                ).matchEntire(line)
                                val openApp = Regex("^open_app\\s+([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)$", RegexOption.IGNORE_CASE).matchEntire(line)
                                val openAppName = Regex("^open_app_name\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(line)
                                val clickText = Regex("""^click(?:_text)?\s+"((?:\\.|[^"\\])*)"$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).matchEntire(line)
                                val openCommand = Regex("""^open\s+"((?:\\.|[^"\\])*)"$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).matchEntire(line)
                                val typed = Regex(
                                    """^type\s+"((?:\\.|[^"\\])*)"$""",
                                    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
                                ).matchEntire(line)
                                val pending = when {
                                    isBack -> PendingDeviceAction(id = cmdId, kind = "back", mode = commandMode, rawLine = line, frameSeq = sourceFrame)
                                    isScroll -> PendingDeviceAction(id = cmdId, kind = "scroll", mode = commandMode, rawLine = line, frameSeq = sourceFrame)
                                    clickText != null -> PendingDeviceAction(
                                        id = cmdId, kind = "click_text", mode = commandMode,
                                        text = unescapeCommandText(clickText.groupValues[1]), rawLine = line
                                    )
                                    click != null && (click.groupValues[3].isBlank() || click.groupValues[3].equals("left", true)) ->
                                        PendingDeviceAction(
                                            id = cmdId, kind = "tap", mode = commandMode,
                                            x = click.groupValues[1].toDouble().toInt(),
                                            y = click.groupValues[2].toDouble().toInt(),
                                            rawLine = line, frameSeq = sourceFrame
                                        )
                                    openAppName != null || openCommand != null -> PendingDeviceAction(
                                        id = cmdId, kind = "open_app_name", mode = commandMode,
                                        appLabel = (openAppName?.groupValues?.get(1) ?: openCommand?.groupValues?.get(1).orEmpty()).trim().trim('"'), rawLine = line, frameSeq = sourceFrame
                                    )
                                    openApp != null -> PendingDeviceAction(
                                        id = cmdId, kind = "open_app", mode = commandMode,
                                        packageName = openApp.groupValues[1], rawLine = line, frameSeq = sourceFrame
                                    )
                                    typed != null -> PendingDeviceAction(
                                        id = cmdId, kind = "type", mode = commandMode,
                                        text = unescapeCommandText(typed.groupValues[1]),
                                        rawLine = line, frameSeq = sourceFrame
                                    )
                                    else -> PendingDeviceAction(
                                        id = cmdId, kind = "unsupported", mode = commandMode,
                                        rawLine = line, frameSeq = sourceFrame
                                    )
                                }
                                val readyAction = pending.copy(
                                    confirmedExternalAction = consumeConfirmedExternalAction(pending)
                                )
                                if (cmdId.isNotBlank()) mainHandler.post { onPendingAction(readyAction) }
                            }
                        }
                        "say" -> {
                            val reply = data.optString("text").trim()
                            if (reply.isNotEmpty()) {
                                trackExternalConfirmationRequest(reply)
                                mainHandler.post { onAssistantText(reply) }
                            }
                        }
                        "task.updated" -> {
                            val title = data.optString("title").ifBlank { "Phone task" }
                            val state = data.optString("state").lowercase()
                            val notes = data.optJSONArray("notes")
                            val latestNote = if (notes != null && notes.length() > 0) notes.optString(notes.length() - 1) else ""
                            if (state == "active") activeTaskTitle = title
                            else if (state == "done" || state == "stopped") activeTaskTitle = null
                            val status = when (state) {
                                "active" -> "Working: $title"
                                "done" -> if (latestNote.isNotBlank()) "Completed: $latestNote" else "Task completed: $title"
                                "stopped" -> if (latestNote.isNotBlank()) "Task stopped: $latestNote" else "Task stopped: $title"
                                "queued" -> "Queued: $title"
                                else -> "Task $state: $title"
                            }
                            publish(latest.copy(status = status, connected = !sessionId.isNullOrBlank()))
                        }
                        "session.created" -> {
                            sessionId = data.optString("session").takeIf { it.isNotBlank() }
                            val brain = data.optString("brain")
                            val provider = data.optString("provider")
                            val decider = data.optString("decider")
                            if (sessionId.isNullOrBlank()) {
                                terminalError = "Freefall brain returned an invalid session handshake."
                                publish(ConnectionState(status = terminalError!!))
                                webSocket.close(1011, "invalid session handshake")
                            } else {
                                publish(ConnectionState(
                                    status = if (controlEnabled) "Session established. Drive mode is active; every action still requires your approval." else "Session established. Dry-run mode is active.",
                                    brain = brain,
                                    provider = provider,
                                    decider = decider,
                                    connected = true
                                ))
                            }
                        }
                        "computer.label.updated" -> {
                            val label = data.optString("label")
                            val visibleLabel = if (label.equals("Thinking", true) && !activeTaskTitle.isNullOrBlank()) {
                                "Working: $activeTaskTitle"
                            } else if (label.isBlank()) "Connected to Freefall brain." else label
                            publish(latest.copy(
                                status = visibleLabel,
                                connected = !sessionId.isNullOrBlank()
                            ))
                        }
                        "error" -> {
                            val message = data.optString("message", "The Freefall brain reported an error.")
                            val code = data.optString("code")
                            val detail = if (code.isBlank()) message else "$message (code: $code)"
                            val hasSession = !sessionId.isNullOrBlank()
                            if (!hasSession) {
                                terminalError = detail
                                sessionId = null
                            }
                            publish(latest.copy(status = detail, connected = hasSession))
                            if (!hasSession) webSocket.close(1011, "Freefall session setup failed")
                        }
                    }
                } catch (_: Exception) {
                    publish(latest.copy(status = "Received an unreadable protocol message."))
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                publish(ConnectionState(
                    status = terminalError ?: "Gateway is closing the session: $reason",
                    connected = false
                ))
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                socket = null
                publish(ConnectionState(
                    status = terminalError ?: "Disconnected from gateway.",
                    connected = false
                ))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                socket = null
                val detail = when {
                    response?.code == 401 || response?.code == 403 ->
                        "Gateway rejected the access token."
                    response != null ->
                        "Gateway connection failed (HTTP ${response.code})."
                    else ->
                        "Connection failed: ${t.message ?: "network error"}"
                }
                publish(ConnectionState(status = terminalError ?: detail))
            }
        })
    }

    private fun unescapeCommandText(value: String): String {
        val output = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val current = value[index]
            if (current == '\\' && index + 1 < value.length) {
                val next = value[index + 1]
                output.append(
                    when (next) {
                        'n' -> '\n'
                        't' -> '\t'
                        '"' -> '"'
                        '\\' -> '\\'
                        else -> next
                    }
                )
                index += 2
            } else {
                output.append(current)
                index += 1
            }
        }
        return output.toString()
    }

    fun sendJpegFrame(jpeg: ByteArray, width: Int, height: Int, scale: Float): Boolean {
        if (!latest.connected || sessionId.isNullOrBlank() || jpeg.isEmpty()) return false
        val activeSocket = socket ?: return false
        val sequence = frameSequence.incrementAndGet()
        val timestamp = System.currentTimeMillis() / 1000.0
        frameTimes[sequence] = SystemClock.elapsedRealtime()
        val cutoff = SystemClock.elapsedRealtime() - 10_000L
        frameTimes.entries.removeAll { it.value < cutoff }
        val metadata = JSONObject()
            .put("type", "media.frame.meta")
            .put("id", UUID.randomUUID().toString())
            .put("ts", timestamp)
            .put("session", sessionId)
            .put("data", JSONObject()
                .put("seq", sequence)
                .put("width", width)
                .put("height", height)
                .put("display", 1)
                .put("scale", scale.toDouble())
                .put("changed_rect", JSONArray())
                .put("captured", timestamp))
        if (!activeSocket.send(metadata.toString())) return false
        val header = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN)
            .put(1.toByte())
            .putDouble(timestamp)
            .putInt(sequence)
            .array()
        val frame = ByteArray(header.size + jpeg.size)
        System.arraycopy(header, 0, frame, 0, header.size)
        System.arraycopy(jpeg, 0, frame, header.size, jpeg.size)
        return activeSocket.send(ByteString.of(*frame))
    }

    fun isFrameRecent(sequence: Int): Boolean {
        if (sequence < 0) return false
        val capturedAt = frameTimes[sequence] ?: return false
        return SystemClock.elapsedRealtime() - capturedAt <= 5_000L
    }

    fun sendText(text: String, userConfirmed: Boolean = false): Boolean {
        val clean = text.trim()
        if (clean.isEmpty() || !latest.connected) return false
        val yes = Regex("^(?:yes|yeah|yep|yup|haan|han|ji|jee|جی|ہاں)(?:[, ]+)?(?:please|do it|go ahead|.*(?:kar do|kardo|karo|laga do|bhej do|send it|call it|کال لگا دیں|کال کر دو|بھیج دیں|بھیج دو|میسج بھیج دیں))?[.! ]*$", RegexOption.IGNORE_CASE).matches(clean)
        val no = Regex("^(?:no|nope|nah|nahi|nahin|نہیں)[.! ]*$", RegexOption.IGNORE_CASE).matches(clean)
        val inferredConfirmedKind = if (yes) awaitingExternalActionKind else null
        if (yes || no || userConfirmed || awaitingExternalActionKind != null) awaitingExternalActionKind = null
        val confirmedByUser = userConfirmed || inferredConfirmedKind != null
        confirmedExternalActionKind = if (confirmedByUser) {
            inferredConfirmedKind ?: when {
                Regex("\\b(call|dial)\\b|کال", RegexOption.IGNORE_CASE).containsMatchIn(clean) -> "call"
                Regex("\\b(send|message|text|reply)\\b|میسج|پیغام|بھیج", RegexOption.IGNORE_CASE).containsMatchIn(clean) -> "message"
                else -> null
            }
        } else null

        // OpenUltron-inspired deterministic fast path: resolve plain app launches
        // against installed launcher labels before asking the language model.
        // The existing Freefall approval overlay remains mandatory.
        if (driveEnabled) {
            val installedLabels = runCatching {
                val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                context.packageManager.queryIntentActivities(launcher, 0)
                    .map { it.loadLabel(context.packageManager).toString().trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
            }.getOrDefault(emptyList())
            val exactApp = OpenUltronPilotRules.firstApp(clean, installedLabels)
            if (exactApp != null) {
                mainHandler.post {
                    onPendingAction(
                        PendingDeviceAction(
                            id = UUID.randomUUID().toString(),
                            kind = "open_app_name",
                            mode = "drive",
                            appLabel = exactApp,
                            rawLine = "open \"$exactApp\""
                        )
                    )
                }
                return true
            }
        }

        val activeSession = sessionId ?: return false
        val activeSocket = socket ?: return false
        val confirmationInstruction = if (confirmedByUser) {
            "The user has already given one explicit spoken confirmation for this call/message. Do not ask for another confirmation. Continue the requested task and use click_text for the exact final Call or Send control. Do not click any other external-action control."
        } else {
            "For a WhatsApp/Telegram call or message, ask for one clear confirmation before the final Call or Send action. After the user confirms, do not ask again."
        }
        val androidTask = """
[ANDROID DEVICE OPERATING RULES]
You are assisting on the user's Android phone. FIRST classify the user's exact intent before choosing any action. APP-LAUNCH INTENT: When the user says open/launch/start/go to an app (including natural variants such as 'GitHub kholo', 'GitHub open karo', 'open GitHub', 'GitHub pe jao'), launch that app directly using exactly one computer.commands action with line: open "Exact installed app label" and mode drive. Do NOT open Chrome, YouTube, a browser, or perform a web search as a substitute for launching the named app. Do NOT reinterpret an app-launch request as a search request. Use the exact visible installed app label; never guess a different app. If the requested app is not clearly identifiable or may not be installed, ask a short clarification instead of issuing a different action. If the app is not installed, report that clearly; do not silently fall back to a website. Only search in a browser when the user explicitly asks to search, browse, or find something on the web. After the app launch, wait for a fresh screen frame and verify the foreground screen before claiming success. Wait for the user to approve that app launch. After opening an app, wait for a fresh screen frame. Use click_text "Exact visible label" when the label uniquely identifies a visible control; use click X Y only with coordinates from the latest frame; use type "text" only when the intended editable field is focused; use scroll up, scroll down, or press_back for navigation. Perform one action at a time and wait for approval and a fresh frame before continuing. Never invent coordinates or use custom command names that Freefall does not support. The phone will ask the user to approve each action.
For WhatsApp or Telegram calls/messages, identify the exact recipient and action. Before the final Call or Send control, verify that the visible chat/contact header matches the exact recipient named by the user. If it does not match or is unclear, stop and ask for clarification. $confirmationInstruction Never claim an action succeeded until the phone reports success. Do not request, read aloud, or enter passwords, PINs, or one-time codes.
If screen sharing is off, explain that you cannot see the phone screen yet. If Drive mode is off, explain that device actions are unavailable until the user enables it and reconnects.
[USER TASK]
$clean
""".trimIndent()
        val envelope = JSONObject()
            .put("type", "input.text.append")
            .put("id", UUID.randomUUID().toString())
            .put("ts", System.currentTimeMillis() / 1000.0)
            .put("session", activeSession)
            .put("data", JSONObject().put("text", androidTask))
        return activeSocket.send(envelope.toString())
    }

    fun sendCommandResult(cmdId: String, ok: Boolean, error: String? = null): Boolean {
        if (!latest.connected) return false
        val activeSocket = socket ?: return false
        val result = JSONObject()
            .put("cmd_id", cmdId)
            .put("ok", ok)
            .put("at", System.currentTimeMillis() / 1000.0)
        if (!ok && !error.isNullOrBlank()) result.put("error", error)
        val data = JSONObject().put("results", JSONArray().put(result))
        val envelope = JSONObject()
            .put("type", "computer.command.results")
            .put("id", UUID.randomUUID().toString())
            .put("ts", System.currentTimeMillis() / 1000.0)
            .put("session", sessionId)
            .put("data", data)
        return activeSocket.send(envelope.toString())
    }

    fun disconnect(updateUi: Boolean = true) {
        socket?.close(1000, "user disconnected")
        socket = null
        FrameRelay.detach()
        sessionId = null
        if (updateUi) publish(ConnectionState(status = "Disconnected"))
    }
}
