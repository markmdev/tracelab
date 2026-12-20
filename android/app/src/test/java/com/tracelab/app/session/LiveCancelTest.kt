package com.tracelab.app.session

import com.tracelab.app.session.Workbench.Command
import com.tracelab.engine.ai.ModelReply
import com.tracelab.engine.ai.RecordedRun
import com.tracelab.engine.ai.RelayTransport
import com.tracelab.engine.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class LiveCancelTest {
    private class HeldRelay(private val replies: List<ModelReply>) {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val release = CountDownLatch(1)
        val firstPost = CountDownLatch(1)
        val posts = CopyOnWriteArrayList<String>()
        val url = "http://127.0.0.1:${socket.localPort}"
        private val listener = thread {
            while (true) {
                val client = try {
                    socket.accept()
                } catch (e: SocketException) {
                    if (socket.isClosed) return@thread
                    throw e
                }
                client.use { answer(it) }
            }
        }

        private fun answer(client: java.net.Socket) {
            client.soTimeout = 5_000
            val input = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val requestLine = input.readLine()
            var length = 0
            while (true) {
                val line = input.readLine()
                if (line.isEmpty()) break
                if (line.startsWith("content-length:", ignoreCase = true)) length = line.substringAfter(':').trim().toInt()
            }
            repeat(length) { input.read() }
            val reply = replies[posts.size]
            posts += requestLine
            firstPost.countDown()
            release.await(12, TimeUnit.SECONDS)
            val body = Json.write(
                mapOf("text" to reply.text, "model" to "fixture", "request_id_masked" to "req_test", "input_tokens" to 0, "output_tokens" to 0, "cost_usd" to 0.0, "stop_reason" to reply.stopReason),
            ).toByteArray()
            val out = client.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray())
            out.write(body)
            out.flush()
        }

        fun answerNow() = release.countDown()

        fun close() {
            release.countDown()
            socket.close()
            listener.join(5_000)
        }
    }

    private val trial2 = RecordedRun.parse(File(System.getProperty("tracelab.assets"), Workbench.RECORDED_RUN).readText()).first { it.trialId == "trial-2" }
    private val relays = ArrayList<HeldRelay>()

    @After
    fun closeRelays() = relays.forEach { it.close() }

    private fun postsAfterLeaving(leave: Command): List<String> {
        val relay = HeldRelay(trial2.replies).also { relays += it }
        val t = TestBench(live = { RelayTransport(relay.url) })
        t.send(Command.TryLive)
        assertTrue(t.state.aiBusy)
        val aiLane = thread { t.lanes.ai.runAll() }
        assertTrue("the first relay call never arrived", relay.firstPost.await(10, TimeUnit.SECONDS))
        t.send(leave)
        assertFalse("$leave left the live run busy", t.state.aiBusy)
        assertNull(t.state.aiRunId)
        if (leave == Command.NearestClear) t.lanes.settle(t.lanes.search)
        val sentBeforeLeaving = relay.posts.size
        relay.answerNow()
        aiLane.join(15_000)
        assertFalse("the live run is still calling the relay", aiLane.isAlive)
        t.lanes.drainMain()
        assertFalse(t.state.aiBusy)
        assertFalse("$leave: the abandoned run was still accepted", t.state.ai?.accepted == true)
        assertEquals(listOf("POST /v1/repair HTTP/1.1"), relay.posts.take(1))
        return relay.posts.drop(sentBeforeLeaving)
    }

    @Test
    fun leavingTryLiveSendsNoFurtherRelayCalls() {
        val leaves = listOf(Command.NearestClear, Command.Reset, Command.DragBy(-0.25, 0.0))
        val later = leaves.associate { it.javaClass.simpleName to postsAfterLeaving(it).size }
        assertEquals("relay calls sent after the live run was left", mapOf("NearestClear" to 0, "Reset" to 0, "DragBy" to 0), later)
    }

    @Test
    fun aLiveRunLeftBeforeItsFirstCallNeverReachesTheRelay() {
        val relay = HeldRelay(trial2.replies).also { relays += it }
        val t = TestBench(live = { RelayTransport(relay.url) })
        t.send(Command.TryLive)
        t.send(Command.Reset)
        relay.answerNow()
        t.finishAi()
        assertFalse(t.state.aiBusy)
        assertEquals(emptyList<String>(), relay.posts.toList())
    }
}
