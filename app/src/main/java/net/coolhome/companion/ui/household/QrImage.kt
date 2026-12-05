package net.coolhome.companion.ui.household

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.coolhome.companion.QrCode
import net.coolhome.companion.ui.theme.Radii

/**
 * [text] as a QR code: black on white whatever the theme (scanners need the contrast), with a
 * one-module quiet zone. The official share page encodes the same bare code (ZXingUtils.Create2DCode,
 * ZXing defaults); level M here so a slightly blurry photo still reads.
 */
@Composable
fun QrImage(text: String, description: String, size: Dp = 200.dp, modifier: Modifier = Modifier) {
  val qr = remember(text) { runCatching { QrCode.encode(text, QrCode.Ecc.M) }.getOrNull() } ?: return
  Box(modifier.size(size).background(Color.White, Radii.control).padding(10.dp).semantics { contentDescription = description }) {
    Canvas(Modifier.aspectRatio(1f)) {
      val n = qr.size + 2
      val cell = this.size.minDimension / n
      for (y in 0 until qr.size) for (x in 0 until qr.size)
        if (qr.get(x, y)) drawRect(Color.Black, Offset((x + 1) * cell, (y + 1) * cell), Size(cell + 0.5f, cell + 0.5f))
    }
  }
}
