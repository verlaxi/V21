package com.v21.dema.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

val V21BgDeep = Color(0xFF050508)
val V21BgCard = Color(0xFF101119)
val V21DemaRed = Color(0xFFE62E2D)
val V21TrenchYellow = Color(0xFFFCE300)
val V21TextMain = Color(0xFFF3F4F8)
val V21TextDim = Color(0xFF818596)

private data class EmberParticle(
    val xRatio: Float,
    val startYRatio: Float,
    val speed: Float,
    val radiusDp: Float,
    val alphaPeak: Float,
    val driftAmp: Float,
    val phase: Float
)

/** Живой многослойный фон с искрами, топографией, сканлайнами и виньеткой */
@Composable
fun TacticalBackground(
    accent: Color,
    isConnected: Boolean,
    modifier: Modifier = Modifier
) {
    val embers = remember {
        val rng = Random(2121)
        List(26) {
            EmberParticle(
                xRatio = rng.nextFloat(),
                startYRatio = rng.nextFloat(),
                speed = 0.03f + rng.nextFloat() * 0.055f,
                radiusDp = 1.2f + rng.nextFloat() * 2.1f,
                alphaPeak = 0.14f + rng.nextFloat() * 0.28f,
                driftAmp = 0.008f + rng.nextFloat() * 0.018f,
                phase = rng.nextFloat() * 6.28f
            )
        }
    }

    val anim = rememberInfiniteTransition(label = "v21Atmosphere")
    val driftProgress by anim.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 18000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "emberDrift"
    )

    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(color = V21BgDeep)

        val glowCenter = Offset(size.width / 2f, size.height * 0.31f)

        // Глубокое свечение за реактором
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    accent.copy(alpha = if (isConnected) 0.25f else 0.18f),
                    accent.copy(alpha = 0.05f),
                    Color.Transparent
                ),
                center = glowCenter,
                radius = size.width * 0.95f
            ),
            radius = size.width * 0.95f,
            center = glowCenter
        )

        // Координатная сетка
        val step = 36.dp.toPx()
        var x = 0f
        while (x < size.width) {
            drawLine(
                color = Color.White.copy(alpha = 0.024f),
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 1f
            )
            x += step
        }
        var y = 0f
        while (y < size.height) {
            drawLine(
                color = Color.White.copy(alpha = 0.024f),
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 1f
            )
            y += step
        }

        // Топографические контуры Тренча
        listOf(0.45f, 0.66f, 0.88f).forEachIndexed { idx, factor ->
            drawCircle(
                color = accent.copy(alpha = 0.06f - idx * 0.015f),
                radius = size.width * factor,
                center = glowCenter,
                style = Stroke(width = 1.1f)
            )
        }

        // Поднимающиеся частицы-искры для глубины пространства
        for (p in embers) {
            val rawY = (p.startYRatio - driftProgress * (p.speed * 18f)) % 1f
            val yPos = (if (rawY < 0f) rawY + 1f else rawY) * size.height
            val sway = sin(driftProgress * 2.0 * PI + p.phase).toFloat() * p.driftAmp * size.width
            val xPos = (p.xRatio * size.width + sway).coerceIn(0f, size.width)
            val edgeFade = (1f - (yPos / size.height) * 0.55f).coerceIn(0.15f, 1f)

            drawCircle(
                color = accent.copy(alpha = p.alphaPeak * edgeFade),
                radius = p.radiusDp.dp.toPx(),
                center = Offset(xPos, yPos)
            )
        }

        // CRT-сканлайны
        var sy = 0f
        val scanStep = 4.dp.toPx()
        while (sy < size.height) {
            drawLine(
                color = Color.Black.copy(alpha = 0.16f),
                start = Offset(0f, sy),
                end = Offset(size.width, sy),
                strokeWidth = 1f
            )
            sy += scanStep
        }

        // Краевая виньетка для объёма
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color.Transparent,
                    Color.Transparent,
                    Color.Black.copy(alpha = 0.58f)
                ),
                center = Offset(size.width / 2f, size.height * 0.45f),
                radius = maxOf(size.width, size.height) * 0.78f
            )
        )
    }
}

/** Экран инициализации при запуске (только символ ||-// и кольцо сканирования) */
@Composable
fun V21BootSplash(
    accent: Color,
    onFinished: () -> Unit
) {
    var visible by remember { mutableStateOf(true) }
    var glitchShift by remember { mutableFloatStateOf(0f) }

    val anim = rememberInfiniteTransition(label = "bootInit")
    val ringScale by anim.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.45f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "initRing"
    )

    LaunchedEffect(Unit) {
        delay(180)
        glitchShift = -3f
        delay(55)
        glitchShift = 3f
        delay(55)
        glitchShift = 0f
        delay(620)
        visible = false
        onFinished()
    }

    if (!visible) return

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(V21BgDeep),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            drawCircle(
                color = accent.copy(alpha = (1.35f - ringScale).coerceIn(0.06f, 0.45f)),
                radius = size.minDimension * 0.24f * ringScale,
                center = c,
                style = Stroke(width = 1.8f.dp.toPx())
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "||-//",
                color = accent,
                fontSize = 32.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 4.sp,
                modifier = Modifier.offset(x = glitchShift.dp)
            )
            Text(
                text = "SYS INIT // V21",
                color = V21TextDim,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 2.5.sp
            )
        }
    }
}

/** Тонкая тактическая лента статуса с диагональным скотчем Banditos */
@Composable
fun TrenchTapeBanner(
    text: String,
    accent: Color,
    isConnected: Boolean,
    modifier: Modifier = Modifier
) {
    val shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp, topEnd = 2.dp, bottomStart = 2.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(
                        accent.copy(alpha = if (isConnected) 0.16f else 0.09f),
                        Color(0xB30E0F17)
                    )
                )
            )
            .border(
                width = 1.dp,
                color = accent.copy(alpha = if (isConnected) 0.55f else 0.24f),
                shape = shape
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(
            modifier = Modifier
                .width(24.dp)
                .height(11.dp)
                .clip(RoundedCornerShape(2.dp))
        ) {
            drawRect(color = if (isConnected) accent else accent.copy(alpha = 0.35f))
            val stripe = 5.5.dp.toPx()
            var sx = -size.height
            while (sx < size.width + size.height) {
                drawLine(
                    color = Color(0xFF07070A),
                    start = Offset(sx, size.height),
                    end = Offset(sx + size.height, 0f),
                    strokeWidth = stripe * 0.48f
                )
                sx += stripe
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            color = if (isConnected) accent else V21TextDim,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 1.4.sp,
            maxLines = 1
        )
    }
}

/** Фирменная HUD-карточка со скошенными углами, металлическим градиентом и светящейся фаской */
@Composable
fun TacticalCard(
    accent: Color,
    modifier: Modifier = Modifier,
    highlightBorder: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val cut = 13.dp
    val shape = CutCornerShape(topStart = cut, bottomEnd = cut, topEnd = 3.dp, bottomStart = 3.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xE8161824),
                        Color(0xE40A0B12)
                    )
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        accent.copy(alpha = if (highlightBorder) 0.72f else 0.34f),
                        Color.White.copy(alpha = 0.09f),
                        accent.copy(alpha = if (highlightBorder) 0.45f else 0.16f)
                    )
                ),
                shape = shape
            )
            .drawBehind {
                val c = cut.toPx()
                val stroke = 2.dp.toPx()
                val glow = accent.copy(alpha = if (highlightBorder) 0.95f else 0.65f)
                drawLine(glow, Offset(0f, c), Offset(c, 0f), stroke)
                drawLine(
                    color = Color.White.copy(alpha = 0.10f),
                    start = Offset(c + 4f, 0.8f),
                    end = Offset(size.width - 8f, 0.8f),
                    strokeWidth = 1f
                )
                drawLine(glow, Offset(size.width - c, size.height), Offset(size.width, size.height - c), stroke)
            }
            .padding(13.dp),
        content = content
    )
}

/** Строгая тактическая кнопка */
@Composable
fun TacticalActionButton(
    label: String,
    icon: ImageVector? = null,
    accent: Color,
    emphasized: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = CutCornerShape(topStart = 9.dp, bottomEnd = 9.dp, topEnd = 2.dp, bottomStart = 2.dp)
    Row(
        modifier = modifier
            .height(42.dp)
            .clip(shape)
            .background(
                if (emphasized) {
                    Brush.horizontalGradient(listOf(accent.copy(alpha = 0.22f), Color(0xE613141E)))
                } else {
                    Brush.verticalGradient(listOf(Color(0xE6151722), Color(0xE60C0D14)))
                }
            )
            .border(
                width = 1.dp,
                color = if (emphasized) accent.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.13f),
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (emphasized) accent else V21TextMain,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text = label,
            color = if (emphasized) accent else V21TextMain,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.ExtraBold,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 0.8.sp,
            maxLines = 1
        )
    }
}

/** Живой осциллограф скорости */
@Composable
fun SpeedOscilloscope(
    downHistory: List<Long>,
    upHistory: List<Long>,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        for (i in 1..2) {
            val gy = h * (i / 3f)
            drawLine(
                color = Color.White.copy(alpha = 0.055f),
                start = Offset(0f, gy),
                end = Offset(w, gy),
                strokeWidth = 1f
            )
        }

        val safeDown = if (downHistory.size >= 2) downHistory else List(10) { 0L }
        val safeUp = if (upHistory.size >= 2) upHistory else List(10) { 0L }
        val peak = maxOf(
            safeDown.maxOrNull() ?: 0L,
            safeUp.maxOrNull() ?: 0L,
            64_000L
        ).toFloat()

        val downPath = Path()
        val fillPath = Path()
        val stepX = w / (safeDown.size - 1).coerceAtLeast(1)

        safeDown.forEachIndexed { i, v ->
            val px = i * stepX
            val ratio = (v.toFloat() / peak).coerceIn(0f, 1f)
            val py = h - (ratio * (h - 6f)) - 3f
            if (i == 0) {
                downPath.moveTo(px, py)
                fillPath.moveTo(px, h)
                fillPath.lineTo(px, py)
            } else {
                downPath.lineTo(px, py)
                fillPath.lineTo(px, py)
            }
        }
        fillPath.lineTo(w, h)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(accent.copy(alpha = 0.36f), Color.Transparent)
            )
        )
        drawPath(
            path = downPath,
            color = accent,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        val upPath = Path()
        val upStepX = w / (safeUp.size - 1).coerceAtLeast(1)
        safeUp.forEachIndexed { i, v ->
            val px = i * upStepX
            val ratio = (v.toFloat() / peak).coerceIn(0f, 1f)
            val py = h - (ratio * (h - 6f)) - 3f
            if (i == 0) upPath.moveTo(px, py) else upPath.lineTo(px, py)
        }
        drawPath(
            path = upPath,
            color = Color.White.copy(alpha = 0.42f),
            style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}