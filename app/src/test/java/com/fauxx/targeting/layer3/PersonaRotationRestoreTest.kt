package com.fauxx.targeting.layer3

import com.fauxx.data.model.SyntheticPersona
import com.fauxx.data.querybank.CategoryPool
import com.google.gson.Gson
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Locks the persona-restore contract for issue #63: when the FGS resume cycle
 * kills our process, `_currentPersona` was lost and setEnabled(true) generated
 * a fresh persona on every restart — making the user-visible persona rotate
 * roughly daily instead of weekly.
 *
 * [PersonaRotationLayer.restoreMostRecentActivePersona] resolves this by walking
 * the history DAO for the most-recent persona whose `activeUntil` window has not
 * yet expired.
 */
class PersonaRotationRestoreTest {

    private val gson = Gson()
    private val generator: PersonaGenerator = mockk(relaxed = true)

    private fun persona(name: String, activeUntilOffsetMs: Long): SyntheticPersona {
        val now = System.currentTimeMillis()
        return SyntheticPersona(
            id = name,
            name = name,
            ageRange = "35-44",
            profession = "Engineer",
            region = "US_MIDWEST",
            interests = setOf(CategoryPool.TECHNOLOGY),
            createdAt = now,
            activeUntil = now + activeUntilOffsetMs
        )
    }

    private fun layerWithHistory(entries: List<PersonaHistoryEntity>): PersonaRotationLayer {
        // Restore reads history by insert order (id DESC) so a synced-adopted persona survives a
        // restart (#234); these tests supply already-ordered lists with id == createdAt, so the
        // pick is unchanged from the createdAt-DESC contract this test originally locked (#63).
        val dao: PersonaHistoryDao = mockk(relaxed = true) {
            coEvery { getRecentByInsertOrder(any()) } returns entries
        }
        return PersonaRotationLayer(generator, dao)
    }

    private fun entry(persona: SyntheticPersona, id: Long = persona.createdAt): PersonaHistoryEntity =
        PersonaHistoryEntity(
            id = id,
            personaJson = gson.toJson(persona),
            createdAt = persona.createdAt
        )

    @Test
    fun `restore returns most-recent still-active persona`() = runTest {
        val oneDayMs = 24L * 60 * 60 * 1000
        val active = persona("Active Alex", activeUntilOffsetMs = 3 * oneDayMs)
        val layer = layerWithHistory(listOf(entry(active)))

        val restored = layer.restoreMostRecentActivePersona()
        assertEquals(active.name, restored?.name)
    }

    @Test
    fun `restore returns null when history is empty`() = runTest {
        val layer = layerWithHistory(emptyList())
        assertNull(layer.restoreMostRecentActivePersona())
    }

    @Test
    fun `restore returns null when every entry has expired activeUntil`() = runTest {
        // Past-active personas: activeUntil already elapsed. None should restore;
        // the layer must fall through to generating a new persona.
        val past = persona("Past Pat", activeUntilOffsetMs = -1)
        val layer = layerWithHistory(listOf(entry(past)))
        assertNull(layer.restoreMostRecentActivePersona())
    }

    @Test
    fun `restore picks the most-recent eligible persona when multiple are active`() = runTest {
        // DAO sorts DESC by createdAt — first eligible entry wins. This guards against
        // a future refactor that reorders or filters before the iteration.
        val oneDayMs = 24L * 60 * 60 * 1000
        val olderActive = persona("Older Olivia", activeUntilOffsetMs = 1 * oneDayMs)
            .copy(createdAt = System.currentTimeMillis() - 5 * oneDayMs)
        val newerActive = persona("Newer Nina", activeUntilOffsetMs = 6 * oneDayMs)

        // Insert in DESC order so the DAO emits newerActive first.
        val layer = layerWithHistory(listOf(entry(newerActive), entry(olderActive)))

        assertEquals("Newer Nina", layer.restoreMostRecentActivePersona()?.name)
    }

    @Test
    fun `restore skips entries whose JSON cannot deserialize`() = runTest {
        val active = persona("Active Alex", activeUntilOffsetMs = 7L * 24 * 60 * 60 * 1000)
        val garbage = PersonaHistoryEntity(id = 99, personaJson = "{ not valid json", createdAt = active.createdAt + 1)

        // DAO orders DESC by createdAt; garbage is newer so it appears first. The
        // restore must skip it and fall through to the valid entry.
        val layer = layerWithHistory(listOf(garbage, entry(active)))

        assertEquals(active.name, layer.restoreMostRecentActivePersona()?.name)
    }

    // --- #322 review: the stagger survives a restart ---

    private val dayMs = 24L * 60 * 60 * 1000

    /** A layer restarted on [entries] (most recently stored first), enabled. */
    private suspend fun restarted(entries: List<PersonaHistoryEntity>, next: SyntheticPersona? = null): PersonaRotationLayer {
        if (next != null) coEvery { generator.generate(any()) } returns next
        return layerWithHistory(entries).apply {
            ensureActivePersonaInternal()
            setEnabled(true)
        }
    }

    /** [persona] as an automatic rotation stores it: marked as phasing in. */
    private fun phasingIn(persona: SyntheticPersona, id: Long = persona.createdAt): PersonaHistoryEntity =
        PersonaHistoryEntity(
            id = id,
            personaJson = gson.toJsonTree(persona).asJsonObject.apply { addProperty("phasingIn", true) }.toString(),
            createdAt = persona.createdAt,
        )

    @Test
    fun `a restart keeps phasing out the persona an automatic rotation replaced`() = runTest {
        val now = System.currentTimeMillis()
        val old = persona("Old Olga", 0).copy(createdAt = now - 41 * dayMs, activeUntil = now - dayMs - 60_000)
        val current = persona("New Nora", 0).copy(createdAt = now - dayMs, activeUntil = now + 59 * dayMs)
        val layer = restarted(listOf(phasingIn(current), entry(old)))
        assertEquals(setOf("New Nora", "Old Olga"), layer.livePersonaIds())
        val lagged = PersonaChannel.entries.filter { layer.adoptionLagMs(current, it) > dayMs + 60_000 }
        val adopted = PersonaChannel.entries.filter { layer.adoptionLagMs(current, it) < dayMs - 60_000 }
        assertTrue("some channel is still inside its lag a day after rotation", lagged.isNotEmpty())
        for (channel in lagged) assertEquals(channel.name, "Old Olga", layer.personaForChannel(channel)?.name)
        for (channel in adopted) assertEquals(channel.name, "New Nora", layer.personaForChannel(channel)?.name)
    }

    @Test
    fun `a restart after Rotate Now or an adoption does not bring the replaced persona back`() = runTest {
        // The replaced persona was still live when the current one was created, so it was adopted at once.
        val now = System.currentTimeMillis()
        val old = persona("Old Olga", 0).copy(createdAt = now - 20 * dayMs, activeUntil = now + 10 * dayMs)
        val current = persona("New Nora", 0).copy(createdAt = now - dayMs, activeUntil = now + 59 * dayMs)
        val layer = restarted(listOf(entry(current), entry(old)))
        assertEquals(setOf("New Nora"), layer.livePersonaIds())
        for (channel in PersonaChannel.entries) assertEquals("New Nora", layer.personaForChannel(channel)?.name)
    }

    @Test
    fun `once every lag has passed the replaced persona is not restored`() = runTest {
        val now = System.currentTimeMillis()
        val old = persona("Old Olga", 0).copy(createdAt = now - 80 * dayMs, activeUntil = now - 40 * dayMs)
        val current = persona("New Nora", 0).copy(createdAt = now - 39 * dayMs, activeUntil = now + 21 * dayMs)
        val layer = restarted(listOf(entry(current), entry(old)))
        assertEquals(setOf("New Nora"), layer.livePersonaIds())
    }

    @Test
    fun `a rotation as the process starts phases out the last persona stored`() = runTest {
        val now = System.currentTimeMillis()
        val expired = persona("Old Olga", 0).copy(createdAt = now - 40 * dayMs, activeUntil = now - 60_000)
        val fresh = persona("New Nora", 50 * dayMs)
        val layer = restarted(listOf(entry(expired)), next = fresh)
        assertEquals(setOf("New Nora", "Old Olga"), layer.livePersonaIds())
        val lagged = PersonaChannel.entries.filter { layer.adoptionLagMs(fresh, it) > 60_000 }
        assertTrue(lagged.isNotEmpty())
        for (channel in lagged) assertEquals(channel.name, "Old Olga", layer.personaForChannel(channel)?.name)
    }

    @Test
    fun `a persona adopted at once never brings back the one it replaced`() = runTest {
        // #322 review: a paired device can push its rotation before this device's ticker has
        // replaced the same expired persona, so the timestamps alone look like an automatic rotation.
        val now = System.currentTimeMillis()
        val old = persona("Old Olga", 0).copy(createdAt = now - 41 * dayMs, activeUntil = now - dayMs - 60_000)
        val adopted = persona("New Nora", 0).copy(createdAt = now - dayMs, activeUntil = now + 59 * dayMs)
        val marked = gson.toJsonTree(adopted).asJsonObject.apply { addProperty("adoptedAtOnce", true) }.toString()
        val layer = restarted(listOf(PersonaHistoryEntity(id = 2, personaJson = marked, createdAt = adopted.createdAt), entry(old)))
        assertEquals(setOf("New Nora"), layer.livePersonaIds())
    }

    @Test
    fun `the first start after upgrading from v0_9_3 does not move channels back to the previous persona`() = runTest {
        // v0.9.3 stored no mark, and every restart had already moved all channels to the current
        // persona, so an unmarked entry counts as adopted at once whatever its timestamps say.
        val now = System.currentTimeMillis()
        val old = persona("Old Olga", 0).copy(createdAt = now - 41 * dayMs, activeUntil = now - dayMs - 60_000)
        val current = persona("New Nora", 0).copy(createdAt = now - dayMs, activeUntil = now + 59 * dayMs)
        val layer = restarted(listOf(entry(current), entry(old)))
        assertEquals(setOf("New Nora"), layer.livePersonaIds())
        for (channel in PersonaChannel.entries) assertEquals(channel.name, "New Nora", layer.personaForChannel(channel)?.name)
    }

    @Test
    fun `a replaced persona does not come back when the one that replaced it expires`() = runTest {
        // Rotate Now replaced Anna with Cleo; Cleo has now expired while Anna's own lifetime has
        // not. A restart rotates, phasing Cleo out, and never makes Anna current again.
        val now = System.currentTimeMillis()
        val anna = persona("Anna", 0).copy(createdAt = now - 20 * dayMs, activeUntil = now + 40 * dayMs)
        val cleo = persona("Cleo", 0).copy(createdAt = now - 15 * dayMs, activeUntil = now - 60_000)
        val fresh = persona("Fresh Finn", 50 * dayMs)
        val layer = restarted(listOf(entry(cleo), entry(anna)), next = fresh)
        assertEquals(setOf("Fresh Finn", "Cleo"), layer.livePersonaIds())
        assertNull(layer.restoreMostRecentActivePersona())
    }

    @Test
    fun `a rotation long after the last persona expired is stored adopted at once, so a restart stays clean`() = runTest {
        val stored = mutableListOf<PersonaHistoryEntity>()
        val now = System.currentTimeMillis()
        val longGone = persona("Old Olga", 0).copy(createdAt = now - 100 * dayMs, activeUntil = now - 60 * dayMs)
        val dao: PersonaHistoryDao = mockk(relaxed = true) {
            coEvery { getRecentByInsertOrder(any()) } answers { stored.reversed() + entry(longGone) }
            coEvery { insert(capture(stored)) } returns Unit
        }
        coEvery { generator.generate(any()) } returns persona("New Nora", 50 * dayMs)
        PersonaRotationLayer(generator, dao).ensureActivePersonaInternal()
        assertEquals(1, stored.size)
        assertFalse(com.google.gson.JsonParser.parseString(stored.single().personaJson).asJsonObject.has("phasingIn"))
        val restartedLayer = PersonaRotationLayer(generator, dao).apply {
            ensureActivePersonaInternal()
            setEnabled(true)
        }
        assertEquals(setOf("New Nora"), restartedLayer.livePersonaIds())
    }

    @Test
    fun `only an automatic rotation that phases a persona out is marked as phasing in`() = runTest {
        val stored = mutableListOf<PersonaHistoryEntity>()
        val dao: PersonaHistoryDao = mockk(relaxed = true) {
            coEvery { insert(capture(stored)) } returns Unit
        }
        coEvery { generator.generate(any()) } returns persona("Fresh Finn", 50 * dayMs)
        val layer = PersonaRotationLayer(generator, dao)
        layer.rotatePersonaInternal(immediateAdoption = true)
        layer.rotatePersonaInternal()
        layer.adoptSyncedPersonaInternal(persona("Synced Sam", 50 * dayMs))
        val marks = stored.map { com.google.gson.JsonParser.parseString(it.personaJson).asJsonObject.has("phasingIn") }
        assertEquals(listOf(false, true, false), marks)
        // Every other reader still reads the entry as a plain persona.
        assertEquals("Synced Sam", gson.fromJson(stored.last().personaJson, SyntheticPersona::class.java).name)
    }

    @Test
    fun `a rotation long after the last persona expired starts clean`() = runTest {
        val now = System.currentTimeMillis()
        val longGone = persona("Old Olga", 0).copy(createdAt = now - 100 * dayMs, activeUntil = now - 60 * dayMs)
        val layer = restarted(listOf(entry(longGone)), next = persona("New Nora", 50 * dayMs))
        assertEquals(setOf("New Nora"), layer.livePersonaIds())
    }

    @Test
    fun `restore returns null when DAO query throws`() = runTest {
        val dao: PersonaHistoryDao = mockk {
            coEvery { getRecentByInsertOrder(any()) } throws RuntimeException("DB unavailable")
        }
        val layer = PersonaRotationLayer(generator, dao)
        assertNull(layer.restoreMostRecentActivePersona())
    }
}
