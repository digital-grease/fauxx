package com.fauxx.ui.sync

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.fauxx.data.querybank.CategoryPool
import com.fauxx.data.model.SyntheticPersona
import com.fauxx.locale.AppLocale
import com.fauxx.sync.data.ReceivedPersona
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Sync screen's notice for the persona received last. In the second v0.10.0 end-to-end test it
 * said "Imported decoy persona David Roux" on every visit for a persona the receiver had refused
 * (it expired 134 days out, beyond the 90-day maximum), while the dashboard kept the old one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SyncNoticeTest {

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val receivedAt = 1_780_000_000_000L
    private val day = 86_400_000L

    private fun received(activeUntil: Long) = ReceivedPersona(
        SyntheticPersona(
            id = "c64fab67-0000-4000-8000-000000000000",
            name = "David Roux",
            ageRange = "35-44",
            profession = "Engineer",
            region = "US_MIDWEST",
            interests = setOf(CategoryPool.TECHNOLOGY),
            createdAt = receivedAt - day,
            activeUntil = activeUntil,
        ),
        receivedAt,
    )

    @Test
    fun `a persona that could be adopted reads as imported`() {
        assertEquals(
            "Imported decoy persona David Roux (c64fab67)",
            receivedNotice(received(receivedAt + 30 * day)).resolve(app),
        )
    }

    @Test
    fun `a persona refused for running too long says it was not used, and why`() {
        val notice = receivedNotice(received(receivedAt + 134 * day)).resolve(app)
        assertTrue(notice, notice.startsWith("Received decoy persona David Roux (c64fab67), not used"))
        assertTrue(notice, notice.contains("date and time"))
    }

    @Test
    fun `an expired persona says it was not used, and why`() {
        val notice = receivedNotice(received(receivedAt - 1)).resolve(app)
        assertTrue(notice, notice.contains("not used") && notice.contains("expired"))
    }

    @Test
    fun `the notices are in the app's language`() {
        val es = AppLocale.explicitContext(app, "es")
        assertTrue(receivedNotice(received(receivedAt + 134 * day)).resolve(es).contains("no usada"))
        assertTrue(receivedNotice(received(receivedAt + 30 * day)).resolve(es).contains("importada"))
    }
}
