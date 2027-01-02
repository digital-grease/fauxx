package com.fauxx.ui.format

import android.content.res.Resources
import com.fauxx.R
import com.fauxx.data.db.ActionLogEntity
import com.fauxx.data.model.ActionType

/** "WALKING near Lyon": how LocationSpoofModule stores a route's summary. */
private val LOCATION_ROUTE = Regex("""^(WALKING|DRIVING|STATIONARY) near (.+)$""")

/** "Persona device: Pixel 8": how FingerprintModule stores the persona's device. */
private val PERSONA_DEVICE = Regex("""^Persona device: (.+)$""")

/**
 * The fixed sentences the engine's modules store, exactly as they store them, and what the Log
 * screen shows instead. The v0.10.0 end-to-end test found these in English in every language.
 * [com.fauxx.ui.format.LogDetailTextTest] checks the modules store no fixed sentence missing here.
 */
internal val FIXED_DETAILS: Map<String, Int> = mapOf(
    "Fingerprint held (no active persona)" to R.string.log_detail_fingerprint_held,
    "No eligible URL" to R.string.log_detail_no_eligible_url,
    "No eligible URL available" to R.string.log_detail_no_eligible_url,
    "No eligible domain" to R.string.log_detail_no_eligible_domain,
    "[BLOCKED] query suppressed by safety guard" to R.string.log_detail_search_blocked,
    "search skipped: every enabled engine is backing off after a bot check" to R.string.log_detail_search_backing_off,
    "Skipped: no room for a route clear of sensitive locations" to R.string.log_detail_location_no_room,
    "Skipped: on the way between two places" to R.string.log_detail_location_travelling,
    "Skipped: route strayed too near a sensitive location" to R.string.log_detail_location_strayed,
    "Skipped: the list of places clear of sensitive locations failed to load" to R.string.log_detail_location_anchors_failed,
    "Skipped: no city in the persona's region has a place clear of sensitive locations" to R.string.log_detail_location_no_city,
    "Skipped: location module not started yet" to R.string.log_detail_location_not_started,
    "Skipped: mock provider not enabled" to R.string.log_detail_location_provider_off,
    "Skipped: Fauxx not selected as mock location app in Developer Options" to R.string.log_detail_location_not_selected,
    "Skipped: SecurityException registering mock provider — restart Fauxx" to R.string.log_detail_location_refused,
    "Skipped: registering mock provider failed (see app logs)" to R.string.log_detail_location_register_failed,
)

/**
 * An entry's detail as the Log screen shows it. The log stores its details in English, which
 * exports and bug reports keep. Its fixed sentences ([FIXED_DETAILS]), the persona's device and a
 * location route's summary are shown in the app's language ("À pied près de Lyon"), for old
 * entries as well as new ones. Every other detail (a query, a page, a domain) is shown as stored,
 * without the "[CATEGORY] " prefix the category column repeats.
 */
fun ActionLogEntity.displayDetail(resources: Resources): String {
    val detail = detail.removePrefix("[$category] ")
    FIXED_DETAILS[detail]?.let { return resources.getString(it) }
    PERSONA_DEVICE.matchEntire(detail)?.let { return resources.getString(R.string.log_detail_persona_device, it.groupValues[1]) }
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
