package com.mycorrhizal.crm.e2e

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * A one-request-per-connection HTTP proxy on the device's loopback, between the app and the test
 * backend (issue #4331). The app keeps one server address for the whole test, so its queued rows
 * keep their owner, while the test takes the server away ([down]) and brings it back ([up]), or
 * lets a create reach the server and drops the answer ([dropNextAnswer]).
 *
 * It records request lines and idempotency keys only, never a header value beyond those or a body,
 * and logs nothing: the plaintext checks read logcat.
 */
internal class FaultProxy(upstream: String, private val port: Int = PORT) : AutoCloseable {
    data class Request(val method: String, val path: String, val idempotencyKey: String?)

    private val target = URI(upstream)
    private val open: MutableSet<Socket> = Collections.synchronizedSet(mutableSetOf<Socket>())
    private val dropAnswerFor = AtomicReference<Regex?>(null)

    @Volatile
    private var server: ServerSocket? = null

    val url = "http://127.0.0.1:$port"

    val requests = CopyOnWriteArrayList<Request>()

    /** Starts, or starts again, accepting connections. */
    fun up() {
        if (server != null) return
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
        server = socket
        thread(isDaemon = true, name = "fault-proxy") {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                open += client
                thread(isDaemon = true) { serve(client) }
            }
        }
    }

    /** Refuses new connections and cuts the open ones: the server cannot be reached. */
    fun down() {
        server?.close()
        server = null
        synchronized(open) { open.toList() }.forEach { runCatching { it.close() } }
        open.clear()
    }

    /** The next POST whose path matches [path] is forwarded, and its answer is never returned. */
    fun dropNextAnswer(path: Regex) = dropAnswerFor.set(path)

    override fun close() = down()

    private fun serve(client: Socket) {
        try {
            client.use {
                val input = client.getInputStream()
                val head = readHead(input) ?: return
                val lines = head.split("\r\n").filter { it.isNotEmpty() }
                val (method, path) = lines.first().split(' ')
                val headers = lines.drop(1)
                val length = header(headers, "Content-Length")?.toInt() ?: 0
                val body = ByteArray(length)
                var read = 0
                while (read < length) {
                    val count = input.read(body, read, length - read)
                    if (count < 0) return
                    read += count
                }
                requests += Request(method, path, header(headers, "Idempotency-Key"))
                val answer = forward(lines.first(), headers, body)
                val pattern = dropAnswerFor.get()
                if (method == "POST" && pattern != null && pattern.containsMatchIn(path) &&
                    dropAnswerFor.compareAndSet(pattern, null)
                ) {
                    return
                }
                client.getOutputStream().apply {
                    write(answer)
                    flush()
                }
            }
        } catch (_: IOException) {
            // A cut connection is the point of this class.
        } finally {
            open -= client
        }
    }

    private fun forward(requestLine: String, headers: List<String>, body: ByteArray): ByteArray =
        Socket(target.host, target.port).use { server ->
            open += server
            try {
                val kept = headers.filterNot {
                    it.startsWith("Host:", ignoreCase = true) ||
                        it.startsWith("Connection:", ignoreCase = true)
                }
                val head = (
                    listOf(requestLine, "Host: ${target.authority}", "Connection: close") + kept
                    ).joinToString("\r\n", postfix = "\r\n\r\n")
                server.getOutputStream().apply {
                    write(head.toByteArray(Charsets.ISO_8859_1))
                    write(body)
                    flush()
                }
                server.getInputStream().readBytes()
            } finally {
                open -= server
            }
        }

    private fun readHead(input: InputStream): String? {
        val head = ByteArrayOutputStream()
        var matched = 0
        while (matched < END_OF_HEAD.length) {
            val next = input.read()
            if (next < 0) return null
            head.write(next)
            matched = when (next.toChar()) {
                END_OF_HEAD[matched] -> matched + 1
                '\r' -> 1
                else -> 0
            }
        }
        return head.toString(Charsets.ISO_8859_1.name())
    }

    private fun header(headers: List<String>, name: String): String? = headers
        .firstOrNull { it.startsWith("$name:", ignoreCase = true) }
        ?.substringAfter(':')
        ?.trim()

    companion object {
        const val PORT = 7391
        private const val END_OF_HEAD = "\r\n\r\n"
    }
}
