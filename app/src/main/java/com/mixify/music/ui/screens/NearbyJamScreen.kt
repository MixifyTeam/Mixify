package com.mixify.music.ui.screens

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mixify.music.R
import com.mixify.music.data.listentogether.ListenTogether
import com.mixify.music.data.nearbyjam.DiscoveredHost
import com.mixify.music.data.nearbyjam.JamStep
import com.mixify.music.data.nearbyjam.NearbyJamService
import com.mixify.music.data.nearbyjam.NearbyJamViewModel
import com.mixify.music.data.nearbyjam.NearbyPeer
import com.mixify.music.data.nearbyjam.isNearbyJamGuestActive
import com.mixify.music.data.nearbyjam.isNearbyJamHostActive
import com.mixify.music.data.settings.AppSettings
import com.mixify.music.ui.components.IosSwitch
import com.mixify.music.ui.theme.AccentRed

/**
 * Nearby Jam Screen: Polished native Mixify interface for discovering nearby
 * devices and synchronizing Listen Together sessions without sharing codes manually.
 */
@Composable
fun NearbyJamScreen(
    onBack: () -> Unit,
    onNavigateToListenTogether: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    viewModel: NearbyJamViewModel = viewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboardManager.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val listenTogetherState by ListenTogether.state.collectAsStateWithLifecycle()
    val reduceMotion by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    val nearbyVisibility by AppSettings.nearbyVisibility.collectAsStateWithLifecycle()
    val copyCodeLabel = stringResource(R.string.copy_code)

    var permissionAttempted by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        permissionAttempted = true
        viewModel.updateHardwareAndPermissionState()
    }

    val bluetoothEnableLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        viewModel.updateHardwareAndPermissionState()
    }

    // Re-check permissions and system toggles (Bluetooth, Wi-Fi, Location) whenever returning to this screen
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.updateHardwareAndPermissionState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.updateHardwareAndPermissionState()
    }

    val locationBlocking = viewModel.isLocationRequired() && !uiState.isLocationEnabled
    val hardwareReady = uiState.isGooglePlayServicesAvailable &&
        uiState.hasRequiredPermissions &&
        uiState.isBluetoothEnabled &&
        !locationBlocking

    DisposableEffect(Unit) {
        onDispose {
            val state = viewModel.uiState.value
            val keepSession = NearbyJamService.globalDiscoveryEnabled.value ||
                state.isAdvertising ||
                state.isDiscovering ||
                state.connectedPeers.isNotEmpty() ||
                state.step == JamStep.JOINED ||
                state.isBusy
            if (!keepSession) {
                viewModel.manager.stopSession()
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle(stringResource(R.string.nearby_jam))

        // Error message banner
        uiState.errorMessage?.let { error ->
            SettingsGroup {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ROW_INSET, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { viewModel.clearError() }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.cancel),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // Persistent Opt-in Nearby Visibility Setting
        SettingsGroup(
            header = stringResource(R.string.nearby_jam_visibility_header),
            footer = stringResource(R.string.nearby_jam_visibility_footer),
        ) {
            SettingsRow(
                icon = Icons.Rounded.Radio,
                title = stringResource(R.string.nearby_jam_visibility),
                subtitle = stringResource(R.string.nearby_jam_visibility_desc),
                trailing = {
                    IosSwitch(
                        checked = nearbyVisibility,
                        onCheckedChange = { viewModel.setNearbyVisibility(it) },
                    )
                },
                onClick = { viewModel.setNearbyVisibility(!nearbyVisibility) },
            )
        }

        Spacer(Modifier.height(8.dp))

        // Hardware & Permission Status Warnings
        if (!uiState.isGooglePlayServicesAvailable) {
            SettingsGroup {
                PermissionWarningRow(
                    title = stringResource(R.string.nearby_jam_play_services_missing),
                    description = stringResource(R.string.nearby_jam_play_services_desc),
                    buttonText = stringResource(R.string.nearby_jam_retry),
                    onAction = { viewModel.updateHardwareAndPermissionState() },
                )
            }
            Spacer(Modifier.height(8.dp))
        } else if (!uiState.hasRequiredPermissions) {
            val permissionDescription = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                "Mixify needs Bluetooth and Nearby Wi-Fi Devices permissions to discover and connect to nearby phones."
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                "Mixify needs Bluetooth and Precise Location permissions on Android 12 to discover nearby phones."
            } else {
                "Mixify needs Location permission on this Android version to scan for nearby Bluetooth and Wi-Fi devices."
            }
            SettingsGroup {
                PermissionWarningRow(
                    title = stringResource(R.string.nearby_jam_permissions_required),
                    description = permissionDescription,
                    buttonText = stringResource(R.string.nearby_jam_grant_permissions),
                    onAction = { permissionLauncher.launch(NearbyJamViewModel.requiredPermissions()) },
                    secondaryButtonText = if (permissionAttempted) {
                        stringResource(R.string.nearby_jam_open_app_settings)
                    } else {
                        null
                    },
                    onSecondaryAction = {
                        try {
                            val intent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            )
                            context.startActivity(intent)
                        } catch (_: Exception) {}
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
        } else {
            if (!uiState.isBluetoothEnabled) {
                SettingsGroup {
                    PermissionWarningRow(
                        icon = Icons.Rounded.BluetoothDisabled,
                        title = stringResource(R.string.nearby_jam_bluetooth_disabled),
                        description = stringResource(R.string.nearby_jam_bluetooth_enable_hint),
                        buttonText = "Enable Bluetooth",
                        onAction = {
                            try {
                                bluetoothEnableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                            } catch (_: SecurityException) {
                                try {
                                    context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                                } catch (_: Exception) {}
                            } catch (_: Exception) {
                                try {
                                    context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                                } catch (_: Exception) {}
                            }
                        },
                    )
                }
                Spacer(Modifier.height(8.dp))
            }

            if (locationBlocking) {
                SettingsGroup {
                    PermissionWarningRow(
                        icon = Icons.Rounded.LocationOff,
                        title = stringResource(R.string.nearby_jam_location_disabled),
                        description = stringResource(R.string.nearby_jam_location_enable_hint),
                        buttonText = "Enable Location",
                        onAction = {
                            try {
                                context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                            } catch (_: Exception) {}
                        },
                    )
                }
                Spacer(Modifier.height(8.dp))
            }

            if (!uiState.isWifiEnabled) {
                SettingsGroup {
                    PermissionWarningRow(
                        icon = Icons.Rounded.WifiOff,
                        title = stringResource(R.string.nearby_jam_wifi_disabled),
                        description = stringResource(R.string.nearby_jam_wifi_enable_hint),
                        buttonText = "Enable Wi-Fi",
                        accentColor = MaterialTheme.colorScheme.primary,
                        onAction = {
                            try {
                                val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    Intent(Settings.Panel.ACTION_WIFI)
                                } else {
                                    Intent(Settings.ACTION_WIFI_SETTINGS)
                                }
                                context.startActivity(intent)
                            } catch (_: Exception) {
                                try {
                                    context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                                } catch (_: Exception) {}
                            }
                        },
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        // Successfully Joined View
        if (uiState.step == JamStep.JOINED) {
            JoinedSuccessSection(
                roomCode = uiState.joinedRoomCode.orEmpty(),
                onOpenListenTogether = onNavigateToListenTogether,
            )
            Spacer(Modifier.height(16.dp))
        }

        // Primary Content based on explicit Nearby Jam Mode & Step only
        val isGuestActive = isNearbyJamGuestActive(uiState)
        val isHostActive = isNearbyJamHostActive(uiState)

        when {
            uiState.step == JamStep.JOINED && !isHostActive -> Unit

            isHostActive -> {
                HostActiveSection(
                    step = uiState.step,
                    isAdvertising = uiState.isAdvertising,
                    infoMessage = uiState.infoMessage,
                    roomCode = uiState.activeRoomCode ?: listenTogetherState.code.orEmpty(),
                    displayName = uiState.localDisplayName.ifBlank {
                        ListenTogether.nickname().ifBlank { "Mixify Host" }
                    },
                    connectedPeers = uiState.connectedPeers,
                    reduceMotion = reduceMotion,
                    canBroadcast = hardwareReady,
                    onCopyCode = {
                        val code = uiState.activeRoomCode ?: listenTogetherState.code.orEmpty()
                        if (code.isNotBlank()) {
                            clipboard.setText(AnnotatedString(code))
                            Toast.makeText(context, copyCodeLabel, Toast.LENGTH_SHORT).show()
                        }
                    },
                    onStartOrRetryBroadcast = { viewModel.startHostFlow() },
                    onStopVisibility = { viewModel.stopHostNearbyVisibility() },
                    onEndJam = { viewModel.endHostJam() },
                )
            }

            isGuestActive -> {
                GuestActiveSection(
                    step = uiState.step,
                    isDiscovering = uiState.isDiscovering,
                    connectingEndpointName = uiState.connectingEndpointName,
                    infoMessage = uiState.infoMessage,
                    errorMessage = uiState.errorMessage,
                    discoveredHosts = uiState.discoveredHosts,
                    connectedPeers = uiState.connectedPeers,
                    onSelectHost = { viewModel.selectHost(it) },
                    onRefresh = { viewModel.refreshDiscovery() },
                    onCancelConnection = { viewModel.cancelConnection() },
                    onStopScanning = { viewModel.stopGuestScanning() },
                )
            }

            else -> {
                NearbyJamLandingSection(
                    avatarUrl = ListenTogether.myAvatarUrl(),
                    enabled = hardwareReady && !uiState.isCreatingRoom,
                    isCreatingRoom = uiState.isCreatingRoom,
                    onStartHost = { viewModel.startHostFlow() },
                    onFindNearby = { viewModel.startGuestFlow() },
                    onJoinWithCode = onNavigateToListenTogether,
                )
            }
        }

        Spacer(Modifier.height(32.dp))
    }
}

// ------------------------------------------------------------------ Landing Section --

@Composable
private fun NearbyJamLandingSection(
    avatarUrl: String?,
    enabled: Boolean,
    isCreatingRoom: Boolean,
    onStartHost: () -> Unit,
    onFindNearby: () -> Unit,
    onJoinWithCode: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(20.dp))
        GlowingAvatar(url = avatarUrl)
        Spacer(Modifier.height(20.dp))

        Text(
            text = stringResource(R.string.nearby_jam),
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 28.sp,
            ),
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.nearby_jam_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(28.dp))

        // Host Button
        Button(
            onClick = onStartHost,
            enabled = enabled,
            shape = RoundedCornerShape(percent = 50),
            colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            if (isCreatingRoom) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = Color.White,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Starting Jam…",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Radio,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.nearby_jam_start_host),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Guest Button
        OutlinedButton(
            onClick = onFindNearby,
            enabled = enabled,
            shape = RoundedCornerShape(percent = 50),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.BluetoothSearching,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.nearby_jam_find_nearby),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }

        Spacer(Modifier.height(8.dp))

        TextButton(
            onClick = onJoinWithCode,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Key,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.nearby_jam_join_with_code),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ------------------------------------------------------------------ Host View --

@Composable
private fun HostActiveSection(
    step: JamStep,
    isAdvertising: Boolean,
    infoMessage: String?,
    roomCode: String,
    displayName: String,
    connectedPeers: List<NearbyPeer>,
    reduceMotion: Boolean,
    canBroadcast: Boolean,
    onCopyCode: () -> Unit,
    onStartOrRetryBroadcast: () -> Unit,
    onStopVisibility: () -> Unit,
    onEndJam: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
    ) {
        SettingsGroup(
            header = if (isAdvertising) {
                stringResource(R.string.nearby_jam_discoverable)
            } else {
                "Nearby Broadcast"
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 18.dp, horizontal = ROW_INSET),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val infiniteTransition = rememberInfiniteTransition(label = "host_pulse")
                val pulseScale by infiniteTransition.animateFloat(
                    initialValue = 0.92f,
                    targetValue = 1.08f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(1200, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "pulse_scale",
                )
                val currentScale = if (reduceMotion || !isAdvertising) 1f else pulseScale
                val ringColor = when {
                    step == JamStep.ERROR -> MaterialTheme.colorScheme.error
                    isAdvertising -> AccentRed
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }

                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .scale(currentScale)
                        .background(ringColor.copy(alpha = 0.15f), CircleShape)
                        .border(2.dp, ringColor.copy(alpha = 0.6f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (step == JamStep.ERROR) Icons.Rounded.ErrorOutline else Icons.Rounded.Radio,
                        contentDescription = null,
                        tint = ringColor,
                        modifier = Modifier.size(38.dp),
                    )
                }

                Spacer(Modifier.height(14.dp))

                Text(
                    text = when {
                        step == JamStep.ERROR -> "Nearby broadcast stopped"
                        isAdvertising -> "Broadcasting as $displayName"
                        else -> "Nearby broadcast is paused"
                    },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                )

                if (!infoMessage.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = infoMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }

                if (roomCode.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.clickable(onClick = onCopyCode),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Room: $roomCode",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 2.sp,
                                ),
                                color = AccentRed,
                            )
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = stringResource(R.string.copy_code),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // Connected Peers Group
        SettingsGroup(
            header = "${stringResource(R.string.nearby_jam_connected_members)} (${connectedPeers.size})",
        ) {
            if (connectedPeers.isEmpty()) {
                Text(
                    text = if (isAdvertising) {
                        "Waiting for nearby listeners to connect…"
                    } else {
                        "Resume nearby broadcasting so friends around you can find this Jam."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = ROW_INSET, vertical = 14.dp),
                )
            } else {
                connectedPeers.forEachIndexed { index, peer ->
                    if (index > 0) RowDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = ROW_INSET, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = peer.displayName.take(1).uppercase(),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = peer.displayName,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "Connected",
                            tint = Color(0xFF10B981),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))

        // Action Buttons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ROW_INSET),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isAdvertising) {
                OutlinedButton(
                    onClick = onStopVisibility,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(percent = 50),
                ) {
                    Text(
                        text = stringResource(R.string.nearby_jam_broadcast_only),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                OutlinedButton(
                    onClick = onStartOrRetryBroadcast,
                    enabled = canBroadcast,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(percent = 50),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (step == JamStep.ERROR) {
                            stringResource(R.string.nearby_jam_retry)
                        } else {
                            stringResource(R.string.nearby_jam_resume_broadcast)
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Button(
                onClick = onEndJam,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(percent = 50),
            ) {
                Text(
                    text = stringResource(R.string.nearby_jam_end_jam),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                )
            }
        }
    }
}

// ------------------------------------------------------------------ Guest View --

@Composable
private fun GuestActiveSection(
    step: JamStep,
    isDiscovering: Boolean,
    connectingEndpointName: String?,
    infoMessage: String?,
    errorMessage: String?,
    discoveredHosts: List<DiscoveredHost>,
    connectedPeers: List<NearbyPeer>,
    onSelectHost: (DiscoveredHost) -> Unit,
    onRefresh: () -> Unit,
    onCancelConnection: () -> Unit,
    onStopScanning: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
    ) {
        // Clear Status Header: Searching / Device Found / Connecting / Connected / Disconnected / Error
        SettingsGroup {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ROW_INSET, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (step) {
                    JamStep.ERROR -> {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    JamStep.DISCONNECTED -> {
                        Icon(
                            imageVector = Icons.Rounded.LinkOff,
                            contentDescription = null,
                            tint = Color(0xFFF59E0B),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    JamStep.CONNECTED, JamStep.INVITING, JamStep.JOINED -> {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = Color(0xFF10B981),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    JamStep.DISCOVERING if discoveredHosts.isNotEmpty() -> {
                        Icon(
                            imageVector = Icons.Rounded.Devices,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    else -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    val statusTitle = when (step) {
                        JamStep.CONNECTING ->
                            "Connecting to ${connectingEndpointName ?: "device"}…"
                        JamStep.AUTHENTICATING ->
                            "Verifying connection…"
                        JamStep.CONNECTED, JamStep.INVITING ->
                            stringResource(R.string.nearby_jam_connected_status)
                        JamStep.JOINING ->
                            "Joining Jam room…"
                        JamStep.JOINED ->
                            stringResource(R.string.nearby_jam_joined_title)
                        JamStep.DISCONNECTED ->
                            stringResource(R.string.nearby_jam_disconnected_status)
                        JamStep.ERROR ->
                            "Scan failed"
                        else ->
                            if (discoveredHosts.isNotEmpty()) {
                                stringResource(R.string.nearby_jam_device_found, discoveredHosts.size)
                            } else {
                                stringResource(R.string.nearby_jam_searching)
                            }
                    }

                    Text(
                        text = statusTitle,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = if (step == JamStep.ERROR) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )

                    val subtitle = when {
                        step == JamStep.ERROR && !errorMessage.isNullOrBlank() -> errorMessage
                        !infoMessage.isNullOrBlank() -> infoMessage
                        else -> null
                    }
                    if (!subtitle.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (step == JamStep.DISCOVERING || step == JamStep.ERROR || step == JamStep.DISCONNECTED) {
                    IconButton(onClick = onRefresh) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.nearby_jam_refresh),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }

        if (connectedPeers.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            SettingsGroup(header = stringResource(R.string.nearby_jam_connected_members)) {
                connectedPeers.forEachIndexed { index, peer ->
                    if (index > 0) RowDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = ROW_INSET, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = Color(0xFF10B981),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = peer.displayName,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // Discovered Hosts List
        SettingsGroup(
            header = stringResource(R.string.nearby_jam_available_hosts),
        ) {
            if (discoveredHosts.isEmpty()) {
                Text(
                    text = when {
                        step == JamStep.ERROR ->
                            errorMessage ?: "Unable to scan for nearby devices. Check Bluetooth, Location, and permissions, then tap Retry."
                        step == JamStep.DISCONNECTED ->
                            "Disconnected from the nearby device. Tap Retry to search for available hosts again."
                        step == JamStep.CONNECTING || step == JamStep.AUTHENTICATING ->
                            "Waiting for ${connectingEndpointName ?: "the host"} to respond…"
                        isDiscovering ->
                            stringResource(R.string.nearby_jam_no_hosts_found)
                        else ->
                            "Tap Refresh to scan for nearby hosts."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = ROW_INSET, vertical = 16.dp),
                )
            } else {
                val canTapConnect = step == JamStep.DISCOVERING || step == JamStep.DISCONNECTED
                discoveredHosts.forEachIndexed { index, host ->
                    if (index > 0) RowDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = ROW_INSET, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Devices,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = host.endpointName,
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "Mixify Jam Host",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Button(
                            onClick = { onSelectHost(host) },
                            enabled = canTapConnect,
                            shape = RoundedCornerShape(percent = 50),
                            modifier = Modifier.height(36.dp),
                        ) {
                            Text(
                                text = "Connect",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ROW_INSET),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        ) {
            if (step == JamStep.CONNECTING || step == JamStep.AUTHENTICATING) {
                OutlinedButton(
                    onClick = onCancelConnection,
                    shape = RoundedCornerShape(percent = 50),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                ) {
                    Text(
                        text = stringResource(R.string.cancel),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            } else {
                Button(
                    onClick = onRefresh,
                    shape = RoundedCornerShape(percent = 50),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (step == JamStep.ERROR || step == JamStep.DISCONNECTED) {
                            stringResource(R.string.nearby_jam_retry)
                        } else {
                            stringResource(R.string.nearby_jam_refresh)
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                }

                OutlinedButton(
                    onClick = onStopScanning,
                    shape = RoundedCornerShape(percent = 50),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                ) {
                    Text(
                        text = stringResource(R.string.nearby_jam_stop_searching),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Joined State --

@Composable
private fun JoinedSuccessSection(
    roomCode: String,
    onOpenListenTogether: () -> Unit,
) {
    SettingsGroup {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ROW_INSET, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = Color(0xFF10B981),
                modifier = Modifier.size(44.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.nearby_jam_joined_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.nearby_jam_joined_desc, roomCode),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onOpenListenTogether,
                shape = RoundedCornerShape(percent = 50),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                Text(
                    text = stringResource(R.string.nearby_jam_open_player),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }
    }
}

// ------------------------------------------------------------------ Warning Row --

@Composable
private fun PermissionWarningRow(
    title: String,
    description: String,
    buttonText: String,
    onAction: () -> Unit,
    icon: ImageVector? = null,
    accentColor: Color = Color(0xFFF59E0B),
    secondaryButtonText: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ROW_INSET, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = accentColor,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onAction,
                colors = ButtonDefaults.buttonColors(containerColor = accentColor),
                shape = RoundedCornerShape(percent = 50),
                modifier = Modifier.height(36.dp),
            ) {
                Text(
                    text = buttonText,
                    color = if (accentColor == Color(0xFFF59E0B)) Color.Black else Color.White,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            if (!secondaryButtonText.isNullOrBlank() && onSecondaryAction != null) {
                OutlinedButton(
                    onClick = onSecondaryAction,
                    shape = RoundedCornerShape(percent = 50),
                    modifier = Modifier.height(36.dp),
                ) {
                    Text(
                        text = secondaryButtonText,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}
