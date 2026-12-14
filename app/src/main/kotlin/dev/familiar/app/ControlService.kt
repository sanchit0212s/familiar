package dev.familiar.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent

/**
 * The accessibility service: Familiar's eyes and hands. While it is switched on,
 * Android keeps it (and so the whole app, including the MCP server) running.
 */
class ControlService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
        Hub.start(applicationContext)
        // The owner has just flipped the switch on Android's Accessibility page because a
        // Familiar screen sent him there. Bring him back so he sees it worked, instead of
        // leaving him in Settings wondering what to do next. Not done on a plain restart
        // of the service (after a reboot, say), when nobody is waiting.
        if (Hub.takeTouchExpected(applicationContext)) {
            try {
                startActivity(
                    // Named by string: the type-check without the Android SDK leaves the activity out.
                    Intent().setClassName(this, "dev.familiar.app.MainActivity")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            } catch (_: Exception) {
                // He can still come back by himself; the page re-checks when it resumes.
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        lastEventAt = SystemClock.uptimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            lastWindowChangeAt = lastEventAt
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            lastContentChangeAt = lastEventAt
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val name = event.className?.toString()
            if (name != null && name.contains('.') && !name.startsWith("android.widget") && !name.startsWith("android.view")) {
                lastActivity = name
            }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var instance: ControlService? = null

        /** When the screen last changed, for knowing when it has settled. */
        @Volatile
        var lastEventAt: Long = 0

        /** When a window last opened, closed or came to the front. */
        @Volatile
        var lastWindowChangeAt: Long = 0

        /** When something inside a window last changed: a new screen filling in. */
        @Volatile
        var lastContentChangeAt: Long = 0

        @Volatile
        var lastActivity: String? = null
    }
}
