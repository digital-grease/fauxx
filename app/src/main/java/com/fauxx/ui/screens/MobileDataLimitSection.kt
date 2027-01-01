package com.fauxx.ui.screens

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ElevatedFilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fauxx.R
import com.fauxx.data.model.IntensityLevel
import com.fauxx.data.model.MOBILE_DATA_LIMITS_MB
import com.fauxx.engine.MobileDataEstimate
import com.fauxx.engine.MobileDataMeter

private const val DAYS_PER_MONTH = 30

/** [bytes] the way Android's own data screens write it, in the app's language: "24 MB", "3.0 GB". */
@Composable
internal fun dataSize(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

/** [dataSize] of a limit in megabytes. */
@Composable
internal fun limitSize(megabytes: Int): String = dataSize(megabytes * MobileDataMeter.BYTES_PER_MB)

/**
 * What the chosen mobile level costs, and the daily limit that bounds it (#432). Part of the mobile
 * data card; shown only while a level is chosen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MobileDataLimitSection(
    level: IntensityLevel,
    images: Boolean,
    limitMb: Int?,
    usedToday: Long,
    /** Hours a day Fauxx may run, for what a day without a limit could come to. */
    activeHours: Int,
    /** Whether this phone counts data per app; without that no limit can be kept. */
    supported: Boolean,
    onLimitChange: (Int?) -> Unit,
) {
    val perHour = MobileDataEstimate.bytesPerHour(level, images)
    Column {
        Small(stringResource(R.string.settings_mobile_data_estimate, dataSize(perHour)))
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.settings_mobile_data_limit_title), style = MaterialTheme.typography.titleSmall)
        if (!supported) {
            Small(stringResource(R.string.settings_mobile_data_uncounted), warning = true)
            return@Column
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (MOBILE_DATA_LIMITS_MB + null).forEach { limit ->
                ElevatedFilterChip(
                    selected = limitMb == limit,
                    onClick = { onLimitChange(limit) },
                    label = {
                        Text(
                            if (limit == null) stringResource(R.string.settings_mobile_data_limit_none)
                            else limitSize(limit)
                        )
                    },
                )
            }
        }
        if (limitMb == null) {
            Small(
                stringResource(R.string.settings_mobile_data_limit_none_description, dataSize(perHour * activeHours)),
                warning = true,
            )
        } else {
            Small(stringResource(R.string.settings_mobile_data_limit_description, limitSize(limitMb * DAYS_PER_MONTH)))
        }
        Small(stringResource(R.string.settings_mobile_data_used_today, dataSize(usedToday)))
    }
}

@Composable
private fun Small(text: String, warning: Boolean = false) = Text(
    text = text,
    style = MaterialTheme.typography.bodySmall,
    color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
)
