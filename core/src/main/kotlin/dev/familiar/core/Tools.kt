package dev.familiar.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Everything the tools need from a phone. The Android app implements this. */
interface PhoneDriver {
    /** The current screen as an indexed element list, plus a screenshot when [image] is true. */
    fun observe(image: Boolean): ToolResult
    fun zoom(x0: Int, y0: Int, x1: Int, y1: Int): ToolResult
    fun tap(element: Int?, x: Int?, y: Int?, count: Int, long: Boolean): String
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int): String
    fun scroll(direction: String, amount: Int, element: Int?, x: Int?, y: Int?): String
    fun type(text: String, element: Int?, replace: Boolean, submit: Boolean): String
    fun key(name: String): String
    /** Blocks until the screen stops changing, or a short limit passes. */
    fun settle()
    fun openApp(name: String): String
    fun listApps(): String
    fun openUrl(url: String): String
    fun intent(action: String?, data: String?, pkg: String?, cls: String?, extras: Map<String, String>): String
    fun notifications(): String
    fun clipboard(set: String?): String
    fun deviceInfo(): String
    fun shell(command: String, timeoutSeconds: Int): String
    fun fileList(path: String): String
    fun fileRead(path: String): ToolResult
    fun fileWrite(path: String, text: String?, base64: String?): String
    fun download(url: String, name: String?): String
    fun notify(title: String, text: String): String
    fun speak(text: String): String
}

const val INSTRUCTIONS = """This server is a real Android phone that you operate the way a person would.

How to work:
- Start with `screenshot`. It returns a numbered list of what is on screen, and a picture.
- Act on things by their number: `tap {element: 12}`. Numbers are only valid for the most recent screen reading, and every action returns a fresh reading, so always use the newest numbers.
- Coordinates are an alternative for things that have no number (games, canvases, maps). They are pixels in the screenshot you were given.
- Every action waits for the screen to settle and returns the new element list. Add `"screenshot": true` to an action when you also need to see the result; the list alone is cheaper and usually enough.
- Prefer `open_app` and `open_url` over hunting for icons. Use `type` for text rather than tapping keyboard keys.
- `scroll` direction is where you want to look: "down" shows content further down.
- If a screen shows as black in the picture, the app blocks capture; the element list still works.
- The phone may be locked or asleep: `key {text: "wake"}`, then swipe up.
"""

private fun schema(required: List<String> = emptyList(), props: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties", props)
        if (required.isNotEmpty()) putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
        put("additionalProperties", false)
    }

private fun kotlinx.serialization.json.JsonObjectBuilder.prop(name: String, type: String, description: String) {
    putJsonObject(name) {
        put("type", type)
        put("description", description)
    }
}

private fun kotlinx.serialization.json.JsonObjectBuilder.coordinate(name: String, description: String) {
    putJsonObject(name) {
        put("type", "array")
        putJsonObject("items") { put("type", "integer") }
        put("minItems", 2)
        put("maxItems", 2)
        put("description", description)
    }
}

private const val SHOT = "Also return a picture of the screen after the action. Default false."

fun buildTools(driver: PhoneDriver): List<ToolDef> {
    /** Runs an action, lets the screen settle, and appends the new screen reading. */
    fun acted(args: JsonObject, action: () -> String): ToolResult {
        val note = action()
        driver.settle()
        val after = driver.observe(args.bool("screenshot"))
        return ToolResult(note + "\n\n" + after.text, after.image, after.imageMime)
    }

    return listOf(
        ToolDef(
            "screenshot",
            "Read the phone's screen: a numbered list of visible elements (text, role, position) and a picture. Call this first, and whenever you are unsure what is showing.",
            schema { prop("image", "boolean", "Include the picture. Default true; false returns only the element list, which is faster.") },
            readOnly = true,
        ) { args -> driver.observe(args.bool("image", true)) },

        ToolDef(
            "zoom",
            "Look closely at part of the screen at full resolution, for small text the screenshot leaves unreadable.",
            schema(listOf("region")) {
                putJsonObject("region") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "integer") }
                    put("minItems", 4)
                    put("maxItems", 4)
                    put("description", "[x0, y0, x1, y1] in screenshot pixels.")
                }
            },
            readOnly = true,
        ) { args ->
            val region = (args["region"] as? kotlinx.serialization.json.JsonArray)?.map { (it as JsonPrimitive).content.toDouble().toInt() }
            if (region == null || region.size != 4) throw IllegalArgumentException("region must be [x0, y0, x1, y1]")
            driver.zoom(region[0], region[1], region[2], region[3])
        },

        ToolDef(
            "tap",
            "Tap an element by its number from the latest screen reading, or tap a coordinate. Set long for a press-and-hold, count 2 for a double tap.",
            schema {
                prop("element", "integer", "Element number from the latest screen reading.")
                coordinate("coordinate", "[x, y] in screenshot pixels, when there is no element number.")
                prop("long", "boolean", "Press and hold instead of tapping.")
                prop("count", "integer", "Number of taps, 1 or 2. Default 1.")
                prop("screenshot", "boolean", SHOT)
            },
            readOnly = false,
        ) { args ->
            val point = args.point("coordinate")
            val element = args.int("element")
            if (element == null && point == null) throw IllegalArgumentException("Give an element number or a coordinate.")
            acted(args) { driver.tap(element, point?.first, point?.second, (args.int("count") ?: 1).coerceIn(1, 2), args.bool("long")) }
        },

        ToolDef(
            "swipe",
            "Drag a finger from one point to another: dismiss things, pull to refresh, move sliders, drag items. For plain scrolling use scroll.",
            schema(listOf("start_coordinate", "coordinate")) {
                coordinate("start_coordinate", "[x, y] where the finger goes down, in screenshot pixels.")
                coordinate("coordinate", "[x, y] where the finger lifts.")
                prop("duration_ms", "integer", "How long the drag takes. Default 300; use 800 or more to drag an item.")
                prop("screenshot", "boolean", SHOT)
            },
            readOnly = false,
        ) { args ->
            val from = args.point("start_coordinate") ?: throw IllegalArgumentException("Missing start_coordinate")
            val to = args.point("coordinate") ?: throw IllegalArgumentException("Missing coordinate")
            acted(args) { driver.swipe(from.first, from.second, to.first, to.second, (args.int("duration_ms") ?: 300).coerceIn(50, 10_000)) }
        },

        ToolDef(
            "scroll",
            "Scroll the screen or one scrollable element. The direction is where you want to look: \"down\" reveals content further down.",
            schema(listOf("scroll_direction")) {
                putJsonObject("scroll_direction") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("up", "down", "left", "right").forEach { add(JsonPrimitive(it)) } }
                }
                prop("scroll_amount", "integer", "How far, 1 to 10. 5 is about half a screen. Default 5.")
                prop("element", "integer", "Scroll inside this element instead of the whole screen.")
                coordinate("coordinate", "[x, y] to scroll around, as an alternative to element.")
                prop("screenshot", "boolean", SHOT)
            },
            readOnly = false,
        ) { args ->
            val direction = args.need("scroll_direction")
            if (direction !in setOf("up", "down", "left", "right")) throw IllegalArgumentException("scroll_direction must be up, down, left or right")
            val point = args.point("coordinate")
            acted(args) { driver.scroll(direction, (args.int("scroll_amount") ?: 5).coerceIn(1, 10), args.int("element"), point?.first, point?.second) }
        },

        ToolDef(
            "type",
            "Type text into the focused field, or into a given element (which is tapped first). The result shows the field afterwards so you can confirm it took.",
            schema(listOf("text")) {
                prop("text", "string", "The text to enter.")
                prop("element", "integer", "Field to type into. Omit to use the field that already has focus.")
                prop("replace", "boolean", "Clear what the field holds first. Default false (append).")
                prop("submit", "boolean", "Press the keyboard's enter/search/send key afterwards.")
                prop("screenshot", "boolean", SHOT)
            },
            readOnly = false,
        ) { args ->
            acted(args) { driver.type(args.need("text"), args.int("element"), args.bool("replace"), args.bool("submit")) }
        },

        ToolDef(
            "key",
            "Press a phone button or system action: back, home, recents, notifications, quick_settings, enter, delete, wake, lock, power_menu, volume_up, volume_down, take_screenshot.",
            schema(listOf("text")) {
                prop("text", "string", "The key name.")
                prop("repeat", "integer", "Press it this many times. Default 1.")
                prop("screenshot", "boolean", SHOT)
            },
            readOnly = false,
        ) { args ->
            val name = args.need("text").lowercase().trim()
            val times = (args.int("repeat") ?: 1).coerceIn(1, 50)
            acted(args) {
                var last = ""
                repeat(times) { last = driver.key(name); if (times > 1) Thread.sleep(120) }
                last
            }
        },

        ToolDef(
            "wait",
            "Wait for something slow (a download, a page load, a code arriving), then read the screen again.",
            schema(listOf("duration")) {
                prop("duration", "number", "Seconds to wait, up to 60.")
                prop("screenshot", "boolean", "Also return a picture afterwards. Default false.")
            },
            readOnly = true,
        ) { args ->
            val seconds = ((args["duration"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 1.0).coerceIn(0.0, 60.0)
            Thread.sleep((seconds * 1000).toLong())
            val after = driver.observe(args.bool("screenshot"))
            ToolResult("Waited ${seconds}s.\n\n" + after.text, after.image, after.imageMime)
        },

        ToolDef(
            "open_app",
            "Open an installed app by its name (\"WhatsApp\") or package (\"com.whatsapp\"). Faster and more reliable than finding its icon.",
            schema(listOf("name")) {
                prop("name", "string", "App name or package name.")
                prop("screenshot", "boolean", SHOT)
            },
            readOnly = false,
        ) { args -> acted(args) { driver.openApp(args.need("name")) } },

        ToolDef(
            "list_apps",
            "List the apps installed on the phone, with their package names.",
            schema {},
            readOnly = true,
        ) { ToolResult(driver.listApps()) },

        ToolDef(
            "open_url",
            "Open a link on the phone. Web links open in the browser; app links (tel:, mailto:, geo:, market:, upi: and app deep links) open the matching app.",
            schema(listOf("url")) {
                prop("url", "string", "The link to open.")
                prop("screenshot", "boolean", SHOT)
            },
            readOnly = false,
        ) { args -> acted(args) { driver.openUrl(args.need("url")) } },

        ToolDef(
            "intent",
            "Start an Android activity directly with an intent, to jump to a specific settings page or app screen (for example action android.settings.WIFI_SETTINGS).",
            schema {
                prop("action", "string", "Intent action, such as android.intent.action.VIEW.")
                prop("data", "string", "Data URI.")
                prop("package", "string", "Target package.")
                prop("class", "string", "Target activity class; needs package.")
                putJsonObject("extras") {
                    put("type", "object")
                    put("description", "String extras to attach.")
                    putJsonObject("additionalProperties") { put("type", "string") }
                }
                prop("screenshot", "boolean", SHOT)
            },
            readOnly = false,
        ) { args ->
            val extras = args.obj("extras")?.mapValues { (it.value as? JsonPrimitive)?.contentOrNull ?: it.value.toString() } ?: emptyMap()
            acted(args) { driver.intent(args.str("action"), args.str("data"), args.str("package"), args.str("class"), extras) }
        },

        ToolDef(
            "notifications",
            "Read the phone's current notifications without opening the shade: app, title, text and age. Use this for one-time codes and incoming messages.",
            schema {},
            readOnly = true,
        ) { ToolResult(driver.notifications()) },

        ToolDef(
            "clipboard",
            "Put text on the phone's clipboard, or read what is there.",
            schema { prop("set", "string", "Text to copy. Omit to read the clipboard instead.") },
            readOnly = false,
        ) { args -> ToolResult(driver.clipboard(args.str("set"))) },

        ToolDef(
            "device_info",
            "Facts about the phone: model, Android version, battery, network address, whether the screen is on or locked, and which abilities are switched on.",
            schema {},
            readOnly = true,
        ) { ToolResult(driver.deviceInfo()) },

        ToolDef(
            "shell",
            "Run a shell command on the phone as the Familiar app's own user (not root). Good for getprop, ls, cat, ping, pm path and similar.",
            schema(listOf("command")) {
                prop("command", "string", "The command line, run with sh -c.")
                prop("timeout", "integer", "Seconds before it is stopped. Default 20, up to 120.")
            },
            readOnly = false,
        ) { args -> ToolResult(driver.shell(args.need("command"), (args.int("timeout") ?: 20).coerceIn(1, 120))) },

        ToolDef(
            "file_list",
            "List a folder in the phone's shared storage, newest first. Paths are relative to shared storage: \"Pictures/Screenshots\", \"DCIM/Camera\", \"Download\".",
            schema { prop("path", "string", "Folder path. Omit for the top of shared storage.") },
            readOnly = true,
        ) { args -> ToolResult(driver.fileList(args.str("path") ?: "")) },

        ToolDef(
            "file_read",
            "Read a file from the phone's shared storage. Images come back as pictures, text as text.",
            schema(listOf("path")) { prop("path", "string", "File path relative to shared storage.") },
            readOnly = true,
        ) { args -> driver.fileRead(args.need("path")) },

        ToolDef(
            "file_write",
            "Write a file into the phone's shared storage.",
            schema(listOf("path")) {
                prop("path", "string", "File path relative to shared storage, such as Download/notes.txt.")
                prop("text", "string", "Text content.")
                prop("base64", "string", "Binary content as base64, instead of text.")
            },
            readOnly = false,
        ) { args ->
            if (args.str("text") == null && args.str("base64") == null) throw IllegalArgumentException("Give text or base64.")
            ToolResult(driver.fileWrite(args.need("path"), args.str("text"), args.str("base64")))
        },

        ToolDef(
            "download",
            "Download a file from a URL into the phone's Download folder. Its notification can then be tapped to open or install it.",
            schema(listOf("url")) {
                prop("url", "string", "Where to fetch the file from.")
                prop("name", "string", "File name to save as. Default: taken from the URL.")
            },
            readOnly = false,
        ) { args -> ToolResult(driver.download(args.need("url"), args.str("name"))) },

        ToolDef(
            "notify",
            "Show a notification on the phone, to tell its owner something.",
            schema(listOf("text")) {
                prop("title", "string", "Short heading. Default \"Claude\".")
                prop("text", "string", "The message.")
            },
            readOnly = false,
        ) { args -> ToolResult(driver.notify(args.str("title") ?: "Claude", args.need("text"))) },

        ToolDef(
            "speak",
            "Say something aloud through the phone's speaker.",
            schema(listOf("text")) { prop("text", "string", "What to say.") },
            readOnly = false,
        ) { args -> ToolResult(driver.speak(args.need("text"))) },
    )
}
