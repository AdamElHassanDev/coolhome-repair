package net.coolhome.companion.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import net.coolhome.companion.AppActivity
import net.coolhome.companion.QuecHomeClient
import net.coolhome.companion.R
import net.coolhome.companion.SessionHolder
import org.json.JSONArray
import org.json.JSONObject

/**
 * The official app gets Coolhome's device, smart and system messages as push notifications through
 * Philips' own Firebase project, which no other app can receive. Instead this checks the same
 * message centre every ~15 minutes (system-scheduled, network only) and posts new unread messages
 * as phone notifications. The first check only records what's there, so old messages never pop up.
 */
object MessageAlerts {
  private const val JOB_ID = 4711
  private const val PREFS = "message-alerts"
  private const val CHANNEL = "coolhome-messages"
  private val TABS = listOf(QuecHomeClient.LABEL_DEVICE to "Device", QuecHomeClient.LABEL_SMART to "Automation", QuecHomeClient.LABEL_SYSTEM to "Coolhome")

  fun enabled(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", false)

  fun canNotify(context: Context) =
    Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

  fun setEnabled(context: Context, on: Boolean) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", on).apply()
    val js = context.getSystemService(JobScheduler::class.java) ?: return
    if (!on) {
      js.cancel(JOB_ID)
      return
    }
    js.schedule(
      JobInfo.Builder(JOB_ID, ComponentName(context, MessageAlertJob::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setPeriodic(TimeUnit.MINUTES.toMillis(15))
        .setPersisted(true)
        .build()
    )
  }

  /** Re-registers the job after an app update (the schedule survives reboots by itself). */
  fun ensureScheduled(context: Context) {
    if (enabled(context)) setEnabled(context, true)
  }

  /** One check: returns how many notifications were posted. */
  fun check(context: Context): Int {
    val id = SessionHolder.activeId() ?: return 0
    val tokens = runCatching { SessionHolder.tokens(id) }.getOrNull() ?: return 0
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val seenKey = "seen:$id"
    val seen = prefs.getStringSet(seenKey, emptySet())!!.toMutableSet()
    val first = !prefs.getBoolean("primed:$id", false)
    var posted = 0
    QuecHomeClient(tokens).use { c ->
      for ((label, kind) in TABS) {
        val root = runCatching { c.messages(label, 1, 20) }.getOrNull() ?: continue
        for (m in rows(root)) {
          val mid = m.opt("id")?.toString()?.takeIf { it.isNotEmpty() && it != "null" } ?: continue
          if (!seen.add("$label:$mid")) continue
          if (first || m.optBoolean("isRead", false)) continue
          if (post(context, kind, m.optString("title"), m.optString("content"), "$label:$mid")) posted++
        }
      }
    }
    // Keep the memory bounded.
    val trimmed = if (seen.size > 600) seen.toList().takeLast(400).toSet() else seen
    prefs.edit().putStringSet(seenKey, trimmed).putBoolean("primed:$id", true).apply()
    return posted
  }

  private fun rows(root: JSONObject): List<JSONObject> {
    val d = root.opt("data")
    val a: JSONArray? = when (d) {
      is JSONArray -> d
      is JSONObject -> d.optJSONArray("list") ?: d.optJSONArray("rows") ?: d.optJSONArray("records")
      else -> null
    }
    return if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
  }

  private fun post(context: Context, kind: String, title: String, body: String, key: String): Boolean {
    if (!canNotify(context)) return false
    val nm = context.getSystemService(NotificationManager::class.java) ?: return false
    if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
      nm.createNotificationChannel(NotificationChannel(CHANNEL, "Coolhome messages", NotificationManager.IMPORTANCE_DEFAULT).apply {
        description = "AC alerts, automation results and Coolhome notices"
      })
    val open = PendingIntent.getActivity(
      context, key.hashCode(),
      Intent(context, AppActivity::class.java).putExtra("open", "messages").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val n = NotificationCompat.Builder(context, CHANNEL)
      .setSmallIcon(R.drawable.ic_climate)
      .setContentTitle(title.ifBlank { "$kind message" })
      .setContentText(body)
      .setStyle(NotificationCompat.BigTextStyle().bigText(body))
      .setSubText(kind)
      .setContentIntent(open)
      .setAutoCancel(true)
      .build()
    return runCatching { nm.notify(key.hashCode(), n) }.isSuccess
  }
}

class MessageAlertJob : JobService() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var running: Job? = null

  override fun onStartJob(params: JobParameters): Boolean {
    running = scope.launch {
      runCatching { MessageAlerts.check(applicationContext) }
      jobFinished(params, false)
    }
    return true
  }

  override fun onStopJob(params: JobParameters): Boolean {
    running?.cancel()
    return true
  }
}
