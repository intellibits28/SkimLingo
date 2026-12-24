package ai.voxnexus.mt.demo.ui.theme

import ai.voxnexus.mt.demo.R
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Colour tokens in a bright Song-dynasty palette, after the mineral colours of "A Thousand Li of Rivers and
 * Mountains": a white rice-paper ground, ink text, malachite green for actions, azurite blue in the logo and
 * cinnabar used sparingly, for activity. The dark theme is a blue-black ink with the same accents lifted;
 * the app starts light and the user switches to dark in the app. Every text colour has a contrast of at least 4.5
 * with the surfaces it sits on.
 */
@Immutable
data class VoxColors(
    val dark: Boolean,
    /** page, status and navigation bars */
    val paper: Color,
    /** raised surface */
    val card: Color,
    /** hairline borders and dividers */
    val line: Color,
    /** secondary surface: swap button, disabled primary */
    val stone: Color,
    val ink: Color,
    val muted: Color,
    /** primary action fill, with [onPrimary] text */
    val primary: Color,
    val onPrimary: Color,
    /** accent text and icons */
    val primaryText: Color,
    /** selected row */
    val soft: Color,
    /** cinnabar: the busy indicator, never body text */
    val accent: Color,
    val ready: Color,
    val readyDot: Color,
    val error: Color,
)

val LightVoxColors = VoxColors(
    dark = false,
    paper = Color(0xFFFCFAF5),
    card = Color(0xFFFFFFFF),
    line = Color(0xFFE9E3D6),
    stone = Color(0xFFF3EFE6),
    ink = Color(0xFF24292C),
    muted = Color(0xFF66625A),
    primary = Color(0xFF1B7A6C),
    onPrimary = Color(0xFFFFFFFF),
    primaryText = Color(0xFF1B7A6C),
    soft = Color(0xFFE8F5F1),
    accent = Color(0xFFC8463A),
    ready = Color(0xFF1B7A6C),
    readyDot = Color(0xFF1FA392),
    error = Color(0xFFB3372B),
)

val DarkVoxColors = VoxColors(
    dark = true,
    paper = Color(0xFF161C20),
    card = Color(0xFF1F272C),
    line = Color(0xFF313C44),
    stone = Color(0xFF28333A),
    ink = Color(0xFFEEF0EA),
    muted = Color(0xFFA6AFB3),
    primary = Color(0xFF1B7A6C),
    onPrimary = Color(0xFFFFFFFF),
    primaryText = Color(0xFF8FD6C6),
    soft = Color(0xFF1E3833),
    accent = Color(0xFFE0705C),
    ready = Color(0xFF8FD6C6),
    readyDot = Color(0xFF3BB59E),
    error = Color(0xFFF2A193),
)

val LocalVox = staticCompositionLocalOf { LightVoxColors }

/** Sizes: small radii and hairlines; touch targets and spacing as before. */
object VoxDimens {
    val pageHorizontal = 24.dp
    val pageVertical = 8.dp
    val topBar = 64.dp
    val touch = 48.dp
    val icon = 21.dp
    val cardRadius = 8.dp
    val buttonRadius = 6.dp
    val hairline = 1.dp
    val cardPadding = 20.dp
    val gap = 16.dp
    val primaryButton = 52.dp
    val languageCard = 72.dp
    val pickerRow = 60.dp
    val mark = 38.dp
}

/**
 * Song typeface (Noto Serif CJK SC) for the app's own words: wordmark, titles, headers, button labels.
 * res/font/song_serif.otf only holds the characters of the UI strings (tools/brand/make_brand.py), so it
 * must never be used for user text, translations or language names; those use the system sans serif.
 */
val SongSerif = FontFamily(Font(R.font.song_serif, FontWeight.Normal))

object VoxType {
    val wordmark = TextStyle(fontFamily = SongSerif, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = 0.5.sp)
    val title = TextStyle(fontFamily = SongSerif, fontSize = 27.sp, lineHeight = 38.sp)
    val header = TextStyle(fontFamily = SongSerif, fontSize = 20.sp, lineHeight = 28.sp)
    val emptyTitle = TextStyle(fontFamily = SongSerif, fontSize = 20.sp, lineHeight = 30.sp)
    val button = TextStyle(fontFamily = SongSerif, fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = 1.sp)
    val section = TextStyle(fontFamily = SongSerif, fontSize = 13.sp, lineHeight = 20.sp, letterSpacing = 1.sp)
    val subtitle = TextStyle(fontSize = 14.sp, lineHeight = 22.sp)
    val label = TextStyle(fontSize = 10.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.2.sp)
    val language = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
    val input = TextStyle(fontSize = 18.sp, lineHeight = 28.sp)
    val output = TextStyle(fontSize = 22.sp, lineHeight = 33.sp)
    val body = TextStyle(fontSize = 15.sp, lineHeight = 23.sp)
    val caption = TextStyle(fontSize = 12.sp, lineHeight = 18.sp)
}

@Composable
fun VoxTheme(dark: Boolean, cloud: Boolean = false, content: @Composable () -> Unit) {
    val base = if (dark) DarkVoxColors else LightVoxColors
    // WP-08 Cloud tint (G-10): azurite accent in Cloud Mode; Local
    // colors are byte-identical when cloud is false.
    val c = if (cloud) {
        base.copy(
            primary = Color(0xFF2E5E8C),
            primaryText = if (dark) Color(0xFF9CC3E5) else Color(0xFF2E5E8C),
            soft = if (dark) Color(0xFF22364A) else Color(0xFFE3EDF7),
        )
    } else {
        base
    }
    val scheme = if (dark) {
        darkColorScheme(primary = c.primary, background = c.paper, surface = c.card, onSurface = c.ink, onBackground = c.ink)
    } else {
        lightColorScheme(primary = c.primary, background = c.paper, surface = c.card, onSurface = c.ink, onBackground = c.ink)
    }
    CompositionLocalProvider(
        LocalVox provides c,
        LocalTextSelectionColors provides TextSelectionColors(handleColor = c.primary, backgroundColor = c.primary.copy(alpha = 0.3f)),
    ) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
