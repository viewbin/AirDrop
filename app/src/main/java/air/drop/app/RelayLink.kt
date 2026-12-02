package air.drop.app

import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

/**
 * Передача между разными сетями и странами (в т.ч. по мобильному интернету).
 * Оба устройства САМИ подключаются к вашему серверу-ретранслятору (relay/relay.py) и он пересылает байты.
 * Ретранслятор видит только шифртекст: ключи согласуются между устройствами (SecureChannel), а код сверки
 * (SAS) показывается на обоих экранах, поэтому подменить трафик незаметно он не может.
 */
object RelayLink {
    const val DEFAULT_PORT = 47480
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    fun newCode(): String {
        val r = SecureRandom()
        return buildString { repeat(8) { append(ALPHABET[r.nextInt(ALPHABET.length)]) } }
    }

    fun normalize(s: String): String = s.uppercase().filter { it in ALPHABET }.take(8)

    /** create=true — получатель (создаёт комнату и ждёт), create=false — отправитель (входит по коду). */
    fun open(hostPort: String, code: String, create: Boolean, onSocket: (Socket) -> Unit): Connection {
        val t = hostPort.trim()
        val idx = t.lastIndexOf(':')
        val port = if (idx > 0) t.substring(idx + 1).toIntOrNull() else null
        val host = if (port != null) t.substring(0, idx) else t
        val s = Socket()
        onSocket(s)
        s.connect(InetSocketAddress(host, port ?: DEFAULT_PORT), 10_000)
        s.tcpNoDelay = true
        s.soTimeout = 11 * 60_000 // получатель ждёт отправителя до 10 минут
        val inp = s.getInputStream()
        val out = s.getOutputStream()
        out.write("ADRELAY1 ${if (create) "C" else "J"} $code\n".toByteArray())
        out.flush()
        val first = readLine(inp)
        if (create) {
            if (first != "WAIT") throw IOException("relay: " + first.removePrefix("ERR "))
            val second = readLine(inp)
            if (second != "READY") throw IOException("relay: " + second.removePrefix("ERR "))
        } else if (first != "READY") {
            throw IOException("relay: " + first.removePrefix("ERR "))
        }
        s.soTimeout = 150_000
        return Connection(inp, out, { s.close() }, initiator = !create)
    }

    private fun readLine(inp: InputStream): String {
        val sb = StringBuilder()
        while (sb.length < 64) {
            val b = inp.read()
            if (b < 0) throw IOException("relay closed the connection")
            if (b == '\n'.code) return sb.toString().trim()
            sb.append(b.toChar())
        }
        throw IOException("relay: bad reply")
    }
}
