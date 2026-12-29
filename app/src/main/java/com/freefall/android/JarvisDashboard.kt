package com.freefall.android

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val CoreCyan = Color(0xFF53DFFF)
private val CoreBlue = Color(0xFF548BFF)
private val MutedText = Color(0xFF91A5BC)

@Composable
fun JarvisDashboard(
    connected: Boolean,
    driveEnabled: Boolean,
    liveActive: Boolean,
    readyCount: Int,
    pendingCount: Int,
    modelName: String
) {
    val pulse = rememberInfiniteTransition(label = "freefall-core")
    val pulseScale by pulse.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(1900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "core-pulse"
    )
    val ringRotation by pulse.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(18000)),
        label = "core-ring"
    )
    val status = when {
        liveActive -> "LIVE VOICE ACTIVE"
        connected -> "SYSTEM ONLINE"
        else -> "STANDBY MODE"
    }
    val statusColor = if (connected || liveActive) CoreCyan else Color(0xFFFFC477)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(30.dp),
        color = Color(0xFF0D1724),
        tonalElevation = 8.dp
    ) {
        Column(
            modifier = Modifier
                .background(Brush.linearGradient(listOf(Color(0xFF12263A), Color(0xFF0D1724), Color(0xFF111827))))
                .border(1.dp, Color(0xFF29445D), RoundedCornerShape(30.dp))
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("FREEFALL", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                    Text("PERSONAL AI SYSTEM", color = MutedText, fontSize = 9.sp, letterSpacing = 2.sp)
                }
                Surface(shape = RoundedCornerShape(50), color = statusColor.copy(alpha = 0.12f)) {
                    Row(modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).background(statusColor, CircleShape))
                        Text(status, modifier = Modifier.padding(start = 7.dp), color = statusColor, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(178.dp)) {
                Box(
                    Modifier.size(170.dp).rotate(ringRotation)
                        .border(1.dp, CoreCyan.copy(alpha = 0.35f), CircleShape)
                        .padding(8.dp)
                        .border(1.dp, CoreBlue.copy(alpha = 0.38f), CircleShape)
                )
                Box(
                    Modifier.size((126 * pulseScale).dp)
                        .background(Brush.radialGradient(listOf(Color(0xFF6DEBFF).copy(alpha = 0.28f), Color(0xFF2867B9).copy(alpha = 0.16f), Color.Transparent)), CircleShape)
                        .border(1.dp, CoreCyan.copy(alpha = 0.65f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier.size(76.dp)
                            .background(Brush.radialGradient(listOf(Color(0xFF8AF4FF), Color(0xFF237ACB), Color(0xFF102B54))), CircleShape)
                            .border(1.dp, Color(0xFFB8F7FF).copy(alpha = 0.75f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("F", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Light)
                    }
                }
                Box(Modifier.size(8.dp).alpha(0.9f).background(CoreCyan, CircleShape).align(Alignment.TopCenter))
                Box(Modifier.size(5.dp).background(CoreBlue, CircleShape).align(Alignment.BottomEnd))
            }
            Text("J.A.R.V.I.S. INTERFACE", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
            Text(
                if (liveActive) "Listening for your next instruction" else if (connected) "AI gateway connected and ready" else "Awaiting secure system connection",
                color = MutedText, fontSize = 11.sp
            )
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusTile("GATEWAY", if (connected) "CONNECTED" else "OFFLINE", connected, Modifier.weight(1f))
                StatusTile("DRIVE", if (driveEnabled) "ARMED" else "LOCKED", driveEnabled, Modifier.weight(1f))
                StatusTile("VOICE", if (liveActive) "LIVE" else "READY", liveActive, Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("SYSTEM READINESS", color = MutedText, fontSize = 9.sp, letterSpacing = 1.5.sp)
                Text("$readyCount / 4", color = CoreCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(4) { index ->
                    Box(Modifier.weight(1f).height(4.dp).background(if (index < readyCount) CoreCyan else Color(0xFF26384A), RoundedCornerShape(5.dp)))
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("ACTIVE MODEL", color = MutedText, fontSize = 9.sp)
                Text(modelName.ifBlank { "NOT SELECTED" }, color = Color(0xFFD5E8FF), fontSize = 9.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
            if (pendingCount > 0) {
                Spacer(Modifier.height(10.dp))
                Text("$pendingCount ACTION${if (pendingCount == 1) "" else "S"} AWAITING YOUR APPROVAL", color = Color(0xFFFFC477), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            }
        }
    }
}

@Composable
private fun StatusTile(label: String, value: String, active: Boolean, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(13.dp),
        color = Color(0xFF17283A),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF2A4259))
    ) {
        Column(Modifier.padding(vertical = 10.dp, horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, color = MutedText, fontSize = 8.sp, letterSpacing = 1.sp)
            Spacer(Modifier.height(3.dp))
            Text(value, color = if (active) CoreCyan else Color(0xFFB7C4D4), fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
    }
}
