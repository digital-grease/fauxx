package com.fauxx.targeting.layer3

import timber.log.Timber
import com.fauxx.data.model.SyntheticPersona
import com.fauxx.data.querybank.CategoryPool
import com.fauxx.util.Clock
import com.fauxx.util.SystemClockImpl
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Interval between persona expiry checks. */
private const val ROTATION_CHECK_INTERVAL_MS = 30 * 60 * 1000L // 30 minutes

/** Weight for categories aligned with the current persona. */
private const val ALIGNED_WEIGHT = 2.0f

/** Weight for categories misaligned with the current persona. */
private const val MISALIGNED_WEIGHT = 0.3f

/** Neutral weight (layer disabled / no persona): multiplicative identity. */
private const val NEUTRAL_WEIGHT = 1.0f

/**
 * Uniform-baseline component of the persona blend, lowered from 1.0 by E9 (#176).
 * This term is where the uniform flattening of the persona's mix lives, so reducing it means
 * shrinking the (1 - PERSONA_FOLLOW_FRACTION) blend-in here. Layer 0 is not uniform since
 * #322: it is the real-world popularity base
 * ([com.fauxx.targeting.layer0.CategoryPopularityLayer]) that this blend multiplies against.
 */
private const val UNIFORM_BASELINE_WEIGHT = 0.6f

/**
 * Layer 3 of the Demographic Distancing Engine — persona rotation targeting.
 *
 * Generates a new [SyntheticPersona] every 30 to 90 days (drawn uniformly, re-rolled each
 * cycle) and returns category weights from the
 * raw constants (ALIGNED 2.0 / MISALIGNED 0.3) blended at PERSONA_FOLLOW_FRACTION with
 * the uniform baseline; 1.0 (neutral) when the layer is disabled or has no persona.
 *
 * E9 (#176) rebalance: an 85% persona-following / 15% reduced-uniform (0.6) blend, so
 * aligned categories land at 2.0*0.85 + 0.6*0.15 = 1.79 and misaligned at
 * 0.3*0.85 + 0.6*0.15 = 0.345 — a decisively persona-led (peakier) distribution versus
 * the pre-E9 1.7/0.51. With this layer alone a misaligned category keeps ~1.9% of the
 * normalized mass (~19x the [com.fauxx.targeting.WeightNormalizer.MIN_WEIGHT] floor;
 * the floor itself guarantees non-collapse even when L1/L2 shape the stack further).
 *
 * The weights channel participates in E8's staggered persona adoption (see
 * [personaForChannel]): after an automatic rotation it keeps serving the previous
 * persona's blend until its [PersonaChannel.WEIGHTS] lag elapses, so the category
 * distribution does not step in the same instant as the other bound channels. A
 * user-forced [rotateNow] adopts immediately on all channels — an explicit user action
 * should produce visible change, and it is not the automatic rotation change-point.
 */
@Singleton
class PersonaRotationLayer @Inject constructor(
    private val generator: PersonaGenerator,
    private val historyDao: PersonaHistoryDao,
    private val clock: Clock = SystemClockImpl(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson = Gson()
    private val _currentPersona = MutableStateFlow<SyntheticPersona?>(null)
    private val _enabled = MutableStateFlow(false)

    val currentPersona: Flow<SyntheticPersona?> = _currentPersona.asStateFlow()

    /** Persona that was current before the last automatic rotation, while it phases out (see below). */
    private val _previousPersona = MutableStateFlow<SyntheticPersona?>(null)

    /**
     * The persona a given engine channel should BIND to (E8 #174): non-null only while
     * Layer 3 is enabled. The user's Layer 3 toggle is the single persona kill switch —
     * when off, location spoofing, app signals, and rate modulation must all fall back
     * to their unbound behavior, not keep following a stale persona.
     *
     * STAGGERED ADOPTION: if every channel switched personas at the same instant,
     * rotation would be a synchronized multi-channel change-point (region, interest
     * mix, and daily rhythm all stepping together) — a clean segmentation boundary no
     * real human produces. Each channel therefore keeps serving the PREVIOUS persona
     * for a deterministic per-(persona, channel) lag of up to [CHANNEL_MAX_LAG_PERCENT]%
     * of that persona's own lifetime after rotation, so the new identity phases in
     * channel by channel over days to weeks. A process restart keeps the stagger: the
     * previous persona is read back from history with the current one
     * ([ensureActivePersonaInternal]) when history marks the current one as phasing in after an
     * automatic rotation, and a rotation as the process starts phases out the last persona in
     * history if it expired recently. An entry without the mark was adopted at once: Rotate Now,
     * a paired device, or anything stored before the mark existed, since v0.9.3 kept the
     * previous persona in memory only and every restart had already switched all its channels.
     */
    fun personaForChannel(channel: PersonaChannel): SyntheticPersona? {
        if (!_enabled.value) return null
        val current = _currentPersona.value ?: return null
        val previous = _previousPersona.value ?: return current
        val sinceRotation = clock.currentTimeMillis() - current.createdAt
        return if (sinceRotation < adoptionLagMs(current, channel)) previous else current
    }

    /**
     * Deterministic adoption lag for one (persona, channel), in
     * `0 until` [CHANNEL_MAX_LAG_PERCENT]% of that persona's own lifetime.
     *
     * Scaling off the persona's `activeUntil - createdAt` rather than a fixed duration keeps
     * the stagger proportionate however long the persona lives, including for personas
     * restored from history or adopted from a paired device (#234), which arrive carrying the
     * lifetime they were minted with.
     *
     * The lifetime is clamped to [PersonaGenerator.MAX_LIFETIME_MS] before use, and a
     * non-positive one yields no lag. Both guards are about untrusted input rather than
     * tidiness: a persona arriving over LAN sync carries whatever `activeUntil` the peer sent,
     * sync only checks that the field exists, and an unclamped lifetime near `Long.MAX_VALUE`
     * would overflow the percentage multiply. That overflow can wrap POSITIVE, so a bare
     * non-positive check would pass it through as a multi-thousand-day lag, pinning a channel
     * on the previous persona indefinitely.
     */
    @androidx.annotation.VisibleForTesting
    internal fun adoptionLagMs(persona: SyntheticPersona, channel: PersonaChannel): Long {
        val lifetimeMs = (persona.activeUntil - persona.createdAt)
            .coerceAtMost(PersonaGenerator.MAX_LIFETIME_MS)
        val maxLagMs = lifetimeMs * CHANNEL_MAX_LAG_PERCENT / 100
        if (maxLagMs <= 0L) return 0L
        return lagHash(persona.id, channel).mod(maxLagMs)
    }

    /**
     * A hash of the persona and channel. SHA-256, not `String.hashCode`: Java's string hash is a
     * polynomial, so for two channel names of the same length the persona's id cancelled out of
     * the difference between their lags, and QUERY and SITES (or RHYTHM, SEARCH and DEVICE)
     * switched a fixed time apart on every install. A rotation then showed a few change-points
     * with offsets shared by every phone, rather than one per channel.
     */
    private fun lagHash(personaId: String, channel: PersonaChannel): Long {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$personaId|lag|${channel.name}".toByteArray(Charsets.UTF_8))
        return ByteBuffer.wrap(digest, 0, Long.SIZE_BYTES).long
    }

    /**
     * Ids of every persona some channel could still be serving: the current one, plus the
     * previous one while any channel is inside its adoption lag.
     *
     * Exists for per-persona storage (issue #242). A retired persona's cookie jar is deleted when
     * it leaves this set, so returning too few ids would delete a jar out from under a channel
     * that is still phasing the old identity out, which can be a fortnight after rotation at a
     * 90-day lifetime. Returning a stale id is merely one extra jar until the next sweep, so this
     * errs toward keeping.
     */
    fun livePersonaIds(): Set<String> = setOfNotNull(
        _currentPersona.value?.id,
        _previousPersona.value?.id,
    )

    @androidx.annotation.VisibleForTesting
    internal fun setPersonasForTest(current: SyntheticPersona?, previous: SyntheticPersona?) {
        _currentPersona.value = current
        _previousPersona.value = previous
    }

    /**
     * Re-evaluation ticker for [_weights]. Staggered adoption is TIME-based, but a
     * flow only recomputes on emissions — the periodic check loop bumps this so the
     * weights channel adopts a rotated persona once its lag elapses (within one
     * check interval), not only on the next persona/enabled emission.
     */
    private val _weightsTick = MutableStateFlow(0L)

    /**
     * Stable [StateFlow] emitting the current Layer 3 weight map.
     * Recomputes whenever the persona state, the enabled flag, or the ticker changes;
     * the persona itself resolves through [personaForChannel] so the category
     * distribution honors E8's staggered adoption like every other bound channel.
     */
    private val _weights = combine(
        _currentPersona, _previousPersona, _enabled, _weightsTick
    ) { _, _, _, _ ->
        val persona = personaForChannel(PersonaChannel.WEIGHTS)
        if (persona == null) {
            neutralWeights()
        } else {
            try {
                computeWeights(persona)
            } catch (e: Exception) {
                Timber.e(e, "Failed to compute persona weights, using neutral")
                neutralWeights()
            }
        }
    }.stateIn(scope, SharingStarted.Eagerly, neutralWeights())

    init {
        // Single periodic check for persona expiry — replaces per-call scope.launch
        // to avoid spawning unbounded coroutines on every getWeights() call.
        scope.launch {
            while (isActive) {
                delay(ROTATION_CHECK_INTERVAL_MS)
                _weightsTick.value = clock.currentTimeMillis()
                val current = _currentPersona.value
                if (current != null && clock.currentTimeMillis() > current.activeUntil) {
                    rotatePersona()
                }
            }
        }
    }

    /**
     * Forget the personas held in memory (Clear All Data). History is deleted separately; with
     * neither left, the next enable generates a new persona instead of serving the old one.
     */
    fun clear() {
        _currentPersona.value = null
        _previousPersona.value = null
    }

    /** Enable or disable this layer. */
    fun setEnabled(enabled: Boolean) {
        _enabled.value = enabled
        if (!enabled) return

        // Issue #63: `_currentPersona` was in-memory only, so the FGS resume cycle
        // (process restarts on reboot/app-update and after long-pause resigns)
        // caused setEnabled() to fire on a fresh process with `_currentPersona ==
        // null`, generating a brand-new persona every restart. Users perceived
        // "persona rotates daily" instead of monthly.
        // Restore the most-recent still-active persona from history before falling
        // back to generation.
        //
        // Issue #275: this used to run ONLY when `_currentPersona == null`, so an
        // already-loaded but EXPIRED persona was left in place and rotation waited on
        // the in-process [ROTATION_CHECK_INTERVAL_MS] ticker. Any engine restart that
        // kept the process alive (pause/resume, quiet hours, the resume scheduler) was
        // therefore a missed catch-up opportunity, and if the ticker never got to run
        // the persona could stay frozen well past its `activeUntil`. Treating an expired
        // persona the same as a missing one makes every engine start self-healing.
        if (!needsPersonaRefresh()) return
        scope.launch { ensureActivePersonaInternal() }
    }

    /** True when there is no persona loaded, or the loaded one has passed its `activeUntil`. */
    @androidx.annotation.VisibleForTesting
    internal fun needsPersonaRefresh(): Boolean {
        val current = _currentPersona.value ?: return true
        return clock.currentTimeMillis() > current.activeUntil
    }

    /**
     * Restore-or-rotate body (internal + suspend so tests can await it deterministically,
     * mirroring [adoptSyncedPersonaInternal]). Prefers a still-active persona from history so a
     * process restart does not burn a rotation (#63), and only generates when none is available.
     */
    @androidx.annotation.VisibleForTesting
    internal suspend fun ensureActivePersonaInternal() {
        val history = storedPersonas()
        val now = clock.currentTimeMillis()
        // Only the persona stored last can be current. An older one that is still live was
        // replaced before it expired (Rotate Now, a paired device), so it never comes back.
        val newest = history.firstOrNull()
        if (newest != null && newest.persona.activeUntil > now) {
            _previousPersona.value = history.getOrNull(1)?.persona
                ?.takeIf { newest.phasingIn && phasingOut(it, newest.persona, now) }
            _currentPersona.value = newest.persona
            Timber.d(
                "Restored persona ${newest.persona.name} from history (active until ${newest.persona.activeUntil})"
            )
        } else {
            // A fresh process has no persona in memory: the last one stored is the one expiring,
            // unless it expired long ago (Layer 3 off, or the phone off, for weeks).
            val outgoing = newest?.persona?.takeIf { now - it.activeUntil < maxLagMs(it) }
            rotatePersonaInternal(outgoing = outgoing)
        }
    }

    /**
     * The persona stored last, if it has not expired; null when history is empty, unreadable, or
     * its newest persona has expired (an older one still live was replaced, and stays replaced).
     * Suspending because it touches the DAO. Internal for tests.
     */
    internal suspend fun restoreMostRecentActivePersona(): SyntheticPersona? {
        val now = clock.currentTimeMillis()
        return storedPersonas().firstOrNull()?.persona?.takeIf { it.activeUntil > now }
    }

    /** A persona from history, and whether it was phasing in after an automatic rotation. */
    private class StoredPersona(val persona: SyntheticPersona, val phasingIn: Boolean)

    /**
     * The personas in history, most recently stored first: ordered by insert order (id DESC), so
     * a persona adopted from a paired device (#234) comes before the one it replaced, whatever its
     * `createdAt`. For local-only history this equals createdAt order. Entries that do not
     * deserialize are skipped, and an unreadable history is empty.
     */
    private suspend fun storedPersonas(): List<StoredPersona> {
        val cutoff = clock.currentTimeMillis() - HISTORY_RETENTION_MS
        val entries = runCatching { historyDao.getRecentByInsertOrder(cutoff) }.getOrNull() ?: return emptyList()
        return entries.mapNotNull { entry ->
            runCatching {
                val json = JsonParser.parseString(entry.personaJson).asJsonObject
                val phasingIn = json.get(PHASING_IN)?.takeIf { it.isJsonPrimitive }?.asBoolean == true
                StoredPersona(gson.fromJson(json, SyntheticPersona::class.java) ?: return@runCatching null, phasingIn)
            }.getOrNull()
        }
    }

    /**
     * [persona] as history stores it. A persona phasing in after an automatic rotation, with the
     * one it replaced still phasing out, is marked, so a restart keeps the stagger. Without the
     * mark it was adopted on every channel at once (Rotate Now, a paired device), and a restart
     * does not bring back the one it replaced. The mark is positive so that entries stored before
     * it existed count as adopted at once: v0.9.3 kept the previous persona in memory only, so
     * every restart had already moved all its channels, and restoring the previous persona from
     * an old entry would move channels back. The mark is an extra key that every reader of
     * [SyntheticPersona] ignores, so the schema and the entries already stored stay as they are.
     */
    private fun historyJson(persona: SyntheticPersona, phasingIn: Boolean): String =
        if (!phasingIn) {
            gson.toJson(persona)
        } else {
            gson.toJsonTree(persona).asJsonObject.apply { addProperty(PHASING_IN, true) }.toString()
        }

    /**
     * Whether [older], stored just before [current] (which is marked as phasing in), is still
     * phasing out at [now]: some channel is still inside its lag. An automatic rotation only ever
     * replaces an expired persona, so one that was still live when [current] was created was
     * replaced some other way.
     */
    private fun phasingOut(older: SyntheticPersona, current: SyntheticPersona, now: Long): Boolean {
        if (older.id == current.id || older.activeUntil > current.createdAt) return false
        val sinceRotation = now - current.createdAt
        return PersonaChannel.entries.any { sinceRotation < adoptionLagMs(current, it) }
    }

    /** The longest any channel lags behind a rotation to [persona]: [CHANNEL_MAX_LAG_PERCENT]% of its lifetime. */
    private fun maxLagMs(persona: SyntheticPersona): Long =
        (persona.activeUntil - persona.createdAt).coerceIn(0L, PersonaGenerator.MAX_LIFETIME_MS) * CHANNEL_MAX_LAG_PERCENT / 100

    /**
     * Adopt a persona received from a paired device as the active persona (#234), so paired
     * devices converge to one coherent persona instead of the receiver silently keeping its own.
     * Fire-and-forget wrapper over [adoptSyncedPersonaInternal], wired from the sync session (see
     * [com.fauxx.sync.transport.SyncListener]'s `onPersona` hook).
     */
    fun adoptSyncedPersona(persona: SyntheticPersona) {
        scope.launch { adoptSyncedPersonaInternal(persona) }
    }

    /**
     * The adoption body (internal + suspend so tests can await it deterministically, mirroring
     * [restoreMostRecentActivePersona]).
     *
     * A push is an explicit convergence event, not the automatic rotation change-point, so the new
     * identity is adopted on ALL channels at once (previous persona cleared) rather than staggered.
     * An already-expired incoming persona is ignored (adopting a dead identity would immediately
     * rotate it out), and re-delivery of the persona already active is a no-op. The persona is
     * written to history so the adoption survives a process restart: [restoreMostRecentActivePersona]
     * reads history by insert order, so this last-stored active persona is the one restored.
     */
    @androidx.annotation.VisibleForTesting
    internal suspend fun adoptSyncedPersonaInternal(persona: SyntheticPersona) {
        try {
            val now = clock.currentTimeMillis()
            when (syncedPersonaRefusal(persona, now)) {
                SyncedPersonaRefusal.EXPIRED -> {
                    Timber.i("LAN sync: ignoring already-expired synced persona ${persona.id}")
                    return
                }
                SyncedPersonaRefusal.EXPIRES_TOO_LATE -> {
                    Timber.w(
                        "LAN sync: ignoring persona ${persona.id} expiring " +
                            "${(persona.activeUntil - now) / 86_400_000L} days out, beyond the " +
                            "${PersonaGenerator.MAX_LIFETIME_MS / 86_400_000L}-day maximum lifetime " +
                            "(peer clock skew?)"
                    )
                    return
                }
                null -> Unit
            }
            if (_currentPersona.value?.id == persona.id) return // idempotent: already active
            _previousPersona.value = null
            _currentPersona.value = persona
            historyDao.insert(
                PersonaHistoryEntity(
                    personaJson = historyJson(persona, phasingIn = false),
                    createdAt = persona.createdAt
                )
            )
            historyDao.pruneOlderThan(now - HISTORY_RETENTION_MS)
            Timber.i("LAN sync: adopted synced persona ${persona.name} (${persona.id}) as active")
        } catch (e: Exception) {
            Timber.e(e, "Failed to adopt synced persona ${persona.id}")
        }
    }

    /**
     * Force immediate persona rotation (e.g., user clicked "Rotate Now"). Unlike the
     * automatic rotation, the new persona is adopted on ALL channels at once:
     * an explicit user action should produce visible change, and it is not the
     * recurring change-point the staggered adoption exists to blur.
     */
    fun rotateNow() {
        rotatePersona(immediateAdoption = true)
    }

    @androidx.annotation.VisibleForTesting
    internal fun reevaluateWeightsForTest() {
        _weightsTick.value = clock.currentTimeMillis()
    }

    /**
     * Emits the current Layer 3 weight map based on the active persona.
     * Returns the same stable [StateFlow] on every call.
     */
    fun getWeights(): Flow<Map<CategoryPool, Float>> = _weights

    private fun computeWeights(persona: SyntheticPersona): Map<CategoryPool, Float> =
        weightsFor(persona.interests)

    private fun neutralWeights(): Map<CategoryPool, Float> =
        CategoryPool.values().associateWith { NEUTRAL_WEIGHT }

    /**
     * Cancel the layer's coroutine scope. Call during application teardown
     * to prevent leaked coroutines.
     */
    fun destroy() {
        scope.cancel()
    }

    private fun rotatePersona(immediateAdoption: Boolean = false) {
        scope.launch { rotatePersonaInternal(immediateAdoption) }
    }

    /**
     * The rotation body (internal + suspend so tests can await it deterministically, mirroring
     * [adoptSyncedPersonaInternal]). The fire-and-forget [rotatePersona] wrapper is what the
     * expiry ticker and [rotateNow] call.
     */
    @androidx.annotation.VisibleForTesting
    internal suspend fun rotatePersonaInternal(
        immediateAdoption: Boolean = false,
        /** The persona being replaced when none is in memory yet: a rotation as the process starts. */
        outgoing: SyntheticPersona? = null,
    ) {
        try {
            val newPersona = generator.generate()
            // Keep the outgoing persona so channels can phase the new one in
            // (see personaForChannel); a user-forced rotation adopts instantly.
            _previousPersona.value = if (immediateAdoption) null else (_currentPersona.value ?: outgoing)
            _currentPersona.value = newPersona
            val phasingIn = _previousPersona.value != null
            historyDao.insert(
                PersonaHistoryEntity(
                    personaJson = historyJson(newPersona, phasingIn = phasingIn),
                    createdAt = newPersona.createdAt
                )
            )
            // Prune old history beyond 90 days
            val cutoff = clock.currentTimeMillis() - HISTORY_RETENTION_MS
            historyDao.pruneOlderThan(cutoff)
        } catch (e: Exception) {
            Timber.e(e, "Failed to rotate persona, falling back to neutral weights")
        }
    }

    companion object {
        /**
         * How long persona history is kept.
         *
         * Two independent floors, and this window clears both. It must cover
         * [PersonaGenerator.RECENT_PERSONA_WINDOW_MS], because the generator's distinctness
         * check reads history over that window and anything already pruned is invisible to it.
         * It must also comfortably exceed one persona lifetime, because history is what
         * [restoreMostRecentActivePersona] reads after a process restart: pruning an entry
         * whose `activeUntil` is still in the future would drop a live persona and force an
         * early rotation. At the old ~9-day lifetime a flat 90 days cleared both without
         * anyone having to think about it; at a 90-day lifetime it clears neither.
         */
        private val HISTORY_RETENTION_MS = PersonaGenerator.RECENT_PERSONA_WINDOW_MS

        /**
         * Ceiling on a channel's adoption lag, as a percentage of the persona's own lifetime.
         *
         * Deliberately a fraction rather than a fixed duration. This used to be a flat 48h,
         * which was ~22% of the old ~9-day lifetime and smeared rotation across a fifth of the
         * cycle. Against a 30-90 day lifetime that same 48h would be 2-3%, collapsing the
         * stagger back into the synchronized multi-channel change-point it exists to prevent,
         * so lengthening the persona lifetime would have sharpened the very edge it is meant
         * to soften.
         */
        internal const val CHANNEL_MAX_LAG_PERCENT = 20L

        /** The history mark of a persona phasing in after an automatic rotation ([historyJson]). */
        private const val PHASING_IN = "phasingIn"

        /**
         * The E9 persona blend as a pure function (also the unit-test seam for the
         * concentration property): persona-following fraction of the aligned/misaligned
         * weight plus the remaining fraction of the reduced uniform baseline.
         */
        internal fun weightsFor(interests: Set<CategoryPool>): Map<CategoryPool, Float> {
            val follow = SyntheticPersona.PERSONA_FOLLOW_FRACTION
            val aligned = ALIGNED_WEIGHT * follow + UNIFORM_BASELINE_WEIGHT * (1f - follow)
            val misaligned = MISALIGNED_WEIGHT * follow + UNIFORM_BASELINE_WEIGHT * (1f - follow)
            return CategoryPool.values().associateWith { category ->
                if (category in interests) aligned else misaligned
            }
        }
    }
}

/**
 * Engine channels that bind to the active persona (E8 #174). Each adopts a freshly
 * rotated persona after its own deterministic lag — see
 * [PersonaRotationLayer.personaForChannel]. WEIGHTS is the Layer 3 category
 * distribution itself (added by E9 #176: the peakier blend made an unstaggered
 * weights flip the sharpest remaining rotation change-point). DEVICE is the
 * persona's browser/device identity (issue #242): the WebView presents the
 * persona's stable mobile [com.fauxx.data.device.DeviceProfile], staggered so the
 * User-Agent does not flip in the same instant as the other channels at rotation.
 * SEARCH is the persona's search habits (#322): its usual engine and how often it
 * refines or clicks, so the usual engine changes on its own schedule too. SITES is the
 * persona's favourite sites (#322), which change on their own schedule as well.
 */
enum class PersonaChannel { LOCATION, APP_SIGNAL, RHYTHM, WEIGHTS, QUERY, DEVICE, SEARCH, SITES }

/** Why a persona received from a paired device is not adopted; see [syncedPersonaRefusal]. */
enum class SyncedPersonaRefusal { EXPIRED, EXPIRES_TOO_LATE }

/**
 * Whether a persona received from a paired device at [now] is refused, and why; null if it may be
 * adopted. Shared by the adoption and by the Sync screen's notice, which says so when a received
 * persona was not used.
 *
 * - [SyncedPersonaRefusal.EXPIRED]: adopting a dead identity would rotate it out at once.
 * - [SyncedPersonaRefusal.EXPIRES_TOO_LATE]: `activeUntil` is bounded from above as well, against
 *   the local clock. SyncMessage validates only that the field is present, and the realistic
 *   trigger is not a hostile peer but a paired device whose clock is months fast: it mints a
 *   perfectly legitimate 30-90 day persona, so clamping the lifetime would never engage, yet the
 *   receiver sees an activeUntil far in its own future. Every rotation decision reads activeUntil
 *   raw (the expiry ticker, needsPersonaRefresh, and the restore election), so adopting it would
 *   stop Layer 3 rotating for the life of the process.
 */
fun syncedPersonaRefusal(persona: SyntheticPersona, now: Long): SyncedPersonaRefusal? = when {
    now > persona.activeUntil -> SyncedPersonaRefusal.EXPIRED
    persona.activeUntil > now + PersonaGenerator.MAX_LIFETIME_MS -> SyncedPersonaRefusal.EXPIRES_TOO_LATE
    else -> null
}
