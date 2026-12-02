package net.coolhome.companion

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.ui.account.AccountScreen
import net.coolhome.companion.ui.components.pressable
import net.coolhome.companion.ui.device.DeviceScreen
import net.coolhome.companion.ui.home.HomeScreen
import net.coolhome.companion.ui.login.LoginScreen
import net.coolhome.companion.ui.routines.AutomationEditorScreen
import net.coolhome.companion.ui.routines.RoutinesScreen
import net.coolhome.companion.ui.routines.SceneEditorScreen
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.CoolhomeTheme
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

class AppActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
    )
    super.onCreate(savedInstanceState)
    setContent {
      val hide by AppGraph.prefs.hideContent.collectAsStateWithLifecycle()
      LaunchedEffect(hide) {
        if (hide) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
      }
      CoolhomeTheme {
        val signedIn by AppGraph.signedIn.collectAsStateWithLifecycle()
        Crossfade(signedIn, label = "auth") { if (it) AppNav() else LoginScreen() }
      }
    }
  }
}

private object Routes {
  const val HOME = "home"
  const val ROUTINES = "routines?tab={tab}"
  const val ACCOUNT = "account"
  const val DEVICE = "device/{id}"
  const val AUTOMATION = "automation?id={id}&copy={copy}"
  const val SCENE = "scene?id={id}&from={from}"
}

private data class Tab(val route: String, val nav: String, val label: String, val icon: ImageVector)

private val tabs =
  listOf(
    Tab(Routes.HOME, "home", "Home", Icons.Rounded.Home),
    Tab(Routes.ROUTINES, "routines?tab=automations", "Routines", Icons.Rounded.Schedule),
    Tab(Routes.ACCOUNT, "account", "Account", Icons.Rounded.Person),
  )

@Composable
private fun AppNav() {
  val nav = rememberNavController()
  val entry by nav.currentBackStackEntryAsState()
  val route = entry?.destination?.route
  val onTab = tabs.any { it.route == route } || route == null
  Box(Modifier.fillMaxSize().background(Coolhome.colors.page)) {
    NavHost(
      nav,
      startDestination = Routes.HOME,
      enterTransition = { fadeIn(tween(220)) + slideInHorizontally(tween(260)) { it / 12 } },
      exitTransition = { fadeOut(tween(180)) },
      popEnterTransition = { fadeIn(tween(220)) },
      popExitTransition = { fadeOut(tween(180)) + slideOutHorizontally(tween(240)) { it / 12 } },
    ) {
      composable(Routes.HOME, enterTransition = { fadeIn(tween(200)) }, exitTransition = { fadeOut(tween(150)) }) {
        HomeScreen(
          onDevice = { nav.navigate("device/${it.id}") },
          onRoutines = { nav.switchTab("routines?tab=automations") },
          onScene = { nav.switchTab("routines?tab=scenes") },
        )
      }
      composable(
        Routes.ROUTINES,
        arguments = listOf(navArgument("tab") { type = NavType.StringType; defaultValue = "automations" }),
        enterTransition = { fadeIn(tween(200)) },
        exitTransition = { fadeOut(tween(150)) },
      ) { e ->
        RoutinesScreen(
          initialTab = e.arguments?.getString("tab") ?: "automations",
          onEditAutomation = { id, copy -> nav.navigate("automation?id=$id&copy=$copy") },
          onEditScene = { id, from -> nav.navigate("scene?id=${id ?: ""}&from=${from ?: ""}") },
        )
      }
      composable(Routes.ACCOUNT, enterTransition = { fadeIn(tween(200)) }, exitTransition = { fadeOut(tween(150)) }) { AccountScreen() }
      composable(Routes.DEVICE, arguments = listOf(navArgument("id") { type = NavType.StringType })) { e ->
        val id = e.arguments?.getString("id")
        val devices by AppGraph.devices.collectAsStateWithLifecycle()
        val device = devices.devices.firstOrNull { it.id == id }
        val controller = device?.let { AppGraph.controller(it) }
        if (device != null && controller != null)
          DeviceScreen(
            controller,
            device.name,
            onBack = { nav.popBackStack() },
            onSchedules = { nav.switchTab("routines?tab=automations") },
            onRename = { AppGraph.renameDevice(device, it) },
          )
        else LaunchedEffect(Unit) { nav.popBackStack() }
      }
      composable(
        Routes.AUTOMATION,
        arguments =
          listOf(
            navArgument("id") { type = NavType.StringType; defaultValue = "" },
            navArgument("copy") { type = NavType.BoolType; defaultValue = false },
          ),
      ) { e ->
        AutomationEditorScreen(e.arguments?.getString("id") ?: "", e.arguments?.getBoolean("copy") ?: false, onDone = { nav.popBackStack() })
      }
      composable(
        Routes.SCENE,
        arguments =
          listOf(
            navArgument("id") { type = NavType.StringType; defaultValue = "" },
            navArgument("from") { type = NavType.StringType; defaultValue = "" },
          ),
      ) { e ->
        SceneEditorScreen(
          sceneId = e.arguments?.getString("id").orEmpty().ifEmpty { null },
          fromAutomationId = e.arguments?.getString("from").orEmpty().ifEmpty { null },
          onDone = { nav.popBackStack() },
        )
      }
    }
    AnimatedVisibility(
      onTab,
      modifier = Modifier.align(Alignment.BottomCenter),
      enter = fadeIn() + slideInVertically { it / 2 },
      exit = fadeOut() + slideOutVertically { it / 2 },
    ) {
      PillBar(route) { nav.switchTab(it) }
    }
  }
}

private fun NavHostController.switchTab(target: String) {
  navigate(target) {
    popUpTo(Routes.HOME) { saveState = true }
    launchSingleTop = true
    restoreState = false
  }
}

@Composable
private fun PillBar(route: String?, onSelect: (String) -> Unit) {
  Row(
    Modifier.navigationBarsPadding()
      .padding(bottom = 14.dp)
      .shadow(24.dp, Radii.pill, ambientColor = Color(0x33000000), spotColor = Color(0x40000000))
      .clip(Radii.pill)
      .background(Coolhome.colors.surfaceRaised.copy(alpha = 0.97f))
      .border(1.dp, Coolhome.colors.hairline, Radii.pill)
      .padding(6.dp),
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    tabs.forEach { t ->
      val selected = route == t.route || (route == null && t.route == Routes.HOME)
      val bg by animateColorAsState(if (selected) Coolhome.colors.ink else Color.Transparent, tween(250), label = "tab")
      val fg by animateColorAsState(if (selected) Coolhome.colors.page else Coolhome.colors.inkSoft, tween(250), label = "tabf")
      Row(
        Modifier.height(48.dp)
          .clip(Radii.pill)
          .background(bg)
          .semantics { this.selected = selected }
          .pressable(role = Role.Tab) { if (!selected) onSelect(t.nav) }
          .padding(horizontal = if (selected) 18.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(t.icon, t.label, tint = fg, modifier = Modifier.size(22.dp))
        AnimatedVisibility(selected) {
          Row {
            Spacer(Modifier.width(8.dp))
            Text(t.label, style = Type.captionStrong, color = fg)
          }
        }
      }
    }
  }
}
