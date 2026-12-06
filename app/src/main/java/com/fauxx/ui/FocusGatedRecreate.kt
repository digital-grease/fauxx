package com.fauxx.ui

/**
 * Recreates an activity for a language change only once its own window has input focus.
 *
 * The header's language menu is a popup window with input focus of its own. On Android 8, an
 * activity recreated while that popup was still closing left the window manager's focus on the
 * removed popup: no window had focus, the next Back press ended in "isn't responding", and
 * accessibility services saw no window at all (found by the v0.10.0 end-to-end test). The menu
 * item's click closes the menu and stores the language in the same moment, and the stored
 * language reaches the activity before the popup has gone. Waiting until the activity's window
 * has focus back puts the recreate after the popup.
 *
 * A request made while the window has focus recreates at once, as before: the Settings list and
 * Clear All Data have no popup in the way.
 */
internal class FocusGatedRecreate(
    private val hasWindowFocus: () -> Boolean,
    private val recreate: () -> Unit,
) {
    private var pending = false

    /** The activity should be recreated: now if its window has focus, else when it gets it back. */
    fun request() {
        if (hasWindowFocus()) {
            pending = false
            recreate()
        } else {
            pending = true
        }
    }

    /** Forward of [android.app.Activity.onWindowFocusChanged]. */
    fun onWindowFocusChanged(hasFocus: Boolean) {
        if (hasFocus && pending) {
            pending = false
            recreate()
        }
    }
}
