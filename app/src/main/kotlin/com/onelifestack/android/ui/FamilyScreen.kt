package com.onelifestack.android.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.onelifestack.android.family.FamilyText
import com.onelifestack.android.family.OlsFamily
import com.onelifestack.android.family.OlsFamilyApp

/** One row of the family list: [installed] (it can be opened), [current] (this app). */
internal data class FamilyRow(val app: OlsFamilyApp, val installed: Boolean, val current: Boolean)

/** The rows as this phone has them (needs the manifest's `<queries>` for the family packages). */
internal fun familyRows(context: Context): List<FamilyRow> {
    val me = OlsFamily.byPackage(context.packageName)
    return OlsFamily.all.map { a ->
        FamilyRow(a, installed = context.packageManager.getLaunchIntentForPackage(a.packageName) != null, current = a == me || a == OlsFamily.Main)
    }
}

/** Opens [app] when installed, else its Google Play listing (the Play Store app, then the browser). */
internal fun openOrGet(context: Context, app: OlsFamilyApp) {
    val launch = context.packageManager.getLaunchIntentForPackage(app.packageName)
    val tries = listOfNotNull(
        launch?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://play.google.com/store/apps/details?id=${app.packageName}"))
            .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
    for (i in tries) {
        try {
            context.startActivity(i)
            return
        } catch (e: ActivityNotFoundException) {
            // the next way
        }
    }
}

/** "More from OneLifeStack": every family app, Open when installed, else Get on Google Play; this app is marked. */
@Composable
internal fun FamilyScreen(model: AppController) = Page {
    val context = LocalContext.current
    var rows by remember { mutableStateOf(familyRows(context)) }
    // an app got from Google Play meanwhile shows Open when this screen comes back
    LifecycleResumeEffect(Unit) {
        rows = familyRows(context)
        onPauseOrDispose { }
    }
    Text(FamilyText.HEADING, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
    Body(FamilyText.INTRO)
    rows.forEach { r ->
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(r.app.name, style = MaterialTheme.typography.titleMedium)
                Text(r.app.oneLine, style = MaterialTheme.typography.bodyMedium)
                if (r.current) {
                    Text(FamilyText.THIS_APP, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                } else if (r.installed) {
                    Secondary(FamilyText.OPEN) { openOrGet(context, r.app) }
                } else {
                    Primary(FamilyText.GET) { openOrGet(context, r.app) }
                }
            }
        }
    }
    BackButton(model)
}
