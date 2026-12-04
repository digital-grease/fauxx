package com.fauxx.sync

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.fauxx.sync.transport.TcpClient
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * LAN sync remembers that it was on and the manual peer address, and the app puts both back
 * when it opens. The end-to-end test found both forgotten after every restart.
 */
class SyncResumeTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir: File = Files.createTempDirectory("sync-settings").toFile()
    private val settings = SyncSettings(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "prefs.preferences_pb") })
    private val tcpClient = TcpClient(mockk(relaxed = true))
    private val context: Context = mockk(relaxed = true)
    private var starts = 0

    private fun open(running: Boolean = false) = runBlocking {
        SyncResume(settings, tcpClient).onAppOpened(context, isRunning = { running }, start = { starts++ })
    }

    @After
    fun tearDown() {
        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun `sync left on starts again when the app opens, with its manual address`() = runBlocking {
        settings.setEnabled(true)
        settings.setManualPeer("192.168.1.42:47823")

        assertTrue(open())

        assertEquals(1, starts)
        assertEquals("192.168.1.42", tcpClient.manualFallback()?.hostString)
        assertEquals(47823, tcpClient.manualFallback()?.port)
    }

    @Test
    fun `sync left off stays off, but the address comes back`() = runBlocking {
        settings.setManualPeer("10.0.0.7:47823")

        assertFalse(open())

        assertEquals(0, starts)
        assertEquals("10.0.0.7", tcpClient.manualFallback()?.hostString)
    }

    @Test
    fun `a running session is not started twice`() = runBlocking {
        settings.setEnabled(true)
        assertFalse(open(running = true))
        assertEquals(0, starts)
    }

    @Test
    fun `stopping it, or clearing all data, keeps it off next time`() = runBlocking {
        settings.setEnabled(true)
        settings.setManualPeer("10.0.0.7:47823")
        settings.setEnabled(false)
        assertFalse(open())

        settings.setEnabled(true)
        settings.clear()
        val stored = settings.read()
        assertFalse(stored.enabled)
        assertNull(stored.manualPeer)
    }
}
