package net.coolhome.companion.ui.routines

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.coolhome.companion.AutomationActionPolicy
import net.coolhome.companion.SceneDraft
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.RoutineResult
import net.coolhome.companion.data.RoutinesStore
import net.coolhome.companion.ui.components.ConfirmSheet
import net.coolhome.companion.ui.components.CoolSwitch
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.MessageSheet
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type
import org.json.JSONObject

private class SceneForm(
  val draft: JSONObject,
  val original: JSONObject?,
  val schemas: Map<String, JSONObject>,
  val sections: List<Pair<String, List<PropField>>>,
) {
  private val info = draft.getJSONObject("sceneInfo")
  var name by mutableStateOf(info.optString("name"))
  var favourite by mutableStateOf(draft.optBoolean("isCommon"))

  /** Index in the official picker (CreateSceneActivity:567 headIndex), or -1 for an icon not in it (kept). */
  var icon by mutableStateOf((0 until SceneDraft.ICON_COUNT).firstOrNull { SceneDraft.icon(it) == info.optString("icon") } ?: -1)

  /** Mirrors the 0.4 scene editor bindings (typed values via SceneDraft). */
  fun apply() {
    info.put("name", name.trim())
    draft.put("isCommon", favourite)
    if (icon >= 0) info.put("icon", SceneDraft.icon(icon))
    for ((_, fields) in sections) for (f in fields) {
      when (f) {
        is PropField.Choice -> {
          f.property.put("value", SceneDraft.typedValue(f.spec, f.value.value)).put("subName", f.options.first { it.first == f.value.value }.second)
        }
        is PropField.Number -> {
          val v = f.value.value.trim()
          f.property.put("value", SceneDraft.typedValue(f.spec, v)).put("subName", v)
        }
        is PropField.Retained -> {}
      }
    }
  }
}

private fun buildSceneForm(draft: JSONObject, original: JSONObject?, schemas: Map<String, JSONObject>): SceneForm {
  val devices = draft.getJSONObject("sceneInfo").getJSONArray("metaDataList")
  val sections = ArrayList<Pair<String, List<PropField>>>()
  for (i in 0 until devices.length()) {
    val device = devices.getJSONObject(i)
    val schema = schemas[device.optString("productKey")]
    val props = device.getJSONArray("actionList")
    val fields = ArrayList<PropField>()
    for (k in 0 until props.length()) {
      val property = props.getJSONObject(k)
      val code = property.optString("code")
      val label = RoutinesStore.settingName(code, property.optString("name", code))
      val definition = SceneDraft.property(schema, code)
      if (code == "temp_unit") continue
      if (definition == null || definition.optString("subType") != "RW" || !AutomationActionPolicy.stable(code)) {
        fields += PropField.Retained(label, RoutinesStore.settingValue(code, property) + " · kept as is")
        continue
      }
      val options = definition.optJSONArray("specs")
      if (options != null) {
        val opts = (0 until options.length()).map { p -> options.getJSONObject(p).let { it.optString("value") to it.optString("name") } }
        val value = property.opt("value").toString()
        if (opts.none { it.first == value }) throw IllegalArgumentException("Scene contains an unsupported property value")
        fields += PropField.Choice(label, property, code, opts, mutableStateOf(value), definition)
      } else if (definition.optJSONObject("specs") != null) {
        val f = numberField(label, property, code, definition, property.opt("value").toString(), if (code == "temp_set") "C" else "", false)
        fields += f ?: PropField.Retained(label, "This value can't be edited here")
      } else fields += PropField.Retained(label, "This value can't be edited here")
    }
    sections += device.optString("deviceName", "Device") to fields.sortedBy { fieldOrder(it.label) }
  }
  return SceneForm(draft, original, schemas, sections)
}

@Composable
fun SceneEditorScreen(sceneId: String?, fromAutomationId: String?, onDone: () -> Unit) {
  // Neither an existing scene nor a source automation: build one from scratch.
  if (sceneId == null && fromAutomationId == null) {
    NewSceneScreen(onDone)
    return
  }
  val store = AppGraph.routines ?: return
  val creating = sceneId == null
  // Snapshot once: the editor works against the copy it was opened with (the fingerprint guard checks it).
  var baseline by remember { mutableStateOf(run { val state = store.state.value; if (creating) state.automations.firstOrNull { it.id == fromAutomationId }?.let { it.fid to it.entry } else state.scenes.firstOrNull { it.id == sceneId }?.let { it.fid to it.entry } }) }
  var form by remember { mutableStateOf<SceneForm?>(null) }
  var loadError by remember { mutableStateOf<String?>(null) }
  var attempt by remember { mutableStateOf(0) }
  var review by remember { mutableStateOf(false) }
  var problem by remember { mutableStateOf<String?>(null) }
  var result by remember { mutableStateOf<RoutineResult?>(null) }
  var busy by remember { mutableStateOf(false) }
  var favouriteResult by remember { mutableStateOf<RoutineResult?>(null) }
  val scope = rememberCoroutineScope()
  val title = if (creating) "New scene" else "Edit scene"

  LaunchedEffect(attempt) {
    loadError = null
    val entry = baseline?.second
    val original = entry?.optJSONObject("response")?.optJSONObject("data")
    if (entry == null || original == null) {
      loadError = "This routine isn't fully loaded. Go back and refresh."
      return@LaunchedEffect
    }
    try {
      val list = if (creating) original.getJSONArray("actions") else original.getJSONObject("sceneInfo").getJSONArray("metaDataList")
      val schemas = store.schemas((0 until list.length()).map { list.getJSONObject(it).optString("productKey") })
      val draft = if (creating) SceneDraft.fromAutomation(original, schemas) else JSONObject(original.toString())
      form = buildSceneForm(draft, if (creating) null else original, schemas)
    } catch (e: Exception) {
      loadError = e.message ?: "Couldn't load this scene. Check your connection and try again."
    }
  }

  val f = form
  val base = baseline
  if (f == null || base == null) {
    LoadingEditor(title, loadError, onDone) { attempt++ }
    return
  }

  EditorScaffold(
    title,
    onBack = onDone,
    primary = if (creating) "Review and create" else "Review changes",
    onPrimary = {
      try {
        f.apply()
        SceneDraft.validate(f.draft, f.schemas, f.original)
        review = true
      } catch (e: Exception) {
        problem = e.message ?: "Check the scene settings."
      }
    },
    busy = busy,
  ) {
    FieldLabel("Name")
    NameField(f.name, 20) { f.name = it }
    Spacer(Modifier.height(12.dp))
    Group {
      ListRow(
        "Favourite",
        subtitle = if (creating) "Shown on Home for quick access" else "Shown on Home. Changes right away.",
        icon = Icons.Rounded.Star,
        iconTint = Coolhome.colors.warn,
        chevron = false,
        trailing = {
          CoolSwitch(f.favourite, { on ->
            if (creating) f.favourite = on
            else if (!busy) {
              // Official editor: the star is sent at once with batchAdd/DeleteCommonScene (CreateSceneActivity:203-213).
              busy = true
              scope.launch {
                val r = store.favourite(base.first, base.second, on)
                busy = false
                val fresh = store.state.value.scenes.firstOrNull { it.id == sceneId }
                if (r is RoutineResult.Done && r.confirmed && fresh != null) {
                  f.favourite = on
                  baseline = fresh.fid to fresh.entry
                } else favouriteResult = r
              }
            }
          })
        },
      )
    }
    FieldLabel("Icon")
    if (f.icon < 0) Text("This scene uses an icon that isn't in the list. It's kept unless you pick one.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(start = 6.dp, bottom = 8.dp))
    SceneIconPicker(f.icon) { f.icon = it }
    f.sections.forEach { (device, fields) ->
      Spacer(Modifier.height(18.dp))
      SectionLabel(device)
      PropEditors(fields)
    }
    Spacer(Modifier.height(20.dp))
    Text("Saving a scene never runs it. Automations that use this scene will use the new settings.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(horizontal = 6.dp))
  }

  if (review)
    ConfirmSheet(
      if (creating) "Create ${f.name.trim()}?" else "Save ${f.name.trim()}?",
      "Nothing is sent to your AC when you save.",
      if (creating) "Create" else "Save",
      onConfirm = {
        busy = true
        scope.launch {
          val r = store.scene(base.first, base.second, f.draft, if (creating) "create" else "edit")
          busy = false
          review = false
          result = r
        }
      },
      onDismiss = { if (!busy) review = false },
      busy = busy,
      details = { ActionsGroup(RoutinesStore.sceneActions(f.draft)) },
    )
  favouriteResult?.let { r -> MessageSheet(r.title(), r.detail()) { favouriteResult = null } }
  problem?.let { MessageSheet("Check the scene", it) { problem = null } }
  result?.let { r ->
    when (r) {
      is RoutineResult.Done -> MessageSheet(r.title, r.detail) { result = null; onDone() }
      is RoutineResult.Failed -> MessageSheet(r.title, r.detail) { result = null }
    }
  }
}
