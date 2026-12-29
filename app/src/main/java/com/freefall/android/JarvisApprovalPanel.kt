package com.freefall.android

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val ApprovalCyan = Color(0xFF62E6FF)
private val ApprovalMuted = Color(0xFF9BAFC5)

@Composable
fun JarvisApprovalPanel(
    action: PendingDeviceAction,
    accessibilityReady: Boolean,
    captureReady: Boolean,
    onApprove: () -> Unit,
    onReject: () -> Unit
) {
    val supported = action.kind in setOf("tap", "type", "click_text", "back", "scroll")
    val prerequisites = when {
        action.mode != "drive" -> "Drive mode is not active for this request."
        action.kind in setOf("click_text", "back", "scroll") && !accessibilityReady ->
            "Enable Freefall Accessibility to perform this action."
        action.kind in setOf("tap", "type") && (!captureReady || action.frameSeq < 0) ->
            "A fresh screen capture is required. Restart screen sharing and retry."
        !supported -> "This command is not supported by the Android action engine."
        else -> "Review the requested action before allowing Freefall to execute it."
    }
    val canApprove = action.mode == "drive" && supported
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = Color(0xFF101D2B),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF36546C))
    ) {
        Column(
            Modifier
                .background(Brush.linearGradient(listOf(Color(0xFF18344A), Color(0xFF101D2B), Color(0xFF111827))))
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Surface(shape = CircleShape, color = Color(0xFFFFC477).copy(alpha = 0.14f)) {
                    Text("!", Modifier.padding(horizontal = 11.dp, vertical = 5.dp), color = Color(0xFFFFC477), fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(1f)) {
                    Text("ACTION REVIEW", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
                    Text("Your confirmation is required", color = ApprovalMuted, fontSize = 10.sp)
                }
                Text("PENDING", color = Color(0xFFFFC477), fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            }
            Spacer(Modifier.height(14.dp))
            Text(action.reviewText(), color = Color(0xFFEAF5FF), fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
            Spacer(Modifier.height(10.dp))
            Text(prerequisites, color = ApprovalMuted, fontSize = 11.sp, lineHeight = 16.sp)
            Spacer(Modifier.height(15.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onApprove,
                    enabled = canApprove,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF167E9C),
                        contentColor = Color.White,
                        disabledContainerColor = Color(0xFF263747),
                        disabledContentColor = Color(0xFF71869A)
                    )
                ) { Text("AUTHORIZE", fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp, fontSize = 11.sp) }
                OutlinedButton(
                    onClick = onReject,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(14.dp)
                ) { Text("REJECT", color = Color(0xFFFFA6A6), fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp, fontSize = 11.sp) }
            }
        }
    }
}
