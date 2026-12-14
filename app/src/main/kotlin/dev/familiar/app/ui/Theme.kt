package dev.familiar.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The look of the whole app in one place: "Hearthlight", a violet house-spirit with one
// amber spark. Screens never write a colour, a size of type or a corner radius themselves;
// they take them from MaterialTheme (colorScheme, typography) and from FamiliarTheme
// (the extra colours, the monospace style) and the Space / Radius / Motion constants.

// ---------------------------------------------------------------------------- colour

/** The colours of the character, which change between the awake violet and the asleep grey. */
@Immutable
data class FigureColors(
    val bodyTop: Color,
    val bodyBottom: Color,
    val tail: Color,
    val innerEar: Color,
    val asleepBody: Color,
    val asleepTail: Color,
    val asleepInnerEar: Color,
    val eye: Color,
    val pupil: Color,
    val workingIris: Color,
    /** Opacity of the primary-coloured glow at the centre of the stage behind the figure. */
    val glowAlpha: Float,
)

/** The colour roles Material 3 has no name for. Read them with [FamiliarTheme.colors]. */
@Immutable
data class FamiliarColors(
    val dark: Boolean,
    /** The spark and small dots. Never used for text. */
    val ember: Color,
    val emberContainer: Color,
    val onEmberContainer: Color,
    val success: Color,
    /** For a tick drawn on top of [success]. */
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val figure: FigureColors,
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF5747D1),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE6E1FF),
    onPrimaryContainer = Color(0xFF1E1466),
    inversePrimary = Color(0xFFB3A9FF),
    // One accent only: the second and third accents are the first.
    secondary = Color(0xFF5747D1),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE6E1FF),
    onSecondaryContainer = Color(0xFF1E1466),
    tertiary = Color(0xFF5747D1),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE6E1FF),
    onTertiaryContainer = Color(0xFF1E1466),
    background = Color(0xFFFBF9FF),
    onBackground = Color(0xFF1B1730),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1B1730),
    surfaceVariant = Color(0xFFF3F0FA),
    onSurfaceVariant = Color(0xFF5D5873),
    // Nothing in the app is raised, so nothing should be tinted for elevation.
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFF1B1730),
    inverseOnSurface = Color(0xFFECE9F7),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFBE4E2),
    onErrorContainer = Color(0xFF5F1410),
    outline = Color(0xFFC9C4D8),
    outlineVariant = Color(0xFFE3DFEE),
    scrim = Color(0x661B1730),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFEAE6F5),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F0FA),
    surfaceContainer = Color(0xFFF3F0FA),
    surfaceContainerHigh = Color(0xFFEAE6F5),
    surfaceContainerHighest = Color(0xFFEAE6F5),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFB3A9FF),
    onPrimary = Color(0xFF1E1466),
    primaryContainer = Color(0xFF3A2F8F),
    onPrimaryContainer = Color(0xFFE6E1FF),
    inversePrimary = Color(0xFF5747D1),
    secondary = Color(0xFFB3A9FF),
    onSecondary = Color(0xFF1E1466),
    secondaryContainer = Color(0xFF3A2F8F),
    onSecondaryContainer = Color(0xFFE6E1FF),
    tertiary = Color(0xFFB3A9FF),
    onTertiary = Color(0xFF1E1466),
    tertiaryContainer = Color(0xFF3A2F8F),
    onTertiaryContainer = Color(0xFFE6E1FF),
    background = Color(0xFF14121C),
    onBackground = Color(0xFFECE9F7),
    surface = Color(0xFF1D1A29),
    onSurface = Color(0xFFECE9F7),
    surfaceVariant = Color(0xFF262335),
    onSurfaceVariant = Color(0xFFACA7C2),
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFFECE9F7),
    inverseOnSurface = Color(0xFF1B1730),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF5F1410),
    errorContainer = Color(0xFF5F1410),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF4A4660),
    outlineVariant = Color(0xFF35314A),
    scrim = Color(0x99000000),
    surfaceBright = Color(0xFF302C42),
    surfaceDim = Color(0xFF14121C),
    surfaceContainerLowest = Color(0xFF14121C),
    surfaceContainerLow = Color(0xFF1D1A29),
    surfaceContainer = Color(0xFF262335),
    surfaceContainerHigh = Color(0xFF302C42),
    surfaceContainerHighest = Color(0xFF302C42),
)

private val LightExtras = FamiliarColors(
    dark = false,
    ember = Color(0xFFFFB347),
    emberContainer = Color(0xFFFFEFD6),
    onEmberContainer = Color(0xFF5C3500),
    success = Color(0xFF1F7A4D),
    onSuccess = Color(0xFFFFFFFF),
    successContainer = Color(0xFFDDF3E6),
    onSuccessContainer = Color(0xFF0E3D26),
    warning = Color(0xFF9A5B00),
    warningContainer = Color(0xFFFFEBCC),
    onWarningContainer = Color(0xFF4A2C00),
    figure = FigureColors(
        bodyTop = Color(0xFF7B6CF0),
        bodyBottom = Color(0xFF6C5CE7),
        tail = Color(0xFF5747D1),
        innerEar = Color(0xFF4A3CB8),
        asleepBody = Color(0xFF8A86A3),
        asleepTail = Color(0xFF7A7692),
        asleepInnerEar = Color(0xFF6F6B88),
        eye = Color(0xFFFFFFFF),
        pupil = Color(0xFF1B1730),
        workingIris = Color(0xFFFFD27A),
        glowAlpha = 0.10f,
    ),
)

private val DarkExtras = FamiliarColors(
    dark = true,
    ember = Color(0xFFFFB347),
    emberContainer = Color(0xFF4A3210),
    onEmberContainer = Color(0xFFFFDDA8),
    success = Color(0xFF6FD6A0),
    onSuccess = Color(0xFF0E3D26),
    successContainer = Color(0xFF12402A),
    onSuccessContainer = Color(0xFFBFF0D4),
    warning = Color(0xFFFFB95C),
    warningContainer = Color(0xFF4A3210),
    onWarningContainer = Color(0xFFFFDDA8),
    figure = FigureColors(
        bodyTop = Color(0xFFA195FF),
        bodyBottom = Color(0xFF9385FF),
        tail = Color(0xFF7A6AF2),
        innerEar = Color(0xFF6656E0),
        asleepBody = Color(0xFF77738F),
        asleepTail = Color(0xFF65617C),
        asleepInnerEar = Color(0xFF5A566F),
        eye = Color(0xFFFFFFFF),
        pupil = Color(0xFF1B1730),
        workingIris = Color(0xFFFFD27A),
        glowAlpha = 0.16f,
    ),
)

private val LocalFamiliarColors = staticCompositionLocalOf { LightExtras }

// ------------------------------------------------------------------------------ type

// System fonts only: a serif for the voice of the app (headlines), the default sans
// for everything you read or press, monospace for things you copy.

private fun serif(size: Int, line: Int, tracking: Double = 0.0) = TextStyle(
    fontFamily = FontFamily.Serif,
    fontWeight = FontWeight.Normal,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.sp,
)

private fun sans(size: Int, line: Int, weight: FontWeight, tracking: Double) = TextStyle(
    fontFamily = FontFamily.Default,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.sp,
)

private val FamiliarTypography = Typography(
    // The spec's styles.
    displaySmall = serif(34, 40, -0.25),
    headlineMedium = serif(28, 34),
    headlineSmall = serif(24, 30),
    titleMedium = sans(16, 24, FontWeight.SemiBold, 0.1),
    bodyLarge = sans(16, 24, FontWeight.Normal, 0.2),
    bodyMedium = sans(14, 20, FontWeight.Normal, 0.2),
    labelLarge = sans(15, 20, FontWeight.SemiBold, 0.1),
    labelMedium = sans(12, 16, FontWeight.SemiBold, 0.4),
    // The rest of Material's scale, kept in the same two voices so that a component
    // falling back to one of them (a dialog title, a text field label) still belongs.
    displayLarge = serif(45, 52, -0.25),
    displayMedium = serif(40, 46, -0.25),
    headlineLarge = serif(32, 38),
    titleLarge = serif(20, 28),
    titleSmall = sans(14, 20, FontWeight.SemiBold, 0.1),
    bodySmall = sans(12, 16, FontWeight.Normal, 0.3),
    labelSmall = sans(11, 16, FontWeight.SemiBold, 0.4),
)

private val MonoStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Normal,
    fontSize = 13.sp,
    lineHeight = 20.sp,
    letterSpacing = 0.sp,
)

private val QuoteStyle = TextStyle(
    fontFamily = FontFamily.Serif,
    fontStyle = FontStyle.Italic,
    fontWeight = FontWeight.Normal,
    fontSize = 16.sp,
    lineHeight = 24.sp,
)

// --------------------------------------------------------------- space, shape, motion

/** The only distances the layouts use, in dp. */
object Space {
    val xxs = 4.dp
    val xs = 8.dp
    val s = 12.dp
    val m = 16.dp
    val l = 24.dp
    val xl = 32.dp
    val xxl = 48.dp

    /** Padding at the left and right edge of every screen. */
    val screen = 24.dp

    /** Between two cards. */
    val cards = 12.dp

    /** Inside a card or a well. */
    val card = 20.dp

    /** Between two sections of a screen. */
    val section = 32.dp

    /** Content never grows wider than this; on a tablet it sits centred. */
    val maxWidth = 560.dp

    /** Nothing you can press is smaller than this. */
    val touch = 48.dp
}

/** Corner shapes. Buttons are full pills (CircleShape) and are not listed here. */
object Radius {
    val card = RoundedCornerShape(24.dp)

    /** Wells, link boxes, banners and status pills. */
    val well = RoundedCornerShape(16.dp)
    val chip = RoundedCornerShape(10.dp)
    val dialog = RoundedCornerShape(28.dp)
}

/** Durations in milliseconds. Use FastOutSlowInEasing with all of them. */
object Motion {
    const val QUICK = 150
    const val STANDARD = 300
    const val GENTLE = 600
}

private val FamiliarShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * False when the owner has turned animations off in Android's settings. Then nothing
 * loops, the figure holds a still pose, and screen changes are plain fades.
 */
val LocalAnimations = compositionLocalOf { true }

/** False while the app is not in front. Looping animation stops then, and picks up where it was. */
val LocalResumed = compositionLocalOf { true }

// ----------------------------------------------------------------------------- theme

/** Wraps the whole app. Follows the phone's light or dark setting; never uses wallpaper colours. */
@Composable
fun FamiliarTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalFamiliarColors provides if (dark) DarkExtras else LightExtras) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            typography = FamiliarTypography,
            shapes = FamiliarShapes,
            content = content,
        )
    }
}

/** What the theme has beyond Material's own: `FamiliarTheme.colors.ember`, `FamiliarTheme.mono`. */
object FamiliarTheme {
    val colors: FamiliarColors
        @Composable
        @ReadOnlyComposable
        get() = LocalFamiliarColors.current

    /** For the link and for commands: 13sp monospace. */
    val mono: TextStyle get() = MonoStyle

    /** For the sentence to say to Claude: 16sp serif italic. */
    val quote: TextStyle get() = QuoteStyle
}

// ------------------------------------------------------------------------------ tones

/** A pair of background and text colours with a meaning, for chips, banners and icon circles. */
enum class Tone { Neutral, Violet, Ember, Success, Warning, Error }

/** The background colour of this tone. */
@Composable
@ReadOnlyComposable
fun Tone.container(): Color = when (this) {
    Tone.Neutral -> MaterialTheme.colorScheme.surfaceContainer
    Tone.Violet -> MaterialTheme.colorScheme.primaryContainer
    Tone.Ember -> FamiliarTheme.colors.emberContainer
    Tone.Success -> FamiliarTheme.colors.successContainer
    Tone.Warning -> FamiliarTheme.colors.warningContainer
    Tone.Error -> MaterialTheme.colorScheme.errorContainer
}

/** The colour of text and icons drawn on [container]. */
@Composable
@ReadOnlyComposable
fun Tone.content(): Color = when (this) {
    Tone.Neutral -> MaterialTheme.colorScheme.onSurfaceVariant
    Tone.Violet -> MaterialTheme.colorScheme.onPrimaryContainer
    Tone.Ember -> FamiliarTheme.colors.onEmberContainer
    Tone.Success -> FamiliarTheme.colors.onSuccessContainer
    Tone.Warning -> FamiliarTheme.colors.onWarningContainer
    Tone.Error -> MaterialTheme.colorScheme.onErrorContainer
}
