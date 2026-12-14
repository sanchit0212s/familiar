package dev.familiar.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Keeps the phone reachable from anywhere without opening it to the internet:
 * the phone long-polls a relay for requests and posts the answers back.
 */
class RelayClient(
    relayUrl: String,
    private val token: String,
    private val handler: (String) -> String?,
) {
    private val base = relayUrl.trim().trimEnd('/')
    private val workers = Executors.newCachedThreadPool { r -> Thread(r, "familiar-relay-work").apply { isDaemon = true } }

    /** Requests already taken, so one handed over twice is only done once. */
    private val seen = LinkedHashSet<String>()

    /** Requests received since the last poll, to acknowledge on the next one. */
    private val toAck = ArrayList<String>()

    @Volatile
    private var running = false

    /** One of: starting, connected, stopped, or "retrying: why". */
    @Volatile
    var status: String = "starting"
        private set

    fun start() {
        running = true
        Thread({ loop() }, "familiar-relay").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        workers.shutdownNow()
    }

    private fun loop() {
        var backoff = 1_000L
        // The first poll returns at once, so the status is known within a second.
        var hold = 0
        while (running) {
            try {
                val ack = synchronized(toAck) { toAck.joinToString(",").also { toAck.clear() } }
                val connection = open("$base/phone/poll?hold=$hold&ack=$ack", "GET", readTimeout = 40_000)
                val code = connection.responseCode
                var idleMs = 0L
                if (code == 200) {
                    val text = connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                    val envelope = Json.parseToJsonElement(text).jsonObject
                    val id = (envelope["id"] as JsonPrimitive).content
                    val body = (envelope["body"] as JsonPrimitive).content
                    synchronized(toAck) { toAck.add(id) }
                    val fresh = synchronized(seen) {
                        val added = seen.add(id)
                        while (seen.size > 128) seen.remove(seen.first())
                        added
                    }
                    if (fresh) workers.execute { answer(id, body) }
                } else if (code == 204) {
                    // A relay that cannot afford held-open requests says how long to stay away.
                    idleMs = connection.getHeaderField("X-Familiar-Idle-Ms")?.toLongOrNull()?.coerceIn(0, 60_000) ?: 0
                } else {
                    connection.errorStream?.close()
                    throw IllegalStateException(if (code == 401) "the relay does not accept this phone's key" else "the relay answered HTTP $code")
                }
                connection.disconnect()
                status = "connected"
                backoff = 1_000L
                hold = 25
                if (idleMs > 0) Thread.sleep(idleMs)
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                if (!running) break
                status = "retrying: ${e.message ?: e.javaClass.simpleName}"
                try { Thread.sleep(backoff) } catch (_: InterruptedException) { break }
                backoff = (backoff * 2).coerceAtMost(30_000L)
            }
        }
        status = "stopped"
    }

    private fun answer(id: String, body: String) {
        val reply = try {
            handler(body)
        } catch (e: Exception) {
            null
        }
        if (post(id, reply) == 413) {
            // The relay cannot carry an answer this large; say so rather than leave the agent waiting.
            post(id, tooLarge(body))
        }
    }

    /** Posts one answer, retrying on network trouble. Returns the final HTTP status, or 0. */
    private fun post(id: String, reply: String?): Int {
        val payload = buildJsonObject {
            put("id", id)
            if (reply == null) put("body", JsonNull) else put("body", reply)
        }.toString().toByteArray(Charsets.UTF_8)
        repeat(3) { attempt ->
            try {
                val connection = open("$base/phone/reply", "POST", readTimeout = 20_000)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(payload.size)
                connection.outputStream.use { it.write(payload) }
                val code = connection.responseCode
                connection.disconnect()
                if (code in 200..299 || code == 404 || code == 413) return code
            } catch (e: Exception) {
                // fall through to retry
            }
            try { Thread.sleep(500L * (attempt + 1)) } catch (_: InterruptedException) { return 0 }
        }
        return 0
    }

    private fun tooLarge(requestBody: String): String {
        val id = try { (Json.parseToJsonElement(requestBody) as? JsonObject)?.get("id") } catch (e: Exception) { null } ?: JsonNull
        return buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            putJsonObject("error") {
                put("code", -32000)
                put("message", "The result was too large for the relay to carry. Ask for less: a screenshot without the picture, a smaller file, or a zoomed region.")
            }
        }.toString()
    }

    private fun open(url: String, method: String, readTimeout: Int): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 15_000
        connection.readTimeout = readTimeout
        connection.setRequestProperty("Authorization", "Bearer $token")
        return connection
    }
}
