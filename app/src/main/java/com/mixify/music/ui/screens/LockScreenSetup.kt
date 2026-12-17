package com.mixify.music.ui.screens

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mixify.music.R
import com.mixify.music.ui.icons.SfIcons
import java.util.Locale

private val CUSTOM_PERM_MANUFACTURERS = setOf(
    "xiaomi", "redmi", "poco", "oppo", "realme",
    "oneplus", "vivo", "iqoo", "huawei", "honor", "samsung"
)

private fun openManufacturerSettings(context: Context) {
    val manufacturer = Build.MANUFACTURER.lowercase(Locale.ROOT)
    if (manufacturer.contains("xiaomi") || manufacturer.contains("redmi") || manufacturer.contains("poco")) {
        try {
            val intent = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                component = ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.permissions.PermissionsEditorActivity"
                )
                putExtra("extra_pkgname", context.packageName)
            }
            context.startActivity(intent)
            return
        } catch (_: Exception) {
            // Fall back to app details page
        }
    }
    if (manufacturer.contains("vivo") || manufacturer.contains("iqoo")) {
        try {
            val intent = Intent().apply {
                component = ComponentName(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity"
                )
                putExtra("packagename", context.packageName)
            }
            context.startActivity(intent)
            return
        } catch (_: Exception) {
            try {
                val intent = Intent().apply {
                    component = ComponentName(
                        "com.iqoo.secure",
                        "com.iqoo.secure.safeguard.SoftPermissionDetailActivity"
                    )
                    putExtra("packagename", context.packageName)
                }
                context.startActivity(intent)
                return
            } catch (_: Exception) {}
        }
    }
    try {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        )
        context.startActivity(intent)
    } catch (e: Exception) {
        e.printStackTrace()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LockScreenSetupSheet(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var canUseFullScreenIntent by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.canUseFullScreenIntent()
            } else {
                true
            }
        )
    }
    var isIgnoringBattery by remember {
        mutableStateOf(
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .isIgnoringBatteryOptimizations(context.packageName)
        )
    }

    fun refreshStatuses() {
        canDrawOverlays = Settings.canDrawOverlays(context)
        canUseFullScreenIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.canUseFullScreenIntent()
        } else {
            true
        }
        isIgnoringBattery = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .isIgnoringBatteryOptimizations(context.packageName)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshStatuses()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 32.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.lock_setup_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = SfIcons.Close,
                        contentDescription = stringResource(R.string.close),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }

            Text(
                text = stringResource(R.string.lock_setup_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            SettingsGroup(topSpacing = 16.dp) {
                // A. Display over other apps
                SettingsRow(
                    icon = SfIcons.Lock,
                    title = stringResource(R.string.lock_setup_overlay_title),
                    subtitle = stringResource(R.string.lock_setup_overlay_subtitle),
                    trailing = {
                        if (canDrawOverlays) {
                            Icon(
                                imageVector = SfIcons.Check,
                                contentDescription = stringResource(R.string.lock_setup_granted),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        } else {
                            TextButton(onClick = {
                                try {
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    context.startActivity(intent)
                                } catch (e: Exception) {
                                    e.printStackTrace()
                                }
                            }) {
                                Text(stringResource(R.string.lock_setup_grant))
                            }
                        }
                    }
                )

                // B. Full-screen notifications (Android 14+)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.Fullscreen,
                        title = stringResource(R.string.lock_setup_fullscreen_title),
                        subtitle = stringResource(R.string.lock_setup_fullscreen_subtitle),
                        trailing = {
                            if (canUseFullScreenIntent) {
                                Icon(
                                    imageVector = SfIcons.Check,
                                    contentDescription = stringResource(R.string.lock_setup_granted),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                TextButton(onClick = {
                                    try {
                                        val intent = Intent(
                                            Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                        context.startActivity(intent)
                                    } catch (e: Exception) {
                                        e.printStackTrace()
                                    }
                                }) {
                                    Text(stringResource(R.string.lock_setup_grant))
                                }
                            }
                        }
                    )
                }

                // C. Battery: no restrictions
                RowDivider()
                SettingsRow(
                    icon = SfIcons.Advanced,
                    title = stringResource(R.string.lock_setup_battery_title),
                    subtitle = stringResource(R.string.lock_setup_battery_subtitle),
                    trailing = {
                        if (isIgnoringBattery) {
                            Icon(
                                imageVector = SfIcons.Check,
                                contentDescription = stringResource(R.string.lock_setup_granted),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        } else {
                            TextButton(onClick = {
                                try {
                                    val intent = Intent(
                                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    context.startActivity(intent)
                                } catch (e: Exception) {
                                    try {
                                        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                        context.startActivity(intent)
                                    } catch (e2: Exception) {
                                        e2.printStackTrace()
                                    }
                                }
                            }) {
                                Text(stringResource(R.string.lock_setup_grant))
                            }
                        }
                    }
                )
            }

            // D, E, F / Manufacturer settings or generic note
            val manufacturer = remember { Build.MANUFACTURER.lowercase(Locale.ROOT) }
            val isCustomBrand = remember(manufacturer) { CUSTOM_PERM_MANUFACTURERS.any { manufacturer.contains(it) } }

            SettingsGroup(topSpacing = 16.dp) {
                if (isCustomBrand) {
                    SettingsRow(
                        icon = SfIcons.Settings,
                        title = stringResource(R.string.lock_setup_manufacturer_title),
                        subtitle = stringResource(R.string.lock_setup_manufacturer_subtitle),
                        trailing = {
                            TextButton(onClick = { openManufacturerSettings(context) }) {
                                Text(stringResource(R.string.lock_setup_open_settings))
                            }
                        }
                    )
                } else {
                    SettingsRow(
                        icon = SfIcons.Info,
                        title = stringResource(R.string.lock_setup_manufacturer_title),
                        subtitle = stringResource(R.string.lock_setup_generic_note),
                        trailing = {
                            TextButton(onClick = { openManufacturerSettings(context) }) {
                                Text(stringResource(R.string.lock_setup_open_settings))
                            }
                        }
                    )
                }
            }
        }
    }
}
