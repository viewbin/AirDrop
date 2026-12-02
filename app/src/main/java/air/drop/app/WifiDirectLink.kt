package air.drop.app

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.MacAddress
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Передача без сети и без Google-сервисов: штатный Wi-Fi Direct (WifiP2pManager).
 *
 * Обнаружение: DNS-SD (сервис _airdrop._tcp). Соединение (Android 10+) — БЕЗ системных запросов:
 * отправитель поднимает свою группу со случайными SSID/паролем и «приглашает» получателя, публикуя эти данные
 * в своём DNS-SD объявлении; получатель, увидев приглашение со своим id, сам входит в группу.
 * Если так не вышло (или Android 9 и старше) — запасной вариант: обычный запрос на подключение (его нужно принять).
 * Данные идут по TCP внутри группы, поверх — тот же SecureChannel, что и для LAN.
 */
@SuppressLint("MissingPermission")
class WifiDirectLink(
    ctx: Context,
    private val settings: Settings,
    private val cb: Callbacks,
) {
    interface Callbacks {
        fun onPeerFound(address: String, id: String, name: String, type: DeviceType)
        fun onIncoming(conn: Connection)
        fun onError(source: String, message: String?)
        fun canJoin(): Boolean
    }

    companion object {
        const val SERVICE_TYPE = "_airdrop._tcp"
        const val P2P_PORT = 47476 // внутренний порт внутри Wi-Fi Direct группы
        private const val REFRESH_MS = 8000L
        private const val ALNUM = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        fun resName(r: Int) = when (r) {
            -1 -> "OK"
            -2 -> "TIMEOUT"
            -3 -> "NO_PERMISSION"
            WifiP2pManager.P2P_UNSUPPORTED -> "P2P_UNSUPPORTED"
            WifiP2pManager.BUSY -> "BUSY"
            WifiP2pManager.NO_SERVICE_REQUESTS -> "NO_SERVICE_REQUESTS"
            else -> "ERROR($r)"
        }
    }

    private class Pending { val result = CompletableFuture<Connection>() }
    private class Invite(val to: String, val ssid: String, val pass: String)

    private val app = ctx.applicationContext
    private val manager = app.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    val supported: Boolean = manager != null && app.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
    private val handler = Handler(Looper.getMainLooper())

    private var channel: WifiP2pManager.Channel? = null
    private var registered = false
    @Volatile private var discovering = false
    @Volatile private var advertising = false
    @Volatile private var requestAdded = false
    @Volatile private var pending: Pending? = null
    @Volatile private var invite: Invite? = null
    @Volatile private var live = false
    @Volatile private var activeServer: ServerSocket? = null
    private val establishing = AtomicBoolean(false)
    private val joining = AtomicBoolean(false)
    private val handledInvites = ConcurrentHashMap.newKeySet<String>()

    private val refresher = object : Runnable {
        override fun run() {
            if (!discovering) return
            refreshDiscovery()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val st = i.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    val off = st == WifiP2pManager.WIFI_P2P_STATE_DISABLED
                    Diag.log("p2p state: ${if (off) "DISABLED" else "ENABLED"}")
                    cb.onError("state", if (off) "WIFI_P2P_DISABLED" else null)
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val ch = channel ?: return
                    try {
                        manager?.requestConnectionInfo(ch) { info -> if (info != null && info.groupFormed) onGroupFormed(info) }
                    } catch (_: SecurityException) { }
                }
            }
        }
    }

    @Synchronized
    private fun ensure(): Pair<WifiP2pManager, WifiP2pManager.Channel>? {
        val m = manager ?: return null
        if (!supported) return null
        var ch = channel
        if (ch == null) {
            ch = try { m.initialize(app, Looper.getMainLooper()) { channel = null; Diag.log("p2p channel lost") } } catch (_: SecurityException) { null }
            channel = ch
        }
        if (ch == null) return null
        if (!registered) {
            registered = true
            val f = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            }
            ContextCompat.registerReceiver(app, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        return m to ch
    }

    /** Синхронно ждёт результат вызова WifiP2pManager. Возвращает -1 при успехе, иначе код причины. Только из фонового потока! */
    private fun await(block: (WifiP2pManager.ActionListener) -> Unit): Int {
        val latch = CountDownLatch(1)
        var result = -2
        try {
            block(object : WifiP2pManager.ActionListener {
                override fun onSuccess() { result = -1; latch.countDown() }
                override fun onFailure(reason: Int) { result = reason; latch.countDown() }
            })
        } catch (_: SecurityException) { return -3 }
        return if (latch.await(6, TimeUnit.SECONDS)) result else -2
    }

    /** Слушатель без ожидания. Кратковременные BUSY не считаем ошибкой, чтобы не пугать пользователя. */
    private fun action(source: String, onFail: () -> Unit = {}) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() { cb.onError(source, null) }
        override fun onFailure(reason: Int) {
            Diag.log("$source failed: ${resName(reason)}")
            if (reason != WifiP2pManager.BUSY) cb.onError(source, "$source: ${resName(reason)}")
            onFail()
        }
    }

    // ---------- объявление себя ----------

    private fun txt(): Map<String, String> {
        val m = linkedMapOf("i" to settings.deviceId, "t" to settings.deviceType.code, "n" to settings.name.value)
        invite?.let { m["to"] = it.to; m["s"] = it.ssid; m["p"] = it.pass }
        return m
    }

    private fun publishService() {
        val (m, ch) = ensure() ?: return
        val info = WifiP2pDnsSdServiceInfo.newInstance("ad" + settings.deviceId.take(10), SERVICE_TYPE, txt())
        try {
            m.clearLocalServices(ch, null)
            m.addLocalService(ch, info, action("advertise") { advertising = false })
        } catch (_: SecurityException) {
            advertising = false
            cb.onError("advertise", "MISSING_PERMISSION")
        }
    }

    fun startAdvertising() {
        if (advertising) return
        advertising = true
        Diag.log("advertising on")
        publishService()
    }

    fun stopAdvertising() {
        advertising = false
        val (m, ch) = ensure() ?: return
        try { m.clearLocalServices(ch, null) } catch (_: Exception) { }
    }

    // ---------- поиск других ----------

    fun startDiscovery() {
        val (m, ch) = ensure() ?: return
        if (discovering) return
        discovering = true
        Diag.log("discovery on")
        try {
            m.setDnsSdResponseListeners(
                ch,
                WifiP2pManager.DnsSdServiceResponseListener { _, _, _ -> },
                WifiP2pManager.DnsSdTxtRecordListener { _, txt, dev -> handleTxt(txt, dev) },
            )
        } catch (_: SecurityException) { }
        refreshDiscovery()
        handler.removeCallbacks(refresher)
        handler.postDelayed(refresher, REFRESH_MS)
    }

    /** Запрос сервисов добавляется один раз, затем лишь периодически перезапускается поиск — так список не мигает. */
    fun refreshDiscovery() {
        if (!discovering || pending != null || establishing.get() || live || joining.get()) return
        val (m, ch) = ensure() ?: return
        try {
            if (!requestAdded) {
                requestAdded = true
                m.clearServiceRequests(ch, null)
                m.addServiceRequest(ch, WifiP2pDnsSdServiceRequest.newInstance(), action("discover") { requestAdded = false })
            }
            m.discoverServices(ch, action("discover") { requestAdded = false })
        } catch (_: SecurityException) {
            cb.onError("discover", "MISSING_PERMISSION")
        }
    }

    fun stopDiscovery() {
        discovering = false
        handler.removeCallbacks(refresher)
        requestAdded = false
        val (m, ch) = ensure() ?: return
        try {
            m.clearServiceRequests(ch, null)
            m.stopPeerDiscovery(ch, null)
        } catch (_: Exception) { }
    }

    private fun handleTxt(txt: Map<String, String>, dev: WifiP2pDevice) {
        val id = txt["i"] ?: return
        if (id == settings.deviceId || id.length < 8) return
        cb.onPeerFound(dev.deviceAddress, id, Settings.clean(txt["n"] ?: "").ifEmpty { "?" }, DeviceType.from(txt["t"]))
        val ssid = txt["s"]; val pass = txt["p"]
        if (txt["to"] == settings.deviceId && ssid != null && pass != null && Build.VERSION.SDK_INT >= 29) {
            maybeJoin(ssid, pass, dev.deviceAddress)
        }
    }

    // ---------- получатель: вход в группу по приглашению ----------

    private fun maybeJoin(ssid: String, pass: String, goAddress: String) {
        if (!cb.canJoin() || live || pending != null || ssid in handledInvites) return
        if (!joining.compareAndSet(false, true)) return
        handledInvites.add(ssid)
        thread(isDaemon = true, name = "p2p-join") {
            try {
                Diag.log("invite received: joining $ssid")
                val (m, ch) = ensure() ?: return@thread
                requestAdded = false
                await { m.clearServiceRequests(ch, it) }
                await { m.stopPeerDiscovery(ch, it) }
                var joined = false
                for (attempt in 1..8) {
                    val cfg = WifiP2pConfig.Builder()
                        .setNetworkName(ssid).setPassphrase(pass)
                        .setDeviceAddress(MacAddress.fromString(goAddress)).build()
                    val r = await { m.connect(ch, cfg, it) }
                    Diag.log("join attempt $attempt: ${resName(r)}")
                    if (r == -1) { joined = true; break }
                    Thread.sleep(2500)
                }
                if (joined) {
                    val end = System.currentTimeMillis() + 25_000
                    while (System.currentTimeMillis() < end && !live) Thread.sleep(300)
                    if (!live) { Diag.log("join: no data link, giving up"); removeGroup() }
                }
            } catch (e: Exception) {
                Diag.log("join error: ${e.message}")
            } finally {
                joining.set(false)
                handler.post { refreshDiscovery() }
            }
        }
    }

    // ---------- отправитель ----------

    /** Запросить соединение. Блокирующих вызовов в главном потоке нет — вся работа в отдельном потоке. */
    fun connect(address: String, targetId: String): CompletableFuture<Connection> {
        val p = Pending()
        val pr = ensure()
        if (pr == null) {
            p.result.completeExceptionally(IOException("wifi direct unavailable"))
            return p.result
        }
        pending = p
        thread(isDaemon = true, name = "p2p-connect") {
            try {
                val (m, ch) = pr
                Diag.log("connect to $address (id ${targetId.take(6)})")
                quiesce(m, ch)
                if (Build.VERSION.SDK_INT >= 29 && inviteFlow(m, ch, p, targetId)) return@thread
                if (p.result.isDone) return@thread
                pbcFlow(m, ch, p, address)
            } catch (e: Exception) {
                fail(p, e)
            }
        }
        return p.result
    }

    private fun quiesce(m: WifiP2pManager, ch: WifiP2pManager.Channel) {
        requestAdded = false
        await { m.clearServiceRequests(ch, it) }
        await { m.stopPeerDiscovery(ch, it) }
        await { m.removeGroup(ch, it) }
        Thread.sleep(600)
    }

    /** true — вопрос решён (успех или окончательная ошибка), false — нужен запасной вариант. */
    @androidx.annotation.RequiresApi(29)
    private fun inviteFlow(m: WifiP2pManager, ch: WifiP2pManager.Channel, p: Pending, targetId: String): Boolean {
        val rnd = SecureRandom()
        fun rs(n: Int) = (1..n).map { ALNUM[rnd.nextInt(ALNUM.length)] }.joinToString("")
        val ssid = "DIRECT-ad-" + rs(8)
        val pass = rs(16)
        invite = Invite(targetId, ssid, pass)
        publishService()
        Diag.log("invite published ($ssid)")
        val cfg = WifiP2pConfig.Builder()
            .setNetworkName(ssid).setPassphrase(pass)
            .enablePersistentMode(false)
            .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ)
            .build()
        val r = await { m.createGroup(ch, cfg, it) }
        Diag.log("createGroup: ${resName(r)}")
        if (r != -1) { dropInvite(); return false }
        try {
            p.result.get(20, TimeUnit.SECONDS)
            dropInvite()
            return true
        } catch (_: TimeoutException) {
            Diag.log("invite not taken within 20s, falling back to request")
        } catch (_: ExecutionException) {
            dropInvite()
            return true // ошибка уже передана вызывающему через p.result
        }
        dropInvite()
        abortEstablishing()
        await { m.removeGroup(ch, it) }
        Thread.sleep(800)
        return false
    }

    private fun dropInvite() {
        if (invite != null) { invite = null; if (advertising) publishService() }
    }

    /** Запасной вариант: обычный запрос на подключение (получателю нужно принять запрос Android). */
    private fun pbcFlow(m: WifiP2pManager, ch: WifiP2pManager.Channel, p: Pending, address: String) {
        var last = "?"
        for (attempt in 1..4) {
            if (p.result.isDone) return
            val cfg = WifiP2pConfig().apply {
                deviceAddress = address
                wps.setup = WpsInfo.PBC
                groupOwnerIntent = 0
            }
            val r = await { m.connect(ch, cfg, it) }
            Diag.log("connect(request) attempt $attempt: ${resName(r)}")
            if (r == -1) return // запрос отправлен; дальше onGroupFormed завершит p.result
            last = resName(r)
            Thread.sleep(1500)
        }
        fail(p, IOException("wifi direct: $last"))
    }

    private fun fail(p: Pending, e: Exception) {
        if (pending === p) pending = null
        p.result.completeExceptionally(e)
    }

    // ---------- TCP внутри группы ----------

    private fun abortEstablishing() {
        try { activeServer?.close() } catch (_: Exception) { }
        val end = System.currentTimeMillis() + 3000
        while (establishing.get() && System.currentTimeMillis() < end) Thread.sleep(100)
    }

    private fun onGroupFormed(info: WifiP2pInfo) {
        if (live || !establishing.compareAndSet(false, true)) return
        val p = pending
        Diag.log("group formed: owner=${info.isGroupOwner}, ip=${info.groupOwnerAddress?.hostAddress}")
        thread(isDaemon = true, name = "p2p-establish") {
            try {
                val sock: Socket
                if (info.isGroupOwner) {
                    val ss = ServerSocket()
                    activeServer = ss
                    try {
                        ss.reuseAddress = true
                        ss.bind(InetSocketAddress(P2P_PORT))
                        ss.soTimeout = 45_000
                        sock = ss.accept()
                    } finally { activeServer = null; try { ss.close() } catch (_: Exception) { } }
                } else {
                    val host = info.groupOwnerAddress?.hostAddress ?: throw IOException("no group owner address")
                    sock = connectWithRetry(host, P2P_PORT, 20_000)
                }
                sock.tcpNoDelay = true
                sock.soTimeout = 150_000
                live = true
                Diag.log("data link up")
                val conn = Connection(sock.getInputStream(), sock.getOutputStream(), {
                    live = false
                    try { sock.close() } catch (_: Exception) { }
                    removeGroup()
                    handler.postDelayed({ refreshDiscovery() }, 1500)
                }, !info.isGroupOwner)
                if (p != null) { pending = null; p.result.complete(conn) } else cb.onIncoming(conn)
            } catch (e: Exception) {
                Diag.log("data link failed: ${e.javaClass.simpleName} ${e.message}")
                if (p != null && !p.result.isDone && invite == null) fail(p, e)
                if (p == null || invite == null) removeGroup()
            } finally {
                establishing.set(false)
            }
        }
    }

    private fun connectWithRetry(host: String, port: Int, totalMs: Long): Socket {
        val end = System.currentTimeMillis() + totalMs
        var last: Exception? = null
        while (System.currentTimeMillis() < end) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress(host, port), 3000)
                return s
            } catch (e: Exception) {
                last = e
                try { s.close() } catch (_: Exception) { }
                Thread.sleep(600)
            }
        }
        throw last ?: IOException("timeout")
    }

    fun removeGroup() {
        val (m, ch) = ensure() ?: return
        try { m.removeGroup(ch, null) } catch (_: Exception) { }
    }

    /** Полная остановка (выход из приложения). */
    fun release() {
        stopAdvertising(); stopDiscovery(); removeGroup()
    }
}
