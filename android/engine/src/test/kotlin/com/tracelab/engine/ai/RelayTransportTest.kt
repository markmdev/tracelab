package com.tracelab.engine.ai

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RelayTransportTest {
    private var server: HttpServer? = null
    private val release = CountDownLatch(1)

    private fun relay(status: Int, body: String, hold: Boolean = false): String {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/v1/repair") { ex ->
            ex.requestBody.readBytes()
            if (hold) release.await(10, TimeUnit.SECONDS)
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        s.start()
        server = s
        return "http://127.0.0.1:${s.address.port}"
    }

    @After
    fun stop() {
        release.countDown()
        server?.stop(0)
    }

    private fun refusal(url: String, timeoutMillis: Long = 5_000): String {
        try {
            RelayTransport(url).send("system", listOf(ChatMessage("user", "hi")), 100, timeoutMillis)
        } catch (e: ProviderRefused) {
            return e.message.orEmpty()
        }
        fail("expected the relay call to stop")
        error("unreachable")
    }

    @Test
    fun aMissingRelayIsAStoppedCall() {
        val port = ServerSocket(0).use { it.localPort }
        assertTrue(refusal("http://127.0.0.1:$port").startsWith("relay unreachable"))
    }

    @Test
    fun anHttpRefusalIsAStoppedCall() {
        assertTrue(refusal(relay(401, "{\"error\": \"bad key\"}")).startsWith("relay HTTP 401"))
    }

    @Test
    fun aMalformedOkEnvelopeIsAStoppedCall() {
        assertTrue(refusal(relay(200, "{\"text\": 5}")).startsWith("relay sent a malformed reply"))
        stop()
        assertTrue(refusal(relay(200, "not json")).startsWith("relay sent a malformed reply"))
    }

    @Test
    fun theCallGivesUpWhenTheRemainingBudgetRunsOut() {
        val url = relay(200, "{}", hold = true)
        val t0 = System.nanoTime()
        assertTrue(refusal(url, timeoutMillis = 300).startsWith("relay unreachable"))
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 3_000)
    }

    @Test
    fun aWellFormedReplyIsParsed() {
        val body = "{\"text\": \"{}\", \"model\": \"m\", \"request_id_masked\": \"req_…1\", \"input_tokens\": 3, \"output_tokens\": 4, \"cost_usd\": 0.001, \"stop_reason\": \"end_turn\"}"
        val r = RelayTransport(relay(200, body)).send("s", emptyList(), 10, 5_000)
        assertEquals(4, r.outputTokens)
        assertEquals("end_turn", r.stopReason)
    }
}
