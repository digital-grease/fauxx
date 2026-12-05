package com.fauxx.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.fauxx.R
import com.fauxx.ui.format.displayDetail
import com.fauxx.ui.components.ScreenHeader
import com.fauxx.data.db.ActionLogEntity
import com.fauxx.data.db.LogMetadata
import com.fauxx.data.model.ActionType
import com.fauxx.ui.format.displayNameRes
import com.fauxx.ui.viewmodels.LogListItem
import com.fauxx.ui.viewmodels.LogViewModel
import com.fauxx.util.FileShare
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val DATE_FORMAT = SimpleDateFormat("HH:mm:ss", Locale.US)
private val FULL_DATE_FORMAT = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
private val DAY_KEY_FORMAT = SimpleDateFormat("yyyy-MM-dd", Locale.US)

/**
 * Scrollable, filterable audit log of all synthetic actions, grouped by day (issue #73).
 * Supports CSV/JSON/HTML export and per-entry sharing via the system share sheet.
 */
@Composable
fun LogScreen(
    viewModel: LogViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    var showExportMenu by remember { mutableStateOf(false) }
    val chooserTitle = stringResource(R.string.log_export_chooser_title)
    // Resolve resource values via stringResource (not context.getString on LocalContext.current) so
    // Compose handles config changes and lint's LocalContextGetResourceValueCall stays satisfied.
    val noSharingAppMessage = stringResource(R.string.log_export_toast_no_sharing_app)
    val csvShareCaption = stringResource(R.string.log_export_share_text, "action_log.csv")
    val jsonShareCaption = stringResource(R.string.log_export_share_text, "action_log.json")
    val htmlShareCaption = stringResource(R.string.log_export_share_text, "action_log.html")

    val onShareEntry: (ActionLogEntity) -> Unit = { entry ->
        shareText(context, viewModel.formatEntry(entry), "text/plain", "action_log_entry.txt", chooserTitle)
    }

    // Full-log exports (CSV/JSON/HTML) can be several megabytes, so they are shared as a file via
    // FileProvider, never an Intent EXTRA_TEXT extra. A megabyte in EXTRA_TEXT overflows the ~1MB
    // Binder transaction limit and crashes on startActivity (issue #239). The per-entry share above
    // stays inline text because a single entry is tiny.
    val shareExport: (String, String, String, String) -> Unit = { content, mimeType, fileName, caption ->
        val shared = FileShare.share(
            context = context,
            content = content,
            mimeType = mimeType,
            fileName = fileName,
            chooserTitle = chooserTitle,
            caption = caption,
        )
        if (!shared) {
            Toast.makeText(context, noSharingAppMessage, Toast.LENGTH_LONG).show()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        ScreenHeader(
            title = stringResource(R.string.log_screen_title),
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 8.dp)
        ) {
            IconButton(onClick = { showExportMenu = true }) {
                Icon(Icons.Default.Download, stringResource(R.string.log_export_content_desc))
                DropdownMenu(
                    expanded = showExportMenu,
                    onDismissRequest = { showExportMenu = false }
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.log_export_csv)) },
                        onClick = {
                            showExportMenu = false
                            viewModel.exportCsv { csv ->
                                shareExport(csv, "text/csv", "action_log.csv", csvShareCaption)
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.log_export_json)) },
                        onClick = {
                            showExportMenu = false
                            viewModel.exportJson { json ->
                                shareExport(json, "application/json", "action_log.json", jsonShareCaption)
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.log_export_html)) },
                        onClick = {
                            showExportMenu = false
                            viewModel.exportHtml { html ->
                                shareExport(html, "text/html", "action_log.html", htmlShareCaption)
                            }
                        }
                    )
                }
            }
        }

        // Type filter chips
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                FilterChip(
                    selected = uiState.filter == null,
                    onClick = { viewModel.setFilter(null) },
                    label = { Text(stringResource(R.string.log_filter_all)) }
                )
            }
            items(ActionType.values()) { type ->
                FilterChip(
                    selected = uiState.filter == type,
                    onClick = { viewModel.setFilter(type) },
                    label = { Text(stringResource(type.displayNameRes())) }
                )
            }
        }

        // Log list, grouped by day
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(uiState.items) { item ->
                when (item) {
                    is LogListItem.DayHeader -> DayDivider(item.dateKey)
                    is LogListItem.Entry -> LogEntryRow(item.entity, onShareEntry)
                }
            }
        }
    }
}

@Composable
private fun DayDivider(dateKey: String) {
    Text(
        text = dayLabel(dateKey),
        style = MaterialTheme.typography.labelMedium,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
    )
}

@Composable
private fun dayLabel(dateKey: String): String {
    // Computed per-composition (not remembered) so the Today/Yesterday labels can't go stale if
    // the screen stays open across midnight; date formatting for a handful of headers is cheap.
    val today = DAY_KEY_FORMAT.format(Date())
    val yesterday = DAY_KEY_FORMAT.format(Date(System.currentTimeMillis() - 86_400_000L))
    return when (dateKey) {
        today -> stringResource(R.string.log_day_today)
        yesterday -> stringResource(R.string.log_day_yesterday)
        else -> dateKey
    }
}

/** Test tag of the collapsed detail in [LogEntrySummary]. */
internal const val LOG_SUMMARY_DETAIL_TAG = "log_summary_detail"

/**
 * Narrowest the collapsed detail may be beside the labels before it takes a line of its own: about
 * what a 320dp phone leaves it beside the longest English labels at the normal font size.
 */
private val SummaryDetailMinWidth = 64.dp

/**
 * A log entry's one-line summary: time, type, category and, collapsed, the start of the detail.
 *
 * A flow row, so that when large text or long translations leave no room, the labels and the
 * detail move to the next line whole. In one Row the category was squeezed to a letter per line
 * ("S/p/o/r/t/s") and the detail got no width at all at font size 2.0.
 */
@Composable
internal fun LogEntrySummary(time: String, type: String, category: String, detail: String?) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = time,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = type,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary
        )
        Text(
            text = category,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.tertiary
        )
        if (detail != null) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // Weighted, it fills what the labels leave on their line, and takes a line of its
                // own only when that is less than its minimum.
                modifier = Modifier
                    .weight(1f)
                    .widthIn(min = SummaryDetailMinWidth)
                    .testTag(LOG_SUMMARY_DETAIL_TAG)
            )
        }
    }
}

@Composable
private fun LogEntryRow(entry: ActionLogEntity, onShare: (ActionLogEntity) -> Unit) {
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .clickable { expanded = !expanded },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            LogEntrySummary(
                time = DATE_FORMAT.format(Date(entry.timestamp)),
                type = stringResource(entry.actionType.displayNameRes()),
                category = stringResource(entry.category.displayNameRes()),
                detail = if (expanded) null else entry.displayDetail(LocalResources.current).take(40),
            )

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                Column {
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                    Spacer(Modifier.height(8.dp))
                    DetailRow(stringResource(R.string.log_detail_type), stringResource(entry.actionType.displayNameRes()))
                    DetailRow(stringResource(R.string.log_detail_category), stringResource(entry.category.displayNameRes()))
                    DetailRow(stringResource(R.string.log_detail_detail), entry.displayDetail(LocalResources.current))
                    DetailRow(stringResource(R.string.log_detail_time), FULL_DATE_FORMAT.format(Date(entry.timestamp)))
                    // Richer per-action metadata (issue #73): page title, cookie/resource counts,
                    // resolved IPs, engine, route summary, UA — whatever the module captured.
                    LogMetadata.parse(entry.metadata).forEach { (label, value) ->
                        DetailRow(label, value)
                    }
                    DetailRow(
                        stringResource(R.string.log_detail_status),
                        stringResource(if (entry.success) R.string.log_detail_status_success else R.string.log_detail_status_failed)
                    )
                    TextButton(
                        onClick = { onShare(entry) },
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.log_entry_share))
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(modifier = Modifier.padding(vertical = 2.dp)) {
        Text(
            text = "$label:",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(72.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun shareText(
    context: android.content.Context,
    text: String,
    mimeType: String,
    filename: String,
    chooserTitle: String
) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_TEXT, text)
        putExtra(Intent.EXTRA_SUBJECT, filename)
    }
    context.startActivity(Intent.createChooser(intent, chooserTitle))
}
