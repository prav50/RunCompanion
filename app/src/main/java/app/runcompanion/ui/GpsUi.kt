package app.runcompanion.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.runcompanion.service.GpsLink
import app.runcompanion.service.GpsSensor
import app.runcompanion.service.GpsState
import kotlin.math.cos

/** Keep GPS on while this screen is showing, so there's a fix by the time you press Start. */
@Composable
fun KeepGpsOn(user: String) {
    val context = LocalContext.current
    DisposableEffect(user) {
        val sensor = GpsSensor.get(context)
        sensor.acquire(user)
        onDispose { sensor.release(user) }
    }
}

/** One line of GPS status, e.g. "GPS ready (±4 m)". */
fun gpsStatusText(st: GpsState): String = when (st.link) {
    GpsLink.NO_PERMISSION -> "Allow location for GPS"
    GpsLink.LOCATION_OFF -> "Location is off: turn it on for GPS"
    GpsLink.SEARCHING -> "Looking for GPS… best outside with a clear view of the sky"
    GpsLink.WEAK -> "GPS signal weak (±${st.accuracyM?.toInt() ?: "?"} m): give it a moment"
    GpsLink.GOOD -> "GPS ready (±${st.accuracyM?.toInt() ?: "?"} m)"
}

fun gpsColor(link: GpsLink?): Color = when (link) {
    GpsLink.GOOD -> C.Run
    GpsLink.WEAK, GpsLink.SEARCHING -> C.WarmCool
    else -> C.Danger
}

/** Returns a function that asks for location permission, or opens the app's settings if Android won't ask again. */
@Composable
fun rememberLocationPermissionRequest(): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.none { it }) {
            // Denied before: Android won't show the dialog again, so open the app's settings instead.
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
    return { launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }
}

/** What a GPS status notice should do when tapped, if anything. */
@Composable
fun gpsFixAction(link: GpsLink): Pair<String, () -> Unit>? {
    val context = LocalContext.current
    val ask = rememberLocationPermissionRequest()
    return when (link) {
        GpsLink.NO_PERMISSION -> "Allow" to ask
        GpsLink.LOCATION_OFF -> "Turn on" to {
            context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        else -> null
    }
}

/**
 * The route as a line (no map tiles, so it works offline and needs no extra library).
 * Strava and Garmin Connect show it on a proper map once the FIT file is uploaded.
 */
@Composable
fun RouteShape(points: List<Pair<Double, Double>>, modifier: Modifier = Modifier) {
    if (points.size < 2) return
    Canvas(modifier.fillMaxWidth().height(220.dp)) {
        val lat0 = points.map { it.first }.average()
        val k = cos(Math.toRadians(lat0)) // squash longitude so the shape isn't stretched
        val xs = points.map { it.second * k }
        val ys = points.map { it.first }
        val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
        val spanX = (maxX - minX).coerceAtLeast(1e-9)
        val spanY = (maxY - minY).coerceAtLeast(1e-9)
        val pad = 12.dp.toPx()
        val scale = minOf((size.width - 2 * pad) / spanX, (size.height - 2 * pad) / spanY)
        val offX = (size.width - spanX * scale) / 2
        val offY = (size.height - spanY * scale) / 2
        fun at(i: Int) = Offset(
            (offX + (xs[i] - minX) * scale).toFloat(),
            (size.height - (offY + (ys[i] - minY) * scale)).toFloat(), // north at the top
        )
        val path = Path().apply {
            moveTo(at(0).x, at(0).y)
            for (i in 1 until points.size) lineTo(at(i).x, at(i).y)
        }
        drawPath(path, C.Run, style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(Color(0xFF66BB6A), radius = 7.dp.toPx(), center = at(0))
        drawCircle(C.Danger, radius = 7.dp.toPx(), center = at(points.lastIndex))
    }
}
