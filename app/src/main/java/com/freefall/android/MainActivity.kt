package com.freefall.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale
import android.provider.Settings
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.content.ContextCompat
import android.content.BroadcastReceiver
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    private var pairingLinkCode by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pairingLinkCode = intent?.data
            ?.takeIf { it.scheme == "freefall" && it.host == "pair" }
            ?.getQueryParameter("code").orEmpty()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF8AB4F8),
                background = Color(0xFF0B0D12),
                surface = Color(0xFF151922)
            )) {
                FreefallHome(
                    pairingCode = pairingLinkCode,
                    onPairingCodeConsumed = { pairingLinkCode = "" }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pairingLinkCode = intent.data
            ?.takeIf { it.scheme == "freefall" && it.host == "pair" }
            ?.getQueryParameter("code").orEmpty()
    }
}

private data class ChatLine(val text: String, val fromUser: Boolean)

@Composable
private fun FreefallHome(
    pairingCode: String,
    onPairingCodeConsumed: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var deviceToken by remember { mutableStateOf(DeviceCredentialStore.loadToken(context).orEmpty()) }
    var pairingStatus by remember { mutableStateOf(if (deviceToken.isBlank()) "This phone is not paired." else "This phone is paired securely.") }
    var pairingInProgress by remember { mutableStateOf(false) }
    var connectionState by remember { mutableStateOf(ConnectionState()) }
    var providers by remember { mutableStateOf<List<String>>(emptyList()) }
    var selectedProvider by remember { mutableStateOf("") }
    var providerMenuOpen by remember { mutableStateOf(false) }
    var providerStatus by remember { mutableStateOf("Load the models enabled by your gateway.") }
    var draft by remember { mutableStateOf("") }
    var queuedTask by remember { mutableStateOf("") }
    var voiceListening by remember { mutableStateOf(false) }
    var voiceStatus by remember { mutableStateOf("Voice input is ready when Android speech recognition is available.") }
    var liveVoiceStatus by remember { mutableStateOf("Live Voice is off. Start a session when you are ready.") }
    var liveTranscript by remember { mutableStateOf("") }
    var partialTranscript by remember { mutableStateOf("") }
    var voiceLanguage by remember { mutableStateOf("ur-PK") }
    var speechRecognizerAvailable by remember { mutableStateOf(SpeechRecognizer.isRecognitionAvailable(context)) }
    val speechRecognizer = remember(context) {
        if (SpeechRecognizer.isRecognitionAvailable(context)) SpeechRecognizer.createSpeechRecognizer(context) else null
    }
    var speechEngine by remember { mutableStateOf<TextToSpeech?>(null) }
    var speechOutputReady by remember { mutableStateOf(false) }
    val pendingActions = remember { mutableStateListOf<PendingDeviceAction>() }
    var accessibilityEnabled by remember { mutableStateOf(AccessibilityBridge.isEnabled()) }
    var actionStatus by remember { mutableStateOf("No device action is waiting for approval.") }
    var accessibilityTree by remember { mutableStateOf<List<String>>(emptyList()) }
    var inspectorStatus by remember { mutableStateOf("Screen structure stays on this phone unless you explicitly share it with AI.") }
    var driveMode by remember { mutableStateOf(false) }
    var showDriveConfirm by remember { mutableStateOf(false) }
    var showStructureShareConfirm by remember { mutableStateOf(false) }
    var captureActive by remember { mutableStateOf(false) }
    var captureStatus by remember { mutableStateOf("Screen sharing is off.") }
    var shizukuStatus by remember { mutableStateOf(ShizukuBridge.status()) }
    val shizukuPermissionListener = remember {
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == ShizukuBridge.REQUEST_CODE) {
                shizukuStatus = if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    "Shizuku access granted. Only supported operations will use it."
                } else {
                    "Shizuku access was not granted."
                }
            }
        }
    }
    DisposableEffect(Unit) {
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        onDispose {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                accessibilityEnabled = AccessibilityBridge.isEnabled()
                shizukuStatus = ShizukuBridge.status()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: android.content.Context?, intent: Intent?) {
                if (intent?.action != AndroidScreenCaptureService.ACTION_CAPTURE_STATUS) return
                val active = intent.getBooleanExtra(AndroidScreenCaptureService.EXTRA_CAPTURE_ACTIVE, false)
                captureActive = active
                captureStatus = intent.getStringExtra(AndroidScreenCaptureService.EXTRA_CAPTURE_MESSAGE)
                    ?: if (active) "Screen sharing is active." else "Screen sharing is off."
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, android.content.IntentFilter(AndroidScreenCaptureService.ACTION_CAPTURE_STATUS),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    val chatLines = remember { mutableStateListOf<ChatLine>() }
    val pendingAction = pendingActions.firstOrNull()
    val setupSteps = listOf(
        "1. Pair this phone" to deviceToken.isNotBlank(),
        "2. Enable Accessibility" to accessibilityEnabled,
        "3. Start screen sharing" to captureActive,
        "4. Connect AI gateway" to connectionState.connected
    )
    val setupReadyCount = setupSteps.count { it.second }
    val projectionManager = remember(context) {
        context.getSystemService(android.content.Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
    }
    val capturePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val permissionData = result.data
        if (result.resultCode == Activity.RESULT_OK && permissionData != null) {
            val captureIntent = Intent(context, AndroidScreenCaptureService::class.java).apply {
                action = AndroidScreenCaptureService.ACTION_START
                putExtra(AndroidScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(AndroidScreenCaptureService.EXTRA_RESULT_DATA, permissionData)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(captureIntent)
            else context.startService(captureIntent)
            captureStatus = "Android approved screen capture. Starting the visible sharing service..."
        } else {
            captureActive = false
            captureStatus = "Screen capture was cancelled. Tap Start sharing and approve the Android system prompt."
        }
    }

    val connectionRef = remember { arrayOfNulls<FreefallConnection>(1) }
    val liveVoiceRef = remember { arrayOfNulls<GeminiLiveVoiceController>(1) }
    fun finishAction(action: PendingDeviceAction, ok: Boolean, message: String, error: String? = null) {
        actionStatus = message
        connectionRef[0]?.sendCommandResult(action.id, ok, if (ok) null else error ?: "android_action_failed")
        pendingActions.removeAll { it.id == action.id }
    }
    fun rejectAction(action: PendingDeviceAction, reason: String = "user_declined") {
        finishAction(action, false, "Action rejected.", reason)
    }
    fun approveAction(action: PendingDeviceAction) {
        if (action.mode != "drive") {
            finishAction(action, false, "Action blocked because Drive mode is off.", "drive_mode_not_enabled")
        } else if (action.kind == "open_app" || action.kind == "open_app_name") {
            val callback: (Boolean, String) -> Unit = { ok, message ->
                finishAction(action, ok, message, "android_app_launch_failed")
            }
            if (action.kind == "open_app_name") AccessibilityBridge.openInstalledAppByLabel(context, action.appLabel, callback)
            else AccessibilityBridge.openInstalledApp(context, action.packageName, callback)
        } else if (action.kind == "click_text") {
            if (!accessibilityEnabled) {
                finishAction(action, false, "Enable Freefall Accessibility before approving a label tap.", "accessibility_service_disabled")
            } else {
                AccessibilityBridge.clickVisibleText(action.text) { ok, message ->
                    finishAction(action, ok, message, "android_label_tap_failed")
                }
            }
        } else if (action.kind == "back" || action.kind == "scroll") {
            if (!accessibilityEnabled) {
                finishAction(action, false, "Enable Freefall Accessibility before navigation actions.", "accessibility_service_disabled")
            } else {
                AccessibilityBridge.approve(action) { ok, message ->
                    finishAction(action, ok, message, "android_navigation_failed")
                }
            }
        } else if (!captureActive || connectionRef[0]?.isFrameRecent(action.frameSeq) != true) {
            finishAction(action, false, "Action rejected because its screen frame is no longer current.", "stale_frame")
        } else {
            AccessibilityBridge.approve(action) { ok, message ->
                finishAction(action, ok, message, "android_action_failed")
                accessibilityEnabled = AccessibilityBridge.isEnabled()
            }
        }
    }
    DisposableEffect(speechRecognizer) {
        if (speechRecognizer == null) {
            speechRecognizerAvailable = false
        } else {
            speechRecognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    voiceListening = true
                    voiceStatus = "Listening... speak naturally."
                }
                override fun onBeginningOfSpeech() { voiceStatus = "Hearing your voice..." }
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() { voiceStatus = "Processing speech..." }
                override fun onError(error: Int) {
                    voiceListening = false
                    voiceStatus = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "I could not understand that. Tap the mic and try again."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected. Tap the mic to try again."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
                        else -> "Speech recognition error ($error). Check internet and microphone access."
                    }
                }
                override fun onResults(results: Bundle?) {
                    voiceListening = false
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    partialTranscript = ""
                    if (spoken.isBlank()) {
                        voiceStatus = "No speech was recognized. Try again."
                    } else if (connectionRef[0]?.sendText(spoken) == true) {
                        chatLines.add(ChatLine(spoken, true))
                        voiceStatus = "Voice task sent to Freefall."
                    } else {
                        draft = spoken
                        voiceStatus = "Voice text is ready. Connect the gateway, then tap Send task."
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    partialTranscript = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (partialTranscript.isNotBlank()) voiceStatus = partialTranscript
                }
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
        }
        onDispose { runCatching { speechRecognizer?.cancel() }; runCatching { speechRecognizer?.destroy() } }
    }
    DisposableEffect(context) {
        val engine = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                speechOutputReady = true
            }
        }
        speechEngine = engine
        val urduSupport = engine.setLanguage(Locale.forLanguageTag("ur-PK"))
        if (urduSupport == TextToSpeech.LANG_MISSING_DATA || urduSupport == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.language = Locale.US
        }
        engine.setSpeechRate(1.0f)
        onDispose {
            runCatching { engine.stop() }
            engine.shutdown()
            speechEngine = null
            speechOutputReady = false
        }
    }
    val connection = remember(context) {
        FreefallConnection(
            context = context,
            onState = { newState -> connectionState = newState },
            onAssistantText = { reply ->
                chatLines.add(ChatLine(reply, false))
                val liveVoice = liveVoiceRef[0]
                if (liveVoice?.isActive() == true) {
                    liveVoice.sendContextText(reply)
                } else if (speechOutputReady) {
                    speechEngine?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "freefall-${System.currentTimeMillis()}")
                }
            },
            onPendingAction = onPending@{ action ->
                if (action.confirmedExternalAction) {
                    approveAction(action)
                    return@onPending
                }
                val activityVisible = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                if (!activityVisible && AccessibilityBridge.showApprovalOverlay(
                    action,
                    onApprove = { approveAction(action) },
                    onReject = { rejectAction(action) }
                )) return@onPending
                if (pendingActions.size < 12) pendingActions.add(action)
                else {
                    connectionState = connectionState.copy(status = "Action queue is full. Reject or approve the pending actions.")
                    connectionRef[0]?.sendCommandResult(action.id, false, "android_action_queue_full")
                }
            }
        )
    }

    connectionRef[0] = connection

    fun submitTask(task: String, userConfirmed: Boolean = false): Boolean {
        val clean = task.trim()
        if (clean.isEmpty()) return false
        if (deviceToken.isBlank()) {
            connectionState = connectionState.copy(status = "Pair this phone before sending a task.")
            return false
        }
        if (selectedProvider.isBlank()) {
            connectionState = connectionState.copy(status = "No AI provider is selected. Reload providers and try again.")
            return false
        }
        if (queuedTask.isNotBlank() && queuedTask != clean) {
            connectionState = connectionState.copy(status = "A previous task is still waiting for connection. Retry or finish that task first.")
            return false
        }
        val activeConnection = connectionRef[0] ?: return false
        if (userConfirmed && !connectionState.connected) {
            connectionState = connectionState.copy(status = "Reconnect Freefall before completing the already-confirmed call or message.")
            return false
        }
        if (connectionState.connected && activeConnection.sendText(clean, userConfirmed)) {
            chatLines.add(ChatLine(clean, true))
            if (draft.trim() == clean) draft = ""
            queuedTask = ""
            connectionState = connectionState.copy(status = "Task sent to Freefall.")
            return true
        }
        queuedTask = clean
        connectionState = connectionState.copy(
            status = "Connecting to Freefall brain. Your task will send when the session is ready."
        )
        val metrics = context.resources.displayMetrics
        activeConnection.connect(
            BuildConfig.GATEWAY_WSS_URL,
            deviceToken,
            selectedProvider,
            driveMode,
            metrics.widthPixels,
            metrics.heightPixels,
            metrics.density
        )
        return true
    }

    LaunchedEffect(connectionState.connected) {
        val task = queuedTask.trim()
        if (connectionState.connected && task.isNotEmpty()) {
            if (connection.sendText(task)) {
                chatLines.add(ChatLine(task, true))
                if (draft.trim() == task) draft = ""
                queuedTask = ""
                connectionState = connectionState.copy(status = "Queued task sent to Freefall.")
            } else {
                connectionState = connectionState.copy(
                    status = "Connection became ready, but the queued task could not be sent. Tap Send task to retry."
                )
            }
        }
    }

    val liveVoiceController = remember(deviceToken) {
        GeminiLiveVoiceController(
            context = context,
            onStatus = { status -> liveVoiceStatus = status },
            onTranscript = { transcript -> liveTranscript = transcript },
            onDeviceTask = { task, userConfirmed -> submitTask(task, userConfirmed) }
        )
    }
    liveVoiceRef[0] = liveVoiceController
    DisposableEffect(liveVoiceController) {
        onDispose { liveVoiceController.release() }
    }

    val liveVoicePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) liveVoiceController.start(BuildConfig.GATEWAY_LIVE_WSS_URL, deviceToken)
        else liveVoiceStatus = "Microphone permission is required for Live Voice."
    }

    LaunchedEffect(pairingCode) {
        if (pairingCode.isNotBlank() && deviceToken.isBlank() && !pairingInProgress) {
            pairingInProgress = true
            pairingStatus = "Pairing this phone securely..."
            GatewayApi.pairWithCode(
                pairingCode,
                DeviceCredentialStore.deviceId(context),
                DeviceCredentialStore.deviceName()
            ) { result, error ->
                pairingInProgress = false
                if (error != null || result == null) {
                    pairingStatus = error ?: "Pairing failed."
                } else {
                    DeviceCredentialStore.saveToken(context, result.deviceToken)
                    deviceToken = result.deviceToken
                    pairingStatus = "Paired: ${result.deviceName}. Credential expires in ${result.expiresInDays} days."
                }
                onPairingCodeConsumed()
            }
        } else if (pairingCode.isNotBlank()) {
            onPairingCodeConsumed()
        }
    }

    LaunchedEffect(deviceToken) {
        if (deviceToken.isNotBlank()) {
            providerStatus = "Loading provider choices..."
            GatewayApi.loadProviders(deviceToken) { result, error ->
                if (error != null) {
                    providerStatus = error
                    if (error.contains("Pair this phone again")) {
                        DeviceCredentialStore.clearToken(context)
                        deviceToken = ""
                    }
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
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            connection.disconnect()
            context.stopService(Intent(context, AndroidScreenCaptureService::class.java))
        }
    }

    if (showStructureShareConfirm) {
        AlertDialog(
            onDismissRequest = { showStructureShareConfirm = false },
            title = { Text("Share screen structure with AI?") },
            text = { Text("Only UI element types and interaction flags will be sent. Visible text, content descriptions, and field values are excluded. Do not share if the current app contains information you do not want processed.") },
            confirmButton = {
                TextButton(onClick = {
                    showStructureShareConfirm = false
                    val safeNodes = AccessibilityBridge.currentService()
                        ?.inspectVisibleWindow(includeText = false).orEmpty()
                    val safeSummary = safeNodes.take(60).joinToString("\n")
                    val payload = "Screen structure (visible text and field values excluded):\n" + safeSummary
                    if (safeNodes.isEmpty()) {
                        inspectorStatus = "No screen structure is available. Inspect the current screen again."
                    } else if (connection.sendText(payload)) {
                        chatLines.add(ChatLine("Shared a text-free screen structure snapshot.", true))
                        inspectorStatus = "Text-free screen structure shared with the connected AI session."
                    } else {
                        inspectorStatus = "Could not share. Check that the AI session is connected."
                    }
                }) { Text("Share structure") }
            },
            dismissButton = {
                TextButton(onClick = { showStructureShareConfirm = false }) { Text("Cancel") }
            }
        )
    }

    if (showDriveConfirm) {
        AlertDialog(
            onDismissRequest = { showDriveConfirm = false },
            title = { Text("Enable Drive mode?") },
            text = { Text("Freefall may request screen actions. Nothing will happen automatically: each supported tap or text entry must be approved in this app. You can disconnect or stop screen sharing at any time.") },
            confirmButton = {
                TextButton(onClick = {
                    driveMode = true
                    showDriveConfirm = false
                }) { Text("Enable Drive mode") }
            },
            dismissButton = {
                TextButton(onClick = { showDriveConfirm = false }) { Text("Cancel") }
            }
        )
    }

    Surface(Modifier.fillMaxSize(), color = Color(0xFF0B0D12)) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp),
            verticalArrangement = Arrangement.Top
        ) {
            Text("FREEFALL", color = Color(0xFF8AB4F8), fontSize = 13.sp,
                fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
            Spacer(Modifier.height(10.dp))
            Text("Voice-first Android assistant", color = Color.White, fontSize = 27.sp,
                fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(
                "Connect through an authenticated gateway. Model-provider credentials stay on the backend.",
                color = Color(0xFFADB6C5), fontSize = 14.sp, lineHeight = 21.sp
            )
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF151922))
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Text("Setup permissions and connection", color = Color.White, fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold)
                        Text("$setupReadyCount/4 ready", color = Color(0xFFB9D4FF), fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    setupSteps.forEach { (label, ready) ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(label, color = Color(0xFFCAD5E4), fontSize = 13.sp)
                            Text(
                                if (ready) "Ready" else "Pending",
                                color = if (ready) Color(0xFF9AD7A5) else Color(0xFFFFC27A),
                                fontSize = 12.sp
                            )
                        }
                    }
                    Text(
                        "Shizuku is optional. Approved taps can use Accessibility as a fallback.",
                        color = Color(0xFF8994A5), fontSize = 11.sp, lineHeight = 16.sp
                    )
                }
            }
            Spacer(Modifier.height(22.dp))
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF151922))
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Shizuku system access", color = Color.White,
                        fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Shizuku can provide ADB-level access for supported system operations. It cannot bypass Android screen-capture consent.",
                        color = Color(0xFFADB6C5), fontSize = 12.sp, lineHeight = 18.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(shizukuStatus, color = Color(0xFFB9C7D9), fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                when {
                                    !ShizukuBridge.isRunning() -> {
                                        val launch = context.packageManager
                                            .getLaunchIntentForPackage("moe.shizuku.privileged.api")
                                        if (launch != null) context.startActivity(launch)
                                        else shizukuStatus = "Install Shizuku and start its service first."
                                    }
                                    ShizukuBridge.hasPermission() -> {
                                        shizukuStatus = "Shizuku access is already granted."
                                    }
                                    else -> ShizukuBridge.requestPermission()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Connect Shizuku") }
                        OutlinedButton(
                            onClick = { shizukuStatus = ShizukuBridge.status() },
                            modifier = Modifier.weight(1f)
                        ) { Text("Refresh") }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF151922))
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Permission 2: Android accessibility control", color = Color.White,
                        fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Freefall never executes a received action automatically. Review each supported tap or text entry below and approve it yourself. Password fields are blocked.",
                        color = Color(0xFFADB6C5), fontSize = 12.sp, lineHeight = 18.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        if (accessibilityEnabled) "Accessibility service: enabled" else "Accessibility service: not enabled",
                        color = if (accessibilityEnabled) Color(0xFF9AD7A5) else Color(0xFFFFC27A),
                        fontSize = 13.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Open Android Settings") }
                        OutlinedButton(
                            onClick = { accessibilityEnabled = AccessibilityBridge.isEnabled() },
                            modifier = Modifier.weight(1f)
                        ) { Text("Refresh") }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(onClick = {
                        accessibilityEnabled = AccessibilityBridge.isEnabled()
                        accessibilityTree = AccessibilityBridge.currentService()?.inspectVisibleWindow().orEmpty()
                        inspectorStatus = if (accessibilityTree.isEmpty()) "Enable Accessibility and open an app screen first." else "Showing " + accessibilityTree.size + " visible UI node(s). Password values are hidden."
                    }, enabled = accessibilityEnabled, modifier = Modifier.fillMaxWidth()) { Text("Inspect current screen") }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { showStructureShareConfirm = true },
                        enabled = connectionState.connected && accessibilityEnabled && accessibilityTree.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Share structure with AI") }
                    Text(inspectorStatus, color = Color(0xFFADB6C5), fontSize = 11.sp)
                    if (accessibilityTree.isNotEmpty()) {
                        Surface(color = Color(0xFF10151D), shape = RoundedCornerShape(12.dp)) {
                            Column(Modifier.fillMaxWidth().padding(10.dp)) {
                                accessibilityTree.forEach { node -> Text(node, color = Color(0xFFCAD5E4), fontSize = 10.sp, lineHeight = 14.sp) }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    pendingAction?.let { action ->
                        Surface(
                            color = Color(0xFF202B3B),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text("Action needs your approval", color = Color(0xFFFFD28A),
                                    fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Spacer(Modifier.height(6.dp))
                                Text(action.reviewText(), color = Color.White, fontSize = 13.sp)
                                Spacer(Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { approveAction(action) },
                                        enabled = action.mode == "drive" && (
                                            action.kind in setOf("open_app", "open_app_name") ||
                                            (accessibilityEnabled && action.kind in setOf("click_text", "back", "scroll")) ||
                                            (accessibilityEnabled && captureActive && action.kind in setOf("tap", "type") && action.frameSeq >= 0)
                                        ),
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Approve action") }
                                    OutlinedButton(
                                        onClick = {
                                            val reason = when {
                                                action.kind == "unsupported" -> "unsupported_android_command"
                                                action.mode != "drive" -> "drive_mode_not_enabled"
                                                else -> "user_declined"
                                            }
                                            rejectAction(action, reason)
                                            actionStatus = "Action rejected or unsupported action skipped."
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Reject") }
                                }
                            }
                        }
                    } ?: Text("No pending action.", color = Color(0xFF8994A5), fontSize = 12.sp)
                    if (pendingActions.size > 1) {
                        Text("${pendingActions.size - 1} more action(s) waiting.", color = Color(0xFFADB6C5), fontSize = 11.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(actionStatus, color = Color(0xFFADB6C5), fontSize = 12.sp)
                }
            }

            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF151922))
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text("Secure gateway", color = Color.White, fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Owner credentials stay on Railway. Open the secure owner portal and create a one-time pairing link. This app never asks for or stores the owner key.",
                        color = Color(0xFFADB6C5), fontSize = 13.sp, lineHeight = 19.sp
                    )
                    Spacer(Modifier.height(12.dp))
                    if (deviceToken.isBlank()) {
                        Button(
                            onClick = {
                                val portal = Intent(
                                    Intent.ACTION_VIEW,
                                    android.net.Uri.parse(BuildConfig.GATEWAY_HTTPS_BASE_URL + "/owner")
                                )
                                context.startActivity(portal)
                            },
                            enabled = !pairingInProgress,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Open secure pairing portal") }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (pairingInProgress) "Pairing this phone..." else "After generating the one-time link, tap it to return here and pair automatically.",
                            color = Color(0xFFB9C7D9), fontSize = 12.sp
                        )
                    } else {
                        Text("Device credential is encrypted with Android Keystore.",
                            color = Color(0xFF9AD7A5), fontSize = 12.sp)
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                connection.disconnect()
                                DeviceCredentialStore.clearToken(context)
                                deviceToken = ""
                                providers = emptyList()
                                selectedProvider = ""
                                providerStatus = "Pair this phone to load available models."
                                pairingStatus = "This phone has been unpaired locally."
                            },
                            enabled = !connectionState.connected,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Unpair this phone") }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(pairingStatus, color = Color(0xFFB9C7D9), fontSize = 12.sp)
                    Spacer(Modifier.height(14.dp))
                    OutlinedButton(
                        onClick = {
                            providerStatus = "Loading provider choices..."
                            GatewayApi.loadProviders(deviceToken) { result, error ->
                                if (error != null) {
                                    providerStatus = error
                                    if (error.contains("Pair this phone again")) {
                                        DeviceCredentialStore.clearToken(context)
                                        deviceToken = ""
                                    }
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
                        enabled = deviceToken.isNotBlank(),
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
                                context.stopService(Intent(context, AndroidScreenCaptureService::class.java))
                                captureActive = false
                                captureStatus = "Screen sharing stopped."
                                pendingActions.clear()
                            } else if (selectedProvider.isBlank()) {
                                connectionState = connectionState.copy(
                                    status = "Load and select a provider before connecting."
                                )
                            } else {
                                val metrics = context.resources.displayMetrics
                                connection.connect(
                                    BuildConfig.GATEWAY_WSS_URL, deviceToken, selectedProvider, driveMode,
                                    metrics.widthPixels, metrics.heightPixels, metrics.density
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (connectionState.connected) "Disconnect" else "Connect securely")
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(connectionState.status, color = Color(0xFFB9C7D9), fontSize = 12.sp)
                    if (!connectionState.connected) {
                        Text(
                            if (deviceToken.isBlank()) "Gateway access is not an Android permission. Pair this phone first, load a server-enabled model, then tap Connect securely."
                            else if (selectedProvider.isBlank()) "No model selected. Load provider choices before connecting."
                            else "No Android permission is needed for the gateway. Check the connection message above; this uses your paired device credential and internet access.",
                            color = Color(0xFF8994A5), fontSize = 11.sp, lineHeight = 16.sp
                        )
                    }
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
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Enable Android Drive control", color = Color.White, fontSize = 14.sp)
                            Text("App opening, screen taps and text entry require your approval.",
                                color = Color(0xFFADB6C5), fontSize = 11.sp)
                        }
                        Switch(
                            checked = driveMode,
                            onCheckedChange = { enabled ->
                                if (enabled) showDriveConfirm = true else driveMode = false
                            },
                            enabled = !connectionState.connected
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF151922))
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Screen sharing", color = Color.White, fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text("Screen sharing uses Android's own one-time consent dialog. You can grant it before or after connecting the AI gateway. A visible notification stays active while sharing.",
                        color = Color(0xFFADB6C5), fontSize = 12.sp, lineHeight = 18.sp)
                    Spacer(Modifier.height(10.dp))
                    Text(captureStatus, color = if (captureActive) Color(0xFF9AD7A5) else Color(0xFFADB6C5), fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                captureStatus = "Waiting for Android screen-capture consent..."
                                capturePermissionLauncher.launch(projectionManager.createScreenCaptureIntent())
                            },
                            enabled = !captureActive,
                            modifier = Modifier.weight(1f)
                        ) { Text("Start sharing") }
                        OutlinedButton(
                            onClick = {
                                val stopIntent = Intent(context, AndroidScreenCaptureService::class.java)
                                    .setAction(AndroidScreenCaptureService.ACTION_STOP)
                                context.startService(stopIntent)
                                captureStatus = "Stopping screen sharing..."
                            },
                            enabled = captureActive,
                            modifier = Modifier.weight(1f)
                        ) { Text("Stop sharing") }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF151922))
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Task conversation", color = Color.White, fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(5.dp))
                    Text(
                        "Talk or type naturally. Freefall can answer, open installed apps and help complete tasks. Device actions appear for your approval.",
                        color = Color(0xFFADB6C5), fontSize = 12.sp, lineHeight = 18.sp
                    )
                    Spacer(Modifier.height(12.dp))
                    if (chatLines.isEmpty()) {
                        Text("No messages yet.", color = Color(0xFF8994A5), fontSize = 13.sp)
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(chatLines) { line ->
                                Surface(
                                    color = if (line.fromUser) Color(0xFF20334D) else Color(0xFF202631),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Text(
                                        line.text,
                                        Modifier.fillMaxWidth().padding(12.dp),
                                        color = Color.White, fontSize = 14.sp, lineHeight = 20.sp
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 4,
                        enabled = true,
                        label = { Text("Describe a task") },
                        placeholder = { Text("Ask Freefall to open an app, navigate, or help build something...") }
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val microphonePermissionLauncher = rememberLauncherForActivityResult(
                            ActivityResultContracts.RequestPermission()
                        ) { granted ->
                            if (granted && speechRecognizer != null) {
                                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, voiceLanguage)
                                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak your task to Freefall")
                                }
                                runCatching { speechRecognizer.startListening(intent); voiceListening = true; voiceStatus = "Starting microphone..." }
                                    .onFailure { voiceStatus = "Could not start speech recognition: ${it.message}" }
                            } else voiceStatus = "Microphone permission was not granted."
                        }
                        TextButton(onClick = { voiceLanguage = if (voiceLanguage == "ur-PK") "en-US" else "ur-PK" }) {
                            Text(if (voiceLanguage == "ur-PK") "Urdu" else "English")
                        }
                        OutlinedButton(
                            onClick = {
                                if (voiceListening) {
                                    speechRecognizer?.stopListening()
                                } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, voiceLanguage)
                                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                                        putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak your task to Freefall")
                                    }
                                    runCatching { speechRecognizer?.startListening(intent); voiceListening = true; voiceStatus = "Starting microphone..." }
                                        .onFailure { voiceStatus = "Could not start speech recognition: ${it.message}" }
                                } else microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            enabled = speechRecognizerAvailable,
                            modifier = Modifier.weight(1f)
                        ) { Text(if (voiceListening) "Stop listening" else "Voice input") }
                        Button(
                            onClick = {
                                submitTask(draft)
                            },
                            modifier = Modifier.weight(1f),
                            enabled = draft.isNotBlank() && (
                                queuedTask.isBlank() || (
                                    !connectionState.status.contains("Connecting", ignoreCase = true) &&
                                    !connectionState.status.contains("Waiting for Freefall brain", ignoreCase = true) &&
                                    !connectionState.status.contains("Session established", ignoreCase = true)
                                )
                            )
                        ) {
                            val waiting = queuedTask.isNotBlank() && (
                                connectionState.status.contains("Connecting", ignoreCase = true) ||
                                connectionState.status.contains("Waiting for Freefall brain", ignoreCase = true) ||
                                connectionState.status.contains("Session established", ignoreCase = true)
                            )
                            Text(if (waiting) "Connecting..." else if (queuedTask.isNotBlank()) "Retry task" else "Send task")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            if (liveVoiceController.isActive()) {
                                liveVoiceController.stop()
                            } else if (deviceToken.isBlank()) {
                                liveVoiceStatus = "Pair this phone before starting Live Voice."
                            } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                liveVoiceController.start(BuildConfig.GATEWAY_LIVE_WSS_URL, deviceToken)
                            } else {
                                liveVoicePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (liveVoiceController.isActive()) "Stop Live Voice" else "Start Jarvis Live Voice")
                    }
                    Text(liveVoiceStatus, color = Color(0xFFB9D4FF), fontSize = 12.sp, lineHeight = 17.sp)
                    if (liveTranscript.isNotBlank()) Text(liveTranscript, color = Color(0xFFADB6C5), fontSize = 11.sp, lineHeight = 16.sp)
                    Text(voiceStatus, color = Color(0xFFADB6C5), fontSize = 11.sp, lineHeight = 16.sp)
                    if (partialTranscript.isNotBlank()) Text(partialTranscript, color = Color(0xFFB9D4FF), fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(16.dp))
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill("Protocol v1")
                StatusPill(if (driveMode) "Drive with approval" else "Dry-run")
                StatusPill("WSS")
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "The device credential is encrypted with Android Keystore. Android screen frames use the Freefall v1 media format. App launches, left-taps and focused-field text entry are shown for your approval before execution.",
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