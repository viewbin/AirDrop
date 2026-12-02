package air.drop.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

class Engine(private val app: Application, val settings: Settings) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val lanPeers = ConcurrentHashMap<String, Peer>()
    private val p2pPeers = ConcurrentHashMap<String, Peer>()
    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()

    private val _staged = MutableStateFlow<List<Item>>(emptyList())
    val staged: StateFlow<List<Item>> = _staged.asStateFlow()

    private val _session = MutableStateFlow<SessionState>(SessionState.Idle)
    val session: StateFlow<SessionState> = _session.asStateFlow()

    private val _history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val history: StateFlow<List<HistoryEntry>> = _history.asStateFlow()

    /** Номер текущего получателя и общее число при отправке нескольким устройствам. */
    private val _queue = MutableStateFlow<Pair<Int, Int>?>(null)
    val queue: StateFlow<Pair<Int, Int>?> = _queue.asStateFlow()

    /** Поиск и приём включены (вручную или автоматически при входе). */
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _problems = MutableStateFlow<List<Problem>>(emptyList())
    val problems: StateFlow<List<Problem>> = _problems.asStateFlow()

    /** Ошибки Wi-Fi Direct по источникам. Каждая очищается только своим успехом, поэтому «залипнуть» не может. */
    private val p2pErrors = ConcurrentHashMap<String, String>()

    private val busy = AtomicBoolean(false)
    @Volatile private var current: Connection? = null
    @Volatile private var currentCh: SecureChannel? = null
    @Volatile private var pendingDecision: CompletableFuture<Boolean>? = null
    @Volatile private var userCancelled = false
    @Volatile private var abortHook: (() -> Unit)? = null
    @Volatile private var started = false
    private val saver = Saver(app)

    private val lan = LanLink(app, settings, object : LanLink.Callbacks {
        override fun onLanPeer(p: Peer) {
            if (!_active.value) return
            lanPeers[p.id] = p; publish()
        }
        override fun onConnection(c: Connection) { handleIncoming(c) }
    })

    private val wd: WifiDirectLink? by lazy {
        try {
            val l = WifiDirectLink(app, settings, object : WifiDirectLink.Callbacks {
                override fun onPeerFound(address: String, id: String, name: String, type: DeviceType) {
                    if (id == settings.deviceId || !_active.value) return
                    p2pPeers[address] = Peer(id, name, type, endpointId = address, lastSeen = System.currentTimeMillis())
                    publish()
                }
                override fun onIncoming(conn: Connection) {
                    if (!_active.value || !settings.visible.value) { conn.close(); return }
                    handleIncoming(conn)
                }
                override fun onError(source: String, message: String?) {
                    if (message == null) p2pErrors.remove(source) else p2pErrors[source] = message
                    refreshProblems()
                }
                override fun canJoin(): Boolean = _active.value && settings.visible.value && !busy.get()
            })
            if (l.supported) l else null
        } catch (_: Throwable) { null }
    }

    // ---------- жизненный цикл ----------

    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch {
            var tick = 0
            while (true) {
                delay(2000)
                tick++
                val now = System.currentTimeMillis()
                var changed = lanPeers.values.removeIf { now - it.lastSeen > 7000 }
                if (p2pPeers.values.removeIf { now - it.lastSeen > 45_000 }) changed = true
                if (changed) publish()
                refreshProblems()
                if (_active.value && !busy.get()) {
                    if (p2pErrors.isNotEmpty() && tick % 8 == 0) retryP2p() // ошибка могла быть из-за ещё не выданного разрешения
                }
            }
        }
        refreshProblems()
    }

    private fun retryP2p() {
        if (settings.searchMode.value == SearchMode.NETWORK) return
        runCatching {
            wd?.startDiscovery()
            if (settings.visible.value) wd?.startAdvertising()
        }
    }

    fun refreshProblems() {
        val portBusy = if (lan.serverFailed && settings.searchMode.value != SearchMode.NEARBY) settings.listenPort.value else null
        _problems.value = computeProblems(app, settings.searchMode.value, wd != null, p2pErrors.values.firstOrNull(), portBusy)
    }

    fun setActive(v: Boolean) { if (v) activate() else deactivate() }

    @Synchronized
    private fun activate() {
        if (_active.value) return
        _active.value = true
        p2pErrors.clear()
        applyComponents()
        refreshProblems()
    }

    @Synchronized
    private fun deactivate() {
        _active.value = false
        lan.stop()
        runCatching { wd?.stopAdvertising() }
        runCatching { wd?.stopDiscovery() }
        lanPeers.clear(); p2pPeers.clear(); publish()
        stopKeepAlive()
    }

    fun setVisible(v: Boolean) { settings.setVisible(v); applyComponents() }

    fun onModeChanged() { applyComponents(); refreshProblems() }

    fun onPortChanged() {
        if (_active.value) {
            lan.stopServer()
            if (settings.visible.value && settings.searchMode.value != SearchMode.NEARBY) lan.startServer()
        }
        refreshProblems()
    }

    fun onNameChanged() {
        if (_active.value && settings.visible.value && settings.searchMode.value != SearchMode.NETWORK) {
            runCatching { wd?.stopAdvertising() }
            runCatching { wd?.startAdvertising() }
        }
    }

    fun onPermissionsChanged() { p2pErrors.clear(); refreshProblems(); restartP2p() }

    private fun restartP2p() {
        if (!_active.value || wd == null) return
        scope.launch {
            runCatching { wd?.stopAdvertising(); wd?.stopDiscovery() }
            p2pPeers.clear(); publish()
            delay(300)
            applyComponents()
        }
    }

    /** Включает/выключает компоненты по режиму поиска и видимости. */
    @Synchronized
    private fun applyComponents() {
        if (!_active.value) return
        val mode = settings.searchMode.value
        val net = mode != SearchMode.NEARBY
        val near = mode != SearchMode.NETWORK
        val vis = settings.visible.value

        if (net) {
            lan.startDiscovery()
            if (vis) { lan.startBeacon(); lan.startServer() } else { lan.stopBeacon(); lan.stopServer() }
        } else {
            lan.stop(); lanPeers.clear()
        }

        val w = wd
        if (near && w != null) {
            runCatching { w.startDiscovery() }
            if (vis) runCatching { w.startAdvertising() } else runCatching { w.stopAdvertising() }
        } else {
            runCatching { w?.stopDiscovery() }
            runCatching { w?.stopAdvertising() }
            p2pPeers.clear()
        }
        publish()
        if (vis) startKeepAlive() else stopKeepAlive()
    }

    /** Полное отключение: прерывает передачу, останавливает поиск, приём и фоновую службу. */
    fun shutdown() {
        userCancelled = true
        _session.value = SessionState.Idle
        pendingDecision?.complete(false)
        val ch = currentCh; val conn = current; val hook = abortHook
        Thread {
            try { ch?.cancelBestEffort() } catch (_: Throwable) { }
            try { hook?.invoke() } catch (_: Throwable) { }
            conn?.close()
        }.start()
        deactivate()
        runCatching { wd?.release() }
        stopKeepAlive()
    }

    private fun startKeepAlive() {
        try { ContextCompat.startForegroundService(app, Intent(app, KeepAliveService::class.java)) } catch (_: Exception) { }
    }
    private fun stopKeepAlive() {
        try { app.stopService(Intent(app, KeepAliveService::class.java)) } catch (_: Exception) { }
    }

    private fun publish() {
        val map = HashMap<String, Peer>()
        for (p in lanPeers.values) map[p.id] = p
        for (p in p2pPeers.values) {
            val e = map[p.id]
            map[p.id] = if (e == null) p else e.copy(endpointId = p.endpointId)
        }
        _peers.value = map.values.sortedBy { it.name.lowercase() }
    }

    fun lanAddresses(): List<String> {
        val out = ArrayList<String>()
        val port = settings.listenPort.value
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in ni.inetAddresses) if (a is Inet4Address && !a.isLoopbackAddress) out += "${a.hostAddress}:$port"
            }
        } catch (_: Exception) { }
        return out
    }

    // ---------- выбор содержимого ----------

    fun addUris(uris: List<Uri>) {
        scope.launch { addItems(uris.mapNotNull { queryFile(it) }) }
    }

    fun addText(text: String) {
        val t = text.take(500_000)
        if (t.isNotBlank()) _staged.value = _staged.value + TextItem(t)
    }

    fun addFolder(uri: Uri) {
        scope.launch {
            val root = DocumentFile.fromTreeUri(app, uri) ?: return@launch
            val out = ArrayList<FileItem>()
            fun walk(dir: DocumentFile, prefix: String) {
                for (f in dir.listFiles()) {
                    if (out.size >= 50_000) return
                    val n = f.name ?: continue
                    if (f.isDirectory) walk(f, "$prefix$n/")
                    else if (f.isFile) out += FileItem(f.uri, "$prefix$n", f.length())
                }
            }
            walk(root, (root.name ?: "folder") + "/")
            addItems(out)
        }
    }

    fun clearStaged() { _staged.value = emptyList() }

    private fun addItems(items: List<Item>) { if (items.isNotEmpty()) _staged.value = _staged.value + items }

    private fun queryFile(uri: Uri): FileItem? {
        var name: String? = null
        var size = -1L
        try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        } catch (_: Exception) { }
        if (size < 0) size = try { app.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L } catch (_: Exception) { -1L }
        if (size < 0) return null
        return FileItem(uri, name ?: uri.lastPathSegment ?: "file", size)
    }

    // ---------- управление сессией из UI ----------

    fun decide(ok: Boolean) { pendingDecision?.complete(ok) }

    /**
     * Отмена на любом этапе (подключение, сверка кода, передача). Окно закрывается сразу, а в фоне:
     * собеседнику уходит сигнал отмены, ждущие подключения/чтения прерываются, соединение закрывается,
     * недокачанный файл удаляется. При отправке нескольким устройствам отменяется вся очередь.
     */
    fun cancel() {
        userCancelled = true
        _session.value = SessionState.Idle
        pendingDecision?.complete(false)
        val ch = currentCh; val conn = current; val hook = abortHook
        scope.launch {
            try { ch?.cancelBestEffort() } catch (_: Throwable) { }
            try { hook?.invoke() } catch (_: Throwable) { }
            conn?.close()
        }
    }

    fun dismiss() {
        val s = _session.value
        if (s is SessionState.Finished || s is SessionState.Failed || s is SessionState.QueueDone) _session.value = SessionState.Idle
    }

    /** Все обновления состояния из рабочих потоков идут через post: после отмены окно не «оживает». */
    private fun post(s: SessionState) { if (!userCancelled) _session.value = s }

    private val socketHook: (Socket) -> Unit = { s -> abortHook = { runCatching { s.close() } } }

    // ---------- отправка (одному или нескольким получателям по очереди) ----------

    private class Target(val label: String, val relay: Boolean, val p2p: Boolean = false, val open: () -> Connection)

    fun connectTo(peer: Peer) = sendToPeers(listOf(peer))

    fun sendToPeers(list: List<Peer>) = startQueue(list.map { p -> Target(p.name, false, p.lanHost == null) { openPeer(p) } })

    fun connectAddress(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        val idx = t.lastIndexOf(':')
        val port = if (idx > 0) t.substring(idx + 1).toIntOrNull() else null
        val host = if (port != null) t.substring(0, idx) else t
        startQueue(listOf(Target(host, false) { lan.connect(host, port ?: LanLink.TCP_PORT, socketHook) }))
    }

    fun startRelaySend(rawCode: String) {
        val host = settings.relayHost.value
        val code = RelayLink.normalize(rawCode)
        if (host.isBlank() || code.length != 8) return
        startQueue(listOf(Target(code, true) { RelayLink.open(host, code, false, socketHook) }))
    }

    fun startRelayReceive() {
        val host = settings.relayHost.value
        if (host.isBlank()) return
        if (!busy.compareAndSet(false, true)) return
        userCancelled = false
        abortHook = null
        val code = RelayLink.newCode()
        _session.value = SessionState.RelayWaiting(code)
        scope.launch {
            var conn: Connection? = null
            try {
                conn = RelayLink.open(host, code, true, socketHook)
                current = conn
                if (userCancelled) throw IOException("cancelled")
                runReceiver(conn, true)
            } catch (e: Throwable) {
                failed(e)
            } finally {
                cleanup(conn)
            }
        }
    }

    private fun openPeer(p: Peer): Connection {
        val host = p.lanHost
        if (host != null) {
            try { return lan.connect(host, p.lanPort, socketHook) } catch (e: Exception) {
                if (userCancelled || p.endpointId == null) throw e
            }
        }
        val addr = p.endpointId ?: throw IOException("no route")
        val w = wd ?: throw IOException("wifi direct unavailable")
        Diag.log("send via Wi-Fi Direct to ${p.name}")
        val f = w.connect(addr, p.id)
        abortHook = { f.cancel(true); w.removeGroup() }
        return f.get(90, TimeUnit.SECONDS)
    }

    private fun startQueue(targets: List<Target>) {
        val items = _staged.value
        if (items.isEmpty() || targets.isEmpty()) return
        if (!busy.compareAndSet(false, true)) return
        userCancelled = false
        abortHook = null
        val multi = targets.size > 1
        _session.value = SessionState.Connecting(targets[0].label, targets[0].p2p)
        scope.launch {
            val results = ArrayList<QueueResult>()
            try {
                for ((i, t) in targets.withIndex()) {
                    if (userCancelled) break
                    if (multi) _queue.value = (i + 1) to targets.size
                    val err = doSend(t, items, multi)
                    if (userCancelled) break
                    if (!multi) {
                        if (err != null) failed(err)
                        break
                    }
                    results += if (err == null) QueueResult(t.label, true, null, null)
                    else classify(err).let { QueueResult(t.label, false, it.first, it.second) }
                }
                if (multi && !userCancelled) {
                    if (results.all { it.ok }) _staged.value = emptyList()
                    post(SessionState.QueueDone(results))
                }
            } finally {
                _queue.value = null
                userCancelled = false
                busy.set(false)
            }
        }
    }

    /** Одна отправка одному получателю. Возвращает null при успехе или причину неудачи. */
    private fun doSend(t: Target, items: List<Item>, multi: Boolean): Throwable? {
        var conn: Connection? = null
        try {
            abortHook = null
            post(SessionState.Connecting(t.label, t.p2p))
            conn = t.open()
            current = conn
            if (userCancelled) throw IOException("cancelled")
            return if (runSender(conn, items, t.relay, multi)) null else SkippedException()
        } catch (e: Throwable) {
            return e
        } finally {
            releaseConn(conn)
        }
    }

    /** true — передача завершена, false — пользователь отказался на этапе сверки кода. */
    private fun runSender(conn: Connection, items: List<Item>, relay: Boolean, multi: Boolean): Boolean {
        val ch = SecureChannel.handshake(conn.input, conn.output, conn.initiator)
        currentCh = ch
        ch.send(Proto.HELLO, helloBytes())
        val hello = readHello(ch)
        val peer = hello.name
        if (userCancelled) throw IOException("cancelled")

        // Код сверки не показываем, только если это выбрано в настройках (у нас или у получателя).
        // Передачи через интернет всегда требуют сверки кода.
        val skipVerify = !relay && (settings.autoAccept.value || hello.auto)
        if (!skipVerify) {
            val decision = CompletableFuture<Boolean>()
            pendingDecision = decision
            post(SessionState.Verify(peer, ch.code))
            val ok = try { decision.get(120, TimeUnit.SECONDS) } catch (_: TimeoutException) { false }
            pendingDecision = null
            if (!ok) {
                ch.cancelBestEffort()
                if (!userCancelled && !multi) _session.value = SessionState.Idle
                return false
            }
        }

        val arr = JSONArray()
        var total = 0L
        var files = 0
        for (item in items) {
            when (item) {
                is FileItem -> {
                    arr.put(JSONObject().put("k", "f").put("p", item.relPath).put("s", item.size))
                    total += item.size; files++
                }
                is TextItem -> arr.put(JSONObject().put("k", "t").put("t", item.text))
            }
        }
        ch.send(Proto.OFFER, JSONObject().put("items", arr).toString().toByteArray(Charsets.UTF_8))
        post(SessionState.WaitingAccept(peer))

        val reply = ch.receive()
        when (reply.type) {
            Proto.ACCEPT -> {}
            Proto.REJECT -> throw RejectedException()
            else -> throw IOException("protocol")
        }

        val meter = Meter(peer, true, total)
        meter.push()
        val buf = ByteArray(Proto.CHUNK)
        for (item in items) {
            if (item !is FileItem) continue
            if (userCancelled) throw IOException("cancelled")
            meter.name = item.relPath.substringAfterLast('/')
            val ins = app.contentResolver.openInputStream(item.uri) ?: throw IOException("cannot open ${item.relPath}")
            ins.use { s ->
                var remaining = item.size
                while (remaining > 0) {
                    if (userCancelled) throw IOException("cancelled")
                    val n = s.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (n < 0) throw IOException("file changed: ${item.relPath}")
                    ch.send(Proto.DATA, buf, 0, n)
                    remaining -= n
                    meter.add(n)
                }
            }
        }
        val done = ch.receive()
        if (done.type != Proto.DONE) throw IOException("protocol")

        val now = System.currentTimeMillis()
        val detail = app.getString(R.string.done_detail, files, Formatter.formatShortFileSize(app, total))
        if (files > 0) addHistory(HistoryEntry(false, peer, detail, null, null, now))
        for (t in items.filterIsInstance<TextItem>()) addHistory(HistoryEntry(false, peer, "", null, t.text, now))
        if (!multi) {
            post(SessionState.Finished(peer, true, files, total, emptyList()))
            _staged.value = emptyList()
        }
        return true
    }

    // ---------- приём ----------

    private class Entry(val isText: Boolean, val path: String, val size: Long, val text: String)
    private class Hello(val name: String, val auto: Boolean)

    private fun handleIncoming(conn: Connection) {
        if (!busy.compareAndSet(false, true)) { conn.close(); return }
        userCancelled = false
        abortHook = null
        scope.launch {
            try {
                current = conn
                runReceiver(conn, false)
            } catch (e: Throwable) {
                failed(e)
            } finally {
                cleanup(conn)
            }
        }
    }

    private fun runReceiver(conn: Connection, relay: Boolean) {
        val ch = SecureChannel.handshake(conn.input, conn.output, conn.initiator)
        currentCh = ch
        ch.send(Proto.HELLO, helloBytes())
        val hello = readHello(ch)
        val peer = hello.name
        val auto = settings.autoAccept.value && !relay
        // Код показывается сразу на обоих устройствах, пока отправитель его подтверждает.
        post(if (auto) SessionState.Connecting(peer) else SessionState.VerifyWait(peer, ch.code))

        val first = ch.receive() // сигнал отмены от отправителя приходит как PeerCancelledException
        if (first.type != Proto.OFFER) throw IOException("protocol")

        val arr = JSONObject(String(first.data, Charsets.UTF_8)).getJSONArray("items")
        val entries = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.getString("k") == "t") entries += Entry(true, "", 0, o.getString("t"))
            else {
                val size = o.getLong("s")
                if (size < 0) throw IOException("bad size")
                entries += Entry(false, o.getString("p"), size, "")
            }
        }
        val files = entries.count { !it.isText }
        val texts = entries.size - files
        val total = entries.filter { !it.isText }.sumOf { it.size }

        if (!auto) {
            val decision = CompletableFuture<Boolean>()
            pendingDecision = decision
            post(SessionState.Offer(peer, ch.code, files, texts, total))
            val ok = try { decision.get(120, TimeUnit.SECONDS) } catch (_: TimeoutException) { false }
            pendingDecision = null
            if (!ok) {
                try { ch.send(Proto.REJECT) } catch (_: Exception) { }
                if (!userCancelled) _session.value = SessionState.Idle
                return
            }
        }
        ch.send(Proto.ACCEPT)

        val meter = Meter(peer, false, total)
        meter.push()
        val gotTexts = ArrayList<String>()
        var lastUri: Uri? = null
        for (e in entries) {
            if (e.isText) { gotTexts += e.text; continue }
            meter.name = e.path.substringAfterLast('/').substringAfterLast('\\')
            val o = saver.create(e.path)
            var ok2 = false
            try {
                var remaining = e.size
                while (remaining > 0) {
                    val f = ch.receive()
                    if (f.type != Proto.DATA || f.data.size > remaining) throw IOException("protocol")
                    o.stream.write(f.data)
                    remaining -= f.data.size
                    meter.add(f.data.size)
                }
                o.stream.close()
                ok2 = true
            } finally {
                if (!ok2) runCatching { o.stream.close() }
                lastUri = o.finish(ok2) // при ошибке/отмене недокачанный файл удаляется
            }
        }
        ch.send(Proto.DONE)

        val now = System.currentTimeMillis()
        val detail = app.getString(R.string.done_detail, files, Formatter.formatShortFileSize(app, total))
        if (files > 0) addHistory(HistoryEntry(true, peer, detail, if (files == 1) lastUri else null, null, now))
        for (t in gotTexts) addHistory(HistoryEntry(true, peer, "", null, t, now))
        post(SessionState.Finished(peer, false, files, total, gotTexts))
    }

    // ---------- общее ----------

    private inner class Meter(val peer: String, val sending: Boolean, val total: Long) {
        var done = 0L
        var name = ""
        private var last = 0L
        private val t0 = SystemClock.elapsedRealtime()
        fun add(n: Int) {
            done += n
            val now = SystemClock.elapsedRealtime()
            if (now - last >= 150 || done >= total) { last = now; push() }
        }
        fun push() {
            val el = maxOf(1L, SystemClock.elapsedRealtime() - t0)
            post(SessionState.Progress(peer, sending, name, done, total, done * 1000 / el))
        }
    }

    private fun helloBytes(): ByteArray =
        JSONObject().put("n", settings.name.value).put("t", settings.deviceType.code)
            .put("a", settings.autoAccept.value).toString().toByteArray(Charsets.UTF_8)

    private fun readHello(ch: SecureChannel): Hello {
        val f = ch.receive()
        if (f.type != Proto.HELLO) throw IOException("protocol")
        val o = JSONObject(String(f.data, Charsets.UTF_8))
        val n = o.optString("n", "?").filter { !it.isISOControl() }.trim().take(64).ifEmpty { "?" }
        return Hello(n, o.optBoolean("a", false))
    }

    private fun addHistory(e: HistoryEntry) { _history.value = listOf(e) + _history.value.take(199) }

    private fun classify(e: Throwable): Pair<FailKind, String?> {
        val cause = (e as? ExecutionException)?.cause ?: e
        return when (cause) {
            is SkippedException -> FailKind.SKIPPED to null
            is RejectedException -> FailKind.REJECTED to null
            is PeerCancelledException -> FailKind.PEER_CANCELLED to null
            is EOFException, is SocketException -> FailKind.LOST to null
            else -> FailKind.ERROR to (cause.message ?: cause.javaClass.simpleName)
        }
    }

    private fun failed(e: Throwable) {
        if (userCancelled) { _session.value = SessionState.Idle; return }
        val cause = (e as? ExecutionException)?.cause ?: e
        if (cause is SkippedException) { _session.value = SessionState.Idle; return }
        val st = _session.value
        if (st is SessionState.Idle || st is SessionState.Finished || st is SessionState.Failed) return
        val (kind, detail) = classify(cause)
        _session.value = SessionState.Failed(kind, detail)
    }

    private fun releaseConn(conn: Connection?) {
        current = null
        currentCh = null
        pendingDecision = null
        abortHook = null
        if (conn != null) {
            // небольшая задержка, чтобы последний кадр (DONE) успел уйти
            scope.launch { delay(1500); conn.close() }
        }
    }

    private fun cleanup(conn: Connection?) {
        releaseConn(conn)
        userCancelled = false
        busy.set(false)
    }
}
