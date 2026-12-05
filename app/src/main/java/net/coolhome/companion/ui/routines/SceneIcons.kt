package net.coolhome.companion.ui.routines

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.coolhome.companion.SceneDraft
import net.coolhome.companion.ui.components.pressable
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type

private val iconCache = HashMap<String, ImageBitmap>()

/**
 * Loads one of the official scene icons (public images, no account data) for display. Only the
 * fixed iot.elboni.net/image/ paths are fetched; failures fall back to the icon number.
 */
@Composable
internal fun SceneIconImage(url: String, label: String) {
  val image by
    produceState(synchronized(iconCache) { iconCache[url] }, url) {
      if (value != null || !url.startsWith("https://iot.elboni.net/image/quec_enboli_scene_")) return@produceState
      value =
        withContext(Dispatchers.IO) {
          runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.instanceFollowRedirects = false
            try {
              if (c.responseCode != 200 || c.contentLengthLong > 512 * 1024) null
              else c.inputStream.use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
            } finally {
              c.disconnect()
            }
          }.getOrNull()
        }?.also { synchronized(iconCache) { iconCache[url] = it } }
    }
  val img = image
  if (img != null) Image(img, null, Modifier.size(36.dp))
  else Text(label, style = Type.captionStrong, color = Coolhome.colors.inkSoft)
}

/** The official 20-icon scene picker (CreateSceneViewModel). */
@Composable
fun SceneIconPicker(selected: Int, onSelect: (Int) -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    (0 until SceneDraft.ICON_COUNT).chunked(5).forEach { row ->
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        row.forEach { i ->
          val sel = i == selected
          Box(
            Modifier.size(56.dp)
              .clip(CircleShape)
              .background(if (sel) Coolhome.colors.brand.copy(alpha = 0.18f) else Coolhome.colors.surface)
              .border(if (sel) 2.dp else 0.dp, if (sel) Coolhome.colors.brand else Coolhome.colors.surface, CircleShape)
              .semantics {
                contentDescription = "Scene icon ${i + 1}"
                stateDescription = if (sel) "Selected" else ""
              }
              .pressable(role = Role.RadioButton) { onSelect(i) }
              .padding(8.dp),
            contentAlignment = Alignment.Center,
          ) {
            SceneIconImage(if (sel) SceneDraft.icon(i) else SceneDraft.iconPreview(i), "${i + 1}")
          }
        }
      }
    }
  }
}
