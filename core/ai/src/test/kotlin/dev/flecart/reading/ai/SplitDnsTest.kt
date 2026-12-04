package dev.flecart.reading.ai

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import kotlin.concurrent.thread

class SplitDnsTest {
    private val sentinel = InetAddress.getByAddress(byteArrayOf(1, 2, 3, 4))
    private val fallback = object : Dns {
        val asked = mutableListOf<String>()
        override fun lookup(hostname: String): List<InetAddress> { asked += hostname; return listOf(sentinel) }
    }

    /** Fake DNS server: answers any A query with 10.9.0.1 using a compressed name pointer. */
    private fun fakeServer(rcode: Int = 0): DatagramSocket {
        val sock = DatagramSocket(0, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            val buf = ByteArray(512); val p = DatagramPacket(buf, buf.size)
            sock.receive(p)
            val q = buf.copyOf(p.length)
            val resp = q.copyOf().also {
                it[2] = 0x81.toByte(); it[3] = (0x80 or rcode).toByte()
                it[6] = 0; it[7] = if (rcode == 0) 1 else 0
            }
            val answer = byteArrayOf(0xC0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 10, 9, 0, 1)
            val out = if (rcode == 0) resp + answer else resp
            sock.send(DatagramPacket(out, out.size, p.socketAddress))
        }
        return sock
    }

    @Test fun homeArpaGoesToVpnResolver() {
        val srv = fakeServer()
        val dns = SplitDns(InetSocketAddress(srv.localAddress, srv.localPort), fallback = fallback)
        assertEquals(listOf(InetAddress.getByAddress(byteArrayOf(10, 9, 0, 1))), dns.lookup("axon.home.arpa"))
        assertEquals(emptyList<String>(), fallback.asked)
    }

    @Test fun otherNamesUseFallback() {
        val dns = SplitDns(InetSocketAddress(InetAddress.getLoopbackAddress(), 9), fallback = fallback)
        assertEquals(listOf(sentinel), dns.lookup("example.com"))
        assertEquals(listOf("example.com"), fallback.asked)
    }

    @Test fun unreachableVpnResolverFallsBack() {
        val dead = DatagramSocket(0, InetAddress.getLoopbackAddress()) // never answers
        val dns = SplitDns(InetSocketAddress(dead.localAddress, dead.localPort), timeoutMs = 200, fallback = fallback)
        assertEquals(listOf(sentinel), dns.lookup("axon.home.arpa"))
        dead.close()
    }

    @Test fun nxdomainFallsBack() {
        val srv = fakeServer(rcode = 3)
        val dns = SplitDns(InetSocketAddress(srv.localAddress, srv.localPort), fallback = fallback)
        assertEquals(listOf(sentinel), dns.lookup("nope.home.arpa"))
    }

    @Test(expected = UnknownHostException::class) fun badIdRejected() {
        SplitDns.parseAnswers(SplitDns.buildQuery(42, "a.home.arpa"), expectedId = 43)
    }

    /** Live: croco's vpn-dns. Skipped off-host. */
    @Test fun liveCrocoVpnDns() {
        val vpn = InetSocketAddress("10.8.0.1", 53)
        val result = runCatching { SplitDns(vpn, timeoutMs = 800).queryA("axon.home.arpa") }.getOrNull()
        assumeTrue("vpn-dns not reachable here", !result.isNullOrEmpty())
        assertEquals("10.9.0.1", result!!.first().hostAddress)
    }
}
