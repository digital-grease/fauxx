package com.fauxx.engine

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.fauxx.data.model.IntensityLevel
import com.fauxx.data.model.PoisonProfile
import com.fauxx.di.PreferenceKeys
import com.fauxx.ui.theme.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Unit test for [PoisonProfileRepository] (declared inside `PoisonEngine.kt`) — proves the
 * DataStore mapper round-trips every field of [PoisonProfile] and handles the
 * null/blank-collapse contract.
 *
 * Read-back strategy: this test never asserts via [PoisonProfileRepository.getProfile]. That
 * accessor is fed by a background `Dispatchers.IO` `collect` seeded in the repository's `init`
 * block, so it returns the safe default until an emission lands and is therefore racy under a
 * synchronous test. Instead each case reads back through [PoisonProfileRepository.updateProfile],
 * whose `transform` runs `prefsToProfile(prefs)` synchronously inside the DataStore `edit`
 * transaction — a deterministic, blocking deserialize of exactly what was persisted. The
 * transform captures the read value and returns it unchanged, so the write is a no-op.
 *
 * Isolation: a fresh on-disk preferences file (unique per test via `System.nanoTime()`) backs a
 * brand-new [DataStore] for every case, driven by an [UnconfinedTestDispatcher] so the edit
 * transaction completes inline under [runBlocking]. [tearDown] cancels the repository's
 * background collector via [PoisonProfileRepository.close].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PoisonProfileRepositoryTest {

    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var repo: PoisonProfileRepository

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(UnconfinedTestDispatcher() + Job())
        ) {
            File(context.cacheDir, "rt_" + System.nanoTime() + ".preferences_pb")
        }
        repo = PoisonProfileRepository(dataStore)
    }

    @After
    fun tearDown() {
        repo.close()
    }

    /**
     * Deterministically reads back whatever is currently persisted by running a no-op
     * [PoisonProfileRepository.updateProfile] transform that captures the synchronously
     * deserialized profile and returns it unchanged.
     */
    private fun readBack(): PoisonProfile = runBlocking {
        var captured: PoisonProfile? = null
        repo.updateProfile { read ->
            captured = read
            read
        }
        captured!!
    }

    @Test
    fun `round-trips a fully non-default profile through DataStore`() {
        // Every field flipped off its PoisonProfile() default; a single data-class equality
        // check then proves the entire profileToPrefs / prefsToProfile mapping at once.
        val input = PoisonProfile(
            enabled = true,                                  // default false
            intensity = IntensityLevel.HIGH,                 // default MEDIUM
            mobileIntensity = IntensityLevel.LOW,            // default null (paused on mobile)
            chargingIntensity = IntensityLevel.EXTREME,      // default null (no charging boost)
            batteryThresholdBattery = 73,                    // default 20
            batteryThresholdCharging = 60,                   // default 20
            allowedHoursStart = 3,                           // default 7
            allowedHoursEnd = 19,                            // default 23
            searchPoisonEnabled = false,                     // default true
            adPollutionEnabled = false,                      // default true
            locationSpoofEnabled = true,                     // default false
            fingerprintEnabled = false,                      // default true
            cookieSaturationEnabled = false,                 // default true
            appSignalEnabled = true,                         // default false
            dnsNoiseEnabled = false,                         // default true
            layer1Enabled = true,                            // default false
            layer2Enabled = true,                            // default false
            layer3Enabled = false,                           // default true
            themeMode = ThemeMode.DARK,                      // default SYSTEM
            resumeOnBoot = false,                            // default true
            loadImages = true,                               // default false
            loadImagesOnMobile = true,                       // default false
            mobileDataLimitMb = 250,                         // default 100
            pageRendering = com.fauxx.data.model.PageRendering.SEARCH_ONLY, // default ALL_PAGES
            pauseOnBatterySaver = true,                      // default false
            dnsMode = com.fauxx.data.model.DnsMode.DOH,      // default SYSTEM
            dohProvider = "mullvad",                         // default quad9
            dohCustomUrl = "https://dns.example/dns-query",  // default empty
            dohCustomServerIp = "192.168.6.7",               // default empty
            dohSkipCertificateCheck = true,                  // default false
            dohPinnedKey = "q83vEjRWeJA=",                   // default empty
            plainDnsServer = "9.9.9.9:5353",                 // default empty
            routeDnsNoise = true,                            // default false
            preferredCustomDnsMode = com.fauxx.data.model.DnsMode.PLAIN, // default DOH
            dnsStrict = true,                                // default false
        )

        runBlocking { repo.saveProfile(input) }

        assertEquals(input, readBack())
    }

    @Test
    fun `no mobile data limit survives the round trip, and is not the unset default`() {
        // An update finds no stored limit and gets the default one (#432); a user who chose "No
        // limit" must keep it.
        assertEquals(com.fauxx.data.model.DEFAULT_MOBILE_DATA_LIMIT_MB, readBack().mobileDataLimitMb)
        runBlocking { repo.saveProfile(PoisonProfile(mobileDataLimitMb = null)) }
        assertNull(readBack().mobileDataLimitMb)
    }

    @Test
    fun `first-run empty store yields PoisonProfile defaults`() {
        // Nothing is saved; the untouched store has no keys, so every prefsToProfile elvis
        // fallback fires and the read must equal the data-class defaults.
        assertEquals(PoisonProfile(), readBack())
    }

    @Test
    fun `round-trips the default profile explicitly`() {
        val input = PoisonProfile()

        runBlocking { repo.saveProfile(input) }

        assertEquals(input, readBack())
    }



    @Test
    fun `a legacy custom_user_agent value is cleared on the next save`() {
        // #201 retired the custom UA. A profile written by an older build still carries the key,
        // and leaving it in DataStore would keep dead state around indefinitely, so the next
        // write must drop it.
        runBlocking {
            dataStore.edit { it[PreferenceKeys.CUSTOM_USER_AGENT] = "Mozilla/5.0 (legacy-override)" }
        }
        assertEquals(
            "precondition: the legacy key is present",
            "Mozilla/5.0 (legacy-override)",
            runBlocking { dataStore.data.first()[PreferenceKeys.CUSTOM_USER_AGENT] }
        )

        runBlocking { repo.saveProfile(PoisonProfile()) }

        assertNull(
            "the retired key must not survive a save",
            runBlocking { dataStore.data.first()[PreferenceKeys.CUSTOM_USER_AGENT] }
        )
    }

    @Test
    fun `all IntensityLevel values survive the string round-trip`() {
        for (level in IntensityLevel.values()) {
            runBlocking { repo.saveProfile(PoisonProfile(intensity = level)) }

            assertEquals(
                "intensity $level must survive the enum-name round-trip",
                level,
                readBack().intensity,
            )
        }
    }

    @Test
    fun `all ThemeMode values survive the string round-trip`() {
        for (mode in ThemeMode.values()) {
            runBlocking { repo.saveProfile(PoisonProfile(themeMode = mode)) }

            assertEquals(
                "themeMode $mode must survive the enum-name round-trip",
                mode,
                readBack().themeMode,
            )
        }
    }

    @Test
    fun `all IntensityLevel values survive the mobileIntensity round-trip`() {
        for (level in IntensityLevel.values()) {
            runBlocking { repo.saveProfile(PoisonProfile(mobileIntensity = level)) }

            assertEquals(
                "mobileIntensity $level must survive the enum-name round-trip",
                level,
                readBack().mobileIntensity,
            )
        }
    }

    @Test
    fun `all IntensityLevel values survive the chargingIntensity round-trip`() {
        for (level in IntensityLevel.values()) {
            runBlocking { repo.saveProfile(PoisonProfile(chargingIntensity = level)) }

            assertEquals(
                "chargingIntensity $level must survive the enum-name round-trip",
                level,
                readBack().chargingIntensity,
            )
        }
    }

    // --- mobile_intensity persistence + lazy wifi_only migration (issue #62) ---

    /** Writes raw preference keys, simulating a store written by an older app version. */
    private fun seedRawPrefs(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) =
        runBlocking { dataStore.edit { block(it) } }

    @Test
    fun `null mobileIntensity persists as the OFF sentinel plus derived legacy wifi_only`() {
        runBlocking { repo.saveProfile(PoisonProfile(mobileIntensity = null)) }

        val prefs = runBlocking { dataStore.data.first() }
        assertEquals("OFF", prefs[PreferenceKeys.MOBILE_INTENSITY])
        assertEquals(
            "wifi_only must be derived true for downgrade safety",
            true,
            prefs[PreferenceKeys.WIFI_ONLY],
        )
        assertNull(readBack().mobileIntensity)
    }

    @Test
    fun `non-null mobileIntensity derives legacy wifi_only false`() {
        runBlocking { repo.saveProfile(PoisonProfile(mobileIntensity = IntensityLevel.HIGH)) }

        val prefs = runBlocking { dataStore.data.first() }
        assertEquals("HIGH", prefs[PreferenceKeys.MOBILE_INTENSITY])
        assertEquals(false, prefs[PreferenceKeys.WIFI_ONLY])
    }

    @Test
    fun `legacy wifi_only true migrates to paused-on-mobile`() {
        seedRawPrefs { it[PreferenceKeys.WIFI_ONLY] = true }

        assertNull(readBack().mobileIntensity)
    }

    @Test
    fun `legacy wifi_only false migrates to mirroring the wifi intensity`() {
        // Pre-0.3.2, wifiOnly=false meant "run the single intensity on any network".
        seedRawPrefs {
            it[PreferenceKeys.WIFI_ONLY] = false
            it[PreferenceKeys.INTENSITY] = IntensityLevel.HIGH.name
        }

        assertEquals(IntensityLevel.HIGH, readBack().mobileIntensity)
    }

    @Test
    fun `explicit OFF sentinel wins over legacy wifi_only false`() {
        seedRawPrefs {
            it[PreferenceKeys.MOBILE_INTENSITY] = "OFF"
            it[PreferenceKeys.WIFI_ONLY] = false
        }

        assertNull(readBack().mobileIntensity)
    }

    @Test
    fun `explicit mobile tier wins over legacy wifi_only true`() {
        seedRawPrefs {
            it[PreferenceKeys.MOBILE_INTENSITY] = IntensityLevel.LOW.name
            it[PreferenceKeys.WIFI_ONLY] = true
        }

        assertEquals(IntensityLevel.LOW, readBack().mobileIntensity)
    }

    @Test
    fun `corrupt mobile_intensity value fails safe to paused-on-mobile`() {
        seedRawPrefs { it[PreferenceKeys.MOBILE_INTENSITY] = "TURBO" }

        assertNull(
            "an unknown stored tier must never burn mobile data",
            readBack().mobileIntensity,
        )
    }

    // --- charging_intensity persistence (issue #316) ---

    @Test
    fun `null chargingIntensity persists as the OFF sentinel`() {
        runBlocking { repo.saveProfile(PoisonProfile(chargingIntensity = null)) }

        val prefs = runBlocking { dataStore.data.first() }
        assertEquals("OFF", prefs[PreferenceKeys.CHARGING_INTENSITY])
        assertNull(readBack().chargingIntensity)
    }

    @Test
    fun `a profile from before the charging boost reads as no boost and keeps its other tiers`() {
        // A store written by an older version has no charging_intensity key at all.
        seedRawPrefs {
            it[PreferenceKeys.INTENSITY] = IntensityLevel.LOW.name
            it[PreferenceKeys.MOBILE_INTENSITY] = IntensityLevel.LOW.name
        }

        val read = readBack()
        assertNull("no stored boost must mean no boost", read.chargingIntensity)
        assertEquals(IntensityLevel.LOW, read.intensity)
        assertEquals(IntensityLevel.LOW, read.mobileIntensity)
    }

    @Test
    fun `corrupt charging_intensity value fails safe to no boost`() {
        seedRawPrefs { it[PreferenceKeys.CHARGING_INTENSITY] = "TURBO" }

        assertNull(readBack().chargingIntensity)
    }

    @Test
    fun `corrupt intensity value falls back to MEDIUM instead of crashing the read`() {
        seedRawPrefs { it[PreferenceKeys.INTENSITY] = "LUDICROUS" }

        assertEquals(IntensityLevel.MEDIUM, readBack().intensity)
    }

    @Test
    fun `updateProfile applies a transform atomically without clobbering unrelated fields`() {
        val seeded = PoisonProfile(
            intensity = IntensityLevel.HIGH,
            batteryThresholdBattery = 42,
            batteryThresholdCharging = 69,
            mobileIntensity = IntensityLevel.MEDIUM,
        )
        runBlocking { repo.saveProfile(seeded) }

        // Transform only the `enabled` flag; everything else the transform leaves untouched
        // must remain exactly as seeded.
        runBlocking { repo.updateProfile { it.copy(enabled = true) } }

        val result = readBack()
        assertEquals(seeded.copy(enabled = true), result)
    }

    // --- pre-#216 battery-threshold migration -------------------------------------------------
    //
    // #216 replaced the single `battery_threshold` slider (plus an "ignore it while charging"
    // toggle) with two independent thresholds. Without a migration, everyone who had customised
    // the old slider would silently be reset to the 20% default on update, and anyone relying on
    // ignore-while-charging would start pausing while plugged in. These lock the carry-over.

    /** Writes raw legacy keys, i.e. exactly what a pre-#216 install has on disk. */
    private fun seedLegacy(threshold: Int? = null, ignoreWhileCharging: Boolean? = null) =
        runBlocking {
            dataStore.edit { prefs ->
                threshold?.let { prefs[PreferenceKeys.BATTERY_THRESHOLD] = it }
                ignoreWhileCharging?.let {
                    prefs[PreferenceKeys.IGNORE_BATTERY_THRESHOLD_WHILE_CHARGING] = it
                }
            }
        }

    @Test
    fun `a legacy threshold carries over to both new thresholds`() {
        seedLegacy(threshold = 35)

        val result = readBack()

        assertEquals("on-battery must keep the old slider value", 35, result.batteryThresholdBattery)
        assertEquals("charging must keep it too, matching old single-slider behavior", 35, result.batteryThresholdCharging)
    }

    @Test
    fun `legacy ignore-while-charging becomes a charging threshold of zero`() {
        // "Ignore the threshold while charging" means never pause for battery while plugged in,
        // which is exactly a charging threshold of 0.
        seedLegacy(threshold = 35, ignoreWhileCharging = true)

        val result = readBack()

        assertEquals(35, result.batteryThresholdBattery)
        assertEquals("ignore-while-charging must map to 0, not the old threshold", 0, result.batteryThresholdCharging)
    }

    @Test
    fun `an explicit ignore-while-charging of false keeps the legacy threshold on both sides`() {
        seedLegacy(threshold = 45, ignoreWhileCharging = false)

        val result = readBack()

        assertEquals(45, result.batteryThresholdBattery)
        assertEquals(45, result.batteryThresholdCharging)
    }

    @Test
    fun `new thresholds win over legacy keys when both are present`() {
        // A profile already migrated (or explicitly re-set by the user) must not be dragged back
        // to the legacy value on every read.
        seedLegacy(threshold = 35, ignoreWhileCharging = true)
        runBlocking {
            dataStore.edit { prefs ->
                prefs[PreferenceKeys.BATTERY_THRESHOLD_BATTERY] = 15
                prefs[PreferenceKeys.BATTERY_THRESHOLD_CHARGING] = 80
            }
        }

        val result = readBack()

        assertEquals(15, result.batteryThresholdBattery)
        assertEquals(80, result.batteryThresholdCharging)
    }

    @Test
    fun `a fresh install with no battery keys at all gets the defaults`() {
        val result = readBack()

        assertEquals(20, result.batteryThresholdBattery)
        assertEquals(20, result.batteryThresholdCharging)
    }
}
