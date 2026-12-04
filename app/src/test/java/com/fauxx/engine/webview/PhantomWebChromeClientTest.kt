package com.fauxx.engine.webview

import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pool's chrome client consumes console messages, which Chromium otherwise writes to logcat
 * with the page URL (1,099 lines in one end-to-end session), and otherwise does what no client
 * did: dialogs cancelled, no windows, requests denied.
 */
class PhantomWebChromeClientTest {

    private val client = PhantomWebChromeClient()

    @Test
    fun `console messages are consumed`() {
        assertTrue(client.onConsoleMessage(ConsoleMessage("synthetic query", "https://x.example/", 1, ConsoleMessage.MessageLevel.LOG)))
    }

    @Test
    fun `JavaScript dialogs are cancelled without showing`() {
        val alert: JsResult = mockk(relaxed = true)
        val confirm: JsResult = mockk(relaxed = true)
        val unload: JsResult = mockk(relaxed = true)
        val prompt: JsPromptResult = mockk(relaxed = true)

        assertTrue(client.onJsAlert(null, "https://x.example/", "hi", alert))
        assertTrue(client.onJsConfirm(null, "https://x.example/", "ok?", confirm))
        assertTrue(client.onJsPrompt(null, "https://x.example/", "name?", "", prompt))
        assertTrue(client.onJsBeforeUnload(null, "https://x.example/", "leave?", unload))

        verify { alert.cancel() }
        verify { confirm.cancel() }
        verify { prompt.cancel() }
        verify { unload.cancel() }
    }

    @Test
    fun `no windows, no file chooser, and every request denied`() {
        assertFalse(client.onCreateWindow(null, false, true, null))
        assertFalse(client.onShowFileChooser(null, null, null))

        val permission: PermissionRequest = mockk(relaxed = true)
        client.onPermissionRequest(permission)
        verify { permission.deny() }

        val geolocation: GeolocationPermissions.Callback = mockk(relaxed = true)
        client.onGeolocationPermissionsShowPrompt("https://x.example", geolocation)
        verify { geolocation.invoke("https://x.example", false, false) }

        val fullscreen: WebChromeClient.CustomViewCallback = mockk(relaxed = true)
        client.onShowCustomView(null, fullscreen)
        verify { fullscreen.onCustomViewHidden() }
    }
}
