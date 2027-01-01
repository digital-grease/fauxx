package com.fauxx.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import android.app.Activity
import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.core.app.NotificationManagerCompat
import com.fauxx.R
import com.fauxx.ui.components.ScreenHeader
import com.fauxx.data.model.IntensityLevel
import com.fauxx.data.querybank.CategoryPool
import com.fauxx.engine.EngineState
import com.fauxx.engine.MobileDataEstimate
import com.fauxx.engine.webview.WebViewUpdateHint
import com.fauxx.engine.webview.WebViewUpdateRoute
import com.fauxx.service.PendingResume
import com.fauxx.ui.BackgroundGuidance
import com.fauxx.ui.format.displayNameRes
import com.fauxx.ui.format.personaAgeRangeRes
import com.fauxx.ui.format.personaProfessionRes
import com.fauxx.ui.viewmodels.CustomDnsNotice
import com.fauxx.ui.viewmodels.TrackerBlockNotice
import com.fauxx.ui.viewmodels.DashboardViewModel
import com.fauxx.ui.viewmodels.WebViewWarning

/**
 * Dashboard screen showing: protection on/off toggle, action counters, category distribution
 * donut chart, current persona card, and estimated noise ratio.
 */
@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel = hiltViewModel(),
    /** Opens the FAQ (#341: the blocked-trackers line links to its tracker-blocker entry). */
    onOpenFaq: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val showConsent by viewModel.showConsentDialog.collectAsState()
    val webViewWarning by viewModel.webViewWarning.collectAsState()
    val customDnsNotice by viewModel.customDnsNotice.collectAsState()
    val trackerBlockNotice by viewModel.trackerBlockNotice.collectAsState()
    val samsungSleepGuidanceDismissed by viewModel.samsungSleepGuidanceDismissed.collectAsState()
    val context = LocalContext.current

    // Re-read whether Google Play is installed whenever the dashboard comes back, so the WebView
    // warning's button follows a user who enabled or disabled Play meanwhile (#332).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshStoreState() }

    // Notifications (POST_NOTIFICATIONS on Android 13+, or turned off for the app on any
    // version). Read from the system, and again on every return to the screen, so the notice
    // below follows a change made in the system settings.
    val activity = LocalActivity.current
    val notificationAsked by viewModel.notificationPermissionAsked.collectAsState()
    var notificationsEnabled by remember { mutableStateOf(notificationsEnabled(context)) }
    var notificationPermissionGranted by remember { mutableStateOf(notificationPermissionGranted(context)) }
    var canAskNotificationsAgain by remember { mutableStateOf(canAskNotificationPermission(activity)) }
    val refreshNotificationState = {
        notificationsEnabled = notificationsEnabled(context)
        notificationPermissionGranted = notificationPermissionGranted(context)
        canAskNotificationsAgain = canAskNotificationPermission(activity)
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        refreshNotificationState()
        onPauseOrDispose { }
    }

    // Battery-optimization exemption state. Recomputed on every recomposition so that
    // returning from the system settings screen refreshes the warning card.
    val powerManager = remember { context.getSystemService(PowerManager::class.java) }
    var batteryOptimized by remember {
        mutableStateOf(
            powerManager?.isIgnoringBatteryOptimizations(context.packageName) == false
        )
    }
    var showBatteryExplainer by remember { mutableStateOf(false) }

    // Re-read on every return to the screen (#335): the user may have changed it in system
    // settings, reached some other way than through the launcher below.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        batteryOptimized = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == false
        onPauseOrDispose { }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        refreshNotificationState()
        // Proceed with engine activation regardless — service works without notification
        viewModel.toggleEngine(true)
        // After notification flow, prompt for battery-optimization exemption if needed.
        if (powerManager?.isIgnoringBatteryOptimizations(context.packageName) == false) {
            showBatteryExplainer = true
        }
    }

    // The one-time ask's dialog is up (the notice waits for the answer).
    var askingNotifications by remember { mutableStateOf(false) }

    // Asking for notifications on their own, not as part of switching the engine on.
    val notificationOnlyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        askingNotifications = false
        refreshNotificationState()
    }

    val notificationPrompt = notificationPrompt(
        engineEnabled = uiState.engineEnabled,
        notificationsEnabled = notificationsEnabled,
        permissionGranted = notificationPermissionGranted,
        askedBefore = notificationAsked,
        canAskAgain = canAskNotificationsAgain,
        askingNow = askingNotifications,
    )
    // Someone who switched the engine on in a version that never asked: ask once, on its own.
    LaunchedEffect(notificationPrompt) {
        if (notificationPrompt == NotificationPrompt.ASK && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            askingNotifications = true
            viewModel.markNotificationPermissionAsked()
            notificationOnlyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val batterySettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { _ ->
        batteryOptimized =
            powerManager?.isIgnoringBatteryOptimizations(context.packageName) == false
    }

    if (showConsent) {
        ConsentDialog(
            onAccept = { viewModel.acceptConsent() },
            onDismiss = { viewModel.dismissConsent() }
        )
    }

    if (showBatteryExplainer) {
        BatteryOptimizationDialog(
            onAllow = {
                showBatteryExplainer = false
                // ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS shows the system dialog
                // directly; falls back to the settings list if unavailable.
                val intent = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${context.packageName}")
                )
                runCatching { batterySettingsLauncher.launch(intent) }
                    .onFailure {
                        batterySettingsLauncher.launch(
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        )
                    }
            },
            onDismiss = { showBatteryExplainer = false }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        ScreenHeader(title = stringResource(R.string.dashboard_title), large = true)

        // Notifications off while the engine is on: the resume prompts cannot reach the user.
        if (notificationPrompt == NotificationPrompt.NOTICE_ASK || notificationPrompt == NotificationPrompt.NOTICE_SETTINGS) {
            NotificationsOffCard(
                canAsk = notificationPrompt == NotificationPrompt.NOTICE_ASK,
                onAsk = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationOnlyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
                onOpenSettings = { openNotificationSettings(context) }
            )
        }

        // Battery-optimization warning: the OS will doze Fauxx during screen-off if
        // the app isn't on the unrestricted list. Shown until the user grants exemption.
        if (BackgroundGuidance.showBatteryOptimizationCard(uiState.engineEnabled, !batteryOptimized)) {
            WarningCard(
                text = stringResource(R.string.dashboard_warning_battery_optimized),
                actionLabel = stringResource(R.string.dashboard_warning_action_allow),
                onAction = { showBatteryExplainer = true }
            )
        }

        // Samsung puts apps to sleep on top of Android's battery optimization (#335), so its users
        // need these steps even with the exemption granted.
        if (BackgroundGuidance.showSamsungSleepCard(Build.MANUFACTURER, uiState.engineEnabled, samsungSleepGuidanceDismissed)) {
            SamsungSleepCard(
                // The battery card above already asks for unrestricted use; don't say it twice.
                includeUnrestrictedStep = !BackgroundGuidance.showBatteryOptimizationCard(
                    uiState.engineEnabled, !batteryOptimized
                ),
                onOpenAppSettings = {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", context.packageName, null)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { context.startActivity(intent) }
                },
                onOpenGuide = {
                    val intent = Intent(Intent.ACTION_VIEW, BackgroundGuidance.SAMSUNG_GUIDE_URL.toUri())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                },
                onDismiss = viewModel::dismissSamsungSleepGuidance
            )
        }

        // The installed WebView cannot hide X-Requested-With, so every site sees "com.fauxx.full".
        // Warn and keep running, name the WebView and what it lacks, and point at the update path
        // that actually exists for it: Play for Google's WebView, the system for everything else.
        webViewWarning?.let { warning -> WebViewWarningCard(warning) }

        // Custom DNS fell back to the device's DNS (#227), or in strict mode stopped Fauxx's
        // browsing instead (#333). One quiet line, not a warning card: the user just gets to know.
        customDnsNotice?.let { notice ->
            Text(
                text = stringResource(
                    when (notice) {
                        CustomDnsNotice.FALLBACK -> R.string.dashboard_custom_dns_degraded
                        CustomDnsNotice.BLOCKED_RESOLVER -> R.string.dashboard_custom_dns_blocked
                        CustomDnsNotice.BLOCKED_ROUTING -> R.string.dashboard_custom_dns_blocked_routing
                        CustomDnsNotice.BLOCKED_SETTINGS -> R.string.dashboard_custom_dns_blocked_settings
                        CustomDnsNotice.INTERCEPTED -> R.string.dashboard_custom_dns_intercepted
                        CustomDnsNotice.CERTIFICATE_CHANGED -> R.string.dashboard_custom_dns_certificate_changed
                    }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Fauxx's requests to trackers are being blocked (#341): a tracker blocker on the phone or
        // network is discarding the decoy signal while pages still load. Same quiet line as above;
        // tapping it opens the FAQ, whose tracker-blocker entry has the steps for each blocker.
        trackerBlockNotice?.let { notice ->
            Column {
                Text(
                    text = stringResource(
                        when (notice) {
                            TrackerBlockNotice.BLOCKER_APP -> R.string.dashboard_trackers_blocked_app
                            TrackerBlockNotice.NETWORK -> R.string.dashboard_trackers_blocked_network
                            TrackerBlockNotice.NETWORK_CONNECTION -> R.string.dashboard_trackers_blocked_connection
                            TrackerBlockNotice.CUSTOM_RESOLVER -> R.string.dashboard_trackers_blocked_resolver
                            TrackerBlockNotice.DUCKDUCKGO_HINT -> R.string.dashboard_trackers_ddg_hint
                        }
                    ) + " " + stringResource(R.string.dashboard_trackers_blocked_faq),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clickable(
                        onClickLabel = stringResource(R.string.help_menu_faq),
                        onClick = onOpenFaq,
                    )
                )
                // Only the hint can be dismissed: it says "may", the other lines are measured.
                if (notice == TrackerBlockNotice.DUCKDUCKGO_HINT) {
                    TextButton(onClick = viewModel::dismissDuckDuckGoHint) {
                        Text(stringResource(R.string.dashboard_trackers_ddg_hint_dismiss))
                    }
                }
            }
        }

        // Health warnings from asset loading
        if (uiState.healthWarnings.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    uiState.healthWarnings.forEach { warning ->
                        Text(
                            text = warning,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
        }

        // Protection toggle
        ProtectionCard(
            enabled = uiState.engineEnabled,
            engineState = uiState.engineState,
            pendingResume = uiState.pendingResume,
            onToggle = { enabled ->
                if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val hasPermission = ContextCompat.checkSelfPermission(
                        context, Manifest.permission.POST_NOTIFICATIONS
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    if (!hasPermission) {
                        viewModel.markNotificationPermissionAsked()
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        return@ProtectionCard
                    }
                }
                viewModel.toggleEngine(enabled)
            },
            onUseMobileData = { viewModel.enableMobileData() },
            // The one-tap escape hatch only helps when the pause is caused by mobile
            // being Off; with a tier already set, PAUSED_WIFI means "no network at all"
            // and the button could only downgrade the user's chosen tier (issue #62).
            showUseMobileData = uiState.mobileIntensity == null,
            chargingBoost = uiState.chargingBoost,
            mobileData = MobileDataLine(
                usedToday = uiState.mobileDataToday,
                limitMb = uiState.mobileDataLimitMb,
                levelOn = uiState.mobileIntensity != null,
                images = uiState.imagesOnMobile,
            )
        )

        // Action counters
        CounterRow(
            actionsToday = uiState.actionsToday,
            actionsThisWeek = uiState.actionsThisWeek
        )

        // Category distribution donut chart
        if (uiState.categoryDistribution.isNotEmpty()) {
            CategoryDonutCard(distribution = uiState.categoryDistribution)
        }

        // Current persona card. Demographics are stored as enum names ("AGE_35_44");
        // resolve to localized labels, falling back to the raw string for personas
        // persisted before the enum-name canonicalization.
        uiState.currentPersona?.let { persona ->
            val interestLabels = persona.interests.take(3)
                .map { stringResource(it.displayNameRes()) }
            PersonaCard(
                name = persona.name,
                ageRange = personaAgeRangeRes(persona.ageRange)
                    ?.let { stringResource(it) } ?: persona.ageRange,
                profession = personaProfessionRes(persona.profession)
                    ?.let { stringResource(it) } ?: persona.profession,
                interests = interestLabels.joinToString(", ")
            )
        }

        // Synthetic-activity rate (issue #160)
        SyntheticActivityCard(actionsPerHour = uiState.syntheticActionsPerHour)

        // Profile-drift indicator (issue #171 E2)
        DriftCard(driftState = uiState.driftState, kl = uiState.driftKlDivergence)

        // Poisoned-vs-control divergence (issue #172 E3) — shown once a control profile is imported.
        if (uiState.hasControlSeries) {
            DriftCard(
                driftState = uiState.controlDivergenceState,
                kl = uiState.controlDivergenceKl,
                title = stringResource(R.string.dashboard_control_divergence_title),
                help = stringResource(R.string.dashboard_control_divergence_help),
            )
        }
    }
}

/** What the protection card says about mobile data (#432). */
internal data class MobileDataLine(
    val usedToday: Long = 0L,
    val limitMb: Int? = null,
    /** Whether a mobile level is chosen; with it Off and nothing used there is nothing to say. */
    val levelOn: Boolean = false,
    val images: Boolean = false,
)

/** The dashboard's status card. Internal so tests can render it alone. */
@Composable
internal fun ProtectionCard(
    enabled: Boolean,
    engineState: EngineState,
    pendingResume: PendingResume?,
    onToggle: (Boolean) -> Unit,
    onUseMobileData: () -> Unit,
    showUseMobileData: Boolean,
    chargingBoost: IntensityLevel? = null,
    mobileData: MobileDataLine = MobileDataLine()
) {
    // Once the engine resigns (quiet hours, a long pause) it is destroyed and reads STOPPED, so
    // the recorded pending resume stands in for the pause it resigned in (#346).
    val resigned = enabled && pendingResume != null
    val shownState = pendingResume?.takeIf { resigned }?.pausedState ?: engineState
    val isPaused = resigned ||
        (enabled && engineState != EngineState.ACTIVE && engineState != EngineState.STOPPED)
    val context = LocalContext.current
    // DateFormat.getTimeFormat follows the device's 12/24-hour setting.
    val resumeTime = pendingResume?.resumeAtMs?.takeIf { resigned }?.let {
        android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it))
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = when {
                isPaused -> MaterialTheme.colorScheme.tertiaryContainer
                enabled -> MaterialTheme.colorScheme.primaryContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            isPaused -> stringResource(R.string.dashboard_paused)
                            enabled -> stringResource(R.string.dashboard_active)
                            else -> stringResource(R.string.dashboard_inactive)
                        },
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            isPaused -> MaterialTheme.colorScheme.tertiary
                            enabled -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Text(
                        text = when {
                            resumeTime == null -> engineStateLabel(shownState)
                            shownState == EngineState.PAUSED_QUIET_HOURS ->
                                stringResource(R.string.dashboard_engine_state_quiet_hours_until, resumeTime)
                            // A loop failure resigns in STOPPED and restarts itself shortly (#197).
                            shownState == EngineState.STOPPED ->
                                stringResource(R.string.dashboard_engine_state_restarting_at, resumeTime)
                            else -> stringResource(R.string.dashboard_engine_state_paused_until, resumeTime)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (enabled && (mobileData.levelOn || mobileData.usedToday > 0)) {
                        val used = dataSize(mobileData.usedToday)
                        Text(
                            text = mobileData.limitMb?.let {
                                stringResource(R.string.dashboard_mobile_data_today, used, limitSize(it))
                            } ?: stringResource(R.string.dashboard_mobile_data_today_no_limit, used),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    // Why the pace changed (issue #316). Only while running at a rate: during any
                    // pause the boost does nothing, and the line above names the pause.
                    if (enabled && chargingBoost != null &&
                        (engineState == EngineState.ACTIVE || engineState == EngineState.PAUSED_RATE_LIMIT)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.dashboard_charging_boost,
                                stringResource(chargingBoost.displayNameRes())
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(checked = enabled, onCheckedChange = onToggle)
            }
            // One-tap "opt into mobile data" for users who didn't realise the mobile-data
            // tier was a setting they could change (issue #38; tier ladder since #62).
            // Only shown when mobile is actually Off — see the call site.
            // A metered-WiFi pause looks identical to "connected but idle" from the user's
            // side, so spell out why before offering the escape hatch (issue #288).
            if (shownState == EngineState.PAUSED_METERED_WIFI) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.dashboard_metered_wifi_explainer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // The network is up but Android is blocking Fauxx's use of it (#335). Mobile data
            // would not help, so no "use mobile data" button: point at the restriction instead.
            if (shownState == EngineState.PAUSED_NETWORK_BLOCKED) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.dashboard_network_blocked_explainer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // What ends the daily limit's pause, and where the limit is (#432).
            if (shownState == EngineState.PAUSED_MOBILE_DATA_LIMIT) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.dashboard_mobile_data_limit_explainer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // The same one-tap opt-in resolves both pauses: each is "this network has no
            // budget", and the mobile tier is the budget that governs them (issues #38, #288).
            // Not once the engine has resigned: its resume waits on the network constraint it
            // resigned with, so changing the tier now would not bring it back (#346).
            if ((engineState == EngineState.PAUSED_WIFI ||
                    engineState == EngineState.PAUSED_METERED_WIFI) && showUseMobileData
            ) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onUseMobileData,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.dashboard_action_use_mobile_data))
                }
                // The button chooses Low (see DashboardViewModel.enableMobileData): say what it costs.
                val perHour = dataSize(MobileDataEstimate.bytesPerHour(IntensityLevel.LOW, mobileData.images))
                Text(
                    text = mobileData.limitMb?.let {
                        stringResource(R.string.dashboard_use_mobile_data_cost, perHour, limitSize(it))
                    } ?: stringResource(R.string.dashboard_use_mobile_data_cost_no_limit, perHour),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** The protection card's one-line description of [state]. */
@Composable
private fun engineStateLabel(state: EngineState): String =
    when (state) {
        EngineState.ACTIVE -> stringResource(R.string.dashboard_engine_state_active)
        EngineState.PAUSED_WIFI -> stringResource(R.string.dashboard_engine_state_paused_wifi)
        EngineState.PAUSED_METERED_WIFI ->
            stringResource(R.string.dashboard_engine_state_paused_metered_wifi)
        EngineState.PAUSED_NETWORK_BLOCKED ->
            stringResource(R.string.dashboard_engine_state_paused_network_blocked)
        EngineState.PAUSED_BATTERY -> stringResource(R.string.dashboard_engine_state_paused_battery)
        EngineState.PAUSED_BATTERY_SAVER ->
            stringResource(R.string.dashboard_engine_state_paused_battery_saver)
        EngineState.PAUSED_MOBILE_DATA_LIMIT ->
            stringResource(R.string.dashboard_engine_state_paused_mobile_data_limit)
        EngineState.PAUSED_RATE_LIMIT -> stringResource(R.string.dashboard_engine_state_paused_rate_limit)
        EngineState.PAUSED_QUIET_HOURS -> stringResource(R.string.dashboard_engine_state_paused_quiet_hours)
        EngineState.STOPPED -> stringResource(R.string.dashboard_engine_state_stopped)
    }

@Composable
private fun CounterRow(actionsToday: Int, actionsThisWeek: Int) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        StatCard(label = stringResource(R.string.dashboard_today), value = actionsToday.toString(), modifier = Modifier.weight(1f))
        StatCard(label = stringResource(R.string.dashboard_this_week), value = actionsThisWeek.toString(), modifier = Modifier.weight(1f))
    }
}

@Composable
private fun StatCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                fontSize = 32.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private const val MAX_CHART_SLICES = 8

private val chartColors = listOf(
    Color(0xFF00FF88), Color(0xFF00E5FF), Color(0xFFFF6B35),
    Color(0xFFAA00FF), Color(0xFFFFD700), Color(0xFFFF69B4),
    Color(0xFF7CFC00), Color(0xFF00BFFF), Color(0xFF808080)
)

/**
 * Prepares chart data: sorts by weight descending, keeps top [MAX_CHART_SLICES] categories,
 * and aggregates the rest into an "Other" slice.
 */
private fun buildChartSlices(
    distribution: Map<CategoryPool, Float>
): List<Pair<CategoryPool?, Float>> {
    val total = distribution.values.sum()
    if (total <= 0f) return emptyList()

    val sorted = distribution.entries.sortedByDescending { it.value }
    val top: List<Pair<CategoryPool?, Float>> = sorted.take(MAX_CHART_SLICES).map { (cat, w) -> cat to w }
    val otherWeight = sorted.drop(MAX_CHART_SLICES).sumOf { it.value.toDouble() }.toFloat()
    return if (otherWeight > 0f) top + (null to otherWeight) else top
}

/** The Dashboard's category-distribution card. Internal so layout tests can render it alone. */
@Composable
internal fun CategoryDonutCard(distribution: Map<CategoryPool, Float>) {
    val slices = remember(distribution) { buildChartSlices(distribution) }
    val total = remember(slices) { slices.sumOf { it.second.toDouble() }.toFloat() }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            SectionHeaderWithHelp(
                title = stringResource(R.string.dashboard_category_distribution_title),
                help = stringResource(R.string.dashboard_category_distribution_help)
            )
            Spacer(Modifier.height(12.dp))

            // Side by side when the legend gets at least LegendMinWidth beside the donut,
            // otherwise the legend goes under it. On a 320dp phone the legend had about 100dp
            // beside the donut and cut names short ("Entertainme", "Divertissem").
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                if (maxWidth >= DonutSize + DonutLegendGap + LegendMinWidth) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(DonutLegendGap),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DonutChart(slices = slices, total = total)
                        ChartLegend(
                            slices = slices,
                            total = total,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        DonutChart(slices = slices, total = total)
                        ChartLegend(
                            slices = slices,
                            total = total,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

private val DonutSize = 140.dp
private val DonutLegendGap = 16.dp
private val LegendMinWidth = 140.dp

/** Test tag of each Dashboard chart-legend entry. */
internal const val CHART_LEGEND_ENTRY_TAG = "chart_legend_entry"

@Composable
private fun DonutChart(slices: List<Pair<CategoryPool?, Float>>, total: Float) {
    Canvas(modifier = Modifier.size(DonutSize)) {
        if (total <= 0f) return@Canvas

        var startAngle = -90f
        slices.forEachIndexed { index, (_, weight) ->
            val sweep = (weight / total) * 360f
            drawArc(
                color = chartColors[index % chartColors.size],
                startAngle = startAngle,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = Offset(size.width * 0.1f, size.height * 0.1f),
                size = Size(size.width * 0.8f, size.height * 0.8f),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 24f)
            )
            startAngle += sweep
        }
    }
}

@Composable
private fun ChartLegend(
    slices: List<Pair<CategoryPool?, Float>>,
    total: Float,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val otherLabel = stringResource(R.string.dashboard_category_other)
        slices.forEachIndexed { index, (category, weight) ->
            val label = category?.let { stringResource(it.displayNameRes()) } ?: otherLabel
            val pct = if (total > 0f) (weight / total * 100f).toInt() else 0
            // An entry wraps onto a second line rather than being cut short; the swatch stays
            // level with its first line.
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .size(8.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(chartColors[index % chartColors.size])
                )
                Text(
                    text = stringResource(R.string.dashboard_chart_legend_entry, label, pct),
                    modifier = Modifier.testTag(CHART_LEGEND_ENTRY_TAG),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Test tag of the dashboard's persona card. */
internal const val PERSONA_CARD_TAG = "persona_card"

@Composable
internal fun PersonaCard(name: String, ageRange: String, profession: String, interests: String) {
    // Full width like the cards above and below it; it wrapped its content and stood narrower.
    Card(
        modifier = Modifier.fillMaxWidth().testTag(PERSONA_CARD_TAG),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            SectionHeaderWithHelp(
                title = stringResource(R.string.dashboard_active_persona_title),
                titleColor = MaterialTheme.colorScheme.secondary,
                help = stringResource(R.string.dashboard_active_persona_help)
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.dashboard_persona_subtitle, ageRange, profession),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = interests,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }
    }
}

@Composable
private fun SectionHeaderWithHelp(
    title: String,
    help: String,
    titleColor: Color = Color.Unspecified
) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Row(
            modifier = Modifier.clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = if (titleColor != Color.Unspecified) titleColor
                    else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = if (expanded) "\u25B2" else "?",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.7f)
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Text(
                text = help,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
            )
        }
    }
}

@Composable
private fun SyntheticActivityCard(actionsPerHour: Float) {
    // A plain rate read-out, deliberately NOT a fill bar: the old bar read like a slider and was
    // mistaken for a control (issues #149/#150), and the percentage implied a real-vs-fake ratio
    // Android cannot measure (issue #160).
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            SectionHeaderWithHelp(
                title = stringResource(R.string.dashboard_synthetic_activity_title),
                help = stringResource(R.string.dashboard_synthetic_activity_help)
            )
            Text(
                text = stringResource(R.string.dashboard_synthetic_activity_value, actionsPerHour),
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun DriftCard(
    driftState: com.fauxx.targeting.layer2.DriftState,
    kl: Double?,
    title: String = stringResource(R.string.dashboard_drift_title),
    help: String = stringResource(R.string.dashboard_drift_help),
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SectionHeaderWithHelp(
                    title = title,
                    help = help
                )
                Text(
                    text = when {
                        driftState == com.fauxx.targeting.layer2.DriftState.AVAILABLE && kl != null ->
                            stringResource(R.string.dashboard_drift_value, kl)
                        // #220: an empty imported profile (e.g. personalized ads off) can never
                        // produce a value, so say so instead of "collecting…" forever.
                        driftState == com.fauxx.targeting.layer2.DriftState.NO_PROFILE ->
                            stringResource(R.string.dashboard_drift_no_profile)
                        // #275: drift is computed from imported snapshots, so with no import it
                        // never advances. Point at the action that starts it rather than implying
                        // the user just needs to wait longer.
                        driftState == com.fauxx.targeting.layer2.DriftState.NOT_IMPORTED ->
                            stringResource(R.string.dashboard_drift_not_imported)
                        else -> stringResource(R.string.dashboard_drift_collecting)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

/** Test tag of the notifications-off notice. */
internal const val NOTIFICATIONS_OFF_TAG = "notifications_off_notice"

/**
 * Notifications are off while the engine is on, so Fauxx cannot show its status or ask to
 * resume after a restart. The button asks for the permission when Android will still show
 * the dialog ([canAsk]), and opens the app's notification settings otherwise.
 */
@Composable
internal fun NotificationsOffCard(canAsk: Boolean, onAsk: () -> Unit, onOpenSettings: () -> Unit) {
    Box(Modifier.testTag(NOTIFICATIONS_OFF_TAG)) {
        WarningCard(
            text = stringResource(R.string.dashboard_notifications_off),
            actionLabel = stringResource(
                if (canAsk) R.string.dashboard_notifications_turn_on else R.string.dashboard_warning_action_open_settings
            ),
            onAction = if (canAsk) onAsk else onOpenSettings
        )
    }
}

private fun notificationsEnabled(context: Context): Boolean =
    NotificationManagerCompat.from(context).areNotificationsEnabled()

private fun notificationPermissionGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

/** Whether Android would still show the permission dialog (it stops after a second denial). */
private fun canAskNotificationPermission(activity: Activity?): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true

/** The app's notification settings, or its app-info page if a device has no such screen. */
private fun openNotificationSettings(context: Context) {
    val notifications = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    val appInfo = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        .setData(Uri.fromParts("package", context.packageName, null))
    runCatching { context.startActivity(notifications) }
        .recoverCatching { context.startActivity(appInfo) }
}

@Composable
private fun WarningCard(
    text: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            if (actionLabel != null && onAction != null) {
                TextButton(
                    onClick = onAction,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
private fun WebViewWarningCard(warning: WebViewWarning) {
    val context = LocalContext.current
    val found = warning.found
    val advice = warning.advice
    val provider = found.providerPackage
        ?.let { pkg -> listOfNotNull(pkg, found.providerVersion).joinToString(" ") }
        ?: stringResource(R.string.dashboard_webview_leak_provider_unknown)
    val text = buildList {
        add(stringResource(R.string.dashboard_webview_leak_title))
        add(stringResource(R.string.dashboard_webview_leak_body))
        add(
            stringResource(
                R.string.dashboard_webview_leak_found,
                provider,
                found.missingForPackageNameHiding.joinToString(", ")
            )
        )
        if (found.checkFailed) add(stringResource(R.string.dashboard_webview_leak_check_failed))
        add(
            when (advice.hint) {
                WebViewUpdateHint.PLAY ->
                    stringResource(R.string.dashboard_webview_leak_hint_play, advice.appName)
                WebViewUpdateHint.GOOGLE_WITHOUT_PLAY ->
                    stringResource(R.string.dashboard_webview_leak_hint_google_no_play, advice.appName)
                WebViewUpdateHint.OTHER -> stringResource(R.string.dashboard_webview_leak_hint_system)
                WebViewUpdateHint.UNKNOWN -> stringResource(R.string.dashboard_webview_leak_hint_unknown)
            }
        )
    }.joinToString("\n\n")
    WarningCard(
        text = text,
        actionLabel = when (advice.route) {
            is WebViewUpdateRoute.PlayStore -> stringResource(R.string.dashboard_webview_leak_action)
            is WebViewUpdateRoute.AppDetails -> stringResource(R.string.dashboard_webview_leak_action_details)
            WebViewUpdateRoute.None -> null
        },
        onAction = { openWebViewUpdateRoute(context, advice.route) }
    )
}

/**
 * Follow [route]. Play is opened explicitly in the Play Store app: a bare `market://` link is
 * also handled by F-Droid, which carries no WebView and answered "No such app" (#332).
 */
private fun openWebViewUpdateRoute(context: android.content.Context, route: WebViewUpdateRoute) {
    when (route) {
        is WebViewUpdateRoute.PlayStore -> {
            val market = Intent(Intent.ACTION_VIEW, "market://details?id=${route.packageName}".toUri())
                .setPackage(WebViewUpdateRoute.PLAY_STORE_PACKAGE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val web = Intent(
                Intent.ACTION_VIEW,
                "https://play.google.com/store/apps/details?id=${route.packageName}".toUri()
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(market) }
                .recoverCatching { context.startActivity(web) }
        }
        is WebViewUpdateRoute.AppDetails -> {
            val details = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", route.packageName, null)
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(details) }
        }
        WebViewUpdateRoute.None -> Unit
    }
}

/**
 * Samsung's sleeping-apps steps (#335), with the app's settings page and a fuller guide. Advice,
 * not an error, so a neutral container; buttons stacked so long translations and large font
 * scales never squeeze the primary action.
 */
@Composable
private fun SamsungSleepCard(
    includeUnrestrictedStep: Boolean,
    onOpenAppSettings: () -> Unit,
    onOpenGuide: () -> Unit,
    onDismiss: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            val steps = buildList {
                add(stringResource(R.string.dashboard_samsung_sleep_intro))
                if (includeUnrestrictedStep) add(stringResource(R.string.dashboard_samsung_sleep_step_unrestricted))
                add(stringResource(R.string.dashboard_samsung_sleep_step_never_sleeping))
                add(stringResource(R.string.dashboard_samsung_sleep_note))
            }
            Text(
                text = steps.joinToString("\n\n"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.End
            ) {
                TextButton(onClick = onOpenAppSettings) {
                    Text(stringResource(R.string.dashboard_samsung_sleep_open_settings))
                }
                TextButton(onClick = onOpenGuide) {
                    Text(stringResource(R.string.dashboard_samsung_sleep_guide))
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.dashboard_samsung_sleep_dismiss))
                }
            }
        }
    }
}

@Composable
private fun BatteryOptimizationDialog(onAllow: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.dashboard_battery_dialog_title),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.dashboard_battery_dialog_body_intro),
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = stringResource(R.string.dashboard_battery_dialog_body_action),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onAllow) {
                Text(stringResource(R.string.dashboard_battery_dialog_continue))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.dashboard_battery_dialog_not_now))
            }
        }
    )
}

@Composable
private fun ConsentDialog(onAccept: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.consent_title),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.consent_intro),
                    style = MaterialTheme.typography.bodyMedium
                )
                ConsentBullet(stringResource(R.string.consent_bullet_search))
                ConsentBullet(stringResource(R.string.consent_bullet_browse))
                ConsentBullet(stringResource(R.string.consent_bullet_fingerprint))
                ConsentBullet(stringResource(R.string.consent_bullet_dns))
                ConsentBullet(stringResource(R.string.consent_bullet_location))
                ConsentBullet(stringResource(R.string.consent_bullet_battery))
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.consent_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onAccept) {
                Text(stringResource(R.string.consent_accept))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun ConsentBullet(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "\u2022",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
