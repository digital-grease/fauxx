package com.fauxx.network.dns

import java.util.concurrent.atomic.AtomicLong

/**
 * How many bytes [LoopbackProxy] has passed on between the WebView and the network since the process
 * started (#432). Android's per-app counter includes their trip over loopback, so the mobile data
 * count needs to know them; see [com.fauxx.engine.ByteReading].
 */
object LoopbackTraffic {
    private val relayed = AtomicLong(0)

    val relayedBytes: Long get() = relayed.get()

    internal fun relayed(bytes: Int) {
        relayed.addAndGet(bytes.toLong())
    }
}
