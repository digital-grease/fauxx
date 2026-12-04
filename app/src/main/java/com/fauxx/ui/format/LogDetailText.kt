package com.fauxx.ui.format

import android.content.res.Resources
import com.fauxx.R
import com.fauxx.data.db.ActionLogEntity
import com.fauxx.data.model.ActionType

/** "WALKING near Lyon": how LocationSpoofModule stores a route's summary. */
private val LOCATION_ROUTE = Regex("""^(WALKING|DRIVING|STATIONARY) near (.+)$""")

/**
 * An entry's detail as the Log screen shows it. The log stores its details in English, which
 * exports and bug reports keep; a location route's summary is a sentence, so it is shown in the
 * app's language ("À pied près de Lyon"), for old entries as well as new ones. Every other
 * detail is shown as stored, without the "[CATEGORY] " prefix the category column repeats.
 */
fun ActionLogEntity.displayDetail(resources: Resources): String {
    val detail = detail.removePrefix("[$category] ")
    if (actionType != ActionType.LOCATION_SPOOF) return detail
    val match = LOCATION_ROUTE.matchEntire(detail) ?: return detail
    val (mode, city) = match.destructured
    val modeLabel = when (mode) {
        "WALKING" -> R.string.log_location_mode_walking
        "DRIVING" -> R.string.log_location_mode_driving
        else -> R.string.log_location_mode_stationary
    }
    return resources.getString(R.string.log_location_route, resources.getString(modeLabel), city)
}
