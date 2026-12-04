package com.fauxx.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fauxx.R
import com.fauxx.locale.SupportedLocale
import com.fauxx.ui.viewmodels.LanguageUiState

private const val README_URL = "https://github.com/digital-grease/fauxx#readme"
// Opens the issue form picker (crash / bug / feature / question / other). Lands users
// on the structured forms rather than a blank-issue editor; also enabled because
// .github/ISSUE_TEMPLATE/config.yml sets blank_issues_enabled: false.
private const val ISSUES_URL = "https://github.com/digital-grease/fauxx/issues/new/choose"

/** Test tags for the parts of [ScreenHeader], so layout tests can find them on any screen. */
object ScreenHeaderTags {
    const val TITLE = "screen_header_title"
    const val LANGUAGE = "screen_header_language"
    const val HELP = "screen_header_help"
}

/**
 * What every [ScreenHeader] needs from the app shell: the language picker's state, how to
 * change the language, and how to open the FAQ. `FauxxNavGraph` provides the real values
 * through [LocalHeaderControls].
 */
@Immutable
data class HeaderControls(
    val language: LanguageUiState,
    val onSelectLanguage: (SupportedLocale?) -> Unit,
    val onOpenFaq: () -> Unit,
)

/**
 * The header controls for the current screen. The default draws the same icons with no
 * actions, so a screen rendered on its own (a test, a preview) has the same layout as in the
 * app.
 */
val LocalHeaderControls = compositionLocalOf {
    HeaderControls(
        language = LanguageUiState(userOverride = null, shippedLocales = setOf(SupportedLocale.EN)),
        onSelectLanguage = {},
        onOpenFaq = {},
    )
}

/**
 * The first row of every screen except onboarding: an optional back button, the screen's
 * title, any [actions] the screen adds, then the language picker and the help menu.
 *
 * The icons used to be one row floating over the top-right corner of every screen. Its opaque
 * background (#348) then hid whatever lay under it: the LAN sync switch, the end of long
 * titles in es, fr and ru, and a corner of the pairing QR code on small phones. Here the title
 * takes the space the icons leave and wraps onto more lines instead of running under them, and
 * the header scrolls with the content, so nothing can lie under the icons.
 *
 * @param large draws the title in the Dashboard's larger style.
 */
@Composable
fun ScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    large: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val controls = LocalHeaderControls.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.nav_back_content_desc),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.width(8.dp))
        }
        BoxWithConstraints(modifier = Modifier.weight(1f)) {
            val base = (if (large) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.titleLarge)
                .copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
            val measurer = rememberTextMeasurer()
            val widthPx = constraints.maxWidth
            val style = remember(title, base, widthPx, measurer) {
                fitLongestWord(title, base, widthPx, measurer)
            }
            Text(
                text = title,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(ScreenHeaderTags.TITLE)
                    .semantics { heading() },
                style = style,
                color = MaterialTheme.colorScheme.primary
            )
        }
        actions()
        LanguagePickerButton(
            state = controls.language,
            onSelect = controls.onSelectLanguage,
            modifier = Modifier.testTag(ScreenHeaderTags.LANGUAGE)
        )
        HelpMenuButton(
            onOpenFaq = controls.onOpenFaq,
            modifier = Modifier.testTag(ScreenHeaderTags.HELP)
        )
    }
}

/** The smallest a title shrinks to so that its longest word fits on one line. */
private val MinTitleFontSize = 12.sp
private val TitleFontStep = 0.5.sp

/**
 * [base], made smaller in [TitleFontStep] steps until the longest word of [title] fits in
 * [widthPx] on one line, but not below [MinTitleFontSize]. A title still wraps between words;
 * this keeps it from breaking inside one. At 320dp the About title has about 136dp beside the
 * back button and the icons, less than "CONFIDENTIALITÉ" or "ПРИВАТНОСТИ" need at full size.
 */
private fun fitLongestWord(title: String, base: TextStyle, widthPx: Int, measurer: TextMeasurer): TextStyle {
    if (widthPx == Constraints.Infinity || !base.fontSize.isSp) return base
    val words = title.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return base
    fun fits(style: TextStyle) = words.all { word ->
        measurer.measure(word, style, softWrap = false, maxLines = 1).size.width <= widthPx
    }
    if (fits(base)) return base
    var size = base.fontSize.value
    while (size - TitleFontStep.value >= MinTitleFontSize.value) {
        size -= TitleFontStep.value
        val scale = size / base.fontSize.value
        val candidate = base.copy(
            fontSize = size.sp,
            lineHeight = if (base.lineHeight.isSp) (base.lineHeight.value * scale).sp else base.lineHeight
        )
        if (fits(candidate)) return candidate
    }
    return base.copy(
        fontSize = MinTitleFontSize,
        lineHeight = if (base.lineHeight.isSp) {
            (base.lineHeight.value * MinTitleFontSize.value / base.fontSize.value).sp
        } else {
            base.lineHeight
        }
    )
}

@Composable
private fun HelpMenuButton(
    onOpenFaq: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                contentDescription = stringResource(R.string.nav_help_content_desc),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.help_menu_faq)) },
                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = null) },
                onClick = {
                    expanded = false
                    onOpenFaq()
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.help_menu_help)) },
                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.MenuBook, contentDescription = null) },
                onClick = {
                    expanded = false
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(README_URL)))
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.help_menu_contact)) },
                leadingIcon = { Icon(Icons.Outlined.BugReport, contentDescription = null) },
                onClick = {
                    expanded = false
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ISSUES_URL)))
                }
            )
        }
    }
}

/**
 * Quick-access language picker, so a user who lands in the app in a language they don't read
 * can switch without finding Settings. The Settings screen's own picker reads the same
 * `LocaleManager.userOverrideFlow`, so both stay in step. Unshipped locales are listed but
 * disabled, with a "(coming soon)" suffix.
 */
@Composable
private fun LanguagePickerButton(
    state: LanguageUiState,
    onSelect: (SupportedLocale?) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.Filled.Language,
                contentDescription = stringResource(R.string.language_picker_content_desc),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            // System-default row: clears the override so the app follows the device locale.
            DropdownMenuItem(
                text = { Text(stringResource(R.string.settings_language_system_default)) },
                leadingIcon = {
                    if (state.userOverride == null) {
                        Icon(Icons.Filled.Check, contentDescription = null)
                    }
                },
                onClick = {
                    expanded = false
                    onSelect(null)
                }
            )
            SupportedLocale.values().forEach { locale ->
                val shipped = locale in state.shippedLocales
                DropdownMenuItem(
                    text = {
                        val suffix = if (!shipped) {
                            " (" + stringResource(R.string.settings_language_coming_soon) + ")"
                        } else ""
                        Text(locale.displayName + suffix)
                    },
                    leadingIcon = {
                        if (state.userOverride == locale) {
                            Icon(Icons.Filled.Check, contentDescription = null)
                        }
                    },
                    enabled = shipped,
                    onClick = {
                        expanded = false
                        onSelect(locale)
                    }
                )
            }
        }
    }
}
