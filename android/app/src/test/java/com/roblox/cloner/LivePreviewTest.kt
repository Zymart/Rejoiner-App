package com.roblox.cloner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePreviewTest {
    private val pending = ArrayDeque<Pair<Long, () -> Unit>>()

    private fun worker(capture: (Any) -> Long) = PreviewWorker(
        schedule = { delay, action -> pending.addLast(delay to action) },
        capture = capture,
    )

    private fun tick(delay: Long) {
        val (scheduled, task) = pending.removeFirst()
        assertEquals(delay, scheduled)
        task()
    }

    @Test fun viewerRestartsWhilePreviousFrameIsBeingRead() {
        val first = Any()
        val second = Any()
        val seen = mutableListOf<Any>()
        lateinit var worker: PreviewWorker<Any>
        worker = worker { request ->
            seen += request
            if (request === first) {
                worker.stop()
                worker.start(second)
            }
            150L
        }
        worker.start(first)
        tick(0)
        tick(0)
        tick(150)
        worker.stop()
        tick(150)
        assertEquals(listOf(first, second, second), seen)
        assertTrue(pending.isEmpty())
    }

    @Test fun transientFailureBacksOffAndReplacedRequestsNeverCapture() {
        var calls = 0
        val worker = worker {
            if (++calls == 1) error("Temporary read failure")
            200L
        }
        worker.start(Any())
        worker.start(Any())
        tick(0)
        assertEquals(0, calls)
        tick(0)
        tick(1000)
        assertEquals(2, calls)
        worker.stop()
        tick(200)
        assertEquals(2, calls)
        assertNull(worker.current)
        assertTrue(pending.isEmpty())
    }

    @Test fun onlySecureConfiguredEndpointsAreEligible() {
        assertNull(LiveRelayStreamer.Grant.from("", "test", ""))
        assertNull(LiveRelayStreamer.Grant.from("ws://example.test", "test", ""))
        assertNull(LiveRelayStreamer.Grant.from("wss://example.test", "  ", ""))
        val grant = LiveRelayStreamer.Grant.from(" wss://example.test/ ", "test", " Cloud ")!!
        assertEquals("wss://example.test", grant.url)
        assertEquals("Cloud", grant.label)
    }

    @Test fun previewDefaultsOffAndCannotStartWithoutAVerifiedGrant() {
        assertFalse(LiveRelayStreamer.webPreviewEnabled())
        assertFalse(LiveRelayStreamer.setWebPreview(true))
        assertFalse(LiveRelayStreamer.setWebPreview(false))
    }

    @Test fun fallbackIsOnlyOnTheVerifiedHttpsSite() {
        fun endpoint(base: String, path: String = "/api/live-preview") =
            LiveRelayStreamer.Grant.from(path, "test", "", base)?.url
        assertEquals("https://dashboard.test:8443/api/live-preview",
            endpoint("https://dashboard.test:8443/ignored?extra=1"))
        assertNull(endpoint("http://dashboard.test"))
        assertNull(endpoint("https://user@dashboard.test"))
        assertNull(endpoint("https://dashboard.test", "https://other.test/api/live-preview"))
        assertNull(endpoint("https://dashboard.test", "//other.test/api/live-preview"))
        assertNull(endpoint("https://dashboard.test", "/api/live-preview?redirect=1"))
    }

    @Test fun idleAndExpiredViewersNeverRequestFramesAndFailuresRequireAnotherPoll() {
        val grant = LiveRelayStreamer.Grant.from("/api/live-preview", "test", "", "https://dashboard.test")!!
        val session = LiveRelayStreamer.HttpsSession(grant)
        val id = "d".repeat(32)
        assertFalse(session.watching(0))
        assertEquals(6000L, session.update("", "", 0, false))
        assertEquals(6000L, session.update("invalid", "", 1, false))
        assertEquals(0L, session.update(id, "", 6000, false))
        assertTrue(session.watching(6000))
        assertEquals(2000L, session.update(id, "", 7000, true))
        assertFalse(session.watching(16000))
        assertEquals(6000L, session.failed())
        assertEquals(12000L, session.failed())
        assertFalse(session.watching(7000))
        assertNull(session.nextIndex(listOf("a")))
        assertEquals(0L, session.update(id, "", 30000, false))
        assertEquals(6000L, session.update("", "", 32000, true))
        assertFalse(session.watching(32000))
    }

    @Test fun gridCyclesAndFocusNeverSubstitutesAnotherClone() {
        val grant = LiveRelayStreamer.Grant.from("/api/live-preview", "test", "", "https://dashboard.test")!!
        val session = LiveRelayStreamer.HttpsSession(grant)
        val id = "e".repeat(32)
        val packages = listOf("a", "b", "c")
        session.update(id, "", 0, false)
        assertNull(session.nextIndex(emptyList()))
        assertEquals(listOf(0, 1, 2, 0), List(4) { session.nextIndex(packages) })
        session.update(id, "c", 2000, true)
        assertEquals(2, session.nextIndex(packages))
        assertNull(session.nextIndex(listOf("a", "b")))
        session.update("a".repeat(32), "", 4000, true)
        assertEquals(0, session.nextIndex(packages))
    }
}
