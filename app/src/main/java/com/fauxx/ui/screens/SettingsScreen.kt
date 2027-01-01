package com.fauxx.ui.screens

import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ElevatedFilterChip
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.fauxx.network.dns.DohPresets
import com.fauxx.data.model.PageRendering
import com.fauxx.data.model.DnsMode
import com.fauxx.BuildConfig
import com.fauxx.R
import com.fauxx.engine.scheduling.AllowedHours
import com.fauxx.ui.components.ScreenHeader
import com.fauxx.data.model.IntensityLevel
import com.fauxx.data.model.BatteryThresholdType
import com.fauxx.data.model.MIN_ACTIVE_SEARCH_ENGINES
import com.fauxx.engine.modules.SEARCH_ENGINE_IDS
import com.fauxx.engine.modules.searchEngineDisplayName
import com.fauxx.locale.SupportedLocale
import com.fauxx.ui.format.displayNameRes
import com.fauxx.ui.theme.ThemeMode
import com.fauxx.ui.viewmodels.DohSaveResult
import com.fauxx.ui.viewmodels.SettingsUiState
import com.fauxx.ui.viewmodels.SettingsViewModel
import kotlin.math.roundToInt

/**
 * Global settings screen: Wi-Fi/mobile intensity tiers, battery threshold, active hours, clear data.
 */
@Composable
fun SettingsScreen(
    onNavigateToAbout: () -> Unit = {},
    onNavigateToSync: () -> Unit = {},
    onNavigateToCustomPool: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val languageState by viewModel.languageState.collectAsState()
    var showClearDialog by remember { mutableStateOf(false) }
    var showIntensityMenu by remember { mutableStateOf(false) }
    var showLogExportSheet by remember { mutableStateOf(false) }
    var exportedLogs by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        ScreenHeader(title = stringResource(R.string.settings_title))

        // Intensity
        SettingsCard {
            Text(stringResource(R.string.settings_intensity_title), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            // FlowRow (not Row) so the four tiers wrap gracefully onto a second line on
            // narrow screens / large fonts instead of being crushed (issue #76 added Max).
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IntensityLevel.values().forEach { level ->
                    Button(
                        onClick = { viewModel.setIntensity(level) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (uiState.intensity == level)
                                MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Text(
                            text = stringResource(level.displayNameRes()),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (uiState.intensity == level)
                                MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
            Text(
                // The top tier is framed "up to ~N": N is the rate the pacer aims at, not a
                // guarantee, and a soft cap (WebView exec time) keeps it from being literal.
                text = if (uiState.intensity == IntensityLevel.EXTREME) {
                    stringResource(R.string.settings_intensity_actions_per_hour_max, uiState.intensity.actionsPerHour)
                } else {
                    stringResource(R.string.settings_intensity_actions_per_hour, uiState.intensity.actionsPerHour)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // Above MEDIUM the cross-niche dwell floor is lowered to hit the rate, which is a
            // more distinguishable pattern — surface that trade-off honestly (issue #76).
            if (uiState.intensity.actionsPerHour > IntensityLevel.MEDIUM.actionsPerHour) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.settings_intensity_detectability_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        // App language
        SettingsCard {
            Text(
                stringResource(R.string.settings_language_title),
                style = MaterialTheme.typography.titleSmall
            )
            Spacer(Modifier.height(8.dp))
            LanguagePickerOption(
                label = stringResource(R.string.settings_language_system_default),
                selected = languageState.userOverride == null,
                enabled = true,
                onClick = { viewModel.setLanguage(null) }
            )
            SupportedLocale.values().forEach { locale ->
                val shipped = locale in languageState.shippedLocales
                LanguagePickerOption(
                    label = locale.displayName,
                    selected = languageState.userOverride == locale,
                    enabled = shipped,
                    suffix = if (!shipped) stringResource(R.string.settings_language_coming_soon) else null,
                    onClick = { viewModel.setLanguage(locale) }
                )
            }
            Text(
                text = if (languageState.userOverride == null) {
                    stringResource(R.string.settings_language_subtitle_system)
                } else {
                    stringResource(R.string.settings_language_subtitle_explicit)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Theme
        SettingsCard {
            Text(stringResource(R.string.settings_theme_title), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeMode.values().forEach { mode ->
                    Button(
                        onClick = { viewModel.setThemeMode(mode) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (uiState.themeMode == mode)
                                MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = stringResource(mode.displayNameRes()),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (uiState.themeMode == mode)
                                MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
            Text(
                text = when (uiState.themeMode) {
                    ThemeMode.SYSTEM -> stringResource(R.string.settings_theme_system_subtitle)
                    ThemeMode.LIGHT -> stringResource(R.string.settings_theme_light_subtitle)
                    ThemeMode.DARK -> stringResource(R.string.settings_theme_dark_subtitle)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Mobile data intensity (issue #62) — replaces the old all-or-nothing Wi-Fi-only
        // toggle: Off keeps the legacy pause-on-mobile behavior, the tiers run the engine
        // on mobile data at a (typically lower) rate of their own.
        SettingsCard {
            Text(stringResource(R.string.settings_mobile_intensity_title), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Off first, then the same tier ladder as the Wi-Fi card above.
                (listOf<IntensityLevel?>(null) + IntensityLevel.values()).forEach { level ->
                    Button(
                        onClick = { viewModel.setMobileIntensity(level) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (uiState.mobileIntensity == level)
                                MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Text(
                            text = if (level == null) stringResource(R.string.settings_intensity_off)
                            else stringResource(level.displayNameRes()),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (uiState.mobileIntensity == level)
                                MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
            val mobile = uiState.mobileIntensity
            Text(
                text = when {
                    mobile == null -> stringResource(R.string.settings_mobile_intensity_off_description)
                    mobile == IntensityLevel.EXTREME ->
                        stringResource(R.string.settings_intensity_actions_per_hour_max, mobile.actionsPerHour)
                    else -> stringResource(R.string.settings_intensity_actions_per_hour, mobile.actionsPerHour)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if ((mobile?.actionsPerHour ?: 0) > IntensityLevel.MEDIUM.actionsPerHour) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.settings_intensity_detectability_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (mobile != null) {
                val usedToday by viewModel.mobileDataToday.collectAsState()
                Spacer(Modifier.height(4.dp))
                MobileDataLimitSection(
                    level = mobile,
                    images = uiState.imagesOnMobile,
                    limitMb = uiState.mobileDataLimitMb,
                    usedToday = usedToday,
                    activeHours = uiState.activeHoursPerDay,
                    supported = viewModel.mobileDataCounted,
                    onLimitChange = viewModel::setMobileDataLimitMb,
                )
            }
        }

        // Wi-Fi intensity while charging (issue #316): a boost over the Wi-Fi tier while plugged
        // in. Never touches mobile data or metered Wi-Fi, which keep the card above.
        SettingsCard {
            Text(stringResource(R.string.settings_charging_intensity_title), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                (listOf<IntensityLevel?>(null) + IntensityLevel.values()).forEach { level ->
                    Button(
                        onClick = { viewModel.setChargingIntensity(level) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (uiState.chargingIntensity == level)
                                MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Text(
                            text = if (level == null) stringResource(R.string.settings_intensity_off)
                            else stringResource(level.displayNameRes()),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (uiState.chargingIntensity == level)
                                MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
            val charging = uiState.chargingIntensity
            Text(
                text = when {
                    charging == null -> stringResource(R.string.settings_charging_intensity_off_description)
                    charging == IntensityLevel.EXTREME ->
                        stringResource(R.string.settings_intensity_actions_per_hour_max, charging.actionsPerHour)
                    else -> stringResource(R.string.settings_intensity_actions_per_hour, charging.actionsPerHour)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (charging != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    // A boost never lowers the rate, so say when the choice cannot raise it.
                    text = if (charging.actionsPerHour > uiState.intensity.actionsPerHour) {
                        stringResource(R.string.settings_charging_intensity_description)
                    } else {
                        stringResource(R.string.settings_charging_intensity_not_higher)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if ((charging?.actionsPerHour ?: 0) > IntensityLevel.MEDIUM.actionsPerHour) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.settings_intensity_detectability_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        // Resume after reboot
        SettingsCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_resume_on_boot_title), style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(R.string.settings_resume_on_boot_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = uiState.resumeOnBoot,
                    onCheckedChange = { viewModel.setResumeOnBoot(it) }
                )
            }
        }

        // Image loading on synthetic pages: realism and tracking pixels versus data use
        SettingsCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_load_images_title), style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(R.string.settings_load_images_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = uiState.loadImages,
                    onCheckedChange = { viewModel.setLoadImages(it) }
                )
            }
            // Images on mobile data are a choice of their own (#432).
            if (uiState.loadImages) {
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.settings_load_images_mobile_title),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            stringResource(R.string.settings_load_images_mobile_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = uiState.loadImagesOnMobile,
                        onCheckedChange = { viewModel.setLoadImagesOnMobile(it) }
                    )
                }
            }
        }

        // Drawing synthetic pages as if on screen: realism versus battery (#322)
        SettingsCard {
            Text(stringResource(R.string.settings_page_rendering_title), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.settings_page_rendering_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((mode, label) in listOf(
                    PageRendering.ALL_PAGES to R.string.settings_page_rendering_all,
                    PageRendering.SEARCH_ONLY to R.string.settings_page_rendering_search,
                    PageRendering.OFF to R.string.settings_page_rendering_off,
                )) {
                    ElevatedFilterChip(
                        selected = uiState.pageRendering == mode,
                        onClick = { viewModel.setPageRendering(mode) },
                        label = { Text(stringResource(label)) }
                    )
                }
            }
        }

        // Custom DNS for Fauxx's own traffic (#227)
        val customDnsAvailable by viewModel.customDnsAvailable.collectAsState()
        CustomDnsCard(
            uiState = uiState,
            available = customDnsAvailable,
            onEnabledChange = viewModel::setCustomDnsEnabled,
            onModeChange = viewModel::setDnsMode,
            onProviderChange = viewModel::setDohProvider,
            onSaveCustomUrl = viewModel::saveDohCustom,
            onSkipCertificateCheckChange = viewModel::setDohSkipCertificateCheck,
            onSavePlainServer = viewModel::savePlainDnsServer,
            onRouteNoiseChange = viewModel::setRouteDnsNoise,
            onStrictChange = viewModel::setDnsStrict,
        )

        // Battery threshold
        SettingsCard {
            // While on Battery
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(R.string.settings_battery_threshold_battery_title), style = MaterialTheme.typography.titleSmall)
                Text(
                    "${uiState.batteryThresholdBattery}%",
                    color = MaterialTheme.colorScheme.primary,
                    fontFamily = FontFamily.Monospace
                )
            }
            Slider(
                value = uiState.batteryThresholdBattery.toFloat(),
                onValueChange = { viewModel.setBatteryThreshold(it.toInt(), BatteryThresholdType.BATTERY) },
                valueRange = 0f..100f,
                steps = 19
            )
            Spacer(Modifier.height(8.dp))

            // While charging
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(R.string.settings_battery_threshold_charging_title), style = MaterialTheme.typography.titleSmall)
                Text(
                    "${uiState.batteryThresholdCharging}%",
                    color = MaterialTheme.colorScheme.primary,
                    fontFamily = FontFamily.Monospace
                )
            }
            Slider(
                value = uiState.batteryThresholdCharging.toFloat(),
                onValueChange = { viewModel.setBatteryThreshold(it.toInt(), BatteryThresholdType.CHARGING) },
                valueRange = 0f..100f,
                steps = 19
            )
            Spacer(Modifier.height(8.dp))

            // Battery Saver (#313)
            LabelledSwitch(
                title = stringResource(R.string.settings_battery_saver_title),
                description = stringResource(R.string.settings_battery_saver_description),
                checked = uiState.pauseOnBatterySaver,
                enabled = true,
                onCheckedChange = viewModel::setPauseOnBatterySaver,
            )
        }

        // Active hours
        SettingsCard {
            Text(stringResource(R.string.settings_active_hours_title), style = MaterialTheme.typography.titleSmall)
            Text(
                activeHoursLabel(
                    uiState.allowedHoursStart,
                    uiState.allowedHoursEnd,
                    stringResource(R.string.settings_active_hours_all_day)
                ),
                color = MaterialTheme.colorScheme.primary,
                fontFamily = FontFamily.Monospace
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.settings_active_hours_start_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                value = uiState.allowedHoursStart.toFloat(),
                // Issue #61: the slider snaps to integer positions visually, but Compose's
                // internal fraction × range arithmetic produces values like 6.99999… for the
                // hour-7 snap (1/23 × 23 doesn't round-trip exactly in float). toInt()
                // truncates 6.99999 to 6, so dragging onto hour 7 silently writes hour 6 —
                // making 7 unreachable. roundToInt() resolves to the nearest integer hour.
                onValueChange = { viewModel.setAllowedHoursStart(it.roundToInt()) },
                valueRange = 0f..23f,
                steps = 22
            )
            Text(
                stringResource(R.string.settings_active_hours_end_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                value = uiState.allowedHoursEnd.toFloat(),
                // Issue #128: the End bound reaches 24 (Start stays 0..23) so a user can pick
                // a full-day window. "0:00 – 24:00" renders for free and the engine already
                // treats start < end (0 until 24) as always-active, so no engine change.
                onValueChange = { viewModel.setAllowedHoursEnd(it.roundToInt()) },
                valueRange = 0f..24f,
                steps = 23
            )
            Text(
                stringResource(R.string.settings_active_hours_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val windowHours = (uiState.allowedHoursEnd - uiState.allowedHoursStart).let {
                if (it < 0) it + 24 else it
            }
            if (windowHours in 1..8) {
                Text(
                    stringResource(R.string.settings_active_hours_narrow_window_warning, windowHours),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        // Search engines (issue #281): let users spare an engine they trust from the
        // synthetic traffic, without letting them collapse the pool onto one SERP.
        SettingsCard {
            Text(
                stringResource(R.string.settings_search_engines_title),
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                stringResource(R.string.settings_search_engines_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            SEARCH_ENGINE_IDS.forEach { id ->
                val enabled = id !in uiState.excludedSearchEngines
                // The last two active engines are pinned on, so the switch is disabled
                // rather than silently refusing the tap.
                val pinned = uiState.isLastRequiredSearchEngine(id)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        searchEngineDisplayName(id),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (pinned) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurface
                    )
                    Switch(
                        checked = enabled,
                        enabled = !pinned,
                        onCheckedChange = { viewModel.setSearchEngineEnabled(id, it) }
                    )
                }
            }
            Text(
                stringResource(
                    R.string.settings_search_engines_minimum_notice,
                    MIN_ACTIVE_SEARCH_ENGINES
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // The user's own searches and sites (#328)
        SettingsCard {
            Text(stringResource(R.string.custom_pool_title), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.custom_pool_settings_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = onNavigateToCustomPool) {
                Text(stringResource(R.string.custom_pool_settings_button))
            }
        }

        // Log retention (issue #73)
        SettingsCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(R.string.settings_log_retention_title), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.settings_log_retention_value, uiState.logRetentionDays),
                    color = MaterialTheme.colorScheme.primary,
                    fontFamily = FontFamily.Monospace
                )
            }
            Slider(
                value = uiState.logRetentionDays.toFloat(),
                onValueChange = { viewModel.setLogRetentionDays(it.roundToInt()) },
                valueRange = 1f..90f
            )
            Text(
                stringResource(R.string.settings_log_retention_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(8.dp))

        // Clear all data
        Button(
            onClick = { showClearDialog = true },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.settings_clear_all_data_button))
        }

        // Export debug logs
        Button(
            onClick = {
                val logs = viewModel.getScrubbedLogs()
                if (logs.isNotBlank()) {
                    exportedLogs = logs
                    showLogExportSheet = true
                }
            },
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.settings_export_debug_logs_button), color = MaterialTheme.colorScheme.onSurface)
        }

        // LAN sync (E13 #178)
        Button(
            onClick = onNavigateToSync,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.settings_lan_sync_button), color = MaterialTheme.colorScheme.onSurface)
        }

        // About & Privacy
        Button(
            onClick = onNavigateToAbout,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.settings_about_privacy_button), color = MaterialTheme.colorScheme.onSurface)
        }

        Spacer(Modifier.height(16.dp))

        // Version info
        Text(
            text = stringResource(R.string.settings_version_info, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }

    if (showClearDialog) {
        val restarts = remember { viewModel.clearAllRestarts() }
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text(stringResource(R.string.settings_clear_dialog_title)) },
            text = {
                val body = stringResource(R.string.settings_clear_dialog_body)
                Text(if (restarts) body + "\n\n" + stringResource(R.string.settings_clear_dialog_restart) else body)
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.resetToDefaults()
                    showClearDialog = false
                }) { Text(stringResource(R.string.settings_clear_dialog_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    if (showLogExportSheet) {
        LogExportSheet(
            title = stringResource(R.string.settings_export_debug_logs_button),
            content = exportedLogs,
            fileName = "fauxx_debug_logs.txt",
            onDismiss = { showLogExportSheet = false }
        )
    }
}

/**
 * The active-hours range, or [allDay] for a window that never closes: start equal to end, or
 * 0-24. A start equal to end read "23:00 – 23:00", which looks like an empty window.
 */
internal fun activeHoursLabel(start: Int, end: Int, allDay: String): String =
    if (AllowedHours.isAllDay(start, end)) allDay else "$start:00 – $end:00"

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp), content = content)
    }
}

/**
 * Custom DNS (#227): route the sites Fauxx visits through a resolver of the user's choosing, over
 * DNS-over-HTTPS or plain DNS. URLs and server addresses are saved on an explicit tap, not per
 * keystroke, because every saved change restarts the proxy.
 */
@Composable
private fun CustomDnsCard(
    uiState: SettingsUiState,
    available: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onModeChange: (DnsMode) -> Boolean,
    onProviderChange: (String) -> Unit,
    onSaveCustomUrl: (String, String) -> DohSaveResult,
    onSkipCertificateCheckChange: (Boolean) -> Unit,
    onSavePlainServer: (String) -> Boolean,
    onRouteNoiseChange: (Boolean) -> Unit,
    onStrictChange: (Boolean) -> Boolean,
) {
    val enabled = uiState.dnsMode != DnsMode.SYSTEM
    SettingsCard {
        // A WebView without proxy support cannot use custom DNS, but a setting saved earlier stays
        // switchable OFF: in strict mode it blocks all browsing (#333), and that must have a way out.
        LabelledSwitch(
            title = stringResource(R.string.settings_dns_title),
            description = stringResource(if (available) R.string.settings_dns_description else R.string.settings_dns_unavailable),
            checked = enabled,
            enabled = available || enabled,
            onCheckedChange = onEnabledChange,
        )
        if (!available) {
            if (enabled && uiState.dnsStrict) {
                Spacer(Modifier.height(8.dp))
                StrictDnsSwitch(uiState, onStrictChange)
            }
            return@SettingsCard
        }
        if (!enabled) return@SettingsCard

        var needsPlainServer by rememberSaveable { mutableStateOf(false) }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Highlight follows the section actually shown, so a pending plain hint never leaves
            // the DoH chip lit over the plain section.
            ElevatedFilterChip(
                selected = uiState.dnsMode == DnsMode.DOH && !needsPlainServer,
                onClick = { needsPlainServer = false; onModeChange(DnsMode.DOH) },
                label = { Text(stringResource(R.string.settings_dns_type_doh)) }
            )
            ElevatedFilterChip(
                selected = uiState.dnsMode == DnsMode.PLAIN || needsPlainServer,
                // No saved server yet: show the field's hint instead of silently ignoring the tap.
                onClick = { needsPlainServer = !onModeChange(DnsMode.PLAIN) },
                label = { Text(stringResource(R.string.settings_dns_type_plain)) }
            )
        }

        Spacer(Modifier.height(8.dp))
        if (uiState.dnsMode == DnsMode.PLAIN || needsPlainServer) {
            PlainDnsSection(uiState, needsPlainServer, onSavePlainServer) { needsPlainServer = false }
        } else {
            DohSection(uiState, onProviderChange, onSaveCustomUrl, onSkipCertificateCheckChange)
        }

        Spacer(Modifier.height(8.dp))
        // Strict mode sends DNS noise to the custom resolver too (#333), so the switch shows that.
        LabelledSwitch(
            title = stringResource(R.string.settings_dns_noise_title),
            description = stringResource(
                if (uiState.dnsStrict) R.string.settings_dns_noise_strict_description else R.string.settings_dns_noise_description
            ),
            checked = uiState.routeDnsNoise || uiState.dnsStrict,
            enabled = !uiState.dnsStrict,
            onCheckedChange = onRouteNoiseChange,
        )
        Spacer(Modifier.height(8.dp))
        StrictDnsSwitch(uiState, onStrictChange)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.settings_dns_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * "Never fall back to your device's DNS" (#333). Turning it on is refused while the custom
 * resolver is an http:// one named by a hostname with no server IP, and the reason shown.
 */
@Composable
private fun ColumnScope.StrictDnsSwitch(uiState: SettingsUiState, onStrictChange: (Boolean) -> Boolean) {
    var needsServerIp by rememberSaveable { mutableStateOf(false) }
    LabelledSwitch(
        title = stringResource(R.string.settings_dns_strict_title),
        description = stringResource(R.string.settings_dns_strict_description),
        checked = uiState.dnsStrict,
        enabled = true,
        onCheckedChange = { needsServerIp = !onStrictChange(it) },
    )
    if (needsServerIp && !uiState.dnsStrict) {
        Text(
            stringResource(R.string.settings_dns_strict_needs_server_ip),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun ColumnScope.DohSection(
    uiState: SettingsUiState,
    onProviderChange: (String) -> Unit,
    onSaveCustomUrl: (String, String) -> DohSaveResult,
    onSkipCertificateCheckChange: (Boolean) -> Unit,
) {
    // rememberSaveable: an unsaved URL survives rotation and other configuration changes.
    var draft by rememberSaveable { mutableStateOf(uiState.dohCustomUrl) }
    var ipDraft by rememberSaveable { mutableStateOf(uiState.dohCustomServerIp) }
    var invalid by rememberSaveable { mutableStateOf(false) }
    var invalidIp by rememberSaveable { mutableStateOf(false) }
    var needsUrl by rememberSaveable { mutableStateOf(false) }
    var ipNeedsUrl by rememberSaveable { mutableStateOf(false) }
    var publicIpForHttp by rememberSaveable { mutableStateOf(false) }
    var ipNeededInStrict by rememberSaveable { mutableStateOf(false) }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (preset in DohPresets.ALL) {
            ElevatedFilterChip(
                selected = uiState.dohProvider == preset.id,
                onClick = { onProviderChange(preset.id) },
                label = { Text(preset.label) }
            )
        }
        ElevatedFilterChip(
            selected = uiState.dohProvider == DohPresets.CUSTOM_ID,
            onClick = {
                // No saved URL yet: say so instead of silently ignoring the tap.
                if (DohPresets.isValidCustomUrl(uiState.dohCustomUrl, uiState.dohCustomServerIp)) {
                    onProviderChange(DohPresets.CUSTOM_ID)
                } else {
                    needsUrl = true
                }
            },
            label = { Text(stringResource(R.string.settings_dns_provider_custom)) }
        )
    }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = draft,
        onValueChange = { draft = it; invalid = false; needsUrl = false; ipNeedsUrl = false },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(stringResource(R.string.settings_dns_custom_label)) },
        placeholder = { Text("https://dns.example/dns-query") },
        isError = invalid,
        supportingText = when {
            invalid -> { { Text(stringResource(R.string.settings_dns_custom_invalid)) } }
            ipNeedsUrl -> { { Text(stringResource(R.string.settings_dns_custom_ip_needs_url)) } }
            needsUrl -> { { Text(stringResource(R.string.settings_dns_custom_needed)) } }
            else -> null
        },
    )
    OutlinedTextField(
        value = ipDraft,
        onValueChange = { ipDraft = it; invalidIp = false; publicIpForHttp = false; ipNeededInStrict = false },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(stringResource(R.string.settings_dns_custom_ip_label)) },
        placeholder = { Text("192.168.1.2") },
        isError = invalidIp || publicIpForHttp || ipNeededInStrict,
        supportingText = {
            Text(
                stringResource(
                    when {
                        invalidIp -> R.string.settings_dns_custom_ip_invalid
                        publicIpForHttp -> R.string.settings_dns_custom_ip_public_for_http
                        ipNeededInStrict -> R.string.settings_dns_strict_needs_server_ip
                        else -> R.string.settings_dns_custom_ip_help
                    }
                )
            )
        },
    )
    TextButton(
        // A blank URL removes the stored one, and its server IP (see SettingsViewModel.saveDohCustom).
        onClick = {
            val result = onSaveCustomUrl(draft, ipDraft)
            invalid = result == DohSaveResult.INVALID_URL
            invalidIp = result == DohSaveResult.INVALID_SERVER_IP
            publicIpForHttp = result == DohSaveResult.PUBLIC_SERVER_IP_FOR_HTTP
            ipNeededInStrict = result == DohSaveResult.NEEDS_SERVER_IP
            ipNeedsUrl = result == DohSaveResult.MISSING_URL
            if (result == DohSaveResult.SAVED) {
                needsUrl = false
                if (draft.isBlank()) ipDraft = ""
            }
        },
        enabled = draft.trim() != uiState.dohCustomUrl || ipDraft.trim() != uiState.dohCustomServerIp,
        modifier = Modifier.align(Alignment.End)
    ) { Text(stringResource(R.string.settings_dns_custom_save)) }
    // An http:// resolver (#334): say plainly, for as long as it is in use, what that gives up.
    val cleartext = DohPresets.isCleartext(uiState.dohCustomUrl)
    if (uiState.dohProvider == DohPresets.CUSTOM_ID && cleartext) {
        Text(
            stringResource(R.string.settings_dns_cleartext_warning),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    // Only a saved custom https URL can skip the check; the presets are always verified, and http
    // has no certificate. Disabled while an edit is unsaved: the switch acts on the SAVED server,
    // not the one being typed.
    if (uiState.dohProvider == DohPresets.CUSTOM_ID && !cleartext) {
        LabelledSwitch(
            title = stringResource(R.string.settings_dns_insecure_title),
            description = stringResource(R.string.settings_dns_insecure_description),
            checked = uiState.dohSkipCertificateCheck,
            enabled = draft.trim() == uiState.dohCustomUrl && ipDraft.trim() == uiState.dohCustomServerIp,
            onCheckedChange = onSkipCertificateCheckChange,
        )
    }
}

@Composable
private fun ColumnScope.PlainDnsSection(
    uiState: SettingsUiState,
    needsServer: Boolean,
    onSavePlainServer: (String) -> Boolean,
    onSaved: () -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf(uiState.plainDnsServer) }
    var invalid by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = draft,
        onValueChange = { draft = it; invalid = false },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(stringResource(R.string.settings_dns_plain_label)) },
        placeholder = { Text("9.9.9.9") },
        isError = invalid,
        supportingText = when {
            invalid -> { { Text(stringResource(R.string.settings_dns_plain_invalid)) } }
            needsServer -> { { Text(stringResource(R.string.settings_dns_plain_needed)) } }
            else -> null
        },
    )
    TextButton(
        // A blank save removes the stored server (see SettingsViewModel.savePlainDnsServer).
        onClick = { invalid = !onSavePlainServer(draft); if (!invalid) onSaved() },
        enabled = draft.trim() != uiState.plainDnsServer,
        modifier = Modifier.align(Alignment.End)
    ) { Text(stringResource(R.string.settings_dns_custom_save)) }
    Text(
        stringResource(R.string.settings_dns_plain_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** A title, a description and a switch as ONE toggleable row, so TalkBack announces them together. */
@Composable
private fun LabelledSwitch(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}

@Composable
private fun LanguagePickerOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    suffix: String? = null
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.surface,
            disabledContainerColor = MaterialTheme.colorScheme.surface
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = when {
                    selected -> MaterialTheme.colorScheme.onPrimary
                    !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    else -> MaterialTheme.colorScheme.onSurface
                }
            )
            if (suffix != null) {
                Text(
                    text = suffix,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            }
        }
    }
}
