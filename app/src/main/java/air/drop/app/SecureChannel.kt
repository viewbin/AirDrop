package air.drop.app

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class Frame(val type: Int, val data: ByteArray)

/**
 * Зашифрованный канал поверх любого потока.
 * Рукопожатие: эфемерный ECDH (P-256) -> HKDF-SHA256 -> два ключа AES-256-GCM (по одному на направление)
 * + 6-значный код сверки (SAS), одинаковый на обоих устройствах. Сверка кода защищает от MITM.
 * Каждый кадр: [int длина][AES-GCM(тип + данные)], nonce = счётчик кадров.
 */
class SecureChannel private constructor(
    private val din: DataInputStream,
    private val dout: DataOutputStream,
    private val sendKey: SecretKeySpec,
    private val recvKey: SecretKeySpec,
    val code: String,
) {
    private var sendCtr = 0L
    private var recvCtr = 0L
    private val sendLock = java.util.concurrent.locks.ReentrantLock()

    fun send(type: Int, data: ByteArray = ByteArray(0), off: Int = 0, len: Int = data.size) {
        sendLock.lock()
        try { writeFrame(type, data, off, len) } finally { sendLock.unlock() }
    }

    /** Сообщает собеседнику об отмене. Не блокируется надолго, даже если отправляющий поток завис на записи. */
    fun cancelBestEffort() {
        try {
            if (sendLock.tryLock(300, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                try { writeFrame(Proto.CANCEL, ByteArray(0), 0, 0) } finally { sendLock.unlock() }
            }
        } catch (_: Exception) { }
    }

    private fun writeFrame(type: Int, data: ByteArray, off: Int, len: Int) {
        val plain = ByteArray(len + 1)
        plain[0] = type.toByte()
        System.arraycopy(data, off, plain, 1, len)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, sendKey, GCMParameterSpec(128, nonce(sendCtr++)))
        val ct = c.doFinal(plain)
        dout.writeInt(ct.size)
        dout.write(ct)
        dout.flush()
    }

    fun receive(): Frame {
        val n = din.readInt()
        if (n < 17 || n > Proto.MAX_FRAME) throw IOException("bad frame")
        val ct = ByteArray(n)
        din.readFully(ct)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, recvKey, GCMParameterSpec(128, nonce(recvCtr++)))
        val plain = try { c.doFinal(ct) } catch (e: GeneralSecurityException) { throw IOException("auth failed") }
        val type = plain[0].toInt() and 0xFF
        if (type == Proto.CANCEL) throw PeerCancelledException()
        return Frame(type, plain.copyOfRange(1, plain.size))
    }

    companion object {
        private val MAGIC = byteArrayOf(0x41, 0x44, 0x52, 0x31) // "ADR1"

        private fun nonce(counter: Long): ByteArray =
            ByteBuffer.allocate(12).putInt(0).putLong(counter).array()

        fun handshake(input: InputStream, output: OutputStream, initiator: Boolean): SecureChannel {
            val din = DataInputStream(BufferedInputStream(input, 64 * 1024))
            val dout = DataOutputStream(BufferedOutputStream(output, 64 * 1024))

            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"))
            val kp = kpg.generateKeyPair()
            val myPub = kp.public.encoded

            dout.write(MAGIC); dout.writeInt(myPub.size); dout.write(myPub); dout.flush()

            val magic = ByteArray(4)
            din.readFully(magic)
            if (!magic.contentEquals(MAGIC)) throw IOException("not an AirDrop peer")
            val n = din.readInt()
            if (n !in 32..200) throw IOException("bad key")
            val peerPub = ByteArray(n)
            din.readFully(peerPub)

            val peerKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(peerPub))
            val ka = KeyAgreement.getInstance("ECDH")
            ka.init(kp.private)
            ka.doPhase(peerKey, true)
            val secret = ka.generateSecret()

            val (first, second) = if (cmp(myPub, peerPub) <= 0) myPub to peerPub else peerPub to myPub
            val salt = MessageDigest.getInstance("SHA-256").digest(first + second)
            val okm = hkdf(secret, salt, "airdrop-v1".toByteArray(), 68)
            val k1 = SecretKeySpec(okm.copyOfRange(0, 32), "AES")
            val k2 = SecretKeySpec(okm.copyOfRange(32, 64), "AES")
            val sas = (ByteBuffer.wrap(okm, 64, 4).int.toLong() and 0xFFFFFFFFL) % 1_000_000L
            val s = "%06d".format(sas)
            val code = s.substring(0, 3) + " " + s.substring(3)

            return if (initiator) SecureChannel(din, dout, k1, k2, code) else SecureChannel(din, dout, k2, k1, code)
        }

        private fun cmp(a: ByteArray, b: ByteArray): Int {
            for (i in 0 until minOf(a.size, b.size)) {
                val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
                if (d != 0) return d
            }
            return a.size - b.size
        }

        private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
            val m = Mac.getInstance("HmacSHA256")
            m.init(SecretKeySpec(key, "HmacSHA256"))
            return m.doFinal(data)
        }

        private fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int): ByteArray {
            val prk = hmac(salt, ikm)
            val out = ByteArrayOutputStream()
            var t = ByteArray(0)
            var i = 1
            while (out.size() < len) {
                t = hmac(prk, t + info + byteArrayOf(i.toByte()))
                out.write(t)
                i++
            }
            return out.toByteArray().copyOf(len)
        }
    }
}
