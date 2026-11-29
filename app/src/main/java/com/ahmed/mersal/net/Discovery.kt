package com.ahmed.mersal.net

import com.ahmed.mersal.core.MiniJson
import com.ahmed.mersal.core.Protocol
import com.ahmed.mersal.core.int
import com.ahmed.mersal.core.str
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface

/** A discovered peer on the local network. */
data class Peer(
    val name: String,
    val address: String,
    val port: Int,
    val kind: String,          // "mersal" | "localsend"
    val lastSeen: Long = System.currentTimeMillis()
) {
    val key: String get() = "$kind|$address|$port"
}

/** UDP broadcast discovery for the Mersal protocol (port 53316). Pure packet codec + socket runner. */
object DiscoveryCodec {
    const val TYPE_DISCOVER = "mersal_discover"
    const val TYPE_ANNOUNCE = "mersal_announce"

    fun encodeDiscover(name: String): ByteArray = MiniJson.stringify(
        linkedMapOf<String, Any?>("type" to TYPE_DISCOVER, "name" to name, "port" to Protocol.PORT)
    ).toByteArray(Charsets.UTF_8)

    fun encodeAnnounce(name: String, port: Int): ByteArray = MiniJson.stringify(
        linkedMapOf<String, Any?>("type" to TYPE_ANNOUNCE, "name" to name, "port" to port)
    ).toByteArray(Charsets.UTF_8)

    /** Parses an announce packet; returns (type, name, port) or null when not ours. */
    fun decode(bytes: ByteArray, length: Int): Triple<String, String, Int>? {
        return try {
            val m = MiniJson.parseObject(String(bytes, 0, length, Charsets.UTF_8))
            val type = m.str("type") ?: return null
            if (type != TYPE_DISCOVER && type != TYPE_ANNOUNCE) return null
            Triple(type, m.str("name") ?: "?", m.int("port").takeIf { it > 0 } ?: Protocol.PORT)
        } catch (e: Exception) {
            null
        }
    }
}

class Discovery(
    private val deviceName: () -> String,
    private val onPeersChanged: (List<Peer>) -> Unit
) {
    @Volatile private var running = false
    private var socket: DatagramSocket? = null
    private val peers = LinkedHashMap<String, Peer>()
    private var thread: Thread? = null
    private var announceThread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ listenLoop() }, "mersal-discovery").apply { isDaemon = true; start() }
        announceThread = Thread({ announceLoop() }, "mersal-announce").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (e: Exception) {}
        socket = null
    }

    fun currentPeers(): List<Peer> = synchronized(peers) { ArrayList(peers.values) }

    private fun listenLoop() {
        try {
            val s = DatagramSocket(Protocol.DISCOVERY_PORT)
            s.broadcast = true
            socket = s
            val buf = ByteArray(2048)
            while (running) {
                val packet = DatagramPacket(buf, buf.size)
                s.receive(packet)
                val decoded = DiscoveryCodec.decode(packet.data, packet.length) ?: continue
                val fromIp = packet.address?.hostAddress ?: continue
                if (isOwnAddress(fromIp)) continue
                when (decoded.first) {
                    DiscoveryCodec.TYPE_DISCOVER -> {
                        // Answer so the searcher sees us immediately.
                        val reply = DiscoveryCodec.encodeAnnounce(deviceName(), Protocol.PORT)
                        s.send(DatagramPacket(reply, reply.size, packet.address, Protocol.DISCOVERY_PORT))
                    }
                    DiscoveryCodec.TYPE_ANNOUNCE -> {
                        val peer = Peer(decoded.second, fromIp, decoded.third, "mersal")
                        synchronized(peers) { peers[peer.key] = peer }
                        pruneAndNotify()
                    }
                }
            }
        } catch (e: Exception) {
            // Port busy / socket closed on stop — discovery is best-effort.
        }
    }

    private fun announceLoop() {
        // Periodically broadcast a discover so other Mersal devices answer with announces.
        while (running) {
            try {
                val s = socket
                if (s != null && !s.isClosed) {
                    val data = DiscoveryCodec.encodeDiscover(deviceName())
                    for (target in broadcastAddresses()) {
                        try { s.send(DatagramPacket(data, data.size, target, Protocol.DISCOVERY_PORT)) } catch (e: Exception) {}
                    }
                }
            } catch (e: Exception) {}
            try { Thread.sleep(3000) } catch (e: InterruptedException) { return }
            pruneAndNotify()
        }
    }

    private fun pruneAndNotify() {
        val now = System.currentTimeMillis()
        synchronized(peers) {
            val it = peers.entries.iterator()
            while (it.hasNext()) {
                if (now - it.next().value.lastSeen > 15_000) it.remove()
            }
        }
        onPeersChanged(currentPeers())
    }

    companion object {
        fun broadcastAddresses(): List<InetAddress> {
            val out = ArrayList<InetAddress>()
            try {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    for (addr in iface.interfaceAddresses) {
                        addr.broadcast?.let { out.add(it) }
                    }
                }
            } catch (e: Exception) {}
            if (out.isEmpty()) {
                try { out.add(InetAddress.getByName("255.255.255.255")) } catch (e: Exception) {}
            }
            return out
        }

        fun localIpv4Addresses(): List<String> {
            val out = ArrayList<String>()
            try {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val a = addrs.nextElement()
                        val host = a.hostAddress ?: continue
                        if (host.contains('.') && !host.startsWith("127.")) out.add(host)
                    }
                }
            } catch (e: Exception) {}
            return out
        }

        fun isOwnAddress(ip: String): Boolean = localIpv4Addresses().contains(ip)
    }
}
