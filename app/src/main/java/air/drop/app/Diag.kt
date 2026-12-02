package air.drop.app

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Журнал событий Wi-Fi Direct (Настройки → Журнал). Помогает понять, на каком шаге соединение ломается. */
object Diag {
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun log(msg: String) {
        val line = "${fmt.format(Date())} $msg"
        Log.d("AirDrop", line)
        _lines.value = (_lines.value + line).takeLast(150)
    }

    @Synchronized
    fun clear() { _lines.value = emptyList() }
}
