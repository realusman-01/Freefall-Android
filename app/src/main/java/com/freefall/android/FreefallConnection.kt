package com.freefall.android

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.UUID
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
    private val onState: (ConnectionState) -> Unit,
    private val onAssistantText: (String) -> Unit,
    private val onPendingAction: (PendingDeviceAction) -> Unit
) {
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

    private fun publish(state: ConnectionState) {
        latest = state
        mainHandler.post { onState(state) }
    }

    fun connect(endpoint: String, accessToken: String, provider: String) {
        disconnect(updateUi = false)
        sessionId = null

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
                val data = JSONObject()
                    .put("client", "Freefall-Android/0.1.0")
                    .put("mode", "dry-run")
                    .put("modes", JSONArray().put("dry-run"))
                    .put("capabilities", JSONArray())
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
                                val commandMode = command.optString("mode", "dry-run")
                                val tap = Regex("^click\\s+(\\d{1,5})\\s+(\\d{1,5})$", RegexOption.IGNORE_CASE).matchEntire(line)
                                val type = Regex("^type\\s+(.{1,300})$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).matchEntire(line)
                                val pending = when {
                                    tap != null -> PendingDeviceAction(
                                        id = cmdId, kind = "tap", mode = commandMode,
                                        x = tap.groupValues[1].toInt(),
                                        y = tap.groupValues[2].toInt()
                                    )
                                    type != null -> PendingDeviceAction(
                                        id = cmdId, kind = "type", mode = commandMode,
                                        text = type.groupValues[1]
                                    )
                                    else -> null
                                }
                                if (pending != null) mainHandler.post { onPendingAction(pending) }
                            }
                        }
                        "say" -> {
                            val reply = data.optString("text").trim()
                            if (reply.isNotEmpty()) {
                                mainHandler.post { onAssistantText(reply) }
                            }
                        }
                        "session.created" -> {
                            sessionId = data.optString("session").takeIf { it.isNotBlank() }
                            val brain = data.optString("brain")
                            val provider = data.optString("provider")
                            val decider = data.optString("decider")
                            publish(ConnectionState(
                                status = "Session established. Dry-run mode is active.",
                                brain = brain,
                                provider = provider,
                                decider = decider,
                                connected = true
                            ))
                        }
                        "computer.label.updated" -> {
                            val label = data.optString("label")
                            publish(latest.copy(
                                status = if (label.isBlank()) "Connected to Freefall brain." else label,
                                connected = true
                            ))
                        }
                        "error" -> {
                            val message = data.optString("message", "The Freefall brain reported an error.")
                            publish(latest.copy(status = message, connected = true))
                        }
                    }
                } catch (_: Exception) {
                    publish(latest.copy(status = "Received an unreadable protocol message."))
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                publish(latest.copy(status = "Gateway is closing the session.", connected = false))
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                socket = null
                publish(latest.copy(status = "Disconnected from gateway.", connected = false))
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
                publish(ConnectionState(status = detail))
            }
        })
    }

    fun sendText(text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty() || !latest.connected) return false
        val activeSocket = socket ?: return false
        val envelope = JSONObject()
            .put("type", "input.text.append")
            .put("id", UUID.randomUUID().toString())
            .put("ts", System.currentTimeMillis() / 1000.0)
            .put("session", sessionId)
            .put("data", JSONObject().put("text", clean))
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
        sessionId = null
        if (updateUi) publish(ConnectionState(status = "Disconnected"))
    }
}
