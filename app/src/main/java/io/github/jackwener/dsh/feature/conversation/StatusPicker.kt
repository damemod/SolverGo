package io.github.jackwener.dsh.feature.conversation

import android.app.Notification
import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.tools.safRootsStore
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.service.DshAccessibilityService
import io.github.jackwener.dsh.service.DshNotificationListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Collects the device facts offered by F-02 on demand; nothing is read until the user opens the picker. */
suspend fun collectStatusBundle(context: Context, settings: Settings): StatusBundle {
    val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
    val foreground = DshAccessibilityService.foregroundPackage.value?.let { pkg ->
        runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString() }
            .getOrDefault(pkg)
    }
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    val network = cm?.activeNetwork?.let { net ->
        val caps = cm.getNetworkCapabilities(net)
        when {
            caps == null -> "unknown"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
    }
    val safRoots = safRootsStore(context).roots.value.map { it.path }
    // Package + title only (no body text), user-blocked apps skipped, then StatusBundle's privacy redaction.
    val blocked = settings.notificationBlocked
    val notifications = DshNotificationListener.instance?.activeNotifications.orEmpty()
        .filter { it.packageName !in blocked }
        .sortedByDescending { it.postTime }.take(5)
        .mapNotNull { sbn ->
            val title = (sbn.notification.extras.getCharSequence(Notification.EXTRA_TITLE)
                ?: sbn.notification.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE))?.toString()
            listOfNotNull(sbn.packageName, title?.take(80)).joinToString(" · ")
        }
    return StatusBundle(time, foreground, network, safRoots, notifications)
}

/** F-02: the user picks which read-only facts to attach; notifications are opt-in (sensitive). */
@Composable
fun StatusPickerDialog(
    bundle: StatusBundle,
    selected: Set<StatusBundle.Field>,
    onToggle: (StatusBundle.Field) -> Unit,
    onDismiss: () -> Unit,
    onAttach: () -> Unit,
) {
    val labels = mapOf(
        StatusBundle.Field.TIME to stringResource(R.string.status_bundle_field_time),
        StatusBundle.Field.FOREGROUND to stringResource(R.string.status_bundle_field_foreground),
        StatusBundle.Field.NETWORK to stringResource(R.string.status_bundle_field_network),
        StatusBundle.Field.SAF_ROOTS to stringResource(R.string.status_bundle_field_saf_roots),
        StatusBundle.Field.NOTIFICATIONS to stringResource(R.string.status_bundle_field_notifications),
    )
    DDialog(onDismiss, stringResource(R.string.status_bundle_title),
        buttons = {
            DButton(stringResource(R.string.cancel), onDismiss, variant = io.github.jackwener.dsh.core.designsystem.BtnVariant.Outline)
            DButton(stringResource(R.string.status_bundle_attach, selected.size), onAttach,
                enabled = selected.isNotEmpty())
        }) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            StatusBundle.Field.entries.forEach { field ->
                val value = when (field) {
                    StatusBundle.Field.TIME -> bundle.time
                    StatusBundle.Field.FOREGROUND -> bundle.foreground
                    StatusBundle.Field.NETWORK -> bundle.network
                    StatusBundle.Field.SAF_ROOTS -> bundle.safRoots.joinToString(", ")
                    StatusBundle.Field.NOTIFICATIONS -> bundle.notifications.joinToString("; ")
                }
                SettingsRow(labels.getValue(field), value?.take(120), divider = false,
                    trailing = { DSwitch(field in selected, { onToggle(field) }) })
            }
        }
    }
}
