package com.fauxx.ui

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteConstraintException
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.fauxx.ui.screens.saveToDownloads
import com.fauxx.ui.screens.uniqueFileName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File

/**
 * Export Debug Logs > Save to device on Android 10+ (MediaStore Downloads). In the v0.10.0
 * end-to-end test a Downloads row left behind by a file deleted outside MediaStore made the insert
 * throw, and the uncaught exception took the whole app down, engine included.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SaveToDownloadsTest {

    /** A Downloads collection that refuses the names in [refused], as a stale row does. */
    class FakeDownloads : ContentProvider() {
        val refused = mutableSetOf<String>()
        val saved = mutableMapOf<Uri, String>()
        lateinit var dir: File

        override fun onCreate() = true
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val name = values!!.getAsString(MediaStore.Downloads.DISPLAY_NAME)
            if (name in refused) throw SQLiteConstraintException("UNIQUE constraint failed: files._data")
            return Uri.parse("content://media/external/downloads/${saved.size + 1}").also { saved[it] = name }
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(
                File(dir, saved.getValue(uri)),
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
            )
        override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun fakeDownloads(): FakeDownloads =
        Robolectric.buildContentProvider(FakeDownloads::class.java).create("media").get()
            .also { it.dir = context.cacheDir }

    @Test
    fun `a refused name is retried under a name of its own`() {
        val downloads = fakeDownloads()
        downloads.refused += "fauxx_debug_logs.txt"

        saveToDownloads(context, "scrubbed log", "fauxx_debug_logs.txt")

        val name = downloads.saved.values.single()
        assertTrue(name, name.matches(Regex("""fauxx_debug_logs-\d+\.txt""")))
        assertEquals("scrubbed log", File(context.cacheDir, name).readText())
        assertEquals("Saved to Downloads/$name", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `when Downloads refuses every name the user is told, and nothing is thrown`() {
        Robolectric.buildContentProvider(AlwaysRefused::class.java).create("media")

        saveToDownloads(context, "scrubbed log", "fauxx_debug_logs.txt")

        assertEquals("Failed to save file", ShadowToast.getTextOfLatestToast())
    }

    /** A Downloads collection that refuses every insert. */
    class AlwaysRefused : ContentProvider() {
        override fun onCreate() = true
        override fun insert(uri: Uri, values: ContentValues?): Uri =
            throw SQLiteConstraintException("UNIQUE constraint failed: files._data")
        override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    @Test
    fun `the retry name keeps the extension`() {
        assertEquals("fauxx_debug_logs-42.txt", uniqueFileName("fauxx_debug_logs.txt", 42))
        assertEquals("log-42", uniqueFileName("log", 42))
    }
}
