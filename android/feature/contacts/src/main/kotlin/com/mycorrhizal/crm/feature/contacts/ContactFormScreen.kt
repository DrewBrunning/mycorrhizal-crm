package com.mycorrhizal.crm.feature.contacts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.ContactFieldKey
import com.mycorrhizal.crm.model.network.Email
import com.mycorrhizal.crm.model.network.Phone
import com.mycorrhizal.crm.model.util.DateFieldMode
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AddressEditor
import com.mycorrhizal.crm.ui.components.AddressGeocodeState
import com.mycorrhizal.crm.ui.components.AutofillOutlinedTextField
import com.mycorrhizal.crm.ui.components.DateField
import com.mycorrhizal.crm.ui.components.EmailSpec
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.FormScaffold
import com.mycorrhizal.crm.ui.components.LinkAwareOnlineServiceSpec
import com.mycorrhizal.crm.ui.components.LinkSpec
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.MultiValueEditor
import com.mycorrhizal.crm.ui.components.OnlineServiceSpec
import com.mycorrhizal.crm.ui.components.PhoneSpec
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.WriteConflictDialog
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.menuItemFocusRing
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.theme.MycorrhizalFonts

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactFormScreen(
    onSaved: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ContactFormViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val currentOnSaved = rememberUpdatedState(onSaved)
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(events) {
        if (events is ContactFormEvent.Saved) {
            viewModel.onSaveShown()
            currentOnSaved.value()
        }
    }

    FormScaffold(
        modifier = modifier,
        title = if (state.isEdit) {
            stringResource(
                R.string.contact_edit_title
            )
        } else {
            stringResource(R.string.contact_new)
        },
        onBack = onBack,
        saveLabel = if (state.isEdit) {
            stringResource(
                R.string.contact_save
            )
        } else {
            stringResource(R.string.contact_create)
        },
        isSaving = state.isSaving,
        onSave = viewModel::save,
        snackbarHostState = snackbarHostState,
        showSaveBar = !state.isLoading,
        isDirty = state.isDirty,
        entityLabel = stringResource(R.string.entity_contact)
    ) { padding ->
        when {
            state.isLoading -> LoadingSkeleton()

            else -> ContactFormContent(
                modifier = Modifier.padding(padding),
                state = state,
                onGivenNameChange = viewModel::onGivenNameChange,
                onSurnameChange = viewModel::onSurnameChange,
                onPrefixChange = viewModel::onPrefixChange,
                onMiddleNameChange = viewModel::onMiddleNameChange,
                onSuffixChange = viewModel::onSuffixChange,
                onNicknameChange = viewModel::onNicknameChange,
                onKindChange = viewModel::onKindChange,
                onCardKindChange = viewModel::onCardKindChange,
                onAmbientChange = viewModel::onAmbientChange,
                onLanguageChange = viewModel::onLanguageChange,
                onEmailsChange = viewModel::onEmailsChange,
                onPhonesChange = viewModel::onPhonesChange,
                onAddressesChange = viewModel::onAddressesChange,
                onFindCoordinates = viewModel::onFindCoordinates,
                onImppChange = viewModel::onImppChange,
                onSocialChange = viewModel::onSocialChange,
                onOtherServicesChange = viewModel::onOtherServicesChange,
                onLinksChange = viewModel::onLinksChange,
                onPeriodsChange = viewModel::onPeriodsChange,
                onHowWeMetChange = viewModel::onHowWeMetChange,
                onContactInformationChange = viewModel::onContactInformationChange,
                onBirthdayChange = viewModel::onBirthdayChange,
                onCardNotesChange = viewModel::onCardNotesChange,
                onGenderChange = viewModel::onGenderChange,
                onPreferredLanguagesChange = viewModel::onPreferredLanguagesChange,
                onPronounsChange = viewModel::onPronounsChange,
                onGrammaticalGendersChange = viewModel::onGrammaticalGendersChange,
                onKeywordsChange = viewModel::onKeywordsChange,
                onCircleToggle = viewModel::onCircleToggle,
                onTagToggle = viewModel::onTagToggle
            )
        }
    }

    if (state.conflict) {
        WriteConflictDialog(
            onLoadLatest = viewModel::onConflictLoadLatest,
            onKeep = viewModel::onConflictKeepEditing
        )
    }

    val errorMessage = state.errorRes?.let { stringResource(it) } ?: state.error?.localizedMessage()
    errorMessage?.let { message ->
        LaunchedEffect(message) {
            snackbarHostState.showErrorSnackbar(message)
            viewModel.onErrorShown()
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun ContactFormContent(
    state: ContactFormState,
    onGivenNameChange: (String) -> Unit,
    onSurnameChange: (String) -> Unit,
    onNicknameChange: (String) -> Unit,
    onEmailsChange: (List<Email>) -> Unit,
    onPhonesChange: (List<Phone>) -> Unit,
    onAddressesChange: (List<com.mycorrhizal.crm.model.network.Address>) -> Unit,
    onImppChange: (List<com.mycorrhizal.crm.model.network.OnlineService>) -> Unit,
    onSocialChange: (List<com.mycorrhizal.crm.model.network.OnlineService>) -> Unit,
    onOtherServicesChange: (List<com.mycorrhizal.crm.model.network.OnlineService>) -> Unit,
    onLinksChange: (List<com.mycorrhizal.crm.model.network.Resource>) -> Unit,
    onBirthdayChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    onPrefixChange: (String) -> Unit = {},
    onMiddleNameChange: (String) -> Unit = {},
    onSuffixChange: (String) -> Unit = {},
    onKindChange: (String) -> Unit = {},
    onCardKindChange: (String) -> Unit = {},
    onAmbientChange: (Boolean) -> Unit = {},
    onLanguageChange: (String) -> Unit = {},
    // ADR 0031: the explicit geocode lookup for one address row, by row key (null = unavailable).
    onFindCoordinates: ((rowKey: String) -> Unit)? = null,
    // ADR 0025 (#1233): address periods ride with the address editor.
    onPeriodsChange: (List<com.mycorrhizal.crm.model.network.EntryPeriod>) -> Unit = {},
    onHowWeMetChange: (String) -> Unit = {},
    onContactInformationChange: (String) -> Unit = {},
    onCardNotesChange: (List<com.mycorrhizal.crm.model.network.CardNote>) -> Unit = {},
    // Issue #832: fields with no prior Android UI.
    onGenderChange: (String) -> Unit = {},
    onPreferredLanguagesChange: (List<com.mycorrhizal.crm.model.network.LanguagePref>) -> Unit = {},
    onPronounsChange: (List<com.mycorrhizal.crm.model.network.Pronouns>) -> Unit = {},
    onGrammaticalGendersChange: (
        List<com.mycorrhizal.crm.model.network.GrammaticalGender>
    ) -> Unit = {
    },
    onKeywordsChange: (List<String>) -> Unit = {},
    onCircleToggle: (String) -> Unit = {},
    onTagToggle: (String) -> Unit = {}
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Issue #832: which fields the settings screen has enabled — every gated block
        // below checks `ContactFieldKey.X in enabled`. givenName/surname are never gated
        // (matches web).
        val enabled = state.enabledFields

        SectionLabel(stringResource(R.string.contact_name_section))
        // T115: the name fields advertise their ContentType so the Android
        // Autofill service can offer a fill (Google/device address book).
        if (ContactFieldKey.PREFIX in enabled) {
            AutofillOutlinedTextField(
                value = state.prefix,
                onValueChange = onPrefixChange,
                label = stringResource(R.string.contact_prefix),
                contentType = ContentType.PersonNamePrefix
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AutofillOutlinedTextField(
                value = state.givenName,
                onValueChange = onGivenNameChange,
                label = stringResource(R.string.contact_given_name),
                contentType = ContentType.PersonFirstName,
                modifier = Modifier.weight(1f)
            )
            AutofillOutlinedTextField(
                value = state.surname,
                onValueChange = onSurnameChange,
                label = stringResource(R.string.contact_surname),
                contentType = ContentType.PersonLastName,
                modifier = Modifier.weight(1f)
            )
        }
        if (ContactFieldKey.MIDDLE_NAME in enabled) {
            AutofillOutlinedTextField(
                value = state.middleName,
                onValueChange = onMiddleNameChange,
                label = stringResource(R.string.contact_middle_name),
                contentType = ContentType.PersonMiddleName
            )
        }
        if (ContactFieldKey.SUFFIX in enabled) {
            AutofillOutlinedTextField(
                value = state.suffix,
                onValueChange = onSuffixChange,
                label = stringResource(R.string.contact_suffix),
                contentType = ContentType.PersonNameSuffix
            )
        }
        if (ContactFieldKey.NICKNAME in enabled) {
            ThemedOutlinedTextField(
                value = state.nickname,
                onValueChange = onNicknameChange,
                label = { Text(stringResource(R.string.contact_nickname)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        // Issue #832: crm.gender — free text, distinct from the standardized
        // speakToAs/grammatical-gender/pronouns concept below.
        if (ContactFieldKey.GENDER in enabled) {
            ThemedOutlinedTextField(
                value = state.gender,
                onValueChange = onGenderChange,
                label = { Text(stringResource(R.string.contact_gender)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // M24: kind (human/animal) — the backend defaults to human; this makes it explicit.
        // Deliberately never gated: web never lists crm.kind in contactFields.ts, same
        // always-shown treatment as givenName/surname (a prior pass gated this by mistake —
        // ContactFieldKey.CARD_KIND is a different field, see below).
        run {
            var kindMenuExpanded by remember { mutableStateOf(false) }
            Box(modifier = Modifier.fillMaxWidth()) {
                ThemedOutlinedTextField(
                    value = if (state.kind == ContactFormState.KIND_ANIMAL) {
                        stringResource(R.string.contact_kind_animal)
                    } else {
                        stringResource(R.string.contact_kind_human)
                    },
                    onValueChange = {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.contact_kind)) },
                    modifier = Modifier.fillMaxWidth().testTag("contact-kind-field"),
                    trailingIcon = {
                        IconButton(
                            onClick = { kindMenuExpanded = true },
                            modifier = Modifier.focusRing(shape = CircleShape)
                        ) {
                            Icon(
                                Icons.Outlined.KeyboardArrowDown,
                                contentDescription = stringResource(R.string.contact_kind_choose)
                            )
                        }
                    }
                )
                DropdownMenu(
                    expanded = kindMenuExpanded,
                    onDismissRequest = { kindMenuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.contact_kind_human)) },
                        onClick = {
                            kindMenuExpanded = false
                            onKindChange(ContactFormState.KIND_HUMAN)
                        },
                        modifier = Modifier.menuItemFocusRing()
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.contact_kind_animal)) },
                        onClick = {
                            kindMenuExpanded = false
                            onKindChange(ContactFormState.KIND_ANIMAL)
                        },
                        modifier = Modifier.menuItemFocusRing()
                    )
                }
            }
        }

        // Issue #1734: crm.ambient. Always shown, like kind above (not a ContactFieldKey): it
        // drives the health score and cadence, not a data field the user can hide.
        ListItem(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("contact-ambient-toggle")
                .focusRing(placement = FocusRingPlacement.Inside)
                .toggleable(
                    value = state.ambient == true,
                    onValueChange = onAmbientChange,
                    role = Role.Switch
                ),
            supportingContent = { Text(stringResource(R.string.ambient_explainer)) },
            trailingContent = {
                Switch(
                    checked = state.ambient == true,
                    onCheckedChange = null,
                    modifier = Modifier.focusRing(shape = CircleShape)
                )
            }
        ) { Text(stringResource(R.string.contact_ambient_toggle)) }

        // Issue #832: Card.kind (RFC 9553 §2.1.4) — the real `cardKind` toggle key. An
        // edit-only field on web too (no detail-screen counterpart there either).
        if (ContactFieldKey.CARD_KIND in enabled) {
            com.mycorrhizal.crm.ui.components.TypeDropdown(
                current = state.cardKind.ifBlank { null },
                options = com.mycorrhizal.crm.ui.components.CARD_KIND_OPTIONS,
                onTypeChange = { onCardKindChange(it.orEmpty()) },
                modifier = Modifier.fillMaxWidth().testTag("card-kind-field"),
                label = stringResource(R.string.contact_card_kind_label)
            )
        }

        // M24: default language tag (web's LanguageField is a full picker; a text field is the
        // pragmatic mobile equivalent — the backend stores any RFC 9554 tag unvalidated).
        if (ContactFieldKey.LANGUAGE in enabled) {
            ThemedOutlinedTextField(
                value = state.language,
                onValueChange = onLanguageChange,
                label = { Text(stringResource(R.string.contact_language)) },
                placeholder = { Text(stringResource(R.string.contact_example_language_tag)) },
                supportingText = { Text(stringResource(R.string.contact_language_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (ContactFieldKey.EMAILS in enabled) {
            MultiValueEditor(
                items = state.emails,
                spec = EmailSpec,
                onChange = onEmailsChange,
                label = stringResource(R.string.contact_email)
            )
        }

        if (ContactFieldKey.PHONES in enabled) {
            MultiValueEditor(
                items = state.phones,
                spec = PhoneSpec,
                onChange = onPhonesChange,
                label = stringResource(R.string.contact_phone)
            )
        }

        // M7 Tier 1: addresses get their own editor (components[], not a scalar).
        if (ContactFieldKey.ADDRESSES in enabled) {
            SectionLabel(stringResource(R.string.contact_address))
            AddressEditor(
                addresses = state.addresses,
                onChange = onAddressesChange,
                periods = state.periods,
                onPeriodsChange = onPeriodsChange,
                geocode = AddressGeocodeState(
                    canGeocode = state.contactId != null,
                    localProfile = state.localProfile,
                    inFlight = state.geocodeInFlight,
                    errors = state.geocodeErrors,
                    addressChanged = state.geocodeAddressChanged
                ),
                onFindCoordinates = onFindCoordinates,
                favouriteCountries = state.favouriteCountries
            )
        }

        // Issue #1728: organizations, titles and work_information moved to the
        // Work drill-down; the hidden form state still round-trips them on save.

        // M7 Tier 1: online services. The detail screen resolves handles via `service`
        // (MobileLinkRegistry) — the editor's spec edits the value and label, so a
        // loaded row's `service` rides along untouched and the resolved chips keep working.
        // Issue #3874: IMPP suggests only messaging link types; social/other get the full
        // registry. Issue #3889: social/other use the registry-aware handle storage spec;
        // IMPP keeps the original uri-only spec.
        val linkAwareOnlineServiceSpec = remember(state.linkFieldTypes) {
            LinkAwareOnlineServiceSpec(state.linkFieldTypes)
        }
        if (ContactFieldKey.IMPP_ADDRESSES in enabled ||
            ContactFieldKey.SOCIAL_PROFILES in enabled ||
            ContactFieldKey.OTHER_ONLINE_SERVICES in enabled
        ) {
            SectionLabel(stringResource(R.string.contact_online_services))
        }
        if (ContactFieldKey.IMPP_ADDRESSES in enabled) {
            MultiValueEditor(
                items = state.imppAddresses,
                spec = OnlineServiceSpec,
                onChange = onImppChange,
                label = stringResource(R.string.contact_impps),
                serviceSuggestions = state.serviceSuggestionsMessaging
            )
        }
        if (ContactFieldKey.SOCIAL_PROFILES in enabled) {
            MultiValueEditor(
                items = state.socialProfiles,
                spec = linkAwareOnlineServiceSpec,
                onChange = onSocialChange,
                label = stringResource(R.string.contact_social_profiles),
                serviceSuggestions = state.serviceSuggestionsAll
            )
        }
        if (ContactFieldKey.OTHER_ONLINE_SERVICES in enabled) {
            MultiValueEditor(
                items = state.otherOnlineServices,
                spec = linkAwareOnlineServiceSpec,
                onChange = onOtherServicesChange,
                label = stringResource(R.string.contact_other_online_services),
                serviceSuggestions = state.serviceSuggestionsAll
            )
        }

        if (ContactFieldKey.LINKS in enabled) {
            MultiValueEditor(
                items = state.links,
                spec = LinkSpec,
                onChange = onLinksChange,
                label = stringResource(R.string.contact_links)
            )
        }

        // Issue #832: RFC 9553 speakToAs — pronouns and grammatical gender are two
        // independent lists nested under the same Card.speakToAs object.
        if (ContactFieldKey.SPEAK_TO_AS in enabled) {
            SectionLabel(stringResource(R.string.contact_speak_to_as))
            MultiValueEditor(
                items = state.pronouns,
                spec = com.mycorrhizal.crm.ui.components.PronounsSpec,
                onChange = onPronounsChange,
                label = stringResource(R.string.contact_pronouns)
            )
            MultiValueEditor(
                items = state.grammaticalGenders,
                spec = com.mycorrhizal.crm.ui.components.GrammaticalGenderSpec,
                onChange = onGrammaticalGendersChange,
                label = stringResource(R.string.contact_grammatical_gender)
            )
        }

        // Issue #1728: personal info moved to the Skills & interests drill-down.

        // Issue #832: bare string list — chips, not MultiValueEditor (no type/pref concept).
        if (ContactFieldKey.KEYWORDS in enabled) {
            com.mycorrhizal.crm.ui.components.ChipListEditor(
                items = state.keywords,
                onChange = onKeywordsChange,
                label = stringResource(R.string.contact_keywords)
            )
        }

        if (ContactFieldKey.PREFERRED_LANGUAGES in enabled) {
            MultiValueEditor(
                items = state.preferredLanguages,
                spec = com.mycorrhizal.crm.ui.components.LanguagePrefSpec,
                onChange = onPreferredLanguagesChange,
                label = stringResource(R.string.contact_preferred_languages)
            )
        }

        if (ContactFieldKey.BIRTHDAY in enabled) {
            DateField(
                value = state.birthday,
                onValueChange = onBirthdayChange,
                label = stringResource(R.string.contact_birthday),
                mode = DateFieldMode.PARTIAL,
                allowClear = true,
                testTag = "contact-birthday",
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Issue #1728: non-birth anniversaries moved to their own drill-down;
        // the birthday picker above stays in the identity form.

        // M7 Tier 3: CRM-envelope strings that appeared in neither the old form nor detail.
        if (ContactFieldKey.HOW_WE_MET in enabled) {
            ThemedOutlinedTextField(
                value = state.howWeMet,
                onValueChange = onHowWeMetChange,
                label = { Text(stringResource(R.string.contact_how_we_met)) },
                minLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
        }
        // Issue #1728: work_information moved to the Work drill-down.
        if (ContactFieldKey.CONTACT_INFORMATION in enabled) {
            ThemedOutlinedTextField(
                value = state.contactInformation,
                onValueChange = onContactInformationChange,
                label = { Text(stringResource(R.string.contact_contact_information)) },
                minLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Issue #832: full Card.notes list (was a single implicit slot before).
        if (ContactFieldKey.CARD_NOTES in enabled) {
            com.mycorrhizal.crm.ui.components.CardNotesEditor(
                items = state.cardNotes,
                onChange = onCardNotesChange,
                label = stringResource(R.string.contact_notes)
            )
        }

        // M24: circles — an autocomplete of existing circles, not the old free-text
        // comma-separated field. Selected circles become real CircleMember rows on save.
        SelectorChipEditor(
            label = stringResource(R.string.contact_circles),
            selected = state.circles,
            available = state.allCircles.map { it.name },
            selectLabel = stringResource(R.string.contact_circles_select),
            emptyText = stringResource(R.string.contact_circles_empty),
            onToggle = onCircleToggle
        )

        // M24: tags — entirely absent from the form before.
        SelectorChipEditor(
            label = stringResource(R.string.contact_tags),
            selected = state.tags,
            available = state.allTags.map { it.name },
            selectLabel = stringResource(R.string.contact_tags_select),
            emptyText = stringResource(R.string.contact_tags_empty),
            onToggle = onTagToggle
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    // T63 Android port: see ContactDetailScreen.kt's SectionCard comment —
    // same field-group-caption-gets-Mono treatment, scoped here rather than
    // through the shared labelLarge role.
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge.copy(fontFamily = MycorrhizalFonts.mono),
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp)
    )
}

/**
 * A chip selector: selected entries render as removable chips, an add dropdown lists the
 * unselected ones. M24's replacement for the free-text comma-separated field — selection is
 * always from the existing set (no free text), mirroring web's AddContactDialog selectors.
*/
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
private fun SelectorChipEditor(
    label: String,
    selected: List<String>,
    available: List<String>,
    selectLabel: String,
    emptyText: String,
    onToggle: (String) -> Unit
) {
    Column {
        SectionLabel(label)
        if (selected.isEmpty()) {
            Text(
                text = emptyText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp)
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            selected.forEach { name ->
                // #4599: a "remove" button, not a checked toggle (as ChipEditorRow, #2624).
                val removeLabel = stringResource(R.string.contact_chip_remove_named, name)
                AssistChip(
                    onClick = { onToggle(name) },
                    label = { Text(name) },
                    trailingIcon = {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = removeLabel }
                        .focusRing()
                )
            }
        }
        val addable = available.filter { it !in selected }
        if (addable.isNotEmpty()) {
            var menuExpanded by remember { mutableStateOf(false) }
            Box(modifier = Modifier.padding(top = 4.dp)) {
                AssistChip(
                    onClick = { menuExpanded = true },
                    label = { Text(selectLabel) },
                    leadingIcon = {
                        Icon(
                            Icons.Outlined.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    modifier = Modifier.height(32.dp).focusRing()
                )
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    addable.forEach { name ->
                        DropdownMenuItem(
                            text = { Text(name) },
                            onClick = {
                                menuExpanded = false
                                onToggle(name)
                            },
                            modifier = Modifier.menuItemFocusRing()
                        )
                    }
                }
            }
        }
    }
}
