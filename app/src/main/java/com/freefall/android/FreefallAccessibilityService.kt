package com.freefall.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.ArrayDeque
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.text.InputType

data class PendingDeviceAction(
    val id: String,
    val kind: String,
    val mode: String = "dry-run",
    val x: Int = 0,
    val y: Int = 0,
    val text: String = "",
    val rawLine: String = "",
    val frameSeq: Int = -1,
    val packageName: String = "",
    val appLabel: String = "",
    val confirmedExternalAction: Boolean = false
) {
    fun reviewText(): String = when (kind) {
        "tap" -> "Tap screen at x=$x, y=$y (mode: $mode)"
        "type" -> "Type into the currently focused text field: $text (mode: $mode)"
        "open_app" -> "Open installed app: $packageName (mode: $mode)"
        "open_app_name" -> "Open installed app named: $appLabel (mode: $mode)"
        "click_text" -> "Tap the unique visible control or row labelled: $text (mode: $mode)"
        "back" -> "Press Android Back (mode: $mode)"
        "scroll" -> "Scroll action: $rawLine (mode: $mode)"
        else -> "Not supported by the Android client: $rawLine"
    }
}

object AccessibilityBridge {
    @Volatile private var activeService: FreefallAccessibilityService? = null

    internal fun attach(service: FreefallAccessibilityService) { activeService = service }
    internal fun detach(service: FreefallAccessibilityService) {
        if (activeService === service) activeService = null
    }

    fun isEnabled(): Boolean = activeService != null

    fun currentService(): FreefallAccessibilityService? = activeService

    fun showApprovalOverlay(action: PendingDeviceAction, onApprove: () -> Unit, onReject: () -> Unit): Boolean =
        activeService?.showApprovalOverlay(action, onApprove, onReject) ?: false

    fun openInstalledApp(context: android.content.Context, packageName: String, callback: (Boolean, String) -> Unit) {
        if (!packageName.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) {
            callback(false, "App launch rejected: invalid package name.")
            return
        }
        val appLabel = runCatching {
            context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(packageName, 0)).toString()
        }.getOrDefault(packageName)
        if (OpenUltronPilotRules.blocked(packageName, appLabel)) {
            callback(false, "This protected app is outside Freefall's control.")
            return
        }
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            callback(false, "App is not installed or has no launch screen: $packageName")
            return
        }
        try {
            launchIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            callback(true, "Opened $packageName.")
        } catch (error: Exception) {
            callback(false, "Could not open $packageName: ${error.message ?: "Android rejected the launch."}")
        }
    }

    fun openInstalledAppByLabel(context: android.content.Context, label: String, callback: (Boolean, String) -> Unit) {
        val clean = label.trim().take(80)
        if (clean.isBlank() || clean.any { it.isISOControl() }) {
            callback(false, "App launch rejected: invalid app name.")
            return
        }
        val launcher = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        val matches = context.packageManager.queryIntentActivities(launcher, 0).mapNotNull { info ->
            val appLabel = info.loadLabel(context.packageManager).toString()
            val activity = info.activityInfo
            if (appLabel.equals(clean, ignoreCase = true)) appLabel to activity.packageName else null
        }.distinctBy { it.second }
        val selected = when {
            matches.size == 1 -> matches.first()
            matches.size > 1 -> {
                callback(false, "More than one installed app is named $clean. Please use its exact app name.")
                return
            }
            else -> null
        }
        if (selected == null) {
            callback(false, "No installed app with the exact name '$clean' was found.")
            return
        }
        openInstalledApp(context, selected.second, callback)
    }

    fun clickVisibleText(text: String, callback: (Boolean, String) -> Unit) {
        val service = activeService
        if (service == null) callback(false, "Enable Freefall Accessibility in Android Settings first.")
        else service.clickVisibleText(text, callback)
    }

    fun approve(action: PendingDeviceAction, callback: (Boolean, String) -> Unit) {
        val service = activeService
        if (service == null) {
            callback(false, "Enable Freefall Accessibility in Android Settings first.")
            return
        }
        service.performApproved(action, callback)
    }
}

class FreefallAccessibilityService : AccessibilityService() {
    private data class ApprovalRequest(
        val action: PendingDeviceAction,
        val onApprove: () -> Unit,
        val onReject: () -> Unit
    )
    private val approvalQueue = ArrayDeque<ApprovalRequest>()
    private var approvalOverlay: View? = null

    fun showApprovalOverlay(action: PendingDeviceAction, onApprove: () -> Unit, onReject: () -> Unit): Boolean {
        approvalQueue.addLast(ApprovalRequest(action, onApprove, onReject))
        if (approvalOverlay != null) return true
        return showNextApprovalOverlay()
    }

    private fun showNextApprovalOverlay(): Boolean {
        if (approvalOverlay != null) return true
        if (approvalQueue.isEmpty()) return false
        val request = approvalQueue.removeFirst()
        val action = request.action
        val manager = getSystemService(WINDOW_SERVICE) as WindowManager
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(24, 32, 45))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), android.graphics.Color.rgb(92, 122, 160))
            }
            elevation = dp(12).toFloat()
        }
        panel.addView(TextView(this).apply {
            text = "FREEFALL ACTION APPROVAL"
            setTextColor(android.graphics.Color.rgb(160, 195, 245))
            textSize = 12f
        })
        panel.addView(TextView(this).apply {
            text = action.reviewText()
            setTextColor(android.graphics.Color.WHITE)
            textSize = 15f
            setPadding(0, dp(8), 0, dp(10))
        })
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val approve = Button(this).apply {
            text = "Approve"
            isEnabled = action.mode == "drive" && action.kind in setOf("tap", "type", "open_app", "open_app_name", "click_text", "back", "scroll")
            setOnClickListener {
                removeCurrentApprovalOverlay()
                request.onApprove()
                showNextApprovalOverlay()
            }
        }
        val reject = Button(this).apply {
            text = "Reject"
            setOnClickListener {
                removeCurrentApprovalOverlay()
                request.onReject()
                showNextApprovalOverlay()
            }
        }
        buttons.addView(approve, LinearLayout.LayoutParams(0, dp(48), 1f))
        buttons.addView(reject, LinearLayout.LayoutParams(0, dp(48), 1f))
        panel.addView(buttons)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(36)
        }
        try {
            manager.addView(panel, params)
            approvalOverlay = panel
            return true
        } catch (_: Exception) {
            approvalQueue.addFirst(request)
            return false
        }
    }

    private fun removeCurrentApprovalOverlay() {
        val old = approvalOverlay ?: return
        approvalOverlay = null
        runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(old) }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityBridge.attach(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        removeCurrentApprovalOverlay()
        approvalQueue.clear()
        AccessibilityBridge.detach(this)
        super.onDestroy()
    }

    fun inspectVisibleWindow(maxNodes: Int = 60, includeText: Boolean = true): List<String> {
        val root = rootInActiveWindow ?: return listOf("No active accessibility window is available.")
        val rows = ArrayList<String>()
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || rows.size >= maxNodes || depth > 6) return
            val indent = "  ".repeat(depth)
            val className = node.className?.toString()?.substringAfterLast('.') ?: "View"
            val label = if (!includeText) "" else when {
                node.isPassword -> "[password field hidden]"
                node.text?.isNotBlank() == true -> node.text.toString().replace(Regex("\\s+"), " ").take(90)
                node.contentDescription?.isNotBlank() == true -> node.contentDescription.toString().replace(Regex("\\s+"), " ").take(90)
                else -> ""
            }
            val flags = buildList {
                if (node.isClickable) add("clickable")
                if (node.isEditable) add("editable")
                if (node.isFocused) add("focused")
                if (node.isScrollable) add("scrollable")
            }.joinToString(",")
            val description = if (label.isNotBlank()) ": " + label else ""
            val state = if (flags.isNotBlank()) " [" + flags + "]" else ""
            rows.add(indent + className + description + state)
            for (index in 0 until node.childCount) visit(node.getChild(index), depth + 1)
        }
        visit(root, 0)
        return rows
    }

    internal fun clickVisibleText(text: String, callback: (Boolean, String) -> Unit) {
        val targetLabel = text.trim().take(100)
        if (targetLabel.isBlank() || targetLabel.any { it.isISOControl() }) {
            callback(false, "Label tap rejected: invalid visible label.")
            return
        }
        val root = rootInActiveWindow
        if (root == null) {
            callback(false, "Label tap failed: no active app window is available.")
            return
        }
        val foregroundPackage = root.packageName?.toString().orEmpty()
        val appLabel = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(foregroundPackage, 0)).toString()
        }.getOrDefault(foregroundPackage)
        if (OpenUltronPilotRules.blocked(foregroundPackage, appLabel)) {
            callback(false, "This protected app is outside Freefall's control.")
            return
        }

        // Adapted from OpenUltron PilotService.readOnce()/walk(): inspect the actual
        // visible accessibility tree instead of relying only on Android's text search.
        val matches = ArrayList<AccessibilityNodeInfo>()
        fun collect(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 24 || !node.isVisibleToUser) return
            val ownText = node.text?.toString()?.trim().orEmpty()
            val description = node.contentDescription?.toString()?.trim().orEmpty()
            if (ownText.equals(targetLabel, true) || description.equals(targetLabel, true)) {
                var actionable: AccessibilityNodeInfo? = node
                var parentDepth = 0
                while (actionable != null && !actionable.isClickable && parentDepth < 6) {
                    actionable = actionable.parent
                    parentDepth++
                }
                val chosen = actionable ?: node
                val bounds = android.graphics.Rect().also(chosen::getBoundsInScreen)
                if (!bounds.isEmpty) matches.add(chosen)
            }
            for (index in 0 until node.childCount) collect(node.getChild(index), depth + 1)
        }
        collect(root, 0)

        val candidates = matches.distinctBy { node ->
            val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
            "${node.viewIdResourceName}|$bounds|${node.text}|${node.contentDescription}"
        }
        if (candidates.isEmpty()) {
            callback(false, "No exact visible label '$targetLabel' was found in the current app.")
            return
        }
        if (candidates.size != 1) {
            callback(false, "More than one visible item matches '$targetLabel'. Use a more specific label.")
            return
        }

        val target = candidates.single()
        if (!target.refresh() || !target.isVisibleToUser) {
            callback(false, "The '$targetLabel' control changed before it could be tapped. Please try again.")
            return
        }
        val beforeBounds = android.graphics.Rect().also(target::getBoundsInScreen)
        val beforeState = listOf(target.isChecked, target.isSelected, target.isEnabled, target.text?.toString())
        val clicked = target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (clicked) {
            callback(true, "Approved tap on '$targetLabel' completed.")
            return
        }

        // Adapted from OpenUltron PilotService.push(): if the accessibility click is
        // rejected, fall back to a real accessibility gesture on the same control.
        val bounds = android.graphics.Rect().also(target::getBoundsInScreen)
        if (bounds.isEmpty || beforeBounds.isEmpty) {
            callback(false, "The '$targetLabel' control has no usable screen bounds.")
            return
        }
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                callback(true, "Approved tap on '$targetLabel' completed using an accessibility gesture.")
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                callback(false, "Android cancelled the tap on '$targetLabel'.")
            }
        }, null)
        if (!accepted) {
            val afterState = listOf(target.isChecked, target.isSelected, target.isEnabled, target.text?.toString())
            callback(false, if (afterState != beforeState) "The control changed, but Android rejected the tap gesture." else "Android rejected both the accessibility click and gesture for '$targetLabel'.")
        }
    }

    internal fun performApproved(action: PendingDeviceAction, callback: (Boolean, String) -> Unit) {
        if (action.mode != "drive") {
            callback(false, "Action blocked: Android control requires an explicitly enabled Drive session.")
            return
        }
        when (action.kind) {
            "tap" -> {
                val dm = resources.displayMetrics
                if (action.x !in 0 until dm.widthPixels || action.y !in 0 until dm.heightPixels) {
                    callback(false, "Tap rejected: coordinates are outside the current screen.")
                    return
                }
                if (ShizukuBridge.hasPermission()) {
                    ShizukuBridge.runApprovedTap(this, action.x, action.y, callback)
                    return
                }
                val path = Path().apply { moveTo(action.x.toFloat(), action.y.toFloat()) }
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0, 90))
                    .build()
                val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        callback(true, "Approved tap completed.")
                    }
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        callback(false, "Android cancelled the tap.")
                    }
                }, null)
                if (!accepted) callback(false, "Android did not accept the tap gesture.")
            }
            "back" -> {
                val performed = performGlobalAction(GLOBAL_ACTION_BACK)
                callback(performed, if (performed) "Approved Android Back action completed." else "Android could not perform Back.")
            }
            "scroll" -> {
                val root = rootInActiveWindow
                if (root == null) {
                    callback(false, "Scroll failed: no active app window is available.")
                    return
                }
                var scrollable: AccessibilityNodeInfo? = null
                fun findScrollable(node: AccessibilityNodeInfo?) {
                    if (node == null || scrollable != null) return
                    if (node.isVisibleToUser && node.isScrollable) { scrollable = node; return }
                    for (index in 0 until node.childCount) findScrollable(node.getChild(index))
                }
                findScrollable(root)
                val target = scrollable
                if (target == null) {
                    callback(false, "Scroll failed: no visible scrollable area was found.")
                } else {
                    val forward = action.rawLine.trim().endsWith("down", ignoreCase = true)
                    val operation = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    val moved = target.performAction(operation)
                    if (moved) {
                        callback(true, "Approved scroll completed.")
                    } else {
                        val bounds = android.graphics.Rect().also(target::getBoundsInScreen)
                        val fromY = if (forward) bounds.bottom - bounds.height() / 4 else bounds.top + bounds.height() / 4
                        val toY = if (forward) bounds.top + bounds.height() / 4 else bounds.bottom - bounds.height() / 4
                        val path = Path().apply {
                            moveTo(bounds.exactCenterX(), fromY.toFloat())
                            lineTo(bounds.exactCenterX(), toY.toFloat())
                        }
                        val gesture = GestureDescription.Builder()
                            .addStroke(GestureDescription.StrokeDescription(path, 0, 500))
                            .build()
                        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                callback(true, "Approved scroll completed using an accessibility swipe.")
                            }
                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                callback(false, "Android cancelled the scroll gesture.")
                            }
                        }, null)
                        if (!accepted) callback(false, "Android did not accept the scroll action.")
                    }
                }
            }
            "type" -> {
                val root = rootInActiveWindow
                val field = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (field == null || !field.isEditable) {
                    callback(false, "Typing blocked: no focused editable field was found.")
                    return
                }
                val variation = field.inputType and InputType.TYPE_MASK_VARIATION
                if (field.isPassword ||
                    variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) {
                    callback(false, "Typing blocked in password fields.")
                    return
                }
                if (action.text.isEmpty() || action.text.length > 2000) {
                    callback(false, "Typing blocked: text must contain 1 to 2,000 characters.")
                    return
                }
                val current = field.text?.toString().orEmpty()
                if (OpenUltronPilotRules.secretField(field.contentDescription?.toString().orEmpty(), field.viewIdResourceName.orEmpty())) {
                    callback(false, "Typing blocked in a field that appears to contain a code or secret.")
                    return
                }
                if (!OpenUltronPilotRules.typable(action.text)) {
                    callback(false, "Typing blocked because the text resembles payment-card data.")
                    return
                }
                val selectionStart = field.textSelectionStart.takeIf { it >= 0 }?.coerceAtMost(current.length)
                    ?: current.length
                val selectionEnd = field.textSelectionEnd.takeIf { it >= 0 }?.coerceAtMost(current.length)
                    ?: selectionStart
                val from = minOf(selectionStart, selectionEnd)
                val to = maxOf(selectionStart, selectionEnd)
                val updated = current.substring(0, from) + action.text + current.substring(to)
                val args = android.os.Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
                }
                val changed = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                if (changed) {
                    val cursor = from + action.text.length
                    val selection = android.os.Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
                    }
                    field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection)
                }
                callback(changed, if (changed) "Approved text inserted at the focused field selection." else "Android could not insert text.")
            }
            else -> callback(false, "Unsupported action. Only tap and focused-field typing are allowed.")
        }
    }
}
