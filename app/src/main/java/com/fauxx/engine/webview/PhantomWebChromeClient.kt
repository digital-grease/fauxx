package com.fauxx.engine.webview

import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView

/**
 * The pool WebViews' chrome client. It exists to keep page console messages out of logcat.
 *
 * With no WebChromeClient, Chromium writes every console message to logcat with the page's URL
 * ("chromium: [INFO:CONSOLE ...]"): the end-to-end test counted 1,099 lines in one session on
 * Android 12, synthetic queries in their URLs included, readable by anything with logcat access
 * and kept in bug reports. [onConsoleMessage] consumes them.
 *
 * Setting a chrome client changes what WebView does in other cases, so everything else here
 * keeps what a page got with none:
 * - alert, confirm, prompt and beforeunload dialogs are cancelled at once (no client shows
 *   none; a client returning false would make WebView try to show one);
 * - no new windows;
 * - permission and geolocation requests are denied;
 * - no file chooser, and no fullscreen view.
 */
class PhantomWebChromeClient : WebChromeClient() {

    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true

    override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
        result?.cancel()
        return true
    }

    override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
        result?.cancel()
        return true
    }

    override fun onJsPrompt(
        view: WebView?,
        url: String?,
        message: String?,
        defaultValue: String?,
        result: JsPromptResult?,
    ): Boolean {
        result?.cancel()
        return true
    }

    override fun onJsBeforeUnload(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
        result?.cancel()
        return true
    }

    override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean =
        false

    override fun onPermissionRequest(request: PermissionRequest?) {
        request?.deny()
    }

    override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
        callback?.invoke(origin, false, false)
    }

    override fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: FileChooserParams?,
    ): Boolean = false

    override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
        callback?.onCustomViewHidden()
    }
}
