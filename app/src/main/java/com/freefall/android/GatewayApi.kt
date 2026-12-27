package com.freefall.android

import android.os.Handler
import android.os.Looper
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class DevicePairingResult(
    val deviceToken: String,
    val deviceId: String,
    val deviceName: String,
    val expiresInDays: Int
)

object GatewayApi {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun pairWithCode(
        pairingCode: String,
        deviceId: String,
        deviceName: String,
        callback: (DevicePairingResult?, String?) -> Unit
    ) {
        if (pairingCode.length < 16 || pairingCode.length > 128 || pairingCode.any { it.isWhitespace() }) {
            deliverPair(callback, null, "The one-time pairing link is invalid.")
            return
        }
        val body = JSONObject()
            .put("pairing_code", pairingCode)
            .put("device_id", deviceId)
            .put("device_name", deviceName)
            .toString()
            .toRequestBody(jsonType)
        val request = Request.Builder()
            .url(BuildConfig.GATEWAY_HTTPS_BASE_URL + "/api/pair")
            .post(body)
            .build()

        client.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                deliverPair(callback, null, "Pairing request failed: ${e.message ?: "network error"}")
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    if (!it.isSuccessful) {
                        val message = when (it.code) {
                            401, 403 -> "This pairing link has expired or was already used. Generate a new one."
                            else -> "Pairing failed (HTTP ${it.code})."
                        }
                        deliverPair(callback, null, message)
                        return
                    }
                    try {
                        val data = JSONObject(it.body?.string() ?: error("Empty response"))
                        val result = DevicePairingResult(
                            deviceToken = data.getString("device_token"),
                            deviceId = data.getString("device_id"),
                            deviceName = data.getString("device_name"),
                            expiresInDays = data.optInt("expires_in_days", 90)
                        )
                        deliverPair(callback, result, null)
                    } catch (_: Exception) {
                        deliverPair(callback, null, "Gateway returned an invalid pairing response.")
                    }
                }
            }
        })
    }

    fun loadProviders(
        accessToken: String,
        callback: (List<String>, String?) -> Unit
    ) {
        if (accessToken.length < 24 || accessToken.any { it.isWhitespace() }) {
            deliverProviders(callback, emptyList(), "Pair this device first.")
            return
        }
        val request = Request.Builder()
            .url(BuildConfig.GATEWAY_HTTPS_BASE_URL + "/api/providers")
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        client.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                deliverProviders(callback, emptyList(), "Could not load provider choices: ${e.message ?: "network error"}")
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    if (!it.isSuccessful) {
                        val message = when (it.code) {
                            401, 403 -> "Device pairing expired or was rejected. Pair this phone again."
                            else -> "Provider request failed (HTTP ${it.code})."
                        }
                        deliverProviders(callback, emptyList(), message)
                        return
                    }
                    try {
                        val data = JSONObject(it.body?.string() ?: error("Empty response"))
                        val array = data.getJSONArray("providers")
                        val items = buildList {
                            for (index in 0 until array.length()) {
                                val value = array.optString(index).trim()
                                if (value.isNotEmpty()) add(value)
                            }
                        }.distinct()
                        deliverProviders(callback, items, null)
                    } catch (_: Exception) {
                        deliverProviders(callback, emptyList(), "Gateway returned an invalid provider list.")
                    }
                }
            }
        })
    }

    private fun deliverPair(
        callback: (DevicePairingResult?, String?) -> Unit,
        result: DevicePairingResult?,
        error: String?
    ) {
        mainHandler.post { callback(result, error) }
    }

    private fun deliverProviders(
        callback: (List<String>, String?) -> Unit,
        providers: List<String>,
        error: String?
    ) {
        mainHandler.post { callback(providers, error) }
    }
}
