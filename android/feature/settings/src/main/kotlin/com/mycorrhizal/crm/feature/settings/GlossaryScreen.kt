package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.R

private data class GlossaryEntry(val term: Int, val expansion: Int)

/**
 * Issue #3236: Android has no `<abbr>` element, so the explanations for the
 * abbreviations used across Settings, Data and Import live in one place,
 * reachable from Settings > About. The web app wraps each first use in
 * `<abbr title>`; this is the native equivalent of that explanation.
 */
@Composable
fun GlossaryScreen(onBack: () -> Unit) {
    SettingsScaffold(
        title = stringResource(R.string.settings_about_glossary),
        onBack = onBack
    ) { padding ->
        GlossaryContent(modifier = padding)
    }
}

@Composable
fun GlossaryContent(modifier: Modifier = Modifier) {
    val entries = listOf(
        GlossaryEntry(R.string.glossary_term_carddav, R.string.glossary_carddav),
        GlossaryEntry(R.string.glossary_term_caldav, R.string.glossary_caldav),
        GlossaryEntry(R.string.glossary_term_api, R.string.glossary_api),
        GlossaryEntry(R.string.glossary_term_csv, R.string.glossary_csv),
        GlossaryEntry(R.string.glossary_term_vcf, R.string.glossary_vcf),
        GlossaryEntry(R.string.glossary_term_vcard, R.string.glossary_vcard),
        GlossaryEntry(R.string.glossary_term_json, R.string.glossary_json),
        GlossaryEntry(R.string.glossary_term_oidc, R.string.glossary_oidc)
    )
    LazyColumn(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        items(entries) { entry ->
            Text(
                text = stringResource(
                    R.string.glossary_entry,
                    stringResource(entry.term),
                    stringResource(entry.expansion)
                ),
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }
    }
}
