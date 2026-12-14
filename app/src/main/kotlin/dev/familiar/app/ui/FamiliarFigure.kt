package dev.familiar.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * How the familiar looks, which is also the truth about the link:
 * Asleep = Claude cannot reach the phone (grey, eyes closed, no spark);
 * Curious = being set up (violet, looking down at the page);
 * Awake = reachable and idle (spark bobbing above its head);
 * Working = Claude is acting now (amber eyes follow the spark round the body);
 * Paused = the owner stopped it (eyes closed, a pause mark, perfectly still);
 * Celebrate = a one-off hop with a star burst, after which it shows the `settle` mood.
 */
enum class Mood { Asleep, Curious, Awake, Working, Paused, Celebrate }

/**
 * The character, drawn in one Canvas on a 200 x 200 grid scaled to [size]. Nothing is
 * clipped: the glow and the orbiting spark reach a little outside the box on purpose.
 *
 * It moves by itself (breathing, blinking, the spark) and animates every change of
 * [mood]. With animations turned off in Android's settings it holds a still pose, and
 * while the app is not in front the looping motion stops.
 *
 * @param settle the mood to show once a [Mood.Celebrate] has played.
 * @param celebrateKey change it to play the celebration (hop, happy eyes, star burst,
 *   one haptic tick) on top of the current mood, without changing the mood.
 * @param hopKey change it to play the small hop (hop and happy eyes, no stars, no haptic),
 *   for when an ability turns on.
 * @param twitchKey change it to twitch an ear; pass the id of the newest feed entry.
 * @param tappable when true, a tap makes it blink and twitch an ear (Home only).
 * @param still a frozen pose with no motion at all, for small sizes such as the 48dp strip.
 * @param glow draws the soft stage glow behind it; turn it off in rows and strips, where
 *   the glow would spill over the neighbours.
 * @param description what a screen reader says for it; null hides it from screen readers.
 */
@Composable
fun FamiliarFigure(
    mood: Mood,
    size: Dp,
    modifier: Modifier = Modifier,
    settle: Mood = Mood.Awake,
    celebrateKey: Int = 0,
    hopKey: Int = 0,
    twitchKey: Long = 0L,
    tappable: Boolean = false,
    still: Boolean = false,
    glow: Boolean = true,
    description: String? = null,
) {
    val palette = FamiliarTheme.colors.figure
    val ember = FamiliarTheme.colors.ember
    val glowColor = MaterialTheme.colorScheme.primary.copy(alpha = palette.glowAlpha)
    val shadowColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val haptics = LocalHapticFeedback.current

    // "animated" is the owner's choice (Android's animation setting); "running" also
    // needs the app to be in front, so nothing loops in the background.
    val animated = LocalAnimations.current && !still
    val running = animated && LocalResumed.current

    // What to look like underneath any celebration.
    val shown = if (mood == Mood.Celebrate) (if (settle == Mood.Celebrate) Mood.Awake else settle) else mood
    val asleep = shown == Mood.Asleep
    val eyesOpen = shown == Mood.Curious || shown == Mood.Awake || shown == Mood.Working
    val working = shown == Mood.Working
    val wantsSpark = shown == Mood.Awake || shown == Mood.Working

    // ---------------------------------------------------------------- slow changes

    // Colour floods in or drains out over 600 ms when it wakes or falls asleep.
    val colorFade = remember { tween<Color>(Motion.GENTLE, easing = FastOutSlowInEasing) }
    val bodyTop = animateColorAsState(if (asleep) palette.asleepBody else palette.bodyTop, colorFade, label = "bodyTop")
    val bodyBottom = animateColorAsState(if (asleep) palette.asleepBody else palette.bodyBottom, colorFade, label = "bodyBottom")
    val tailColor = animateColorAsState(if (asleep) palette.asleepTail else palette.tail, colorFade, label = "tail")
    val innerEar = animateColorAsState(if (asleep) palette.asleepInnerEar else palette.innerEar, colorFade, label = "innerEar")

    // The eyes turn amber while it works for Claude.
    val iris = animateFloatAsState(if (working) 1f else 0f, tween(Motion.STANDARD), label = "iris")
    // 0 = the spark sits above the head, 1 = it circles the body.
    val orbit = animateFloatAsState(if (working) 1f else 0f, tween(Motion.GENTLE, easing = FastOutSlowInEasing), label = "orbit")
    val pauseMark = animateFloatAsState(if (shown == Mood.Paused) 1f else 0f, tween(Motion.STANDARD), label = "pauseMark")
    // On the setup pages it leans a little and looks down at what you are reading.
    val tilt = animateFloatAsState(if (shown == Mood.Curious) 4f else 0f, tween(Motion.GENTLE, easing = FastOutSlowInEasing), label = "tilt")
    val lookDown = animateFloatAsState(if (shown == Mood.Curious) 3f else 0f, tween(Motion.STANDARD), label = "lookDown")
    val breathDepth = animateFloatAsState(
        when {
            !animated || shown == Mood.Paused -> 0f
            asleep -> 0.04f
            else -> 0.025f
        },
        tween(Motion.GENTLE),
        label = "breathDepth",
    )
    val breathMillis = when (shown) {
        Mood.Asleep -> 4800f
        Mood.Working -> 2400f
        Mood.Paused -> 0f
        else -> 3200f
    }

    // ------------------------------------------------------------------ one-shots

    // Each of these is driven by exactly one effect below, so two animations never
    // fight over the same value.
    val eye = remember { Animatable(if (eyesOpen) 1f else 0f) }   // 0 closed .. 1 open
    val blink = remember { Animatable(1f) }                       // 1 open .. 0 shut
    val twitch = remember { Animatable(0f) }                      // 0 .. 1 = ear turned 8 degrees
    val hop = remember { Animatable(0f) }                         // upward offset in grid units (negative = up)
    val burst = remember { Animatable(1f) }                       // 0 .. 1 progress of the star burst; 1 = over
    val spark = remember { Animatable(if (wantsSpark && mood != Mood.Celebrate) 1f else 0f) }  // 0 gone .. 1 here

    var happy by remember { mutableStateOf(false) }
    // During a celebration the stars take the spark's place; it comes back when they fade.
    var sparkHeld by remember { mutableStateOf(mood == Mood.Celebrate) }
    // How the spark arrives: flying in from the top corner, or (after a celebration) fading in where it lives.
    var sparkFlies by remember { mutableStateOf(mood != Mood.Celebrate) }
    var sparkLeaving by remember { mutableStateOf(false) }

    // Requests for a blink or a twitch that come from inside (a tap, the eyes opening).
    var blinkAsk by remember { mutableStateOf(0) }
    var twitchAsk by remember { mutableStateOf(0) }

    // Eyes open and close with the mood. Opening them ends with one blink, as if waking.
    LaunchedEffect(eyesOpen) {
        val target = if (eyesOpen) 1f else 0f
        if (eye.value != target) {
            eye.animateTo(target, tween(250, easing = FastOutSlowInEasing))
            if (eyesOpen && animated) {
                delay(150)
                blinkAsk++
            }
        }
    }

    // Blinking: once when asked, and by itself every few seconds while it is awake.
    val blinksDone = remember { intArrayOf(0) }
    LaunchedEffect(running, eyesOpen, blinkAsk) {
        if (!eyesOpen) {
            blink.snapTo(1f)
            blinksDone[0] = blinkAsk
            return@LaunchedEffect
        }
        if (blinksDone[0] != blinkAsk) {
            blinksDone[0] = blinkAsk
            if (animated) blinkOnce(blink)
        }
        blink.snapTo(1f)
        if (!running) return@LaunchedEffect
        while (true) {
            delay(Random.nextLong(3000L, 5501L))
            blinkOnce(blink)
        }
    }

    // Ear twitch: for each new line in the feed, and on a tap. Not for the values the
    // keys had when the figure first appeared.
    val twitchesDone = remember { arrayOf<Any>(twitchKey, 0) }
    LaunchedEffect(twitchKey, twitchAsk) {
        val fresh = twitchesDone[0] != twitchKey || twitchesDone[1] != twitchAsk
        twitchesDone[0] = twitchKey
        twitchesDone[1] = twitchAsk
        if (fresh && animated) {
            twitch.animateTo(1f, tween(120, easing = FastOutSlowInEasing))
            twitch.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
        }
    }

    // Celebration and small hop. The keys are compared after each composition and turned
    // into a "play" count, so the effect below restarts only for a new request and never
    // because the mood underneath changed halfway through.
    val keysSeen = remember { intArrayOf(celebrateKey, hopKey, 0) }
    val playFull = remember { booleanArrayOf(false) }
    var plays by remember { mutableStateOf(0) }
    SideEffect {
        val celebrating = mood == Mood.Celebrate
        val full = celebrateKey != keysSeen[0] || (celebrating && keysSeen[2] == 0)
        val small = hopKey != keysSeen[1]
        keysSeen[0] = celebrateKey
        keysSeen[1] = hopKey
        keysSeen[2] = if (celebrating) 1 else 0
        if (full || small) {
            playFull[0] = full
            plays++
        }
    }
    LaunchedEffect(plays) {
        if (plays == 0) return@LaunchedEffect
        val full = playFull[0]
        happy = true
        if (full) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            sparkFlies = false
            sparkHeld = true
        }
        if (animated) {
            launch {
                hop.animateTo(-14f, tween(140, easing = FastOutSlowInEasing))
                hop.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 300f))
            }
            if (full) {
                launch {
                    burst.snapTo(0f)
                    burst.animateTo(1f, tween(700, easing = LinearOutSlowInEasing))
                }
            }
        }
        if (full) {
            // 700 ms of stars, then the spark fades in while the eyes are still smiling.
            delay(700)
            sparkHeld = false
            delay(500)
            happy = false
            delay(200)
            sparkFlies = true
        } else {
            delay(900)
            happy = false
        }
    }

    // The spark arrives when Claude can reach the phone and leaves when it cannot.
    val showSpark = wantsSpark && !sparkHeld
    LaunchedEffect(showSpark) {
        if (showSpark) {
            if (spark.value < 1f) {
                sparkLeaving = false
                spark.animateTo(1f, tween(if (sparkFlies) Motion.GENTLE else 500, easing = FastOutSlowInEasing))
            }
        } else if (spark.value > 0f) {
            if (sparkHeld) {
                spark.snapTo(0f)
            } else {
                sparkLeaving = true
                spark.animateTo(0f, tween(Motion.STANDARD))
                sparkLeaving = false
            }
        }
    }

    // -------------------------------------------------------------- looping motion

    // One frame clock moves everything that loops: breathing, the bobbing and pulsing
    // spark, and the orbit. Phases are added up frame by frame, so changing speed with
    // the mood never makes anything jump, and stopping the clock freezes the pose.
    val clock = remember { FigureClock() }
    val workingNow by rememberUpdatedState(working)
    val breathMillisNow by rememberUpdatedState(breathMillis)
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                // A long gap (the app was in the background) must not fast-forward the pose.
                val passed = ((now - last) / 1_000_000f).coerceIn(0f, 64f)
                last = now
                if (breathMillisNow > 0f) clock.breath = (clock.breath + passed / breathMillisNow) % 2f
                clock.bob = (clock.bob + passed / 4800f * TWO_PI) % TWO_PI
                clock.pulse = (clock.pulse + passed / 2400f * TWO_PI) % TWO_PI
                // Keep circling until the spark has slid all the way home, then wait at the top.
                if (workingNow || orbit.value > 0.01f) {
                    clock.theta = (clock.theta + passed / 2600f * 360f) % 360f
                } else {
                    clock.theta = ORBIT_START
                }
                clock.frame.longValue = now
            }
        }
    }

    // ------------------------------------------------------------------- drawing

    val paths = remember { FigurePaths() }

    var box = modifier.size(size)
    box = if (description != null) {
        box.semantics { contentDescription = description }
    } else {
        box.clearAndSetSemantics { }
    }
    if (tappable) {
        box = box.pointerInput(Unit) {
            detectTapGestures(onTap = {
                blinkAsk++
                twitchAsk++
            })
        }
    }

    Canvas(box) {
        // Reading the frame counter here makes the canvas redraw on every tick of the
        // clock without recomposing anything.
        clock.frame.longValue

        val unit = this.size.width / 200f
        val orbitMix = orbit.value
        val theta = Math.toRadians((if (animated) clock.theta else STILL_THETA).toDouble())
        val orbitX = cos(theta).toFloat()
        val orbitY = sin(theta).toFloat()

        scale(scaleX = unit, scaleY = unit, pivot = Offset.Zero) {
            // 0: stage glow
            if (glow) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glowColor, glowColor.copy(alpha = 0f)),
                        center = GLOW_CENTRE,
                        radius = 160f,
                    ),
                    radius = 160f,
                    center = GLOW_CENTRE,
                )
            }
            // 1: ground shadow (stays on the ground when the figure hops)
            drawOval(color = shadowColor, topLeft = Offset(54f, 176f), size = Size(92f, 10f))

            val hopBy = hop.value
            val tiltBy = tilt.value
            val triangle = if (clock.breath <= 1f) clock.breath else 2f - clock.breath
            val breath = 1f + breathDepth.value * FastOutSlowInEasing.transform(triangle)

            // 2: tail (hops and tilts with the body but does not breathe)
            withTransform({
                translate(left = 0f, top = hopBy)
                rotate(degrees = tiltBy, pivot = FEET)
            }) {
                drawPath(path = paths.tail, color = tailColor.value, style = TAIL_STROKE)
            }

            // 3 to 10: ears, body and face, breathing from the feet up
            withTransform({
                translate(left = 0f, top = hopBy)
                rotate(degrees = tiltBy, pivot = FEET)
                scale(scaleX = 1f, scaleY = breath, pivot = FEET)
            }) {
                val earTurn = -8f * twitch.value
                drawPath(path = paths.leftEar, color = bodyTop.value)
                rotate(degrees = earTurn, pivot = EAR_PIVOT) {
                    drawPath(path = paths.rightEar, color = bodyTop.value)
                }
                drawPath(
                    path = paths.body,
                    brush = Brush.verticalGradient(
                        colors = listOf(bodyTop.value, bodyBottom.value),
                        startY = 62f,
                        endY = 176f,
                    ),
                )
                drawPath(path = paths.leftInnerEar, color = innerEar.value)
                rotate(degrees = earTurn, pivot = EAR_PIVOT) {
                    drawPath(path = paths.rightInnerEar, color = innerEar.value)
                }

                // 7 to 9: eyes
                val open = eye.value
                if (happy) {
                    drawPath(path = paths.leftHappy, color = palette.eye, style = EYE_STROKE)
                    drawPath(path = paths.rightHappy, color = palette.eye, style = EYE_STROKE)
                } else if (open < 0.05f) {
                    drawPath(path = paths.leftClosed, color = palette.eye, alpha = 0.9f, style = EYE_STROKE)
                    drawPath(path = paths.rightClosed, color = palette.eye, alpha = 0.9f, style = EYE_STROKE)
                } else {
                    val ry = 1f + 10f * open * blink.value
                    val eyeColor = lerp(palette.eye, palette.workingIris, iris.value)
                    // Pupils look down on the setup pages and follow the spark while working.
                    val px = 3f * orbitX * orbitMix
                    val py = lookDown.value * (1f - orbitMix) + 2f * orbitY * orbitMix
                    for (cx in EYE_CENTRES) {
                        drawOval(color = eyeColor, topLeft = Offset(cx - 9f, 118f - ry), size = Size(18f, ry * 2f))
                        if (ry >= 5f) {
                            drawCircle(color = palette.pupil, radius = 5.5f, center = Offset(cx + px, 119f + py))
                            drawCircle(color = palette.eye, radius = 1.8f, center = Offset(cx + 2f + px, 116f + py))
                        }
                    }
                }
                // 10: mouth
                drawPath(path = paths.mouth, color = palette.pupil, style = MOUTH_STROKE)
            }

            // 11 and 12: the spark, its halo, and its trail while it circles
            val here = spark.value
            if (here > 0f) {
                val pulse = (sin(clock.pulse) + 1f) / 2f
                val home = Offset(100f, 30f + sin(clock.bob) * 3f * (1f - orbitMix))
                val circling = Offset(100f + 80f * orbitX, 112f + 80f * orbitY)
                var at = lerp(home, circling, orbitMix)
                var alpha = here
                if (sparkLeaving) {
                    // Fades and sinks a little, like an ember going out.
                    at = Offset(at.x, at.y + 6f * (1f - here))
                } else if (sparkFlies && here < 1f) {
                    at = lerp(SPARK_ENTRY, at, here)
                    alpha = min(1f, here * 2f)
                }
                if (orbitMix > 0.01f) {
                    for (i in 0..2) {
                        val behind = theta - Math.toRadians(18.0 * (i + 1))
                        drawCircle(
                            color = ember,
                            radius = TRAIL_RADII[i],
                            center = Offset(100f + 80f * cos(behind).toFloat(), 112f + 80f * sin(behind).toFloat()),
                            alpha = TRAIL_ALPHAS[i] * orbitMix * alpha,
                        )
                    }
                }
                val halo = (0.12f + 0.12f * pulse) * (1f - orbitMix) * alpha
                if (halo > 0f) drawCircle(color = ember, radius = 14f, center = at, alpha = halo)
                val grow = 1f + (0.2f * pulse - 0.1f) * (1f - orbitMix)
                withTransform({
                    translate(left = at.x - SPARK_HOME.x, top = at.y - SPARK_HOME.y)
                    scale(scaleX = grow, scaleY = grow, pivot = SPARK_HOME)
                }) {
                    drawPath(path = paths.spark, color = ember, alpha = alpha)
                }
            }

            // 12p: the pause mark, where the spark was
            val paused = pauseMark.value
            if (paused > 0f) {
                drawRoundRect(color = ember, topLeft = Offset(93f, 21f), size = PAUSE_BAR, cornerRadius = PAUSE_CORNER, alpha = paused)
                drawRoundRect(color = ember, topLeft = Offset(102f, 21f), size = PAUSE_BAR, cornerRadius = PAUSE_CORNER, alpha = paused)
            }

            // The star burst of a celebration: eight small sparks flying out from above the head.
            val flown = burst.value
            if (flown < 1f) {
                for (i in 0 until 8) {
                    val angle = Math.toRadians(45.0 * i)
                    val reach = 24f * flown
                    withTransform({
                        translate(left = reach * cos(angle).toFloat(), top = reach * sin(angle).toFloat())
                        scale(scaleX = 0.4f, scaleY = 0.4f, pivot = SPARK_HOME)
                    }) {
                        drawPath(path = paths.spark, color = ember, alpha = 1f - flown)
                    }
                }
            }
        }
    }
}

/** Shuts the eyes in 80 ms and opens them in 120 ms. */
private suspend fun blinkOnce(blink: Animatable<Float, *>) {
    blink.animateTo(0f, tween(80))
    blink.animateTo(1f, tween(120))
}

/** The phases of everything that loops, advanced once a frame. Plain fields: only [frame] is observed. */
private class FigureClock {
    /** 0..2: rising for the first half, falling for the second. */
    var breath = 0f
    var bob = 0f
    var pulse = 0f

    /** Where the spark is on its circle, in degrees; it starts straight above the head. */
    var theta = ORBIT_START
    val frame = mutableLongStateOf(0L)
}

/** The outlines from the design, parsed once. Coordinates are on the 200 x 200 grid. */
private class FigurePaths {
    val tail = path("M150,158 C174,160 180,136 165,128")
    val leftEar = path("M60,98 L57,50 Q57,44 62,47 L96,66 Z")
    val rightEar = path("M140,98 L143,50 Q143,44 138,47 L104,66 Z")
    val body = path("M46,146 C46,98 68,62 100,62 C132,62 154,98 154,146 C154,168 137,176 100,176 C63,176 46,168 46,146 Z")
    val leftInnerEar = path("M65,84 L63,59 L81,69 Z")
    val rightInnerEar = path("M135,84 L137,59 L119,69 Z")
    val mouth = path("M95,135 Q100,139 105,135")
    val leftClosed = path("M71,119 Q80,126 89,119")
    val rightClosed = path("M111,119 Q120,126 129,119")
    val leftHappy = path("M71,121 Q80,112 89,121")
    val rightHappy = path("M111,121 Q120,112 129,121")
    val spark = path("M100,20 Q100,30 110,30 Q100,30 100,40 Q100,30 90,30 Q100,30 100,20 Z")

    private fun path(data: String): Path = PathParser().parsePathString(data).toPath()
}

private const val TWO_PI = 6.2831855f

/** The top of the circle, right above the spark's home, so starting to circle is seamless. */
private const val ORBIT_START = -90f

/** Where the spark rests on its circle when animations are off. */
private const val STILL_THETA = -45f

private val GLOW_CENTRE = Offset(100f, 110f)

/** The point the figure stands on: it breathes, tilts and hops about this. */
private val FEET = Offset(100f, 176f)
private val EAR_PIVOT = Offset(122f, 82f)
private val SPARK_HOME = Offset(100f, 30f)
private val SPARK_ENTRY = Offset(180f, 6f)
private val EYE_CENTRES = floatArrayOf(80f, 120f)
private val TRAIL_RADII = floatArrayOf(3f, 2.2f, 1.5f)
private val TRAIL_ALPHAS = floatArrayOf(0.6f, 0.4f, 0.2f)
private val PAUSE_BAR = Size(5f, 18f)
private val PAUSE_CORNER = CornerRadius(2.5f, 2.5f)
private val TAIL_STROKE = Stroke(width = 10f, cap = StrokeCap.Round)
private val EYE_STROKE = Stroke(width = 3.5f, cap = StrokeCap.Round)
private val MOUTH_STROKE = Stroke(width = 2.5f, cap = StrokeCap.Round)
