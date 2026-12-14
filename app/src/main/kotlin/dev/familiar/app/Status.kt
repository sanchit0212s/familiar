package dev.familiar.app

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings

/** Whether Claude can reach this phone over the internet. */
enum class LinkStatus { NotSetUp, Connecting, Connected, Retrying, Offline }

/** The facts the screens show, worked out in one place so no screen has to know how. */
object Status {
    /** How long after an action ends the phone still counts as "working", so the state does not flicker between steps. */
    const val WORKING_TAIL_MS = 4000L

    /** The state of the link right now. Cheap enough to ask every second. */
    fun link(context: Context): LinkStatus {
        if (Hub.relayUrl(context).isEmpty()) return LinkStatus.NotSetUp
        if (!online(context)) return LinkStatus.Offline
        val status = Hub.relayStatus()
        return when {
            status == "connected" -> LinkStatus.Connected
            status == "starting" -> LinkStatus.Connecting
            else -> LinkStatus.Retrying
        }
    }

    /** True when the phone has any network at all. */
    fun online(context: Context): Boolean = try {
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetwork != null
    } catch (_: Exception) {
        // Not being able to ask is no reason to tell the owner he is offline.
        true
    }

    /** True while Claude is acting, or finished its last step a moment ago. */
    fun working(now: Long = System.currentTimeMillis()): Boolean {
        if (ActivityLog.running() != null) return true
        val ended = ActivityLog.lastEndedAt
        return ended > 0 && now - ended in 0 until WORKING_TAIL_MS
    }

    /** The sentence for what Claude is doing this second ("Opening WhatsApp…"), or null between steps. */
    fun currentAction(): String? = ActivityLog.running()?.text

    /**
     * This phone's address on the local network, for the same-Wi-Fi command; null when it
     * is not on Wi-Fi (or a wired or shared network).
     */
    fun wifiAddress(): String? = try {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("eth") || it.name.startsWith("ap")) }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is java.net.Inet4Address }?.hostAddress
    } catch (_: Exception) {
        null
    }

    /** False when the owner has turned animations off in Android's settings; then nothing should move. */
    fun animationsOn(context: Context): Boolean = try {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
    } catch (_: Exception) {
        true
    }
}

/** The things the owner can allow Familiar to do, in the order setup asks for them. */
enum class Ability(
    /** Stable name, used for the setup page key and for remembering things about it. */
    val key: String,
    /** What the owner calls it. */
    val title: String,
) {
    Touch("touch", "See and touch the screen"),
    Pictures("pictures", "Take screenshots"),
    Awake("awake", "Stay awake"),
    Notifications("notifications", "Read notifications"),
    Files("files", "Use files"),
    Notes("notes", "Leave you notes");

    companion object {
        fun fromKey(key: String?): Ability? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Whether each ability is on, and how to open the Android page that turns it on. All the
 * platform knowledge about abilities lives here; screens only ask and open.
 */
object Abilities {
    const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"

    /** Phone makers whose own battery savers ignore Android's exemption. */
    private val strictMakers = setOf("xiaomi", "redmi", "poco", "oppo", "vivo", "realme", "oneplus", "samsung", "huawei", "honor")

    /** Whether this ability exists on this version of Android (some are built in or not needed). */
    fun applies(ability: Ability): Boolean = when (ability) {
        // Android 11 and later let the accessibility service take screenshots itself.
        Ability.Pictures -> Build.VERSION.SDK_INT < 30
        // Before Android 13 apps could post notifications without asking.
        Ability.Notes -> Build.VERSION.SDK_INT >= 33
        else -> true
    }

    /** The abilities this phone has, in setup order. */
    fun all(): List<Ability> = Ability.entries.filter { applies(it) }

    fun isOn(context: Context, ability: Ability): Boolean = when (ability) {
        Ability.Touch -> ControlService.instance != null
        Ability.Pictures -> Capture.describe().startsWith("on")
        Ability.Awake -> try {
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)
        } catch (_: Exception) {
            false
        }
        Ability.Notifications -> notificationAccessOn(context)
        Ability.Files ->
            if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
            else context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        Ability.Notes ->
            Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    /** Android lists the allowed listeners as "package/class:package/class"; ours must be the package of one of them. */
    private fun notificationAccessOn(context: Context): Boolean {
        val listed = try {
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        } catch (_: Exception) {
            null
        } ?: return false
        return listed.split(':').any { it.substringBefore('/') == context.packageName }
    }

    /** How many of this phone's abilities are on, and how many there are: "{first} of {second} on". */
    fun count(context: Context): Pair<Int, Int> {
        val all = all()
        return all.count { isOn(context, it) } to all.size
    }

    // Remembering which abilities have ever been on, so the app can tell "he skipped it"
    // (say nothing) from "it was on and Android turned it off" (tell him).

    private fun memory(context: Context) = context.getSharedPreferences("familiar", Context.MODE_PRIVATE)

    /** Notes every ability that is on right now. Call it whenever the abilities are checked. */
    fun remember(context: Context) {
        val prefs = memory(context)
        var edit: android.content.SharedPreferences.Editor? = null
        for (ability in all()) {
            val name = "was_on_${ability.key}"
            if (!prefs.getBoolean(name, false) && isOn(context, ability)) edit = (edit ?: prefs.edit()).putBoolean(name, true)
        }
        edit?.apply()
    }

    /** True if [remember] has ever seen this ability on. */
    fun wasEverOn(context: Context, ability: Ability): Boolean = memory(context).getBoolean("was_on_${ability.key}", false)

    /** True when an ability the owner once turned on is off now and exists on this phone. */
    fun lapsed(context: Context, ability: Ability): Boolean =
        applies(ability) && wasEverOn(context, ability) && !isOn(context, ability)

    /**
     * On Android 13 and later, sideloaded apps find these two switches greyed out
     * ("Restricted setting") until the owner allows restricted settings on the app's page.
     */
    fun mayBeRestricted(ability: Ability): Boolean =
        Build.VERSION.SDK_INT >= 33 && (ability == Ability.Touch || ability == Ability.Notifications)

    /**
     * The runtime permissions that grant this ability, to request with Android's own
     * dialog; empty when the ability is turned on from a settings page instead.
     */
    fun runtimePermissions(ability: Ability): Array<String> = when {
        ability == Ability.Files && Build.VERSION.SDK_INT < 30 ->
            arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        ability == Ability.Notes && Build.VERSION.SDK_INT >= 33 -> arrayOf(POST_NOTIFICATIONS)
        else -> emptyArray()
    }

    /**
     * The maker's name, capitalised ("Samsung"), when this phone has its own battery
     * saver that needs a second step after "Stay awake"; null on other phones.
     */
    fun strictBatteryMaker(): String? {
        val maker = (Build.MANUFACTURER ?: "").lowercase().trim()
        if (maker !in strictMakers) return null
        return if (maker == "oneplus") "OnePlus" else maker.replaceFirstChar { it.uppercase() }
    }

    /**
     * The ability whose being off most likely explains why this tool just failed, or null
     * if none is off that the tool depends on.
     */
    fun missingFor(context: Context, tool: String): Ability? {
        val needsTouch = tool in setOf("screenshot", "zoom", "tap", "swipe", "scroll", "type", "key", "wait", "open_app", "open_url", "intent")
        return when {
            needsTouch && !isOn(context, Ability.Touch) -> Ability.Touch
            (tool == "screenshot" || tool == "zoom") && applies(Ability.Pictures) && !isOn(context, Ability.Pictures) -> Ability.Pictures
            tool == "notifications" && NotifListener.instance == null && !isOn(context, Ability.Notifications) -> Ability.Notifications
            (tool == "file_list" || tool == "file_read" || tool == "file_write") && !isOn(context, Ability.Files) -> Ability.Files
            tool == "notify" && !isOn(context, Ability.Notes) -> Ability.Notes
            else -> null
        }
    }

    // ------------------------------------------------------------------ pages

    private fun packageUri(context: Context): Uri = Uri.parse("package:${context.packageName}")

    /** Familiar's own page in Android's settings (permissions, battery, "Allow restricted settings"). */
    fun appPageIntent(context: Context): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context))

    /**
     * Android's Accessibility page. The extras ask Settings to scroll to and highlight
     * Familiar's entry; versions that do not know them ignore them.
     */
    fun accessibilityIntent(context: Context): Intent {
        val component = ComponentName(context.packageName, ControlService::class.java.name).flattenToString()
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .putExtra(":settings:fragment_args_key", component)
            .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", component) })
    }

    /** The list of apps allowed to read notifications. */
    fun notificationAccessIntent(context: Context): Intent {
        val component = ComponentName(context.packageName, NotifListener::class.java.name).flattenToString()
        return Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
            .putExtra(":settings:fragment_args_key", component)
            .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", component) })
    }

    /** Android's "let this app ignore battery saving?" question. */
    fun stayAwakeIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri(context))

    /** The "Allow access to manage all files" switch (Android 11 and later). */
    fun allFilesIntent(context: Context): Intent =
        Intent("android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION", packageUri(context))

    /** Familiar's notification settings, for when Android will no longer show its own question. */
    fun appNotificationsIntent(context: Context): Intent =
        Intent("android.settings.APP_NOTIFICATION_SETTINGS")
            .putExtra("android.provider.extra.APP_PACKAGE", context.packageName)

    /**
     * Android's "start recording the screen?" question (Android 8 to 10). Launch it for a
     * result and pass an OK result to [Capture.grant].
     */
    fun screenCaptureIntent(context: Context): Intent =
        (context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).createScreenCaptureIntent()

    /**
     * The settings page where this ability is turned on or off, or null when it is
     * granted another way: [runtimePermissions] for Files below Android 11 and for Notes,
     * [screenCaptureIntent] for Pictures.
     */
    fun settingsIntent(context: Context, ability: Ability): Intent? = when (ability) {
        Ability.Touch -> accessibilityIntent(context)
        Ability.Pictures -> null
        Ability.Awake -> stayAwakeIntent(context)
        Ability.Notifications -> notificationAccessIntent(context)
        Ability.Files -> if (Build.VERSION.SDK_INT >= 30) allFilesIntent(context) else null
        Ability.Notes -> null
    }

    /**
     * Where to send the owner when Android will not ask any more (he refused for good),
     * and where "To turn this off, use Android's settings" leads.
     */
    fun fallbackIntent(context: Context, ability: Ability): Intent = when (ability) {
        Ability.Notes -> appNotificationsIntent(context)
        // An exemption that is already given is taken back from the list, not by asking again.
        Ability.Awake -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        else -> settingsIntent(context, ability) ?: appPageIntent(context)
    }

    /**
     * Opens a settings page, falling back to Familiar's app page if this phone does not
     * have it. Returns false only if nothing could be opened at all.
     */
    fun open(context: Context, intent: Intent): Boolean {
        // Started from anything but an activity, Android insists on a new task.
        fun prepared(it: Intent) = if (context is Activity) it else it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(prepared(intent))
            true
        } catch (_: Exception) {
            try {
                context.startActivity(prepared(appPageIntent(context)))
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    /**
     * Opens the page that turns this ability on. Returns false when there is no such page
     * and the caller has to ask another way (see [settingsIntent]). For Touch it also
     * arranges for the owner to be brought back to Familiar the moment the switch is on.
     */
    fun openSettings(context: Context, ability: Ability): Boolean {
        val intent = settingsIntent(context, ability) ?: return false
        if (ability == Ability.Touch && !isOn(context, Ability.Touch)) Hub.expectTouch(context)
        return open(context, intent)
    }

    /** Opens the page where an ability that is on can be turned off again, or that Android no longer asks about. */
    fun openFallback(context: Context, ability: Ability): Boolean {
        if (ability == Ability.Touch && !isOn(context, Ability.Touch)) Hub.expectTouch(context)
        return open(context, fallbackIntent(context, ability))
    }

    /** Opens Familiar's app page: for "Allow restricted settings" and for the maker's own battery setting. */
    fun openAppPage(context: Context): Boolean = open(context, appPageIntent(context))
}
