package net.coolhome.companion.ui.household

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.HouseholdStore
import net.coolhome.companion.data.Message
import net.coolhome.companion.data.MessageTab
import net.coolhome.companion.ui.components.EmptyState
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.RoundIconButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.components.pressable
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

/** The official message centre: Device / Smart / System tabs, unread counts, mark read, delete. */
@Composable
fun MessagesScreen(onBack: () -> Unit) {
  val scope = rememberCoroutineScope()
  val counts by HouseholdStore.unread.collectAsStateWithLifecycle()
  var tab by remember { mutableStateOf(MessageTab.Device) }
  var items by remember { mutableStateOf<List<Message>?>(null) }
  var hasMore by remember { mutableStateOf(false) }
  var page by remember { mutableStateOf(1) }
  var loadingMore by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var reload by remember { mutableStateOf(0) }
  var open by remember { mutableStateOf<Message?>(null) }
  var markAll by remember { mutableStateOf(false) }

  LaunchedEffect(tab, reload) {
    items = null
    error = null
    page = 1
    HouseholdStore.messageCounts()
    HouseholdStore.messages(tab, 1).onSuccess { items = it.items; hasMore = it.hasMore }.onFailure { error = it.message }
  }

  SubScreen("Messages", onBack, trailing = {
    val unreadHere = when (tab) { MessageTab.Device -> counts?.device; MessageTab.Smart -> counts?.smart; MessageTab.System -> counts?.system } ?: 0
    if (unreadHere > 0) RoundIconButton(Icons.Rounded.DoneAll, "Mark all as read", { markAll = true })
  }) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      MessageTab.entries.forEach { t ->
        val n = when (t) { MessageTab.Device -> counts?.device; MessageTab.Smart -> counts?.smart; MessageTab.System -> counts?.system } ?: 0
        val selected = t == tab
        Row(
          Modifier.clip(Radii.pill)
            .background(if (selected) Coolhome.colors.ink else Coolhome.colors.surface)
            .pressable(role = Role.Tab) { tab = t }
            .padding(horizontal = 16.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(t.title, style = Type.captionStrong, color = if (selected) Coolhome.colors.page else Coolhome.colors.ink)
          if (n > 0) {
            Spacer(Modifier.width(6.dp))
            Text(if (n > 99) "99+" else "$n", style = Type.micro, color = Coolhome.colors.danger)
          }
        }
      }
    }
    val list = items
    when {
      list == null -> LoadingBox(error) { reload++ }
      list.isEmpty() -> EmptyState(Icons.Rounded.Inbox, "No messages", "Nothing in ${tab.title} yet.")
      else ->
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          items(list, key = { it.id }) { m ->
            Group(Modifier.pressable { open = m }) {
              Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(if (m.read) androidx.compose.ui.graphics.Color.Transparent else Coolhome.colors.danger))
                Spacer(Modifier.width(10.dp))
                androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                  Text(m.title.ifEmpty { "Message" }, style = Type.bodyStrong, color = Coolhome.colors.ink, maxLines = 2)
                  if (m.content.isNotEmpty()) Text(m.content, style = Type.caption, color = Coolhome.colors.inkSoft, maxLines = 3)
                  m.timeMs?.let { Text(formatTime(it), style = Type.micro, color = Coolhome.colors.inkFaint) }
                }
              }
            }
          }
          if (hasMore)
            item {
              SecondaryButton(
                if (loadingMore) "Loading…" else "Load more",
                {
                  loadingMore = true
                  scope.launch {
                    HouseholdStore.messages(tab, page + 1).onSuccess { p ->
                      page++
                      items = (items ?: emptyList()) + p.items.filter { n -> list.none { it.id == n.id } }
                      hasMore = p.hasMore
                    }
                    loadingMore = false
                  }
                },
                enabled = !loadingMore,
              )
            }
        }
    }
  }

  open?.let { m -> MessageSheet(tab, m, page, onDismiss = { open = null }, onChanged = { reload++ }) }
  if (markAll)
    ActionSheet(
      "Mark all ${tab.title} messages as read?",
      "This clears the unread count for this tab on your Coolhome account.",
      "Mark all as read",
      destructive = false,
      action = { HouseholdStore.markRead(tab, null) },
      onDismiss = { markAll = false; reload++ },
    )
}

@Composable
private fun MessageSheet(tab: MessageTab, m: Message, pages: Int, onDismiss: () -> Unit, onChanged: () -> Unit) {
  var delete by remember { mutableStateOf(false) }
  var readResult by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  LaunchedEffect(m.id) {
    // The official list marks a message read when it's opened.
    if (!m.read) {
      readResult = HouseholdStore.markRead(tab, listOf(m.id), pages)
      onChanged()
    }
  }
  if (delete) {
    ActionSheet(
      "Delete this message?",
      "It's removed from your Coolhome account and can't be restored.",
      "Delete",
      destructive = true,
      action = { HouseholdStore.deleteMessage(tab, m, pages) },
      onDismiss = { onDismiss(); onChanged() },
    )
    return
  }
  Sheet(onDismiss = onDismiss, title = m.title.ifEmpty { "Message" }, subtitle = m.timeMs?.let { formatTime(it) }) {
    Text(m.content, style = Type.body, color = Coolhome.colors.ink)
    readResult?.let {
      if (it !is AppGraph.ChangeResult.Done) {
        Spacer(Modifier.height(12.dp))
        ResultBanner(it)
      }
    }
    Spacer(Modifier.height(20.dp))
    PrimaryButton("Delete message", { delete = true }, color = Coolhome.colors.danger)
    Spacer(Modifier.height(10.dp))
    SecondaryButton("Close", onDismiss)
  }
}
