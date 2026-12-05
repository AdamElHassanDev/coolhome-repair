package net.coolhome.companion.ui.household

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.coolhome.companion.QrDecoder
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

/**
 * Back camera via camera2: preview in a TextureView, YUV frames from an ImageReader whose Y plane
 * is decoded on one background thread, at most every [MIN_GAP_MS] and never two at once. Stops
 * after the first decoded code. All public methods are for the main thread.
 */
internal class QrCamera(
  private val context: Context,
  private val view: TextureView,
  private val onText: (String) -> Unit,
  private val onReady: (torchAvailable: Boolean) -> Unit,
  private val onError: (String) -> Unit,
) {
  private var thread: HandlerThread? = null
  private var handler: Handler? = null
  @Volatile private var device: CameraDevice? = null
  @Volatile private var session: CameraCaptureSession? = null
  @Volatile private var reader: ImageReader? = null
  @Volatile private var builder: CaptureRequest.Builder? = null
  @Volatile private var closed = true
  @Volatile private var done = false
  @Volatile private var torch = false
  @Volatile private var lastDecode = 0L
  private val busy = AtomicBoolean(false)
  private val decoder = Executors.newSingleThreadExecutor { r -> Thread(r, "qr-decode").apply { isDaemon = true } }
  private var frame = ByteArray(0)
  private var size: Size? = null
  private var sensorOrientation = 90

  fun start() {
    if (!closed || done || !view.isAvailable) return
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
    val mgr = context.getSystemService(CameraManager::class.java) ?: return onError("This phone has no camera.")
    try {
      val id =
        mgr.cameraIdList.firstOrNull { mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
          ?: return onError("This phone has no back camera. Scan from a photo instead.")
      val chars = mgr.getCameraCharacteristics(id)
      val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return onError("The camera can't be used.")
      sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
      val previewSizes = map.getOutputSizes(SurfaceTexture::class.java)?.toSet() ?: emptySet()
      val yuv = map.getOutputSizes(ImageFormat.YUV_420_888) ?: return onError("The camera can't be used.")
      // About 1280x720: enough pixels for a phone screen at arm's length, cheap to decode.
      val chosen = yuv.filter { it in previewSizes && it.width <= 1920 }.ifEmpty { yuv.toList() }
        .minByOrNull { Math.abs(it.width * it.height - 1280 * 720) + if (it.width * 9 == it.height * 16) 0 else 200_000 }!!
      size = chosen
      frame = ByteArray(chosen.width * chosen.height)
      val torchOk = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
      val t = HandlerThread("qr-camera").also { it.start() }
      thread = t
      val h = Handler(t.looper)
      handler = h
      reader = ImageReader.newInstance(chosen.width, chosen.height, ImageFormat.YUV_420_888, 2).apply { setOnImageAvailableListener({ onFrame(it) }, h) }
      closed = false
      configureTransform(view.width, view.height)
      mgr.openCamera(
        id,
        object : CameraDevice.StateCallback() {
          override fun onOpened(d: CameraDevice) {
            if (closed) { d.close(); return }
            device = d
            createSession(d, h, torchOk)
          }
          override fun onDisconnected(d: CameraDevice) {
            d.close()
            device = null
          }
          override fun onError(d: CameraDevice, error: Int) {
            d.close()
            device = null
            view.post { onError("The camera is in use by another app or unavailable.") }
          }
        },
        h,
      )
    } catch (e: SecurityException) {
      stop()
      onError("Camera permission is needed to scan.")
    } catch (e: Exception) {
      stop()
      onError("The camera couldn't be opened.")
    }
  }

  @Suppress("DEPRECATION")
  private fun createSession(d: CameraDevice, h: Handler, torchOk: Boolean) {
    val s = size ?: return
    val r = reader ?: return
    val texture = view.surfaceTexture ?: return
    try {
      texture.setDefaultBufferSize(s.width, s.height)
      val preview = Surface(texture)
      val b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
        addTarget(preview)
        addTarget(r.surface)
        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
      }
      builder = b
      d.createCaptureSession(
        listOf(preview, r.surface),
        object : CameraCaptureSession.StateCallback() {
          override fun onConfigured(cs: CameraCaptureSession) {
            if (closed) { cs.close(); return }
            session = cs
            repeat()
            view.post { onReady(torchOk) }
          }
          override fun onConfigureFailed(cs: CameraCaptureSession) {
            view.post { onError("The camera couldn't start.") }
          }
        },
        h,
      )
    } catch (e: Exception) {
      view.post { onError("The camera couldn't start.") }
    }
  }

  private fun repeat() {
    val b = builder ?: return
    val s = session ?: return
    runCatching {
      b.set(CaptureRequest.FLASH_MODE, if (torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
      s.setRepeatingRequest(b.build(), null, handler)
    }
  }

  fun setTorch(on: Boolean) {
    torch = on
    handler?.post { repeat() }
  }

  private fun onFrame(r: ImageReader) {
    val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return
    try {
      val now = System.currentTimeMillis()
      if (done || now - lastDecode < MIN_GAP_MS || !busy.compareAndSet(false, true)) return
      lastDecode = now
      val w = img.width
      val hgt = img.height
      if (frame.size != w * hgt) frame = ByteArray(w * hgt)
      val plane = img.planes[0]
      val buf = plane.buffer
      val stride = plane.rowStride
      for (row in 0 until hgt) {
        buf.position(row * stride)
        buf.get(frame, row * w, w)
      }
      val data = frame
      decoder.execute {
        val text = runCatching { QrDecoder.decode(data, w, hgt) }.getOrNull()
        if (!text.isNullOrEmpty() && !done) {
          done = true
          view.post { onText(text) }
        }
        busy.set(false)
      }
    } catch (e: Exception) {
      busy.set(false)
    } finally {
      img.close()
    }
  }

  /** Centre-crops the upright preview into the view, for any display rotation. */
  fun configureTransform(vw: Int, vh: Int) {
    val s = size ?: return
    if (vw == 0 || vh == 0) return
    val rotation = view.display?.rotation ?: Surface.ROTATION_0
    val m = Matrix()
    val cx = vw / 2f
    val cy = vh / 2f
    if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
      val viewRect = RectF(0f, 0f, vw.toFloat(), vh.toFloat())
      val bufferRect = RectF(0f, 0f, s.height.toFloat(), s.width.toFloat())
      bufferRect.offset(cx - bufferRect.centerX(), cy - bufferRect.centerY())
      m.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
      val scale = maxOf(vh.toFloat() / s.height, vw.toFloat() / s.width)
      m.postScale(scale, scale, cx, cy)
      m.postRotate(90f * (rotation - 2), cx, cy)
    } else {
      val sideways = sensorOrientation % 180 != 0
      val cw = if (sideways) s.height else s.width
      val ch = if (sideways) s.width else s.height
      val scale = maxOf(vw.toFloat() / cw, vh.toFloat() / ch)
      m.setScale(cw * scale / vw, ch * scale / vh, cx, cy)
      if (rotation == Surface.ROTATION_180) m.postRotate(180f, cx, cy)
    }
    view.setTransform(m)
  }

  /** Closes the camera; [start] can open it again (on resume). */
  fun stop() {
    closed = true
    torch = false
    runCatching { session?.close() }
    session = null
    runCatching { device?.close() }
    device = null
    runCatching { reader?.close() }
    reader = null
    builder = null
    thread?.quitSafely()
    thread = null
    handler = null
  }

  fun release() {
    done = true
    stop()
    decoder.shutdownNow()
  }

  companion object {
    const val MIN_GAP_MS = 150L
  }
}

/** Loads a picked image (at most [maxSide] px on its long side) and reads a QR code from it. */
internal suspend fun decodePhoto(context: Context, uri: Uri, maxSide: Int = 1600): String? =
  withContext(Dispatchers.Default) {
    val bmp = runCatching { loadBitmap(context, uri, maxSide) }.getOrNull() ?: return@withContext null
    val w = bmp.width
    val h = bmp.height
    val px = IntArray(w * h)
    bmp.getPixels(px, 0, w, 0, 0, w, h)
    bmp.recycle()
    val lum = ByteArray(w * h)
    for (i in px.indices) {
      val c = px[i]
      lum[i] = ((299 * ((c shr 16) and 0xFF) + 587 * ((c shr 8) and 0xFF) + 114 * (c and 0xFF)) / 1000).toByte()
    }
    QrDecoder.decode(lum, w, h, true)?.takeIf { it.isNotEmpty() }
  }

private fun loadBitmap(context: Context, uri: Uri, maxSide: Int): Bitmap? {
  if (Build.VERSION.SDK_INT >= 28) {
    val src = android.graphics.ImageDecoder.createSource(context.contentResolver, uri)
    return android.graphics.ImageDecoder.decodeBitmap(src) { dec, info, _ ->
      dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
      val long = maxOf(info.size.width, info.size.height)
      if (long > maxSide) {
        val f = maxSide.toFloat() / long
        dec.setTargetSize((info.size.width * f).toInt().coerceAtLeast(1), (info.size.height * f).toInt().coerceAtLeast(1))
      }
    }
  }
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
  var sample = 1
  while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
  val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
  return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
}

/**
 * Full-screen scanner: live camera (asks for the camera permission) with a torch toggle, and
 * "Scan from a photo" through the system photo picker. [onText] gets the first decoded text.
 */
@Composable
fun QrScanDialog(onText: (String) -> Unit, onDismiss: () -> Unit) {
  val context = LocalContext.current
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val scope = rememberCoroutineScope()
  var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
  var asked by remember { mutableStateOf(false) }
  var message by remember { mutableStateOf<String?>(null) }
  var torchAvailable by remember { mutableStateOf(false) }
  var torchOn by remember { mutableStateOf(false) }
  var reading by remember { mutableStateOf(false) }
  var camera by remember { mutableStateOf<QrCamera?>(null) }
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
    granted = ok
    asked = true
    if (!ok) message = "Camera access is off. Allow it in Android settings, or scan from a photo."
  }
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
    if (uri == null) return@rememberLauncherForActivityResult
    reading = true
    message = null
    scope.launch {
      // A small code in a large photo can fall under 3 px per module at 1600 px; retry larger.
      val text = decodePhoto(context, uri) ?: decodePhoto(context, uri, 3200)
      reading = false
      if (text != null) onText(text) else message = "No QR code found in that picture. Try a sharper, closer photo or screenshot."
    }
  }
  LaunchedEffect(Unit) { if (!granted && !asked) permission.launch(Manifest.permission.CAMERA) }

  Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
      if (granted) {
        AndroidView(
          factory = { ctx ->
            TextureView(ctx).also { tv ->
              val cam = QrCamera(ctx, tv, onText = onText, onReady = { torchAvailable = it }, onError = { message = it })
              camera = cam
              tv.surfaceTextureListener =
                object : TextureView.SurfaceTextureListener {
                  override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) cam.start()
                  }
                  override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = cam.configureTransform(w, h)
                  override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    cam.stop()
                    return true
                  }
                  override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
          },
          modifier = Modifier.fillMaxSize(),
        )
        DisposableEffect(lifecycle, camera) {
          val cam = camera
          val observer = LifecycleEventObserver { _, e ->
            when (e) {
              Lifecycle.Event.ON_RESUME -> cam?.start()
              Lifecycle.Event.ON_PAUSE -> { cam?.stop(); torchOn = false }
              else -> {}
            }
          }
          lifecycle.addObserver(observer)
          onDispose {
            lifecycle.removeObserver(observer)
            cam?.release()
          }
        }
        Box(Modifier.align(Alignment.Center).size(240.dp).border(3.dp, Color.White.copy(alpha = 0.85f), Radii.control))
      }
      Column(Modifier.fillMaxWidth().statusBarsPadding().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton(onDismiss) { Icon(Icons.Rounded.Close, "Close", tint = Color.White) }
          Text("Scan share code", style = Type.headline, color = Color.White, modifier = Modifier.weight(1f).padding(start = 8.dp))
          if (granted && torchAvailable)
            IconButton({ torchOn = !torchOn; camera?.setTorch(torchOn) }) {
              Icon(if (torchOn) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff, if (torchOn) "Turn torch off" else "Turn torch on", tint = Color.White)
            }
        }
        Text(
          "Point the camera at the QR code on the owner's phone.",
          style = Type.caption,
          color = Color.White.copy(alpha = 0.85f),
          modifier = Modifier.padding(start = 56.dp),
        )
      }
      Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        message?.let {
          Text(it, style = Type.body, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.background(Color.Black.copy(alpha = 0.6f), Radii.control).padding(12.dp))
          Spacer(Modifier.height(12.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          if (!granted)
            androidx.compose.material3.TextButton({ permission.launch(Manifest.permission.CAMERA) }) { Text("Allow camera", color = Color.White) }
          androidx.compose.material3.TextButton(
            { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            enabled = !reading,
          ) {
            Icon(Icons.Rounded.Image, null, tint = Color.White)
            Text(if (reading) "  Reading…" else "  Scan from a photo", color = Color.White)
          }
        }
      }
    }
  }
}
