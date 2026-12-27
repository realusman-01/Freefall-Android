package com.freefall.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF8AB4F8),
                background = Color(0xFF0B0D12),
                surface = Color(0xFF151922)
            )) { FreefallHome() }
        }
    }
}

@Composable
private fun FreefallHome() {
    var endpoint by remember { mutableStateOf("") }
    var accessToken by remember { mutableStateOf("") }
    var connectionState by remember { mutableStateOf(ConnectionState()) }
    var providers by remember { mutableStateOf<List<String>>(emptyList()) }
    var selectedProvider by remember { mutableStateOf("") }
    var providerMenuOpen by remember { mutableStateOf(false) }
    var providerStatus by remember { mutableStateOf("Load the models enabled by your gateway.") }

    val connection = remember {
        FreefallConnection { newState -> connectionState = newState }
    }

    DisposableEffect(Unit) {
        onDispose { connection.disconnect() }
    }

    Surface(Modifier.fillMaxSize(), color = Color(0xFF0B0D12)) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp),
            verticalArrangement = Arrangement.Top
        ) {
            Text("FREEFALL", color = Color(0xFF8AB4F8), fontSize = 13.sp,
                fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
            Spacer(Modifier.height(10.dp))
            Text("Android client", color = Color.White, fontSize = 30.sp,
                fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(
                "Connect through an authenticated gateway. Model-provider credentials stay on the backend.",
                color = Color(0xFFADB6C5), fontSize = 14.sp, lineHeight = 21.sp
            )
            Spacer(Modifier.height(22.dp))
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF151922))
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text("Secure gateway", color = Color.White, fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text("Use your gateway HTTPS/WSS address.",
                        color = Color(0xFFADB6C5), fontSize = 13.sp)
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = endpoint,
                        onValueChange = { endpoint = it.trim() },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Gateway WSS URL") },
                        placeholder = { Text("wss://example.com/v1/session") }
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = accessToken,
                        onValueChange = { accessToken = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text("Gateway access token") }
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = {
                            providerStatus = "Loading provider choices..."
                            GatewayApi.loadProviders(endpoint, accessToken) { result, error ->
                                if (error != null) {
                                    providerStatus = error
                                } else {
                                    providers = result
                                    if (selectedProvider !in result) {
                                        selectedProvider = result.firstOrNull().orEmpty()
                                    }
                                    providerStatus = if (result.isEmpty()) {
                                        "No providers are enabled on this gateway."
                                    } else {
                                        "${result.size} server-enabled model choice(s) loaded."
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Load provider choices") }
                    Spacer(Modifier.height(6.dp))
                    Text(providerStatus, color = Color(0xFF8994A5), fontSize = 12.sp)
                    if (providers.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Box {
                            OutlinedButton(
                                onClick = { providerMenuOpen = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(if (selectedProvider.isBlank()) "Choose model" else selectedProvider)
                            }
                            DropdownMenu(
                                expanded = providerMenuOpen,
                                onDismissRequest = { providerMenuOpen = false }
                            ) {
                                providers.forEach { spec ->
                                    DropdownMenuItem(
                                        text = { Text(spec) },
                                        onClick = {
                                            selectedProvider = spec
                                            providerMenuOpen = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = {
                            if (connectionState.connected) {
                                connection.disconnect()
                            } else if (selectedProvider.isBlank()) {
                                connectionState = connectionState.copy(
                                    status = "Load and select a provider before connecting."
                                )
                            } else {
                                connection.connect(endpoint, accessToken, selectedProvider)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (connectionState.connected) "Disconnect" else "Connect securely")
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(connectionState.status, color = Color(0xFFB9C7D9), fontSize = 12.sp)
                    if (connectionState.brain.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text("Brain: ${connectionState.brain}", color = Color.White, fontSize = 13.sp)
                    }
                    if (connectionState.provider.isNotBlank()) {
                        Text("Active model: ${connectionState.provider}",
                            color = Color(0xFFB9D4FF), fontSize = 13.sp)
                    }
                    if (connectionState.decider.isNotBlank()) {
                        Text("Decision model: ${connectionState.decider}",
                            color = Color(0xFFADB6C5), fontSize = 12.sp)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill("Protocol v1")
                StatusPill("Dry-run only")
                StatusPill("WSS")
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "The access token stays in memory only. This version tests the authenticated session handshake. It does not capture the screen or send computer-control commands.",
                color = Color(0xFF8994A5), fontSize = 12.sp, lineHeight = 18.sp
            )
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
private fun StatusPill(label: String) {
    Surface(color = Color(0xFF1C2A3D), shape = RoundedCornerShape(50)) {
        Text(label, Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            color = Color(0xFFB9D4FF), fontSize = 11.sp,
            fontWeight = FontWeight.Medium)
    }
}
