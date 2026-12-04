package dev.flecart.reading

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.flecart.reading.ai.ClaudeClient
import dev.flecart.reading.ai.TutorProtocol
import dev.flecart.reading.model.AiConfig
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.ProbeResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Live call to the real AxonHub on croco, from the emulator (host loopback = 10.0.2.2).
 * Skipped unless run via tools/dev/live-ai-test.sh (passes the key as an instrumentation argument).
 */
@RunWith(AndroidJUnit4::class)
class LiveAxonHubTest {
    private val args = InstrumentationRegistry.getArguments()
    private val key = args.getString("axonhubKey").orEmpty()
    private val config get() = AiConfig(args.getString("axonhubUrl") ?: "http://10.0.2.2:8090/anthropic", key)

    @Test
    fun probeAndExplainSentence() = runBlocking {
        assumeTrue("no axonhubKey instrumentation arg", key.isNotBlank())
        val client = ClaudeClient(config)
        assertEquals(ProbeResult.Ok, client.probe())
        val reply = client.complete(
            TutorProtocol.explainSentenceSystem("她竟然一个人来了。", ""),
            listOf(ChatMessage(ChatRole.USER, "请解释这句话")),
        ).getOrThrow()
        android.util.Log.i("LiveAxonHub", reply.take(300))
        assertTrue(reply, reply.contains("竟然"))
    }
}
