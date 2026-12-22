package com.au12.siphon.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.PlexException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Sign in with Plex, natively: email or username and password, and the authenticator code when the account uses
 * two-step verification. Accounts made with Google, Apple or Facebook have no Plex password, so they use a code at
 * plex.tv/link, which continues by itself once approved. No browser tabs inside the app.
 *
 * [onClose] is there when someone who is signed in is asked to sign in again; it runs when they have, or go back.
 */
@Composable
fun SignInScreen(onClose: (() -> Unit)? = null) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val session = SiphonApp.instance.session
    val scope = rememberCoroutineScope()

    var login by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var needsCode by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var linkCode by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val passwordFocus = remember { FocusRequester() }
    val codeFocus = remember { FocusRequester() }
    // Only the waiting for a code stops with the screen. A sign-in under way finishes in the session, which owns it.
    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    fun submit() {
        if (working) return
        when {
            login.isBlank() -> { error = "Enter the email or username of your Plex account."; return }
            password.isEmpty() -> { error = "Enter your Plex password."; return }
            needsCode && code.length < 6 -> { error = "Enter the 6-digit code from your authenticator app."; return }
        }
        error = null
        working = true
        scope.launch {
            try {
                session.signIn(login, password, if (needsCode) code else null)
                onClose?.invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (e: PlexException.VerificationRequired) {
                needsCode = true
            } catch (e: Exception) {
                error = e.message ?: "Couldn't sign in."
                if (needsCode) code = ""
            } finally {
                working = false
            }
        }
    }

    fun startCode() {
        error = null
        job?.cancel()
        job = scope.launch {
            while (true) {
                try {
                    val pin = session.createPin(false)
                    linkCode = pin.code
                    session.complete(session.waitForToken(pin))
                    onClose?.invoke()
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: PlexException.PinExpired) {
                    continue // codes last 15 minutes; show a fresh one rather than a dead one
                } catch (e: Exception) {
                    error = e.message
                    delay(3000)
                }
            }
        }
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(focusedBorderColor = t.accent, unfocusedBorderColor = t.line,
        focusedTextColor = t.text, unfocusedTextColor = t.text, cursorColor = t.accent, focusedLabelColor = t.accent,
        unfocusedLabelColor = t.text3, focusedContainerColor = t.surface, unfocusedContainerColor = t.surface)

    // With the keyboard up, the fields and the button need all the room there is, above all on a tablet on its side.
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    Box(Modifier.fillMaxSize().background(t.bg).safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 440.dp).verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = if (typing) 8.dp else 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (typing) 10.dp else 16.dp)) {
            if (!typing) {
                BrandMark(76.dp)
                Text(if (onClose == null) "Siphon" else "Sign in again", style = displayStyle(if (onClose == null) 42 else 32), color = t.text)
                Text(if (onClose == null) "Your Plex library, online and off." else "Plex no longer accepts the saved sign-in. Your downloads and library stay as they are.",
                    color = t.text2, textAlign = TextAlign.Center, fontSize = 17.sp, lineHeight = 24.sp)
                Spacer(Modifier.height(8.dp))
            }

            val lc = linkCode
            if (lc != null) {
                Column(Modifier.fillMaxWidth().card(t, 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Go to plex.tv/link on any device and enter", color = t.text2, textAlign = TextAlign.Center)
                    SelectionContainer { Text(lc, color = t.text, fontFamily = FontFamily.Monospace, fontSize = 42.sp, fontWeight = FontWeight.Bold, letterSpacing = 10.sp) }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        var copied by remember { mutableStateOf(false) }
                        LaunchedEffect(copied) { if (copied) { delay(1500); copied = false } }
                        SecondaryButton(if (copied) "Copied" else "Copy code") {
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Plex code", lc))
                            copied = true
                        }
                        SecondaryButton("Open plex.tv/link") {
                            // The system browser, where Plex already knows you, not a tab framed inside Siphon.
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://plex.tv/link")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = t.accent)
                        Spacer(Modifier.width(8.dp))
                        Text("Siphon continues by itself once you approve.", color = t.text3, fontSize = 13.sp)
                    }
                }
                error?.let { Banner(it, "error") }
                TextButton(onClick = { job?.cancel(); job = null; linkCode = null; error = null }) { Text("Back to email and password", color = t.accent) }
            } else {
                OutlinedTextField(login, { login = it; error = null }, Modifier.fillMaxWidth().testTag("signin-login").semantics { contentType = ContentType.Username },
                    label = { Text("Email or username") }, singleLine = true, colors = fieldColors,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }))
                OutlinedTextField(password, { password = it; error = null },
                    Modifier.fillMaxWidth().focusRequester(passwordFocus).testTag("signin-password").semantics { contentType = ContentType.Password },
                    label = { Text("Password") }, singleLine = true, colors = fieldColors,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { TextButton(onClick = { showPassword = !showPassword }) { Text(if (showPassword) "Hide" else "Show", color = t.text3, fontSize = 13.sp) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = if (needsCode) ImeAction.Next else ImeAction.Go, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onGo = { submit() }, onNext = { codeFocus.requestFocus() }))
                AnimatedVisibility(needsCode) {
                    LaunchedEffect(Unit) { runCatching { codeFocus.requestFocus() } }
                    OutlinedTextField(code, { v ->
                        code = v.filter(Char::isDigit).take(6)
                        error = null
                        if (code.length == 6) submit()
                    }, Modifier.fillMaxWidth().focusRequester(codeFocus).testTag("signin-code").semantics { contentType = ContentType.SmsOtpCode },
                        label = { Text("6-digit code from your authenticator") }, singleLine = true, colors = fieldColors,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { submit() }))
                }
                error?.let { Banner(it, "error") }
                PrimaryButton(if (working) "Signing in…" else "Sign in", Modifier.testTag("signin-submit"), enabled = !working) { submit() }
                SecondaryButton("Sign in with a code", Modifier.fillMaxWidth()) { startCode() }
                Text("Use a code if you signed up with Google, Apple or Facebook, or if you'd rather not type a password here.", color = t.text3, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
                if (onClose != null) TextButton(onClick = onClose) { Text("Not now", color = t.text2) }
            }
            Text("Your password goes only to Plex. Siphon keeps just Plex's sign-in token, encrypted on this device. Converting downloads to smaller sizes needs Plex Pass.",
                color = t.text3, fontSize = 12.sp, textAlign = TextAlign.Center)
        }
    }
}
