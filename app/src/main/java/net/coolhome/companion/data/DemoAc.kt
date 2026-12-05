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
  private var structs: Map<String, ModelProfile.Observation> = emptyMap()
  private val readOnly = listOf("air_quality_class", "co2", "load_power_consumption", "running_time")

  /** Set to make the next command fail, to preview error states. */
  var failNext = false

  init {
    val tsl = JSONObject(context.assets.open("demo-tsl.json").bufferedReader().readText())
    // Synthetic properties another model might declare, so More settings shows all three kinds of
    // generic control (switch, choices, stepper) in the demo. Not part of the real pe12je schema.
    (tsl.optJSONObject("data") ?: tsl).getJSONArray("properties")
      .put(JSONObject("{\"code\":\"anion\",\"name\":\"Ioniser\",\"dataType\":\"BOOL\",\"subType\":\"RW\"}"))
      .put(JSONObject("{\"code\":\"gear\",\"name\":\"Power gear\",\"dataType\":\"ENUM\",\"subType\":\"RW\",\"specs\":[{\"value\":\"0\",\"name\":\"Off\"},{\"value\":\"1\",\"name\":\"50%\"},{\"value\":\"2\",\"name\":\"75%\"}]}"))
      .put(JSONObject("{\"code\":\"humidity_set\",\"name\":\"Target humidity\",\"dataType\":\"INT\",\"subType\":\"RW\",\"specs\":{\"min\":\"40\",\"max\":\"70\",\"step\":\"5\",\"unit\":\"%\"}}"))
    profile = ModelProfile.fromTsl(tsl).verifyCelsiusRange(16.0, 31.0, 0.5, "Demo simulation")
    profile =
      profile.verifyModelControls(
        setOf("display", "eco", "strong_wind_switch", "silent_wind_switch", "sleep"),
        mapOf("fan_type" to profile.properties["fan_type"]!!.enums.keys, "horizontal" to profile.properties["horizontal"]!!.enums.keys),
        "Demo simulation",
      )
    profile = profile.verifyFahrenheitRange(61.0, 88.0, 1.0, "Demo simulation").verifyTemperatureUnitControl("Demo simulation")
    // The countdown goes through the generic (universal-panel) path, as on a real AC.
    profile = profile.verifyGenericControls(setOf("countdown", "anion", "gear", "humidity_set"), "Demo simulation")
    store.setCapabilities(id, caps("0"))
    // A raised fault, to preview the alarm banner.
    structs =
      profile.decodeRows(
        org.json.JSONArray().put(
          JSONObject()
            .put("code", "fault")
            .put("value", JSONObject().put("indoor_fan_fault", true).put("water_full_protection", false).toString())
            .put("createTime", System.currentTimeMillis())
        )
      ).filterValues { it.valid }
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
            "countdown" to 0.0,
            "anion" to false,
            "gear" to "0",
            "humidity_set" to 55.0,
            "air_quality_class" to "0",
            "co2" to "0",
            "load_power_consumption" to 12.34,
            "running_time" to 120.0,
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
    _state.value = AcState(s, profile, message, live, intent.desired(), intent.desired() != null && queued.contains("temp_set"), null, structs)
  }

  /** As DeviceRepository: model capabilities plus read-only descriptors for reported values. */
  private fun caps(unit: String): Map<String, Capability> {
    val c = LinkedHashMap(profile.capabilities(unit))
    for (code in readOnly) profile.readCapability(code)?.let { c[code] = it }
    return c
  }

  override fun faultHistory(page: Int): List<net.coolhome.companion.PanelBodies.FaultRecord> =
    if (page > 1) emptyList()
    else
      net.coolhome.companion.PanelBodies.faultHistory(
        JSONObject(
          "{\"data\":{\"total\":1,\"list\":[{\"title\":\"Indoor Fan Fault\",\"content\":\"Demo alarm\",\"addTime\":\"" +
            (System.currentTimeMillis() - 3_600_000) + "\"}]}}"
        )
      )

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
            extra["temp_set"] = net.coolhome.companion.PanelBodies.inUnit(27.0, confirmed["temp_unit"]?.toString())
            extra["fan_speed"] = "0"
          }
          if (code == "temp_unit") {
            // Like the panel (1308): the target moves to the new unit through the official table.
            val unit = cmd.desiredValue.toString()
            store.setCapabilities(id, caps(unit))
            (confirmed["temp_set"] as? Number)?.let { extra["temp_set"] = net.coolhome.companion.PanelBodies.inUnit(it.toDouble(), unit) }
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
