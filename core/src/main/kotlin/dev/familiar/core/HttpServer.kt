package dev.familiar.core

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * A deliberately tiny HTTP/1.1 server with one job: accept `POST /mcp`, check the
 * bearer token, and pass the body to [handler]. One request per connection.
 */
class HttpServer(
    private val port: Int,
    private val token: String,
    private val handler: (String) -> String?,
) {
    private var socket: ServerSocket? = null
    private var pool: ExecutorService? = null

    @Volatile
    var running = false
        private set

    fun start() {
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(port))
        socket = server
        val workers = Executors.newCachedThreadPool { r -> Thread(r, "familiar-http").apply { isDaemon = true } }
        pool = workers
        running = true
        Thread({
            while (running) {
                try {
                    val client = server.accept()
                    workers.execute { serve(client) }
                } catch (e: SocketException) {
                    break // closed by stop()
                } catch (e: Exception) {
                    // Keep accepting; one bad connection must not end the server.
                }
            }
        }, "familiar-accept").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        pool?.shutdownNow()
    }

    private fun serve(client: Socket) {
        client.use { c ->
            try {
                c.soTimeout = 30_000
                val input = c.getInputStream().buffered()
                val output = c.getOutputStream()
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return respond(output, 400, "text/plain", "bad request")
                val method = parts[0]
                val path = parts[1].substringBefore('?')
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: return
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }

                if (path == "/health") return respond(output, 200, "text/plain", "ok")
                if (path != "/mcp" && !path.startsWith("/mcp/")) return respond(output, 404, "text/plain", "not found")

                // The token comes as a bearer header, or as the last path segment
                // for clients that cannot send custom headers.
                val bearer = headers["authorization"]?.removePrefix("Bearer ")?.trim()
                val pathToken = if (path.startsWith("/mcp/")) path.removePrefix("/mcp/") else null
                if (!sameSecret(bearer, token) && !sameSecret(pathToken, token)) {
                    respond(output, 401, "application/json", """{"error":"unauthorized"}""")
                    return drain(c, input, headers)
                }
                if (method != "POST") {
                    respond(output, 405, "text/plain", "POST only", "Allow: POST")
                    return drain(c, input, headers)
                }

                val body = readBody(input, headers) ?: return respond(output, 400, "text/plain", "bad body")
                val reply = handler(body)
                if (reply == null) respond(output, 202, "text/plain", "")
                else respond(output, 200, "application/json", reply)
            } catch (e: Exception) {
                // Client went away or sent garbage; nothing useful to do.
            }
        }
    }

    /**
     * Reads a little of an unwanted request body before closing, so the client sees our
     * answer instead of a connection reset. Bounded, so it cannot be used to tie us up.
     */
    private fun drain(client: Socket, input: InputStream, headers: Map<String, String>) {
        try {
            client.soTimeout = 1000
            var left = (headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 64 * 1024)
            val buffer = ByteArray(4096)
            while (left > 0) {
                val n = input.read(buffer, 0, minOf(buffer.size, left))
                if (n < 0) break
                left -= n
            }
        } catch (e: Exception) {
            // Best effort only.
        }
    }

    private fun readBody(input: InputStream, headers: Map<String, String>): String? {
        if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
            val out = ByteArrayOutputStream()
            while (true) {
                val sizeLine = readLine(input) ?: return null
                val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: return null
                if (size == 0) {
                    while (true) { val trailer = readLine(input) ?: break; if (trailer.isEmpty()) break }
                    break
                }
                out.write(readExactly(input, size) ?: return null)
                readLine(input)
                if (out.size() > MAX_BODY) return null
            }
            return out.toString("UTF-8")
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length < 0 || length > MAX_BODY) return null
        return String(readExactly(input, length) ?: return null, Charsets.UTF_8)
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray? {
        val buffer = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(buffer, read, count - read)
            if (n < 0) return null
            read += n
        }
        return buffer
    }

    private fun readLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else out.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
            if (out.size() > 16_384) return null
        }
        return out.toString("UTF-8")
    }

    private fun respond(output: OutputStream, status: Int, type: String, body: String, extraHeader: String? = null) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"; 202 -> "Accepted"; 400 -> "Bad Request"; 401 -> "Unauthorized"
            404 -> "Not Found"; 405 -> "Method Not Allowed"; else -> "Error"
        }
        val head = StringBuilder("HTTP/1.1 $status $reason\r\n")
        head.append("Content-Type: $type\r\n")
        head.append("Content-Length: ${bytes.size}\r\n")
        if (extraHeader != null) head.append(extraHeader).append("\r\n")
        head.append("Connection: close\r\n\r\n")
        output.write(head.toString().toByteArray(Charsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    companion object {
        private const val MAX_BODY = 32 * 1024 * 1024

        /** Compares without leaking, through timing, how much of the secret matched. */
        fun sameSecret(given: String?, expected: String): Boolean {
            if (given == null) return false
            return MessageDigest.isEqual(given.toByteArray(), expected.toByteArray())
        }
    }
}
