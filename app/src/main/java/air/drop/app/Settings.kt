package air.drop.app

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

object SearchMode {
    const val ALL = 0
    const val NETWORK = 1
    const val NEARBY = 2
}

class Settings(ctx: Context) {
    private val sp = ctx.getSharedPreferences("airdrop", Context.MODE_PRIVATE)

    val deviceId: String = sp.getString("id", null)
        ?: UUID.randomUUID().toString().replace("-", "").take(16).also { sp.edit().putString("id", it).apply() }

    val deviceType: DeviceType = detectType(ctx)

    private val _name = MutableStateFlow(sp.getString("name", null) ?: clean(Build.MODEL ?: "Android").ifEmpty { "Android" })
    val name: StateFlow<String> = _name.asStateFlow()

    private val _themeMode = MutableStateFlow(sp.getInt("theme", 0)) // 0 система, 1 светлая, 2 тёмная
    val themeMode: StateFlow<Int> = _themeMode.asStateFlow()

    private val _accent = MutableStateFlow(sp.getInt("accent", 0xFF1E88E5.toInt()))
    val accent: StateFlow<Int> = _accent.asStateFlow()

    private val _iconColor = MutableStateFlow(sp.getString("icon", "blue") ?: "blue")
    val iconColor: StateFlow<String> = _iconColor.asStateFlow()

    private val _visible = MutableStateFlow(sp.getBoolean("visible", true))
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    private val _listenPort = MutableStateFlow(sp.getInt("port", DEFAULT_PORT).coerceIn(MIN_PORT, MAX_PORT))
    val listenPort: StateFlow<Int> = _listenPort.asStateFlow()

    private val _autoStart = MutableStateFlow(sp.getBoolean("autostart", false))
    val autoStart: StateFlow<Boolean> = _autoStart.asStateFlow()

    private val _searchMode = MutableStateFlow(sp.getInt("mode", SearchMode.ALL))
    val searchMode: StateFlow<Int> = _searchMode.asStateFlow()

    private val _autoAccept = MutableStateFlow(sp.getBoolean("autoaccept", false))
    val autoAccept: StateFlow<Boolean> = _autoAccept.asStateFlow()

    private val _relayHost = MutableStateFlow(sp.getString("relay", "") ?: "")
    val relayHost: StateFlow<String> = _relayHost.asStateFlow()

    fun setName(v: String) {
        val n = clean(v)
        if (n.isEmpty()) return
        sp.edit().putString("name", n).apply(); _name.value = n
    }
    fun setThemeMode(v: Int) { sp.edit().putInt("theme", v).apply(); _themeMode.value = v }
    fun setAccent(v: Int) { sp.edit().putInt("accent", v).apply(); _accent.value = v }
    fun setIconColor(v: String) { sp.edit().putString("icon", v).apply(); _iconColor.value = v }
    fun setVisible(v: Boolean) { sp.edit().putBoolean("visible", v).apply(); _visible.value = v }
    fun setListenPort(v: Int) {
        val p = v.coerceIn(MIN_PORT, MAX_PORT)
        sp.edit().putInt("port", p).apply(); _listenPort.value = p
    }
    fun setAutoStart(v: Boolean) { sp.edit().putBoolean("autostart", v).apply(); _autoStart.value = v }
    fun setSearchMode(v: Int) { sp.edit().putInt("mode", v).apply(); _searchMode.value = v }
    fun setAutoAccept(v: Boolean) { sp.edit().putBoolean("autoaccept", v).apply(); _autoAccept.value = v }
    fun setRelayHost(v: String) {
        val t = v.trim().take(120)
        sp.edit().putString("relay", t).apply(); _relayHost.value = t
    }

    companion object {
        const val MAX_NAME = 32
        const val DEFAULT_PORT = 47475
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535
        fun clean(v: String): String = v.filter { !it.isISOControl() }.trim().take(MAX_NAME)

        private fun detectType(ctx: Context): DeviceType {
            val ui = ctx.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
            val tv = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
                ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
            return when {
                tv -> DeviceType.TV
                ctx.resources.configuration.smallestScreenWidthDp >= 600 -> DeviceType.TABLET
                else -> DeviceType.PHONE
            }
        }
    }
}
