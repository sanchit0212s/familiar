package dev.familiar.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.familiar.app.Abilities
import dev.familiar.app.Ability
import dev.familiar.app.ActivityLog
import dev.familiar.app.Deed
import dev.familiar.app.Hub
import dev.familiar.app.LinkStatus
import dev.familiar.app.Status
import java.util.concurrent.atomic.AtomicBoolean

/** A short message for the snackbar at the bottom of the app. Each one is shown once. */
class Notice(val id: Int, val text: String)

/**
 * Everything the screens show and everything they can do, in one place. Screens read
 * the properties (each is Compose state, so reading one is enough to stay up to date)
 * and call the functions; they never talk to Hub, Status, Abilities or ActivityLog
 * for facts themselves.
 *
 * While the app is in front, [refresh] runs once a second (the app shell drives it) and
 * the feed is also refreshed the instant ActivityLog changes. While it is not in front
 * nothing is polled; everything is checked again on return.
 *
 * All members must be used from the main thread.
 */
@Stable
class AppState(private val activity: Context) {
    private val app: Context = activity.applicationContext
    private val main = Handler(Looper.getMainLooper())

    // ------------------------------------------------------------------- abilities

    /** The abilities that exist on this phone, in setup order. Fixed for the life of the app. */
    val abilities: List<Ability> = Abilities.all()

    /** The abilities that are on right now. */
    var on: Set<Ability> by mutableStateOf(emptySet())
        private set

    /** Abilities that were on once and are off now. Never contains one the owner skipped. */
    var lapsed: Set<Ability> by mutableStateOf(emptySet())
        private set

    fun isOn(ability: Ability): Boolean = ability in on

    /** True when the one ability everything depends on is on. */
    val touchOn: Boolean get() = Ability.Touch in on

    // ------------------------------------------------------------------------ link

    var link: LinkStatus by mutableStateOf(LinkStatus.NotSetUp)
        private set

    /** True once Claude has reached this phone with the current key. */
    var everVisited: Boolean by mutableStateOf(false)
        private set

    // Kept apart from the property: a private setter here would compile to the same
    // method name as the setPaused function below.
    private val pausedState = mutableStateOf(false)

    val paused: Boolean get() = pausedState.value

    /** When the owner last pressed Pause, in epoch milliseconds; 0 if never. */
    var pausedAt: Long by mutableLongStateOf(0L)
        private set

    var setupDone: Boolean by mutableStateOf(false)
        private set

    /** The full link to paste into Claude; "" while there is no bridge address. Never show it: show [linkPreview]. */
    var linkUrl: String by mutableStateOf("")
        private set

    /** The link with the middle of the key hidden, for the link box; "" while there is no bridge address. */
    var linkPreview: String by mutableStateOf("")
        private set

    /** The bridge address in use (saved, else built in); "" if there is none. */
    var relayUrl: String by mutableStateOf("")
        private set

    /** Only what the owner saved himself; "" while the built-in address is in use. */
    var customRelayUrl: String by mutableStateOf("")
        private set

    /** True when this build came with a bridge address, so "Use the built-in address" makes sense. */
    val hasBuiltInAddress: Boolean get() = Hub.defaultRelay.isNotBlank()

    /** This phone's key. Only for building commands; never put it on screen. */
    var key: String by mutableStateOf("")
        private set

    /** Non-null when the same-Wi-Fi way in could not start. */
    var serverError: String? by mutableStateOf(null)
        private set

    /** This phone's address on the local network, or null when it is not on Wi-Fi. */
    var wifiAddress: String? by mutableStateOf(null)
        private set

    // ------------------------------------------------------------------------ feed

    /** What Claude has been doing, newest first, at most 200; a running action is always first. */
    var feed: List<Deed> by mutableStateOf(emptyList())
        private set

    /** The id of the newest feed entry, 0 when empty. Pass it to FamiliarFigure as `twitchKey`. */
    val newestId: Long get() = feed.firstOrNull()?.id ?: 0L

    /** True while Claude is acting, and for four seconds after, so the state does not flicker between steps. */
    var working: Boolean by mutableStateOf(false)
        private set

    /** What Claude is doing this second ("Opening WhatsApp…"), or null between steps. */
    var currentAction: String? by mutableStateOf(null)
        private set

    /** When Claude last finished an action, in epoch milliseconds; 0 if it never has. */
    var lastActionAt: Long by mutableLongStateOf(0L)
        private set

    /**
     * A coarse clock for "5 min ago" texts, in epoch milliseconds. It moves forward every
     * 30 seconds and whenever the feed changes, so reading it does not redraw every second.
     */
    var now: Long by mutableLongStateOf(System.currentTimeMillis())
        private set

    // ---------------------------------------------------------------- surroundings

    /** False while the app is not in front. Provided to the tree as LocalResumed. */
    var resumed: Boolean by mutableStateOf(false)
        private set

    /** False when the owner turned animations off in Android's settings. Provided as LocalAnimations. */
    var animations: Boolean by mutableStateOf(true)
        private set

    /** True once the link has been copied since the app was opened; turns step 1's number into a tick. */
    var linkCopied: Boolean by mutableStateOf(false)
        private set

    /** The app's one snackbar. Screens do not touch it; they call [say]. */
    val snackbar = SnackbarHostState()

    /** The newest message waiting for the snackbar. The app shell shows it. */
    var notice: Notice? by mutableStateOf(null)
        private set

    private var notices = 0
    private var polls = 0

    // Bumped when a flag changes, so that reading a flag in a screen is observed.
    private var flagsChanged by mutableIntStateOf(0)

    /**
     * How the familiar should look on Home and anywhere else that shows "the current
     * mood". It follows the same order as Home's status table.
     */
    val mood: Mood
        get() = when {
            paused -> Mood.Paused
            !touchOn -> Mood.Asleep
            link != LinkStatus.Connected -> Mood.Asleep
            !everVisited -> Mood.Awake
            working -> Mood.Working
            else -> Mood.Awake
        }

    init {
        // So the very first frame already shows the truth.
        refresh()
    }

    // ------------------------------------------------------------------- refreshing

    /** Checks everything again. Cheap; the shell calls it every second while the app is in front. */
    fun refresh() {
        Abilities.remember(app)
        val nowOn = LinkedHashSet<Ability>()
        val nowLapsed = LinkedHashSet<Ability>()
        for (ability in abilities) {
            if (Abilities.isOn(app, ability)) nowOn.add(ability)
            else if (Abilities.wasEverOn(app, ability)) nowLapsed.add(ability)
        }
        on = nowOn
        lapsed = nowLapsed

        link = Status.link(app)
        everVisited = Hub.everVisited(app)
        pausedState.value = Hub.paused(app)
        pausedAt = Hub.pausedAt(app)
        setupDone = Hub.setupDone(app)
        linkUrl = Hub.link(app)
        linkPreview = Hub.linkPreview(app)
        relayUrl = Hub.relayUrl(app)
        customRelayUrl = Hub.customRelayUrl(app)
        key = Hub.token(app)
        serverError = Hub.serverError
        animations = Status.animationsOn(app)
        // Walking the network interfaces is the one check that is not instant, and the
        // answer rarely changes: every ten seconds is plenty.
        if (polls % 10 == 0) wifiAddress = Status.wifiAddress()
        polls++

        refreshFeed()
    }

    private fun refreshFeed() {
        val fresh = ActivityLog.recent()
        val time = System.currentTimeMillis()
        if (!sameFeed(feed, fresh)) {
            feed = fresh
            now = time
        } else if (time / 30_000L != now / 30_000L || time < now) {
            now = time
        }
        working = Status.working(time)
        currentAction = Status.currentAction()
        lastActionAt = ActivityLog.lastAt
    }

    /** Deeds are replaced, not changed, so two lists show the same thing when these fields agree. */
    private fun sameFeed(old: List<Deed>, fresh: List<Deed>): Boolean {
        if (old.size != fresh.size) return false
        for (index in old.indices) {
            val a = old[index]
            val b = fresh[index]
            if (a.id != b.id || a.phase != b.phase || a.count != b.count || a.at != b.at || a.text != b.text) return false
        }
        return true
    }

    // ActivityLog calls its listeners on whichever thread made the change, often several
    // times in a burst. One refresh on the main thread covers the whole burst.
    private val feedPending = AtomicBoolean(false)
    private val feedListener: () -> Unit = {
        if (feedPending.compareAndSet(false, true)) {
            main.post {
                feedPending.set(false)
                if (resumed) refreshFeed()
            }
        }
    }

    /** MainActivity calls this from onResume. */
    fun onResume() {
        if (resumed) return
        resumed = true
        ActivityLog.listen(feedListener)
        polls = 0
        refresh()
    }

    /** MainActivity calls this from onPause. */
    fun onPause() {
        if (!resumed) return
        resumed = false
        ActivityLog.unlisten(feedListener)
    }

    // ---------------------------------------------------------------------- actions

    /** Pauses or resumes Claude at once. Hub writes the feed line. The caller gives the haptic tick. */
    fun setPaused(value: Boolean) {
        Hub.setPaused(app, value)
        refresh()
    }

    /** "Try again" / "Try now": drops the link and connects afresh. */
    fun retry() {
        Hub.restart(app)
        refresh()
    }

    /**
     * Throws the key away and makes a new one. The old link stops working at once,
     * [everVisited] becomes false, and Hub writes "You made a new key" into the feed.
     */
    fun makeNewKey() {
        Hub.newToken(app)
        linkCopied = false
        refresh()
    }

    /** True when [text] could be a web address; when false show [BRIDGE_ERROR] under the field. */
    fun validBridgeAddress(text: String): Boolean = text.trim().startsWith("http", ignoreCase = true)

    /** Saves a typed bridge address and reconnects. Returns false, saving nothing, if it is not a web address. */
    fun saveBridgeAddress(text: String): Boolean {
        if (!validBridgeAddress(text)) return false
        Hub.setRelayUrl(app, text)
        refresh()
        return true
    }

    /** Forgets the typed bridge address and goes back to the one this build came with. */
    fun useBuiltInAddress() {
        Hub.setRelayUrl(app, "")
        refresh()
    }

    /** Remembers which setup page the owner is on, so setup continues there next time. */
    fun setStep(step: String) {
        Hub.setSetupStep(app, step)
    }

    /**
     * Ends setup. With [firstContact] (the Success screen's Done) it also writes "Claude
     * connected for the first time" into the feed, which can only ever be written once.
     */
    fun finishSetup(firstContact: Boolean) {
        Hub.setSetupDone(app, true)
        if (firstContact) ActivityLog.event(ActivityLog.FIRST)
        refresh()
    }

    /** Writes the first-contact feed line (at most once ever); for Home's first-contact banner. */
    fun markFirstContact() {
        ActivityLog.event(ActivityLog.FIRST)
        refreshFeed()
    }

    fun clearActivity() {
        ActivityLog.clear()
        refreshFeed()
    }

    /** A remembered yes/no fact for one-time things in the interface ("this banner was shown"). */
    fun flag(name: String): Boolean {
        flagsChanged
        return Hub.flag(app, name)
    }

    fun setFlag(name: String, value: Boolean) {
        Hub.setFlag(app, name, value)
        flagsChanged++
    }

    /** Shows a message in the snackbar. */
    fun say(text: String) {
        notice = Notice(++notices, text)
    }

    // ------------------------------------------------------- abilities: opening pages

    /** True when Android 13+ may show this switch greyed out as a "Restricted setting". */
    fun mayBeRestricted(ability: Ability): Boolean = Abilities.mayBeRestricted(ability)

    /** The runtime permissions to request for this ability; empty when it is turned on in settings instead. */
    fun runtimePermissions(ability: Ability): Array<String> = Abilities.runtimePermissions(ability)

    /**
     * Ask this only right after the owner refused Android's question for [ability]: true
     * when Android will not show the question again, so the button has to open settings
     * instead ([openFallback]). Before any refusal the answer means nothing.
     */
    fun refusedForGood(ability: Ability): Boolean {
        val host = activity as? android.app.Activity ?: return false
        val permissions = Abilities.runtimePermissions(ability)
        return permissions.isNotEmpty() && permissions.none { host.shouldShowRequestPermissionRationale(it) }
    }

    /** "Samsung", "OnePlus", … when this phone needs the extra battery step; null otherwise. */
    fun strictBatteryMaker(): String? = Abilities.strictBatteryMaker()

    /**
     * Opens the Android page that turns this ability on. Returns false when there is no
     * such page: Pictures (use [rememberScreenshotConsent]), Notes, and Files below
     * Android 11 (request [runtimePermissions]).
     */
    fun openSettings(ability: Ability): Boolean = Abilities.openSettings(activity, ability)

    /** Opens the page to use when Android will no longer ask, and for "Open settings" to turn an ability off. */
    fun openFallback(ability: Ability): Boolean = Abilities.openFallback(activity, ability)

    /** Opens Familiar's own page in Android's settings. */
    fun openAppPage(): Boolean = Abilities.openAppPage(activity)

    /** Opens Claude's connector settings in the browser. */
    fun openClaudeSettings() {
        start(Intent(Intent.ACTION_VIEW, Uri.parse("https://claude.ai/settings/connectors")))
    }

    private fun start(intent: Intent) {
        // Started from anything but an activity, Android insists on a new task.
        if (activity !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            activity.startActivity(intent)
        } catch (_: Exception) {
            say("Couldn't open that on this phone.")
        }
    }

    // ------------------------------------------------------------ copying and sending

    /**
     * The command that adds this phone to Claude Code. [local] gives the same-Wi-Fi
     * version (only meaningful when [wifiAddress] is not null). With [hideKey] the key
     * is replaced by dots: that is the version to show; copy the other.
     */
    fun command(local: Boolean, hideKey: Boolean): String {
        val address = if (local) "http://${wifiAddress ?: "this-phone"}:${Hub.PORT}/mcp" else "$relayUrl/mcp"
        val shownKey = if (hideKey) "••••" else key
        return "claude mcp add --transport http phone $address --header \"Authorization: Bearer $shownKey\""
    }

    /** Copies the full link. Android 13+ shows its own "copied" note; older versions get a snackbar. */
    fun copyLink() {
        if (linkUrl.isEmpty()) return
        if (copy("This phone's link", linkUrl, secret = true)) {
            linkCopied = true
            if (Build.VERSION.SDK_INT < 33) say("Link copied")
        }
    }

    /** Copies the real Claude Code command, key included. */
    fun copyCommand(local: Boolean) {
        if (copy("Command", command(local, hideKey = false), secret = true) && Build.VERSION.SDK_INT < 33) say("Command copied")
    }

    /** Copies the sentence to say to Claude. */
    fun copySentence() {
        if (copy("Sentence", HELLO_SENTENCE, secret = false) && Build.VERSION.SDK_INT < 33) say("Copied")
    }

    private fun copy(label: String, text: String, secret: Boolean): Boolean = try {
        val clip = ClipData.newPlainText(label, text)
        if (secret && Build.VERSION.SDK_INT >= 24) {
            // Keeps the key out of the clipboard preview and off the keyboard's suggestions.
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        true
    } catch (_: Exception) {
        say("Couldn't copy that.")
        false
    }

    /** "Send to my computer": Android's share sheet with the full link. */
    fun shareLink() {
        if (linkUrl.isEmpty()) return
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, linkUrl)
        start(Intent.createChooser(send, "Send this phone's link"))
    }

    companion object {
        /** What to ask Claude first. Shown in the quote box on Connect and Success. */
        const val HELLO_SENTENCE = "Use my phone and tell me what's on its screen."

        /** Shown under a bridge address field when the text is not a web address. */
        const val BRIDGE_ERROR = "That doesn't look like a web address. It should start with https://"
    }
}
