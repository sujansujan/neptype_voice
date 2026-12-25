package com.neptype.voice.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neptype.voice.engine.EngineState
import com.neptype.voice.model.NepaliMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object NepalPalette {
    val HimalayanNight = Color(0xFF071124)
    val HimalayanDeep = Color(0xFF0B1830)
    val HimalayanCard = Color(0xFF0F2040)
    val HimalayanRaised = Color(0xFF162C56)
    val HimalayanBorder = Color(0xFF23478A)
    val FlagBlue = Color(0xFF003893)
    val FlagBlueBright = Color(0xFF2563EB)
    val SimrikCrimson = Color(0xFFDC143C)
    val SimrikDeep = Color(0xFF9E0B29)
    val SnowWhite = Color(0xFFF8FAFC)
    val IceSlate = Color(0xFFA0B6D8)
    val SuryaGold = Color(0xFFF5C542)
    val EmeraldOk = Color(0xFF22C55E)
    val AmberWarn = Color(0xFFF59E0B)
}

val NepalFlagColorScheme = darkColorScheme(
    primary = NepalPalette.SimrikCrimson,
    onPrimary = NepalPalette.SnowWhite,
    secondary = NepalPalette.FlagBlueBright,
    onSecondary = NepalPalette.SnowWhite,
    background = NepalPalette.HimalayanNight,
    onBackground = NepalPalette.SnowWhite,
    surface = NepalPalette.HimalayanCard,
    onSurface = NepalPalette.SnowWhite,
    surfaceVariant = NepalPalette.HimalayanRaised,
    onSurfaceVariant = NepalPalette.IceSlate
)

/**
 * Geometric double-pennant emblem inspired by the national flag of Nepal,
 * featuring Simrik Crimson fill, Himalayan Navy border, crescent Chandra (moon),
 * and 12-ray Surya (sun).
 */
@Composable
fun NepaliDoublePennantEmblem(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val pad = w * 0.08f
        val left = pad
        val top = pad
        val bottom = h - pad
        val rightTop = w * 0.86f
        val rightBottom = w * 0.92f
        val midY = h * 0.48f
        val notchX = w * 0.44f

        val pennant = Path().apply {
            moveTo(left, top)
            lineTo(rightTop, midY)
            lineTo(notchX, midY)
            lineTo(rightBottom, bottom)
            lineTo(left, bottom)
            close()
        }

        drawPath(
            path = pennant,
            brush = Brush.linearGradient(
                colors = listOf(NepalPalette.SimrikCrimson, NepalPalette.SimrikDeep),
                start = Offset(0f, 0f),
                end = Offset(w, h)
            )
        )
        drawPath(
            path = pennant,
            color = NepalPalette.FlagBlue,
            style = Stroke(width = w * 0.09f, join = StrokeJoin.Miter)
        )

        // Upper pennant: Chandra (crescent moon + radiant peak)
        val moonCx = left + (w * 0.25f)
        val moonCy = top + (h * 0.29f)
        val moonR = w * 0.11f
        drawChandraEmblem(Offset(moonCx, moonCy), moonR, NepalPalette.SnowWhite, NepalPalette.SimrikCrimson)

        // Lower pennant: 12-ray Surya (sun)
        val sunCx = left + (w * 0.28f)
        val sunCy = top + (h * 0.68f)
        val sunR = w * 0.13f
        drawSuryaEmblem(Offset(sunCx, sunCy), sunR, rays = 12, color = NepalPalette.SnowWhite)
    }
}

/**
 * Architectural Nepali-flag-inspired hero header with sweeping double-pennant
 * geometric background, translucent Chandra & Surya watermarks, live engine status,
 * and Warm Up / Unload control.
 */
@Composable
fun NepaliFlagHeroBanner(
    engineState: EngineState,
    overlayVisible: Boolean,
    keyboardActive: Boolean,
    onLoadOrUnload: () -> Unit
) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF0E1F42),
                        Color(0xFF19193A),
                        Color(0xFF3E0F27)
                    )
                )
            )
            .border(1.5.dp, NepalPalette.FlagBlue, shape)
    ) {
        // Decorative geometric double-pennant sweep + Chandra & Surya motifs on the right
        Canvas(modifier = Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height

            // Upper crimson pennant sweep
            val upper = Path().apply {
                moveTo(w * 0.52f, 0f)
                lineTo(w, 0f)
                lineTo(w, h * 0.56f)
                lineTo(w * 0.66f, h * 0.56f)
                close()
            }
            drawPath(upper, color = NepalPalette.SimrikCrimson.copy(alpha = 0.26f))

            // Lower crimson pennant sweep
            val lower = Path().apply {
                moveTo(w * 0.62f, h * 0.44f)
                lineTo(w, h * 0.44f)
                lineTo(w, h)
                lineTo(w * 0.46f, h)
                close()
            }
            drawPath(lower, color = NepalPalette.SimrikCrimson.copy(alpha = 0.34f))

            // Flag-blue geometric diagonal edge lines
            val edge = Path().apply {
                moveTo(w * 0.52f, 0f)
                lineTo(w * 0.66f, h * 0.56f)
                moveTo(w * 0.62f, h * 0.44f)
                lineTo(w * 0.46f, h)
            }
            drawPath(
                edge,
                color = NepalPalette.FlagBlueBright.copy(alpha = 0.55f),
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
            )

            // Subtle Chandra & Surya emblems
            drawChandraEmblem(
                center = Offset(w * 0.87f, h * 0.27f),
                radius = h * 0.14f,
                color = NepalPalette.SnowWhite.copy(alpha = 0.18f),
                cutoutColor = Color(0xFF341028)
            )
            drawSuryaEmblem(
                center = Offset(w * 0.78f, h * 0.76f),
                radius = h * 0.16f,
                rays = 12,
                color = NepalPalette.SnowWhite.copy(alpha = 0.16f)
            )
        }

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                NepaliDoublePennantEmblem(modifier = Modifier.size(44.dp))
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "NepType",
                            color = NepalPalette.SnowWhite,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 21.sp,
                            letterSpacing = (-0.3).sp
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "नेप-टाइप",
                            color = NepalPalette.SuryaGold,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    val statusLine = when (engineState) {
                        EngineState.Unloaded -> "Offline GGUF · loads on demand"
                        is EngineState.Loading -> "Loading ${engineState.modelName}…"
                        is EngineState.Ready -> {
                            val pTag = if (engineState.punctuatorLoaded) " · Punct" else ""
                            "Ready · ${engineState.info.backend.uppercase()} · ${String.format("%.1fs", engineState.info.loadMs / 1000f)}$pTag"
                        }
                        is EngineState.Transcribing -> "Transcribing (${engineState.mode.shortBadge})…"
                        is EngineState.Error -> "Error: ${engineState.message}"
                    }
                    Text(
                        text = statusLine,
                        color = NepalPalette.IceSlate,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val (dotColor, btnLabel) = when (engineState) {
                    is EngineState.Ready -> NepalPalette.EmeraldOk to "Unload"
                    is EngineState.Loading, is EngineState.Transcribing -> NepalPalette.SuryaGold to "Busy"
                    is EngineState.Error -> NepalPalette.AmberWarn to "Retry"
                    EngineState.Unloaded -> NepalPalette.IceSlate to "Warm Up"
                }
                val enabled = engineState !is EngineState.Loading && engineState !is EngineState.Transcribing

                Surface(
                    shape = RoundedCornerShape(50),
                    color = NepalPalette.HimalayanNight.copy(alpha = 0.72f),
                    modifier = Modifier
                        .border(1.dp, NepalPalette.SnowWhite.copy(alpha = 0.28f), RoundedCornerShape(50))
                        .clip(RoundedCornerShape(50))
                        .clickable(enabled = enabled) { onLoadOrUnload() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = btnLabel,
                            color = NepalPalette.SnowWhite,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusBadgeChip(
                    label = if (overlayVisible) "Overlay Active" else "Overlay Standby",
                    active = overlayVisible
                )
                StatusBadgeChip(
                    label = if (keyboardActive) "Keyboard Open" else "Keyboard Closed",
                    active = keyboardActive
                )
            }
        }
    }
}

@Composable
private fun StatusBadgeChip(label: String, active: Boolean) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(
                if (active) NepalPalette.SimrikCrimson.copy(alpha = 0.25f)
                else NepalPalette.HimalayanNight.copy(alpha = 0.55f)
            )
            .border(
                1.dp,
                if (active) NepalPalette.SimrikCrimson.copy(alpha = 0.8f)
                else NepalPalette.HimalayanBorder.copy(alpha = 0.6f),
                RoundedCornerShape(50)
            )
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (active) NepalPalette.EmeraldOk else NepalPalette.IceSlate.copy(alpha = 0.5f))
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            color = if (active) NepalPalette.SnowWhite else NepalPalette.IceSlate,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * Flag-inspired 4-segment output mode selector (Mix / शुद्ध / Rom / EN).
 */
@Composable
fun NepaliModeTriSelector(
    activeMode: NepaliMode,
    onSelect: (NepaliMode) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(NepalPalette.HimalayanDeep)
            .border(1.dp, NepalPalette.HimalayanBorder, RoundedCornerShape(16.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        NepaliMode.entries.forEach { mode ->
            val selected = mode == activeMode
            val (title, sub) = when (mode) {
                NepaliMode.MIXED_DEVANAGARI -> "Mix" to "मिश्रित"
                NepaliMode.PURE_DEVANAGARI -> "शुद्ध" to "Pure"
                NepaliMode.ROMANIZED -> "Rom" to "Latin"
                NepaliMode.ENGLISH -> "EN" to "English"
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (selected) Brush.verticalGradient(
                            listOf(NepalPalette.SimrikCrimson, NepalPalette.SimrikDeep)
                        ) else Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Transparent)
                        )
                    )
                    .border(
                        width = if (selected) 1.dp else 0.dp,
                        color = if (selected) NepalPalette.SnowWhite.copy(alpha = 0.25f) else Color.Transparent,
                        shape = RoundedCornerShape(12.dp)
                    )
                    .clickable { onSelect(mode) }
                    .padding(vertical = 10.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = title,
                    color = if (selected) NepalPalette.SnowWhite else NepalPalette.IceSlate,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    maxLines = 1
                )
                Text(
                    text = sub,
                    color = if (selected) NepalPalette.SnowWhite.copy(alpha = 0.85f) else NepalPalette.IceSlate.copy(alpha = 0.7f),
                    fontSize = 10.5.sp,
                    maxLines = 1
                )
                Spacer(Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .width(22.dp)
                        .height(2.5.dp)
                        .clip(CircleShape)
                        .background(if (selected) NepalPalette.SuryaGold else Color.Transparent)
                )
            }
        }
    }
}

/**
 * Signature card with Himalayan Navy fill, Flag Blue border, and crimson top-left pennant accent.
 */
@Composable
fun PennantSectionCard(
    title: String,
    subtitle: String? = null,
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(NepalPalette.HimalayanCard)
            .border(1.dp, NepalPalette.HimalayanBorder.copy(alpha = 0.75f), shape)
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(18.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(NepalPalette.SimrikCrimson, NepalPalette.FlagBlueBright)
                        )
                    )
            )
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    text = title,
                    color = NepalPalette.SnowWhite,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        color = NepalPalette.IceSlate,
                        fontSize = 11.5.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        content()
    }
}

private fun DrawScope.drawChandraEmblem(
    center: Offset,
    radius: Float,
    color: Color,
    cutoutColor: Color
) {
    // Crescent moon base + cutout + subtle top star
    drawCircle(color = color, radius = radius, center = center)
    drawCircle(
        color = cutoutColor,
        radius = radius * 0.85f,
        center = Offset(center.x, center.y - radius * 0.34f)
    )
    drawSuryaEmblem(
        center = Offset(center.x, center.y - radius * 0.12f),
        radius = radius * 0.52f,
        rays = 8,
        color = color
    )
}

private fun DrawScope.drawSuryaEmblem(
    center: Offset,
    radius: Float,
    rays: Int,
    color: Color
) {
    val innerR = radius * 0.56f
    val path = Path()
    val totalPoints = rays * 2
    for (i in 0 until totalPoints) {
        val angle = (i * PI / rays) - (PI / 2.0)
        val r = if (i % 2 == 0) radius else innerR
        val x = center.x + (r * cos(angle)).toFloat()
        val y = center.y + (r * sin(angle)).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    drawPath(path = path, color = color)
}
