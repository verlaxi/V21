package com.v21.dema.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.v21.dema.vpn.VlessNode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

@Composable
fun DemaWheel(
    towers: List<VlessNode?>,
    towerPings: List<Int>,
    activeTower: Int,
    accentColor: Color,
    isConnected: Boolean,
    isConnecting: Boolean,
    size: Dp = 292.dp,
    onSelectTower: (Int) -> Unit,
    onToggleVpn: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val currentSelect by rememberUpdatedState(onSelectTower)
    val currentToggle by rememberUpdatedState(onToggleVpn)
    val currentConnecting by rememberUpdatedState(isConnecting)

    val infinite = rememberInfiniteTransition(label = "demaReactor")

    val slowSpin by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 46000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "slowSpin"
    )

    val fastSpin by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1300, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "fastSpin"
    )

    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulseWave"
    )

    val breath by infinite.animateFloat(
        initialValue = 0.72f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "coreBreath"
    )

    val labelPaint = remember {
        Paint().apply {
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }

    val corePaint = remember {
        Paint().apply {
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }

    Canvas(
        modifier = Modifier
            .size(size)
            .pointerInput(Unit) {
                detectTapGestures { tap ->
                    val cx = this.size.width / 2f
                    val cy = this.size.height / 2f
                    val s = minOf(this.size.width, this.size.height) / 290f
                    val distToCenter = hypot(tap.x - cx, tap.y - cy)

                    // Тап по центральному Power-реактору
                    if (distToCenter <= 49f * s) {
                        if (!currentConnecting) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            currentToggle()
                        }
                        return@detectTapGestures
                    }

                    // Тап по одной из 9 башен
                    val hitRadius = 28f * s
                    var closestIdx = -1
                    var closestDist = Float.MAX_VALUE
                    for (i in 0 until 9) {
                        val rad = ((i * 40.0 - 90.0) * PI / 180.0)
                        val tx = cx + (72f * s) * cos(rad).toFloat()
                        val ty = cy + (72f * s) * sin(rad).toFloat()
                        val d = hypot(tap.x - tx, tap.y - ty)
                        if (d < hitRadius && d < closestDist) {
                            closestDist = d
                            closestIdx = i
                        }
                    }
                    if (closestIdx != -1) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentSelect(closestIdx)
                    }
                }
            }
    ) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val s = minOf(this.size.width, this.size.height) / 290f

        // Внешняя расходящаяся волна при активном соединении
        if (isConnected || isConnecting) {
            val waveR = (48f + pulse * 92f) * s
            val waveAlpha = (1f - pulse) * if (isConnecting) 0.58f else 0.34f
            drawCircle(
                color = accentColor.copy(alpha = waveAlpha),
                radius = waveR,
                center = Offset(cx, cy),
                style = Stroke(width = 2.2f * s)
            )
        }

        // Тонкая внешняя компасная шкала (72 деления)
        for (deg in 0 until 360 step 5) {
            val isMajor = deg % 40 == 0
            val rad = (deg - 90.0) * PI / 180.0
            val rIn = (if (isMajor) 122f else 125f) * s
            val rOut = 129.5f * s
            drawLine(
                color = if (isMajor) accentColor.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.16f),
                start = Offset(cx + rIn * cos(rad).toFloat(), cy + rIn * sin(rad).toFloat()),
                end = Offset(cx + rOut * cos(rad).toFloat(), cy + rOut * sin(rad).toFloat()),
                strokeWidth = if (isMajor) 1.6f * s else 0.9f * s
            )
        }

        // Глубокий корпус-подложка диска Демы
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xF2151722), Color(0xEB07080D)),
                center = Offset(cx, cy),
                radius = 120f * s
            ),
            radius = 120f * s,
            center = Offset(cx, cy)
        )

        // Двойной металлический обод города
        drawCircle(
            color = Color.White.copy(alpha = 0.32f),
            radius = 120f * s,
            center = Offset(cx, cy),
            style = Stroke(width = 1.4f * s)
        )
        drawCircle(
            color = accentColor.copy(alpha = if (isConnected) 0.45f else 0.22f),
            radius = 114f * s,
            center = Offset(cx, cy),
            style = Stroke(width = 1.0f * s)
        )

        // Некрополь (2 кольца рисок)
        for (r in listOf(97f, 107f)) {
            for (deg in 0 until 360 step 10) {
                if (deg % 90 == 0) continue
                val rad = deg * PI / 180.0
                val p1 = Offset(cx + (r - 3f) * s * cos(rad).toFloat(), cy + (r - 3f) * s * sin(rad).toFloat())
                val p2 = Offset(cx + (r + 3f) * s * cos(rad).toFloat(), cy + (r + 3f) * s * sin(rad).toFloat())
                drawLine(
                    color = if (isConnected) accentColor.copy(alpha = 0.34f) else Color.White.copy(alpha = 0.20f),
                    start = p1,
                    end = p2,
                    strokeWidth = 1.8f * s
                )
            }
        }

        // Вращающееся пунктирное кольцо
        rotate(degrees = if (isConnecting) fastSpin else slowSpin, pivot = Offset(cx, cy)) {
            drawCircle(
                color = accentColor.copy(alpha = if (isConnected || isConnecting) 0.88f else 0.50f),
                radius = 89f * s,
                center = Offset(cx, cy),
                style = Stroke(
                    width = 1.8f * s,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(11f * s, 7f * s))
                )
            )
        }

        // Кольцо 9 районов
        drawCircle(
            color = Color(0xFF07080D),
            radius = 85f * s,
            center = Offset(cx, cy)
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.28f),
            radius = 85f * s,
            center = Offset(cx, cy),
            style = Stroke(width = 1.1f * s)
        )

        // Двойной энергетический луч от центра к выбранной башне
        val activeRad = ((activeTower * 40.0 - 90.0) * PI / 180.0)
        val activeTx = cx + 70f * s * cos(activeRad).toFloat()
        val activeTy = cy + 70f * s * sin(activeRad).toFloat()
        drawLine(
            color = accentColor.copy(alpha = 0.30f),
            start = Offset(cx, cy),
            end = Offset(activeTx, activeTy),
            strokeWidth = 7f * s,
            cap = StrokeCap.Round
        )
        drawLine(
            brush = Brush.linearGradient(
                colors = listOf(Color.White.copy(alpha = 0.85f), accentColor),
                start = Offset(cx, cy),
                end = Offset(activeTx, activeTy)
            ),
            start = Offset(cx, cy),
            end = Offset(activeTx, activeTy),
            strokeWidth = 2.4f * s,
            cap = StrokeCap.Round
        )

        // 9 стен, 9 башен и внешние номера 01..09
        for (i in 0 until 9) {
            val angleDeg = i * 40.0 - 90.0
            val rad = angleDeg * PI / 180.0
            val wallRad = (angleDeg - 20.0) * PI / 180.0

            drawLine(
                color = Color.White.copy(alpha = 0.22f),
                start = Offset(cx + 49f * s * cos(wallRad).toFloat(), cy + 49f * s * sin(wallRad).toFloat()),
                end = Offset(cx + 85f * s * cos(wallRad).toFloat(), cy + 85f * s * sin(wallRad).toFloat()),
                strokeWidth = 1.0f * s
            )

            val tx = cx + 70f * s * cos(rad).toFloat()
            val ty = cy + 70f * s * sin(rad).toFloat()
            val node = towers.getOrNull(i)
            val hasServer = node != null
            val isSelected = i == activeTower
            val ping = towerPings.getOrNull(i) ?: -1

            val fillColor = when {
                isSelected -> accentColor
                hasServer -> accentColor.copy(alpha = 0.28f)
                else -> Color(0xFF11121B)
            }
            val strokeColor = when {
                isSelected -> Color.White
                hasServer && ping in 1..250 -> Color(0xFF4ADE80)
                hasServer -> accentColor
                else -> Color.White.copy(alpha = 0.20f)
            }

            if (isSelected) {
                // Ореол и прицельное кольцо активной башни
                drawCircle(
                    color = accentColor.copy(alpha = 0.28f),
                    radius = 16.5f * s,
                    center = Offset(tx, ty)
                )
                drawCircle(
                    color = accentColor.copy(alpha = 0.85f),
                    radius = 13.5f * s,
                    center = Offset(tx, ty),
                    style = Stroke(
                        width = 1.2f * s,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f * s, 4f * s))
                    )
                )
            }

            drawCircle(color = fillColor, radius = 8.5f * s, center = Offset(tx, ty))
            drawCircle(
                color = strokeColor,
                radius = 8.5f * s,
                center = Offset(tx, ty),
                style = Stroke(width = if (isSelected) 2.2f * s else 1.4f * s)
            )

            if (hasServer && node.type.equals("xhttp", ignoreCase = true)) {
                drawCircle(
                    color = if (isSelected) Color.Black else Color.White,
                    radius = 2.4f * s,
                    center = Offset(tx, ty)
                )
            }

            // Подписи 01..09 за шкалой компаса
            val lx = cx + 139f * s * cos(rad).toFloat()
            val ly = cy + 139f * s * sin(rad).toFloat() + 3.5f * s
            labelPaint.textSize = 9.5f * s
            labelPaint.color = when {
                isSelected -> accentColor.toArgb()
                hasServer -> Color.White.copy(alpha = 0.82f).toArgb()
                else -> Color.White.copy(alpha = 0.26f).toArgb()
            }
            drawContext.canvas.nativeCanvas.drawText("0${i + 1}", lx, ly, labelPaint)
        }

        // === ЦЕНТРАЛЬНЫЙ POWER-РЕАКТОР (главный фокус экрана) ===

        // Мягкое "дышащее" внешнее свечение кнопки
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    accentColor.copy(alpha = (if (isConnected) 0.42f else 0.30f) * breath),
                    Color.Transparent
                ),
                center = Offset(cx, cy),
                radius = 62f * s
            ),
            radius = 62f * s,
            center = Offset(cx, cy)
        )

        // Корпус кнопки с объёмным тёмно-металлическим градиентом
        drawCircle(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF1D1F2E), Color(0xFF090A10)),
                startY = cy - 47f * s,
                endY = cy + 47f * s
            ),
            radius = 47f * s,
            center = Offset(cx, cy)
        )

        // Внутренняя цветная подсветка стекла
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    accentColor.copy(alpha = (if (isConnected) 0.38f else 0.24f) * breath),
                    Color.Transparent
                ),
                center = Offset(cx, cy - 4f * s),
                radius = 44f * s
            ),
            radius = 44f * s,
            center = Offset(cx, cy)
        )

        // Основное неоновое кольцо реактора
        drawCircle(
            color = accentColor,
            radius = 47f * s,
            center = Offset(cx, cy),
            style = Stroke(width = 2.8f * s)
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.16f),
            radius = 41f * s,
            center = Offset(cx, cy),
            style = Stroke(width = 1.0f * s)
        )

        // Индикатор загрузки при подключении
        if (isConnecting) {
            rotate(degrees = fastSpin * 1.4f, pivot = Offset(cx, cy)) {
                drawCircle(
                    color = Color.White,
                    radius = 41f * s,
                    center = Offset(cx, cy),
                    style = Stroke(
                        width = 2.4f * s,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(34f * s, 95f * s))
                    )
                )
            }
        }

        // Символ питания (Power Icon ⏻) со свечением в центре
        val iconCy = cy - 5f * s
        val iconR = 14.5f * s
        val arcTopLeft = Offset(cx - iconR, iconCy - iconR)
        val arcSize = Size(iconR * 2f, iconR * 2f)

        // Ореол символа питания
        drawArc(
            color = accentColor.copy(alpha = 0.45f * breath),
            startAngle = -52f,
            sweepAngle = 284f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = Stroke(width = 7f * s, cap = StrokeCap.Round)
        )
        drawLine(
            color = accentColor.copy(alpha = 0.45f * breath),
            start = Offset(cx, iconCy - iconR - 3f * s),
            end = Offset(cx, iconCy - 2f * s),
            strokeWidth = 7f * s,
            cap = StrokeCap.Round
        )

        // Чёткий белый/акцентный контур символа питания
        val iconStrokeColor = if (isConnected) accentColor else Color.White
        drawArc(
            color = iconStrokeColor,
            startAngle = -52f,
            sweepAngle = 284f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = Stroke(width = 3.0f * s, cap = StrokeCap.Round)
        )
        drawLine(
            color = iconStrokeColor,
            start = Offset(cx, iconCy - iconR - 3f * s),
            end = Offset(cx, iconCy - 2f * s),
            strokeWidth = 3.0f * s,
            cap = StrokeCap.Round
        )

        // Мини-подпись ||-// внизу внутри реактора
        corePaint.textSize = 9.5f * s
        corePaint.color = accentColor.copy(alpha = 0.90f).toArgb()
        drawContext.canvas.nativeCanvas.drawText("||-//", cx, cy + 25f * s, corePaint)
    }
}