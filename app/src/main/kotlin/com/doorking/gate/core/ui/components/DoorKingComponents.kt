package com.doorking.gate.core.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.delete
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecureTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.network.ConnTypeOption
import com.doorking.gate.core.network.DormantNoteDto
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.ui.theme.LocalDoorkingColors
import kotlin.math.roundToInt
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class PillTone {
    NEUTRAL,
    PRIMARY,
    SUCCESS,
    WARNING,
    ERROR
}

/**
 * Compact solid Material 3 status pill reserved for states, roles, and access outcomes.
 */
@Composable
fun StatusPill(text: String, modifier: Modifier = Modifier, tone: PillTone = PillTone.NEUTRAL) {
    val semantic = LocalDoorkingColors.current
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when (tone) {
        PillTone.NEUTRAL -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
        PillTone.PRIMARY -> scheme.primaryContainer to scheme.onPrimaryContainer
        PillTone.SUCCESS -> semantic.successContainer to semantic.onSuccessContainer
        PillTone.WARNING -> semantic.warningContainer to semantic.onWarningContainer
        PillTone.ERROR -> scheme.errorContainer to scheme.onErrorContainer
    }
    Surface(
        modifier = modifier,
        color = container,
        contentColor = content,
        shape = CircleShape
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

/**
 * Full-width tonal card (transactions, history, gate rows, resident entries).
 */
@Composable
fun BubbleCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    border: BorderStroke? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = containerColor,
            border = border
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content
            )
        }
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = containerColor,
            border = border
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content
            )
        }
    }
}

/**
 * Full-width section card with header row and balanced 16dp internal spacing.
 * Pass `tonal = true` for the borderless tonal block style (`surfaceContainerLow`, no outline);
 * outlined variant keeps an `outlineVariant` border on `surfaceContainerLow`.
 */
@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    tonal: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (tonal) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                if (trailing != null) {
                    trailing()
                }
            }
            content()
        }
    }
}

/**
 * Compact "?" icon button that opens a Material 3 help popup dialog explaining a setting in plain English.
 */
@Composable
fun HelpIconButton(title: String, text: String, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            icon = { Icon(Icons.AutoMirrored.Rounded.HelpOutline, contentDescription = null) },
            title = { Text(title) },
            text = { Text(text, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text("Got it") }
            }
        )
    }
    IconButton(
        onClick = { open = true },
        modifier = modifier
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
            contentDescription = "Help for $title",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}

/**
 * Accessible toggle row with `Role.Switch` semantics on the row so TalkBack announces label and state together.
 */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = null
        )
    }
}

/**
 * Shared accessible accordion header row used by collapsible section cards and standalone section headers.
 */
@Composable
fun AccordionSectionHeader(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    helpText: String? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (expanded) "Collapse $title" else "Expand $title",
                    onClick = onToggle
                )
                .semantics(mergeDescendants = true) {
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }
                .padding(
                    start = 16.dp,
                    top = 14.dp,
                    bottom = 14.dp,
                    end = if (!helpText.isNullOrBlank()) 4.dp else 16.dp
                ),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!helpText.isNullOrBlank()) {
            HelpIconButton(
                title = title,
                text = helpText,
                modifier = Modifier.padding(end = 4.dp)
            )
        }
    }
}

/**
 * Accessible collapsible section card where the entire header row toggles expansion and reports state to TalkBack.
 */
@Composable
fun CollapsibleSectionCard(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    tonal: Boolean = false,
    helpText: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (tonal) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            AccordionSectionHeader(
                title = title,
                expanded = expanded,
                onToggle = onToggle,
                helpText = helpText
            )
            if (expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content
                )
            }
        }
    }
}

internal val NO_BORDER = BorderStroke(0.dp, Color.Transparent)
private val THEME_MODE_OPTIONS = listOf(
    ThemeMode.SYSTEM to "System",
    ThemeMode.LIGHT to "Light",
    ThemeMode.DARK to "Dark"
)

@OptIn(ExperimentalMaterial3Api::class)
private val EXPANDED_MODAL_SHEET_VALUES = setOf(SheetValue.Hidden, SheetValue.Expanded)

/**
 * 3-way borderless Material 3 segmented theme selector (System / Light / Dark).
 */
@Composable
fun ThemeModeSelector(
    mode: ThemeMode,
    onSelect: (ThemeMode) -> Unit,
    modifier: Modifier = Modifier,
    inactiveContainerColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest
) {
    SingleChoiceSegmentedButtonRow(
        modifier = modifier.fillMaxWidth(),
        space = 2.dp
    ) {
        THEME_MODE_OPTIONS.forEachIndexed { index, (value, label) ->
            SegmentedButton(
                selected = mode == value,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = THEME_MODE_OPTIONS.size),
                border = NO_BORDER,
                colors = SegmentedButtonDefaults.colors(
                    inactiveContainerColor = inactiveContainerColor,
                    activeBorderColor = Color.Transparent,
                    inactiveBorderColor = Color.Transparent
                ),
                label = { Text(label, maxLines = 1) }
            )
        }
    }
}

/** Tracks sub-requests that failed while previously loaded data was preserved. */
data class PartialLoadState(val failedSections: List<String> = emptyList()) {
    val isPartial: Boolean get() = failedSections.isNotEmpty()
    fun message(): String? = if (failedSections.isEmpty()) {
        null
    } else {
        "Some data failed to refresh (${failedSections.joinToString(", ")}). Showing last loaded values."
    }
}

@Composable
fun PartialLoadBanner(state: PartialLoadState, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    val msg = state.message() ?: return
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.small
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = "Partial data"
            )
            Text(
                text = msg,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            if (onRetry != null) {
                TextButton(onClick = onRetry) {
                    Text("Retry", color = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
        }
    }
}

@Composable
fun DormantValuesNote(notes: List<DormantNoteDto>, modifier: Modifier = Modifier) {
    if (notes.isEmpty()) return
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.small
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = if (notes.size == 1) Alignment.CenterVertically else Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null
            )
            if (notes.size == 1) {
                val note = notes.first()
                Text(
                    text = buildDormantNoteText(note, bullet = false),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
            } else {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    notes.forEach { note ->
                        Text(
                            text = buildDormantNoteText(note, bullet = true),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DormantValuesNote(message: String, modifier: Modifier = Modifier, label: String? = null) {
    if (message.isBlank()) return
    DormantValuesNote(
        notes = listOf(
            DormantNoteDto(
                scope = "setting",
                code = "",
                key = "",
                label = label.orEmpty(),
                message = message
            )
        ),
        modifier = modifier
    )
}

private fun buildDormantNoteText(note: DormantNoteDto, bullet: Boolean) = buildAnnotatedString {
    if (bullet) append("\u2022 ")
    if (note.label.isNotBlank()) {
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
            append("${note.label}: ")
        }
    }
    append(note.message)
}

@Composable
fun ErrorBanner(message: String, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.small
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = "Error"
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            if (onRetry != null) {
                TextButton(onClick = onRetry) {
                    Text("Retry", color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
    }
}

@Composable
fun HiddenStaffGatesBanner(onSignOut: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.medium
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = "Notice"
                )
                Text(
                    text = "Resident-only session",
                    style = MaterialTheme.typography.titleSmall
                )
            }
            Text(
                text = "You signed in with a social account, so your staff and admin gates are hidden in this " +
                    "session. Sign out and sign in with your password, passkey, or staff SSO to manage them.",
                style = MaterialTheme.typography.bodySmall
            )
            TextButton(
                onClick = onSignOut,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text("Sign out", color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
}

/**
 * Material 3 contained borderless search pill bar (`surfaceContainerHigh` lighter gray fill, no outline).
 */
@Composable
fun SearchPillBar(query: String, onQueryChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    val focusManager = LocalFocusManager.current
    TextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = {
            Text(
                text = placeholder,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Clear search"
                    )
                }
            }
        },
        singleLine = true,
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        modifier = modifier.fillMaxWidth()
    )
}

/**
 * M3 Expressive contained segmented credential list for displaying assigned access cards, clickers, and remotes.
 */
@Composable
fun AccessCredentialsSection(
    credentials: List<Pair<String, String>>, // (number, deviceLabel)
    modifier: Modifier = Modifier,
    onCopyNumber: ((String) -> Unit)? = null,
    title: String = "Access cards & remotes",
    topLevel: Boolean = false
) {
    if (credentials.isEmpty()) return
    val containerModifier = if (topLevel) {
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(16.dp)
    } else {
        modifier.fillMaxWidth()
    }
    AccessCredentialsContent(
        credentials = credentials,
        onCopyNumber = onCopyNumber,
        title = title,
        topLevel = topLevel,
        modifier = containerModifier
    )
}

@Composable
private fun AccessCredentialsContent(
    credentials: List<Pair<String, String>>,
    onCopyNumber: ((String) -> Unit)?,
    title: String,
    topLevel: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(if (topLevel) 12.dp else 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = if (topLevel) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge,
                color = if (topLevel) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            StatusPill(text = "${credentials.size}", tone = PillTone.PRIMARY)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            credentials.forEachIndexed { index, (number, deviceLabel) ->
                val topCorner = if (index == 0) 12.dp else 4.dp
                val bottomCorner = if (index == credentials.lastIndex) 12.dp else 4.dp
                val itemShape = RoundedCornerShape(
                    topStart = topCorner,
                    topEnd = topCorner,
                    bottomStart = bottomCorner,
                    bottomEnd = bottomCorner
                )
                val icon = when {
                    deviceLabel.contains("click", ignoreCase = true) ||
                        deviceLabel.contains("remote", ignoreCase = true) ||
                        deviceLabel.contains("trans", ignoreCase = true) -> Icons.Rounded.Sensors

                    deviceLabel.contains("key", ignoreCase = true) ||
                        deviceLabel.contains("fob", ignoreCase = true) -> Icons.Rounded.Key

                    else -> Icons.Rounded.CreditCard
                }
                val rowContent: @Composable () -> Unit = {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            shape = CircleShape,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "#${number.trimStart('0').ifEmpty { number }}",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum"
                                )
                            )
                            Text(
                                text = deviceLabel.ifBlank { "Access Card" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (onCopyNumber != null) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "Copy card number $number",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                if (onCopyNumber != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = itemShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        onClick = { onCopyNumber(number) },
                        content = rowContent
                    )
                } else {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = itemShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        content = rowContent
                    )
                }
            }
        }
    }
}

/**
 * Converts a 24-hour `"HH:MM"` string into a user-friendly 12-hour display string (e.g. `"07:00"` -> `"7:00 AM"`).
 * Returns blank or unrecognized input unchanged.
 */
fun formatTime12Hour(value24: String): String {
    val trimmed = value24.trim()
    if (trimmed.isEmpty()) return ""
    val parts = trimmed.split(":")
    val hour = parts.getOrNull(0)?.toIntOrNull() ?: return trimmed
    val minute = parts.getOrNull(1)?.toIntOrNull() ?: return trimmed
    if (hour !in 0..23 || minute !in 0..59) return trimmed
    val suffix = if (hour < 12) "AM" else "PM"
    val hour12 = when {
        hour == 0 -> 12
        hour > 12 -> hour - 12
        else -> hour
    }
    return "$hour12:${minute.toString().padStart(2, '0')} $suffix"
}

/**
 * Read-only tappable time field backed by Material 3 `TimePicker`.
 * Displays 12-hour AM/PM time to the user while storing and emitting 24-hour `"HH:MM"` (or `""`) for the gate.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePickerField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    allowClear: Boolean = true
) {
    var open by remember { mutableStateOf(false) }

    if (open) {
        val parts = value.split(":")
        val initHour = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 8
        val initMin = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
        val pickerState = rememberTimePickerState(
            initialHour = initHour,
            initialMinute = initMin,
            is24Hour = false
        )
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(label) },
            text = { TimePicker(state = pickerState) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val hh = pickerState.hour.toString().padStart(2, '0')
                        val mm = pickerState.minute.toString().padStart(2, '0')
                        onValueChange("$hh:$mm")
                        open = false
                    }
                ) { Text("OK") }
            },
            dismissButton = {
                Row {
                    if (allowClear && value.isNotBlank()) {
                        TextButton(onClick = {
                            onValueChange("")
                            open = false
                        }) { Text("Clear") }
                    }
                    TextButton(onClick = { open = false }) { Text("Cancel") }
                }
            }
        )
    }

    Box(modifier = modifier) {
        TextField(
            value = formatTime12Hour(value),
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = { Text(label) },
            placeholder = { Text("—") },
            trailingIcon = {
                Icon(Icons.Rounded.Schedule, contentDescription = "Pick $label")
            },
            modifier = Modifier.fillMaxWidth()
        )
        if (enabled) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clickable(role = Role.Button, onClickLabel = "Pick $label") { open = true }
            )
        }
    }
}

private val SHORT_MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
private val DAYS_IN_MONTH = listOf(31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)

/**
 * Read-only tappable holiday date field backed by a Month/Day selector dialog (stores `"M/D"` or `""`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MonthDayPickerField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    var open by remember { mutableStateOf(false) }

    if (open) {
        val parts = value.split("/")
        var selectedMonth by remember { mutableIntStateOf(parts.getOrNull(0)?.toIntOrNull()?.coerceIn(1, 12) ?: 1) }
        val maxDay = DAYS_IN_MONTH[selectedMonth - 1]
        var selectedDay by remember { mutableIntStateOf(parts.getOrNull(1)?.toIntOrNull()?.coerceIn(1, maxDay) ?: 1) }

        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(label) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Month", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SHORT_MONTHS.forEachIndexed { idx, name ->
                            val monthNum = idx + 1
                            FilterChip(
                                selected = selectedMonth == monthNum,
                                onClick = {
                                    selectedMonth = monthNum
                                    selectedDay = selectedDay.coerceAtMost(DAYS_IN_MONTH[idx])
                                },
                                label = { Text(name) }
                            )
                        }
                    }
                    Text("Day", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        (1..DAYS_IN_MONTH[selectedMonth - 1]).forEach { day ->
                            FilterChip(
                                selected = selectedDay == day,
                                onClick = { selectedDay = day },
                                label = { Text("$day") }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onValueChange("$selectedMonth/$selectedDay")
                    open = false
                }) { Text("OK") }
            },
            dismissButton = {
                Row {
                    if (value.isNotBlank()) {
                        TextButton(onClick = {
                            onValueChange("")
                            open = false
                        }) { Text("Clear") }
                    }
                    TextButton(onClick = { open = false }) { Text("Cancel") }
                }
            }
        )
    }

    Box(modifier = modifier) {
        TextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            placeholder = { Text("M/D") },
            trailingIcon = {
                Icon(Icons.Rounded.CalendarMonth, contentDescription = "Pick $label")
            },
            modifier = Modifier.fillMaxWidth()
        )
        if (enabled) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clickable(role = Role.Button, onClickLabel = "Pick $label") { open = true }
            )
        }
    }
}

/**
 * Unified Material 3 1.5.0 modal bottom sheet state that expands directly to full content height.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberExpandedModalSheetState(): SheetState = rememberBottomSheetState(
    initialValue = SheetValue.Hidden,
    enabledValues = EXPANDED_MODAL_SHEET_VALUES
)

/**
 * Gate connection type picker (DKS Cloud types plus the `network_tcp` / `rs232` direct links this
 * server enables) with the selected mode's description as supporting text.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnTypeDropdown(
    value: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    options: List<ConnTypeOption> = GateConnTypes.options
) {
    var expanded by remember { mutableStateOf(false) }
    val selected = GateConnTypes.optionFor(value)
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (enabled) expanded = !expanded },
        modifier = modifier
    ) {
        TextField(
            value = selected.label,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = { Text("Connection type") },
            supportingText = { Text(selected.description) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = enabled)
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    onClick = {
                        onSelect(option.id)
                        expanded = false
                    }
                )
            }
        }
    }
}

/**
 * Material 3 1.5.0 `SecureTextField` wrapper synced with String state, replacing deprecated
 * `PasswordVisualTransformation` / `VisualTransformation`.
 */
@Composable
fun PasswordOutlinedField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    visible: Boolean? = null,
    onToggleVisibility: (() -> Unit)? = null,
    showVisibilityToggle: Boolean = true,
    digitsOnly: Boolean = false,
    maxLength: Int? = null,
    imeAction: ImeAction = ImeAction.Default,
    onDone: (() -> Unit)? = null,
    autofillContentType: ContentType? = null
) {
    val state = remember { TextFieldState(initialText = value) }
    var localVisible by remember { mutableStateOf(false) }
    val isVisible = visible ?: localVisible
    val latestValue by rememberUpdatedState(value)
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val inputTransformation = remember(digitsOnly, maxLength) {
        if (!digitsOnly && maxLength == null) {
            null
        } else {
            InputTransformation {
                if (digitsOnly) {
                    val text = asCharSequence()
                    var i = text.length - 1
                    while (i >= 0) {
                        if (text[i] !in '0'..'9') {
                            delete(i, i + 1)
                        }
                        i--
                    }
                }
                if (maxLength != null && length > maxLength) {
                    delete(maxLength, length)
                }
            }
        }
    }

    SideEffect(value) {
        if (state.text.toString() != value) {
            state.setTextAndPlaceCursorAtEnd(value)
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { current ->
            if (current != latestValue) {
                latestOnValueChange(current)
            }
        }
    }

    SecureTextField(
        state = state,
        enabled = enabled,
        label = { Text(label) },
        inputTransformation = inputTransformation,
        textObfuscationMode = if (isVisible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (digitsOnly) KeyboardType.NumberPassword else KeyboardType.Password,
            autoCorrectEnabled = false,
            imeAction = imeAction
        ),
        onKeyboardAction = if (onDone != null) {
            { onDone() }
        } else {
            null
        },
        trailingIcon = if (showVisibilityToggle) {
            {
                IconButton(
                    onClick = {
                        if (onToggleVisibility != null) onToggleVisibility() else localVisible = !localVisible
                    }
                ) {
                    Icon(
                        imageVector = if (isVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (isVisible) "Hide password" else "Show password"
                    )
                }
            }
        } else {
            null
        },
        modifier = if (autofillContentType != null) {
            modifier.semantics { contentType = autofillContentType }
        } else {
            modifier
        }
    )
}

@Composable
fun FullScreenLoading(modifier: Modifier = Modifier, label: String = "Loading…") {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator()
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private val BRANDING_PATH_RE = Regex("^/api/branding/[0-9a-fA-F]{32}$")

/**
 * Resolves a relative `/api/branding/<token>` path against [serverUrl].
 * Strictly rejects blank inputs, external/absolute URLs, path traversal, credentials, and query/fragment injection.
 */
fun resolveBrandingImageUrl(serverUrl: String, logoUrl: String?): String? {
    val rawBase = serverUrl.trim().trimEnd('/')
    if (rawBase.isEmpty()) return null
    val parsedBase = rawBase.toHttpUrlOrNull() ?: return null
    if (parsedBase.host.isBlank() || parsedBase.encodedQuery != null || parsedBase.encodedFragment != null) return null
    if (parsedBase.username.isNotEmpty() || parsedBase.password.isNotEmpty()) return null
    val rawPath = logoUrl?.trim().orEmpty()
    if (!BRANDING_PATH_RE.matches(rawPath)) return null
    return "$rawBase$rawPath"
}

enum class BrandSurface {
    COMPACT,
    HERO
}

data class ResolvedBrandAsset(val url: String?, val isBanner: Boolean)

data class GateBrandingState(
    val logoUrl: String? = null,
    val logoDarkUrl: String? = null,
    val bannerUrl: String? = null,
    val bannerDarkUrl: String? = null,
    val logoMode: String = "with_name",
    val logoSlug: String? = null
)

data class DirectSignInContext(
    val hideHubSlug: Boolean,
    val customDomainWebUrl: String?,
    val customDomainOpenAppUrl: String?,
    val hubBaseOrigin: String?,
    val hubSlugWebUrl: String?,
    val hubSlugOpenAppUrl: String?
)

/**
 * Selects the best branding asset for [surface], [isDark] mode, and [logoMode] with graceful
 * light/dark and icon/banner cross-fallbacks (Branding v2 Option A):
 * - Banner-first ([BrandSurface.HERO] or `logoMode == "replace_name"`):
 *   dark -> bannerDark -> banner -> iconDark -> icon;
 *   light -> banner -> icon -> bannerDark -> iconDark.
 * - Icon-first ([BrandSurface.COMPACT] with `logoMode != "replace_name"`):
 *   dark -> iconDark -> icon -> bannerDark -> banner;
 *   light -> icon -> banner -> iconDark -> bannerDark.
 */
fun resolveBrandAsset(
    surface: BrandSurface,
    isDark: Boolean,
    logoUrl: String? = null,
    logoDarkUrl: String? = null,
    bannerUrl: String? = null,
    bannerDarkUrl: String? = null,
    logoMode: String = "with_name"
): ResolvedBrandAsset {
    val icon = logoUrl?.trim()?.takeIf { it.isNotEmpty() }
    val iconDark = logoDarkUrl?.trim()?.takeIf { it.isNotEmpty() }
    val banner = bannerUrl?.trim()?.takeIf { it.isNotEmpty() }
    val bannerDark = bannerDarkUrl?.trim()?.takeIf { it.isNotEmpty() }

    val preferBanner = surface == BrandSurface.HERO || logoMode == "replace_name"
    val candidates: List<Pair<String?, Boolean>> = if (preferBanner) {
        if (isDark) {
            listOf(
                bannerDark to true,
                banner to true,
                iconDark to false,
                icon to false
            )
        } else {
            listOf(
                banner to true,
                icon to false,
                bannerDark to true,
                iconDark to false
            )
        }
    } else {
        if (isDark) {
            listOf(
                iconDark to false,
                icon to false,
                bannerDark to true,
                banner to true
            )
        } else {
            listOf(
                icon to false,
                banner to true,
                iconDark to false,
                bannerDark to true
            )
        }
    }
    val chosen = candidates.firstOrNull { !it.first.isNullOrBlank() }
    return if (chosen != null) {
        ResolvedBrandAsset(url = chosen.first, isBanner = chosen.second)
    } else {
        ResolvedBrandAsset(url = null, isBanner = false)
    }
}

/**
 * Returns whether the gate's text name should be rendered.
 * Always hides the text name whenever a banner is shown ([isBanner] == true) or when
 * [logoMode] is `"replace_name"`, and always shows it when no logo is shown ([showLogo] == false).
 */
fun shouldShowGateName(showLogo: Boolean, isBanner: Boolean, logoMode: String): Boolean =
    !showLogo || (!isBanner && logoMode != "replace_name")

/**
 * Computes direct sign-in link visibility and URLs for a gate:
 * - Hides hub `/?gate=` slug UI when a verified [customDomain] exists and [verifiedGateCount] <= 1.
 * - Anchors `/?gate=` and `/open-app?gate=` strictly to [hubOrigin] (falling back to
 *   [fallbackServerUrl] only when no custom domain is configured; never to [customDomain]).
 */
fun resolveDirectSignInContext(
    customDomain: String?,
    hubOrigin: String?,
    fallbackServerUrl: String,
    verifiedGateCount: Int,
    slug: String?
): DirectSignInContext {
    val cleanDomain = customDomain?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
    val hideHubSlug = cleanDomain != null && verifiedGateCount <= 1
    val customDomainWebUrl = cleanDomain?.let { "https://$it" }
    val customDomainOpenAppUrl = cleanDomain?.let { "https://$it/open-app" }
    val cleanHubOrigin = hubOrigin?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
    val cleanFallback = fallbackServerUrl.trim().trimEnd('/').takeIf { it.isNotEmpty() }
    val hubBaseOrigin = cleanHubOrigin ?: if (cleanDomain == null) cleanFallback else null
    val cleanSlug = slug?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    val canBuildHubSlug = !hideHubSlug && hubBaseOrigin != null && cleanSlug != null
    val hubSlugWebUrl = if (canBuildHubSlug) "$hubBaseOrigin/?gate=$cleanSlug" else null
    val hubSlugOpenAppUrl = if (canBuildHubSlug) "$hubBaseOrigin/open-app?gate=$cleanSlug" else null
    return DirectSignInContext(
        hideHubSlug = hideHubSlug,
        customDomainWebUrl = customDomainWebUrl,
        customDomainOpenAppUrl = customDomainOpenAppUrl,
        hubBaseOrigin = hubBaseOrigin,
        hubSlugWebUrl = hubSlugWebUrl,
        hubSlugOpenAppUrl = hubSlugOpenAppUrl
    )
}

/**
 * Renders a gate's custom icon or banner alongside or replacing its [siteName], picking the
 * appropriate light/dark asset for [surface] with silent fallback to plain text when no asset is
 * configured or image loading fails.
 */
@Composable
fun GateBrandTitle(
    siteName: String,
    serverUrl: String,
    logoUrl: String?,
    modifier: Modifier = Modifier,
    logoDarkUrl: String? = null,
    bannerUrl: String? = null,
    bannerDarkUrl: String? = null,
    logoMode: String = "with_name",
    surface: BrandSurface = BrandSurface.COMPACT,
    forceDark: Boolean? = null,
    maxHeight: Dp = 32.dp,
    maxWidth: Dp = 150.dp,
    textStyle: TextStyle = MaterialTheme.typography.titleMedium
) {
    val isDark = forceDark ?: (MaterialTheme.colorScheme.surface.luminance() < 0.5f)
    val resolved = remember(
        serverUrl,
        isDark,
        surface,
        logoMode,
        logoUrl,
        logoDarkUrl,
        bannerUrl,
        bannerDarkUrl
    ) {
        resolveBrandAsset(
            surface = surface,
            isDark = isDark,
            logoUrl = resolveBrandingImageUrl(serverUrl, logoUrl),
            logoDarkUrl = resolveBrandingImageUrl(serverUrl, logoDarkUrl),
            bannerUrl = resolveBrandingImageUrl(serverUrl, bannerUrl),
            bannerDarkUrl = resolveBrandingImageUrl(serverUrl, bannerDarkUrl),
            logoMode = logoMode
        )
    }
    val resolvedUrl = resolved.url
    var loadFailed by remember(resolvedUrl) { mutableStateOf(false) }
    var loaded by remember(resolvedUrl) { mutableStateOf(false) }

    val showLogo = resolvedUrl != null && !loadFailed
    val showName = shouldShowGateName(
        showLogo = showLogo,
        isBanner = resolved.isBanner,
        logoMode = logoMode
    )

    if (!showLogo) {
        Text(
            text = siteName,
            style = textStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier
        )
        return
    }

    val effectiveMaxHeight = if (resolved.isBanner && surface == BrandSurface.HERO) {
        maxOf(maxHeight, 52.dp)
    } else {
        maxHeight
    }
    val effectiveMaxWidth = when {
        resolved.isBanner && surface == BrandSurface.HERO -> maxOf(maxWidth, 280.dp)
        resolved.isBanner -> maxOf(maxWidth, 160.dp)
        else -> maxWidth
    }
    val density = LocalDensity.current
    val targetWidthPx = with(density) { effectiveMaxWidth.toPx().roundToInt().coerceAtLeast(1) }
    val targetHeightPx = with(density) { effectiveMaxHeight.toPx().roundToInt().coerceAtLeast(1) }
    val context = LocalContext.current
    val request = remember(context, resolvedUrl, targetWidthPx, targetHeightPx) {
        ImageRequest.Builder(context)
            .data(resolvedUrl)
            .size(Size(targetWidthPx, targetHeightPx))
            .crossfade(true)
            .build()
    }

    if (!showName) {
        Box(
            modifier = modifier,
            contentAlignment = if (surface == BrandSurface.HERO) Alignment.Center else Alignment.CenterStart
        ) {
            if (!loaded) {
                Text(
                    text = siteName,
                    style = textStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            AsyncImage(
                model = request,
                contentDescription = siteName,
                contentScale = ContentScale.Fit,
                onSuccess = { loaded = true },
                onError = { loadFailed = true },
                modifier = Modifier
                    .heightIn(max = effectiveMaxHeight)
                    .widthIn(max = effectiveMaxWidth)
            )
        }
    } else {
        Row(
            modifier = modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (loaded) 8.dp else 0.dp)
        ) {
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                onSuccess = { loaded = true },
                onError = { loadFailed = true },
                modifier = Modifier
                    .heightIn(max = effectiveMaxHeight)
                    .widthIn(max = effectiveMaxWidth)
            )
            Text(
                text = siteName,
                style = textStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
