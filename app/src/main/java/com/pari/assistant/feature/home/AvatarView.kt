package com.pari.assistant.feature.home

import android.annotation.SuppressLint
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.pari.assistant.core.gemini.LiveSessionState
import com.pari.assistant.core.settings.AvatarCharacter
import com.pari.assistant.ui.theme.PariColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Reusable layered PNG sprite bundle per character (cached cleanly via Compose remember).
 */
private data class CharacterSprites(
    val body: ImageBitmap,
    val eyesOpen: ImageBitmap,
    val eyesClosed: ImageBitmap,
    val eyesWide: ImageBitmap,
    val browsNeutral: ImageBitmap,
    val browsHappy: ImageBitmap,
    val browsSad: ImageBitmap,
    val mouthClosed: ImageBitmap,
    val mouthSmall: ImageBitmap,
    val mouthMedium: ImageBitmap,
    val mouthWide: ImageBitmap,
    val mouthRounded: ImageBitmap,
    val mouthSmile: ImageBitmap,
    val blush: ImageBitmap,
)

@SuppressLint("DiscouragedApi")
@Composable
private fun rememberCharacterSprites(character: AvatarCharacter): CharacterSprites {
    val context = LocalContext.current
    val pkg = context.packageName
    fun resId(layer: String): Int =
        context.resources.getIdentifier("pari_${character.id}_$layer", "drawable", pkg)

    val body = ImageBitmap.imageResource(resId("body"))
    val eyesOpen = ImageBitmap.imageResource(resId("eyes_open"))
    val eyesClosed = ImageBitmap.imageResource(resId("eyes_closed"))
    val eyesWide = ImageBitmap.imageResource(resId("eyes_wide"))
    val browsNeutral = ImageBitmap.imageResource(resId("brows_neutral"))
    val browsHappy = ImageBitmap.imageResource(resId("brows_happy"))
    val browsSad = ImageBitmap.imageResource(resId("brows_sad"))
    val mouthClosed = ImageBitmap.imageResource(resId("mouth_closed"))
    val mouthSmall = ImageBitmap.imageResource(resId("mouth_small"))
    val mouthMedium = ImageBitmap.imageResource(resId("mouth_medium"))
    val mouthWide = ImageBitmap.imageResource(resId("mouth_wide"))
    val mouthRounded = ImageBitmap.imageResource(resId("mouth_rounded"))
    val mouthSmile = ImageBitmap.imageResource(resId("mouth_smile"))
    val blush = ImageBitmap.imageResource(resId("blush"))

    return remember(character) {
        CharacterSprites(
            body = body,
            eyesOpen = eyesOpen,
            eyesClosed = eyesClosed,
            eyesWide = eyesWide,
            browsNeutral = browsNeutral,
            browsHappy = browsHappy,
            browsSad = browsSad,
            mouthClosed = mouthClosed,
            mouthSmall = mouthSmall,
            mouthMedium = mouthMedium,
            mouthWide = mouthWide,
            mouthRounded = mouthRounded,
            mouthSmile = mouthSmile,
            blush = blush,
        )
    }
}

/**
 * Full-bleed slow-drifting background gradient (20s linear loop) + soft bokeh particles.
 */
@Composable
fun AnimatedPariBackground(
    state: LiveSessionState,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "bg_drift")
    val drift by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 20_000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "bg_phase",
    )

    val particles = remember {
        List(18) { idx ->
            Triple(
                (idx * 0.173f) % 1f,
                (idx * 0.291f) % 1f,
                8f + (idx % 5) * 6f,
            )
        }
    }

    val topGlowColor by animateColorAsState(
        targetValue = when (state) {
            LiveSessionState.ERROR -> Color(0xFF3E1023)
            LiveSessionState.OFFLINE -> Color(0xFF141319)
            LiveSessionState.LISTENING -> Color(0xFF281755)
            LiveSessionState.SPEAKING -> Color(0xFF35144B)
            else -> PariColors.BgMid
        },
        animationSpec = tween(250),
        label = "bg_top_glow",
    )

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val yShift = drift * h * 0.18f
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(PariColors.Bg, topGlowColor, PariColors.BgBlush, PariColors.Bg),
                startY = -yShift,
                endY = h + yShift * 0.5f,
            ),
        )
        // Ambient radial aurora behind avatar
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(PariColors.Primary.copy(alpha = 0.22f), Color.Transparent),
                center = Offset(w * (0.35f + drift * 0.3f), h * 0.38f),
                radius = w * 0.72f,
            ),
            radius = w * 0.72f,
            center = Offset(w * (0.35f + drift * 0.3f), h * 0.38f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(PariColors.Accent.copy(alpha = 0.16f), Color.Transparent),
                center = Offset(w * (0.72f - drift * 0.25f), h * 0.55f),
                radius = w * 0.58f,
            ),
            radius = w * 0.58f,
            center = Offset(w * (0.72f - drift * 0.25f), h * 0.55f),
        )
        // Soft bokeh particles
        particles.forEachIndexed { idx, (px, py, radius) ->
            val phase = drift * 2f * PI.toFloat() + idx
            val cx = w * px + cos(phase) * 18f
            val cy = h * ((py - drift * 0.08f + 1f) % 1f)
            val alpha = 0.05f + 0.08f * (0.5f + 0.5f * sin(phase))
            drawCircle(
                color = if (idx % 2 == 0) PariColors.Accent.copy(alpha = alpha) else PariColors.Primary.copy(alpha = alpha),
                radius = radius,
                center = Offset(cx, cy),
            )
        }
    }
}

/**
 * Reusable layered anime avatar renderer used in both HomeScreen and Settings preview cards.
 * Supports all 6 distinct animated states, random 2.5-5s blinking, breathing scaleY, hair sway,
 * low-latency lip-sync visemes, tap bounce, and smooth 150-250ms crossfades.
 */
@Composable
fun AvatarView(
    state: LiveSessionState,
    mouthFrame: MouthFrame,
    character: AvatarCharacter,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    contentDescriptionText: String = "Pari avatar",
    onTap: () -> Unit = {},
) {
    val sprites = rememberCharacterSprites(character)
    val scope = rememberCoroutineScope()
    val infinite = rememberInfiniteTransition(label = "avatar_idle")

    // Breathing sine (1.0 <-> 1.012)
    val breathScale by infinite.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.012f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3_400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breath",
    )

    // Slow hair sway / gentle head tilt
    val swayDeg by infinite.animateFloat(
        initialValue = -1.4f,
        targetValue = 1.4f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5_200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "sway",
    )

    // Thinking orbital ring angle
    val thinkingSpin by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "think_spin",
    )

    // Random blink every 2.5-5s
    var isBlinking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val rng = Random(System.currentTimeMillis())
        while (true) {
            delay(rng.nextLong(2_500L, 5_000L))
            isBlinking = true
            delay(130L)
            isBlinking = false
        }
    }

    // Tap bounce spring
    val bounceOffset = remember { Animatable(0f) }

    // State-driven target poses (spring crossfades, never hard cuts)
    val targetTilt = when (state) {
        LiveSessionState.LISTENING -> 4.2f
        LiveSessionState.THINKING -> -3.5f
        LiveSessionState.ERROR -> -2.5f
        else -> 0f
    }
    val headTilt by animateFloatAsState(
        targetValue = targetTilt,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.65f),
        label = "tilt",
    )

    val rimColor by animateColorAsState(
        targetValue = when (state) {
            LiveSessionState.LISTENING -> PariColors.Primary
            LiveSessionState.SPEAKING -> PariColors.Accent
            LiveSessionState.THINKING -> Color(0xFF91D7FF)
            LiveSessionState.ERROR -> PariColors.Danger
            LiveSessionState.OFFLINE -> Color(0xFF625E6B)
            else -> Color(character.accentHex).copy(alpha = 0.55f)
        },
        animationSpec = tween(220),
        label = "rim_color",
    )

    val rimAlpha by animateFloatAsState(
        targetValue = when (state) {
            LiveSessionState.LISTENING -> 0.55f
            LiveSessionState.SPEAKING -> 0.52f + mouthFrame.openness * 0.28f
            LiveSessionState.ERROR -> 0.65f
            LiveSessionState.OFFLINE -> 0.12f
            else -> 0.22f
        },
        animationSpec = tween(180),
        label = "rim_alpha",
    )

    val blushAlpha by animateFloatAsState(
        targetValue = when (state) {
            LiveSessionState.SPEAKING -> 0.65f + mouthFrame.openness * 0.35f
            LiveSessionState.LISTENING -> 0.55f
            LiveSessionState.ERROR -> 0.15f
            LiveSessionState.OFFLINE -> 0.05f
            else -> 0.38f
        },
        animationSpec = tween(200),
        label = "blush_alpha",
    )

    val saturation by animateFloatAsState(
        targetValue = if (state == LiveSessionState.OFFLINE) 0.2f else 1f,
        animationSpec = tween(250),
        label = "sat",
    )

    val colorFilter = remember(saturation) {
        if (saturation < 0.99f) {
            ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(saturation) })
        } else null
    }

    val speakBounce = if (state == LiveSessionState.SPEAKING) -mouthFrame.openness * 10f else 0f

    Box(
        modifier = modifier
            .semantics { contentDescription = contentDescriptionText }
            .then(
                if (interactive) {
                    Modifier.pointerInput(Unit) {
                        detectTapGestures {
                            scope.launch {
                                bounceOffset.animateTo(-26f, spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.45f))
                                bounceOffset.animateTo(0f, spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.5f))
                            }
                            onTap()
                        }
                    }
                } else Modifier,
            ),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val canvasW = size.width
            val canvasH = size.height
            val srcW = sprites.body.width
            val srcH = sprites.body.height
            val aspect = srcW.toFloat() / srcH.toFloat()

            // Anchor bottom-center so avatar rests cleanly behind the floating mic dock
            val drawH = canvasH
            val drawW = (drawH * aspect).coerceAtMost(canvasW * 1.15f)
            val finalH = drawW / aspect
            val dstLeft = ((canvasW - drawW) / 2f).roundToInt()
            val dstTop = (canvasH - finalH).roundToInt()
            val dstSize = IntSize(drawW.roundToInt(), finalH.roundToInt())
            val dstOffset = IntOffset(dstLeft, dstTop)

            // Soft character aura / rim glow behind sprite
            val haloCenter = Offset(canvasW / 2f, dstTop + finalH * 0.36f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(rimColor.copy(alpha = rimAlpha), Color.Transparent),
                    center = haloCenter,
                    radius = drawW * 0.72f,
                ),
                radius = drawW * 0.72f,
                center = haloCenter,
            )

            val pivot = Offset(canvasW / 2f, canvasH)
            val eyeShiftX = if (state == LiveSessionState.THINKING) 5f else 0f
            val eyeShiftY = if (state == LiveSessionState.THINKING) -6f else 0f

            translate(left = 0f, top = bounceOffset.value + speakBounce) {
                scale(scaleX = 1f, scaleY = breathScale, pivot = pivot) {
                    rotate(degrees = swayDeg * 0.55f + headTilt * 0.4f, pivot = pivot) {
                        // Body + hair + outfit
                        drawImage(
                            image = sprites.body,
                            dstOffset = dstOffset,
                            dstSize = dstSize,
                            colorFilter = colorFilter,
                        )
                        // Blush overlay
                        drawImage(
                            image = sprites.blush,
                            dstOffset = dstOffset,
                            dstSize = dstSize,
                            alpha = blushAlpha,
                            colorFilter = colorFilter,
                        )
                        // Eyes layer
                        val eyeBitmap = when {
                            isBlinking && state != LiveSessionState.LISTENING -> sprites.eyesClosed
                            state == LiveSessionState.LISTENING -> sprites.eyesWide
                            else -> sprites.eyesOpen
                        }
                        translate(left = eyeShiftX, top = eyeShiftY) {
                            drawImage(
                                image = eyeBitmap,
                                dstOffset = dstOffset,
                                dstSize = dstSize,
                                colorFilter = colorFilter,
                            )
                        }
                        // Eyebrows layer
                        val browBitmap = when (state) {
                            LiveSessionState.ERROR, LiveSessionState.OFFLINE -> sprites.browsSad
                            LiveSessionState.SPEAKING, LiveSessionState.LISTENING -> sprites.browsHappy
                            else -> sprites.browsNeutral
                        }
                        drawImage(
                            image = browBitmap,
                            dstOffset = dstOffset,
                            dstSize = dstSize,
                            colorFilter = colorFilter,
                        )
                        // Lip-sync mouth layer (6 visemes)
                        val mouthBitmap = when {
                            state == LiveSessionState.SPEAKING -> when (mouthFrame.viseme) {
                                Viseme.CLOSED -> sprites.mouthClosed
                                Viseme.SMALL -> sprites.mouthSmall
                                Viseme.MEDIUM -> sprites.mouthMedium
                                Viseme.WIDE -> sprites.mouthWide
                                Viseme.ROUNDED -> sprites.mouthRounded
                                Viseme.SMILE -> sprites.mouthSmile
                            }
                            state == LiveSessionState.LISTENING -> sprites.mouthSmile
                            state == LiveSessionState.THINKING -> sprites.mouthSmall
                            else -> sprites.mouthClosed
                        }
                        drawImage(
                            image = mouthBitmap,
                            dstOffset = dstOffset,
                            dstSize = dstSize,
                            colorFilter = colorFilter,
                        )
                    }
                }
            }

            // Thinking loading ring near upper-right of head
            if (state == LiveSessionState.THINKING || state == LiveSessionState.CONNECTING) {
                val ringCenter = Offset(dstLeft + drawW * 0.76f, dstTop + finalH * 0.16f)
                val ringSize = Size(drawW * 0.12f, drawW * 0.12f)
                rotate(degrees = thinkingSpin, pivot = ringCenter) {
                    drawArc(
                        color = PariColors.Accent,
                        startAngle = 0f,
                        sweepAngle = 220f,
                        useCenter = false,
                        topLeft = Offset(ringCenter.x - ringSize.width / 2f, ringCenter.y - ringSize.height / 2f),
                        size = ringSize,
                        style = Stroke(width = 6f, cap = StrokeCap.Round),
                    )
                }
            }
        }
    }
}
