package com.freefall.android

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit

object GatewayApi {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun loadProviders(
        websocketEndpoint: String,
        accessToken: String,
        callback: (List<String>, String?) -> Unit
    ) {
        val uri = try {
            URI(websocketEndpoint.trim())
        } catch (_: Exception) {
            deliver(callback, emptyList(), "Enter a valid gateway URL first.")
            return
        }

        if (uri.scheme != "wss" || uri.host.isNullOrBlank() ||
            uri.path != "/v1/session" || uri.userInfo != null || uri.query != null) {
            deliver(callback, emptyList(), "Gateway URL must use wss:// and end in /v1/session.")
            return
        }

        if (accessToken.length < 24 || accessToken.any { it.isWhitespace() }) {
            deliver(callback, emptyList(), "Enter the gateway access token first.")
            return
        }

        val apiUrl = URI(
            "https", null, uri.host, uri.port, "/api/providers", null, null
        ).toASCIIString()

        val request = Request.Builder()
            .url(apiUrl)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        client.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                deliver(callback, emptyList(), "Could not load provider choices: ${e.message ?: "network error"}")
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    if (!it.isSuccessful) {
                        val message = when (it.code) {
                            401, 403 -> "Gateway rejected the access token."
                            else -> "Provider request failed (HTTP ${it.code})."
                        }
                        deliver(callback, emptyList(), message)
                        return
                    }

                    try {
                        val body = it.body?.string()
                            ?: throw IllegalStateException("Empty gateway response")
                        val array = JSONObject(body).getJSONArray("providers")
                        val items = buildList {
                            for (index in 0 until array.length()) {
                                val value = array.optString(index).trim()
                                if (value.isNotEmpty()) add(value)
                            }
                        }.distinct()
                        deliver(callback, items, null)
                    } catch (_: Exception) {
                        deliver(callback, emptyList(), "Gateway returned an invalid provider list.")
                    }
                }
            }
        })
    }

    private fun deliver(
        callback: (List<String>, String?) -> Unit,
        providers: List<String>,
        error: String?
    ) {
        mainHandler.post { callback(providers, error) }
    }
}
