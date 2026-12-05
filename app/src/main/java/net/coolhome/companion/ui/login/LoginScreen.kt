package net.coolhome.companion.ui.login

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.util.Patterns
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.coolhome.companion.QuecAuthClient
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.IconBadge
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

@Composable
fun LoginScreen() {
  val context = LocalContext.current
  val focus = LocalFocusManager.current
  val scope = rememberCoroutineScope()
  val request by AppGraph.login.collectAsStateWithLifecycle()
  val saved by AppGraph.accounts.collectAsStateWithLifecycle()
  val activeId by AppGraph.activeId.collectAsStateWithLifecycle()
  var email by remember(request) { mutableStateOf(request.email) }
  var flow by remember { mutableStateOf<CodeFlow?>(null) }
  var done by remember { mutableStateOf<String?>(null) }
  var password by remember { mutableStateOf("") }
  var reveal by remember { mutableStateOf(false) }
  var consent by remember { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var job by remember { mutableStateOf<Job?>(null) }
  DisposableEffect(Unit) { onDispose { job?.cancel() } }

  fun submit() {
    if (busy) return
    val account = email.trim()
    error =
      when {
        !Patterns.EMAIL_ADDRESS.matcher(account).matches() -> "Enter the email you use for Coolhome."
        password.isEmpty() -> "Enter your password."
        !consent -> "Agree to the privacy policy to sign in."
        else -> null
      }
    if (error != null) return
    focus.clearFocus()
    busy = true
    val secret = password.toCharArray()
    job =
      scope.launch {
        val r =
          withContext(Dispatchers.IO) {
            runCatching {
              val client = QuecAuthClient(context.applicationContext)
              try {
                client.login(account, secret)
              } finally {
                client.close()
                secret.fill('\u0000')
              }
            }
          }
        r.onSuccess { session ->
            try {
              password = ""
              AppGraph.onSignedIn(account, session)
            } catch (e: IllegalStateException) {
              password = ""
              error = e.message
            }
          }
          .onFailure { error = it.message ?: "Sign-in didn't complete. Check your connection and try again." }
        busy = false
      }
  }

  val fieldColors =
    OutlinedTextFieldDefaults.colors(
      focusedBorderColor = Coolhome.colors.brand,
      unfocusedBorderColor = Coolhome.colors.hairline,
      focusedContainerColor = Coolhome.colors.surface,
      unfocusedContainerColor = Coolhome.colors.surface,
      cursorColor = Coolhome.colors.brand,
      focusedLabelColor = Coolhome.colors.brand,
    )

  flow?.let { f ->
    CodeFlowScreen(f, email, onDone = { e, msg -> email = e; done = msg; flow = null }, onCancel = { flow = null })
    return
  }
  Column(
    Modifier.fillMaxSize().background(Coolhome.colors.page).statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)
  ) {
    if (request.adding) {
      Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Start) {
        Text(
          "Cancel",
          style = Type.captionStrong,
          color = Coolhome.colors.brand,
          modifier = Modifier.clip(Radii.pill).clickable(enabled = !busy) { AppGraph.cancelLogin() }.padding(10.dp),
        )
      }
      Spacer(Modifier.height(8.dp))
    } else Spacer(Modifier.height(56.dp))
    IconBadge(Icons.Rounded.AcUnit, Coolhome.colors.brand, size = 64.dp)
    Spacer(Modifier.height(28.dp))
    Text(if (request.adding) "Add a Coolhome account" else "Sign in to Coolhome", style = Type.display, color = Coolhome.colors.ink)
    Spacer(Modifier.height(8.dp))
    Text("Sign in with your Coolhome account, or create one below.", style = Type.body, color = Coolhome.colors.inkSoft)
    done?.let {
      Spacer(Modifier.height(16.dp))
      Banner(it, Coolhome.colors.brand)
    }
    request.notice?.let {
      Spacer(Modifier.height(16.dp))
      Banner(it, Coolhome.colors.warn)
    }
    // Other saved accounts that are still signed in: one tap to switch instead of typing a password.
    val others = saved.filter { it.signedIn && it.id != activeId }
    if (others.isNotEmpty() && !request.adding) {
      Spacer(Modifier.height(20.dp))
      Text("Continue with a saved account", style = Type.captionStrong, color = Coolhome.colors.inkSoft)
      Spacer(Modifier.height(8.dp))
      others.forEach { a ->
        Row(
          Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(Radii.control).background(Coolhome.colors.surface)
            .border(1.dp, Coolhome.colors.hairline, Radii.control)
            .clickable(enabled = !busy) { AppGraph.switchAccount(a.id) }.padding(horizontal = 16.dp, vertical = 14.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(a.email.ifEmpty { "Coolhome account" }, style = Type.body, color = Coolhome.colors.ink, modifier = Modifier.weight(1f))
          Text("Switch", style = Type.captionStrong, color = Coolhome.colors.brand)
        }
      }
      Spacer(Modifier.height(12.dp))
      Text("Or sign in again", style = Type.captionStrong, color = Coolhome.colors.inkSoft)
    }
    Spacer(Modifier.height(32.dp))
    OutlinedTextField(
      email,
      { email = it },
      label = { Text("Email") },
      singleLine = true,
      enabled = !busy,
      shape = Radii.control,
      colors = fieldColors,
      textStyle = Type.body,
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
      modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
      password,
      { password = it },
      label = { Text("Password") },
      singleLine = true,
      enabled = !busy,
      shape = Radii.control,
      colors = fieldColors,
      textStyle = Type.body,
      visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions(onDone = { submit() }),
      trailingIcon = {
        IconButton({ reveal = !reveal }) {
          Icon(if (reveal) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (reveal) "Hide password" else "Show password", tint = Coolhome.colors.inkSoft)
        }
      },
      modifier = Modifier.fillMaxWidth(),
    )
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
      Text(
        "Forgot password?",
        style = Type.captionStrong,
        color = Coolhome.colors.brand,
        modifier =
          Modifier.clip(Radii.pill).clickable(enabled = !busy) { flow = CodeFlow.Reset }.padding(10.dp),
      )
    }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth().clip(Radii.control).clickable(enabled = !busy) { consent = !consent }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
      Checkbox(consent, { consent = it }, enabled = !busy, colors = CheckboxDefaults.colors(checkedColor = Coolhome.colors.brand))
      Text("I agree to the ", style = Type.caption, color = Coolhome.colors.inkSoft)
      Text(
        "privacy policy",
        style = Type.captionStrong,
        color = Coolhome.colors.brand,
        modifier =
          Modifier.clickable {
            try {
              context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://iot.elboni.net/privacy.html")))
            } catch (_: ActivityNotFoundException) {
              error = "No browser is available to open the privacy policy."
            }
          },
      )
    }
    if (error != null) {
      Spacer(Modifier.height(12.dp))
      Banner(error!!, Coolhome.colors.danger)
    }
    Spacer(Modifier.height(24.dp))
    PrimaryButton(if (request.adding) "Add account" else "Sign in", { submit() }, busy = busy)
    Spacer(Modifier.height(10.dp))
    net.coolhome.companion.ui.components.SecondaryButton("Create an account", { flow = CodeFlow.SignUp }, enabled = !busy)
    Spacer(Modifier.height(20.dp))
    Text(
      "Your password is sent only to Coolhome and is never stored on this phone. The app keeps each account's session, encrypted, so you can switch between them.",
      style = Type.caption,
      color = Coolhome.colors.inkFaint,
    )
    Spacer(Modifier.height(32.dp))
  }
}
