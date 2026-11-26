package app.runcompanion.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.runcompanion.core.SegmentType

/* Dark, high-contrast design readable at arm's length in sunlight (spec section 7). */

object C {
    val Bg = Color(0xFF000000)
    val Panel = Color(0xFF16181C)
    val PanelHi = Color(0xFF23262C)
    val Text = Color(0xFFFFFFFF)
    val Dim = Color(0xFFB4B9C2)
    val Run = Color(0xFFC6F432)      // lime
    val Easy = Color(0xFF39D0FF)     // cyan
    val WarmCool = Color(0xFFFFB020) // amber
    val Danger = Color(0xFFFF5A4E)
    val Test = Color(0xFFE77BFF)
}

fun segmentColor(t: SegmentType): Color = when (t) {
    SegmentType.RUN -> C.Run
    SegmentType.RECOVER, SegmentType.REST -> C.Easy
    SegmentType.WARMUP, SegmentType.COOLDOWN -> C.WarmCool
}

@Composable
fun RunCompanionTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = C.Run, onPrimary = Color.Black,
            secondary = C.Easy, onSecondary = Color.Black,
            background = C.Bg, onBackground = C.Text,
            surface = C.Panel, onSurface = C.Text,
            surfaceVariant = C.PanelHi, onSurfaceVariant = C.Dim,
            error = C.Danger,
        ),
        content = content,
    )
}

@Composable
fun ScreenScaffold(
    title: String,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(C.Bg)
            .safeDrawingPadding()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                TextButton(onClick = onBack) { Text("‹ Back", fontSize = 18.sp, color = C.Dim) }
            } else {
                Text("", Modifier.padding(start = 12.dp))
            }
            Text(
                title,
                Modifier.weight(1f).padding(horizontal = 8.dp),
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = C.Text,
            )
            actions()
        }
        content()
    }
}

@Composable
fun BigButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = C.Run,
    textColor: Color = Color.Black,
    enabled: Boolean = true,
    minHeight: Int = 64,
    fontSize: Int = 22,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = minHeight.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = textColor),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(text, fontSize = fontSize.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = C.Panel) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(text.uppercase(), color = C.Dim, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
}

@Composable
fun Notice(text: String, color: Color = C.WarmCool, action: String? = null, onAction: () -> Unit = {}) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = color.copy(alpha = 0.16f)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), color = C.Text, fontSize = 15.sp)
            if (action != null) TextButton(onClick = onAction) { Text(action, color = color, fontWeight = FontWeight.Bold) }
        }
    }
}
