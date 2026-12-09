package com.visualizerstudio.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

object VsColors {
    val Bg = Color(0xFF0A0B10)
    val Surface1 = Color(0xFF121521)
    val Surface2 = Color(0xFF1A1F30)
    val Border = Color(0xFF282F47)
    val Accent = Color(0xFF00E5FF)
    val AccentAlt = Color(0xFFB400FF)
    val Pink = Color(0xFFFF2E88)
    val TextPrimary = Color(0xFFF3F6FC)
    val TextMuted = Color(0xFF94A0BC)
}

private val VsDarkScheme = darkColorScheme(
    primary = VsColors.Accent,
    secondary = VsColors.AccentAlt,
    tertiary = VsColors.Pink,
    background = VsColors.Bg,
    surface = VsColors.Surface1,
    surfaceVariant = VsColors.Surface2,
    onPrimary = Color.Black,
    onBackground = VsColors.TextPrimary,
    onSurface = VsColors.TextPrimary,
    onSurfaceVariant = VsColors.TextMuted,
    outline = VsColors.Border,
)

@Composable
fun VisualizerStudioTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = VsDarkScheme, content = content)
}

@Composable
fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = VsColors.Surface1,
        border = androidx.compose.foundation.BorderStroke(1.dp, VsColors.Border),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (title != null) {
                Text(
                    title,
                    color = VsColors.Accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                )
            }
            content()
        }
    }
}

@Composable
fun ParamSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    format: (Float) -> String = { "%.2f".format(it) },
    onChange: (Float) -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, fontSize = 12.sp, color = VsColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(format(value), fontSize = 11.sp, color = VsColors.Accent, fontWeight = FontWeight.Medium)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.height(28.dp),
            colors = SliderDefaults.colors(
                thumbColor = VsColors.Accent,
                activeTrackColor = VsColors.Accent,
                inactiveTrackColor = VsColors.Surface2,
            ),
        )
    }
}

@Composable
fun IntSlider(
    label: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
) {
    ParamSlider(
        label = label,
        value = value.toFloat(),
        range = range.first.toFloat()..range.last.toFloat(),
        onChange = { onChange(it.roundToInt().coerceIn(range.first, range.last)) },
        format = { "${it.roundToInt()}" },
    )
}

@Composable
fun <T> ChipSelector(
    label: String? = null,
    options: List<T>,
    selected: T,
    textOf: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (label != null) {
            Text(label, fontSize = 12.sp, color = VsColors.TextMuted)
        }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (opt in options) {
                val active = opt == selected
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) VsColors.Accent.copy(alpha = 0.2f) else VsColors.Surface2)
                        .border(
                            1.dp,
                            if (active) VsColors.Accent else VsColors.Border,
                            RoundedCornerShape(10.dp),
                        )
                        .clickable { onSelect(opt) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        textOf(opt),
                        fontSize = 12.sp,
                        color = if (active) VsColors.Accent else VsColors.TextPrimary,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

@Composable
fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 13.sp, color = VsColors.TextPrimary)
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = VsColors.Accent,
                uncheckedThumbColor = VsColors.TextMuted,
                uncheckedTrackColor = VsColors.Surface2,
            ),
        )
    }
}

private val SWATCHES = listOf(
    0xFFFFFFFF.toInt(), 0xFF00E5FF.toInt(), 0xFF38BDF8.toInt(), 0xFF2563EB.toInt(),
    0xFFB400FF.toInt(), 0xFFC084FC.toInt(), 0xFFFF2E88.toInt(), 0xFFFF6B6B.toInt(),
    0xFFFF4D00.toInt(), 0xFFFFB800.toInt(), 0xFFFFD700.toInt(), 0xFF64FFDA.toInt(),
    0xFF00FF88.toInt(), 0xFF0B0B14.toInt(),
)

@Composable
fun ColorSwatchRow(
    label: String,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, fontSize = 11.sp, color = VsColors.TextMuted)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (c in SWATCHES) {
                val active = c == selected
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(Color(c))
                        .border(if (active) 2.5.dp else 1.dp, if (active) VsColors.Accent else VsColors.Border, CircleShape)
                        .clickable { onSelect(c) },
                )
            }
        }
    }
}

/**
 * Waveform completo interactivo con tiradores de inicio y fin para recortar
 * el tramo de audio y marcar el cabezal de reproducción.
 */
@Composable
fun WaveformTrimBar(
    overview: FloatArray,
    durationMs: Long,
    trimStartMs: Long,
    trimEndMs: Long,
    playheadMs: Long,
    onTrimChange: (Long, Long) -> Unit,
    onSeek: (Long) -> Unit,
) {
    val dur = durationMs.coerceAtLeast(1000L)
    val startFrac = (trimStartMs.toFloat() / dur).coerceIn(0f, 0.98f)
    val effEnd = if (trimEndMs <= 0L || trimEndMs > dur) dur else trimEndMs
    val endFrac = (effEnd.toFloat() / dur).coerceIn(startFrac + 0.02f, 1f)
    val playFrac = (playheadMs.toFloat() / dur).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(74.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(VsColors.Bg)
            .border(1.dp, VsColors.Border, RoundedCornerShape(10.dp))
            .pointerInput(dur, trimStartMs, effEnd) {
                detectTapGestures { pos ->
                    val frac = (pos.x / size.width).coerceIn(0f, 1f)
                    val ms = (frac * dur).toLong()
                    onSeek(ms.coerceIn(trimStartMs, effEnd))
                }
            }
            .pointerInput(dur, trimStartMs, effEnd) {
                var draggingStart = false
                var draggingEnd = false
                detectHorizontalDragGestures(
                    onDragStart = { pos ->
                        val f = pos.x / size.width
                        val ds = kotlin.math.abs(f - startFrac)
                        val de = kotlin.math.abs(f - endFrac)
                        draggingStart = ds <= de && ds < 0.14f
                        draggingEnd = de < ds && de < 0.14f
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val f = (change.position.x / size.width).coerceIn(0f, 1f)
                        val ms = (f * dur).toLong()
                        if (draggingStart) {
                            onTrimChange(ms.coerceIn(0L, effEnd - 500L), effEnd)
                        } else if (draggingEnd) {
                            onTrimChange(trimStartMs, ms.coerceIn(trimStartMs + 500L, dur))
                        } else {
                            onSeek(ms.coerceIn(trimStartMs, effEnd))
                        }
                    },
                )
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 6.dp)) {
            val w = size.width
            val h = size.height
            val n = overview.size.coerceAtLeast(1)
            val barW = w / n
            val midY = h / 2f

            for (i in 0 until n) {
                val frac = i.toFloat() / n
                val inRange = frac in startFrac..endFrac
                val amp = overview[i].coerceIn(0.04f, 1f)
                val bh = amp * h * 0.9f
                drawRect(
                    color = if (inRange) VsColors.Accent else VsColors.TextMuted.copy(alpha = 0.25f),
                    topLeft = Offset(i * barW, midY - bh / 2f),
                    size = Size((barW * 0.72f).coerceAtLeast(1.5f), bh),
                )
            }

            // Sombreado fuera del tramo
            drawRect(Color.Black.copy(alpha = 0.48f), Offset.Zero, Size(startFrac * w, h))
            drawRect(Color.Black.copy(alpha = 0.48f), Offset(endFrac * w, 0f), Size((1f - endFrac) * w, h))

            // Marcadores de inicio, fin y cabezal
            drawLine(VsColors.AccentAlt, Offset(startFrac * w, 0f), Offset(startFrac * w, h), strokeWidth = 4f)
            drawLine(VsColors.Pink, Offset(endFrac * w, 0f), Offset(endFrac * w, h), strokeWidth = 4f)
            drawLine(Color.White, Offset(playFrac * w, 0f), Offset(playFrac * w, h), strokeWidth = 2.5f)
        }
    }
}

fun formatTimeMs(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val min = totalSec / 60
    val sec = totalSec % 60
    return "%d:%02d".format(min, sec)
}
