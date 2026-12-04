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

    /** HTTPS through croco's Caddy with the BUNDLED CA (network_security_config), DNS pinned to the VPN listener. */
    @Test
    fun httpsViaCaddyTrustsBundledCa() = runBlocking {
        assumeTrue("no axonhubKey instrumentation arg", key.isNotBlank())
        val vpnIp = java.net.InetAddress.getByName(args.getString("caddyIp") ?: "10.9.0.1")
        val http = okhttp3.OkHttpClient.Builder()
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String) =
                    if (hostname == "axon.home.arpa") listOf(vpnIp) else okhttp3.Dns.SYSTEM.lookup(hostname)
            })
            .build()
        val client = ClaudeClient(AiConfig("https://axon.home.arpa/anthropic", key), http)
        assertEquals(ProbeResult.Ok, client.probe())
    }

    /** Full app path: Keystore-encrypted settings -> AiGateway.status() -> probe. */
    @Test
    fun savedSettingsThroughGateway() = runBlocking {
        assumeTrue("no axonhubKey instrumentation arg", key.isNotBlank())
        val graph = dev.flecart.reading.data.DataModule.create(InstrumentationRegistry.getInstrumentation().targetContext)
        graph.aiSettings.save(config)
        val status = graph.ai.status()
        assertEquals(status.toString(), dev.flecart.reading.data.repo.NetworkHint.OK, status.hint)
        // unsaved-config probe with a wrong key -> AUTH_FAILED
        val bad = graph.ai.status(config.copy(apiKey = "ah-wrong"))
        assertEquals(bad.toString(), dev.flecart.reading.data.repo.NetworkHint.AUTH_FAILED, bad.hint)
        clearSavedSettings()
    }

    /** The phone's real path: hostname resolved by SplitDns via vpn-dns (10.8.0.1), HTTPS to Caddy with the bundled CA. */
    @Test
    fun phonePathSplitDnsHttps() = runBlocking {
        assumeTrue("no axonhubKey instrumentation arg", key.isNotBlank())
        val graph = dev.flecart.reading.data.DataModule.create(InstrumentationRegistry.getInstrumentation().targetContext)
        val status = graph.ai.status(AiConfig("https://axon.home.arpa/anthropic", key))
        assertEquals(status.toString(), dev.flecart.reading.data.repo.NetworkHint.OK, status.hint)
    }

    private fun clearSavedSettings() {
        InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences(dev.flecart.reading.data.repo.AiSettingsRepositoryImpl.PREFS_NAME, android.content.Context.MODE_PRIVATE)
            .edit().clear().commit()
    }
}
