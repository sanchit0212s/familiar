package dev.familiar.app

import android.content.Context
import dev.familiar.core.HttpServer
import dev.familiar.core.INSTRUCTIONS
import dev.familiar.core.McpServer
import dev.familiar.core.RelayClient
import dev.familiar.core.buildTools
import java.security.SecureRandom

/** Owns the settings and the two ways in: the local server and the relay link. */
object Hub {
    const val VERSION = "0.1.0"
    const val PORT = 8765

    private var server: HttpServer? = null
    private var relay: RelayClient? = null
    private var mcp: McpServer? = null

    @Volatile
    var serverError: String? = null
        private set

    /**
     * The bridge address built into this build; empty if there is none. It is read from
     * the generated BuildConfig by name, because that class does not exist where this
     * file is type-checked without the Android SDK, and because a service can start the
     * app before any screen has had the chance to set it. MainActivity may also set it.
     */
    @Volatile
    var defaultRelay: String = try {
        Class.forName("dev.familiar.app.BuildConfig").getField("DEFAULT_RELAY").get(null) as? String ?: ""
    } catch (_: Throwable) {
        ""
    }

    /** When any request carrying this phone's key last arrived; 0 if never. Survives restarts. */
    @Volatile
    var lastRequestAt = 0L
        private set

    /** Silence longer than this makes the next request a new visit in the feed. */
    private const val VISIT_GAP_MS = 30 * 60_000L

    /** The link has to be down this long before the feed mentions it. */
    private const val LOST_AFTER_MS = 60_000L

    /** How long after sending the owner to Accessibility the app still brings him back. */
    private const val TOUCH_WAIT_MS = 10 * 60_000L

    private const val PAUSED_MESSAGE = "The phone's owner has paused Familiar, so nothing can be done on the phone right now. Tell them, and try again once they resume it in the Familiar app."

    private fun prefs(context: Context) = context.getSharedPreferences("familiar", Context.MODE_PRIVATE)

    fun token(context: Context): String {
        val prefs = prefs(context)
        prefs.getString("token", null)?.let { return it }
        val alphabet = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val random = SecureRandom()
        val fresh = (1..32).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        prefs.edit().putString("token", fresh).apply()
        return fresh
    }

    /**
     * Throws the key away and makes a new one, so the old link stops working at once.
     * Claude has not been here with the new key, so "ever visited" starts over.
     */
    fun newToken(context: Context) {
        prefs(context).edit().remove("token").putBoolean("ever_visited", false).apply()
        ActivityLog.init(context)
        ActivityLog.event(ActivityLog.NEW_KEY)
        restart(context)
    }

    /** The full link to paste into Claude, or "" while there is no bridge address. */
    fun link(context: Context): String {
        val relay = relayUrl(context)
        return if (relay.isEmpty()) "" else "$relay/mcp/${token(context)}"
    }

    /** The link with the middle of the key hidden, for showing on screen. */
    fun linkPreview(context: Context): String {
        val relay = relayUrl(context)
        if (relay.isEmpty()) return ""
        val key = token(context)
        return "$relay/mcp/${key.take(4)}…${key.takeLast(4)}"
    }

    /** The address the owner typed in, or "" when the built-in one is in use. */
    fun customRelayUrl(context: Context): String = prefs(context).getString("relay", "").orEmpty()

    /** The bridge address in use: the saved one, else the built-in one, else "". */
    fun relayUrl(context: Context): String = customRelayUrl(context).ifEmpty { normalizeRelayUrl(defaultRelay) }

    /** Tidies what a person might paste: no scheme, a trailing slash, or the whole connector URL. */
    fun normalizeRelayUrl(raw: String): String {
        var url = raw.trim()
        if (url.isEmpty()) return ""
        if (!url.contains("://")) url = "https://$url"
        url = url.trimEnd('/')
        val mcp = url.indexOf("/mcp")
        if (mcp > 0) url = url.substring(0, mcp)
        return url.trimEnd('/')
    }

    /** Saves a typed address. An empty one goes back to the built-in address. */
    fun setRelayUrl(context: Context, url: String) {
        prefs(context).edit().putString("relay", normalizeRelayUrl(url)).apply()
        restart(context)
    }

    fun relayStatus(): String = relay?.status ?: "not set up"

    /** While paused, every agent request is refused. The owner's off switch. */
    fun paused(context: Context): Boolean = prefs(context).getBoolean("paused", false)

    /**
     * Pauses or resumes, and writes it into the feed. Nothing happens if it is already
     * that way, so a double tap cannot log two lines.
     */
    fun setPaused(context: Context, paused: Boolean) {
        val prefs = prefs(context)
        synchronized(stateLock) {
            if (prefs.getBoolean("paused", false) == paused) return
            val edit = prefs.edit().putBoolean("paused", paused)
            if (paused) edit.putLong("paused_at", System.currentTimeMillis())
            edit.apply()
        }
        ActivityLog.init(context)
        ActivityLog.event(if (paused) ActivityLog.PAUSED else ActivityLog.RESUMED)
    }

    /** When the owner last pressed Pause; 0 if never. */
    fun pausedAt(context: Context): Long = prefs(context).getLong("paused_at", 0L)

    fun setupDone(context: Context): Boolean = prefs(context).getBoolean("setup_done", false)

    fun setSetupDone(context: Context, done: Boolean) {
        prefs(context).edit().putBoolean("setup_done", done).apply()
    }

    /** The onboarding page the owner was last on, or "" if he has not started. */
    fun setupStep(context: Context): String = prefs(context).getString("setup_step", "").orEmpty()

    fun setSetupStep(context: Context, step: String) {
        prefs(context).edit().putString("setup_step", step).apply()
    }

    /** True once any request carrying the current key has reached this phone. */
    fun everVisited(context: Context): Boolean = prefs(context).getBoolean("ever_visited", false)

    /** Small remembered yes/no facts for the interface, such as "this banner was shown". */
    fun flag(context: Context, name: String): Boolean = prefs(context).getBoolean("flag_$name", false)

    fun setFlag(context: Context, name: String, value: Boolean) {
        prefs(context).edit().putBoolean("flag_$name", value).apply()
    }

    /**
     * Notes that the owner is about to be sent to Android's Accessibility page. If the
     * switch comes on within the next few minutes, [takeTouchExpected] tells the service
     * to bring him straight back to Familiar.
     */
    fun expectTouch(context: Context) {
        prefs(context).edit().putLong("touch_expected_at", System.currentTimeMillis()).apply()
    }

    /** True once, if [expectTouch] was called recently. Asking uses it up. */
    fun takeTouchExpected(context: Context): Boolean {
        val prefs = prefs(context)
        val asked = prefs.getLong("touch_expected_at", 0L)
        if (asked == 0L) return false
        prefs.edit().remove("touch_expected_at").apply()
        val waited = System.currentTimeMillis() - asked
        return waited in 0..TOUCH_WAIT_MS
    }

    private val stateLock = Any()
    private var lastRequestSavedAt = 0L

    /**
     * Called for every request that carried this phone's key, before it is answered. The
     * first one ever is how the app knows Claude has been introduced; that includes the
     * request claude.ai sends the moment the connector is added.
     */
    fun onRequest(context: Context) {
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        var visit = false
        synchronized(stateLock) {
            val before = lastRequestAt
            val known = prefs.getBoolean("ever_visited", false)
            if (!known) {
                prefs.edit().putBoolean("ever_visited", true).putLong("last_request_at", now).apply()
                lastRequestSavedAt = now
            } else {
                visit = before > 0 && now - before > VISIT_GAP_MS
                // Requests can come several a second; the saved time only needs to be roughly right.
                if (now - lastRequestSavedAt > 10_000L) {
                    prefs.edit().putLong("last_request_at", now).apply()
                    lastRequestSavedAt = now
                }
            }
            lastRequestAt = now
        }
        if (visit) ActivityLog.event(ActivityLog.VISIT)
    }

    /** Set by the gate when it refuses a call, so the observer on the same thread can skip it. */
    private val refused = ThreadLocal<Boolean>()

    private var relayInUse: String? = null

    @Synchronized
    fun start(context: Context) {
        val app = context.applicationContext
        ActivityLog.init(app)
        if (lastRequestAt == 0L) lastRequestAt = prefs(app).getLong("last_request_at", 0L)
        val answer = (mcp ?: McpServer(
            "familiar-phone", VERSION, INSTRUCTIONS, buildTools(AndroidDriver(app)),
            gate = {
                if (paused(app)) {
                    refused.set(true)
                    ActivityLog.blocked()
                    PAUSED_MESSAGE
                } else null
            },
            start = { tool, args -> ActivityLog.begin(tool, args) },
            observer = { tool, args, failed, _ ->
                // A refused call already has its "turned away" line; it never ran, so it is not a failure.
                if (refused.get() == true) refused.remove()
                else ActivityLog.record(tool, args, failed, if (failed) Abilities.missingFor(app, tool) else null)
            },
        ).also { mcp = it })::handle
        val handler: (String) -> String? = { body ->
            onRequest(app)
            answer(body)
        }
        val token = token(app)
        holdAwake(app)
        watchLink()
        if (server == null) {
            try {
                server = HttpServer(PORT, token, handler).also { it.start() }
                serverError = null
            } catch (e: Exception) {
                serverError = e.message
            }
        }
        val url = relayUrl(app)
        // The address can change under a running link (the built-in one being set after a
        // service already started the app), so a link to the old address is replaced.
        if (relay != null && relayInUse != url) {
            relay?.stop()
            relay = null
        }
        if (relay == null && url.startsWith("http")) {
            relay = RelayClient(url, token, handler).also { it.start() }
            relayInUse = url
        }
    }

    private var watcher: Thread? = null

    /**
     * Writes "Lost connection" into the feed when the link has been down for over a
     * minute, and "Back online" when it returns. It runs here rather than in the
     * interface so the feed is true even when the app was not open.
     */
    private fun watchLink() {
        if (watcher != null) return
        watcher = Thread {
            var wasConnected = false
            var downSince = 0L
            var saidLost = false
            while (true) {
                try { Thread.sleep(5_000L) } catch (_: InterruptedException) { break }
                val status = relayStatus()
                val now = System.currentTimeMillis()
                when {
                    status == "connected" -> {
                        if (saidLost) ActivityLog.event(ActivityLog.ONLINE)
                        wasConnected = true
                        downSince = 0L
                        saidLost = false
                    }
                    // Only a link that was up can be lost; one that never came up is "not set up".
                    !wasConnected || status == "not set up" -> downSince = 0L
                    downSince == 0L -> downSince = now
                    !saidLost && now - downSince > LOST_AFTER_MS -> {
                        ActivityLog.event(ActivityLog.OFFLINE)
                        saidLost = true
                    }
                }
            }
        }.apply {
            name = "familiar-link-watch"
            isDaemon = true
            start()
        }
    }

    private var awake: android.os.PowerManager.WakeLock? = null

    /**
     * Keeps the processor (not the screen) awake so agents can reach the phone while it
     * sits idle. Without this, Android suspends the app's network soon after the screen
     * turns off.
     */
    private fun holdAwake(app: Context) {
        if (awake?.isHeld == true) return
        try {
            val power = app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            awake = power.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "familiar:reachable").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            // Reachability degrades, but nothing else depends on this.
        }
    }

    @Synchronized
    fun restart(context: Context) {
        server?.stop(); server = null
        relay?.stop(); relay = null
        relayInUse = null
        start(context)
    }
}
