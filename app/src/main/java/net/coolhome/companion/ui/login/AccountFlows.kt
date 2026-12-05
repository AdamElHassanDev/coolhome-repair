package net.coolhome.companion.ui.login

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.coolhome.companion.QuecAccountClient
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

enum class CodeFlow { SignUp, Reset, Change }

@Composable
private fun fieldColors() =
  OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Coolhome.colors.brand,
    unfocusedBorderColor = Coolhome.colors.hairline,
    focusedContainerColor = Coolhome.colors.surface,
    unfocusedContainerColor = Coolhome.colors.surface,
    disabledContainerColor = Coolhome.colors.surface,
    cursorColor = Coolhome.colors.brand,
  )

private fun friendly(e: Throwable): String =
  when (e) {
    is QuecAccountClient.AccountException -> e.message ?: "Coolhome refused the request"
    is IllegalArgumentException -> e.message ?: "Check what you entered"
    else -> "Couldn't reach Coolhome. Check your connection and try again."
  }

/**
 * Sign-up, forgotten password and change password, as the official app does them: email → 6-digit
 * code (60 s between sends) → new password (6–20, mixed). Sign-up also records the accepted privacy
 * policy and terms versions. Neither signs in automatically; [onDone] gets the email to sign in with.
 */
@Composable
fun CodeFlowScreen(flow: CodeFlow, initialEmail: String, onDone: (email: String, message: String) -> Unit, onCancel: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var step by remember { mutableIntStateOf(0) }
  var email by remember { mutableStateOf(initialEmail) }
  var code by remember { mutableStateOf("") }
  var password by remember { mutableStateOf("") }
  var confirm by remember { mutableStateOf("") }
  var agree by remember { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var cooldown by remember { mutableIntStateOf(0) }
  LaunchedEffect(cooldown > 0) { while (cooldown > 0) { delay(1000); cooldown-- } }
  BackHandler(enabled = !busy) { if (step > 0) step-- else onCancel() }

  fun client() = QuecAccountClient(context.applicationContext)
  fun work(block: suspend () -> Unit) {
    if (busy) return
    busy = true
    error = null
    scope.launch {
      try { block() } catch (e: Exception) { error = friendly(e) } finally { busy = false }
    }
  }
  val type = if (flow == CodeFlow.SignUp) QuecAccountClient.CODE_REGISTER else QuecAccountClient.CODE_RESET

  fun sendCode() = work {
    withContext(Dispatchers.IO) {
      val c = client()
      val registered = c.isRegistered(email.trim())
      if (flow == CodeFlow.SignUp && registered) throw IllegalArgumentException("That email already has an account. Sign in instead.")
      if (flow != CodeFlow.SignUp && !registered) throw IllegalArgumentException("No account uses that email.")
      c.sendCode(email.trim(), type, null)
    }
    cooldown = 60
    code = ""
    step = 1
  }

  Column(Modifier.fillMaxSize().background(Coolhome.colors.page).statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
    Text(
      if (step > 0) "Back" else "Cancel",
      style = Type.captionStrong,
      color = Coolhome.colors.brand,
      modifier = Modifier.padding(top = 8.dp).clip(Radii.pill).clickable(enabled = !busy) { if (step > 0) step-- else onCancel() }.padding(10.dp),
    )
    Spacer(Modifier.height(24.dp))
    Text(
      when (flow) { CodeFlow.SignUp -> "Create an account"; CodeFlow.Reset -> "Reset your password"; CodeFlow.Change -> "Change password" },
      style = Type.display,
      color = Coolhome.colors.ink,
    )
    Spacer(Modifier.height(8.dp))
    Text(
      when (step) {
        0 -> if (flow == CodeFlow.SignUp) "Coolhome will email you a 6-digit code to confirm the address." else "Coolhome will email a 6-digit code to this address."
        1 -> "Enter the 6-digit code sent to ${email.trim()}. Check spam if it doesn't arrive."
        else -> "Use 6 to 20 characters. Mix letters with numbers or symbols."
      },
      style = Type.body,
      color = Coolhome.colors.inkSoft,
    )
    Spacer(Modifier.height(28.dp))
    when (step) {
      0 -> {
        OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true, enabled = !busy && flow != CodeFlow.Change,
          shape = Radii.control, colors = fieldColors(), textStyle = Type.body,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
          keyboardActions = KeyboardActions(onDone = { sendCode() }), modifier = Modifier.fillMaxWidth())
        error?.let { Spacer(Modifier.height(12.dp)); Banner(it, Coolhome.colors.danger) }
        Spacer(Modifier.height(24.dp))
        PrimaryButton("Send code", { sendCode() }, busy = busy, enabled = email.isNotBlank())
      }
      1 -> {
        OutlinedTextField(code, { v ->
          val digits = v.filter(Char::isDigit).take(6)
          code = digits
          if (digits.length == 6 && !busy) work {
            withContext(Dispatchers.IO) { client().checkCode(email.trim(), digits, true, null) }
            step = 2
          }
        }, label = { Text("6-digit code") }, singleLine = true, enabled = !busy, shape = Radii.control, colors = fieldColors(),
          textStyle = Type.headline, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
        error?.let { Spacer(Modifier.height(12.dp)); Banner(it, Coolhome.colors.danger) }
        Spacer(Modifier.height(16.dp))
        SecondaryButton(if (cooldown > 0) "Resend in ${cooldown}s" else "Resend code", { sendCode() }, enabled = cooldown == 0 && !busy)
      }
      else -> {
        OutlinedTextField(password, { password = it.take(20) }, label = { Text("New password") }, singleLine = true, enabled = !busy,
          shape = Radii.control, colors = fieldColors(), textStyle = Type.body, visualTransformation = PasswordVisualTransformation(),
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(confirm, { confirm = it.take(20) }, label = { Text("Repeat password") }, singleLine = true, enabled = !busy,
          shape = Radii.control, colors = fieldColors(), textStyle = Type.body, visualTransformation = PasswordVisualTransformation(),
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth())
        val valid = QuecAccountClient.PASSWORD.matcher(password).matches()
        if (password.isNotEmpty() && !valid)
          Text("6–20 characters, not only letters, only numbers or only symbols.", style = Type.caption, color = Coolhome.colors.danger, modifier = Modifier.padding(top = 6.dp))
        if (flow == CodeFlow.SignUp) {
          Spacer(Modifier.height(12.dp))
          Row(Modifier.fillMaxWidth().clip(Radii.control).clickable(enabled = !busy) { agree = !agree }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(agree, { agree = it }, enabled = !busy, colors = CheckboxDefaults.colors(checkedColor = Coolhome.colors.brand))
            Text("I agree to the ", style = Type.caption, color = Coolhome.colors.inkSoft)
            listOf("PRIVACY" to "privacy policy", "SERVICE" to "terms").forEachIndexed { i, (t, label) ->
              if (i > 0) Text(" and ", style = Type.caption, color = Coolhome.colors.inkSoft)
              Text(label, style = Type.captionStrong, color = Coolhome.colors.brand, modifier = Modifier.clickable {
                scope.launch {
                  val url = withContext(Dispatchers.IO) { client().termsUrl(t) } ?: if (t == "PRIVACY") "https://iot.elboni.net/privacy.html" else null
                  if (url == null) error = "The terms couldn't be loaded right now."
                  else try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: ActivityNotFoundException) { error = "No browser is available." }
                }
              })
            }
          }
        }
        error?.let { Spacer(Modifier.height(12.dp)); Banner(it, Coolhome.colors.danger) }
        Spacer(Modifier.height(24.dp))
        PrimaryButton(
          when (flow) { CodeFlow.SignUp -> "Create account"; else -> "Save password" },
          {
            when {
              password != confirm -> error = "The passwords don't match."
              flow == CodeFlow.SignUp && !agree -> error = "Agree to the privacy policy and terms to continue."
              else -> work {
                val pw = password.toCharArray()
                try {
                  withContext(Dispatchers.IO) {
                    val c = client()
                    if (flow == CodeFlow.SignUp) c.register(email.trim(), pw, code, c.termsVersion("PRIVACY"), c.termsVersion("SERVICE"))
                    else c.resetPassword(email.trim(), code, pw)
                  }
                } finally { pw.fill('\u0000') }
                password = ""; confirm = ""
                onDone(email.trim(), if (flow == CodeFlow.SignUp) "Account created. Sign in to continue." else "Password changed. Sign in with the new one.")
              }
            }
          },
          busy = busy,
          enabled = valid && confirm.isNotEmpty(),
        )
      }
    }
    Spacer(Modifier.height(32.dp))
  }
}

/** The official delete-account flow: notice (10 s read), emailed code, then delete now or after 7 days. */
@Composable
fun DeleteAccountSheet(email: String, token: () -> String?, onDeleted: (String) -> Unit, onDismiss: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var step by remember { mutableIntStateOf(0) }
  var wait by remember { mutableIntStateOf(10) }
  var cooldown by remember { mutableIntStateOf(0) }
  var code by remember { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(Unit) { while (wait > 0) { delay(1000); wait-- } }
  LaunchedEffect(cooldown > 0) { while (cooldown > 0) { delay(1000); cooldown-- } }
  fun work(block: suspend () -> Unit) {
    if (busy) return
    busy = true; error = null
    scope.launch { try { block() } catch (e: Exception) { error = friendly(e) } finally { busy = false } }
  }
  fun send() = work {
    withContext(Dispatchers.IO) { QuecAccountClient(context.applicationContext).sendCode(email, QuecAccountClient.CODE_DELETE, token()) }
    cooldown = 60; step = 1
  }
  Sheet(onDismiss, title = "Delete account", subtitle = email, dismissible = !busy) {
    when (step) {
      0 -> {
        Text(
          "Deleting removes the account, every AC linked to it, shares, homes, timers, sleep curves, scenes and automations. The ACs keep working but must be added again to another account.\n\nYou can delete straight away, or in 7 days: signing in again before then cancels it.",
          style = Type.body, color = Coolhome.colors.inkSoft,
        )
        error?.let { Spacer(Modifier.height(12.dp)); Banner(it, Coolhome.colors.danger) }
        Spacer(Modifier.height(20.dp))
        PrimaryButton(if (wait > 0) "Continue (${wait}s)" else "Email me a code", { send() }, color = Coolhome.colors.danger, enabled = wait == 0, busy = busy)
      }
      else -> {
        OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("6-digit code") }, singleLine = true, enabled = !busy,
          shape = Radii.control, colors = fieldColors(), textStyle = Type.headline,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Text(if (cooldown > 0) "Resend in ${cooldown}s" else "Resend code", style = Type.captionStrong,
          color = if (cooldown > 0) Coolhome.colors.inkFaint else Coolhome.colors.brand,
          modifier = Modifier.clickable(enabled = cooldown == 0 && !busy) { send() }.padding(vertical = 6.dp))
        error?.let { Spacer(Modifier.height(12.dp)); Banner(it, Coolhome.colors.danger) }
        Spacer(Modifier.height(16.dp))
        listOf(QuecAccountClient.DELETE_IN_7_DAYS to "Delete in 7 days", QuecAccountClient.DELETE_NOW to "Delete now").forEach { (t, label) ->
          PrimaryButton(label, {
            work {
              withContext(Dispatchers.IO) {
                val c = QuecAccountClient(context.applicationContext)
                c.checkCode(email, code, false, token())
                c.deleteAccount(token(), t)
              }
              onDeleted(if (t == QuecAccountClient.DELETE_NOW) "Account deleted." else "Account will be deleted in 7 days. Sign in before then to cancel.")
            }
          }, color = if (t == QuecAccountClient.DELETE_NOW) Coolhome.colors.danger else Color(0xFFB4532A), enabled = code.length == 6, busy = busy)
          Spacer(Modifier.height(10.dp))
        }
      }
    }
    SecondaryButton("Cancel", onDismiss, enabled = !busy)
    Spacer(Modifier.height(8.dp))
  }
}
