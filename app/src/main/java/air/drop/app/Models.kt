package air.drop.app

import android.net.Uri
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

enum class DeviceType(val code: String) {
    PHONE("p"), TABLET("b"), TV("t");

    companion object {
        fun from(code: String?): DeviceType = entries.firstOrNull { it.code == code } ?: PHONE
    }
}

data class Peer(
    val id: String,
    val name: String,
    val type: DeviceType,
    val lanHost: String? = null,
    val lanPort: Int = 0,
    val endpointId: String? = null,
    val lastSeen: Long = 0L,
)

sealed interface Item
data class FileItem(val uri: Uri, val relPath: String, val size: Long) : Item
data class TextItem(val text: String) : Item

enum class FailKind { REJECTED, LOST, PEER_CANCELLED, SKIPPED, ERROR }

sealed interface SessionState {
    data object Idle : SessionState
    data class Connecting(val peer: String, val p2p: Boolean = false) : SessionState
    data class Verify(val peer: String, val code: String) : SessionState
    data class VerifyWait(val peer: String, val code: String) : SessionState
    data class RelayWaiting(val code: String) : SessionState
    data class WaitingAccept(val peer: String) : SessionState
    data class Offer(val peer: String, val code: String, val files: Int, val texts: Int, val bytes: Long) : SessionState
    data class Progress(
        val peer: String, val sending: Boolean, val current: String,
        val done: Long, val total: Long, val speed: Long,
    ) : SessionState
    data class Finished(
        val peer: String, val sending: Boolean, val files: Int, val bytes: Long, val texts: List<String>,
    ) : SessionState
    data class Failed(val kind: FailKind, val detail: String?) : SessionState
    data class QueueDone(val results: List<QueueResult>) : SessionState
}

data class HistoryEntry(
    val incoming: Boolean,
    val title: String,
    val subtitle: String,
    val uri: Uri?,
    val text: String?,
    val time: Long,
)

/** Двунаправленный байтовый канал (TCP-сокет или Nearby-стрим). */
class Connection(
    val input: InputStream,
    val output: OutputStream,
    private val closer: () -> Unit,
    val initiator: Boolean,
) {
    fun close() {
        try { closer() } catch (_: Throwable) { }
    }
}

object Proto {
    const val HELLO = 1
    const val OFFER = 2
    const val ACCEPT = 3
    const val REJECT = 4
    const val DATA = 5
    const val DONE = 6
    const val CANCEL = 7
    const val CHUNK = 60 * 1024
    const val MAX_FRAME = 16 * 1024 * 1024 + 1024
}

class RejectedException : IOException("rejected")
class PeerCancelledException : IOException("peer cancelled")
class SkippedException : IOException("skipped")

data class QueueResult(val peer: String, val ok: Boolean, val kind: FailKind?, val detail: String?)
