package com.fauxx.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FocusGatedRecreateTest {

    private var focused = true
    private var recreated = 0
    private val gate = FocusGatedRecreate(hasWindowFocus = { focused }, recreate = { recreated++ })

    @Test
    fun `recreates at once while the window has focus`() {
        gate.request()
        assertEquals(1, recreated)
    }

    @Test
    fun `waits while a popup holds focus, then recreates when the window gets it back`() {
        focused = false // the language menu's popup window has focus
        gate.request()
        assertEquals(0, recreated)

        gate.onWindowFocusChanged(false)
        assertEquals(0, recreated)

        focused = true
        gate.onWindowFocusChanged(true)
        assertEquals(1, recreated)
    }

    @Test
    fun `recreates once for several requests while unfocused`() {
        focused = false
        gate.request()
        gate.request()
        focused = true
        gate.onWindowFocusChanged(true)
        gate.onWindowFocusChanged(true)
        assertEquals(1, recreated)
    }

    @Test
    fun `focus coming back without a request does nothing`() {
        gate.onWindowFocusChanged(true)
        assertEquals(0, recreated)
    }
}
