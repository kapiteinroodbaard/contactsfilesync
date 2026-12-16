package org.jw.contactsfilesync.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Android's "Manage app if unused" (app hibernation): after ~3 months without the user *opening*
 * the app — background syncs don't count — the system puts it in the stopped state (no jobs run)
 * and auto-revokes the contacts permission, so sync stops silently. Reopening the app un-stops it,
 * but the permission stays revoked until re-granted. Only the user can turn it off, and a
 * hibernated app can't run to warn anyone, so the UI checks up front and nags until it's off.
 */
fun isExemptFromHibernation(context: Context): Boolean =
    context.packageManager.isAutoRevokeWhitelisted

/** Exemption state, re-checked on every resume (e.g. when returning from the settings page). */
@Composable
fun rememberHibernationExempt(): Boolean = rememberCheckedOnResume(::isExemptFromHibernation)

/** [check]'s result, re-evaluated on every resume so it reflects changes made in system settings. */
@Composable
fun rememberCheckedOnResume(check: (Context) -> Boolean): Boolean {
    val context = LocalContext.current
    var value by remember { mutableStateOf(check(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) value = check(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return value
}

/** Returns an action that opens this app's info page, which holds the "Manage app if unused" switch. */
@Composable
fun rememberOpenHibernationSettings(): () -> Unit {
    val context = LocalContext.current
    // The platform requires this intent to be started for a result; the state itself is
    // refreshed by rememberHibernationExempt() on resume.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    return {
        val intent = runCatching {
            IntentCompat.createManageUnusedAppRestrictionsIntent(context, context.packageName)
        }.getOrElse {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        }
        runCatching { launcher.launch(intent) }
    }
}
