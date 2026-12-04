package dev.flecart.reading.ai

import okhttp3.Dns
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import kotlin.random.Random

/**
 * App-level split DNS: names under [domain] (default `home.arpa`) are resolved by querying the
 * VPN resolver directly (croco's vpn-dns on 10.8.0.1:53 over the WireGuard tunnel); every other
 * name uses [fallback] (the phone's normal DNS). Works even when Android's Private DNS or the
 * VPN profile's DNS setting points elsewhere. If the VPN server can't be reached, it falls back
 * to [fallback] so a correctly configured phone still works.
 *
 * Zero dependencies: a minimal RFC 1035 A-record query over UDP.
 */
class SplitDns(
    private val server: InetSocketAddress = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(10, 8, 0, 1)), 53),
    private val domain: String = "home.arpa",
    private val timeoutMs: Int = 1500,
    private val fallback: Dns = Dns.SYSTEM,
) : Dns {

    override fun lookup(hostname: String): List<InetAddress> {
        val host = hostname.lowercase().trimEnd('.')
        if (host != domain && !host.endsWith(".$domain")) return fallback.lookup(hostname)
        val viaVpn = runCatching { queryA(host) }.getOrNull()
        if (!viaVpn.isNullOrEmpty()) return viaVpn
        return fallback.lookup(hostname) // throws UnknownHostException if nobody knows it -> "turn on VPN" banner
    }

    internal fun queryA(host: String): List<InetAddress> {
        val id = Random.nextInt(0, 0xFFFF)
        val query = buildQuery(id, host)
        DatagramSocket().use { socket ->
            socket.soTimeout = timeoutMs
            socket.send(DatagramPacket(query, query.size, server))
            val buf = ByteArray(1500)
            val packet = DatagramPacket(buf, buf.size)
            socket.receive(packet)
            return parseAnswers(buf.copyOf(packet.length), id)
        }
    }

    companion object {
        internal fun buildQuery(id: Int, host: String): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(id shr 8); out.write(id and 0xFF)
            out.write(0x01); out.write(0x00)          // RD=1
            out.write(0); out.write(1)                // QDCOUNT=1
            repeat(6) { out.write(0) }                // AN/NS/AR = 0
            for (label in host.split('.')) {
                val b = label.toByteArray(Charsets.US_ASCII)
                require(b.size in 1..63) { "bad label in $host" }
                out.write(b.size); out.write(b)
            }
            out.write(0)
            out.write(0); out.write(1)                // QTYPE=A
            out.write(0); out.write(1)                // QCLASS=IN
            return out.toByteArray()
        }

        internal fun parseAnswers(msg: ByteArray, expectedId: Int): List<InetAddress> {
            fun u16(i: Int) = ((msg[i].toInt() and 0xFF) shl 8) or (msg[i + 1].toInt() and 0xFF)
            if (msg.size < 12 || u16(0) != expectedId) throw UnknownHostException("bad DNS reply id")
            val rcode = msg[3].toInt() and 0x0F
            if (rcode != 0) throw UnknownHostException("DNS rcode $rcode")
            val qd = u16(4); val an = u16(6)
            var i = 12
            fun skipName() {
                while (true) {
                    val len = msg[i].toInt() and 0xFF
                    if (len == 0) { i += 1; return }
                    if (len and 0xC0 == 0xC0) { i += 2; return }   // compression pointer ends the name
                    i += 1 + len
                }
            }
            repeat(qd) { skipName(); i += 4 }
            val result = mutableListOf<InetAddress>()
            repeat(an) {
                skipName()
                val type = u16(i); val cls = u16(i + 2); val rdLen = u16(i + 8)
                i += 10
                if (type == 1 && cls == 1 && rdLen == 4) result += InetAddress.getByAddress(msg.copyOfRange(i, i + 4))
                i += rdLen
            }
            return result
        }
    }
}
