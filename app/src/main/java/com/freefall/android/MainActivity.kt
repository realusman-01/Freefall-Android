package com.freefall.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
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
    var status by remember { mutableStateOf("Backend not configured") }

    Surface(Modifier.fillMaxSize(), color = Color(0xFF0B0D12)) {
        Column(
            Modifier.fillMaxSize().padding(22.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text("FREEFALL", color = Color(0xFF8AB4F8), fontSize = 13.sp,
                fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
            Spacer(Modifier.height(10.dp))
            Text("Your Android client", color = Color.White, fontSize = 30.sp,
                fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(
                "Connect to your own Freefall brain. Provider credentials stay on the backend, never inside this APK.",
                color = Color(0xFFADB6C5), fontSize = 14.sp, lineHeight = 21.sp
            )
            Spacer(Modifier.height(24.dp))
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF151922))
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text("Brain connection", color = Color.White, fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text("Use a secure WSS address ending in /v1/session.",
                        color = Color(0xFFADB6C5), fontSize = 13.sp)
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = endpoint,
                        onValueChange = { endpoint = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Freefall WSS endpoint") },
                        placeholder = { Text("wss://your-server.example/v1/session") }
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            status = if (endpoint.startsWith("wss://") &&
                                endpoint.endsWith("/v1/session")) {
                                "Address format looks valid. Connection support is not implemented yet."
                            } else {
                                "Enter a secure wss:// address ending in /v1/session."
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Check address") }
                    Spacer(Modifier.height(10.dp))
                    Text(status, color = Color(0xFFB9C7D9), fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill("Protocol v1")
                StatusPill("Dry-run first")
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "Provider selection will be loaded from the connected Freefall brain. No provider API key is requested by this app.",
                color = Color(0xFF8994A5), fontSize = 12.sp, lineHeight = 18.sp
            )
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
