package dev.familiar.app

import android.content.Context
import android.content.SharedPreferences
import dev.familiar.core.bool
import dev.familiar.core.int
import dev.familiar.core.str
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Where one entry in the feed stands. */
enum class Phase { Running, Done, Failed, Blocked }

/**
 * One line in the feed: something Claude did, or something that happened to the link
 * (paused, new key, lost connection). Immutable; a change replaces the entry and keeps its id.
 */
class Deed(
    /** Stable for the life of the entry, so the list can animate rows by key. */
    val id: Long,
    /** When it started while Running; when it ended (or happened) otherwise. */
    val at: Long,
    /** The tool name, or one of the `_` names in [ActivityLog] for rows that are not tool calls. */
    val tool: String,
    val phase: Phase,
    /** The sentence to show for the current phase, already in the owner's words. */
    val text: String,
    /**
     * A fragment that is safe to keep: an app name, a web host, a file name, or for `shell`
     * the first 200 characters of the command (shown only when its row is tapped). For
     * [ActivityLog.NEEDS] it is the key of the ability that was off. Never typed text,
     * clipboard, notification or file contents.
     */
    val detail: String?,
    /** How many identical steps this row stands for; shown as "×3" when above 1. */
    val count: Int,
) {
    /** Name of the 24dp drawable for this row, for example "ic_eye". */
    val icon: String get() = Words.icon(tool)

    /** True for rows that are not tool calls (their tool name starts with an underscore). */
    val isEvent: Boolean get() = tool.startsWith("_")

    /** The sentence with its repeat count, as the feed shows it. */
    val line: String get() = if (count > 1) "$text ×$count" else text

    internal fun with(at: Long = this.at, phase: Phase = this.phase, text: String = this.text, count: Int = this.count) =
        Deed(id, at, tool, phase, text, detail, count)
}

/** The three ways to say one tool call, plus its icon and the fragment that is safe to keep. */
class Phrases(val icon: String, val now: String, val done: String, val failed: String, val detail: String? = null)

/**
 * The feed's vocabulary. Pure functions, so they can be reasoned about without a phone.
 * Privacy rule: sentences carry only app names, web hosts, file names, counts and
 * durations. Never what was typed, copied, read or printed.
 */
object Words {
    private fun trim(text: String?, limit: Int): String? {
        val flat = text.orEmpty().replace('\n', ' ').trim()
        if (flat.isEmpty()) return null
        return if (flat.length > limit) flat.take(limit) + "…" else flat
    }

    /** The last part of a path, which is all of it the feed ever shows. */
    private fun leaf(path: String?): String? = trim(path?.trim()?.trimEnd('/')?.substringAfterLast('/'), 34)

    /** The scheme of a link in lower case, or "" when it has none. */
    private fun scheme(url: String): String {
        val colon = url.indexOf(':')
        if (colon <= 0) return ""
        val head = url.substring(0, colon)
        return if (head.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' } && head.first().isLetter() && !head.contains('.')) head.lowercase() else ""
    }

    /** Just the host of a web link: no path, no query, no sign-in part, no port. */
    private fun host(url: String): String? {
        val rest = if (url.contains("://")) url.substringAfter("://") else url
        val host = rest.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@').substringBefore(':')
        return if (host.contains('.')) trim(host.lowercase(), 34) else null
    }

    fun of(tool: String, args: JsonObject): Phrases = when (tool) {
        "screenshot" -> Phrases("ic_eye", "Looking at the screen…", "Looked at the screen", "Couldn't see the screen")
        "zoom" -> Phrases("ic_eye", "Taking a closer look…", "Took a closer look", "Couldn't look closer")
        "tap" -> Phrases(
            "ic_touch", "Tapping…",
            when {
                args.bool("long") -> "Pressed and held"
                args.int("count") == 2 -> "Double-tapped"
                else -> "Tapped the screen"
            },
            "Couldn't tap that",
        )
        "type" -> {
            val length = args.str("text")?.length ?: 0
            val typed = if (length == 1) "Typed 1 character" else "Typed $length characters"
            Phrases("ic_type", "Typing…", if (args.bool("submit")) "$typed and pressed Enter" else typed, "Couldn't type there")
        }
        "scroll" -> {
            val direction = args.str("scroll_direction")?.lowercase()?.trim()
            val known = direction in setOf("up", "down", "left", "right")
            Phrases("ic_scroll", "Scrolling…", if (known) "Scrolled $direction" else "Scrolled", "Couldn't scroll")
        }
        "swipe" -> Phrases("ic_scroll", "Swiping…", "Swiped across the screen", "Couldn't swipe")
        "key" -> Phrases(
            "ic_touch", "Pressing a button…",
            when (args.str("text")?.lowercase()?.trim()) {
                "back" -> "Went back"
                "home" -> "Went to the home screen"
                "recents", "app_switch" -> "Opened recent apps"
                "notifications" -> "Pulled down notifications"
                "quick_settings" -> "Opened quick settings"
                "enter", "return" -> "Pressed Enter"
                "delete", "backspace" -> "Deleted a character"
                "wake" -> "Woke the screen"
                "lock" -> "Locked the phone"
                "volume_up" -> "Turned the volume up"
                "volume_down" -> "Turned the volume down"
                "take_screenshot" -> "Saved a screenshot"
                "power_menu", "power_dialog" -> "Opened the power menu"
                else -> "Pressed a button"
            },
            "Couldn't press that",
        )
        "open_app" -> {
            val app = trim(args.str("name"), 30)
            if (app == null) Phrases("ic_apps", "Opening an app…", "Opened an app", "Couldn't find that app")
            else Phrases("ic_apps", "Opening $app…", "Opened $app", "Couldn't open $app", app)
        }
        "list_apps" -> Phrases("ic_apps", "Checking your apps…", "Checked which apps are installed", "Couldn't check your apps")
        "open_url" -> {
            val url = args.str("url").orEmpty().trim()
            val site = when (scheme(url)) { "", "http", "https" -> host(url); else -> null }
            val done = when (scheme(url)) {
                "tel" -> "Started a call"
                "sms", "smsto", "mailto" -> "Started a message"
                "geo" -> "Opened a map"
                else -> if (site != null) "Opened $site" else "Opened a link"
            }
            Phrases("ic_open", "Opening a link…", done, "Couldn't open that link", site)
        }
        "intent" -> Phrases(
            "ic_open", "Opening a page…",
            if (args.str("action").orEmpty().startsWith("android.settings")) "Opened a settings page" else "Opened a page",
            "Couldn't open that page",
        )
        "notifications" -> Phrases("ic_bell", "Reading notifications…", "Read your notifications", "Couldn't read notifications")
        "clipboard" -> Phrases(
            "ic_copy", "Using the clipboard…",
            if (args.str("set") != null) "Copied something to the clipboard" else "Read the clipboard",
            "Couldn't use the clipboard",
        )
        "file_list" -> {
            val folder = leaf(args.str("path"))
            Phrases("ic_folder", "Looking through files…", if (folder != null) "Looked in $folder" else "Looked through your files", "Couldn't open that folder", folder)
        }
        "file_read" -> {
            val file = leaf(args.str("path"))
            Phrases("ic_folder", "Opening a file…", "Read ${file ?: "a file"}", "Couldn't read ${file ?: "that file"}", file)
        }
        "file_write" -> {
            val file = leaf(args.str("path"))
            Phrases("ic_folder", "Saving a file…", "Saved ${file ?: "a file"}", "Couldn't save ${file ?: "that file"}", file)
        }
        "download" -> {
            // Only the name Claude chose. The address is left out: its path can hold private parts.
            val file = leaf(args.str("name"))
            Phrases("ic_folder", "Downloading…", if (file != null) "Downloaded $file" else "Downloaded a file", "Couldn't download that", file)
        }
        // The command is kept so the owner can audit it, but it is only shown when he taps the row.
        "shell" -> Phrases("ic_code", "Running a command…", "Ran a command", "The command didn't work", args.str("command")?.trim()?.take(200)?.ifEmpty { null })
        "notify" -> Phrases("ic_chat", "Sending you a note…", "Sent you a notification", "Couldn't send a notification")
        "speak" -> Phrases("ic_chat", "Speaking…", "Said something out loud", "Couldn't speak")
        "wait" -> {
            val seconds = (args["duration"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 1.0
            val whole = Math.round(seconds.coerceIn(0.0, 60.0)).toInt()
            Phrases("ic_clock", "Waiting…", if (seconds < 2.0) "Waited a moment" else "Waited $whole seconds", "Something didn't work")
        }
        "device_info" -> Phrases("ic_eye", "Checking the phone…", "Checked the phone's status", "Couldn't check the phone")
        else -> Phrases("ic_touch", "Working…", "Did something on the phone", "Something didn't work")
    }

    /** The sentence for a row that is not a tool call, or null for a name this app does not know. */
    fun event(tool: String, detail: String? = null): String? = when (tool) {
        ActivityLog.FIRST -> "Claude connected for the first time"
        ActivityLog.VISIT -> "Claude stopped by"
        ActivityLog.PAUSED -> "You paused Claude"
        ActivityLog.RESUMED -> "You resumed Claude"
        ActivityLog.BLOCKED -> "Turned Claude away while paused"
        ActivityLog.NEW_KEY -> "You made a new key"
        ActivityLog.OFFLINE -> "Lost connection"
        ActivityLog.ONLINE -> "Back online"
        ActivityLog.NEEDS -> {
            val ability = Ability.entries.firstOrNull { it.key == detail }
            if (ability != null) "Claude needed \"${ability.title}\", which is off" else "Claude needed an ability that is off"
        }
        else -> null
    }

    private val noArgs = JsonObject(emptyMap())

    /** Drawable name for any row, tool call or not. */
    fun icon(tool: String): String = when (tool) {
        ActivityLog.FIRST, ActivityLog.VISIT, ActivityLog.ONLINE -> "ic_check"
        ActivityLog.PAUSED, ActivityLog.BLOCKED -> "ic_pause"
        ActivityLog.RESUMED -> "ic_play"
        ActivityLog.NEW_KEY -> "ic_key"
        ActivityLog.OFFLINE, ActivityLog.NEEDS -> "ic_warning"
        else -> of(tool, noArgs).icon
    }
}

/**
 * The rolling record of what Claude has done on this phone, newest first. It holds the
 * last [KEEP] entries and survives restarts. Every method may be called from any thread.
 */
object ActivityLog {
    const val KEEP = 200

    // Names for rows that are not tool calls. The underscore keeps them apart from real tools.
    const val PAUSED = "_paused"
    const val RESUMED = "_resumed"
    const val NEW_KEY = "_newkey"
    const val FIRST = "_first"
    const val VISIT = "_visit"
    const val OFFLINE = "_offline"
    const val ONLINE = "_online"
    const val BLOCKED = "_blocked"
    const val NEEDS = "_needs"

    /** Identical steps this close together share one row with a count. */
    private const val MERGE_WINDOW_MS = 30_000L

    private val deeds = ArrayDeque<Deed>()
    private val listeners = ArrayList<() -> Unit>()
    private var nextId = 1L
    private var store: SharedPreferences? = null

    /** Whether the "first time" row has ever been written, so it is written only once. */
    private var firstLogged = false

    /** The three sentences of each call in flight, kept so the row can be finished later. */
    private val inFlight = HashMap<Long, Phrases>()

    /** The entry the current thread began; a tool starts and ends on the same thread. */
    private val mine = ThreadLocal<Long>()

    /** Counts every finished tool call in this run. */
    @Volatile
    var total = 0L
        private set

    /** When Claude last finished doing something on this phone; 0 if never. Survives restarts. */
    @Volatile
    var lastAt = 0L
        private set

    /** When the latest tool call ended in this run; 0 if none has. Not kept across restarts. */
    @Volatile
    var lastEndedAt = 0L
        private set

    /**
     * Loads what was saved. Safe to call many times and from any entry point (the activity
     * or either service may be the first thing Android starts); only the first call reads.
     */
    fun init(context: Context) {
        synchronized(this) {
            if (store != null) return
            val prefs = context.applicationContext.getSharedPreferences("familiar_activity", Context.MODE_PRIVATE)
            store = prefs
            lastAt = prefs.getLong("last_at", 0L)
            firstLogged = prefs.getBoolean("first_logged", false)
            // Entries made before init (there should be none) stay in front of the loaded ones.
            for (deed in parse(prefs.getString("deeds", null))) {
                if (deeds.size >= KEEP) break
                deeds.addLast(deed)
            }
            nextId = maxOf(nextId, (deeds.maxOfOrNull { it.id } ?: 0L) + 1)
        }
        tell()
    }

    /**
     * Marks a tool call as under way and shows it at the top of the feed. Call it from
     * McpServer's start callback; [record] on the same thread then finishes this entry.
     */
    fun begin(tool: String, args: JsonObject) {
        val phrases = Words.of(tool, args)
        synchronized(this) {
            val deed = Deed(nextId++, System.currentTimeMillis(), tool, Phase.Running, phrases.now, phrases.detail, 1)
            inFlight[deed.id] = phrases
            mine.set(deed.id)
            push(deed)
        }
        tell()
    }

    /**
     * Finishes the entry this thread began, or adds a finished one if nothing was begun.
     * When [missing] is given, the call failed because that ability is off, and the row
     * says so instead of the usual "couldn't" sentence.
     */
    fun record(tool: String, args: JsonObject, failed: Boolean, missing: Ability? = null) {
        val now = System.currentTimeMillis()
        synchronized(this) {
            val begun = mine.get()
            mine.remove()
            val phrases = (if (begun != null) inFlight.remove(begun) else null) ?: Words.of(tool, args)
            val index = if (begun != null) deeds.indexOfFirst { it.id == begun } else -1
            val phase = if (failed) Phase.Failed else Phase.Done
            var deed = when {
                failed && missing != null ->
                    Deed(if (index >= 0) deeds[index].id else nextId++, now, NEEDS, Phase.Failed, Words.event(NEEDS, missing.key).orEmpty(), missing.key, 1)
                index >= 0 -> deeds[index].with(at = now, phase = phase, text = if (failed) phrases.failed else phrases.done)
                else -> Deed(nextId++, now, tool, phase, if (failed) phrases.failed else phrases.done, phrases.detail, 1)
            }
            // The finished row goes back to the front: its time is now, and anything logged
            // while it ran (the owner pausing, say) happened before it ended. If the row was
            // cleared away while the tool ran, it simply comes back finished.
            if (index >= 0) deeds.removeAt(index)
            push(deed)
            val at = 0
            // Fold an identical step just before it into this row, so ten taps read as "×10".
            val older = deeds.getOrNull(at + 1)
            if (older != null && older.tool == deed.tool && older.phase == deed.phase && older.text == deed.text &&
                older.detail == deed.detail && now - older.at <= MERGE_WINDOW_MS
            ) {
                deed = deed.with(count = older.count + 1)
                deeds.removeAt(at + 1)
            }
            deeds[at] = deed
            total++
            lastAt = now
            lastEndedAt = now
            save()
        }
        tell()
    }

    /**
     * Adds a row that is not a tool call: one of [PAUSED], [RESUMED], [NEW_KEY], [FIRST],
     * [VISIT], [OFFLINE], [ONLINE]. [FIRST] is only ever written once, however often it is
     * asked for, so callers need not remember whether they already did.
     */
    fun event(tool: String) {
        val text = Words.event(tool) ?: return
        synchronized(this) {
            if (tool == FIRST) {
                if (firstLogged) return
                firstLogged = true
            }
            push(Deed(nextId++, System.currentTimeMillis(), tool, Phase.Done, text, null, 1))
            save()
        }
        tell()
    }

    /**
     * Notes that a request was refused because the owner has paused Familiar. A burst of
     * refusals makes one row: the first starts it, and any within 30 s of that raise its count.
     */
    fun blocked() {
        val now = System.currentTimeMillis()
        synchronized(this) {
            val index = deeds.indexOfFirst { it.phase == Phase.Blocked }
            if (index >= 0 && now - deeds[index].at < MERGE_WINDOW_MS) {
                deeds[index] = deeds[index].with(count = deeds[index].count + 1)
            } else {
                push(Deed(nextId++, now, BLOCKED, Phase.Blocked, Words.event(BLOCKED).orEmpty(), null, 1))
            }
            save()
        }
        tell()
    }

    /** Newest first. An action that is running now is always at the front. */
    fun recent(limit: Int = KEEP): List<Deed> = synchronized(this) {
        // Tools run one at a time, so there is at most one running entry and it is nearly
        // always first already; an owner event logged mid-action is the exception.
        val running = deeds.filter { it.phase == Phase.Running }
        if (running.isEmpty() || deeds.first().phase == Phase.Running) deeds.take(limit)
        else (running + deeds.filter { it.phase != Phase.Running }).take(limit)
    }

    /** The action under way right now, if any. */
    fun running(): Deed? = synchronized(this) { deeds.firstOrNull { it.phase == Phase.Running } }

    /** How many entries are kept, for "See all". */
    fun size(): Int = synchronized(this) { deeds.size }

    /** Empties the list. It does not forget when Claude was last here. */
    fun clear() {
        synchronized(this) {
            deeds.clear()
            save()
        }
        tell()
    }

    fun listen(listener: () -> Unit) {
        synchronized(listeners) { listeners.add(listener) }
    }

    fun unlisten(listener: () -> Unit) {
        synchronized(listeners) { listeners.remove(listener) }
    }

    /** Listeners are called on whichever thread made the change, never on a promised one. */
    private fun tell() {
        val toTell = synchronized(listeners) { listeners.toList() }
        toTell.forEach { try { it() } catch (_: Throwable) {} }
    }

    // Callers hold the lock for everything below.

    private fun push(deed: Deed) {
        deeds.addFirst(deed)
        while (deeds.size > KEEP) inFlight.remove(deeds.removeLast().id)
    }

    /**
     * Writes the finished entries. Running ones are left out on purpose: if the app dies
     * mid-action there is no honest way to say how it ended, so it is not remembered at all.
     */
    private fun save() {
        val prefs = store ?: return
        val json = buildJsonArray {
            for (deed in deeds) {
                if (deed.phase == Phase.Running) continue
                add(buildJsonObject {
                    put("id", deed.id)
                    put("at", deed.at)
                    put("tool", deed.tool)
                    put("phase", deed.phase.name)
                    put("text", deed.text)
                    if (deed.detail != null) put("detail", deed.detail)
                    put("count", deed.count)
                })
            }
        }
        // apply() swaps the value in memory now and writes the file on a background thread.
        prefs.edit().putString("deeds", json.toString()).putLong("last_at", lastAt).putBoolean("first_logged", firstLogged).apply()
    }

    /** Reads saved entries, skipping any that do not parse rather than losing the whole list. */
    private fun parse(saved: String?): List<Deed> {
        if (saved.isNullOrEmpty()) return emptyList()
        val array = try { Json.parseToJsonElement(saved) as? JsonArray } catch (_: Exception) { null } ?: return emptyList()
        val out = ArrayList<Deed>()
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val phase = Phase.entries.firstOrNull { it.name == obj.str("phase") } ?: continue
            if (phase == Phase.Running) continue
            out += Deed(
                id = obj.str("id")?.toLongOrNull() ?: continue,
                at = obj.str("at")?.toLongOrNull() ?: continue,
                tool = obj.str("tool") ?: continue,
                phase = phase,
                text = obj.str("text") ?: continue,
                detail = obj.str("detail"),
                count = obj.int("count") ?: 1,
            )
        }
        return out
    }
}
