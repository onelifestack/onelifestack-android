package com.onelifestack.android.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.onelifestack.android.pairing.NewDeviceDriver
import com.onelifestack.android.pairing.QrImage

/** Functional first (plan 4: polish later). Buttons are at least 48 dp tall; every screen scrolls for large fonts. */
@Composable
fun AppScreens(model: AppController, screen: Screen) {
    // Screens the app may start on leave it on Back (Nav.Back.Exit); everything else is handled by Nav.
    BackHandler(enabled = Nav.back(screen, "") != Nav.Back.Exit) { model.back() }
    SecureWhile(screen.secret)
    when (screen) {
        Screen.Loading -> Page { Busy() }
        Screen.StartFailed -> Page {
            Title("Something went wrong")
            Body("This phone couldn't read its saved sign-in just now. Nothing was removed.")
            Primary("Try again", onClick = model::retryStart)
        }
        Screen.Lost -> Page {
            Title("Sign in again")
            Body("This phone can no longer read its saved sign-in (its secure key store lost the key), so it was cleared. Anything already synced to your other devices is still there. Sign in again to add this phone back.")
            Primary("OK", onClick = model::lostSeen)
        }
        is Screen.Welcome -> Page {
            Title("OneLifeStack")
            Body("Your screen time and reminders, kept private across your devices.")
            screen.note?.let { Error(it) }
            Primary("Create account", onClick = model::goCreate)
            Secondary("Sign in with another device", onClick = model::showCode)
            Secondary("Sign in with email", onClick = model::goSignIn)
        }
        is Screen.Create -> CreateForm(model, screen)
        is Screen.ShowWords -> Page {
            Title("Your 12 recovery words")
            Body("Write these down, in order, and keep them somewhere safe. They are the only way back into your data if you lose all your devices. We can't recover them for you.")
            screen.words.forEachIndexed { i, w -> Text("${i + 1}. $w", style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace) }
            Primary("I've written them down") { model.wordsWritten(screen) }
        }
        is Screen.Quiz -> QuizForm(model, screen)
        is Screen.SignIn -> SignInForm(model, screen)
        is Screen.EnterWords -> when {
            screen.takesTypedWords -> WordsForm(model, screen)
            screen.empty -> NewWordsOnly(model, screen)
            else -> Page { // devices but no check: typed words can't be checked (ruling 2)
                Title("Your recovery words")
                Body("Your words can't be checked yet, because this account has no recovery check. Add this phone from one of your other devices instead.")
                Primary("Use another device instead") { model.back(); model.showCode() }
                TextButton(onClick = model::back, modifier = Modifier.heightIn(min = 48.dp)) { Text("Back") }
            }
        }
        is Screen.ShowCode -> ShowCode(model, screen)
        Screen.Finishing -> Page {
            // no Cancel: the account is being stored on this phone
            Title("Finishing")
            Body("Adding this phone to your account. This takes a moment.")
            Busy()
        }
        is Screen.Home -> Page {
            Title("You're signed in")
            Body("Signed in as ${screen.email}. Screen time arrives in the next update.")
            screen.note?.let { Error(it) }
            Primary("Devices", onClick = model::goDevices)
        }
        is Screen.Devices -> Page {
            Title("Devices")
            screen.note?.let { Body(it) }
            screen.error?.let { Error(it) }
            when (val list = screen.list) {
                null -> if (screen.error == null) Busy()
                else -> list.forEach { d ->
                    Body(d.name + (if (d.current) " (this phone)" else "") + (if (!d.live) " · signed out" else ""))
                }
            }
            Primary("Scan a code", onClick = model::goScan)
            Secondary("Type a code", onClick = model::goTypeCode)
            TextButton(onClick = model::back, modifier = Modifier.heightIn(min = 48.dp)) { Text("Back") }
        }
        is Screen.TypeCode -> TypeCodeForm(model, screen)
        is Screen.Scan -> Page {
            Title("Scan a code")
            Body("Point the camera at the code on the new device.")
            if (screen.error != null) {
                // stop scanning: the same code is likely still in view, and re-claiming it would hit the rate limit
                Error(screen.error)
                Primary("Scan again", onClick = model::goScan)
            } else {
                QrScanner(onCode = model::scanned, onUnavailable = { model.goTypeCode() })
            }
            Secondary("Type the code instead", onClick = model::goTypeCode)
        }
        is Screen.Approve -> Page {
            Title("Check the numbers")
            Body("Add ${screen.deviceName.ifBlank { "this device" }} only if it shows the same numbers:")
            Digits(screen.digits)
            screen.error?.let { Error(it) }
            if (screen.busy) {
                Busy()
                Body("If the new device already got the approval, it joins anyway; you can remove it in Devices.")
                Secondary("Stop waiting", onClick = model::back)
            } else {
                Primary("They match, add it") { model.approve(screen) }
                Secondary("They don't match", onClick = model::back)
            }
        }
    }
}

@Composable
private fun CreateForm(model: AppController, s: Screen.Create) = Page {
    var email by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var invite by rememberSaveable { mutableStateOf("") }
    Title("Create account")
    Field("Your name", name, { name = it })
    Field("Email", email, { email = it }, KeyboardType.Email)
    Field("Password (8 or more characters)", password, { password = it }, KeyboardType.Password, secret = true)
    Field("Invite code (if you have one)", invite, { invite = it })
    s.error?.let { Error(it) }
    if (s.busy) Busy() else {
        Primary("Create account", enabled = email.isNotBlank() && password.length >= 8 && name.isNotBlank()) {
            model.create(email, password, name, invite)
        }
        TextButton(onClick = model::back, modifier = Modifier.heightIn(min = 48.dp)) { Text("Back") }
    }
}

@Composable
private fun QuizForm(model: AppController, s: Screen.Quiz) = Page {
    val answers = remember(s.quiz) { s.quiz.positions.map { mutableStateOf("") } }
    Title("Check three words")
    Body("Type these words from your list, to be sure they were written down right.")
    s.quiz.positions.forEachIndexed { i, p ->
        // Password type: keyboards must not learn the recovery words
        Field("Word ${p + 1}", answers[i].value, { answers[i].value = it }, KeyboardType.Password)
    }
    s.error?.let { Error(it) }
    if (s.busy) Busy() else {
        Primary("Check", enabled = answers.all { it.value.isNotBlank() }) { model.checkQuiz(s, answers.map { it.value }) }
        Secondary("Show the words again") { model.showWordsAgain(s) }
    }
}

@Composable
private fun SignInForm(model: AppController, s: Screen.SignIn) = Page {
    var email by rememberSaveable(s.email) { mutableStateOf(s.email) }
    var password by remember { mutableStateOf("") }
    Title(if (s.again) "Sign in again" else "Sign in with email")
    if (s.again) Body("Your sign-in ended. Sign in with your password; this phone keeps its data.")
    Field("Email", email, { email = it }, KeyboardType.Email)
    Field("Password", password, { password = it }, KeyboardType.Password, secret = true)
    s.error?.let { Error(it) }
    if (s.busy) Busy() else {
        Primary("Sign in", enabled = email.isNotBlank() && password.isNotEmpty()) { model.signIn(s.again, email, password) }
        if (s.again) {
            var confirming by rememberSaveable { mutableStateOf(false) }
            if (!confirming) {
                Secondary("Use another account") { confirming = true }
            } else {
                Error(
                    "This removes ${s.email.ifBlank { "the account" }} from this phone, including its key. " +
                        "If this is your only device, you'll need your 12 recovery words to get back in.",
                )
                Secondary("Remove it from this phone", onClick = model::forgetAccount)
                TextButton(onClick = { confirming = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Keep it") }
            }
        } else {
            TextButton(onClick = model::back, modifier = Modifier.heightIn(min = 48.dp)) { Text("Back") }
        }
    }
}

@Composable
private fun WordsForm(model: AppController, s: Screen.EnterWords) = Page {
    var typed by remember { mutableStateOf("") }
    Title("Your recovery words")
    Body("Type your 12 words, in order, with spaces between them.")
    OutlinedTextField(
        typed, { typed = it }, Modifier.fillMaxWidth().heightIn(min = 120.dp),
        label = { Text("12 words") },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
    )
    s.error?.let { Error(it) }
    if (s.busy) Busy() else {
        Primary("Continue", enabled = typed.isNotBlank()) { model.enterWords(s, typed) }
        Secondary("Use another device instead") { model.back(); model.showCode() }
    }
}

/** An empty account has no check for typed words to open (ruling 2): it can only get fresh ones. */
@Composable
private fun NewWordsOnly(model: AppController, s: Screen.EnterWords) = Page {
    Title("Your recovery words")
    Body("This account has no devices and no recovery words yet. Make your 12 words now; you'll write them down next.")
    s.error?.let { Error(it) }
    if (s.busy) Busy() else {
        Primary("I don't have words yet: make new ones") { model.newWords(s) }
        TextButton(onClick = model::back, modifier = Modifier.heightIn(min = 48.dp)) { Text("Back") }
    }
}

@Composable
private fun ShowCode(model: AppController, s: Screen.ShowCode) = Page {
    when (val st = s.state) {
        NewDeviceDriver.State.Starting -> {
            Title("Sign in with another device")
            if (s.error != null) {
                Error(s.error)
                Primary("Start again", onClick = model::showCode)
            } else {
                Busy()
            }
        }
        is NewDeviceDriver.State.ShowCode -> {
            Title("Sign in with another device")
            Body("On a device that's already signed in, open Devices and scan this code, or type it in.")
            Qr(st.qr)
            Text(st.code, style = MaterialTheme.typography.headlineMedium, fontFamily = FontFamily.Monospace)
            if (st.claimed) {
                Body("Another device is using this code. Wait for the numbers.")
                Busy()
            } else {
                Body("The code changes every 30 seconds.")
            }
        }
        is NewDeviceDriver.State.Confirm -> {
            Title("Check the numbers")
            Body("Joining ${st.accountEmail}")
            Digits(st.digits)
            Body("Continue only if the other device shows the same numbers and this is your account.")
            Primary("They match", onClick = model::confirmJoin)
            Secondary("Cancel", onClick = model::back)
        }
        NewDeviceDriver.State.Expired -> {
            Title("Code expired")
            Body("No device finished adding this phone in 10 minutes.")
            Primary("Show a new code", onClick = model::showCode)
        }
        NewDeviceDriver.State.Collecting -> {
            Title("Waiting for the other device")
            Body("Tap \"They match, add it\" on the other device.")
            Body("Keep this screen open until it's done.")
            Busy()
        }
    }
    if (s.state !is NewDeviceDriver.State.Confirm) TextButton(onClick = model::back, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
}

@Composable
private fun TypeCodeForm(model: AppController, s: Screen.TypeCode) = Page {
    var code by rememberSaveable { mutableStateOf("") }
    Title("Type a code")
    Body("Type the code shown on the new device.")
    Field("Code, like ABCD-2345", code, { code = it }, capitalize = true)
    s.error?.let { Error(it) }
    if (s.busy) {
        Body("Waiting for the new device…")
        Busy()
        Secondary("Cancel", onClick = model::back)
    } else {
        Primary("Continue", enabled = code.isNotBlank()) { model.claimTyped(code) }
        TextButton(onClick = model::back, modifier = Modifier.heightIn(min = 48.dp)) { Text("Back") }
    }
}

// ---- pieces ----

@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
    content = content,
)

/** FLAG_SECURE while recovery words are on screen: no screenshots, a blank Recents thumbnail. */
@Composable
private fun SecureWhile(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on) {
        val window = (view.context.findActivity())?.window
        if (on) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (on) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** The progress indicator, named for TalkBack. */
@Composable
private fun Busy() = CircularProgressIndicator(Modifier.semantics { contentDescription = "Working, please wait" })

@Composable private fun Title(text: String) = Text(text, style = MaterialTheme.typography.headlineSmall)

@Composable private fun Body(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge)

@Composable
private fun Error(text: String) = Text(
    text,
    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    color = MaterialTheme.colorScheme.error,
    style = MaterialTheme.typography.bodyLarge,
)

@Composable
private fun Digits(digits: String) = Text(
    digits.chunked(3).joinToString(" "),
    style = MaterialTheme.typography.displaySmall,
    fontFamily = FontFamily.Monospace,
)

@Composable
private fun Primary(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled) { Text(text) }

@Composable
private fun Secondary(text: String, onClick: () -> Unit) =
    OutlinedButton(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(text) }

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    type: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    capitalize: Boolean = false,
) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(),
    label = { Text(label) },
    singleLine = true,
    visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions = KeyboardOptions(
        keyboardType = type,
        autoCorrectEnabled = false,
        capitalization = if (capitalize) KeyboardCapitalization.Characters else KeyboardCapitalization.None,
    ),
)

/** The pairing QR, black on white whatever the theme, so scanners read it in dark mode too. */
@Composable
private fun Qr(payload: String) {
    val bmp = remember(payload) {
        val q = QrImage.render(payload)
        Bitmap.createBitmap(q.argb, q.size, q.size, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Image(bmp, "Pairing code as a QR code", Modifier.size(240.dp).background(Color.White))
}
