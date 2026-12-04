package com.fauxx.engine.webview

import android.app.Presentation
import android.content.Context
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import android.webkit.WebView
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class VirtualDisplayHostTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    /**
     * The window a page is drawn in takes neither input focus nor touches. Before Android 10 a
     * focusable window on the page display took the phone's one input focus from the app in
     * front, so the user could not type anywhere while Fauxx drew pages.
     */
    @Test
    fun pageWindowNeverTakesFocusOrTouches() {
        val host = VirtualDisplayHost(context, 412, 915)
        try {
            host.show(WebView(context))
            val shown = ShadowDialog.getLatestDialog()
            assertTrue("no page window was shown", shown is Presentation)
            val flags = shown.window!!.attributes.flags
            assertTrue("the page window can take input focus", (flags and FLAG_NOT_FOCUSABLE) != 0)
            assertTrue("the page window can take touches", (flags and FLAG_NOT_TOUCHABLE) != 0)
        } finally {
            host.destroy()
        }
    }
}
