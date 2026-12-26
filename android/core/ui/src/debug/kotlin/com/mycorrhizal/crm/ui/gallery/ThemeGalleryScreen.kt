package com.mycorrhizal.crm.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.avatar.InitialsAvatar
import com.mycorrhizal.crm.ui.avatar.avatarPaletteIndex
import com.mycorrhizal.crm.ui.components.AppCard
import com.mycorrhizal.crm.ui.components.FocusRingControl
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.theme.LocalWarningColors
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme

/**
 * Internal, debug-only gallery of Material 3 elements under one theme and mode (#3055),
 * so a theme can be judged at a glance. Static sample data only; never in a release build.
 * Every interactive element carries a label (ThemeGalleryScreenTest).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeGalleryScreen(themeId: String, darkTheme: Boolean) {
    MycorrhizalTheme(themeId = themeId, darkTheme = darkTheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
                    .testTag(GALLERY_TAG),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                Text(
                    "Theme gallery: $themeId / ${if (darkTheme) "dark" else "light"}",
                    style = MaterialTheme.typography.titleLarge
                )
                TypographySection()
                ButtonsSection()
                FormsSection()
                ChipsSection()
                CardsSection()
                ListsSection()
                AvatarsSection()
                NavigationSection()
                FeedbackSection()
                StatusRolesSection()
            }
        }
    }
}

const val GALLERY_TAG = "theme_gallery"

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() }
    )
}

@Composable
private fun TypographySection() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Typography")
        Text("Headline small", style = MaterialTheme.typography.headlineSmall)
        Text("Title medium", style = MaterialTheme.typography.titleMedium)
        Text(
            "Body large: the quick brown fox jumps over the lazy dog.",
            style = MaterialTheme.typography.bodyLarge
        )
        Text(
            "Body medium secondary",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text("Label small", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ButtonsSection() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Buttons")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(onClick = {}, modifier = Modifier.buttonFocusRing()) { Text("Filled") }
            FilledTonalButton(onClick = {}, modifier = Modifier.buttonFocusRing()) { Text("Tonal") }
            ElevatedButton(onClick = {}, modifier = Modifier.buttonFocusRing()) { Text("Elevated") }
            OutlinedButton(onClick = {}, modifier = Modifier.buttonFocusRing()) { Text("Outlined") }
            TextButton(onClick = {}, modifier = Modifier.buttonFocusRing()) { Text("Text") }
            Button(
                onClick = {},
                enabled = false,
                modifier = Modifier.buttonFocusRing()
            ) { Text("Disabled") }
        }
    }
}

@Composable
private fun FormsSection() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Form controls")
        var text by remember { mutableStateOf("Ada Lovelace") }
        ThemedOutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Name") },
            modifier = Modifier.fillMaxWidth()
        )
        ThemedOutlinedTextField(
            value = "Not an email",
            onValueChange = {},
            label = { Text("With error") },
            isError = true,
            supportingText = { Text("Enter a valid email address") },
            modifier = Modifier.fillMaxWidth()
        )
        ThemedOutlinedTextField(
            value = "Read only",
            onValueChange = {},
            label = { Text("Disabled") },
            enabled = false,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Checkbox(
                checked = true,
                onCheckedChange = {},
                modifier = Modifier.semantics { contentDescription = "Checked sample" }.focusRing(
                    FocusRingControl.CHECKBOX
                )
            )
            Checkbox(
                checked = false,
                onCheckedChange = {},
                modifier = Modifier.semantics { contentDescription = "Unchecked sample" }.focusRing(
                    FocusRingControl.CHECKBOX
                )
            )
            RadioButton(
                selected = true,
                onClick = {},
                modifier = Modifier.semantics { contentDescription = "Selected radio sample" }.focusRing(
                    FocusRingControl.RADIO_BUTTON
                )
            )
            RadioButton(
                selected = false,
                onClick = {},
                modifier = Modifier.semantics { contentDescription = "Unselected radio sample" }.focusRing(
                    FocusRingControl.RADIO_BUTTON
                )
            )
            Switch(
                checked = true,
                onCheckedChange = {},
                modifier = Modifier.semantics { contentDescription = "Switch on sample" }.focusRing(
                    FocusRingControl.SWITCH
                )
            )
            Switch(
                checked = false,
                onCheckedChange = {},
                modifier = Modifier.semantics { contentDescription = "Switch off sample" }.focusRing(
                    FocusRingControl.SWITCH
                )
            )
        }
        var slider by remember { mutableFloatStateOf(0.4f) }
        Slider(
            value = slider,
            onValueChange = { slider = it },
            modifier = Modifier.semantics { contentDescription = "Slider sample" }.focusRing()
        )
    }
}

@Composable
private fun ChipsSection() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Chips")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AssistChip(onClick = {}, label = { Text("Assist") }, modifier = Modifier.focusRing())
            FilterChip(
                selected = true,
                onClick = {},
                label = { Text("Selected") },
                modifier = Modifier.focusRing()
            )
            FilterChip(
                selected = false,
                onClick = {},
                label = { Text("Unselected") },
                modifier = Modifier.focusRing()
            )
        }
    }
}

@Composable
private fun CardsSection() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Cards")
        AppCard(
            modifier = Modifier.fillMaxWidth()
        ) { Text("Card on surfaceContainerLow", modifier = Modifier.padding(16.dp)) }
        AppCard(
            modifier = Modifier.fillMaxWidth()
        ) { Text("Elevated card", modifier = Modifier.padding(16.dp)) }
        AppCard(
            modifier = Modifier.fillMaxWidth()
        ) { Text("Outlined card (outlineVariant)", modifier = Modifier.padding(16.dp)) }
    }
}

@Composable
private fun ListsSection() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Lists")
        Column {
            ListItem(
                headlineContent = { Text("Alice Johnson") },
                supportingContent = { Text("alice@example.com") }
            )
            HorizontalDivider()
            ListItem(
                headlineContent = { Text("Bob Smith") },
                supportingContent = { Text("bob@example.com") }
            )
        }
    }
}

@Composable
private fun AvatarsSection() {
    val people = listOf("AL", "MB", "C", "JD", "RK", "SO", "TN", "WP")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Avatars")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // One per palette slot, seeded by index so every fill is on screen.
            people.forEachIndexed { slot, initials ->
                InitialsAvatar(
                    initials = initials,
                    seed = paletteSeedFor(slot),
                    size = 36.dp
                )
            }
        }
    }
}

/** A seed whose [avatarPaletteIndex] is [slot], so the gallery shows each fill once. */
private fun paletteSeedFor(slot: Int): String =
    generateSequence(0) { it + 1 }.map { it.toString() }.first { avatarPaletteIndex(it) == slot }

@Composable
private fun NavigationSection() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Tabs and navigation")
        var tab by remember { mutableIntStateOf(0) }
        PrimaryTabRow(selectedTabIndex = tab) {
            listOf("Overview", "Notes", "Activities").forEachIndexed { i, label ->
                Tab(
                    selected = tab == i,
                    onClick = { tab = i },
                    text = { Text(label) },
                    modifier = Modifier.focusRing(placement = FocusRingPlacement.Inside)
                )
            }
        }
        NavigationBar {
            NavigationBarItem(
                selected = true,
                onClick = {},
                icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                label = { Text("Home") },
                modifier = Modifier.focusRing(placement = FocusRingPlacement.Inside)
            )
            NavigationBarItem(
                selected = false,
                onClick = {},
                icon = { Icon(Icons.Filled.Person, contentDescription = null) },
                label = { Text("Contacts") },
                modifier = Modifier.focusRing(placement = FocusRingPlacement.Inside)
            )
            NavigationBarItem(
                selected = false,
                onClick = {},
                icon = { Icon(Icons.Filled.Favorite, contentDescription = null) },
                label = { Text("Favourites") },
                modifier = Modifier.focusRing(placement = FocusRingPlacement.Inside)
            )
        }
    }
}

@Composable
private fun FeedbackSection() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Dialog, snackbar and progress")
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Delete contact?", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "You can undo this from the trash.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {}, modifier = Modifier.buttonFocusRing()) { Text("Cancel") }
                    Button(onClick = {}, modifier = Modifier.buttonFocusRing()) { Text("Delete") }
                }
            }
        }
        Snackbar(
            action = {
                // The same action colour SnackbarHost gives a real snackbar (the themed inversePrimary); a bare
                // TextButton would use primary, which is unreadable on the inverse surface.
                TextButton(
                    onClick = {},
                    modifier = Modifier.buttonFocusRing(),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = SnackbarDefaults.actionColor
                    )
                ) { Text("Undo") }
            }
        ) { Text("Contact saved") }
        LinearProgressIndicator(progress = { 0.6f }, modifier = Modifier.fillMaxWidth())
        CircularProgressIndicator()
    }
}

@Composable
private fun StatusRolesSection() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Status roles")
        val warning = LocalWarningColors.current
        val scheme = MaterialTheme.colorScheme
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Swatch("primary", scheme.primary, scheme.onPrimary)
            Swatch("secondary", scheme.secondary, scheme.onSecondary)
            Swatch("success", scheme.tertiary, scheme.onTertiary)
            Swatch("error", scheme.error, scheme.onError)
            Swatch("warning", warning.container, warning.onContainer)
            Swatch("warning border", warning.foreground, scheme.surface)
        }
    }
}

@Composable
private fun Swatch(name: String, container: Color, content: Color) {
    Box(
        modifier = Modifier.background(container).size(width = 110.dp, height = 48.dp).padding(8.dp)
    ) {
        Text(name, color = content, style = MaterialTheme.typography.labelMedium)
    }
}
