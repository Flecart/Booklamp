package dev.flecart.reading.data.repo

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.flecart.reading.ai.AiException
import dev.flecart.reading.ai.ClaudeClient
import dev.flecart.reading.model.AiConfig
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ProbeResult
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

/** The subset of [ClaudeClient] the gateway needs (seam for tests). */
interface AiBackend {
    suspend fun probe(): ProbeResult
    suspend fun complete(system: String, messages: List<ChatMessage>, onText: ((String) -> Unit)?): Result<String>
}

class AiGatewayImpl(
    private val settings: AiSettingsRepository,
    private val vpnActive: () -> Boolean,
    private val backendFor: (AiConfig) -> AiBackend,
    private val now: () -> Long = System::currentTimeMillis,
) : AiGateway {
    /** The saved config last found reachable, and when: AI actions skip the check for [OK_FOR_MS] after it. */
    @Volatile private var lastOk: Pair<AiConfig, Long>? = null

    override suspend fun status(config: AiConfig?): AiStatus {
        val vpn = runCatching { vpnActive() }.getOrDefault(false)
        // An explicit config is the Settings "Test connection": always checked for real.
        val saved = config == null
        val config = config ?: settings.config().first() ?: return AiStatus(NetworkHint.NOT_CONFIGURED, vpn, null)
        lastOk?.let { (c, at) -> if (saved && c == config && now() - at < OK_FOR_MS) return AiStatus(NetworkHint.OK, vpn, ProbeResult.Ok) }
        val probe = try {
            backendFor(config).probe()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ProbeResult.Unreachable(e.message ?: e.javaClass.simpleName)
        }
        lastOk = if (probe == ProbeResult.Ok && saved) config to now() else null
        return AiStatus(hintFor(probe, vpn, needsVpn(config.baseUrl)), vpn, probe)
    }

    override suspend fun complete(system: String, messages: List<ChatMessage>, onText: ((String) -> Unit)?): Result<String> {
        val config = settings.config().first()
            ?: return Result.failure(AiException("AI is not configured: set the AxonHub URL and API key in Settings"))
        return try {
            backendFor(config).complete(system, messages, onText).also { if (it.isFailure) lastOk = null }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        private const val OK_FOR_MS = 2 * 60_000L

        /**
         * [needsVpn]: the server is on the home network (see [needsVpn] of a URL). An unreachable public server
         * (api.anthropic.com) is a network problem, not a VPN one, so it is OTHER_ERROR with the probe's reason.
         */
        fun hintFor(probe: ProbeResult, vpnActive: Boolean, needsVpn: Boolean = true): NetworkHint = when (probe) {
            ProbeResult.Ok -> NetworkHint.OK
            is ProbeResult.Unreachable -> when {
                !needsVpn -> NetworkHint.OTHER_ERROR
                vpnActive -> NetworkHint.VPN_ON_BUT_UNREACHABLE
                else -> NetworkHint.VPN_OFF
            }
            is ProbeResult.AuthFailed -> NetworkHint.AUTH_FAILED
            is ProbeResult.BadResponse -> NetworkHint.OTHER_ERROR
        }

        /** True for hosts only the VPN reaches: *.home.arpa, *.local, bare names and private IPv4 addresses. */
        fun needsVpn(baseUrl: String): Boolean {
            val host = runCatching { java.net.URI(baseUrl.trim()).host }.getOrNull()?.lowercase()?.trimEnd('.') ?: return true
            if ('.' !in host || host == "home.arpa" || host.endsWith(".home.arpa") || host.endsWith(".local")) return true
            val ip = host.split('.').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 4 } ?: return false
            return ip[0] == 10 || (ip[0] == 172 && ip[1] in 16..31) || (ip[0] == 192 && ip[1] == 168) || (ip[0] == 100 && ip[1] in 64..127)
        }

        fun isVpnActive(context: Context): Boolean {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val network = cm.activeNetwork ?: return false
            return cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }

        /** Production gateway backed by [ClaudeClient]; one client per distinct config, sharing an OkHttpClient. */
        fun create(context: Context, settings: AiSettingsRepository): AiGatewayImpl {
            val app = context.applicationContext
            // *.home.arpa is resolved via croco's vpn-dns (10.8.0.1) over WireGuard; other names via the phone's DNS.
            // Generous read timeout: tutor replies can take a while to generate.
            val http = OkHttpClient.Builder()
                .dns(dev.flecart.reading.ai.SplitDns())
                .readTimeout(90, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            var cached: Pair<AiConfig, AiBackend>? = null
            val factory: (AiConfig) -> AiBackend = { config ->
                synchronized(http) {
                    cached?.takeIf { it.first == config }?.second ?: run {
                        val client = ClaudeClient(config, http)
                        object : AiBackend {
                            override suspend fun probe() = client.probe()
                            override suspend fun complete(system: String, messages: List<ChatMessage>, onText: ((String) -> Unit)?) =
                                client.complete(system, messages, onText = onText)
                        }.also { cached = config to it }
                    }
                }
            }
            return AiGatewayImpl(settings, { isVpnActive(app) }, factory)
        }
    }
}
