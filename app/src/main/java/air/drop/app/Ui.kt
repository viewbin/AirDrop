package air.drop.app

import android.app.Activity
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings as SysSettings
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.text.format.DateFormat
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.util.Date

// ---------------------------------------------------------------- разрешения и иконка

object IconAliases {
    val keys = listOf("blue", "green", "red", "orange", "purple", "dark")
    val colors = mapOf(
        "blue" to 0xFF1565C0, "green" to 0xFF2E7D32, "red" to 0xFFC62828,
        "orange" to 0xFFEF6C00, "purple" to 0xFF6A1B9A, "dark" to 0xFF263238,
    )

    fun label(key: String): Int = when (key) {
        "green" -> R.string.color_green
        "red" -> R.string.color_red
        "orange" -> R.string.color_orange
        "purple" -> R.string.color_purple
        "dark" -> R.string.color_dark
        else -> R.string.color_blue
    }

    fun apply(ctx: Context, key: String) {
        val pm = ctx.packageManager
        fun cn(k: String) = ComponentName(ctx, "air.drop.app.alias.Icon" + k.replaceFirstChar { it.uppercase() })
        // сначала включаем выбранный, потом выключаем остальные — чтобы ярлык не пропадал
        pm.setComponentEnabledSetting(cn(key), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        for (k in keys) if (k != key) {
            pm.setComponentEnabledSetting(cn(k), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        }
    }
}

private fun iconFor(t: DeviceType): ImageVector = when (t) {
    DeviceType.TV -> Icons.Filled.Tv
    DeviceType.TABLET -> Icons.Filled.TabletAndroid
    DeviceType.PHONE -> Icons.Filled.PhoneAndroid
}

// ---------------------------------------------------------------- корень

@Composable
fun AirDropRoot(engine: Engine, settings: Settings) {
    val ctx = LocalContext.current
    val tv = settings.deviceType == DeviceType.TV
    var screen by rememberSaveable { mutableIntStateOf(0) } // 0 главная, 1 настройки, 2 история

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        engine.onPermissionsChanged()
    }
    fun requestPerms() {
        val m = missingPermissions(ctx, settings.searchMode.value)
        if (m.isNotEmpty()) permLauncher.launch(m.toTypedArray())
    }

    LaunchedEffect(Unit) {
        engine.start()
        if (settings.autoStart.value) {
            requestPerms()
            engine.setActive(true)
        }
    }

    BackHandler(enabled = screen != 0) { screen = 0 }

    // На ТВ — поля безопасной области (overscan), на телефонах — системные вырезы и панели.
    val padH = if (tv) 48.dp else 16.dp
    val padV = if (tv) 27.dp else 8.dp

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = padH, vertical = padV)
        ) {
            when (screen) {
                1 -> SettingsScreen(engine, settings) { screen = 0 }
                2 -> HistoryScreen(engine) { screen = 0 }
                else -> HomeScreen(
                    engine, settings,
                    onRequestPerms = { requestPerms() },
                    onSettings = { screen = 1 },
                    onHistory = { screen = 2 },
                    onQuit = {
                        engine.shutdown()
                        ctx.findActivity()?.finishAndRemoveTask()
                        Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 700)
                    },
                )
            }
        }
    }
    SessionDialogs(engine)
}

fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

@Composable
private fun Page(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
            }
            Spacer(Modifier.width(4.dp))
            Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) { content() }
        }
    }
}

// ---------------------------------------------------------------- главный экран

@Composable
private fun HomeScreen(
    engine: Engine,
    settings: Settings,
    onRequestPerms: () -> Unit,
    onSettings: () -> Unit,
    onHistory: () -> Unit,
    onQuit: () -> Unit,
) {
    val ctx = LocalContext.current
    val name by settings.name.collectAsState()
    val visible by settings.visible.collectAsState()
    val peers by engine.peers.collectAsState()
    val staged by engine.staged.collectAsState()
    val active by engine.active.collectAsState()
    val problems by engine.problems.collectAsState()
    val wide = LocalConfiguration.current.screenWidthDp >= 720

    var showName by rememberSaveable { mutableStateOf(false) }
    var showText by rememberSaveable { mutableStateOf(false) }
    var showAddr by rememberSaveable { mutableStateOf(false) }
    var showRelay by rememberSaveable { mutableStateOf(false) }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { engine.addUris(it) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
            engine.addFolder(uri)
        }
    }

    fun noPicker() = Toast.makeText(ctx, R.string.no_picker, Toast.LENGTH_SHORT).show()
    val onFiles = { try { pickFiles.launch(arrayOf("*/*")) } catch (_: ActivityNotFoundException) { noPicker() } }
    val onFolder = { try { pickFolder.launch(null) } catch (_: ActivityNotFoundException) { noPicker() } }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    val liveIds = peers.map { it.id }.toSet()
    val selected = selectedIds.intersect(liveIds) // пропавшие из списка устройства снимаем с выбора
    val onToggle: (Peer) -> Unit = { p -> selectedIds = if (p.id in selected) selected - p.id else selected + p.id }
    val onSelectAll = { selectedIds = if (selected.size == peers.size) emptySet() else liveIds }
    val onSendSelected = {
        if (staged.isEmpty()) Toast.makeText(ctx, R.string.choose_first, Toast.LENGTH_SHORT).show()
        else engine.sendToPeers(peers.filter { it.id in selected })
    }
    val onToggleScan = {
        if (!active) onRequestPerms()
        engine.setActive(!active)
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_antenna_glyph), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = onHistory) { Icon(Icons.Filled.History, contentDescription = stringResource(R.string.history)) }
            IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings)) }
            IconButton(onClick = onQuit) { Icon(Icons.Filled.PowerSettingsNew, contentDescription = stringResource(R.string.quit)) }
        }

        // периодически перепроверяем, что мешает работе (Bluetooth/Wi‑Fi/геолокация/разрешения)
        LaunchedEffect(Unit) {
            while (true) { engine.refreshProblems(); kotlinx.coroutines.delay(1500) }
        }

        val left: @Composable () -> Unit = {
            DeviceCard(name, settings.deviceType, visible, onEdit = { showName = true }, onToggle = { engine.setVisible(it) })
            ScanCard(active, onToggleScan)
            ProblemsCard(problems, onRequestPerms)
            SendSection(staged, onFiles, onFolder, { showText = true }, { engine.clearStaged() })
        }
        val right: @Composable () -> Unit = {
            DevicesSection(active, peers, selected, onToggle, onSelectAll, onSendSelected, onAddress = { showAddr = true }, onInternet = { showRelay = true })
        }

        if (wide) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) { left() }
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) { right() }
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                left(); right()
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    if (showName) NameDialog(name, onSave = { settings.setName(it); engine.onNameChanged(); showName = false }, onDismiss = { showName = false })
    if (showText) TextDialog(onAdd = { engine.addText(it); showText = false }, onDismiss = { showText = false })
    if (showAddr) AddressDialog(engine, onConnect = { engine.connectAddress(it); showAddr = false }, onDismiss = { showAddr = false })
    if (showRelay) RelayDialog(engine, settings, staged.isNotEmpty(), onDismiss = { showRelay = false })
}

@Composable
private fun ScanCard(active: Boolean, onToggle: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (active) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(if (active) R.string.scan_status_on else R.string.scan_status_off),
                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                )
            }
            if (!active) Text(stringResource(R.string.scan_hint_off), style = MaterialTheme.typography.bodySmall)
            if (active) OutlinedButton(onClick = onToggle, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.scan_stop)) }
            else Button(onClick = onToggle, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.scan_start)) }
        }
    }
}

@Composable
private fun problemText(p: Problem): String = when (p.kind) {
    ProblemKind.PERMISSIONS -> stringResource(R.string.p_permissions)
    ProblemKind.NOTIFICATIONS -> stringResource(R.string.p_notifications)
    ProblemKind.BLUETOOTH_OFF -> stringResource(R.string.p_bluetooth)
    ProblemKind.WIFI_OFF -> stringResource(R.string.p_wifi)
    ProblemKind.LOCATION_OFF -> stringResource(R.string.p_location)
    ProblemKind.NO_LAN -> stringResource(R.string.p_no_lan)
    ProblemKind.NO_PLAY -> stringResource(R.string.p_play)
    ProblemKind.NO_BLE -> stringResource(R.string.p_no_ble)
    ProblemKind.NO_P2P -> stringResource(R.string.p_no_p2p)
    ProblemKind.PORT_BUSY -> stringResource(R.string.p_port_busy, p.detail ?: "")
    ProblemKind.NEARBY_ERROR -> stringResource(R.string.p_nearby_error, p.detail ?: "")
}

private fun openSystemSettings(ctx: Context, kind: ProblemKind) {
    val candidates = ArrayList<Intent>()
    when (kind) {
        ProblemKind.BLUETOOTH_OFF -> candidates += Intent(SysSettings.ACTION_BLUETOOTH_SETTINGS)
        ProblemKind.WIFI_OFF -> {
            if (Build.VERSION.SDK_INT >= 29) candidates += Intent(SysSettings.Panel.ACTION_WIFI)
            candidates += Intent(SysSettings.ACTION_WIFI_SETTINGS)
        }
        ProblemKind.NO_LAN -> candidates += Intent(SysSettings.ACTION_WIFI_SETTINGS)
        ProblemKind.LOCATION_OFF -> candidates += Intent(SysSettings.ACTION_LOCATION_SOURCE_SETTINGS)
        else -> candidates += Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))
    }
    candidates += Intent(SysSettings.ACTION_SETTINGS)
    for (i in candidates) {
        try { ctx.startActivity(i); return } catch (_: Exception) { }
    }
}

@Composable
private fun ProblemsCard(problems: List<Problem>, onRequestPerms: () -> Unit) {
    if (problems.isEmpty()) return
    val ctx = LocalContext.current
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.problems_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
            problems.forEach { p ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(problemText(p), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (p.kind) {
                            ProblemKind.PERMISSIONS, ProblemKind.NOTIFICATIONS -> {
                                TextButton(onClick = onRequestPerms) { Text(stringResource(R.string.grant)) }
                                TextButton(onClick = { openSystemSettings(ctx, p.kind) }) { Text(stringResource(R.string.open_app_settings)) }
                            }
                            ProblemKind.BLUETOOTH_OFF, ProblemKind.WIFI_OFF, ProblemKind.LOCATION_OFF, ProblemKind.NO_LAN ->
                                TextButton(onClick = { openSystemSettings(ctx, p.kind) }) { Text(stringResource(R.string.open_settings)) }
                            else -> {}
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun cardColors() = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun DeviceCard(name: String, type: DeviceType, visible: Boolean, onEdit: () -> Unit, onToggle: (Boolean) -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = cardColors()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(iconFor(type), contentDescription = null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.my_device), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(name, style = MaterialTheme.typography.titleLarge) // без ограничения строк — имя не обрезается
                }
                IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.edit)) }
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .tvFocus()
                    .toggleable(value = visible, role = Role.Switch, onValueChange = onToggle)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.visible_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.visible_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = visible, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun PermCard(onGrant: () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.perm_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(stringResource(R.string.perm_desc), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Button(onClick = onGrant) { Text(stringResource(R.string.grant)) }
        }
    }
}

@Composable
private fun SendSection(staged: List<Item>, onFiles: () -> Unit, onFolder: () -> Unit, onText: () -> Unit, onClear: () -> Unit) {
    val ctx = LocalContext.current
    SectionTitle(stringResource(R.string.send_title))
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ActionTile(Icons.Filled.Description, stringResource(R.string.files), onFiles, Modifier.weight(1f).fillMaxHeight())
        ActionTile(Icons.Filled.Folder, stringResource(R.string.folder), onFolder, Modifier.weight(1f).fillMaxHeight())
        ActionTile(Icons.Filled.TextFields, stringResource(R.string.text), onText, Modifier.weight(1f).fillMaxHeight())
    }
    Card(Modifier.fillMaxWidth(), colors = cardColors()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (staged.isEmpty()) {
                Text(stringResource(R.string.nothing_selected), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val bytes = staged.filterIsInstance<FileItem>().sumOf { it.size }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.selected_fmt, staged.size, Formatter.formatShortFileSize(ctx, bytes)),
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onClear) { Text(stringResource(R.string.clear)) }
                }
                staged.take(4).forEach {
                    val label = when (it) {
                        is FileItem -> it.relPath
                        is TextItem -> it.text.trim().take(80).replace('\n', ' ') + if (it.text.trim().length > 80) "…" else ""
                    }
                    Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (staged.size > 4) Text(stringResource(R.string.more_fmt, staged.size - 4), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ActionTile(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier) {
    Card(onClick = onClick, modifier = modifier.tvFocus(), colors = cardColors()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun DevicesSection(
    active: Boolean, peers: List<Peer>, selected: Set<String>, onToggle: (Peer) -> Unit,
    onSelectAll: () -> Unit, onSendSelected: () -> Unit, onAddress: () -> Unit, onInternet: () -> Unit,
) {
    SectionTitle(stringResource(R.string.nearby_title))
    if (!active) {
        Card(Modifier.fillMaxWidth(), colors = cardColors()) {
            Text(stringResource(R.string.scan_hint_off), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
        }
    } else if (peers.isEmpty()) {
        Card(Modifier.fillMaxWidth(), colors = cardColors()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.searching), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.searching_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    } else {
        peers.forEach { p -> PeerCard(p, p.id in selected) { onToggle(p) } }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (peers.size > 1) {
                TextButton(onClick = onSelectAll) {
                    Text(stringResource(if (selected.size == peers.size) R.string.select_none else R.string.select_all))
                }
            }
            Button(onClick = onSendSelected, enabled = selected.isNotEmpty(), modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.send_selected, selected.size))
            }
        }
    }
    OutlinedButton(onClick = onInternet, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.internet_transfer)) }
    OutlinedButton(onClick = onAddress, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.connect_address)) }
}

@Composable
private fun PeerCard(p: Peer, selected: Boolean, onClick: () -> Unit) {
    val via = when {
        p.lanHost != null && p.endpointId != null -> R.string.via_both
        p.lanHost != null -> R.string.via_lan
        else -> R.string.via_nearby
    }
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().tvFocus(), colors = cardColors()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(iconFor(p.type), contentDescription = null, modifier = Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (p.lanHost != null) Icons.Filled.Wifi else Icons.Filled.WifiTethering, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(via), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.width(8.dp))
            Checkbox(checked = selected, onCheckedChange = null)
        }
    }
}

// ---------------------------------------------------------------- диалоги ввода

@Composable
private fun NameDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var v by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.device_name)) },
        text = {
            OutlinedTextField(
                value = v,
                onValueChange = { v = it.filter { c -> c != '\n' }.take(Settings.MAX_NAME) },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.device_name_hint)) },
                supportingText = { Text("${v.length}/${Settings.MAX_NAME}") },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(v) }, enabled = v.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun TextDialog(onAdd: (String) -> Unit, onDismiss: () -> Unit) {
    var v by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.text)) },
        text = {
            OutlinedTextField(
                value = v, onValueChange = { v = it }, minLines = 3, maxLines = 8,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onAdd(v) }, enabled = v.isNotBlank()) { Text(stringResource(R.string.add)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun AddressDialog(engine: Engine, onConnect: (String) -> Unit, onDismiss: () -> Unit) {
    var v by rememberSaveable { mutableStateOf("") }
    val mine = remember { engine.lanAddresses() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.address_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = v, onValueChange = { v = it.trim() }, singleLine = true,
                    placeholder = { Text(stringResource(R.string.address_hint)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.address_help, engine.settings.listenPort.value), style = MaterialTheme.typography.bodySmall)
                if (mine.isNotEmpty()) {
                    SelectionContainer {
                        Text(stringResource(R.string.my_addresses, mine.joinToString(", ")), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConnect(v) }, enabled = v.isNotBlank()) { Text(stringResource(R.string.connect)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun RelayDialog(engine: Engine, settings: Settings, hasStaged: Boolean, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val server by settings.relayHost.collectAsState()
    var code by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.relay_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (server.isBlank()) Text(stringResource(R.string.relay_no_server), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.relay_desc), style = MaterialTheme.typography.bodySmall)
                Button(
                    onClick = { engine.startRelayReceive(); onDismiss() },
                    enabled = server.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.relay_receive)) }
                HorizontalDivider()
                OutlinedTextField(
                    value = code, onValueChange = { code = RelayLink.normalize(it) }, singleLine = true,
                    label = { Text(stringResource(R.string.relay_code_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        if (!hasStaged) Toast.makeText(ctx, R.string.choose_first, Toast.LENGTH_SHORT).show()
                        else { engine.startRelaySend(code); onDismiss() }
                    },
                    enabled = server.isNotBlank() && code.length == 8, modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.relay_send)) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// ---------------------------------------------------------------- диалоги сессии

@Composable
private fun SessionDialog(
    title: String,
    queueLabel: String? = null,
    confirmText: String? = null,
    onConfirm: () -> Unit = {},
    dismissText: String? = null,
    onDismissClick: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (queueLabel != null) Text(queueLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                content()
            }
        },
        confirmButton = { if (confirmText != null) TextButton(onClick = onConfirm) { Text(confirmText) } },
        dismissButton = { if (dismissText != null) TextButton(onClick = onDismissClick) { Text(dismissText) } },
    )
}

@Composable
private fun CodeBox(code: String) {
    Text(
        code,
        modifier = Modifier.fillMaxWidth(),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.displaySmall,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        letterSpacing = 2.sp,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun SessionDialogs(engine: Engine) {
    val st by engine.session.collectAsState()
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val q by engine.queue.collectAsState()
    val ql = q?.let { stringResource(R.string.queue_label, it.first, it.second) }

    when (val s = st) {
        SessionState.Idle -> {}
        is SessionState.Connecting -> SessionDialog(
            queueLabel = ql,
            title = stringResource(R.string.connecting_fmt, s.peer),
            dismissText = stringResource(R.string.cancel), onDismissClick = engine::cancel,
        ) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            if (s.p2p) Text(stringResource(R.string.p2p_connecting_hint), style = MaterialTheme.typography.bodySmall)
        }

        is SessionState.Verify -> SessionDialog(
            queueLabel = ql,
            title = stringResource(R.string.verify_title),
            confirmText = stringResource(R.string.verify_confirm), onConfirm = { engine.decide(true) },
            dismissText = stringResource(R.string.cancel), onDismissClick = { engine.decide(false) },
        ) {
            Text(s.peer, style = MaterialTheme.typography.titleMedium)
            CodeBox(s.code)
            Text(stringResource(R.string.verify_desc), style = MaterialTheme.typography.bodyMedium)
        }

        is SessionState.VerifyWait -> SessionDialog(
            queueLabel = ql,
            title = stringResource(R.string.verify_title),
            dismissText = stringResource(R.string.cancel), onDismissClick = engine::cancel,
        ) {
            Text(s.peer, style = MaterialTheme.typography.titleMedium)
            CodeBox(s.code)
            Text(stringResource(R.string.verify_wait_desc), style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }

        is SessionState.RelayWaiting -> SessionDialog(
            queueLabel = ql,
            title = stringResource(R.string.relay_waiting_title),
            dismissText = stringResource(R.string.cancel), onDismissClick = engine::cancel,
        ) {
            CodeBox(s.code)
            Text(stringResource(R.string.relay_waiting_desc), style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }

        is SessionState.WaitingAccept -> SessionDialog(
            queueLabel = ql,
            title = stringResource(R.string.waiting_fmt, s.peer),
            dismissText = stringResource(R.string.cancel), onDismissClick = engine::cancel,
        ) { LinearProgressIndicator(Modifier.fillMaxWidth()) }

        is SessionState.Offer -> SessionDialog(
            queueLabel = ql,
            title = stringResource(R.string.offer_title),
            confirmText = stringResource(R.string.accept), onConfirm = { engine.decide(true) },
            dismissText = stringResource(R.string.decline), onDismissClick = { engine.decide(false) },
        ) {
            Text(stringResource(R.string.offer_from, s.peer), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.offer_summary, s.files, s.texts, Formatter.formatShortFileSize(ctx, s.bytes)), style = MaterialTheme.typography.bodyMedium)
            CodeBox(s.code)
            Text(stringResource(R.string.offer_code_hint), style = MaterialTheme.typography.bodySmall)
        }

        is SessionState.Progress -> SessionDialog(
            queueLabel = ql,
            title = stringResource(if (s.sending) R.string.sending else R.string.receiving),
            dismissText = stringResource(R.string.cancel), onDismissClick = engine::cancel,
        ) {
            Text(s.peer, style = MaterialTheme.typography.titleMedium)
            if (s.current.isNotEmpty()) Text(s.current, style = MaterialTheme.typography.bodyMedium)
            val frac = if (s.total > 0) (s.done.toFloat() / s.total).coerceIn(0f, 1f) else 0f
            LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
            Text(
                Formatter.formatShortFileSize(ctx, s.done) + " / " + Formatter.formatShortFileSize(ctx, s.total) +
                    " · " + stringResource(R.string.speed_fmt, Formatter.formatShortFileSize(ctx, s.speed)),
                style = MaterialTheme.typography.bodySmall,
            )
        }

        is SessionState.Finished -> SessionDialog(
            queueLabel = ql,
            title = stringResource(if (s.sending) R.string.done_sent else R.string.done_recv, s.peer),
            confirmText = stringResource(R.string.ok), onConfirm = engine::dismiss,
        ) {
            if (s.files > 0) {
                Text(stringResource(R.string.done_detail, s.files, Formatter.formatShortFileSize(ctx, s.bytes)), style = MaterialTheme.typography.bodyLarge)
                if (!s.sending) Text(stringResource(R.string.saved_to), style = MaterialTheme.typography.bodySmall)
            }
            s.texts.forEach { t ->
                Card(Modifier.fillMaxWidth(), colors = cardColors()) {
                    Column(Modifier.padding(12.dp)) {
                        SelectionContainer { Text(t, style = MaterialTheme.typography.bodyMedium) }
                        TextButton(onClick = { clipboard.setText(AnnotatedString(t)) }) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.copy))
                        }
                    }
                }
            }
        }

        is SessionState.QueueDone -> SessionDialog(
            title = stringResource(R.string.queue_done_title),
            confirmText = stringResource(R.string.ok), onConfirm = engine::dismiss,
        ) {
            Text(stringResource(R.string.queue_summary, s.results.count { it.ok }, s.results.size), style = MaterialTheme.typography.bodyLarge)
            s.results.forEach { r ->
                Column {
                    Text((if (r.ok) "✓ " else "✗ ") + r.peer, style = MaterialTheme.typography.titleSmall)
                    if (!r.ok) {
                        Text(
                            when (r.kind) {
                                FailKind.REJECTED -> stringResource(R.string.err_rejected)
                                FailKind.LOST -> stringResource(R.string.err_lost)
                                FailKind.PEER_CANCELLED -> stringResource(R.string.err_cancelled_remote)
                                FailKind.SKIPPED -> stringResource(R.string.err_skipped)
                                else -> stringResource(R.string.err_generic, r.detail ?: "")
                            },
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        is SessionState.Failed -> SessionDialog(
            queueLabel = ql,
            title = stringResource(R.string.err_title),
            confirmText = stringResource(R.string.ok), onConfirm = engine::dismiss,
        ) {
            Text(
                when (s.kind) {
                    FailKind.REJECTED -> stringResource(R.string.err_rejected)
                    FailKind.LOST -> stringResource(R.string.err_lost)
                    FailKind.PEER_CANCELLED -> stringResource(R.string.err_cancelled_remote)
                    FailKind.SKIPPED -> stringResource(R.string.err_skipped)
                    FailKind.ERROR -> stringResource(R.string.err_generic, s.detail ?: "")
                },
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

// ---------------------------------------------------------------- история

@Composable
private fun HistoryScreen(engine: Engine, onBack: () -> Unit) {
    val items by engine.history.collectAsState()
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    Page(stringResource(R.string.history), onBack) {
        if (items.isEmpty()) {
            Text(stringResource(R.string.history_empty), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items.forEach { e ->
            val open: (() -> Unit)? = e.uri?.let { uri ->
                {
                    try {
                        ctx.startActivity(
                            Intent(Intent.ACTION_VIEW).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    } catch (_: Exception) { }
                }
            }
            Card(
                onClick = { open?.invoke() },
                enabled = open != null,
                modifier = Modifier.fillMaxWidth().tvFocus(),
                colors = cardColors(),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
                    Icon(if (e.incoming) Icons.Filled.Download else Icons.Filled.Upload, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(e.title, style = MaterialTheme.typography.titleMedium)
                        if (e.text != null) SelectionContainer { Text(e.text, style = MaterialTheme.typography.bodyMedium) }
                        else Text(e.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(DateFormat.getTimeFormat(ctx).format(Date(e.time)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (e.text != null) {
                        IconButton(onClick = { clipboard.setText(AnnotatedString(e.text)) }) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.copy))
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- настройки

private val ACCENT_PRESETS = listOf(
    0xFF1E88E5, 0xFF00897B, 0xFF43A047, 0xFFF9A825, 0xFFEF6C00, 0xFFE53935,
    0xFFD81B60, 0xFF8E24AA, 0xFF5E35B1, 0xFF3949AB, 0xFF546E7A, 0xFF6D4C41,
).map { it.toInt() }

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = cardColors()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun Swatch(color: Color, selected: Boolean, label: String, glyph: Boolean = false, onClick: () -> Unit) {
    // внешний бокс оставляет место под кольцо фокуса, чтобы оно не перекрывало рамку выбора
    Box(Modifier.size(56.dp).tvFocus(CircleShape).padding(4.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(color)
                .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline, CircleShape)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            if (glyph) {
                Icon(painterResource(R.drawable.ic_antenna_glyph), contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
            } else if (selected) {
                val on = if (color.luminance() > 0.5f) Color.Black else Color.White
                Icon(Icons.Filled.Check, contentDescription = null, tint = on)
            }
        }
    }
}

@Composable
private fun ToggleRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().tvFocus()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun RadioRow(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().tvFocus()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsScreen(engine: Engine, settings: Settings, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val name by settings.name.collectAsState()
    val mode by settings.themeMode.collectAsState()
    val accent by settings.accent.collectAsState()
    val icon by settings.iconColor.collectAsState()
    val listenPort by settings.listenPort.collectAsState()
    val autoStart by settings.autoStart.collectAsState()
    val searchMode by settings.searchMode.collectAsState()
    val autoAccept by settings.autoAccept.collectAsState()
    val relay by settings.relayHost.collectAsState()
    var editName by rememberSaveable { mutableStateOf(false) }
    var warnAuto by rememberSaveable { mutableStateOf(false) }

    Page(stringResource(R.string.settings), onBack) {
        SettingsCard(stringResource(R.string.device_name)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = { editName = true }) { Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.edit)) }
            }
        }

        SettingsCard(stringResource(R.string.search_section)) {
            ToggleRow(stringResource(R.string.auto_start_title), stringResource(R.string.auto_start_desc), autoStart) { settings.setAutoStart(it) }
            HorizontalDivider()
            Text(stringResource(R.string.search_mode), style = MaterialTheme.typography.labelLarge)
            listOf(
                SearchMode.ALL to R.string.mode_all,
                SearchMode.NETWORK to R.string.mode_network,
                SearchMode.NEARBY to R.string.mode_nearby,
            ).forEach { (v, label) ->
                RadioRow(searchMode == v, stringResource(label)) { settings.setSearchMode(v); engine.onModeChanged() }
            }
        }

        SettingsCard(stringResource(R.string.port_title)) {
            var portText by remember(listenPort) { mutableStateOf(listenPort.toString()) }
            val portValue = portText.toIntOrNull()
            val valid = portValue != null && portValue in Settings.MIN_PORT..Settings.MAX_PORT
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter { c -> c.isDigit() }.take(5) },
                    singleLine = true,
                    isError = !valid,
                    label = { Text(stringResource(R.string.port_hint)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { settings.setListenPort(portValue ?: Settings.DEFAULT_PORT); engine.onPortChanged() },
                    enabled = valid && portValue != listenPort,
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text(stringResource(R.string.apply)) }
            }
            Text(stringResource(R.string.port_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SettingsCard(stringResource(R.string.receive_section)) {
            ToggleRow(stringResource(R.string.auto_accept_title), stringResource(R.string.auto_accept_desc), autoAccept) {
                if (it) warnAuto = true else settings.setAutoAccept(false)
            }
        }

        SettingsCard(stringResource(R.string.relay_server)) {
            OutlinedTextField(
                value = relay, onValueChange = { settings.setRelayHost(it) }, singleLine = true,
                placeholder = { Text(stringResource(R.string.relay_server_hint)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(stringResource(R.string.relay_server_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SettingsCard(stringResource(R.string.theme)) {
            listOf(0 to R.string.theme_system, 1 to R.string.theme_light, 2 to R.string.theme_dark).forEach { (v, label) ->
                RadioRow(mode == v, stringResource(label)) { settings.setThemeMode(v) }
            }
        }

        SettingsCard(stringResource(R.string.accent)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ACCENT_PRESETS.forEach { c ->
                    Swatch(Color(c), accent == c, "#%06X".format(c and 0xFFFFFF)) { settings.setAccent(c) }
                }
            }
            HorizontalDivider()
            Text(stringResource(R.string.custom_color) + "  #%06X".format(accent and 0xFFFFFF), style = MaterialTheme.typography.labelLarge)
            val c = Color(accent)
            listOf("R" to c.red, "G" to c.green, "B" to c.blue).forEachIndexed { idx, (label, value) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, modifier = Modifier.width(24.dp), style = MaterialTheme.typography.labelLarge)
                    Slider(
                        value = value * 255f, valueRange = 0f..255f, modifier = Modifier.weight(1f),
                        onValueChange = { nv ->
                            val f = nv / 255f
                            val n = when (idx) { 0 -> Color(f, c.green, c.blue); 1 -> Color(c.red, f, c.blue); else -> Color(c.red, c.green, f) }
                            settings.setAccent(n.toArgb())
                        },
                    )
                }
            }
        }

        SettingsCard(stringResource(R.string.icon_color)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                IconAliases.keys.forEach { key ->
                    Column(Modifier.width(80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        val label = stringResource(IconAliases.label(key))
                        Swatch(Color(IconAliases.colors.getValue(key)), icon == key, label, glyph = true) {
                            if (icon != key) { settings.setIconColor(key); IconAliases.apply(ctx, key) }
                        }
                        Text(label, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                    }
                }
            }
            Text(stringResource(R.string.icon_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SettingsCard(stringResource(R.string.compat_title)) {
            Text("Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}", style = MaterialTheme.typography.bodyMedium)
            deviceCaps(ctx).forEach { cap ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when (cap.ok) {
                        true -> Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        false -> Icon(Icons.Filled.Close, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        null -> Icon(Icons.Filled.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(cap.labelRes), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text(stringResource(R.string.compat_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SettingsCard(stringResource(R.string.diag_title)) {
            val diag by Diag.lines.collectAsState()
            val clipboard = LocalClipboardManager.current
            Text(stringResource(R.string.diag_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                if (diag.isEmpty()) stringResource(R.string.diag_empty) else diag.takeLast(40).joinToString("\n"),
                style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { clipboard.setText(AnnotatedString(diag.joinToString("\n"))) }, enabled = diag.isNotEmpty()) {
                    Text(stringResource(R.string.copy))
                }
                TextButton(onClick = { Diag.clear() }, enabled = diag.isNotEmpty()) { Text(stringResource(R.string.clear)) }
            }
        }

        SettingsCard(stringResource(R.string.about)) {
            Text(stringResource(R.string.about_text, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.security_info), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (editName) NameDialog(name, onSave = { settings.setName(it); engine.onNameChanged(); editName = false }, onDismiss = { editName = false })
    if (warnAuto) AlertDialog(
        onDismissRequest = { warnAuto = false },
        title = { Text(stringResource(R.string.auto_accept_warn_title)) },
        text = { Text(stringResource(R.string.auto_accept_warn)) },
        confirmButton = { TextButton(onClick = { settings.setAutoAccept(true); warnAuto = false }) { Text(stringResource(R.string.enable)) } },
        dismissButton = { TextButton(onClick = { warnAuto = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
