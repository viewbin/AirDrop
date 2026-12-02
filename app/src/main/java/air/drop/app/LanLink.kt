package air.drop.app

import android.content.Context
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Передача по локальной сети и через интернет (прямое TCP-подключение).
 * Обнаружение в LAN: UDP-широковещание. Данные: TCP + собственное шифрование (SecureChannel).
 */
class LanLink(
    private val ctx: Context,
    private val settings: Settings,
    private val cb: Callbacks,
) {
    interface Callbacks {
        fun onLanPeer(p: Peer)
        fun onConnection(c: Connection)
    }

    companion object {
        const val UDP_PORT = 47474
        const val TCP_PORT = Settings.DEFAULT_PORT // порт по умолчанию, реальный порт приёма задаётся в настройках
        private const val TAG = "ADRP1"
    }

    private var rxSocket: DatagramSocket? = null
    private var mcLock: WifiManager.MulticastLock? = null
    @Volatile private var beaconRun = false
    private var beaconThread: Thread? = null
    private var server: ServerSocket? = null
    @Volatile var serverFailed = false

    @Synchronized
    fun startDiscovery() {
        if (rxSocket != null) return
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            mcLock = wm.createMulticastLock("airdrop").apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) { }
        val s = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(UDP_PORT))
            }
        } catch (_: Exception) { return }
        rxSocket = s
        thread(isDaemon = true, name = "lan-rx") {
            val buf = ByteArray(1024)
            while (!s.isClosed) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    s.receive(pkt)
                    val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                    val p = text.split("|", limit = 5)
                    if (p.size == 5 && p[0] == TAG && p[1] != settings.deviceId) {
                        val port = p[3].toIntOrNull() ?: continue
                        val host = pkt.address?.hostAddress ?: continue
                        cb.onLanPeer(
                            Peer(p[1], Settings.clean(p[4]).ifEmpty { "?" }, DeviceType.from(p[2]),
                                lanHost = host, lanPort = port, lastSeen = System.currentTimeMillis())
                        )
                    }
                } catch (_: Exception) {
                    if (s.isClosed) break
                }
            }
        }
    }

    @Synchronized
    fun startBeacon() {
        if (beaconThread != null) return
        beaconRun = true
        beaconThread = thread(isDaemon = true, name = "lan-tx") {
            val sock = try { DatagramSocket().apply { broadcast = true } } catch (_: Exception) { return@thread }
            try {
                while (beaconRun) {
                    val msg = "$TAG|${settings.deviceId}|${settings.deviceType.code}|${settings.listenPort.value}|${settings.name.value}"
                    val data = msg.toByteArray(Charsets.UTF_8)
                    for (addr in broadcastAddresses()) {
                        try { sock.send(DatagramPacket(data, data.size, addr, UDP_PORT)) } catch (_: Exception) { }
                    }
                    Thread.sleep(2000)
                }
            } catch (_: InterruptedException) {
            } finally { sock.close() }
        }
    }

    @Synchronized
    fun stopBeacon() {
        beaconRun = false
        beaconThread?.interrupt()
        beaconThread = null
    }

    @Synchronized
    fun startServer() {
        if (server != null) return
        val ss = try {
            ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(settings.listenPort.value)) }
        } catch (_: Exception) { serverFailed = true; return }
        serverFailed = false
        server = ss
        thread(isDaemon = true, name = "lan-accept") {
            while (!ss.isClosed) {
                try {
                    val s = ss.accept()
                    cb.onConnection(wrap(s, false))
                } catch (_: Exception) {
                    if (ss.isClosed) break
                }
            }
        }
    }

    @Synchronized
    fun stopServer() {
        try { server?.close() } catch (_: Exception) { }
        server = null
    }

    @Synchronized
    fun stop() {
        stopBeacon(); stopServer()
        try { rxSocket?.close() } catch (_: Exception) { }
        rxSocket = null
        try { mcLock?.release() } catch (_: Exception) { }
        mcLock = null
    }

    fun connect(host: String, port: Int, onSocket: (Socket) -> Unit = {}): Connection {
        val s = Socket()
        onSocket(s)
        s.connect(InetSocketAddress(host, port), 8000)
        return wrap(s, true)
    }

    private fun wrap(s: Socket, initiator: Boolean): Connection {
        s.tcpNoDelay = true
        s.soTimeout = 150_000
        return Connection(s.getInputStream(), s.getOutputStream(), { s.close() }, initiator)
    }

    private fun broadcastAddresses(): List<InetAddress> {
        val list = LinkedHashSet<InetAddress>()
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) ia.broadcast?.let { list += it }
            }
        } catch (_: Exception) { }
        try { list += InetAddress.getByName("255.255.255.255") } catch (_: Exception) { }
        return list.toList()
    }
}
