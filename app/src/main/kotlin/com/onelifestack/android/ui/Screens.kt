package com.onelifestack.android.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.onelifestack.android.contract.RecoveryCode
import com.onelifestack.android.contract.RecoveryFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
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
        is Screen.ShowRecovery -> ShowRecoveryCode(model, screen)
        is Screen.ConfirmRecovery -> ConfirmRecoveryForm(model, screen)
        is Screen.SignIn -> SignInForm(model, screen)
        is Screen.EnterRecovery -> when {
            screen.takesTypedCode -> EnterRecoveryForm(model, screen)
            screen.empty -> NewCodeOnly(model, screen)
            else -> Page { // devices but no check: a typed code can't be checked (ruling 2)
                Title("Your recovery code")
                Body("Your code can't be checked yet, because this account has no recovery check. Add this phone from one of your other devices instead.")
                Primary("Use another device instead") { model.back(); model.showCode() }
                BackButton(model)
            }
        }
        is Screen.ShowCode -> ShowCode(model, screen)
        Screen.Finishing -> Page {
            // no Cancel: the account is being stored on this phone
            Title("Finishing")
            Body("Adding this phone to your account. This takes a moment.")
            Busy()
        }
        is Screen.Home -> HomeScreen(model, screen)
        is Screen.Onboard -> OnboardScreen(model, screen)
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

/** A new account's recovery code: 7 groups of 4, Copy (marked sensitive), Save recovery file, then confirm. */
@Composable
private fun ShowRecoveryCode(model: AppController, s: Screen.ShowRecovery) = Page {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var note by remember(s) { mutableStateOf(s.note) }
    // the system "save to" picker (no permission); the text is written off the main thread
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(RecoveryFile.MIME)) { uri ->
        if (uri != null) {
            val text = model.recoveryFile(s, LocalDate.now()).second
            scope.launch { note = RecoverySave.write(Dispatchers.IO, { context.contentResolver.openOutputStream(uri, "w") }, text) }
        }
    }
    Title("Your recovery code")
    Body("This code is the only way back into your data if you lose all your devices. Save it as a file or write it down, and keep it somewhere safe. We can't recover it for you.")
    CodeGroups(s.code)
    Secondary("Copy") { note = copyCode(context, s.code) }
    Secondary("Save recovery file") { save.launch(RecoveryFile.name(s.code)) }
    note?.let { Body(it) }
    Primary(if (s.confirmed) "Continue" else "I've saved my code") { model.recoveryKept(s) }
}

/** The code's 7 groups of 4, large and monospaced; wraps between groups on a narrow screen or a large font. */
@Composable
private fun CodeGroups(code: String) {
    val groups = RecoveryCode.groups(code)
    Text(
        groups.joinToString("  "),
        Modifier.semantics {
            // read group by group, symbol by symbol (TalkBack would try to say "2JST" whole)
            contentDescription = "Recovery code: " + groups.joinToString(", ") { it.toList().joinToString(" ") }
        },
        style = MaterialTheme.typography.headlineSmall,
        fontFamily = FontFamily.Monospace,
    )
}

/** Confirm the code was kept: type its last group, or open the recovery file just saved. */
@Composable
private fun ConfirmRecoveryForm(model: AppController, s: Screen.ConfirmRecovery) = Page {
    val context = LocalContext.current
    var typed by rememberSaveable(s.typed) { mutableStateOf(s.typed) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.confirmFile(s) { readPicked(context, uri) }
    }
    Title("Check your code")
    Body("Type the last group of your code (the last 4 letters and numbers), or open the recovery file you saved.")
    // Password type: keyboards must not learn the code
    Field("Last group", typed, { typed = it.take(12) }, KeyboardType.Password, capitalize = true)
    s.error?.let { Error(it) }
    if (s.busy) Busy() else {
        Primary("Check", enabled = typed.isNotBlank()) { model.confirmTyped(s, typed) }
        Secondary("Open recovery file") { open.launch(RecoveryFile.PICK_TYPES) }
        BackButton(model)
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
                        "If this is your only device, you'll need your recovery code to get back in.",
                )
                Secondary("Remove it from this phone", onClick = model::forgetAccount)
                TextButton(onClick = { confirming = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Keep it") }
            }
        } else {
            TextButton(onClick = model::back, modifier = Modifier.heightIn(min = 48.dp)) { Text("Back") }
        }
    }
}

/** Type the recovery code, or open the recovery file. A code that isn't one is refused before any call. */
@Composable
private fun EnterRecoveryForm(model: AppController, s: Screen.EnterRecovery) = Page {
    val context = LocalContext.current
    var typed by remember { mutableStateOf("") }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.enterCodeFile(s) { readPicked(context, uri) }
    }
    Title("Your recovery code")
    Body("Type your recovery code, or open the recovery file you saved. Capitals, spaces and dashes don't matter.")
    OutlinedTextField(
        typed, { typed = it.take(80) }, Modifier.fillMaxWidth(),
        label = { Text("Recovery code") },
        // Password type: keyboards must not learn the code
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
    )
    s.error?.let { Error(it) }
    if (s.busy) Busy() else {
        Primary("Continue", enabled = typed.isNotBlank()) { model.enterCode(s, typed) }
        Secondary("Open recovery file") { open.launch(RecoveryFile.PICK_TYPES) }
        Secondary("Use another device instead") { model.back(); model.showCode() }
        BackButton(model)
    }
}

/** An empty account has no check for a typed code to open (ruling 2): it can only get a fresh one. */
@Composable
private fun NewCodeOnly(model: AppController, s: Screen.EnterRecovery) = Page {
    Title("Your recovery code")
    Body("This account has no devices and no recovery code yet. Make your code now; you'll save it next.")
    s.error?.let { Error(it) }
    if (s.busy) Busy() else {
        Primary("Make my recovery code") { model.newCode(s) }
        BackButton(model)
    }
}

/** At most 16 KB + 1 of a picked file (the parse refuses more); called by the controller off the main thread. */
private fun readPicked(context: Context, uri: Uri): ByteArray =
    (context.contentResolver.openInputStream(uri) ?: throw IOException("no stream")).use(RecoveryFile::readCapped)

/** Copies [text], marked sensitive from Android 13 (the clipboard preview hides it; keyboards don't suggest it). */
internal fun copySensitive(context: Context, label: String, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return
    val clip = ClipData.newPlainText(label, text)
    if (Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    cm.setPrimaryClip(clip)
}

/** Copies the recovery code (marked sensitive) and clears it from the clipboard 60 s later; returns the note. */
internal fun copyCode(context: Context, code: String): String {
    copySensitive(context, "Recovery code", code)
    CodeClipboard.guard(context).copied(code)
    return ClipboardGuard.note(Build.VERSION.SDK_INT)
}

/** One guard per process: the 60 seconds run on when the screen is left. */
private object CodeClipboard {
    @Volatile private var guard: ClipboardGuard? = null

    fun guard(context: Context): ClipboardGuard = guard ?: synchronized(this) {
        guard ?: ClipboardGuard(
            AndroidClip(context.applicationContext),
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main),
        ).also { guard = it }
    }
}

private class AndroidClip(private val app: Context) : ClipboardGuard.Clip {
    private val cm get() = app.getSystemService(ClipboardManager::class.java)

    // null when the app is in the background (Android 10+ hides the clipboard then): nothing is cleared
    override fun text(): String? = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

    override fun clear() {
        val c = cm ?: return
        if (Build.VERSION.SDK_INT >= 28) c.clearPrimaryClip() else c.setPrimaryClip(ClipData.newPlainText("", ""))
    }
}

@Composable
internal fun BackButton(model: AppController) =
    TextButton(onClick = model::back, modifier = Modifier.heightIn(min = 48.dp)) { Text("Back") }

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
internal fun Page(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
    content = content,
)

/** FLAG_SECURE while the recovery code is on screen: no screenshots, a blank Recents thumbnail. */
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
internal fun Busy() = CircularProgressIndicator(Modifier.semantics { contentDescription = "Working, please wait" })

@Composable internal fun Title(text: String) = Text(text, style = MaterialTheme.typography.headlineSmall)

@Composable internal fun Body(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge)

@Composable
internal fun Error(text: String) = Text(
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
internal fun Primary(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled) { Text(text) }

@Composable
internal fun Secondary(text: String, onClick: () -> Unit) =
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
