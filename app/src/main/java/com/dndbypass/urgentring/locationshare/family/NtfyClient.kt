package com.dndbypass.urgentring.locationshare.family

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** One line of ntfy's JSON stream that carries a message (open / keepalive lines are dropped). */
data class NtfyEvent(
    val id: String,
    /** Unix seconds (server clock). */
    val time: Long,
    val topic: String,
    val message: String
)

/**
 * Minimal ntfy client over HttpURLConnection (no extra HTTP library). Only ever sends the
 * sealed text from [FamilyCrypto]: no title, tags or other plaintext metadata, and
 * "Firebase: no" so ntfy.sh doesn't forward it to Firebase Cloud Messaging.
 */
object NtfyClient {
    private const val CONNECT_TIMEOUT_MS = 15_000

    // ntfy sends a keepalive at least every 45 s (ntfy.sh); no line for this long = dead connection.
    private const val STREAM_READ_TIMEOUT_MS = 100_000
    private const val POLL_READ_TIMEOUT_MS = 30_000
    private const val USER_AGENT = "UrgentRing"

    /** Publishes [body] to [topic]; returns the HTTP status code. Throws IOException on network failure. */
    suspend fun publish(server: String, topic: String, body: String): Int = withContext(Dispatchers.IO) {
        val connection = open(URL("$server/${enc(topic)}"), POLL_READ_TIMEOUT_MS)
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            connection.setRequestProperty("Firebase", "no")
            val bytes = body.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            // Drain so the connection can be reused.
            runCatching { (if (code < 400) connection.inputStream else connection.errorStream)?.use { it.readBytes() } }
            code
        } finally {
            connection.disconnect()
        }
    }

    /** Messages cached on the server since [sinceSeconds] (one request, then returns). */
    suspend fun poll(server: String, topics: Collection<String>, sinceSeconds: Long): List<NtfyEvent> =
        withContext(Dispatchers.IO) {
            val connection = open(subscribeUrl(server, topics, sinceSeconds, poll = true), POLL_READ_TIMEOUT_MS)
            try {
                val code = connection.responseCode
                if (code !in 200..299) throw IOException("HTTP $code")
                connection.inputStream.bufferedReader().useLines { lines -> lines.mapNotNull(::parseEvent).toList() }
            } finally {
                connection.disconnect()
            }
        }

    /**
     * Holds ntfy's JSON stream open and calls [onMessage] for each message until the connection
     * drops (throws IOException) or the calling coroutine is cancelled (the connection is closed).
     * [onConnected] runs once the server accepted the subscription.
     */
    suspend fun stream(
        server: String,
        topics: Collection<String>,
        sinceSeconds: Long,
        onConnected: suspend () -> Unit = {},
        onMessage: suspend (NtfyEvent) -> Unit
    ) = withContext(Dispatchers.IO) {
        val connection = open(subscribeUrl(server, topics, sinceSeconds, poll = false), STREAM_READ_TIMEOUT_MS)
        coroutineScope {
            // A blocking read can't see coroutine cancellation; closing the socket unblocks it.
            val closer = launch {
                try {
                    awaitCancellation()
                } finally {
                    connection.disconnect()
                }
            }
            try {
                val code = connection.responseCode
                if (code !in 200..299) throw IOException("HTTP $code")
                onConnected()
                connection.inputStream.bufferedReader().use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: throw IOException("stream closed")
                        parseEvent(line)?.let { onMessage(it) }
                    }
                }
            } finally {
                closer.cancel()
            }
        }
    }

    /** Parses one JSON line; returns null for anything but a well-formed "message" event. */
    fun parseEvent(line: String): NtfyEvent? {
        if (line.isBlank()) return null
        return try {
            val json = JSONObject(line)
            if (json.optString("event") != "message") return null
            val id = json.optString("id").takeIf { it.isNotEmpty() } ?: return null
            val topic = json.optString("topic").takeIf { it.isNotEmpty() } ?: return null
            val message = json.optString("message").takeIf { it.isNotEmpty() } ?: return null
            NtfyEvent(id = id, time = json.optLong("time", 0L), topic = topic, message = message)
        } catch (e: JSONException) {
            null
        }
    }

    internal fun subscribeUrl(server: String, topics: Collection<String>, sinceSeconds: Long, poll: Boolean): URL {
        require(topics.isNotEmpty()) { "no topics" }
        val path = topics.joinToString(",") { enc(it) }
        val since = sinceSeconds.coerceAtLeast(0)
        return URL("$server/$path/json?since=$since" + if (poll) "&poll=1" else "")
    }

    private fun open(url: URL, readTimeoutMs: Int): HttpURLConnection =
        (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = readTimeoutMs
            useCaches = false
            setRequestProperty("User-Agent", USER_AGENT)
        }

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")
}
