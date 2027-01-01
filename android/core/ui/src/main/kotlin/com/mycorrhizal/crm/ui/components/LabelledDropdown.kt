package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.LocalThemeMetrics

/**
 * Issue #1773: the one select control for forms. A read-only outlined field with a
 * visible [label] and a trailing arrow, opening an `ExposedDropdownMenu` — the
 * relationship dialog's shape. It replaces the bare full-width `OutlinedButton` +
 * `DropdownMenu` pickers that showed only the current value ("Idea", "Normal")
 * with no field name and no arrow.
 *
 * TalkBack hears "<label>, <value>, drop-down list": the anchor's content
 * description carries both, and its role is [Role.DropdownList].
 *
 * [valueText] is what the closed field shows (the selected option's label, or a
 * placeholder such as "None"). A disabled field shows the same text greyed out. [errorText]
 * marks the field invalid and shows the message under it.
 */
// The caller's modifier belongs on the interactive anchor Box (the root-most
// layout that carries the test tag, drop-down role, description and focus),
// not on ExposedDropdownMenuBox: moving it to the wrapper would split the tag
// from the accessible node and break TalkBack/tests.
@Suppress("Compose:ModifierNotUsedAtRoot")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> LabelledDropdown(
    label: String,
    valueText: String,
    options: List<DropdownOption<T>>,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    // What a screen reader says for the field; defaults to the visible [label]. A caller with a
    // short visible label can name the item here ("Role for Acme").
    accessibleLabel: String = label,
    // A validation message: the field draws its error outline and shows the text under it, and
    // a screen reader hears it as the field's error. A non-null blank string marks the field
    // invalid without text of its own (its pair carries the message).
    errorText: String? = null,
    // Neutral guidance shown under the field while there is no [errorText].
    helperText: String? = null
) {
    var expanded by remember { mutableStateOf(false) }
    val metrics = LocalThemeMetrics.current
    val interactionSource = remember { MutableInteractionSource() }
    val open = expanded && enabled
    // The outlined box without the supporting text under it, for the focus ring (#4015).
    val fieldHeight = remember { mutableIntStateOf(0) }
    // The error wins; a blank error marks the field invalid but speaks through its pair.
    val supportingMessage = when {
        errorText == null -> helperText
        else -> errorText.takeIf { it.isNotBlank() }
    }
    val selectedIcon = options.firstOrNull { it.label == valueText }?.leadingIcon
    ExposedDropdownMenuBox(
        expanded = open,
        onExpandedChange = { expanded = it && enabled },
        modifier = Modifier.fillMaxWidth()
    ) {
        // Review of #1773: the anchor is NOT an OutlinedTextField. A read-only text
        // field is still an EditText to accessibility services, and the description
        // set on its modifier landed on a second, non-actionable node, so TalkBack
        // met "Status, Idea" and then a separate "Idea, edit box" (seen in a
        // uiautomator dump on the emulator). Same build as ContactListScreen's circle
        // filter (#209): one merged Box node carrying the menu-anchor click, the
        // drop-down role and the "<label>, <value>" description, with the outlined
        // chrome drawn by OutlinedTextFieldDefaults.DecorationBox and the value by a
        // plain Text, which also ellipsizes a long value instead of clipping it.
        Box(
            modifier = modifier
                .fillMaxWidth()
                // OutlinedTextField reserves this room for its floating label; the
                // decoration box does not, so a dropdown first in a scrolling dialog
                // had its label clipped (seen on the emulator in New preference).
                .padding(top = 8.dp)
                // Typed anchor (the no-argument overload is deprecated): read-only, so
                // tap, Enter/Space and D-pad centre open the menu, and a disabled
                // field is not expandable from the keyboard either.
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled)
                // The text field used to supply focus; a Box needs it explicitly
                // for keyboard / D-pad users to reach the anchor at all.
                .focusRing(fieldHeight)
                .focusable(enabled)
                .semantics(mergeDescendants = true) {
                    role = Role.DropdownList
                    contentDescription = "$accessibleLabel, $valueText"
                    errorText?.takeIf { it.isNotBlank() }?.let { error(it) }
                    if (!enabled) disabled()
                },
            // The decoration box sizes to its content; stretch it to the field width
            // (seen on the emulator: the outline hugged "Idea" instead of the row).
            propagateMinConstraints = true
        ) {
            // Only tells the decoration whether the field is empty; the value is drawn below.
            val decorationState = remember(valueText) { TextFieldState(valueText) }
            OutlinedTextFieldDefaults.decorator(
                state = decorationState,
                enabled = enabled,
                lineLimits = TextFieldLineLimits.SingleLine,
                outputTransformation = null,
                interactionSource = interactionSource,
                label = { Text(label) },
                leadingIcon = selectedIcon?.let { vector ->
                    {
                        Icon(
                            vector,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp).testTag("dropdown-selected-icon")
                        )
                    }
                },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
                isError = errorText != null,
                supportingText = supportingMessage?.let { { Text(it) } },
                container = {
                    OutlinedTextFieldDefaults.Container(
                        modifier = Modifier.onSizeChanged { fieldHeight.intValue = it.height },
                        enabled = enabled,
                        isError = errorText != null,
                        interactionSource = interactionSource,
                        colors = OutlinedTextFieldDefaults.colors(),
                        shape = OutlinedTextFieldDefaults.shape,
                        focusedBorderThickness = metrics.focusRingWidth,
                        unfocusedBorderThickness = metrics.borderWidth
                    )
                }
            ).Decoration {
                Text(
                    text = valueText,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        ExposedDropdownMenu(expanded = open, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                option.sectionHeader?.let { header ->
                    Text(
                        text = header,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                DropdownMenuItem(
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            option.leadingIcon?.let { vector ->
                                Icon(
                                    vector,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(24.dp)
                                        .testTag("dropdown-option-icon-${option.label}")
                                )
                            }
                            Text(option.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelect(option.value)
                    },
                    modifier = Modifier.menuItemFocusRing()
                )
            }
        }
    }
}

/** Material's disabled-content opacity. */
private const val DISABLED_ALPHA = 0.38f
