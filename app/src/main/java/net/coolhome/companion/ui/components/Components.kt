package net.coolhome.companion.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.coolhome.companion.data.Link
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

/** Press feedback that scales slightly, like a physical key. */
@Composable
fun Modifier.pressable(
  enabled: Boolean = true,
  role: Role = Role.Button,
  haptic: Boolean = true,
  onClick: () -> Unit,
): Modifier {
  val source = remember { MutableInteractionSource() }
  val pressed by source.collectIsPressedAsState()
  val scale by androidx.compose.animation.core.animateFloatAsState(if (pressed) 0.965f else 1f, spring(stiffness = 900f), label = "press")
  val haptics = LocalHapticFeedback.current
  return this.scale(scale)
    .clickable(source, indication = null, enabled = enabled, role = role) {
      if (haptic) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
      onClick()
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
  Row(modifier.fillMaxWidth().padding(start = 6.dp, end = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(text, style = Type.captionStrong, color = Coolhome.colors.inkSoft, modifier = Modifier.weight(1f))
    trailing?.invoke()
  }
}

/** Inset grouped container: rows share one surface separated by hairlines. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
  Column(
    modifier.fillMaxWidth().clip(Radii.group).background(Coolhome.colors.surface),
    content = content,
  )
}

@Composable
fun GroupDivider(inset: Dp = 60.dp) {
  HorizontalDivider(Modifier.padding(start = inset), thickness = 1.dp, color = Coolhome.colors.hairline)
}

@Composable
fun IconBadge(icon: ImageVector, tint: Color, modifier: Modifier = Modifier, size: Dp = 36.dp) {
  Box(
    modifier.size(size).clip(androidx.compose.foundation.shape.RoundedCornerShape(size * 0.32f)).background(tint.copy(alpha = if (Coolhome.colors.dark) 0.22f else 0.12f)),
    contentAlignment = Alignment.Center,
  ) {
    Icon(icon, null, tint = tint, modifier = Modifier.size(size * 0.56f))
  }
}

@Composable
fun ListRow(
  title: String,
  modifier: Modifier = Modifier,
  subtitle: String? = null,
  icon: ImageVector? = null,
  iconTint: Color = Coolhome.colors.brand,
  titleColor: Color = Coolhome.colors.ink,
  chevron: Boolean = true,
  enabled: Boolean = true,
  onClick: (() -> Unit)? = null,
  trailing: (@Composable RowScope.() -> Unit)? = null,
) {
  Row(
    modifier
      .fillMaxWidth()
      .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
      .heightIn(min = 60.dp)
      .padding(horizontal = 16.dp, vertical = 12.dp)
      .alpha(if (enabled) 1f else 0.45f),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (icon != null) {
      IconBadge(icon, iconTint)
      Spacer(Modifier.width(14.dp))
    }
    Column(Modifier.weight(1f)) {
      Text(title, style = Type.bodyStrong, color = titleColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (subtitle != null) {
        Spacer(Modifier.height(2.dp))
        Text(subtitle, style = Type.caption, color = Coolhome.colors.inkSoft, maxLines = 3, overflow = TextOverflow.Ellipsis)
      }
    }
    trailing?.invoke(this)
    if (chevron && onClick != null) {
      Spacer(Modifier.width(6.dp))
      Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Coolhome.colors.inkFaint)
    }
  }
}

@Composable
fun CoolSwitch(checked: Boolean, onChange: ((Boolean) -> Unit)?, accent: Color = Coolhome.colors.brand, enabled: Boolean = true) {
  Switch(
    checked = checked,
    onCheckedChange = onChange,
    enabled = enabled,
    colors =
      SwitchDefaults.colors(
        checkedTrackColor = accent,
        checkedThumbColor = Color.White,
        checkedBorderColor = Color.Transparent,
        uncheckedTrackColor = Coolhome.colors.sunken,
        uncheckedThumbColor = Color.White,
        uncheckedBorderColor = Color.Transparent,
        disabledCheckedTrackColor = accent.copy(alpha = 0.4f),
        disabledUncheckedTrackColor = Coolhome.colors.sunken.copy(alpha = 0.6f),
        disabledUncheckedThumbColor = Color.White.copy(alpha = 0.8f),
        disabledCheckedThumbColor = Color.White.copy(alpha = 0.8f),
      ),
    thumbContent = null,
  )
}

@Composable
fun PrimaryButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  color: Color = Coolhome.colors.brand,
  enabled: Boolean = true,
  busy: Boolean = false,
) {
  Box(
    modifier
      .fillMaxWidth()
      .height(54.dp)
      .clip(Radii.pill)
      .background(if (enabled) color else color.copy(alpha = 0.35f))
      .pressable(enabled = enabled && !busy, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = Color.White, strokeWidth = 2.5.dp)
    else Text(text, style = Type.bodyStrong, color = Color.White)
  }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Coolhome.colors.ink, enabled: Boolean = true) {
  Box(
    modifier
      .fillMaxWidth()
      .height(54.dp)
      .clip(Radii.pill)
      .background(Coolhome.colors.sunken)
      .pressable(enabled = enabled, onClick = onClick)
      .alpha(if (enabled) 1f else 0.4f),
    contentAlignment = Alignment.Center,
  ) {
    Text(text, style = Type.bodyStrong, color = color)
  }
}

/** Round glassy icon button used in top bars. */
@Composable
fun RoundIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Coolhome.colors.ink, busy: Boolean = false) {
  Box(
    modifier
      .size(44.dp)
      .shadow(if (Coolhome.colors.dark) 0.dp else 6.dp, CircleShape, ambientColor = Color(0x22000000), spotColor = Color(0x22000000))
      .clip(CircleShape)
      .background(Coolhome.colors.surfaceRaised.copy(alpha = 0.92f))
      .pressable(onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = tint, strokeWidth = 2.dp)
    else Icon(icon, description, tint = tint, modifier = Modifier.size(22.dp))
  }
}

/** A small colored dot + text describing the honest link state. */
@Composable
fun LinkBadge(link: Link, modifier: Modifier = Modifier, onDark: Boolean = false) {
  val (label, color) =
    when (link) {
      Link.Responding -> "Connected" to Coolhome.colors.good
      Link.Awaiting -> "Waiting for the AC" to Coolhome.colors.warn
      Link.Connecting -> "Connecting" to Coolhome.colors.inkFaint
      Link.Paused -> "Last known" to Coolhome.colors.inkFaint
      Link.AcOffline -> "AC offline" to Coolhome.colors.danger
      Link.CloudDown -> "Coolhome unreachable" to Coolhome.colors.danger
      Link.NoNetwork -> "No internet on phone" to Coolhome.colors.danger
    }
  val animated by animateColorAsState(color, tween(400), label = "link")
  val pulsing = link == Link.Connecting || link == Link.Awaiting
  // Only run an infinite animation while actually pulsing; an idle one keeps the frame clock busy.
  val a =
    if (pulsing) {
      val t = rememberInfiniteTransition(label = "pulse")
      t.animateFloat(1f, 0.3f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "a").value
    } else 1f
  Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(8.dp).alpha(a).clip(CircleShape).background(animated))
    Spacer(Modifier.width(7.dp))
    Text(label, style = Type.captionStrong, color = Coolhome.colors.inkSoft)
  }
}

@Composable
fun Pill(text: String, color: Color, modifier: Modifier = Modifier, filled: Boolean = false) {
  Box(
    modifier
      .clip(Radii.pill)
      .background(if (filled) color else color.copy(alpha = if (Coolhome.colors.dark) 0.2f else 0.11f))
      .padding(horizontal = 10.dp, vertical = 4.dp)
  ) {
    Text(text, style = Type.micro, color = if (filled) Color.White else color)
  }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
  Column(modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    IconBadge(icon, Coolhome.colors.brand, size = 60.dp)
    Spacer(Modifier.height(18.dp))
    Text(title, style = Type.headline, color = Coolhome.colors.ink)
    Spacer(Modifier.height(6.dp))
    Text(body, style = Type.caption, color = Coolhome.colors.inkSoft, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    if (action != null) {
      Spacer(Modifier.height(20.dp))
      action()
    }
  }
}

@Composable
fun ScreenTitle(title: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
  Row(modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = 12.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(title, style = Type.display, color = Coolhome.colors.ink, modifier = Modifier.weight(1f))
    trailing?.invoke()
  }
}

val ScreenPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 120.dp)

@Composable
fun Banner(text: String, color: Color, modifier: Modifier = Modifier, icon: ImageVector? = null) {
  Row(
    modifier.fillMaxWidth().clip(Radii.control).background(color.copy(alpha = if (Coolhome.colors.dark) 0.18f else 0.1f)).padding(horizontal = 14.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    if (icon != null) Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
    Text(text, style = Type.caption, color = Coolhome.colors.ink)
  }
}

@Composable
fun Hairline(modifier: Modifier = Modifier) =
  Box(modifier.fillMaxWidth().height(1.dp).background(Coolhome.colors.hairline))

@Composable
fun OutlineBox(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
  Box(modifier.clip(Radii.control).border(1.dp, Coolhome.colors.hairline, Radii.control)) { content() }
