package com.fauxx.data.model

import com.fauxx.ui.theme.ThemeMode

/**
 * Runtime configuration for the Fauxx poison engine. Persisted via Jetpack DataStore.
 *
 * @property enabled Whether the engine is actively running.
 * @property intensity Action rate while on Wi-Fi (or other unmetered transports like ethernet).
 * @property mobileIntensity Action rate while on mobile data, or null to pause on mobile
 *   (the legacy "Wi-Fi only" behavior, and still the default). Issue #62: lets users run
 *   e.g. HIGH on Wi-Fi but LOW on mobile instead of the old all-or-nothing toggle. The
 *   legacy `wifi_only` preference key migrates lazily: true → null, false → mirror
 *   [intensity] (see PoisonProfileRepository.prefsToProfile).
 * @property chargingIntensity Action rate while the device is charging on an unmetered network, or
 *   null (the default) to keep [intensity] (issue #316). A boost only: it applies when it is higher
 *   than [intensity], never on mobile data or metered Wi-Fi (those stay on [mobileIntensity],
 *   charging or not), and never while Battery Saver is on. Quiet hours and every other pause still
 *   win. See `IntensityPolicy`.
 * @property batteryThresholdBattery Pause when battery level drops below this percentage while NOT charging (0-100).
 * @property batteryThresholdCharging Pause when battery level drops below this percentage while charging (0-100).
 * @property pauseOnBatterySaver Pause while Android's Battery Saver is on (issue #313), resuming as
 *   soon as it turns off. Off by default.
 * @property allowedHoursStart Hour of day (0-23) when activity is permitted to start.
 * @property allowedHoursEnd Hour of day (0-23) when activity must stop.
 * @property logRetentionDays Days of action-log history to keep; the retention worker prunes
 *   entries older than this (1-90, default 7). Keeps the on-device log bounded.
 * @property searchPoisonEnabled Whether the SearchPoisonModule is active.
 * @property adPollutionEnabled Whether the AdPollutionModule is active.
 * @property locationSpoofEnabled Whether the LocationSpoofModule is active.
 * @property fingerprintEnabled Whether the FingerprintModule is active.
 * @property cookieSaturationEnabled Whether the CookieSaturationModule is active.
 * @property appSignalEnabled Whether the AppSignalModule is active.
 * @property dnsNoiseEnabled Whether the DnsNoiseModule is active.
 * @property layer1Enabled Whether Layer 1 (self-report targeting) is active.
 * @property layer2Enabled Whether Layer 2 (adversarial scraper) is active.
 * @property layer3Enabled Whether Layer 3 (persona rotation) is active.
 * @property adversarialAllocationEnabled Whether the adversarial allocation stage (E4 #180) is
 *   active. A post-combine optimization step, off by default; only has an effect when Layer 1
 *   and/or Layer 2 are enabled (they supply the protected-interest signal it optimizes against).
 * @property themeMode UI theme preference (system / light / dark).
 * @property resumeOnBoot When true, show a "tap to resume" notification after device
 *   reboot if the engine was enabled pre-reboot. True FGS auto-start is blocked by
 *   Android 14+ for our FGS types.
 * @property loadImages When true, synthetic page loads fetch images like a real browser, so
 *   `<img>` tracking pixels fire and a page view looks normal to the server. Off by default
 *   because they cost data: a page averaged 2.65 MB with images and 1.64 MB without (#432).
 * @property loadImagesOnMobile Whether [loadImages] also applies on mobile data and metered Wi-Fi.
 *   Off by default: images load on unmetered Wi-Fi only (#432).
 * @property mobileDataLimitMb Most mobile data (and metered Wi-Fi) Fauxx may use in a day, in
 *   megabytes of 1,000,000 bytes, or null for no limit (#432). Once it is used up the engine pauses on
 *   those networks until the next day. Checked between actions, so the last one can run a little over.
 * @property pageRendering Which synthetic pages are drawn as if on screen (#322), at a battery
 *   cost; see [PageRendering]. Every page by default.
 * @property dnsMode Resolver for Fauxx's own synthetic traffic (#227). Device-local, never synced.
 * @property dohProvider Preset id from `DohPresets` (default Quad9, matching the desktop
 *   companion), or `DohPresets.CUSTOM_ID` to use [dohCustomUrl].
 * @property dohCustomUrl The user's own https DoH endpoint, e.g. a NextDNS profile URL. That URL
 *   identifies the user, so it is scrubbed from exported logs.
 * @property dohCustomServerIp Optional IP address for [dohCustomUrl]'s server. When set, Fauxx
 *   connects there instead of looking up the URL's hostname (a resolver on the user's network, or
 *   one their DNS blocks); the hostname still names the server for TLS.
 * @property dohSkipCertificateCheck Skip the normal certificate check for [dohCustomUrl]'s server,
 *   for a self-hosted resolver with a self-signed certificate. Its key is trusted on first use
 *   instead ([dohPinnedKey]). Off by default; never applies to presets.
 * @property dohPinnedKey The key trusted on first use while [dohSkipCertificateCheck] is on (SHA-256
 *   of the public key, base64), or empty until the first connection. Written by the custom DNS
 *   router, cleared whenever the URL, server IP or the switch changes.
 * @property plainDnsServer The plain DNS server for [DnsMode.PLAIN], as `ip` or `ip:port`
 *   (IPv6 bracketed when a port is given). By IP only, never by name.
 * @property preferredCustomDnsMode The custom mode (DOH or PLAIN) the user last chose, so switching
 *   custom DNS off and on again restores it instead of silently landing on DoH.
 * @property routeDnsNoise Whether the DNS-noise module's lookups also go to the custom resolver.
 *   Off by default: DNS noise exists to fill the device's resolver logs (the ISP's or the
 *   network's), and on a custom resolver it fills only that resolver's.
 * @property dnsStrict "Never fall back to the device's DNS" (#333). Off by default, which keeps the
 *   owner's fail-open design: while the custom resolver is down, lookups go to the system resolver.
 *   On, they fail instead, pages do not load until it recovers, and DNS noise goes to the custom
 *   resolver too, whatever [routeDnsNoise] says. Only meaningful while [dnsMode] is custom.
 * @property excludedSearchEngines Names of search engines the user has opted OUT of poisoning
 *   (issue #281), e.g. a privacy-respecting engine they would rather not send synthetic traffic
 *   to. Stored as exclusions rather than inclusions so the default is empty and any engine added
 *   to the pool later is on by default without a preference migration. The UI keeps at least
 *   [MIN_ACTIVE_SEARCH_ENGINES] engines active: each persona keeps to a usual engine but sends
 *   some searches elsewhere (#322), and needs another engine while its usual one is held back.
 */
data class PoisonProfile(
    val enabled: Boolean = false,
    val intensity: IntensityLevel = IntensityLevel.MEDIUM,
    val mobileIntensity: IntensityLevel? = null,
    val chargingIntensity: IntensityLevel? = null,
    val batteryThresholdBattery: Int = 20,
    val batteryThresholdCharging: Int = 20,
    val pauseOnBatterySaver: Boolean = false,
    val allowedHoursStart: Int = 7,
    val allowedHoursEnd: Int = 23,
    val logRetentionDays: Int = 7,
    val searchPoisonEnabled: Boolean = true,
    val adPollutionEnabled: Boolean = true,
    val locationSpoofEnabled: Boolean = false,
    val fingerprintEnabled: Boolean = true,
    val cookieSaturationEnabled: Boolean = true,
    val appSignalEnabled: Boolean = false,
    val dnsNoiseEnabled: Boolean = true,
    val layer1Enabled: Boolean = false,
    val layer2Enabled: Boolean = false,
    val layer3Enabled: Boolean = true,
    val adversarialAllocationEnabled: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val resumeOnBoot: Boolean = true,
    val loadImages: Boolean = false,
    val loadImagesOnMobile: Boolean = false,
    val mobileDataLimitMb: Int? = DEFAULT_MOBILE_DATA_LIMIT_MB,
    val pageRendering: PageRendering = PageRendering.ALL_PAGES,
    val dnsMode: DnsMode = DnsMode.SYSTEM,
    val dohProvider: String = "quad9",
    val dohCustomUrl: String = "",
    val dohCustomServerIp: String = "",
    val dohSkipCertificateCheck: Boolean = false,
    val dohPinnedKey: String = "",
    val plainDnsServer: String = "",
    val routeDnsNoise: Boolean = false,
    val preferredCustomDnsMode: DnsMode = DnsMode.DOH,
    val dnsStrict: Boolean = false,
    val excludedSearchEngines: Set<String> = emptySet()
)

/** The daily mobile data limit until the user picks one (#432): at most about 3 GB a month. */
const val DEFAULT_MOBILE_DATA_LIMIT_MB = 100

/** The daily mobile data limits offered in Settings, in megabytes; "No limit" comes after them. */
val MOBILE_DATA_LIMITS_MB = listOf(10, 25, 50, 100, 250, 500)

/**
 * Floor on how many search engines can stay active (issue #281). A persona searches mostly on
 * its usual engine but not only there (#322), and a single engine left active would also leave
 * it nowhere to go while that engine backs off after a bot check (#353).
 */
const val MIN_ACTIVE_SEARCH_ENGINES = 2
