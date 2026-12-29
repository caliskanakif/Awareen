package com.andebugulin.awareen.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.awareen.data.AppSettings
import com.andebugulin.awareen.sync.ServerSync.Connection
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerSyncTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val token = "send-" + "b".repeat(30)
    private val full = "full-" + "a".repeat(30)
    private val http = MockWebServer()
    private lateinit var url: String

    /** Everything the server took, in order. */
    private val received = mutableListOf<JSONObject>()
    private var answerWith = 200
    private var reject = false

    @Before
    fun start() {
        http.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val given = request.getHeader("Authorization")
                if (request.path == "/api/v1/connect")
                    return if (given == "Bearer $full") MockResponse().setBody("""{"ingestToken":"$token"}""") else MockResponse().setResponseCode(401)
                if (given != "Bearer $token") return MockResponse().setResponseCode(401)
                if (answerWith != 200) return MockResponse().setResponseCode(answerWith)
                val body = JSONObject(request.body.readUtf8()).getJSONArray("records")
                if (!reject) for (i in 0 until body.length()) received += body.getJSONObject(i)
                return MockResponse().setBody("""{"stored":{},"rejected":${if (reject) "[\"bad\"]" else "[]"}}""")
            }
        }
        http.start()
        url = http.url("/").toString().trimEnd('/')
    }

    @After
    fun stop() = http.shutdown()

    private fun days() = received.filter { it.has("date") }.associate { it.getString("date") to it.getInt("totalSeconds") }

    /** A stored day as the tracker writes it (see AnalyticsKeys: 0-based month). */
    private fun record(day: Int, seconds: Int) {
        val prefs = context.getSharedPreferences(AppSettings.PREFS_NAME, Context.MODE_PRIVATE)
        val key = "analytics_2026_10_$day"
        val known = prefs.getStringSet("analytics_dates", emptySet())!!.toMutableSet().apply { add(key) }
        prefs.edit().putInt("${key}_hour_12", seconds).putInt(key, seconds).putStringSet("analytics_dates", known).commit()
    }

    /** The stored connection must be https, so tests send to the local server directly. */
    private fun sync() = ScreenTimeSyncExporter.sendToServer(context, Connection(url, token))

    @Test
    fun `the sync code is the address from the website`() {
        assertEquals(Connection("https://my.server.de", full), ServerSync.parseCode("  https://my.server.de/connect#$full \n"))
        assertEquals("https://my.server.de:8443", ServerSync.parseCode("https://my.server.de:8443/connect#$full")!!.server)
        for (bad in listOf("", full, "https://my.server.de", "https://my.server.de/connect", "https://my.server.de/connect#short",
            "http://my.server.de/connect#$full", "https://my.server.de/connect#$full extra", "https://a@b.de/connect#$full"))
            assertNull(bad, ServerSync.parseCode(bad))
    }

    @Test
    fun `links only work with a plain https server`() {
        assertEquals(Connection("https://my.server.de", token), ServerSync.fromLink("https://my.server.de", token))
        for (bad in listOf(null, "http://my.server.de", "https://my.server.de/path", "https://good.de@evil.de", "javascript:x"))
            assertNull(ServerSync.fromLink(bad, token))
        assertNull(ServerSync.fromLink("https://my.server.de", null))
        assertNull(ServerSync.fromLink("https://my.server.de", "a\nb".repeat(20)))
    }

    @Test
    fun `the code is traded for the token that can only send`() {
        assertEquals(token, ServerSync.sendOnly(Connection(url, full)).token)
        assertThrows(ServerSync.SyncException::class.java) { ServerSync.sendOnly(Connection(url, "wrong-" + "c".repeat(30))) }
    }

    @Test
    fun `every day is sent once, then only what changed`() {
        for (d in 1..28) record(d, d * 60)
        assertEquals(28, sync())
        assertEquals((1..28).associate { "2026-11-%02d".format(it) to it * 60 }, days())
        received.clear()
        assertEquals(0, sync())
        assertTrue("still says it is alive", received.size == 1 && received[0].has("platform"))
        record(28, 9999)
        assertEquals(1, sync())
        assertEquals(mapOf("2026-11-28" to 9999), days())
    }

    @Test
    fun `days that did not get through are sent the next time`() {
        for (d in 1..5) record(d, 60)
        for (broken in listOf(500, 401)) {
            answerWith = broken
            assertThrows(ServerSync.SyncException::class.java) { sync() }
        }
        answerWith = 200
        reject = true
        assertThrows(ServerSync.SyncException::class.java) { sync() }
        reject = false
        assertThrows(ServerSync.SyncException::class.java) {
            ScreenTimeSyncExporter.sendToServer(context, Connection("http://127.0.0.1:1", token))
        }
        assertTrue(received.isEmpty())
        assertEquals(5, sync())
        assertEquals(5, days().size)
    }

    @Test
    fun `connecting sends everything, also to the same server again`() {
        record(1, 60)
        val first = Connection("https://one.de", token)
        ScreenTimeSyncExporter.setServer(context, first)
        assertTrue(ScreenTimeSyncExporter.isEnabled(context))
        assertEquals(1, sync())
        assertEquals(0, sync())
        ScreenTimeSyncExporter.setServer(context, first)
        assertEquals(1, sync())
        ScreenTimeSyncExporter.setServer(context, Connection("https://two.de", token))
        assertEquals(1, sync())
        ScreenTimeSyncExporter.setServer(context, null)
        assertFalse(ScreenTimeSyncExporter.isEnabled(context))
        assertEquals("Sync is off", ScreenTimeSyncExporter.exportNow(context))
    }

    @Test
    fun `a failing server is reported in words`() {
        record(1, 60)
        ScreenTimeSyncExporter.setServer(context, Connection("https://127.0.0.1:1", token))
        val status = ScreenTimeSyncExporter.exportNow(context)
        assertTrue(status, status.startsWith("Server: failed") && status.contains("can't be reached"))
        assertEquals(status, ScreenTimeSyncExporter.status(context))
    }
}
