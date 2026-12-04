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
) : AiGateway {

    override suspend fun status(config: AiConfig?): AiStatus {
        val vpn = runCatching { vpnActive() }.getOrDefault(false)
        val config = config ?: settings.config().first() ?: return AiStatus(NetworkHint.NOT_CONFIGURED, vpn, null)
        val probe = try {
            backendFor(config).probe()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ProbeResult.Unreachable(e.message ?: e.javaClass.simpleName)
        }
        return AiStatus(hintFor(probe, vpn), vpn, probe)
    }

    override suspend fun complete(system: String, messages: List<ChatMessage>, onText: ((String) -> Unit)?): Result<String> {
        val config = settings.config().first()
            ?: return Result.failure(AiException("AI is not configured: set the AxonHub URL and API key in Settings"))
        return try {
            backendFor(config).complete(system, messages, onText)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        fun hintFor(probe: ProbeResult, vpnActive: Boolean): NetworkHint = when (probe) {
            ProbeResult.Ok -> NetworkHint.OK
            is ProbeResult.Unreachable -> if (vpnActive) NetworkHint.VPN_ON_BUT_UNREACHABLE else NetworkHint.VPN_OFF
            is ProbeResult.AuthFailed -> NetworkHint.AUTH_FAILED
            is ProbeResult.BadResponse -> NetworkHint.OTHER_ERROR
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
