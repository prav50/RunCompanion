package app.runcompanion.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.runcompanion.service.HrLink
import app.runcompanion.service.HrScanner
import app.runcompanion.service.HrSensor
import app.runcompanion.service.HrState

/** Colour for a heart-rate zone (1 easy … 5 max), matching the usual watch colours. */
fun zoneColor(zone: Int?): Color = when (zone) {
    1 -> Color(0xFF9E9E9E)
    2 -> Color(0xFF42A5F5)
    3 -> Color(0xFF66BB6A)
    4 -> Color(0xFFFFA726)
    5 -> Color(0xFFEF5350)
    else -> C.Dim
}

/** Keep the strap connected while this screen is showing, so live heart rate appears. */
@Composable
fun KeepStrapConnected(user: String) {
    val context = LocalContext.current
    DisposableEffect(user) {
        val sensor = HrSensor.get(context)
        sensor.acquire(user)
        onDispose { sensor.release(user) }
    }
}

/** One line of strap status, e.g. "♥ 72 bpm · Polar H10 · battery 80%". */
fun strapStatusText(st: HrState): String = when (st.link) {
    HrLink.NOT_SET_UP -> "No heart-rate strap set up"
    HrLink.NO_PERMISSION -> "Allow Nearby devices for the strap (Settings → Heart rate)"
    HrLink.BLUETOOTH_OFF -> "Bluetooth is off: turn it on for heart rate"
    HrLink.CONNECTING -> "Looking for ${st.name ?: "the strap"}… wear it with the electrodes wet"
    HrLink.CONNECTED -> listOfNotNull(
        st.bpm?.let { "♥ $it bpm" } ?: "♥ waiting for a reading",
        st.name,
        st.battery?.let { "battery $it%" },
    ).joinToString(" · ")
}

private val BT_PERMISSIONS = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

/** Phase 2: find and choose the chest strap. */
@Composable
fun HrStrapScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val s by vm.settings.state.collectAsState()
    val sensor = remember { HrSensor.get(context) }
    val live by sensor.state.collectAsState()
    val scanner = remember { HrScanner(context) }
    val found = remember { mutableStateListOf<HrScanner.Found>() }
    var scanning by remember { mutableStateOf(false) }
    var granted by remember {
        mutableStateOf(BT_PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED })
    }

    KeepStrapConnected("strap-screen")

    fun startScan() {
        found.clear()
        scanning = scanner.start { f ->
            val i = found.indexOfFirst { it.address == f.address }
            if (i >= 0) { found[i] = f } else { found.add(f) }
        }
        if (!scanning) vm.toast(if (scanner.bluetoothOn) "Couldn't start scanning" else "Turn Bluetooth on first")
    }

    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        granted = result.values.all { it }
        if (granted) { sensor.restart(); startScan() }
    }

    LaunchedEffect(Unit) {
        if (granted) startScan() else askPermission.launch(BT_PERMISSIONS)
    }
    // Scan for up to 30 seconds at a time, to save battery.
    LaunchedEffect(scanning) {
        if (scanning) { kotlinx.coroutines.delay(30_000); scanner.stop(); scanning = false }
    }
    DisposableEffect(Unit) { onDispose { scanner.stop() } }

    ScreenScaffold("Heart-rate strap", onBack = { vm.back() }) {
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Panel {
                    Text("Current strap", color = C.Dim, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(s.hrName ?: "None", color = C.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    if (s.hrAddress != null) {
                        Text(strapStatusText(live), color = if (live.bpm != null) zoneColor(s.hrZones()?.zoneOf(live.bpm!!)) else C.Dim, fontSize = 18.sp)
                        TextButton(onClick = {
                            vm.settings.update { it.copy(hrAddress = null, hrName = null) }
                            sensor.restart()
                        }) { Text("Forget this strap", color = C.Danger) }
                    }
                }
            }
            if (!granted) item {
                Notice("The app needs the Nearby devices permission to find and connect to the strap.", action = "Allow") {
                    askPermission.launch(BT_PERMISSIONS)
                }
                TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}")))
                }) { Text("Open app settings") }
            } else item {
                SectionTitle(if (scanning) "Searching for straps…" else "Straps found")
                Text(
                    "Put the strap on (wet the electrodes) so it wakes up. It doesn't need pairing in the phone's Bluetooth settings.",
                    color = C.Dim, fontSize = 14.sp,
                )
            }
            items(found, key = { it.address }) { f ->
                Panel(Modifier.clickable {
                    vm.settings.update { it.copy(hrAddress = f.address, hrName = f.name) }
                    scanner.stop(); scanning = false
                    sensor.restart()
                    vm.toast("${f.name} chosen")
                }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.name, color = C.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Text(if (f.address == s.hrAddress) "In use" else "Tap to use this strap", color = C.Dim, fontSize = 14.sp)
                        }
                        Text(signal(f.rssi), color = C.Dim, fontSize = 14.sp)
                    }
                }
            }
            if (granted) item {
                BigButton(
                    if (scanning) "Searching…" else "Search again", { if (!scanning) startScan() }, Modifier.fillMaxWidth(),
                    color = C.PanelHi, textColor = C.Text, enabled = !scanning,
                )
            }
        }
    }
}

private fun signal(rssi: Int) = when {
    rssi >= -60 -> "strong signal"
    rssi >= -80 -> "good signal"
    else -> "weak signal"
}
