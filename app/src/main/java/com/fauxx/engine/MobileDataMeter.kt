package com.fauxx.engine

import android.net.TrafficStats
import android.os.Process
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.fauxx.di.PreferenceKeys
import com.fauxx.network.dns.LoopbackTraffic
import com.fauxx.util.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** What the two byte counters read at one moment. */
data class ByteReading(
    /** Bytes Android has counted for this app since the phone started, sent and received together. */
    val counted: Long,
    /** Bytes custom DNS has relayed since the process started ([LoopbackTraffic]). */
    val relayed: Long,
) {
    /**
     * Bytes that crossed the network since [earlier].
     *
     * Android also counts what an app sends itself over loopback, as sent and as received, so bytes
     * relayed for custom DNS appear three times (20 MB over loopback added 20 MB to each count on
     * Android 14 and 16). The two extra times come off. Relayed bytes did cross the network once,
     * though, so the answer is never below them, which keeps it right on a phone that leaves
     * loopback out of its count.
     */
    fun networkBytesSince(earlier: ByteReading): Long {
        val relayedSince = relayed - earlier.relayed
        return maxOf(counted - earlier.counted - 2 * relayedSince, relayedSince, 0L)
    }
}

/** Reads the byte counters. */
fun interface AppByteCounter {
    /** Null on a phone that does not count per app. */
    fun read(): ByteReading?

    companion object {
        val SYSTEM = AppByteCounter {
            val uid = Process.myUid()
            val received = TrafficStats.getUidRxBytes(uid)
            val sent = TrafficStats.getUidTxBytes(uid)
            if (received == UNSUPPORTED || sent == UNSUPPORTED) null
            else ByteReading(counted = received + sent, relayed = LoopbackTraffic.relayedBytes)
        }

        private const val UNSUPPORTED = TrafficStats.UNSUPPORTED.toLong()
    }
}

/**
 * Counts the mobile data Fauxx uses each day (#432), for the daily limit
 * ([com.fauxx.data.model.PoisonProfile.mobileDataLimitMb]) and the dashboard.
 *
 * "Mobile data" is every network the mobile level governs: mobile data, metered Wi-Fi, and anything
 * the engine cannot tell is unmetered (see [NetworkTransport]).
 */
interface MobileDataMeter {
    /** Whether this phone counts data per app. Without that there is nothing to hold a limit to. */
    val supported: Boolean

    /** Whether Fauxx's traffic counts as mobile data right now. True until a network is known. */
    val onMobileData: Boolean

    /** Today's mobile data as last stored, in bytes. Works while the engine is stopped. */
    val usedToday: Flow<Long>

    /** The network changed. What was used up to now is charged to the network before it. */
    fun networkChanged(onMobileData: Boolean)

    /** Start counting for an engine run, from what earlier runs stored for today. */
    suspend fun startRun()

    /** Today's mobile data up to this moment, in bytes. */
    fun usedTodayBytes(): Long

    /**
     * Whether the day's [limitMb] is used up and the network in use counts toward it. Null is no
     * limit. Takes a reading either way, which is what keeps [usedToday] current.
     */
    fun isUsedUp(limitMb: Int?): Boolean {
        if (!onMobileData) return false
        val used = usedTodayBytes()
        return limitMb != null && used >= limitMb * BYTES_PER_MB
    }

    /** Stop counting and store the total. */
    fun endRun()

    /** Forget the stored count (Clear All Data). */
    suspend fun clear()

    companion object {
        /** A megabyte as Android and mobile plans count it. */
        const val BYTES_PER_MB = 1_000_000L

        /** Counts nothing. For tests that do not stand up a meter. */
        val NONE: MobileDataMeter = object : MobileDataMeter {
            override val supported = true
            override val onMobileData = false
            override val usedToday: Flow<Long> = kotlinx.coroutines.flow.flowOf(0L)
            override fun networkChanged(onMobileData: Boolean) = Unit
            override suspend fun startRun() = Unit
            override fun usedTodayBytes(): Long = 0L
            override fun endRun() = Unit
            override suspend fun clear() = Unit
        }
    }
}

/**
 * [MobileDataMeter] over [AppByteCounter], whose totals say nothing about which network was used. So
 * the count runs in stretches on one network: a stretch on mobile data adds what was used since it
 * began, measured from its start each time, so a count that arrives late is not charged twice.
 *
 * The count is kept per calendar day where the phone is, and stored every [STORE_EVERY_BYTES], so a
 * killed process or a restart loses next to nothing and cannot hand out a fresh allowance.
 */
@Singleton
class StoredMobileDataMeter internal constructor(
    private val counter: AppByteCounter,
    private val dataStore: DataStore<Preferences>,
    private val clock: Clock,
    private val writes: CoroutineScope,
) : MobileDataMeter {

    @Inject
    constructor(dataStore: DataStore<Preferences>, clock: Clock) : this(
        AppByteCounter.SYSTEM, dataStore, clock,
        // One at a time, so an older count never lands after a newer one.
        CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1)),
    )

    private val lock = Any()

    /** The counters when the current stretch began; null while no run is counting. */
    private var stretchStart: ByteReading? = null

    /** Today's bytes before the current stretch. */
    private var usedBefore = 0L
    private var day = today()
    private var used = 0L
    private var stored = 0L

    @Volatile
    override var onMobileData: Boolean = true
        private set

    override val supported: Boolean by lazy { counter.read() != null }

    override val usedToday: Flow<Long> = dataStore.data.map(::storedToday).distinctUntilChanged()

    override fun networkChanged(onMobileData: Boolean) {
        // Called for every change of signal strength too; only a change of kind needs a reading.
        if (this.onMobileData == onMobileData) return
        synchronized(lock) {
            val now = counter.read()
            charge(now)
            if (stretchStart != null) beginStretch(now)
            this.onMobileData = onMobileData
        }
    }

    override suspend fun startRun() {
        val before = try {
            storedToday(dataStore.data.first())
        } catch (e: java.io.IOException) {
            Timber.w(e, "Could not read today's mobile data; counting on from what is in memory")
            0L
        }
        synchronized(lock) {
            stretchStart = null
            charge(null) // only for a new date
            used = maxOf(used, before)
            stored = before
            // From here on: nothing Fauxx did between runs is the engine's.
            beginStretch(counter.read())
        }
    }

    override fun usedTodayBytes(): Long = synchronized(lock) {
        charge(counter.read())
        used
    }

    override fun endRun() {
        synchronized(lock) {
            if (stretchStart == null) return
            charge(counter.read())
            stretchStart = null
            if (used != stored) store()
            if (used > 0) Timber.i("Mobile data used today: ${used / MobileDataMeter.BYTES_PER_MB} MB")
        }
    }

    override suspend fun clear() {
        synchronized(lock) {
            used = 0
            usedBefore = 0
            stored = 0
        }
        // Behind any store still queued, so a late one cannot bring the old count back.
        writes.launch {
            dataStore.edit {
                it.remove(PreferenceKeys.MOBILE_DATA_DAY)
                it.remove(PreferenceKeys.MOBILE_DATA_USED)
            }
        }.join()
    }

    /** Bring [used] up to [now], or start a new count when the date has changed. Caller holds [lock]. */
    private fun charge(now: ByteReading?) {
        val date = today()
        if (date != day) {
            day = date
            used = 0
            if (stretchStart != null) beginStretch(now)
            store()
            return
        }
        val start = stretchStart ?: return
        if (now == null || !onMobileData) return
        used = maxOf(used, usedBefore + now.networkBytesSince(start))
        if (used - stored >= STORE_EVERY_BYTES) store()
    }

    /** Caller holds [lock]. */
    private fun beginStretch(now: ByteReading?) {
        stretchStart = now
        usedBefore = used
    }

    /** Caller holds [lock]. */
    private fun store() {
        val (onDay, bytes) = day to used
        stored = bytes
        writes.launch {
            runCatching {
                dataStore.edit {
                    it[PreferenceKeys.MOBILE_DATA_DAY] = onDay
                    it[PreferenceKeys.MOBILE_DATA_USED] = bytes
                }
            }.onFailure { Timber.w(it, "Could not store today's mobile data") }
        }
    }

    private fun storedToday(prefs: Preferences): Long =
        if (prefs[PreferenceKeys.MOBILE_DATA_DAY] == today()) prefs[PreferenceKeys.MOBILE_DATA_USED] ?: 0L else 0L

    /** The date where the phone is, as a day number: unlike a midnight, a time zone does not move it. */
    private fun today(): Long =
        Instant.ofEpochMilli(clock.currentTimeMillis()).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

    private companion object {
        const val STORE_EVERY_BYTES = 100_000L
    }
}

/**
 * Roughly how much mobile data a level uses (#432), for the settings and the "use mobile data" button.
 *
 * Measured on 2027-01-01 with every module on: 2.4 to 3.1 MB for each logged action with images, and
 * 1.64 MB a page without them against 2.65 MB with. Trackers and video ads were blocked on that
 * network, so an ordinary phone can use more.
 */
object MobileDataEstimate {
    private const val PER_ACTION_WITH_IMAGES = 3_000_000L
    private const val PER_ACTION_WITHOUT_IMAGES = 2_000_000L

    fun bytesPerHour(level: com.fauxx.data.model.IntensityLevel, images: Boolean): Long =
        level.actionsPerHour * if (images) PER_ACTION_WITH_IMAGES else PER_ACTION_WITHOUT_IMAGES
}
