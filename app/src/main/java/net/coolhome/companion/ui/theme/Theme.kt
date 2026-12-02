package net.coolhome.companion.ui.theme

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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.coolhome.companion.R

/** Semantic palette. Accent colors describe the AC's confirmed operating mode. */
@Immutable
data class Palette(
  val page: Color,
  val surface: Color,
  val surfaceRaised: Color,
  val sunken: Color,
  val ink: Color,
  val inkSoft: Color,
  val inkFaint: Color,
  val hairline: Color,
  val brand: Color,
  val onBrand: Color,
  val danger: Color,
  val warn: Color,
  val good: Color,
  val dark: Boolean,
)

val LightPalette =
  Palette(
    page = Color(0xFFF2F4F7),
    surface = Color(0xFFFFFFFF),
    surfaceRaised = Color(0xFFFFFFFF),
    sunken = Color(0xFFE9EDF1),
    ink = Color(0xFF14202B),
    inkSoft = Color(0xFF55616E),
    inkFaint = Color(0xFF8C97A3),
    hairline = Color(0xFFE3E7EC),
    brand = Color(0xFF1F7F78),
    onBrand = Color.White,
    danger = Color(0xFFD1453B),
    warn = Color(0xFFB7791F),
    good = Color(0xFF1E9E6A),
    dark = false,
  )

val DarkPalette =
  Palette(
    page = Color(0xFF0D131A),
    surface = Color(0xFF161E27),
    surfaceRaised = Color(0xFF1D2731),
    sunken = Color(0xFF222D38),
    ink = Color(0xFFEDF1F5),
    inkSoft = Color(0xFFA7B2BE),
    inkFaint = Color(0xFF6C7884),
    hairline = Color(0xFF26313C),
    brand = Color(0xFF3FB6AC),
    onBrand = Color(0xFF04201E),
    danger = Color(0xFFFF6B5E),
    warn = Color(0xFFE5A94A),
    good = Color(0xFF4CC68F),
    dark = true,
  )

/** Mode → accent. "off" and "unknown" are neutral so a stopped AC never looks active. */
@Immutable
data class Climate(val accent: Color, val glowLight: Color, val glowDark: Color)

object Climates {
  val Cool = Climate(Color(0xFF2E7CF6), Color(0xFFDCE9FF), Color(0xFF15305A))
  val Heat = Color(0xFFEC6A2F).let { Climate(it, Color(0xFFFFE3D3), Color(0xFF4A2414)) }
  val Dry = Climate(Color(0xFF0B9DB4), Color(0xFFD5F1F5), Color(0xFF0F3A42))
  val Fan = Climate(Color(0xFF6B7A96), Color(0xFFE4E8F0), Color(0xFF283140))
  val Auto = Climate(Color(0xFF1F9C8F), Color(0xFFD8F1EC), Color(0xFF113A35))
  val Off = Climate(Color(0xFF8C97A3), Color(0xFFE9ECF0), Color(0xFF1C242D))

  fun forMode(mode: String?, poweredOn: Boolean?): Climate =
    if (poweredOn != true) Off
    else
      when (mode) {
        "1" -> Cool
        "2" -> Heat
        "3" -> Dry
        "4" -> Fan
        "0" -> Auto
        else -> Off
      }
}

private val LocalPalette = staticCompositionLocalOf { LightPalette }

object Coolhome {
  val colors: Palette
    @Composable get() = LocalPalette.current
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun manrope(weight: Int) =
  Font(
    R.font.manrope,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
  )

val Manrope =
  FontFamily(manrope(300), manrope(400), manrope(500), manrope(600), manrope(700), manrope(800))

private fun style(size: Int, weight: Int, line: Int, tracking: Double = 0.0) =
  TextStyle(
    fontFamily = Manrope,
    fontSize = size.sp,
    fontWeight = FontWeight(weight),
    lineHeight = line.sp,
    letterSpacing = tracking.sp,
  )

object Type {
  val numeral = style(84, 300, 88, -3.0).copy(fontFeatureSettings = "tnum")
  val numeralSmall = style(34, 400, 38, -1.0).copy(fontFeatureSettings = "tnum")
  val display = style(32, 700, 38, -0.8)
  val title = style(22, 700, 28, -0.4)
  val headline = style(17, 700, 22, -0.2)
  val body = style(15, 500, 21)
  val bodyStrong = style(15, 700, 21)
  val caption = style(13, 500, 18)
  val captionStrong = style(13, 700, 18)
  val micro = style(11, 600, 14, 0.2)
}

private fun materialTypography() =
  Typography(
    displayLarge = Type.display,
    titleLarge = Type.title,
    titleMedium = Type.headline,
    bodyLarge = Type.body,
    bodyMedium = Type.body,
    labelLarge = Type.bodyStrong,
    labelMedium = Type.caption,
    bodySmall = Type.caption,
  )

object Radii {
  val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
  val group = RoundedCornerShape(22.dp)
  val control = RoundedCornerShape(16.dp)
  val pill = RoundedCornerShape(50)
}

@Composable
fun CoolhomeTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
  val p = if (dark) DarkPalette else LightPalette
  val scheme =
    if (dark)
      darkColorScheme(
        primary = p.brand,
        onPrimary = p.onBrand,
        background = p.page,
        surface = p.surface,
        onSurface = p.ink,
        onBackground = p.ink,
        surfaceVariant = p.sunken,
        onSurfaceVariant = p.inkSoft,
        outline = p.hairline,
        error = p.danger,
        surfaceContainerLow = p.surface,
        surfaceContainer = p.surface,
        surfaceContainerHigh = p.surfaceRaised,
      )
    else
      lightColorScheme(
        primary = p.brand,
        onPrimary = p.onBrand,
        background = p.page,
        surface = p.surface,
        onSurface = p.ink,
        onBackground = p.ink,
        surfaceVariant = p.sunken,
        onSurfaceVariant = p.inkSoft,
        outline = p.hairline,
        error = p.danger,
        surfaceContainerLow = p.surface,
        surfaceContainer = p.surface,
        surfaceContainerHigh = p.surfaceRaised,
      )
  CompositionLocalProvider(LocalPalette provides p) {
    MaterialTheme(
      colorScheme = scheme,
      typography = materialTypography(),
      shapes = Shapes(medium = Radii.control, large = Radii.group),
      content = content,
    )
  }
}
