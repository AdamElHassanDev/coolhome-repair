package net.coolhome.companion.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import net.coolhome.companion.ModelProfile
import net.coolhome.core.Capability
import net.coolhome.core.StateStore
import org.json.JSONObject

/**
 * DEBUG ONLY. A simulated AC built on the real product schema, StateStore and ModelProfile so every
 * UI state can be reviewed without touching real hardware. Never constructed in release builds.
 */
class DemoAc(context: Context) : Ac() {
  override val id = "demo:ac"
  private val main = Handler(Looper.getMainLooper())
  private val store = StateStore({ SystemClock.elapsedRealtime() }, 90_000, 18_000)
  private var session = store.beginSession(id)
  private var revision = 0L
  private var profile: ModelProfile
  private var live = true
  private var message = "Demo: connecting"
  private val queued = HashSet<String>()
  private var ticks = 0

  /** Set to make the next command fail, to preview error states. */
  var failNext = false

  init {
    val tsl = JSONObject(context.assets.open("demo-tsl.json").bufferedReader().readText())
    profile = ModelProfile.fromTsl(tsl).verifyCelsiusRange(16.0, 31.0, 0.5, "Demo simulation")
    profile =
      profile.verifyModelControls(
        setOf("display", "eco", "strong_wind_switch", "silent_wind_switch", "sleep"),
        mapOf("fan_type" to profile.properties["fan_type"]!!.enums.keys, "horizontal" to profile.properties["horizontal"]!!.enums.keys),
        "Demo simulation",
      )
    val caps = LinkedHashMap(profile.capabilities())
    caps["temp_unit"] = Capability.enumeration(false, profile.properties["temp_unit"]!!.enums.keys, "demo")
    store.setCapabilities(id, caps)
    publish()
    main.postDelayed(
      {
        store.setCloud(StateStore.Cloud.CONNECTED)
        report(
          mapOf(
            "switch" to true,
            "temp_set" to 23.5,
            "room_temp" to 26.4,
            "mode" to "1",
            "fan_speed" to "3",
            "temp_unit" to "0",
            "display" to true,
            "fan_type" to "1",
            "horizontal" to "0",
            "eco" to false,
            "strong_wind_switch" to false,
            "silent_wind_switch" to false,
            "sleep" to false,
          )
        )
        message = "AC feedback received"
        publish()
      },
      1200,
    )
    main.postDelayed(object : Runnable {
      override fun run() {
        store.tick()
        // Like the real 60 s read refresh: keep confirmed fields fresh.
        if (++ticks % 30 == 0) {
          val now = store.snapshot(id).fields.filterValues { it.value != null && it.freshness == StateStore.Freshness.CONFIRMED }.mapValues { it.value.value!! }
          if (now.isNotEmpty()) report(now)
        }
        publish()
        main.postDelayed(this, 1000)
      }
    }, 1000)
  }

  private fun report(values: Map<String, Any>) {
    store.report(id, session, ++revision, values, System.currentTimeMillis(), true, StateStore.Evidence.DEVICE_REPORTED)
  }

  private fun publish() {
    val s = store.snapshot(id)
    val reported = (s.fields["temp_set"]?.takeIf { it.freshness == StateStore.Freshness.CONFIRMED }?.value as? Number)?.toDouble()
    intent.reconcile(reported, queued.contains("temp_set") || s.commands.any { it.field == "temp_set" && it.isPending })
    _state.value = AcState(s, profile, message, live, intent.desired(), intent.desired() != null && queued.contains("temp_set"), null)
  }

  override fun send(code: String, value: Any) {
    queued += code
    main.postDelayed({
      queued -= code
      val confirmed = store.snapshot(id).fields.filterValues { it.freshness == StateStore.Freshness.CONFIRMED }.mapValues { it.value.value }
      val cmd =
        try {
          store.submit(id, code, profile.validateCommand(code, value, confirmed))
        } catch (e: Exception) {
          message = e.message ?: "Rejected"
          publish()
          return@postDelayed
        }
      store.submitted(cmd.id)
      publish()
      val fail = failNext
      failNext = false
      main.postDelayed({
        if (fail) store.fail(cmd.id, "The AC didn't confirm the change. Nothing was retried.")
        else {
          val extra = HashMap<String, Any>()
          extra[code] = cmd.desiredValue
          if (code == "eco" && cmd.desiredValue == true) {
            extra["temp_set"] = 27.0
            extra["fan_speed"] = "0"
          }
          report(extra)
        }
        publish()
      }, 900)
    }, 160)
  }

  override fun isQueued(code: String) = queued.contains(code)

  override fun refresh() = publish()

  override fun setActive(active: Boolean) {
    live = active
    publish()
  }

  override fun close() {
    main.removeCallbacksAndMessages(null)
  }
}
