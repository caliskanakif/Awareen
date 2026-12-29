package com.andebugulin.awareen.sync

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Talks to the All in One server. No Android types and no stored state, so it runs in a plain test;
 * [ScreenTimeSyncExporter] decides what is sent and remembers what arrived.
 */
object ServerSync {

    data class Connection(val server: String, val token: String)

    /** [message] is written for the user. */
    class SyncException(message: String) : Exception(message)

    private val CODE = Regex("""^(https://[A-Za-z0-9.-]+(?::\d{1,5})?)/connect#([A-Za-z0-9_-]{24,200})$""")
    private val SERVER = Regex("""^https://[A-Za-z0-9.-]+(?::\d{1,5})?$""")
    private val TOKEN = Regex("""^[A-Za-z0-9_-]{24,200}$""")

    /** The sync code is the address the website shows and puts into its QR code. */
    fun parseCode(text: String): Connection? =
        CODE.find(text.trim())?.let { Connection(it.groupValues[1], it.groupValues[2]) }

    /** What the website's "Connect Awareen+" button hands over (awareenplus://connect?server=…&token=…). */
    fun fromLink(server: String?, token: String?): Connection? =
        if (server != null && token != null && SERVER.matches(server) && TOKEN.matches(token)) Connection(server, token) else null

    /** Trades the code, which opens everything, for the token that can only add data. Only that one is kept. */
    fun sendOnly(code: Connection): Connection {
        val answer = request("GET", "${code.server}/api/v1/connect", code.token, null)
        return fromTrade(code, answer.optString("ingestToken"))
    }

    private fun fromTrade(code: Connection, token: String): Connection {
        if (!TOKEN.matches(token)) throw SyncException("That address is not an All in One server.")
        return Connection(code.server, token)
    }

    /** Throws unless the server has taken every record. An empty list just checks the connection. */
    fun send(connection: Connection, records: List<JSONObject>) {
        val body = JSONObject().put("records", JSONArray(records)).toString()
        val answer = request("POST", "${connection.server}/api/v1/records", connection.token, body)
        val rejected = answer.optJSONArray("rejected") ?: throw SyncException("That address is not an All in One server.")
        if (rejected.length() > 0) throw SyncException("The server rejected data: ${rejected.opt(0)}")
    }

    private fun request(method: String, url: String, token: String, body: String?): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 10_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = false   // the token must not travel to another address
            c.useCaches = false
            c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                c.doOutput = true
                c.setFixedLengthStreamingMode(bytes.size)
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(bytes) }
            }
            val status = c.responseCode
            if (status == 401) throw SyncException("The server doesn't accept this code. Copy a new one from the website.")
            if (status != 200) throw SyncException("The server has a problem ($status).")
            val text = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            return try { JSONObject(text) } catch (e: Exception) { throw SyncException("That address is not an All in One server.") }
        } catch (e: IOException) {
            throw SyncException("The server can't be reached.")
        } finally {
            c.disconnect()
        }
    }
}
