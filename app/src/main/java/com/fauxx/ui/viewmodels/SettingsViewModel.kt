package com.fauxx.ui.viewmodels

import com.fauxx.data.model.PageRendering
import com.fauxx.data.model.DnsMode
import com.fauxx.engine.webview.WebViewCapabilities
import com.fauxx.network.dns.DohPresets
import com.fauxx.network.dns.PlainDnsServer
import com.fauxx.service.EngineRecheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fauxx.BuildConfig
import com.fauxx.data.DataReset
import com.fauxx.data.model.IntensityLevel
import com.fauxx.data.model.BatteryThresholdType
import com.fauxx.data.model.MIN_ACTIVE_SEARCH_ENGINES
import com.fauxx.engine.modules.SEARCH_ENGINE_IDS
import com.fauxx.data.model.DEFAULT_MOBILE_DATA_LIMIT_MB
import com.fauxx.engine.MobileDataMeter
import com.fauxx.engine.PoisonProfileRepository
import com.fauxx.locale.LocaleManager
import com.fauxx.locale.SupportedLocale
import com.fauxx.logging.EncryptedFileTree
import com.fauxx.logging.LogScrubber
import com.fauxx.ui.theme.ThemeMode
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsUiState(
    val intensity: IntensityLevel = IntensityLevel.MEDIUM,
    /** Action rate on mobile data; null = paused on mobile (issue #62). */
    val mobileIntensity: IntensityLevel? = null,
    /** Wi-Fi rate while charging; null = Off, the Wi-Fi intensity applies (issue #316). */
    val chargingIntensity: IntensityLevel? = null,
    val batteryThresholdBattery: Int = 20,
    val batteryThresholdCharging: Int = 20,
    /** Pause while Battery Saver is on (issue #313). */
    val pauseOnBatterySaver: Boolean = false,
    val allowedHoursStart: Int = 7,
    val allowedHoursEnd: Int = 23,
    val logRetentionDays: Int = 7,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val resumeOnBoot: Boolean = true,
    /** Whether synthetic page loads fetch images (see [com.fauxx.data.model.PoisonProfile.loadImages]). */
    val loadImages: Boolean = false,
    /** Whether [loadImages] also applies on mobile data (#432). */
    val loadImagesOnMobile: Boolean = false,
    /** Most mobile data to use in a day, in MB; null = no limit (#432). */
    val mobileDataLimitMb: Int? = DEFAULT_MOBILE_DATA_LIMIT_MB,
    /** Which synthetic pages are drawn as if on screen (#322, see [com.fauxx.data.model.PageRendering]). */
    val pageRendering: PageRendering = PageRendering.ALL_PAGES,
    /** Custom DNS for Fauxx's own traffic (#227). */
    val dnsMode: DnsMode = DnsMode.SYSTEM,
    val dohProvider: String = DohPresets.DEFAULT_ID,
    val dohCustomUrl: String = "",
    val dohCustomServerIp: String = "",
    val dohSkipCertificateCheck: Boolean = false,
    val plainDnsServer: String = "",
    val routeDnsNoise: Boolean = false,
    val preferredCustomDnsMode: DnsMode = DnsMode.DOH,
    /** Strict custom DNS (#333, see [com.fauxx.data.model.PoisonProfile.dnsStrict]). */
    val dnsStrict: Boolean = false,
    /** Search engines the user opted out of poisoning (issue #281). */
    val excludedSearchEngines: Set<String> = emptySet(),
) {
    /** Whether pages fetch images while on mobile data, which decides what a level costs there. */
    val imagesOnMobile: Boolean get() = loadImages && loadImagesOnMobile

    /** Hours a day the engine may run; 24 when the hours start and end together. */
    val activeHoursPerDay: Int
        get() = (allowedHoursEnd - allowedHoursStart).let { if (it <= 0) it + 24 else it }

    /** Engines still in the rotation, in pool order (issue #281). */
    val activeSearchEngineCount: Int
        get() = SEARCH_ENGINE_IDS.count { it !in excludedSearchEngines }

    /**
     * True when turning [id] off would drop below [MIN_ACTIVE_SEARCH_ENGINES]. The Settings
     * screen disables the switch in that case rather than letting the user collapse the
     * noise onto a single SERP, which would be trivially separable from real traffic.
     */
    fun isLastRequiredSearchEngine(id: String): Boolean =
        id !in excludedSearchEngines && activeSearchEngineCount <= MIN_ACTIVE_SEARCH_ENGINES
}

/**
 * UI state for the app-language picker. `userOverride == null` means "follow system locale";
 * any other value is an explicit user selection. `shippedLocales` enumerates locales that
 * are actually selectable; the picker greys out unshipped entries.
 */
data class LanguageUiState(
    val userOverride: SupportedLocale? = null,
    val shippedLocales: Set<SupportedLocale> = emptySet()
)

/** How long a changed setting must hold before [EngineRecheck] runs; see [SettingsViewModel]. */
internal const val RECHECK_AFTER_MS = 1_500L

/**
 * Whether [new] changes a setting that decides if the engine may run now, and so could bring back a
 * resigned engine: its active hours, the mobile-data level (a metered or mobile network) and the
 * battery floors. Not the Battery Saver switch: that pause never resigns.
 */
internal fun changesWhenTheEngineMayRun(old: SettingsUiState, new: SettingsUiState): Boolean =
    old.allowedHoursStart != new.allowedHoursStart ||
        old.allowedHoursEnd != new.allowedHoursEnd ||
        old.mobileIntensity != new.mobileIntensity ||
        old.batteryThresholdBattery != new.batteryThresholdBattery ||
        old.batteryThresholdCharging != new.batteryThresholdCharging

/** Outcome of [SettingsViewModel.saveDohCustom], so the screen can mark the right field. */
enum class DohSaveResult {
    SAVED,
    INVALID_URL,
    INVALID_SERVER_IP,
    MISSING_URL,

    /** An http:// resolver with a public server IP: its queries would cross the internet unencrypted (#334). */
    PUBLIC_SERVER_IP_FOR_HTTP,

    /** Strict mode with an http:// resolver named by a hostname: its IP is needed (#333). */
    NEEDS_SERVER_IP,
}

/**
 * ViewModel for the Settings screen. Manages global engine configuration and
 * user-initiated data deletion (privacy control).
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val profileRepo: PoisonProfileRepository,
    private val encryptedFileTree: EncryptedFileTree,
    private val localeManager: LocaleManager,
    private val dataReset: DataReset,
    private val engineRecheck: EngineRecheck,
    private val webViewCapabilities: WebViewCapabilities = WebViewCapabilities.SYSTEM,
    private val mobileData: MobileDataMeter = MobileDataMeter.NONE,
) : ViewModel() {

    /** Mobile data used today, in bytes (#432). */
    val mobileDataToday: StateFlow<Long> = mobileData.usedToday
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    /** Whether this phone counts data per app, which the daily limit needs (#432). */
    val mobileDataCounted: Boolean get() = mobileData.supported

    /** The pending [EngineRecheck] after a change to when the engine may run; see [update]. */
    private var recheckJob: Job? = null

    /**
     * Whether custom DNS can be offered at all (#227): it needs a WebView with `PROXY_OVERRIDE`.
     * Checked once, off the main thread, since the first feature query can load the WebView
     * provider (#55). Starts true so the section does not flash disabled on capable devices.
     */
    val customDnsAvailable: StateFlow<Boolean> = flow { emit(webViewCapabilities.canUseProxy()) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    private val _uiState = MutableStateFlow(loadFromProfile())
    val uiState: StateFlow<SettingsUiState> = _uiState

    private val shippedLocales: Set<SupportedLocale> = BuildConfig.SHIPPED_LOCALES
        .mapNotNull { tag -> runCatching { SupportedLocale.fromTag(tag) }.getOrNull() }
        .toSet()
        .ifEmpty { setOf(SupportedLocale.EN) }

    val languageState: StateFlow<LanguageUiState> = localeManager.userOverrideFlow
        .map { override -> LanguageUiState(userOverride = override, shippedLocales = shippedLocales) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = LanguageUiState(
                userOverride = null,
                shippedLocales = shippedLocales
            )
        )

    fun setIntensity(level: IntensityLevel) { update { it.copy(intensity = level) } }
    /** Null pauses on mobile data — the legacy "Wi-Fi only" behavior (issue #62). */
    fun setMobileIntensity(level: IntensityLevel?) { update { it.copy(mobileIntensity = level) } }
    /** Null turns the charging boost off (issue #316). */
    fun setChargingIntensity(level: IntensityLevel?) { update { it.copy(chargingIntensity = level) } }
    fun setBatteryThreshold(v: Int, t: BatteryThresholdType) = update {
        when (t) {
            BatteryThresholdType.BATTERY -> it.copy(batteryThresholdBattery = v)
            BatteryThresholdType.CHARGING -> it.copy(batteryThresholdCharging = v)
        }
    }

    fun setPauseOnBatterySaver(v: Boolean) { update { it.copy(pauseOnBatterySaver = v) } }

    fun setAllowedHoursStart(v: Int) { update { it.copy(allowedHoursStart = v) } }
    fun setAllowedHoursEnd(v: Int) { update { it.copy(allowedHoursEnd = v) } }
    fun setLogRetentionDays(v: Int) { update { it.copy(logRetentionDays = v) } }
    fun setThemeMode(mode: ThemeMode) { update { it.copy(themeMode = mode) } }
    fun setResumeOnBoot(v: Boolean) { update { it.copy(resumeOnBoot = v) } }
    fun setLoadImages(v: Boolean) { update { it.copy(loadImages = v) } }
    fun setLoadImagesOnMobile(v: Boolean) { update { it.copy(loadImagesOnMobile = v) } }
    /** Null removes the daily mobile data limit (#432). */
    fun setMobileDataLimitMb(mb: Int?) { update { it.copy(mobileDataLimitMb = mb) } }
    fun setPageRendering(v: PageRendering) { update { it.copy(pageRendering = v) } }
    /**
     * Turning custom DNS on restores the mode the user last chose (plain only if its server is still
     * valid), instead of always landing on DoH and silently dropping a plain setup.
     */
    fun setCustomDnsEnabled(v: Boolean) {
        update {
            val restored = if (it.preferredCustomDnsMode == DnsMode.PLAIN && PlainDnsServer.parse(it.plainDnsServer) != null) {
                DnsMode.PLAIN
            } else {
                DnsMode.DOH
            }
            it.copy(dnsMode = if (v) restored else DnsMode.SYSTEM)
        }
    }

    /** Pick encrypted or plain DNS. Plain is only selectable once a server address is saved. */
    fun setDnsMode(mode: DnsMode): Boolean {
        if (mode == DnsMode.PLAIN && PlainDnsServer.parse(_uiState.value.plainDnsServer) == null) return false
        update { it.copy(dnsMode = mode, preferredCustomDnsMode = if (mode == DnsMode.SYSTEM) it.preferredCustomDnsMode else mode) }
        return true
    }

    fun setRouteDnsNoise(v: Boolean) { update { it.copy(routeDnsNoise = v) } }

    /**
     * Never fall back to the device's DNS while custom DNS is on (#333). Refused (false) while the
     * custom resolver is an http:// one named by a hostname with no server IP: strict mode could
     * never look that name up, so it would block all browsing. The screen asks for the IP instead.
     */
    fun setDnsStrict(v: Boolean): Boolean {
        val s = _uiState.value
        if (v && s.dnsMode == DnsMode.DOH && s.dohProvider == DohPresets.CUSTOM_ID &&
            DohPresets.needsServerIpInStrict(s.dohCustomUrl, s.dohCustomServerIp)
        ) return false
        update { it.copy(dnsStrict = v) }
        return true
    }

    /**
     * Save a plain DNS server (an IP, optionally with a port) and switch to it. Saved on an explicit
     * tap, like the DoH URL, since every saved change restarts the proxy. A blank save removes the
     * stored server, falling back to encrypted DNS if plain was in use.
     */
    fun savePlainDnsServer(text: String): Boolean {
        if (text.isBlank()) {
            update {
                it.copy(
                    plainDnsServer = "",
                    dnsMode = if (it.dnsMode == DnsMode.PLAIN) DnsMode.DOH else it.dnsMode,
                    preferredCustomDnsMode = DnsMode.DOH,
                )
            }
            return true
        }
        if (PlainDnsServer.parse(text) == null) return false
        update { it.copy(plainDnsServer = text.trim(), dnsMode = DnsMode.PLAIN, preferredCustomDnsMode = DnsMode.PLAIN) }
        return true
    }
    fun setDohProvider(id: String) { update { it.copy(dohProvider = id) } }

    /**
     * Save the user's own DoH URL, with an optional server IP, and select it. Rejects anything but a
     * valid https URL, or an http one on a private network (#334), and, when given, a numeric IP
     * (private, for http). Called on an explicit save rather than per
     * keystroke: every saved change restarts the loopback proxy, and each prefix of a URL being
     * typed would otherwise be a restart.
     *
     * Saving a blank URL REMOVES the stored one (a personal resolver URL identifies its owner, so
     * deleting it must not require clearing all data), falling back to the default preset if the
     * custom one was selected.
     */
    fun saveDohCustom(url: String, serverIp: String): DohSaveResult {
        // A server IP belongs to a URL. A NEW one typed without a URL would otherwise take the
        // "blank URL removes it" path below and be silently thrown away. Clearing the URL while the
        // saved IP still sits in its field is a removal, as before.
        if (url.isBlank() && serverIp.isNotBlank() && serverIp.trim() != _uiState.value.dohCustomServerIp) {
            return DohSaveResult.MISSING_URL
        }
        if (url.isBlank()) {
            // Removing the URL removes what belongs to it, the certificate opt-out included, so a
            // later URL never inherits it silently.
            update {
                it.copy(
                    dohCustomUrl = "",
                    dohCustomServerIp = "",
                    dohSkipCertificateCheck = false,
                    dohProvider = if (it.dohProvider == DohPresets.CUSTOM_ID) DohPresets.DEFAULT_ID else it.dohProvider,
                )
            }
            return DohSaveResult.SAVED
        }
        val parsedIp = if (serverIp.isBlank()) null else DohPresets.parseServerIp(serverIp)
        if (serverIp.isNotBlank() && parsedIp == null) return DohSaveResult.INVALID_SERVER_IP
        // An http resolver with a public server IP: the IP is what is wrong, so say so (#334).
        if (parsedIp != null && !DohPresets.isUsableServerIp(url, serverIp)) return DohSaveResult.PUBLIC_SERVER_IP_FOR_HTTP
        if (!DohPresets.isValidCustomUrl(url, serverIp)) return DohSaveResult.INVALID_URL
        // Strict mode never asks the device's DNS, which is the only one that knows pihole.lan (#333).
        if (_uiState.value.dnsStrict && DohPresets.needsServerIpInStrict(url, serverIp)) return DohSaveResult.NEEDS_SERVER_IP
        update {
            val changed = it.dohCustomUrl != url.trim() || it.dohCustomServerIp != serverIp.trim()
            it.copy(
                dohProvider = DohPresets.CUSTOM_ID,
                dohCustomUrl = url.trim(),
                dohCustomServerIp = serverIp.trim(),
                // Skipping the check was granted for one server; a different one starts checked.
                dohSkipCertificateCheck = it.dohSkipCertificateCheck && !changed,
            )
        }
        return DohSaveResult.SAVED
    }

    /** Skip the certificate check for the custom DoH server (self-signed, self-hosted). */
    fun setDohSkipCertificateCheck(v: Boolean) { update { it.copy(dohSkipCertificateCheck = v) } }


    /**
     * Opt [id] in or out of the synthetic search rotation (issue #281). Refuses a change
     * that would leave fewer than [MIN_ACTIVE_SEARCH_ENGINES] engines active, so the
     * invariant holds even if a caller bypasses the disabled switch.
     */
    fun setSearchEngineEnabled(id: String, enabled: Boolean) = update { state ->
        val next = if (enabled) state.excludedSearchEngines - id else state.excludedSearchEngines + id
        val remaining = SEARCH_ENGINE_IDS.count { it !in next }
        if (remaining < MIN_ACTIVE_SEARCH_ENGINES) state else state.copy(excludedSearchEngines = next)
    }

    /**
     * Persist the user's app-language choice and trigger the activity recreate that
     * re-resolves resource strings. Pass null to clear the override and follow the
     * system locale. Selecting a non-shipped locale is a no-op.
     */
    fun setLanguage(locale: SupportedLocale?) {
        if (locale != null && locale !in shippedLocales) return
        // LocaleManager.setUserOverride handles both persistence + system per-app-language
        // application (which drives the activity recreate). See LocaleManager docs for
        // the per-API behavior split.
        viewModelScope.launch { localeManager.setUserOverride(locale) }
    }

    /**
     * Clear All Data: stop the engine, delete every locally stored record, forget the paired
     * devices and the device key, and reset the settings ([DataReset]). It runs in an
     * application-scoped job, so closing the screen does not cancel it.
     */
    fun resetToDefaults() {
        dataReset.resetAll()
        _uiState.value = SettingsUiState()
    }

    /**
     * Whether Clear All Data would close and reopen Fauxx to finish: on a WebView without
     * MULTI_PROFILE once WebView has loaded, as its service workers can only be deleted before it
     * loads ([DataReset.WebViewData]).
     */
    fun clearAllRestarts(): Boolean = dataReset.restartNeeded()

    /**
     * Returns scrubbed debug log content suitable for sharing.
     * Flushes pending log lines first, then reads and scrubs all stored logs.
     */
    fun getScrubbedLogs(): String {
        encryptedFileTree.flush()
        val raw = encryptedFileTree.readAllLogs()
        return LogScrubber.scrub(raw)
    }

    private fun update(transform: (SettingsUiState) -> SettingsUiState) {
        val old = _uiState.value
        val new = transform(old)
        _uiState.value = new
        if (changesWhenTheEngineMayRun(old, new)) {
            // Once the value has settled: the hour and battery sliders report every step of a drag,
            // and a step that briefly allowed running would start the engine for nothing.
            recheckJob?.cancel()
            recheckJob = viewModelScope.launch {
                delay(RECHECK_AFTER_MS)
                engineRecheck.startIfResigned()
            }
        }
        viewModelScope.launch {
            profileRepo.updateProfile { current ->
                current.copy(
                    intensity = new.intensity,
                    mobileIntensity = new.mobileIntensity,
                    chargingIntensity = new.chargingIntensity,
                    batteryThresholdBattery = new.batteryThresholdBattery,
                    batteryThresholdCharging = new.batteryThresholdCharging,
                    pauseOnBatterySaver = new.pauseOnBatterySaver,
                    allowedHoursStart = new.allowedHoursStart,
                    allowedHoursEnd = new.allowedHoursEnd,
                    logRetentionDays = new.logRetentionDays,
                    themeMode = new.themeMode,
                    resumeOnBoot = new.resumeOnBoot,
                    loadImages = new.loadImages,
                    loadImagesOnMobile = new.loadImagesOnMobile,
                    mobileDataLimitMb = new.mobileDataLimitMb,
                    pageRendering = new.pageRendering,
                    dnsMode = new.dnsMode,
                    dohProvider = new.dohProvider,
                    dohCustomUrl = new.dohCustomUrl,
                    dohCustomServerIp = new.dohCustomServerIp,
                    dohSkipCertificateCheck = new.dohSkipCertificateCheck,
                    // The pin is learned by the router, not held here. Any change to what it was
                    // learned for clears it: switching the check off and on is how the user
                    // trusts a replaced certificate.
                    dohPinnedKey = if (
                        current.dohCustomUrl != new.dohCustomUrl ||
                        current.dohCustomServerIp != new.dohCustomServerIp ||
                        current.dohSkipCertificateCheck != new.dohSkipCertificateCheck
                    ) "" else current.dohPinnedKey,
                    plainDnsServer = new.plainDnsServer,
                    routeDnsNoise = new.routeDnsNoise,
                    preferredCustomDnsMode = new.preferredCustomDnsMode,
                    dnsStrict = new.dnsStrict,
                    excludedSearchEngines = new.excludedSearchEngines,
                    // Empty string in UI-state collapses to null in profile so the
                    // engine treats "blank field" as "no override" cleanly.
                )
            }
        }
    }

    private fun loadFromProfile(): SettingsUiState {
        val p = profileRepo.getProfile()
        return SettingsUiState(
            intensity = p.intensity,
            mobileIntensity = p.mobileIntensity,
            chargingIntensity = p.chargingIntensity,
            batteryThresholdBattery = p.batteryThresholdBattery,
            batteryThresholdCharging = p.batteryThresholdCharging,
            pauseOnBatterySaver = p.pauseOnBatterySaver,
            allowedHoursStart = p.allowedHoursStart,
            allowedHoursEnd = p.allowedHoursEnd,
            logRetentionDays = p.logRetentionDays,
            themeMode = p.themeMode,
            resumeOnBoot = p.resumeOnBoot,
            loadImages = p.loadImages,
            loadImagesOnMobile = p.loadImagesOnMobile,
            mobileDataLimitMb = p.mobileDataLimitMb,
            pageRendering = p.pageRendering,
            dnsMode = p.dnsMode,
            dohProvider = p.dohProvider,
            dohCustomUrl = p.dohCustomUrl,
            dohCustomServerIp = p.dohCustomServerIp,
            dohSkipCertificateCheck = p.dohSkipCertificateCheck,
            plainDnsServer = p.plainDnsServer,
            routeDnsNoise = p.routeDnsNoise,
            preferredCustomDnsMode = p.preferredCustomDnsMode,
            dnsStrict = p.dnsStrict,
            excludedSearchEngines = p.excludedSearchEngines,
        )
    }
}
