package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActionScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentRecomposeScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.sp
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.LocalThemeMetrics

/**
 * The app's outlined text field (#3107). Same parameters as the Material 3
 * `OutlinedTextField(value: String, …)` overload, but the container draws the
 * outline at the theme's `borderWidth` (unfocused) / `focusRingWidth` (focused)
 * from [LocalThemeMetrics], so the high-contrast tier's thicker strokes reach
 * every field. Raw `OutlinedTextField(` calls are banned by
 * `NoRawOutlinedTextFieldTest`.
 *
 * [secure] makes it a password field: the text is always masked, cannot be copied out, and the
 * keyboard is a password keyboard unless [keyboardOptions] names another type. A secure field is
 * always single line.
 */
@Suppress("LongParameterList")
@Composable
fun ThemedOutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    secure: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape = OutlinedTextFieldDefaults.shape,
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors()
) {
    val metrics = LocalThemeMetrics.current
    val density = LocalDensity.current
    // M3 reserves half the minimised label's line height above a labelled field (it scales with the
    // font scale, so a fixed dp would shift every golden at 2.0x).
    val labelLineHeight = MaterialTheme.typography.bodySmall.lineHeight.takeIf { it.isSp } ?: 16.sp
    val labelTopPadding = with(density) { labelLineHeight.toDp() / 2 }
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val invalidInput = stringResource(R.string.text_field_invalid_input)
    val textColor = textStyle.color.takeOrElse {
        when {
            !enabled -> colors.disabledTextColor
            isError -> colors.errorTextColor
            focused -> colors.focusedTextColor
            else -> colors.unfocusedTextColor
        }
    }
    val mergedStyle = textStyle.merge(TextStyle(color = textColor))

    // The field owns a TextFieldState while the caller owns [value]. Deliberately not saveable: a
    // password must not reach the saved instance state. The cursor starts at the front, as it did
    // with the value-based field.
    val state = remember { TextFieldState(value, TextRange.Zero) }
    val scope = currentRecomposeScope
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val report = remember {
        InputTransformation {
            val typed = asCharSequence().toString()
            if (typed != originalText.toString()) {
                latestOnValueChange(typed)
                // Recompose even if the caller kept the old value, so the edit is undone below.
                scope.invalidate()
            }
        }
    }
    SideEffect { state.show(value) }

    val lineLimits = if (singleLine || secure) {
        TextFieldLineLimits.SingleLine
    } else {
        TextFieldLineLimits.MultiLine(minLines, maxLines)
    }
    val fieldModifier = modifier
        .then(
            if (label != null) {
                // As M3: the semantics node starts above the label's reserved space.
                Modifier.semantics(mergeDescendants = true) {}.padding(top = labelTopPadding)
            } else {
                Modifier
            }
        )
        .semantics { if (isError) error(invalidInput) }
        .then(if (secure) Modifier.maskedText(state.text.length) else Modifier)
        .defaultMinSize(
            minWidth = OutlinedTextFieldDefaults.MinWidth,
            minHeight = OutlinedTextFieldDefaults.MinHeight
        )
    val cursorBrush = SolidColor(if (isError) colors.errorCursorColor else colors.cursorColor)
    val onKeyboardAction = keyboardActions.handlerFor(keyboardOptions.imeAction)
    val decorator = OutlinedTextFieldDefaults.decorator(
        state = state,
        enabled = enabled,
        lineLimits = lineLimits,
        outputTransformation = null,
        interactionSource = source,
        label = label?.let { content -> { content() } },
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        prefix = prefix,
        suffix = suffix,
        supportingText = supportingText,
        isError = isError,
        colors = colors,
        container = {
            OutlinedTextFieldDefaults.Container(
                enabled = enabled,
                isError = isError,
                interactionSource = source,
                colors = colors,
                shape = shape,
                focusedBorderThickness = metrics.focusRingWidth,
                unfocusedBorderThickness = metrics.borderWidth
            )
        }
    )
    if (secure) {
        BasicSecureTextField(
            state = state,
            modifier = fieldModifier,
            enabled = enabled,
            readOnly = readOnly,
            inputTransformation = report,
            textStyle = mergedStyle,
            keyboardOptions = keyboardOptions.asPassword(),
            onKeyboardAction = onKeyboardAction,
            interactionSource = source,
            cursorBrush = cursorBrush,
            decorator = decorator,
            textObfuscationMode = TextObfuscationMode.Hidden
        )
    } else {
        BasicTextField(
            state = state,
            modifier = fieldModifier,
            enabled = enabled,
            readOnly = readOnly,
            inputTransformation = report,
            textStyle = mergedStyle,
            keyboardOptions = keyboardOptions,
            onKeyboardAction = onKeyboardAction,
            lineLimits = lineLimits,
            interactionSource = source,
            cursorBrush = cursorBrush,
            decorator = decorator
        )
    }
}

/**
 * `BasicSecureTextField` masks what is drawn but hands accessibility services the typed text, only
 * flagged as a password. Report the mask instead, as `EditText` and the value-based field do.
 */
private fun Modifier.maskedText(length: Int): Modifier =
    semantics { editableText = AnnotatedString(MASK.repeat(length)) }

private const val MASK = "\u2022"

/** Replaces only the part that differs, so the cursor stays put around an edit by the caller. */
private fun TextFieldState.show(value: String) {
    val current = text.toString()
    if (current == value) return
    val start = current.commonPrefixWith(value).length
    val end = current.substring(start).commonSuffixWith(value.substring(start)).length
    edit { replace(start, current.length - end, value.substring(start, value.length - end)) }
}

/** The caller's [KeyboardActions] entry for [imeAction], or null to keep the platform default. */
private fun KeyboardActions.handlerFor(imeAction: ImeAction): KeyboardActionHandler? {
    val action = when (imeAction) {
        ImeAction.Done -> onDone
        ImeAction.Go -> onGo
        ImeAction.Next -> onNext
        ImeAction.Previous -> onPrevious
        ImeAction.Search -> onSearch
        ImeAction.Send -> onSend
        else -> null
    } ?: return null
    return KeyboardActionHandler { performDefault ->
        val actionScope = object : KeyboardActionScope {
            override fun defaultKeyboardAction(imeAction: ImeAction) = performDefault()
        }
        actionScope.action()
    }
}

private fun KeyboardOptions.asPassword(): KeyboardOptions {
    val unspecified = keyboardType == KeyboardType.Unspecified
    return copy(
        autoCorrectEnabled = false,
        keyboardType = if (unspecified) KeyboardType.Password else keyboardType
    )
}
