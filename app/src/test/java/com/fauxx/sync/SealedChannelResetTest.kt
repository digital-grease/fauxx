package com.fauxx.sync

import com.fauxx.sync.crypto.DeviceIdentity
import com.fauxx.sync.crypto.DeviceKeyStore
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertArrayEquals
import org.junit.Test

/**
 * Clear All Data makes a new device key: the stored identity is deleted and the loaded copy
 * forgotten, so the next use creates a new one that no paired device knows.
 */
class SealedChannelResetTest {

    private fun identity(byte: Byte): DeviceIdentity = mockk { every { publicKey } returns ByteArray(32) { byte } }

    @Test
    fun `resetIdentity deletes the stored key and loads a new one`() {
        val old = identity(1)
        val new = identity(2)
        val store: DeviceKeyStore = mockk(relaxed = true) { every { loadOrCreate() } returnsMany listOf(old, new) }
        val channel = SealedChannel(store)

        assertArrayEquals(old.publicKey, channel.publicKey)
        assertArrayEquals("loaded once, then cached", old.publicKey, channel.publicKey)

        channel.resetIdentity()

        verify { store.delete() }
        assertArrayEquals(new.publicKey, channel.publicKey)
    }
}
