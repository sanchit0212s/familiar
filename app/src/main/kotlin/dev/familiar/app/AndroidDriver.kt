package dev.familiar.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.DownloadManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import dev.familiar.core.PhoneDriver
import dev.familiar.core.ToolResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Drives the real phone. Looking and touching go through the accessibility
 * service; everything else uses ordinary Android APIs.
 *
 * Positions the agent sees are in "screenshot pixels": the real screen scaled so
 * its long edge is at most [LONG_EDGE]. Everything is converted at this boundary.
 */
class AndroidDriver(private val app: Context) : PhoneDriver {

    /** One numbered thing on screen. Bounds are the visible part, in real pixels. */
    private class Element(val node: AccessibilityNodeInfo, val bounds: Rect)

    @Volatile
    private var elements: List<Element> = emptyList()
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null

    /** Set when an action is expected to bring up a new window; settle() then waits for it. */
    @Volatile
    private var awaitingWindowSince = 0L

    /** True when that window is a freshly started activity, which earns more patience. */
    @Volatile
    private var awaitingLaunch = false

    /** The app that was in front when a launch began, so settle() can tell when it has left. */
    @Volatile
    private var launchedFrom: String? = null

    @Volatile
    private var ttsReady = false

    private fun service(): ControlService = ControlService.instance
        ?: throw IllegalStateException(
            "Familiar's accessibility service is switched off, so the screen cannot be read or touched. " +
                "On the phone: Settings > Accessibility > Familiar > turn on."
        )

    // ---------------------------------------------------------------- geometry

    private fun realSize(): Point {
        val point = Point()
        val context: Context = ControlService.instance ?: app
        @Suppress("DEPRECATION")
        (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(point)
        return point
    }

    private fun scale(): Float {
        val size = realSize()
        return min(1f, LONG_EDGE.toFloat() / max(size.x, size.y))
    }

    private fun toReal(value: Int, limit: Int): Float = (value / scale()).coerceIn(1f, (limit - 2).toFloat())

    private fun toShot(value: Int): Int = (value * scale()).roundToInt()

    // ----------------------------------------------------------------- looking

    override fun observe(image: Boolean): ToolResult {
        // Between two screens there is a moment with nothing to read; give it a few tries.
        var reading = observeOnce(image)
        var tries = 0
        while (elements.isEmpty() && tries < 4) {
            Thread.sleep(400)
            reading = observeOnce(image)
            tries++
        }
        return reading
    }

    private fun observeOnce(image: Boolean): ToolResult {
        val service = service()
        val size = realSize()
        val text = StringBuilder()
        val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val keyguard = app.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

        val windows = try { service.windows } catch (e: Exception) { emptyList<AccessibilityWindowInfo>() }
        val keyboardUp = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val foreground = try { service.rootInActiveWindow?.packageName?.toString() } catch (e: Exception) { null }

        text.append("Screen ${toShot(size.x)}x${toShot(size.y)}")
        text.append(" | app: ${foreground ?: "unknown"}")
        ControlService.lastActivity?.let { text.append(" | activity: ${it.substringAfterLast('.')}") }
        text.append(" | keyboard: ${if (keyboardUp) "shown" else "hidden"}")
        if (!power.isInteractive) text.append(" | SCREEN IS OFF (key wake)")
        else if (keyguard.isKeyguardLocked) text.append(" | LOCK SCREEN (swipe up to unlock)")
        text.append('\n')

        val found = ArrayList<Element>()
        val screen = Rect(0, 0, size.x, size.y)
        var listed = 0
        for (window in windows) {
            val root = try { window.root } catch (e: Exception) { null } ?: continue
            val before = found.size
            val block = StringBuilder()
            walk(root, false, found, block, screen, 0)
            if (found.size > before) {
                text.append("-- ${windowName(window)} --\n").append(block)
                listed++
            }
        }
        if (listed == 0) {
            // Some screens expose no window list; fall back to the active window.
            val root = try { service.rootInActiveWindow } catch (e: Exception) { null }
            if (root != null) walk(root, false, found, text, screen, 0)
        }
        if (found.isEmpty()) text.append("(No readable elements. Use the picture and coordinates.)\n")
        if (found.size >= MAX_ELEMENTS) text.append("(List cut at $MAX_ELEMENTS elements; scroll to see more.)\n")
        elements = found

        var jpeg: ByteArray? = null
        if (image) {
            try {
                val bitmap = Capture.bitmap(service)
                jpeg = encode(bitmap, scale(), 72)
                bitmap.recycle()
            } catch (e: Exception) {
                text.append("(No picture: ${e.message})\n")
            }
        }
        return ToolResult(text.toString().trimEnd(), jpeg)
    }

    private fun windowName(window: AccessibilityWindowInfo): String {
        val kind = when (window.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> "app window"
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "keyboard"
            AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "overlay"
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "split divider"
            else -> "window"
        }
        val title = window.title?.toString()?.takeIf { it.isNotBlank() }
        return if (title != null) "$kind: $title" else kind
    }

    private fun ownLabel(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return if (node.text.isNullOrEmpty()) "" else "(hidden password)"
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) return if (node.isShowingHintText) "hint: $text" else text
        return node.contentDescription?.toString()?.trim().orEmpty()
    }

    /** Joins the text beneath a node, for buttons whose label lives in their children. */
    private fun gatherLabel(node: AccessibilityNodeInfo, into: StringBuilder, depth: Int) {
        if (depth > 6 || into.length > LABEL_LIMIT) return
        for (i in 0 until node.childCount) {
            val child = try { node.getChild(i) } catch (e: Exception) { null } ?: continue
            if (!child.isVisibleToUser) continue
            val label = ownLabel(child)
            if (label.isNotEmpty()) {
                if (into.isNotEmpty()) into.append(" | ")
                into.append(label)
            }
            gatherLabel(child, into, depth + 1)
        }
    }

    private fun walk(
        node: AccessibilityNodeInfo,
        textCovered: Boolean,
        out: MutableList<Element>,
        text: StringBuilder,
        screen: Rect,
        depth: Int,
    ) {
        if (depth > 70 || out.size >= MAX_ELEMENTS) return
        if (!node.isVisibleToUser) return
        var covered = textCovered
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val onScreen = bounds.intersect(screen) && bounds.width() > 1 && bounds.height() > 1
        if (onScreen) {
            val interactive = node.isClickable || node.isLongClickable || node.isEditable || node.isScrollable || node.isCheckable
            var label = ownLabel(node)
            if (interactive && label.isEmpty() && !node.isScrollable && !node.isEditable) {
                val gathered = StringBuilder()
                gatherLabel(node, gathered, 0)
                label = gathered.toString()
                // Only hide the children's own lines when the joined label kept all of their text.
                if (label.isNotEmpty() && label.length <= LABEL_LIMIT) covered = true
            }
            val worthListing = interactive || (label.isNotEmpty() && !textCovered)
            if (worthListing) {
                val index = out.size
                out.add(Element(node, Rect(bounds)))
                text.append('[').append(index).append("] ")
                text.append(node.className?.toString()?.substringAfterLast('.') ?: "View")
                if (label.isNotEmpty()) text.append(" \"").append(clip(label)).append('"')
                text.append(" (").append(toShot(bounds.centerX())).append(',').append(toShot(bounds.centerY())).append(')')
                if (node.isClickable) text.append(" click")
                if (node.isLongClickable) text.append(" long")
                if (node.isEditable) text.append(" edit")
                if (node.isScrollable) {
                    text.append(" scroll[")
                        .append(toShot(bounds.left)).append(',').append(toShot(bounds.top)).append(',')
                        .append(toShot(bounds.right)).append(',').append(toShot(bounds.bottom)).append(']')
                }
                if (node.isCheckable) text.append(if (node.isChecked) " checked" else " unchecked")
                if (node.isSelected) text.append(" selected")
                if (node.isFocused) text.append(" focused")
                if (!node.isEnabled) text.append(" disabled")
                text.append('\n')
            }
        }
        for (i in 0 until node.childCount) {
            val child = try { node.getChild(i) } catch (e: Exception) { null } ?: continue
            walk(child, covered, out, text, screen, depth + 1)
        }
    }

    private fun clip(label: String): String {
        val flat = label.replace('\n', ' ')
        return if (flat.length > LABEL_LIMIT) flat.substring(0, LABEL_LIMIT) + "…" else flat
    }

    private fun encode(bitmap: Bitmap, factor: Float, quality: Int): ByteArray {
        val scaled = if (factor < 0.999f) {
            Bitmap.createScaledBitmap(bitmap, max(1, (bitmap.width * factor).roundToInt()), max(1, (bitmap.height * factor).roundToInt()), true)
        } else bitmap
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (scaled !== bitmap) scaled.recycle()
        return out.toByteArray()
    }

    override fun zoom(x0: Int, y0: Int, x1: Int, y1: Int): ToolResult {
        val bitmap = Capture.bitmap(service())
        val left = toReal(min(x0, x1), bitmap.width).toInt().coerceIn(0, bitmap.width - 2)
        val top = toReal(min(y0, y1), bitmap.height).toInt().coerceIn(0, bitmap.height - 2)
        val right = toReal(max(x0, x1), bitmap.width).toInt().coerceIn(left + 1, bitmap.width)
        val bottom = toReal(max(y0, y1), bitmap.height).toInt().coerceIn(top + 1, bitmap.height)
        val crop = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
        val factor = min(1f, LONG_EDGE.toFloat() / max(crop.width, crop.height))
        val jpeg = encode(crop, factor, 88)
        if (crop !== bitmap) crop.recycle()
        bitmap.recycle()
        return ToolResult("", jpeg)
    }

    // ---------------------------------------------------------------- touching

    private fun element(index: Int): Element = elements.getOrNull(index)
        ?: throw IllegalArgumentException("There is no element [$index] in the latest screen reading. Read the screen again and use its numbers.")

    private fun stroke(path: Path, start: Long, duration: Long) = GestureDescription.StrokeDescription(path, start, duration)

    private fun gesture(totalMs: Long, vararg strokes: GestureDescription.StrokeDescription): Boolean {
        val builder = GestureDescription.Builder()
        strokes.forEach { builder.addStroke(it) }
        val done = CountDownLatch(1)
        var completed = false
        val sent = service().dispatchGesture(builder.build(), object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { completed = true; done.countDown() }
            override fun onCancelled(gestureDescription: GestureDescription?) { done.countDown() }
        }, main)
        if (!sent) return false
        done.await(totalMs + 3000, TimeUnit.MILLISECONDS)
        return completed
    }

    private fun tapAt(x: Float, y: Float, count: Int, long: Boolean): Boolean {
        val path = Path().apply { moveTo(x, y); lineTo(x, y) }
        return when {
            long -> gesture(800, stroke(path, 0, 800))
            count >= 2 -> gesture(260, stroke(path, 0, 60), stroke(path, 180, 60))
            else -> gesture(60, stroke(path, 0, 60))
        }
    }

    override fun tap(element: Int?, x: Int?, y: Int?, count: Int, long: Boolean): String {
        val size = realSize()
        val what = if (long) "Long-pressed" else if (count >= 2) "Double-tapped" else "Tapped"
        if (element != null) {
            val target = element(element)
            val done = tapAt(target.bounds.exactCenterX(), target.bounds.exactCenterY(), count, long)
            if (!done) {
                // The touch was refused (another gesture in flight, or the screen is off):
                // ask the element itself to act.
                val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
                if (!target.node.performAction(action)) throw IllegalStateException("The phone refused the tap on [$element]. Is the screen on?")
            }
            return "$what [$element]."
        }
        val realX = toReal(x!!, size.x)
        val realY = toReal(y!!, size.y)
        if (!tapAt(realX, realY, count, long)) throw IllegalStateException("The phone refused the tap. Is the screen on?")
        return "$what ($x,$y)."
    }

    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int): String {
        val size = realSize()
        val path = Path().apply {
            moveTo(toReal(x1, size.x), toReal(y1, size.y))
            lineTo(toReal(x2, size.x), toReal(y2, size.y))
        }
        if (!gesture(durationMs.toLong(), stroke(path, 0, durationMs.toLong()))) throw IllegalStateException("The phone refused the swipe.")
        return "Swiped ($x1,$y1) to ($x2,$y2)."
    }

    override fun scroll(direction: String, amount: Int, element: Int?, x: Int?, y: Int?): String {
        val size = realSize()
        // The area the finger may travel in: one element, or the screen minus its edges
        // (edge swipes trigger system navigation).
        val area = if (element != null) Rect(element(element).bounds)
        else Rect((size.x * 0.08f).toInt(), (size.y * 0.15f).toInt(), (size.x * 0.92f).toInt(), (size.y * 0.85f).toInt())
        if (element == null) {
            // Keep the finger off the keyboard when it is showing.
            val keyboardTop = keyboardTop()
            if (keyboardTop != null && keyboardTop - 8 - area.top > 100) area.bottom = min(area.bottom, keyboardTop - 8)
        }
        val centerX = if (x != null && element == null) toReal(x, size.x).coerceIn(area.left + 2f, area.right - 2f) else area.exactCenterX()
        val centerY = if (y != null && element == null) toReal(y, size.y).coerceIn(area.top + 2f, area.bottom - 2f) else area.exactCenterY()
        val vertical = direction == "up" || direction == "down"
        val room = if (vertical) area.height() else area.width()
        if (room < 8) throw IllegalArgumentException("That element is too small to scroll in; scroll the screen instead.")
        val travel = (room * 0.09f * amount).coerceAtMost(room * 0.9f)
        // The finger moves opposite to where we want to look.
        val sign = if (direction == "down" || direction == "right") -1f else 1f
        val startX: Float
        val startY: Float
        val endX: Float
        val endY: Float
        if (vertical) {
            startX = centerX; endX = centerX
            startY = (centerY - sign * travel / 2).coerceIn(area.top + 2f, area.bottom - 2f)
            endY = (centerY + sign * travel / 2).coerceIn(area.top + 2f, area.bottom - 2f)
        } else {
            startY = centerY; endY = centerY
            startX = (centerX - sign * travel / 2).coerceIn(area.left + 2f, area.right - 2f)
            endX = (centerX + sign * travel / 2).coerceIn(area.left + 2f, area.right - 2f)
        }
        // Drag, then hold still before lifting, so the list stops where the finger stops
        // instead of being flung an unpredictable distance.
        val drag = GestureDescription.StrokeDescription(Path().apply { moveTo(startX, startY); lineTo(endX, endY) }, 0, 450, true)
        val hold = drag.continueStroke(Path().apply { moveTo(endX, endY); lineTo(endX, endY) }, 450, 160, false)
        if (!gesture(610, drag, hold)) throw IllegalStateException("The phone refused the scroll.")
        return "Scrolled $direction."
    }

    // ------------------------------------------------------------------ typing

    private fun focusedField(): AccessibilityNodeInfo? {
        val service = service()
        try { service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { return it } } catch (e: Exception) {}
        val windows = try { service.windows } catch (e: Exception) { emptyList<AccessibilityWindowInfo>() }
        for (window in windows) {
            val focus = try { window.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) } catch (e: Exception) { null }
            if (focus != null) return focus
        }
        return null
    }

    /** Types through the keyboard channel that Android 13 gives accessibility services. */
    private fun typeAsKeyboard(text: String, replace: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val method = service().inputMethod ?: return false
        if (!method.currentInputStarted) return false
        val connection = method.currentInputConnection ?: return false
        if (replace) connection.deleteSurroundingText(100_000, 100_000)
        connection.commitText(text, 1, null)
        return true
    }

    private fun typeIntoField(field: AccessibilityNodeInfo, text: String, replace: Boolean): Boolean {
        field.refresh()
        val keep = if (replace || field.isPassword || field.isShowingHintText) "" else field.text?.toString().orEmpty()
        val arguments = Bundle()
        arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, keep + text)
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    private fun typeByPasting(field: AccessibilityNodeInfo?, text: String): Boolean {
        field ?: return false
        clipboard(text)
        return field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    override fun type(text: String, element: Int?, replace: Boolean, submit: Boolean): String {
        var chosen: AccessibilityNodeInfo? = null
        if (element != null) {
            val target = element(element)
            chosen = target.node
            tapAt(target.bounds.exactCenterX(), target.bounds.exactCenterY(), 1, false)
            Thread.sleep(450) // let focus land and the keyboard open
        }
        val typed = typeAsKeyboard(text, replace) || run {
            val field = chosen?.takeIf { it.refresh() && it.isEditable } ?: focusedField()
            (field != null && typeIntoField(field, text, replace)) || typeByPasting(field, text)
        }
        if (!typed) throw IllegalStateException("No text field has focus. Tap a field first, or pass its element number.")
        if (submit) {
            Thread.sleep(200)
            try {
                pressEnter()
            } catch (e: IllegalStateException) {
                return "Typed ${text.length} characters, but could not press enter on this Android version: tap the keyboard's enter/search/send key in the element list."
            }
        }
        return "Typed ${text.length} characters${if (submit) " and pressed enter" else ""}."
    }

    private fun pressEnter() {
        val service = service()
        if (Build.VERSION.SDK_INT >= 33) {
            val method = service.inputMethod
            val connection = method?.currentInputConnection
            if (method != null && connection != null && method.currentInputStarted) {
                val options = method.currentInputEditorInfo?.imeOptions ?: 0
                val action = options and EditorInfo.IME_MASK_ACTION
                val wantsNewline = options and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
                if (!wantsNewline && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                    connection.performEditorAction(action)
                } else {
                    val now = SystemClock.uptimeMillis()
                    connection.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
                    connection.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
                }
                return
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val field = focusedField()
            if (field != null && field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return
        }
        throw IllegalStateException("Could not press enter directly on this Android version. Tap the enter/search key on the keyboard instead; it is in the element list.")
    }

    private fun deleteOne() {
        if (Build.VERSION.SDK_INT >= 33) {
            val method = service().inputMethod
            val connection = method?.currentInputConnection
            if (method != null && connection != null && method.currentInputStarted) {
                connection.deleteSurroundingText(1, 0)
                return
            }
        }
        val field = focusedField() ?: throw IllegalStateException("No text field has focus.")
        if (field.isPassword) throw IllegalStateException("Cannot delete one character in a password field on this Android version; use type with replace:true to re-enter it.")
        val current = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
        if (current.isEmpty()) return
        val arguments = Bundle()
        arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, current.dropLast(1))
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    override fun key(name: String): String {
        val service = service()
        fun global(action: Int, minSdk: Int = 26): String {
            if (Build.VERSION.SDK_INT < minSdk) throw IllegalStateException("\"$name\" needs Android API $minSdk; this phone is API ${Build.VERSION.SDK_INT}.")
            awaitingWindowSince = SystemClock.uptimeMillis()
            if (!service.performGlobalAction(action)) throw IllegalStateException("The phone refused \"$name\".")
            return "Pressed $name."
        }
        return when (name) {
            "back" -> global(AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> global(AccessibilityService.GLOBAL_ACTION_HOME)
            "recents", "app_switch" -> global(AccessibilityService.GLOBAL_ACTION_RECENTS)
            "notifications" -> global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            "power_menu", "power_dialog" -> global(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
            "lock" -> global(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, 28)
            "take_screenshot" -> global(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT, 28)
            "enter", "return" -> { pressEnter(); "Pressed enter." }
            "delete", "backspace" -> { deleteOne(); "Deleted one character." }
            "wake" -> {
                val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
                @Suppress("DEPRECATION")
                val lock = power.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "familiar:wake",
                )
                lock.acquire(4000)
                var waited = 0
                while (!power.isInteractive && waited < 1200) { Thread.sleep(100); waited += 100 }
                if (!power.isInteractive) throw IllegalStateException(
                    "The screen did not turn on. On the phone: Settings > Apps > Special app access > Turn screen on > allow Familiar. Or keep the phone on charge with \"Stay awake\" enabled in Developer options."
                )
                "Woke the screen."
            }
            "volume_up", "volume_down" -> {
                val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val step = if (name == "volume_up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                audio.adjustVolume(step, AudioManager.FLAG_SHOW_UI)
                "Pressed $name."
            }
            else -> throw IllegalArgumentException(
                "Unknown key \"$name\". Use one of: back, home, recents, notifications, quick_settings, enter, delete, wake, lock, power_menu, volume_up, volume_down, take_screenshot."
            )
        }
    }

    /**
     * Waits until the screen has stopped changing. An action that opens a new screen is
     * given longer: the new window must appear first, then go quiet.
     */
    /**
     * Waits until the screen has stopped changing. When an action brings up a new screen,
     * that screen must first appear (and, for app launches, belong to a different app),
     * then fill in, then go quiet: slow phones show a blank page for a moment in between.
     */
    override fun settle() {
        val start = SystemClock.uptimeMillis()
        val expectWindow = awaitingWindowSince
        val launching = awaitingLaunch
        val leaving = launchedFrom
        awaitingWindowSince = 0
        awaitingLaunch = false
        launchedFrom = null
        fun elapsed() = SystemClock.uptimeMillis() - start
        val actionAt = if (expectWindow != 0L) expectWindow else start - 100
        if (launching) {
            // Wait for another app's window to come to the front.
            while (elapsed() < 8000 && (ControlService.lastWindowChangeAt < expectWindow || (leaving != null && activePackage() == leaving))) Thread.sleep(60)
        } else if (expectWindow != 0L) {
            while (elapsed() < 1500 && ControlService.lastWindowChangeAt < expectWindow) Thread.sleep(50)
        } else {
            // A tap may or may not open a new screen; give it a moment to start.
            Thread.sleep(350)
        }
        // A new window that appeared after the action must fill in before it is read.
        if (ControlService.lastWindowChangeAt >= actionAt) {
            val windowAt = ControlService.lastWindowChangeAt
            while (elapsed() < 6000 && ControlService.lastContentChangeAt < windowAt) Thread.sleep(50)
        }
        Thread.sleep(250)
        val limit = if (expectWindow != 0L || launching) 9000 else 5000
        while (elapsed() < limit) {
            if (SystemClock.uptimeMillis() - ControlService.lastEventAt > 600) break
            Thread.sleep(50)
        }
    }

    private fun activePackage(): String? =
        try { ControlService.instance?.rootInActiveWindow?.packageName?.toString() } catch (e: Exception) { null }

    private fun keyboardTop(): Int? {
        val windows = try { service().windows } catch (e: Exception) { return null }
        val keyboard = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } ?: return null
        val bounds = Rect()
        keyboard.getBoundsInScreen(bounds)
        return if (bounds.isEmpty) null else bounds.top
    }

    private fun foregroundPackages(): List<String> {
        val service = ControlService.instance ?: return emptyList()
        val fromWindows = try { service.windows.mapNotNull { it.root?.packageName?.toString() } } catch (e: Exception) { emptyList() }
        val active = try { service.rootInActiveWindow?.packageName?.toString() } catch (e: Exception) { null }
        return fromWindows + listOfNotNull(active)
    }

    // -------------------------------------------------------------------- apps

    private fun launch(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Starting from the accessibility service is what Android permits from the background.
        val context: Context = ControlService.instance ?: app
        launchedFrom = activePackage()
        awaitingWindowSince = SystemClock.uptimeMillis()
        awaitingLaunch = true
        context.startActivity(intent)
    }

    private fun launchables(): List<Pair<String, String>> {
        val pm = app.packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(query, 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
    }

    override fun openApp(name: String): String {
        val wanted = name.trim()
        val all = launchables()
        val match = all.firstOrNull { it.second == wanted }
            ?: all.firstOrNull { it.first.equals(wanted, ignoreCase = true) }
            ?: all.firstOrNull { it.first.startsWith(wanted, ignoreCase = true) }
            ?: all.firstOrNull { it.first.contains(wanted, ignoreCase = true) || it.second.contains(wanted, ignoreCase = true) }
            ?: throw IllegalStateException("No installed app matches \"$wanted\". Call list_apps to see what is installed.")
        val intent = app.packageManager.getLaunchIntentForPackage(match.second)
            ?: throw IllegalStateException("${match.first} cannot be launched.")
        launch(intent)
        var waited = 0
        while (waited < 9000 && foregroundPackages().none { it == match.second }) { Thread.sleep(150); waited += 150 }
        if (foregroundPackages().none { it == match.second }) {
            return "Asked Android to open ${match.first} (${match.second}), but it has not come to the front. If the screen below is unchanged, this phone is blocking apps from opening other apps: on Xiaomi, Oppo, Vivo and similar, allow \"Display pop-up windows while running in the background\" for Familiar in its App info > Other permissions."
        }
        return "Opened ${match.first} (${match.second})."
    }

    override fun listApps(): String = launchables().joinToString("\n") { "${it.first} (${it.second})" }

    override fun openUrl(url: String): String {
        val lower = url.lowercase()
        val hasScheme = url.contains("://") || listOf("tel:", "mailto:", "sms:", "smsto:", "geo:", "market:", "upi:", "intent:", "content:", "file:", "whatsapp:").any { lower.startsWith(it) }
        val fixed = if (hasScheme) url else "https://$url"
        launch(Intent(Intent.ACTION_VIEW, Uri.parse(fixed)))
        return "Opened $fixed."
    }

    override fun intent(action: String?, data: String?, pkg: String?, cls: String?, extras: Map<String, String>): String {
        val intent = Intent()
        if (action != null) intent.action = action
        if (data != null) intent.data = Uri.parse(data)
        if (pkg != null && cls != null) intent.component = ComponentName(pkg, cls) else if (pkg != null) intent.setPackage(pkg)
        extras.forEach { (key, value) -> intent.putExtra(key, value) }
        launch(intent)
        return "Started ${action ?: cls ?: "intent"}."
    }

    // --------------------------------------------------------- everything else

    override fun notifications(): String {
        val listener = NotifListener.instance ?: throw IllegalStateException(
            "Notification access is switched off. On the phone: Settings > Notifications > Notification access (or \"Device & app notifications\") > Familiar > allow. " +
                "Until then, press key notifications and read the shade."
        )
        val now = System.currentTimeMillis()
        val pm = app.packageManager
        val lines = listener.activeNotifications.orEmpty()
            .filter { it.packageName != app.packageName }
            .sortedByDescending { it.postTime }
            .map { item ->
                val extras = item.notification.extras
                val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                val body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
                val more = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString(" / ").orEmpty()
                val appName = try { pm.getApplicationLabel(pm.getApplicationInfo(item.packageName, 0)).toString() } catch (e: Exception) { item.packageName }
                val minutes = (now - item.postTime) / 60000
                val age = if (minutes < 1) "just now" else if (minutes < 60) "${minutes}m ago" else "${minutes / 60}h ago"
                val ongoing = if (item.isOngoing) " (ongoing)" else ""
                "$appName, $age$ongoing: $title — ${if (more.length > body.length) more else body}".replace('\n', ' ')
            }
        return if (lines.isEmpty()) "No notifications." else lines.joinToString("\n")
    }

    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val done = CountDownLatch(1)
        var value: T? = null
        var failure: Throwable? = null
        main.post {
            try { value = block() } catch (e: Throwable) { failure = e }
            done.countDown()
        }
        if (!done.await(5, TimeUnit.SECONDS)) throw IllegalStateException("The phone's main thread is busy.")
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    override fun clipboard(set: String?): String = onMain {
        val manager = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        if (set != null) {
            manager.setPrimaryClip(ClipData.newPlainText("familiar", set))
            "Copied ${set.length} characters to the clipboard."
        } else {
            val clip = manager.primaryClip
            val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(app)?.toString() else null
            text ?: "The clipboard is empty, or Android is hiding it: since Android 10 only the app on screen may read it."
        }
    }

    private fun localAddresses(): List<String> = try {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filter { it is java.net.Inet4Address }
            .map { it.hostAddress ?: "" }
            .filter { it.isNotEmpty() }
    } catch (e: Exception) { emptyList() }

    override fun deviceInfo(): String {
        val size = realSize()
        val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val keyguard = app.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scaleMax = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        return buildString {
            append("Phone: ${Build.MANUFACTURER} ${Build.MODEL}\n")
            append("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
            append("Screen: ${size.x}x${size.y} real, ${toShot(size.x)}x${toShot(size.y)} in screenshots\n")
            append("Battery: ${if (level >= 0) "${level * 100 / scaleMax}%" else "unknown"}${if (plugged) ", charging" else ""}\n")
            append("Screen is ${if (power.isInteractive) "on" else "off"}, ${if (keyguard.isKeyguardLocked) "locked" else "unlocked"}")
            append(if (keyguard.isKeyguardSecure) " (a PIN, pattern or password is set)\n" else " (no secure lock)\n")
            append("Network address: ${localAddresses().joinToString().ifEmpty { "none" }}\n")
            append("Time: ${java.util.Date()}\n")
            append("Screen control: ${if (ControlService.instance != null) "on" else "OFF (accessibility service disabled)"}\n")
            append("Screenshots: ${Capture.describe()}\n")
            append("Notification reading: ${if (NotifListener.instance != null) "on" else "off"}\n")
            append("Shared storage access: ${if (storageAllowed()) "on" else "off"}\n")
            append("Familiar ${Hub.VERSION}")
        }
    }

    override fun shell(command: String, timeoutSeconds: Int): String {
        val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        val output = ByteArrayOutputStream()
        val reader = Thread {
            try {
                val buffer = ByteArray(8192)
                val stream = process.inputStream
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    if (output.size() < SHELL_LIMIT) synchronized(output) { output.write(buffer, 0, n) }
                }
            } catch (e: Exception) {}
        }
        reader.start()
        val finished = process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        reader.join(1000)
        val text = synchronized(output) { output.toString("UTF-8") }
        val clipped = if (text.length > SHELL_LIMIT) text.substring(0, SHELL_LIMIT) + "\n(output cut)" else text
        return if (finished) "exit ${process.exitValue()}\n$clipped" else "Stopped after ${timeoutSeconds}s.\n$clipped"
    }

    private fun storageAllowed(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else app.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun resolve(path: String): File {
        if (!storageAllowed()) throw IllegalStateException(
            "Familiar has no access to shared storage. On the phone, open Familiar and tap \"Allow file access\"."
        )
        val root = Environment.getExternalStorageDirectory()
        return if (path.startsWith("/")) File(path) else File(root, path)
    }

    override fun fileList(path: String): String {
        val folder = resolve(path)
        if (!folder.isDirectory) throw IllegalStateException("${folder.path} is not a folder.")
        val entries = folder.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
        if (entries.isEmpty()) return "${folder.path} is empty."
        val format = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
        val shown = entries.take(200).joinToString("\n") {
            if (it.isDirectory) "${it.name}/" else "${it.name}  ${it.length()} bytes  ${format.format(java.util.Date(it.lastModified()))}"
        }
        return "${folder.path}\n$shown" + if (entries.size > 200) "\n(${entries.size - 200} more not shown)" else ""
    }

    override fun fileRead(path: String): ToolResult {
        val file = resolve(path)
        if (!file.isFile) throw IllegalStateException("${file.path} is not a file.")
        val extension = file.extension.lowercase()
        if (extension in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")) {
            val probe = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, probe)
            var sample = 1
            while (max(probe.outWidth, probe.outHeight) / sample > LONG_EDGE * 2) sample *= 2
            val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: throw IllegalStateException("Could not decode ${file.name} as an image.")
            val factor = min(1f, LONG_EDGE.toFloat() / max(bitmap.width, bitmap.height))
            val jpeg = encode(bitmap, factor, 85)
            bitmap.recycle()
            return ToolResult("${file.name}, ${probe.outWidth}x${probe.outHeight}", jpeg)
        }
        if (file.length() > 256 * 1024) {
            throw IllegalStateException("${file.name} is ${file.length()} bytes, too large to return whole. Use shell with head, tail or grep.")
        }
        return ToolResult(file.readText())
    }

    override fun fileWrite(path: String, text: String?, base64: String?): String {
        val file = resolve(path)
        file.parentFile?.mkdirs()
        val bytes = if (base64 != null) Base64.decode(base64, Base64.DEFAULT) else text!!.toByteArray()
        file.writeBytes(bytes)
        return "Wrote ${bytes.size} bytes to ${file.path}."
    }

    override fun download(url: String, name: String?): String {
        val uri = Uri.parse(url)
        val fileName = name ?: uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "download"
        val request = DownloadManager.Request(uri)
            .setTitle(fileName)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
        (app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
        return "Downloading to Download/$fileName. A notification appears when it finishes; tap it to open or install the file."
    }

    override fun notify(title: String, text: String): String {
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel("messages", "Messages from Claude", NotificationManager.IMPORTANCE_HIGH))
        val notification = Notification.Builder(app, "messages")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        manager.notify((System.currentTimeMillis() % 100000).toInt() + 100, notification)
        return if (manager.areNotificationsEnabled()) "Shown." else "Sent, but notifications are blocked for Familiar, so it will not appear."
    }

    override fun speak(text: String): String {
        if (tts == null) {
            val ready = CountDownLatch(1)
            onMain {
                tts = TextToSpeech(app) { status ->
                    ttsReady = status == TextToSpeech.SUCCESS
                    ready.countDown()
                }
            }
            ready.await(8, TimeUnit.SECONDS)
        }
        if (!ttsReady) {
            val dead = tts
            tts = null
            try { onMain { dead?.shutdown() } } catch (_: Throwable) {}
            throw IllegalStateException("The phone's text-to-speech engine did not start. Try again; if it keeps failing, install or enable a speech engine in Settings > Accessibility > Text-to-speech.")
        }
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "familiar-${System.nanoTime()}")
        return "Speaking."
    }

    companion object {
        /** Longest edge of the pictures and coordinates handed to the agent. */
        const val LONG_EDGE = 1344
        private const val MAX_ELEMENTS = 260
        private const val LABEL_LIMIT = 110
        private const val SHELL_LIMIT = 12_000
    }
}
