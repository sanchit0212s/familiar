package dev.familiar.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A pretend phone that records what it was asked to do. */
class FakeDriver : PhoneDriver {
    val log = ArrayList<String>()
    override fun observe(image: Boolean) = ToolResult("[0] Button \"OK\" (10,10) click", if (image) byteArrayOf(1, 2, 3) else null)
    override fun zoom(x0: Int, y0: Int, x1: Int, y1: Int) = ToolResult("", byteArrayOf(9))
    override fun tap(element: Int?, x: Int?, y: Int?, count: Int, long: Boolean): String { log += "tap $element $x $y $count $long"; return "Tapped." }
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int): String { log += "swipe"; return "Swiped." }
    override fun scroll(direction: String, amount: Int, element: Int?, x: Int?, y: Int?): String { log += "scroll $direction $amount"; return "Scrolled." }
    override fun type(text: String, element: Int?, replace: Boolean, submit: Boolean): String { log += "type $text $submit"; return "Typed." }
    override fun key(name: String): String { log += "key $name"; return "Pressed $name." }
    override fun settle() { log += "settle" }
    override fun openApp(name: String): String { if (name == "nope") throw IllegalStateException("No app called nope"); return "Opened." }
    override fun listApps() = "Chrome (com.android.chrome)"
    override fun openUrl(url: String) = "Opened."
    override fun intent(action: String?, data: String?, pkg: String?, cls: String?, extras: Map<String, String>) = "Started $action $extras"
    override fun notifications() = "none"
    override fun clipboard(set: String?) = set ?: "empty"
    override fun deviceInfo() = "Fake phone"
    override fun shell(command: String, timeoutSeconds: Int) = "out"
    override fun fileList(path: String) = ""
    override fun fileRead(path: String) = ToolResult("hi")
    override fun fileWrite(path: String, text: String?, base64: String?) = "Wrote."
    override fun download(url: String, name: String?) = "Queued."
    override fun notify(title: String, text: String) = "Shown."
    override fun speak(text: String) = "Said."
}

class EndToEndTest {
    private val driver = FakeDriver()
    private val mcp = McpServer("familiar", "test", INSTRUCTIONS, buildTools(driver))

    private fun call(name: String, args: String) =
        Json.parseToJsonElement(mcp.handle("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$name","arguments":$args}}""")!!)
            .jsonObject["result"]!!.jsonObject

    @Test
    fun handshake() {
        val init = Json.parseToJsonElement(mcp.handle("""{"jsonrpc":"2.0","id":0,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}""")!!).jsonObject
        assertEquals("2025-06-18", init["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
        val unknown = Json.parseToJsonElement(mcp.handle("""{"jsonrpc":"2.0","id":0,"method":"initialize","params":{"protocolVersion":"2099-01-01"}}""")!!).jsonObject
        assertEquals(McpServer.SUPPORTED_VERSIONS.first(), unknown["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
        assertEquals(null, mcp.handle("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
        val list = Json.parseToJsonElement(mcp.handle("""{"jsonrpc":"2.0","id":"a","method":"tools/list"}""")!!).jsonObject
        val tools = list["result"]!!.jsonObject["tools"]!!.jsonArray
        assertTrue(tools.size >= 20)
        assertTrue(tools.all { it.jsonObject["inputSchema"]!!.jsonObject["type"]!!.jsonPrimitive.content == "object" })
        val missing = Json.parseToJsonElement(mcp.handle("""{"jsonrpc":"2.0","id":2,"method":"nope"}""")!!).jsonObject
        assertEquals(-32601, missing["error"]!!.jsonObject["code"]!!.jsonPrimitive.content.toInt())
        assertTrue(mcp.handle("not json")!!.contains("-32700"))
    }

    @Test
    fun actionsReturnFreshScreen() {
        val tapped = call("tap", """{"element":0}""")
        val text = tapped["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(text.startsWith("Tapped.") && text.contains("[0] Button"))
        assertEquals(1, tapped["content"]!!.jsonArray.size)
        assertEquals(listOf("tap 0 null null 1 false", "settle"), driver.log)

        val withShot = call("tap", """{"coordinate":[5,6],"screenshot":true}""")
        assertEquals("image", withShot["content"]!!.jsonArray[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("AQID", withShot["content"]!!.jsonArray[1].jsonObject["data"]!!.jsonPrimitive.content)

        assertEquals(2, call("screenshot", "{}")["content"]!!.jsonArray.size)
        assertEquals(1, call("screenshot", """{"image":false}""")["content"]!!.jsonArray.size)
        assertEquals("image", call("zoom", """{"region":[0,0,10,10]}""")["content"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun failuresAreReadableResults() {
        val noTarget = call("tap", "{}")
        assertEquals(true, noTarget["isError"]!!.jsonPrimitive.content.toBoolean())
        val noApp = call("open_app", """{"name":"nope"}""")
        assertTrue(noApp["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.contains("No app called nope"))
        val extras = call("intent", """{"action":"a","extras":{"k":"v"}}""")
        assertTrue(extras["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.contains("{k=v}"))
    }

    @Test
    fun callbacksBracketEachToolCall() {
        val events = ArrayList<String>()
        var refuse = false
        val watched = McpServer(
            "familiar", "test", INSTRUCTIONS, buildTools(driver),
            gate = { if (refuse) "paused" else null },
            start = { tool, args -> events += "start $tool ${args["text"]?.jsonPrimitive?.content}" },
            observer = { tool, _, failed, _ -> events += "end $tool $failed" },
        )
        fun run(name: String, args: String) = Json.parseToJsonElement(
            watched.handle("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$name","arguments":$args}}""")!!
        ).jsonObject["result"]!!.jsonObject

        // Start comes before the tool touches the phone, the observer after.
        run("key", """{"text":"home"}""")
        assertEquals(listOf("start key home", "end key false"), events)
        assertTrue(driver.log.contains("key home"))

        // A tool that fails is still started, then reported as failed.
        events.clear()
        run("open_app", """{"name":"nope"}""")
        assertEquals(listOf("start open_app null", "end open_app true"), events)

        // A refused call never starts, but the observer still hears about it.
        events.clear()
        driver.log.clear()
        refuse = true
        val refused = run("key", """{"text":"back"}""")
        assertEquals(true, refused["isError"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(listOf("end key true"), events)
        assertTrue(driver.log.isEmpty())

        // A start callback that throws must not stop the tool.
        val fragile = McpServer("familiar", "test", INSTRUCTIONS, buildTools(driver), start = { _, _ -> throw IllegalStateException("boom") })
        val reply = fragile.handle("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"key","arguments":{"text":"home"}}}""")!!
        assertTrue(reply.contains("Pressed home."))
    }

    private fun post(url: String, body: String, bearer: String?): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        if (bearer != null) c.setRequestProperty("Authorization", "Bearer $bearer")
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        return code to text
    }

    @Test
    fun httpServerChecksTheToken() {
        val server = HttpServer(18765, "secret-token-secret-token", mcp::handle)
        server.start()
        try {
            val ping = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""
            assertEquals(401, post("http://127.0.0.1:18765/mcp", ping, null).first)
            assertEquals(401, post("http://127.0.0.1:18765/mcp", ping, "wrong").first)
            val ok = post("http://127.0.0.1:18765/mcp", ping, "secret-token-secret-token")
            assertEquals(200, ok.first)
            assertTrue(ok.second.contains("\"result\""))
            assertEquals(200, post("http://127.0.0.1:18765/mcp/secret-token-secret-token", ping, null).first)
            assertEquals(202, post("http://127.0.0.1:18765/mcp", """{"jsonrpc":"2.0","method":"notifications/initialized"}""", "secret-token-secret-token").first)
        } finally {
            server.stop()
        }
    }

    /** Needs the Node relay running; set FAMILIAR_RELAY_URL to enable. */
    @Test
    fun throughTheRelay() {
        val relay = System.getenv("FAMILIAR_RELAY_URL") ?: return
        val token = "relay-test-token-0123456789"
        // The handshake is answered by the relay itself; real work needs the phone.
        val greeted = post("$relay/mcp", """{"jsonrpc":"2.0","id":6,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}""", token)
        assertTrue(greeted.second.contains("\"protocolVersion\":\"2025-06-18\""), greeted.second)
        val offline = post("$relay/mcp", """{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"screenshot","arguments":{}}}""", token)
        assertTrue(offline.second.contains("not connected") || offline.second.contains("did not answer"), offline.second)
        val client = RelayClient(relay, token, mcp::handle)
        client.start()
        try {
            Thread.sleep(1500)
            val listed = post("$relay/mcp", """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""", token)
            assertEquals(200, listed.first)
            assertTrue(listed.second.contains("open_app"))
            val viaPath = post("$relay/mcp/$token", """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"key","arguments":{"text":"home"}}}""", null)
            assertTrue(viaPath.second.contains("Pressed home."))
            assertEquals(202, post("$relay/mcp", """{"jsonrpc":"2.0","method":"notifications/initialized"}""", token).first)
            assertEquals(401, post("$relay/mcp", "{}", null).first)
        } finally {
            client.stop()
        }
    }
}
