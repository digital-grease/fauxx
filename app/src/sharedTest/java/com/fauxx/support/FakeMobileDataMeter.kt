package com.fauxx.support

import com.fauxx.engine.MobileDataMeter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** A [MobileDataMeter] whose count the test sets (#432). */
class FakeMobileDataMeter(override var onMobileData: Boolean = true, var used: Long = 0L) : MobileDataMeter {
    var runsStarted = 0
    var runsEnded = 0

    override val supported = true
    override val usedToday: Flow<Long> = MutableStateFlow(0L)

    override fun networkChanged(onMobileData: Boolean) {
        this.onMobileData = onMobileData
    }

    override suspend fun startRun() {
        runsStarted++
    }

    override fun usedTodayBytes(): Long = used

    override fun endRun() {
        runsEnded++
    }

    override suspend fun clear() {
        used = 0
    }
}
