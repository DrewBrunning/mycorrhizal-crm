package com.mycorrhizal.crm.feature.contacts

import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.LinkFieldTypeRepository
import com.mycorrhizal.crm.domain.repository.TagRepository
import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.AddressComponent
import com.mycorrhizal.crm.model.network.Anniversary
import com.mycorrhizal.crm.model.network.AnniversaryDate
import com.mycorrhizal.crm.model.network.CRMEnvelope
import com.mycorrhizal.crm.model.network.Card
import com.mycorrhizal.crm.model.network.CardNote
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.ContactRecordInput
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.Email
import com.mycorrhizal.crm.model.network.EntryPeriod
import com.mycorrhizal.crm.model.network.GeocodeDraftRequest
import com.mycorrhizal.crm.model.network.GeocodeDraftResponse
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.Name
import com.mycorrhizal.crm.model.network.NameComponent
import com.mycorrhizal.crm.model.network.Nickname
import com.mycorrhizal.crm.model.network.OnlineService
import com.mycorrhizal.crm.model.network.OrgUnit
import com.mycorrhizal.crm.model.network.Organization
import com.mycorrhizal.crm.model.network.PartialDate
import com.mycorrhizal.crm.model.network.PersonalInfo
import com.mycorrhizal.crm.model.network.Phone
import com.mycorrhizal.crm.model.network.Resource
import com.mycorrhizal.crm.model.network.Tag
import com.mycorrhizal.crm.model.network.TemporalRange
import com.mycorrhizal.crm.model.network.Title
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.CONTACT_TYPE_OPTIONS
import com.mycorrhizal.crm.ui.components.CONTEXT_OPTIONS
import com.mycorrhizal.crm.ui.components.EmailSpec
import com.mycorrhizal.crm.ui.components.LinkAwareOnlineServiceSpec
import com.mycorrhizal.crm.ui.components.LinkSpec
import com.mycorrhizal.crm.ui.components.OnlineServiceSpec
import com.mycorrhizal.crm.ui.components.PERSONAL_INFO_KIND_OPTIONS
import com.mycorrhizal.crm.ui.components.PhoneSpec
import com.mycorrhizal.crm.ui.components.TitleSpec
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ContactFormViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val contactRepository = mockk<ContactRepository>()
    private val circleRepository = mockk<CircleRepository>()
    private val tagRepository = mockk<TagRepository>()
    private val authRepository = mockk<com.mycorrhizal.crm.domain.repository.AuthRepository>()
    private val mapRepository = mockk<com.mycorrhizal.crm.domain.repository.MapRepository>()
    private val linkFieldTypeRepository = mockk<LinkFieldTypeRepository>()
    private val activeProfile = kotlinx.coroutines.flow.MutableStateFlow<ServerProfile?>(
        ServerProfile("r1", ServerProfileKind.Remote("https://home.example"), "Home")
    )
    private val sessionManager = mockk<SessionManager>(relaxed = true) {
        io.mockk.every { observeActiveProfile() } returns activeProfile
    }

    private fun createViewModel(id: Int? = null): ContactFormViewModel {
        // Default stubs so the init option-loader / membership-derivation coroutines never
        // throw. NOTE: mockk's last-registered-wins means a test wanting a *specific* answer
        // must re-stub AFTER createViewModel() and BEFORE advanceUntilIdle() (the coroutines
        // are only scheduled until then).
        coEvery { circleRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery { tagRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery { circleRepository.circlesForContact(any()) } returns Result.success(emptyList())
        coEvery { tagRepository.tagsForContact(any()) } returns Result.success(emptyList())
        // Issue #832: no toggle configured — the form sees the default enabled set,
        // same as the pre-#832 behavior every existing test in this file assumes.
        io.mockk.every { authRepository.observeSession() } returns kotlinx.coroutines.flow.flowOf(
            com.mycorrhizal.crm.domain.repository.SessionState()
        )
        coEvery { authRepository.getFavoriteCountries() } returns Result.success(listOf("NZ", "JP"))
        coEvery { linkFieldTypeRepository.list() } returns Result.success(emptyList())
        io.mockk.every { linkFieldTypeRepository.observe() } returns
            kotlinx.coroutines.flow.flowOf(emptyList())
        return ContactFormViewModel(
            contactRepository,
            circleRepository,
            tagRepository,
            authRepository,
            mapRepository,
            linkFieldTypeRepository,
            sessionManager,
            if (id == null) SavedStateHandle() else SavedStateHandle(mapOf("contactId" to id))
        )
    }

    @Test
    fun `the favourite countries load into state for the picker`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        advanceUntilIdle()
        assertEquals(listOf("NZ", "JP"), vm.uiState.value.favouriteCountries)
    }

    @Test
    fun `create mode starts with empty form and no id`() {
        val vm = createViewModel()
        val state = vm.uiState.value
        assertFalse(state.isEdit)
        assertNull(state.contactId)
        assertTrue(state.hasName.not())
        // M24: the kind defaults to human and the language to the device locale (web parity).
        assertEquals(ContactFormState.KIND_HUMAN, state.kind)
        assertTrue(state.language.isNotBlank())
    }

    @Test
    fun `edit mode loads the existing contact into the form`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "surname",
                            value = "White"
                        )
                    )
                ),
                nicknames = listOf(Nickname(name = "D")),
                emails = listOf(Email(address = "dana@example.com")),
                phones = listOf(Phone(number = "+1-555-0100"))
            ),
            crm = CRMEnvelope(circles = listOf("friends"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = createViewModel(5)
        // M24: the circles chips seed from the join-row derivation, not the stale flat
        // `crm.circles` column (which is a legacy mirror, not the authoritative membership).
        // Re-stub after creation (last-registered-wins) and before advanceUntilIdle.
        coEvery {
            circleRepository.circlesForContact(
                "u5"
            )
        } returns Result.success(listOf(Circle(id = "c1", name = "friends")))
        coEvery {
            tagRepository.tagsForContact(
                "u5"
            )
        } returns Result.success(listOf(Tag(id = "t1", name = "close")))
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.isEdit)
        assertEquals(5, state.contactId)
        assertEquals("Dana", state.givenName)
        assertEquals("White", state.surname)
        assertEquals("D", state.nickname)
        // Loaded as the real objects, not scalars — and critically, a loaded phone with no
        // label stays label=null, never forced to "cell" (T81).
        assertEquals(listOf(Email(address = "dana@example.com")), state.emails)
        assertEquals(listOf(Phone(number = "+1-555-0100")), state.phones)
        // Seeded from the join-row derivations.
        assertEquals(listOf("friends"), state.circles)
        assertEquals(listOf("close"), state.tags)
        assertFalse(state.isLoading)
    }

    @Test
    fun `edit mode maps prefix middle suffix kind and language from the record`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(
                language = "fr",
                name = Name(
                    full = "Dr. Dana White Jr.",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "title",
                            value = "Dr."
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given2",
                            value = "Ann"
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "surname",
                            value = "White"
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "generation",
                            value = "Jr."
                        )
                    )
                )
            ),
            crm = CRMEnvelope(kind = "animal")
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("Dr.", state.prefix)
        assertEquals("Ann", state.middleName)
        assertEquals("Jr.", state.suffix)
        assertEquals(ContactFormState.KIND_ANIMAL, state.kind)
        assertEquals("fr", state.language)
    }

    @Test
    fun `save in create mode calls createContact and emits Saved`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val created = ContactRecordResponse(id = 9, card = Card(name = Name(full = "Carol King")))
        coEvery { contactRepository.createContact(any()) } returns Result.success(created)

        val vm = createViewModel()
        vm.onGivenNameChange("Carol")
        vm.onSurnameChange("King")
        vm.onEmailsChange(listOf(Email(address = "carol@example.com")))
        vm.onPhonesChange(listOf(Phone(number = "+1-555-0100", label = "cell")))
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.createContact(
                match<ContactRecordInput> { input ->
                    input.card?.name?.components?.firstOrNull { it.kind == "given" }?.value ==
                        "Carol" &&
                        input.card?.name?.components?.firstOrNull { it.kind == "surname" }?.value ==
                        "King" &&
                        input.card?.emails?.firstOrNull()?.address == "carol@example.com"
                }
            )
        }
        assertEquals(ContactFormEvent.Saved, vm.events.value)
        assertFalse(vm.uiState.value.isSaving)
    }

    @Test
    fun `prefix middle and suffix map to title given2 and generation components`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val created = ContactRecordResponse(id = 9, card = Card(name = Name(full = "Carol King")))
        coEvery { contactRepository.createContact(any()) } returns Result.success(created)

        val vm = createViewModel()
        vm.onGivenNameChange("Carol")
        vm.onPrefixChange("Dr.")
        vm.onMiddleNameChange("Ann")
        vm.onSurnameChange("King")
        vm.onSuffixChange("Jr.")
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.createContact(
                match<ContactRecordInput> { input ->
                    val comps = input.card?.name?.components.orEmpty()
                    comps.firstOrNull { it.kind == "title" }?.value == "Dr." &&
                        comps.firstOrNull { it.kind == "given2" }?.value == "Ann" &&
                        comps.firstOrNull { it.kind == "generation" }?.value == "Jr."
                }
            )
        }
    }

    @Test
    fun `kind and language are sent in create mode`() = runTest(mainDispatcherRule.testDispatcher) {
        val created = ContactRecordResponse(id = 9, card = Card(name = Name(full = "Rex")))
        coEvery { contactRepository.createContact(any()) } returns Result.success(created)

        val vm = createViewModel()
        vm.onGivenNameChange("Rex")
        vm.onKindChange(ContactFormState.KIND_ANIMAL)
        vm.onLanguageChange("de")
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.createContact(
                match<ContactRecordInput> { input ->
                    input.crm?.kind == ContactFormState.KIND_ANIMAL && input.card?.language == "de"
                }
            )
        }
    }

    @Test
    fun `selected circles and tags become memberships after create`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // M24: the form applies memberships via the CircleMember/ContactTag sub-resources,
        // like web's AddContactDialog — the PUT's crm.circles only touches the flat column.
        val created = ContactRecordResponse(
            id = 9,
            uid = "u9",
            card = Card(name = Name(full = "Carol King"))
        )
        coEvery { contactRepository.createContact(any()) } returns Result.success(created)

        val vm = createViewModel()
        coEvery {
            circleRepository.list(
                any(),
                any()
            )
        } returns Result.success(
            listOf(Circle(id = "c1", name = "friends"), Circle(id = "c2", name = "family"))
        )
        coEvery {
            tagRepository.list(
                any(),
                any()
            )
        } returns Result.success(listOf(Tag(id = "t1", name = "close")))
        coEvery { circleRepository.circlesForContact("u9") } returns Result.success(emptyList())
        coEvery { tagRepository.tagsForContact("u9") } returns Result.success(emptyList())
        coEvery { circleRepository.addMember("c1", "u9") } returns Result.success(
            com.mycorrhizal.crm.model.network.CircleMember(circleId = "c1", memberVCardUid = "u9")
        )
        coEvery { tagRepository.addContact("t1", "u9") } returns Result.success(
            com.mycorrhizal.crm.model.network.ContactTag(tagId = "t1", contactVCardUid = "u9")
        )
        vm.onGivenNameChange("Carol")
        vm.onCircleToggle("friends")
        vm.onTagToggle("close")
        vm.save()
        advanceUntilIdle()

        coVerify { circleRepository.addMember("c1", "u9") }
        coVerify { tagRepository.addContact("t1", "u9") }
        assertEquals(ContactFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `deselecting a membership removes it in edit mode`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "surname",
                            value = "White"
                        )
                    )
                )
            ),
            crm = CRMEnvelope(circles = listOf("friends"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        // Re-stub after creation (last-registered-wins) so the edit-mode membership load
        // sees the pre-edit membership and can detect the deselection.
        coEvery {
            circleRepository.circlesForContact(
                "u5"
            )
        } returns Result.success(listOf(Circle(id = "c1", name = "friends")))
        coEvery { tagRepository.tagsForContact("u5") } returns Result.success(emptyList())
        coEvery { circleRepository.removeMember("c1", "u5") } returns Result.success(Unit)
        advanceUntilIdle()
        assertEquals(listOf("friends"), vm.uiState.value.circles)

        vm.onCircleToggle("friends") // deselect
        vm.save()
        advanceUntilIdle()

        coVerify { circleRepository.removeMember("c1", "u5") }
    }

    @Test
    fun `saved phones default to the cell context`() = runTest(mainDispatcherRule.testDispatcher) {
        // Write-parity with the web form's MultiValueField `defaultType="cell"`,
        // which lands in `contexts: ["cell"]` — visible to BOTH platforms' SMS
        // detection (the old `label="cell"` was invisible to the web).
        val created = ContactRecordResponse(id = 9, card = Card(name = Name(full = "Carol King")))
        coEvery { contactRepository.createContact(any()) } returns Result.success(created)

        val vm = createViewModel()
        vm.onGivenNameChange("Carol")
        vm.onSurnameChange("King")
        vm.onPhonesChange(listOf(Phone(number = "+1-555-0100", contexts = listOf("cell"))))
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.createContact(
                match<ContactRecordInput> { input ->
                    input.card?.phones?.firstOrNull()?.number == "+1-555-0100" &&
                        input.card?.phones?.firstOrNull()?.contexts == listOf("cell")
                }
            )
        }
    }

    @Test
    fun `save in edit mode calls updateContact with the id`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "surname",
                            value = "White"
                        )
                    )
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        vm.onSurnameChange("Whitehall")
        vm.save()
        advanceUntilIdle()

        coVerify { contactRepository.updateContact(5, any(), any()) }
        assertEquals(ContactFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `save without a given name is blocked by validation`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        vm.onEmailsChange(listOf(Email(address = "x@example.com")))
        vm.save()
        advanceUntilIdle()

        assertEquals(R.string.contact_error_given_name, vm.uiState.value.errorRes)
        coVerify(exactly = 0) { contactRepository.createContact(any()) }
    }

    @Test
    fun `birthday is converted to a partial date in the input`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val created = ContactRecordResponse(id = 9, card = Card(name = Name(full = "Carol King")))
        coEvery { contactRepository.createContact(any()) } returns Result.success(created)

        val vm = createViewModel()
        vm.onGivenNameChange("Carol")
        vm.onSurnameChange("King")
        vm.onBirthdayChange("1990-06-15")
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.createContact(
                match<ContactRecordInput> { input ->
                    val partial = input.card?.anniversaries?.firstOrNull()?.date?.partial
                    partial?.year == 1990 && partial.month == 6 && partial.day == 15
                }
            )
        }
    }

    @Test
    fun `phone is not blocked when it is short`() = runTest(mainDispatcherRule.testDispatcher) {
        // The nested ContactRecordInput validates only gender — a phone the old
        // flat model would reject (e.g. 4 digits) must pass here so the client
        // never rejects a value the server accepts.
        val created = ContactRecordResponse(id = 9, card = Card(name = Name(full = "Carol King")))
        coEvery { contactRepository.createContact(any()) } returns Result.success(created)

        val vm = createViewModel()
        vm.onGivenNameChange("Carol")
        vm.onPhonesChange(listOf(Phone(number = "1234", label = "cell")))
        vm.save()
        advanceUntilIdle()

        assertEquals(ContactFormEvent.Saved, vm.events.value)
        coVerify { contactRepository.createContact(any()) }
    }

    @Test
    fun `edit save preserves fields the form does not model`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // Base record carries addresses + personalInfo the form never renders.
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "surname",
                            value = "White"
                        )
                    )
                ),
                addresses = listOf(
                    com.mycorrhizal.crm.model.network.Address(full = "123 Main St")
                ),
                personalInfo = listOf(
                    com.mycorrhizal.crm.model.network.PersonalInfo(
                        kind = "hobby",
                        value = "climbing"
                    )
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        vm.onSurnameChange("Whitehall")
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    input.card?.addresses?.firstOrNull()?.full == "123 Main St" &&
                        input.card?.personalInfo?.firstOrNull()?.value == "climbing" &&
                        input.card?.name?.components?.firstOrNull { it.kind == "surname" }?.value ==
                        "Whitehall"
                },
                any()
            )
        }
    }

    @Test
    fun `editing an unrelated field preserves phone and email metadata`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // Regression for T81: the old toInput reconstructed every phone/email from
        // scratch on every save, so editing the *name* silently relabeled every
        // phone "cell" and dropped id/pref/contexts/features.
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "surname",
                            value = "White"
                        )
                    )
                ),
                phones = listOf(
                    Phone(
                        id = "phone-1",
                        number = "+1-555-0100",
                        label = "work",
                        contexts = listOf("work"),
                        pref = 1,
                        features = listOf("voice")
                    )
                ),
                emails = listOf(
                    Email(
                        id = "email-1",
                        address = "dana@example.com",
                        contexts = listOf("work"),
                        pref = 1
                    )
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        vm.onGivenNameChange("Danielle") // unrelated to phones/emails
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    val phone = input.card?.phones?.firstOrNull()
                    val email = input.card?.emails?.firstOrNull()
                    phone?.id == "phone-1" && phone.label == "work" && phone.contexts == listOf(
                        "work"
                    ) &&
                        phone.pref == 1 && phone.features == listOf("voice") &&
                        email?.id == "email-1" && email.contexts == listOf(
                            "work"
                        ) && email.pref == 1
                },
                any()
            )
        }
    }

    @Test
    fun `a newly added phone still defaults to cell, an existing one is untouched`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "surname",
                            value = "White"
                        )
                    )
                ),
                phones = listOf(
                    Phone(id = "phone-1", number = "+1-555-0100", contexts = listOf("work"))
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        // M7: the add path goes through the editor's `onChange(items + spec.blank())`,
        // which is what mints a genuinely-new phone with the `cell` default.
        vm.onPhonesChange(vm.uiState.value.phones + PhoneSpec.blank())
        vm.onPhonesChange(
            vm.uiState.value.phones.mapIndexed { i, p ->
                if (i == 1) {
                    p.copy(
                        number = "+1-555-0199"
                    )
                } else {
                    p
                }
            }
        )
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    val phones = input.card?.phones.orEmpty()
                    phones.any {
                        it.id == "phone-1" && it.number == "+1-555-0100" &&
                            it.contexts == listOf(
                                "work"
                            )
                    } &&
                        phones.any {
                            it.id == null && it.number == "+1-555-0199" &&
                                it.contexts == listOf(
                                    "cell"
                                )
                        }
                },
                any()
            )
        }
    }

    @Test
    fun `yearless birthday round-trips through the form`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "surname",
                            value = "White"
                        )
                    )
                ),
                anniversaries = listOf(
                    com.mycorrhizal.crm.model.network.Anniversary(
                        kind = "birth",
                        date = com.mycorrhizal.crm.model.network.AnniversaryDate(
                            partial = com.mycorrhizal.crm.model.network.PartialDate(
                                year = null,
                                month = 12,
                                day = 25
                            )
                        )
                    )
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()

        // Yearless birthday renders as "--MM-DD" in the field.
        assertEquals("--12-25", vm.uiState.value.birthday)

        // Saving with the field untouched must preserve the yearless partial.
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    val partial = input.card?.anniversaries?.firstOrNull()?.date?.partial
                    partial?.year == null && partial?.month == 12 && partial.day == 25
                },
                any()
            )
        }
    }

    @Test
    fun `blank birthday field preserves a year-only anniversary on save`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // A CardDAV-synced year-only partial (no month/day) cannot be rendered
        // in the form field; saving must NOT delete it.
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "surname",
                            value = "White"
                        )
                    )
                ),
                anniversaries = listOf(
                    com.mycorrhizal.crm.model.network.Anniversary(
                        kind = "birth",
                        date = com.mycorrhizal.crm.model.network.AnniversaryDate(
                            partial = com.mycorrhizal.crm.model.network.PartialDate(
                                year = 2020,
                                month = null,
                                day = null
                            )
                        )
                    )
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        assertEquals("", vm.uiState.value.birthday)

        vm.onSurnameChange("Whitehall") // some unrelated edit
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    val partial = input.card?.anniversaries?.firstOrNull()?.date?.partial
                    partial?.year == 2020 && partial.month == null
                },
                any()
            )
        }
    }

    @Test
    fun `failed save surfaces the error and stays on the form`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { contactRepository.createContact(any()) } returns Result.failure(
            ApiError.Client(409, "A contact with this email already exists")
        )

        val vm = createViewModel()
        vm.onGivenNameChange("Carol")
        vm.save()
        advanceUntilIdle()

        assertEquals("A contact with this email already exists", vm.uiState.value.error?.message)
        assertFalse(vm.uiState.value.isSaving)
        assertNull(vm.events.value)
    }

    // --- M7 ---

    @Test
    fun `editing email and phone type and preferred preserves id contexts and pref`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // The whole point of the withValue/withType -> .copy() contract (M7 test case 1):
        // changing a phone's number and label must not touch id/contexts/pref/features, and
        // setting a phone preferred must clear it on the other phone (list-level pref).
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "surname",
                            value = "White"
                        )
                    )
                ),
                phones = listOf(
                    Phone(
                        id = "phone-1",
                        number = "+1-555-0100",
                        label = "work",
                        contexts = listOf("work"),
                        pref = 1,
                        features = listOf("voice")
                    ),
                    Phone(
                        id = "phone-2",
                        number = "+1-555-0199",
                        label = "cell",
                        contexts = listOf("cell")
                    )
                ),
                emails = listOf(
                    Email(
                        id = "email-1",
                        address = "dana@example.com",
                        label = "work",
                        contexts = listOf("work"),
                        pref = 1
                    )
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()

        // Edit phone-1's number and retype it "home" (contexts[0]); make phone-2 preferred.
        // (The pref-exclusivity itself is the editor's job — this simulates its output,
        // where toggling pref on phone-2 cleared it on phone-1.)
        vm.onPhonesChange(
            vm.uiState.value.phones.mapIndexed { i, p ->
                when (i) {
                    0 -> p.copy(number = "+1-555-0000", contexts = listOf("home"), pref = null)
                    1 -> p.copy(pref = 1)
                    else -> p
                }
            }
        )
        vm.onEmailsChange(
            vm.uiState.value.emails.mapIndexed { i, e ->
                if (i == 0) {
                    e.copy(
                        contexts = listOf("home")
                    )
                } else {
                    e
                }
            }
        )
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    val phones = input.card?.phones.orEmpty()
                    val phone1 = phones.first { it.id == "phone-1" }
                    val phone2 = phones.first { it.id == "phone-2" }
                    phone1.number == "+1-555-0000" && phone1.contexts == listOf("home") &&
                        phone1.id == "phone-1" && phone1.label == "work" &&
                        phone1.pref == null && phone1.features == listOf("voice") &&
                        phone2.pref == 1 && phone2.number == "+1-555-0199" &&
                        phone2.contexts == listOf(
                            "cell"
                        ) &&
                        input.card?.emails?.firstOrNull()?.contexts == listOf("home") &&
                        input.card?.emails?.firstOrNull()?.id == "email-1" &&
                        input.card?.emails?.firstOrNull()?.label == "work" &&
                        input.card?.emails?.firstOrNull()?.pref == 1
                },
                any()
            )
        }
    }

    @Test
    fun `addresses round-trip with registry kinds and preserve id contexts and pref`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // M7 test case 5: the editor emits the real registry kinds (`name` for street,
        // `locality` for city — NOT `street`/`city`, the T67 bug), and a save preserves
        // id/contexts/pref on the loaded entry.
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        ),
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "surname",
                            value = "White"
                        )
                    )
                ),
                addresses = listOf(
                    Address(
                        id = "addr-1",
                        contexts = listOf("home", "delivery"),
                        pref = 1,
                        components = listOf(
                            AddressComponent(kind = "name", value = "123 Main St"),
                            AddressComponent(kind = "locality", value = "Springfield"),
                            AddressComponent(kind = "postcode", value = "12345"),
                            AddressComponent(kind = "country", value = "US")
                        )
                    )
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        assertEquals(listOf("home", "delivery"), vm.uiState.value.addresses.firstOrNull()?.contexts)

        // Change the city on the loaded address.
        vm.onAddressesChange(
            vm.uiState.value.addresses.map { addr ->
                addr.copy(
                    components = addr.components.orEmpty().map { c ->
                        if (c.kind == "locality") c.copy(value = "Shelbyville") else c
                    }
                )
            }
        )
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    val addr = input.card?.addresses?.firstOrNull()
                    val comps = addr?.components.orEmpty()
                    comps.first { it.kind == "name" }.value == "123 Main St" &&
                        comps.first { it.kind == "locality" }.value == "Shelbyville" &&
                        comps.first { it.kind == "postcode" }.value == "12345" &&
                        addr?.id == "addr-1" && addr.pref == 1
                },
                any()
            )
        }
    }

    @Test
    fun `editing an address preserves its extra contexts`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // M7 AddressEditor is deliberately better than web here: contexts[1..] survive a
        // save (web's valuesToCardAddresses collapses to just contexts[0]).
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                addresses = listOf(
                    Address(
                        id = "addr-1",
                        contexts = listOf("home", "delivery"),
                        components = listOf(AddressComponent(kind = "name", value = "1 Elm St"))
                    )
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()

        // Keep the first context but drop the second — mimics the type dropdown editing
        // contexts[0] while withDraft preserves contexts[1..].
        vm.onAddressesChange(
            vm.uiState.value.addresses.map { addr ->
                addr.copy(contexts = listOf("work") + addr.contexts.orEmpty().drop(1))
            }
        )
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    input.card?.addresses?.firstOrNull()?.contexts == listOf("work", "delivery")
                },
                any()
            )
        }
    }

    @Test
    fun `online services links titles and personal info round-trip`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                imppAddresses = listOf(
                    OnlineService(
                        id = "impp-1",
                        service = "Signal",
                        uri = "tel:+15550001",
                        contexts = listOf("work")
                    )
                ),
                socialProfiles = listOf(
                    OnlineService(
                        id = "social-1",
                        service = "Mastodon",
                        user = "@dana",
                        contexts = listOf("home")
                    )
                ),
                otherOnlineServices = listOf(
                    OnlineService(id = "other-1", service = "Website", uri = "https://example.com")
                ),
                links = listOf(
                    Resource(id = "link-1", uri = "https://example.com/home", label = "Website")
                ),
                titles = listOf(Title(id = "title-1", name = "Engineer", kind = "title")),
                personalInfo = listOf(
                    PersonalInfo(id = "pi-1", kind = "hobby", value = "climbing", level = "medium")
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()

        // Loaded as real objects, none of the unshown metadata narrowed away.
        assertEquals(
            listOf(
                OnlineService(
                    id = "impp-1",
                    service = "Signal",
                    uri = "tel:+15550001",
                    contexts = listOf("work")
                )
            ),
            vm.uiState.value.imppAddresses
        )
        assertEquals(
            listOf(
                OnlineService(
                    id = "social-1",
                    service = "Mastodon",
                    user = "@dana",
                    contexts = listOf("home")
                )
            ),
            vm.uiState.value.socialProfiles
        )
        assertEquals(
            listOf(Resource(id = "link-1", uri = "https://example.com/home", label = "Website")),
            vm.uiState.value.links
        )
        assertEquals(
            listOf(Title(id = "title-1", name = "Engineer", kind = "title")),
            vm.uiState.value.titles
        )
        assertEquals(
            listOf(PersonalInfo(id = "pi-1", kind = "hobby", value = "climbing", level = "medium")),
            vm.uiState.value.personalInfo
        )

        // Edit a handle and retype it; save must keep id/service/contexts.
        vm.onImppChange(
            vm.uiState.value.imppAddresses.mapIndexed { i, s ->
                if (i == 0) {
                    s.copy(
                        uri = "tel:+15559999",
                        contexts = listOf("home")
                    )
                } else {
                    s
                }
            }
        )
        vm.onSocialChange(
            vm.uiState.value.socialProfiles.mapIndexed { i, s ->
                if (i == 0) {
                    s.copy(
                        user = "@dana2"
                    )
                } else {
                    s
                }
            }
        )
        vm.onLinksChange(
            vm.uiState.value.links.mapIndexed { i, l ->
                if (i == 0) {
                    l.copy(
                        uri = "https://example.com/new"
                    )
                } else {
                    l
                }
            }
        )
        vm.onPersonalInfoChange(
            vm.uiState.value.personalInfo.mapIndexed { i, p ->
                if (i == 0) {
                    p.copy(
                        value = "trail running"
                    )
                } else {
                    p
                }
            }
        )
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    val impp = input.card?.imppAddresses?.firstOrNull()
                    val social = input.card?.socialProfiles?.firstOrNull()
                    val link = input.card?.links?.firstOrNull()
                    val pi = input.card?.personalInfo?.firstOrNull()
                    val title = input.card?.titles?.firstOrNull()
                    impp?.uri == "tel:+15559999" && impp.contexts == listOf(
                        "home"
                    ) && impp.service == "Signal" && impp.id == "impp-1" &&
                        social?.user == "@dana2" && social.id == "social-1" &&
                        social.service == "Mastodon" &&
                        link?.uri == "https://example.com/new" && link.label == "Website" &&
                        link.id == "link-1" &&
                        pi?.value == "trail running" && pi.kind == "hobby" && pi.id == "pi-1" &&
                        pi.level == "medium" &&
                        title?.name == "Engineer" && title.kind == "title" && title.id == "title-1"
                },
                any()
            )
        }
    }

    @Test
    fun `organization and department map onto the first organization preserving extras`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                organizations = listOf(
                    Organization(
                        id = "org-1",
                        name = "Acme",
                        units = listOf(com.mycorrhizal.crm.model.network.OrgUnit(name = "R&D"))
                    ),
                    Organization(id = "org-2", name = "Side project")
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        assertEquals("Acme", vm.uiState.value.organizationName)
        assertEquals("R&D", vm.uiState.value.department)

        vm.onOrganizationNameChange("Wayne Enterprises")
        vm.onDepartmentChange("Applied Sciences")
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    val orgs = input.card?.organizations.orEmpty()
                    orgs.firstOrNull()?.name == "Wayne Enterprises" &&
                        orgs.firstOrNull()?.units?.firstOrNull()?.name == "Applied Sciences" &&
                        orgs.firstOrNull()?.id == "org-1" && // id preserved via .copy
                        orgs.getOrNull(1)?.name == "Side project" && // extra org preserved
                        orgs.getOrNull(1)?.id == "org-2"
                },
                any()
            )
        }
    }

    // --- #4424: the form shows only the first unit; the rest of the list is not its to drop ---

    private val threeUnits = listOf(
        OrgUnit(name = "Ops", sortAs = "ops"),
        OrgUnit(name = "Platform", sortAs = "platform"),
        OrgUnit(name = "Storage")
    )

    private val secondOrganization = Organization(
        id = "org-2",
        name = "Side project",
        units = listOf(OrgUnit(name = "Garage", sortAs = "garage"), OrgUnit(name = "Shed"))
    )

    /** The organizations saved after [edit] on a contact whose first one has [units]. */
    private fun TestScope.savedOrganizations(
        units: List<OrgUnit>?,
        edit: ContactFormViewModel.() -> Unit
    ): List<Organization> {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(NameComponent(kind = "given", value = "Dana"))
                ),
                organizations = listOf(
                    Organization(id = "org-1", name = "Acme", units = units),
                    secondOrganization
                )
            )
        )
        val saved = slot<ContactRecordInput>()
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, capture(saved), any()) } returns
            Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        vm.edit()
        vm.save()
        advanceUntilIdle()
        return saved.captured.card?.organizations.orEmpty()
    }

    @Test
    fun `renaming the department keeps its sortAs and every later unit`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val organizations = savedOrganizations(threeUnits) { onDepartmentChange(" Operations ") }

        assertEquals(
            listOf(
                Organization(
                    id = "org-1",
                    name = "Acme",
                    units = listOf(OrgUnit(name = "Operations", sortAs = "ops")) +
                        threeUnits.drop(1)
                ),
                secondOrganization
            ),
            organizations
        )
    }

    @Test
    fun `an edit elsewhere on the form leaves the organization units as they were`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val organizations = savedOrganizations(threeUnits) {
            onOrganizationNameChange("Acme Corp")
        }

        assertEquals("Acme Corp", organizations.first().name)
        assertEquals(threeUnits, organizations.first().units)
        assertEquals(secondOrganization, organizations[1])
    }

    @Test
    fun `clearing the department removes only the first unit`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val organizations = savedOrganizations(threeUnits) { onDepartmentChange("") }

        assertEquals(threeUnits.drop(1), organizations.first().units)
    }

    @Test
    fun `renaming a single unit keeps its sortAs`() = runTest(mainDispatcherRule.testDispatcher) {
        val organizations = savedOrganizations(threeUnits.take(1)) {
            onDepartmentChange("Operations")
        }

        assertEquals(
            listOf(OrgUnit(name = "Operations", sortAs = "ops")),
            organizations.first().units
        )
    }

    @Test
    fun `clearing a single unit leaves no unit list`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val organizations = savedOrganizations(threeUnits.take(1)) { onDepartmentChange("") }

        assertEquals("org-1", organizations.first().id)
        assertNull(organizations.first().units)
    }

    @Test
    fun `blank organization name drops the first organization but keeps extras`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                organizations = listOf(
                    Organization(id = "org-1", name = "Acme"),
                    Organization(id = "org-2", name = "Side project")
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        vm.onOrganizationNameChange("") // clear
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    val orgs = input.card?.organizations.orEmpty()
                    orgs.size == 1 && orgs.first().id == "org-2"
                },
                any()
            )
        }
    }

    @Test
    fun `existing periods round-trip on save so Android never drops them`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // Regression guard for the ADR 0025 data loss: the PUT is a full
        // overwrite and toInput rebuilds crm via copy, so every period must be
        // carried back even when the form doesn't touch one.
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                addresses = listOf(
                    Address(
                        id = "addr-1",
                        components = listOf(AddressComponent(kind = "name", value = "1 Main St"))
                    )
                ),
                organizations = listOf(Organization(id = "org-1", name = "Acme")),
                titles = listOf(Title(id = "title-1", name = "Engineer", kind = "title"))
            ),
            crm = CRMEnvelope(
                periods = listOf(
                    EntryPeriod(
                        kind = "address",
                        entryId = "addr-1",
                        range = TemporalRange(start = PartialDate(year = 2019))
                    ),
                    EntryPeriod(
                        kind = "organization",
                        entryId = "org-1",
                        range = TemporalRange(start = PartialDate(year = 2020))
                    ),
                    EntryPeriod(
                        kind = "title",
                        entryId = "title-1",
                        range = TemporalRange(start = PartialDate(year = 2020))
                    )
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        assertEquals("2020", vm.uiState.value.organizationPeriodStart)
        vm.onGivenNameChange("Dana")
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    val periods = input.crm?.periods.orEmpty()
                    periods.size == 3 &&
                        periods.any {
                            it.kind == "address" && it.entryId == "addr-1" &&
                                it.range.start?.year == 2019
                        } &&
                        periods.any { it.kind == "organization" && it.entryId == "org-1" } &&
                        periods.any { it.kind == "title" && it.entryId == "title-1" }
                },
                any()
            )
        }
    }

    @Test
    fun `setting an organization period mints an element ID and records it`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                organizations = listOf(Organization(name = "Acme")) // legacy: no id
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        vm.onOrganizationPeriodStartChange("2019")
        vm.onOrganizationPeriodEndChange("2024")
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    val orgId = input.card?.organizations?.firstOrNull()?.id
                    !orgId.isNullOrBlank() &&
                        input.crm?.periods.orEmpty().any {
                            it.kind == "organization" && it.entryId == orgId &&
                                it.range.start?.year == 2019 && it.range.end?.year == 2024
                        }
                },
                any()
            )
        }
    }

    @Test
    fun `clearing the organization period removes it`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                organizations = listOf(Organization(id = "org-1", name = "Acme"))
            ),
            crm = CRMEnvelope(
                periods = listOf(
                    EntryPeriod(
                        kind = "organization",
                        entryId = "org-1",
                        range = TemporalRange(start = PartialDate(year = 2019))
                    )
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        assertEquals("2019", vm.uiState.value.organizationPeriodStart)
        vm.onOrganizationPeriodStartChange("")
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    input.crm?.periods.orEmpty().none { it.kind == "organization" }
                },
                any()
            )
        }
    }

    @Test
    fun `editing an address period writes it back keyed by address id`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                addresses = listOf(
                    Address(
                        id = "addr-1",
                        components = listOf(AddressComponent(kind = "name", value = "1 Main St"))
                    )
                )
            ),
            crm = CRMEnvelope(
                periods = listOf(
                    EntryPeriod(
                        kind = "address",
                        entryId = "addr-1",
                        range = TemporalRange(start = PartialDate(year = 2019))
                    )
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        vm.onPeriodsChange(
            listOf(
                EntryPeriod(
                    kind = "address",
                    entryId = "addr-1",
                    range = TemporalRange(
                        start = PartialDate(year = 2019),
                        end = PartialDate(year = 2024)
                    )
                )
            )
        )
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    input.crm?.periods.orEmpty().any {
                        it.kind == "address" && it.entryId == "addr-1" && it.range.end?.year == 2024
                    }
                },
                any()
            )
        }
    }

    @Test
    fun `crm envelope fields are sent on save and blank preserves the loaded value`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                )
            ),
            crm = CRMEnvelope(
                howWeMet = "At the climbing gym",
                workInformation = "Full-stack at Acme",
                contactInformation = "Prefers email"
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        assertEquals("At the climbing gym", vm.uiState.value.howWeMet)

        vm.onHowWeMetChange("Introduced by Sam")
        vm.onWorkInformationChange("") // blank -> preserve loaded value
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    input.crm?.howWeMet == "Introduced by Sam" &&
                        input.crm?.workInformation == "Full-stack at Acme" &&
                        input.crm?.contactInformation == "Prefers email"
                },
                any()
            )
        }
    }

    @Test
    fun `create mode sends addresses online services links titles and crm strings`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val created = ContactRecordResponse(id = 9, card = Card(name = Name(full = "Carol King")))
        coEvery { contactRepository.createContact(any()) } returns Result.success(created)

        val vm = createViewModel()
        vm.onGivenNameChange("Carol")
        vm.onAddressesChange(
            listOf(
                Address(
                    components = listOf(
                        AddressComponent(kind = "name", value = "1 Main St"),
                        AddressComponent(kind = "locality", value = "Metropolis")
                    )
                )
            )
        )
        vm.onOrganizationNameChange("Daily Planet")
        vm.onTitlesChange(listOf(Title(name = "Reporter", kind = "title")))
        vm.onImppChange(listOf(OnlineService(service = "Signal", uri = "tel:+15550001")))
        vm.onLinksChange(listOf(Resource(uri = "https://example.com")))
        vm.onPersonalInfoChange(listOf(PersonalInfo(kind = "hobby", value = "flying")))
        vm.onHowWeMetChange("At the newsroom")
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.createContact(
                match<ContactRecordInput> { input ->
                    input.card?.addresses?.firstOrNull()?.components?.firstOrNull {
                        it.kind ==
                            "name"
                    }?.value ==
                        "1 Main St" &&
                        input.card?.addresses?.firstOrNull()?.components?.firstOrNull {
                            it.kind ==
                                "locality"
                        }?.value ==
                        "Metropolis" &&
                        input.card?.organizations?.firstOrNull()?.name == "Daily Planet" &&
                        input.card?.titles?.firstOrNull()?.name == "Reporter" &&
                        input.card?.imppAddresses?.firstOrNull()?.uri == "tel:+15550001" &&
                        input.card?.links?.firstOrNull()?.uri == "https://example.com" &&
                        input.card?.personalInfo?.firstOrNull()?.value == "flying" &&
                        input.crm?.howWeMet == "At the newsroom"
                }
            )
        }
    }

    // --- Issue #832: fields with no prior Android UI ---

    @Test
    fun `gender loads from crm gender, not the legacy top-level field`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            gender = "stale-legacy-value",
            card = Card(
                name = Name(
                    full = "Dana",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                )
            ),
            crm = CRMEnvelope(gender = "non-binary")
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()

        assertEquals("non-binary", vm.uiState.value.gender)
    }

    @Test
    fun `editing gender writes to crm gender so it wins over the legacy top-level field on the backend`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                card = Card(
                    name = Name(
                        full = "Dana",
                        components = listOf(
                            com.mycorrhizal.crm.model.network.NameComponent(
                                kind = "given",
                                value = "Dana"
                            )
                        )
                    )
                ),
                crm = CRMEnvelope(gender = "non-binary")
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            coEvery {
                contactRepository.updateContact(
                    5,
                    any(),
                    any()
                )
            } returns Result.success(record)

            val vm = createViewModel(5)
            advanceUntilIdle()

            vm.onGenderChange("genderfluid")
            vm.save()
            advanceUntilIdle()

            coVerify {
                contactRepository.updateContact(
                    5,
                    match<ContactRecordInput> { it.crm?.gender == "genderfluid" },
                    any()
                )
            }
        }

    @Test
    fun `blank gender preserves the loaded value on save`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                )
            ),
            crm = CRMEnvelope(gender = "non-binary")
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        vm.onGenderChange("") // untouched
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { it.crm?.gender == "non-binary" },
                any()
            )
        }
    }

    @Test
    fun `preferred languages round-trip with their context and pref`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                preferredLanguages = listOf(
                    com.mycorrhizal.crm.model.network.LanguagePref(
                        id = "lp1",
                        language = "en",
                        contexts = listOf("work"),
                        pref = 1
                    )
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        assertEquals(
            listOf(
                com.mycorrhizal.crm.model.network.LanguagePref(
                    id = "lp1",
                    language = "en",
                    contexts = listOf("work"),
                    pref = 1
                )
            ),
            vm.uiState.value.preferredLanguages
        )

        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    val pref = input.card?.preferredLanguages?.firstOrNull()
                    pref?.id == "lp1" && pref.language == "en" && pref.contexts == listOf(
                        "work"
                    ) && pref.pref == 1
                },
                any()
            )
        }
    }

    @Test
    fun `speakToAs pronouns and grammatical genders round-trip independently`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                speakToAs = com.mycorrhizal.crm.model.network.SpeakToAs(
                    pronouns = listOf(
                        com.mycorrhizal.crm.model.network.Pronouns(
                            id = "p1",
                            pronouns = "they/them"
                        )
                    ),
                    grammaticalGenders = listOf(
                        com.mycorrhizal.crm.model.network.GrammaticalGender(
                            id = "g1",
                            value = "common",
                            language = "en"
                        )
                    )
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        assertEquals("they/them", vm.uiState.value.pronouns.single().pronouns)
        assertEquals("common", vm.uiState.value.grammaticalGenders.single().value)

        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    val speakToAs = input.card?.speakToAs
                    speakToAs?.pronouns?.firstOrNull()?.id == "p1" &&
                        speakToAs.pronouns?.firstOrNull()?.pronouns == "they/them" &&
                        speakToAs.grammaticalGenders?.firstOrNull()?.id == "g1" &&
                        speakToAs.grammaticalGenders?.firstOrNull()?.value == "common"
                },
                any()
            )
        }
    }

    @Test
    fun `keywords are trimmed deduplicated and dropped when blank`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val created = ContactRecordResponse(id = 9, card = Card(name = Name(full = "Carol")))
        coEvery { contactRepository.createContact(any()) } returns Result.success(created)

        val vm = createViewModel()
        vm.onGivenNameChange("Carol")
        vm.onKeywordsChange(listOf(" hiking ", "hiking", "", "  ", "climbing"))
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.createContact(
                match<ContactRecordInput> { it.card?.keywords == listOf("hiking", "climbing") }
            )
        }
    }

    @Test
    fun `card notes list round-trips and a blank row is dropped on save`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                notes = listOf(
                    CardNote(id = "n1", note = "met at conf"),
                    CardNote(id = "n2", note = "loves coffee")
                )
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.cardNotes.size)

        // Blank out the second note and append a genuinely new (blank) row — both should
        // be absent from the saved list; the untouched first note keeps its id.
        vm.onCardNotesChange(
            listOf(
                vm.uiState.value.cardNotes[0],
                vm.uiState.value.cardNotes[1].copy(note = "  "),
                CardNote(note = "")
            )
        )
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    input.card?.notes == listOf(CardNote(id = "n1", note = "met at conf"))
                },
                any()
            )
        }
    }

    @Test
    fun `the anniversaries list editor and the birthday scalar coexist without clobbering each other`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                card = Card(
                    name = Name(
                        full = "Dana",
                        components = listOf(
                            com.mycorrhizal.crm.model.network.NameComponent(
                                kind = "given",
                                value = "Dana"
                            )
                        )
                    ),
                    anniversaries = listOf(
                        com.mycorrhizal.crm.model.network.Anniversary(
                            kind = "birth",
                            date = com.mycorrhizal.crm.model.network.AnniversaryDate(
                                partial = com.mycorrhizal.crm.model.network.PartialDate(
                                    year = 1990,
                                    month = 6,
                                    day = 15
                                )
                            )
                        ),
                        com.mycorrhizal.crm.model.network.Anniversary(
                            id = "a1",
                            kind = "wedding",
                            date = com.mycorrhizal.crm.model.network.AnniversaryDate(
                                partial = com.mycorrhizal.crm.model.network.PartialDate(
                                    year = 2020,
                                    month = 6,
                                    day = 1
                                )
                            )
                        )
                    )
                )
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            coEvery {
                contactRepository.updateContact(
                    5,
                    any(),
                    any()
                )
            } returns Result.success(record)

            val vm = createViewModel(5)
            advanceUntilIdle()
            // The birth entry stays on the scalar field; the wedding entry loads into the
            // general list — never both, and never neither.
            assertEquals("1990-06-15", vm.uiState.value.birthday)
            assertEquals(listOf("wedding"), vm.uiState.value.anniversaries.map { it.kind })
            assertEquals("a1", vm.uiState.value.anniversaries.single().id)

            // Editing the birthday scalar must not drop the untouched wedding anniversary.
            vm.onBirthdayChange("1990-07-04")
            vm.save()
            advanceUntilIdle()

            coVerify {
                contactRepository.updateContact(
                    5,
                    match<ContactRecordInput> { input ->
                        val anniversaries = input.card?.anniversaries.orEmpty()
                        val birth = anniversaries.firstOrNull { it.kind == "birth" }
                        val wedding = anniversaries.firstOrNull { it.kind == "wedding" }
                        birth?.date?.partial?.month == 7 && birth.date?.partial?.day == 4 &&
                            wedding?.id == "a1" && wedding.date?.partial?.year == 2020
                    },
                    any()
                )
            }
        }

    @Test
    fun `a blank row in the anniversaries list editor is dropped on save`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val created = ContactRecordResponse(id = 9, card = Card(name = Name(full = "Carol")))
        coEvery { contactRepository.createContact(any()) } returns Result.success(created)

        val vm = createViewModel()
        vm.onGivenNameChange("Carol")
        vm.onAnniversariesChange(
            listOf(
                com.mycorrhizal.crm.model.network.Anniversary(
                    kind = "wedding",
                    date = com.mycorrhizal.crm.model.network.AnniversaryDate(
                        partial = com.mycorrhizal.crm.model.network.PartialDate()
                    )
                )
            )
        )
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.createContact(
                match<ContactRecordInput> { it.card?.anniversaries.isNullOrEmpty() }
            )
        }
    }

    @Test
    fun `cardKind round-trips distinctly from crm kind`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(
                name = Name(
                    full = "Dana",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                kind = "org"
            ),
            crm = CRMEnvelope(kind = "human")
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        assertEquals("org", vm.uiState.value.cardKind)
        assertEquals("human", vm.uiState.value.kind)

        vm.onCardKindChange("device")
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    input.card?.kind == "device" &&
                        input.crm?.kind == "human"
                },
                any()
            )
        }
    }

    @Test
    fun `selecting None for cardKind clears it, unlike the preserve-on-blank text fields`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                card = Card(
                    name = Name(
                        full = "Dana",
                        components = listOf(
                            com.mycorrhizal.crm.model.network.NameComponent(
                                kind = "given",
                                value = "Dana"
                            )
                        )
                    ),
                    kind = "org"
                )
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            coEvery {
                contactRepository.updateContact(
                    5,
                    any(),
                    any()
                )
            } returns Result.success(record)

            val vm = createViewModel(5)
            advanceUntilIdle()
            assertEquals("org", vm.uiState.value.cardKind)

            vm.onCardKindChange("") // "None" selected
            vm.save()
            advanceUntilIdle()

            coVerify {
                contactRepository.updateContact(
                    5,
                    match<ContactRecordInput> { it.card?.kind == null },
                    any()
                )
            }
        }

    @Test
    fun `enabledFields resolves from the session and re-emits on change`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        // Re-stub after creation, before advanceUntilIdle — createViewModel()'s own default
        // stub (flowOf(SessionState())) would otherwise win (mockk last-registered-wins), but
        // the ViewModel's init coroutine that actually calls observeSession() hasn't run yet.
        val sessionFlow = kotlinx.coroutines.flow.MutableStateFlow(
            com.mycorrhizal.crm.domain.repository.SessionState()
        )
        io.mockk.every { authRepository.observeSession() } returns sessionFlow
        advanceUntilIdle()

        assertEquals(
            com.mycorrhizal.crm.model.network.DEFAULT_ENABLED_CONTACT_FIELDS,
            vm.uiState.value.enabledFields
        )

        sessionFlow.value = com.mycorrhizal.crm.domain.repository.SessionState(
            enabledContactFields = listOf("emails")
        )
        advanceUntilIdle()

        assertEquals(
            setOf(com.mycorrhizal.crm.model.network.ContactFieldKey.EMAILS),
            vm.uiState.value.enabledFields
        )
    }

    @Test
    fun `type option lists mirror the web contactFields copies`() {
        // M7 test case 6: hardcoded mirrors of frontend/src/contactFields.ts
        // (CONTACT_TYPE_OPTIONS / CONTEXT_OPTIONS / PERSONAL_INFO_KIND_OPTIONS).
        // No dynamic type-list endpoint exists in this codebase, by design.
        assertEquals(listOf("home", "work", "cell", "fax", "other"), CONTACT_TYPE_OPTIONS)
        assertEquals(listOf("private", "work", "school", "billing", "delivery"), CONTEXT_OPTIONS)
        assertEquals(listOf("expertise", "hobby", "interest"), PERSONAL_INFO_KIND_OPTIONS)
        assertEquals(listOf("title", "role"), TitleSpec.typeOptions)
        // Email/Phone/Link share the standard vCard type set; online services use
        // the RFC 9554 context set (web's OnlineServiceEditor).
        assertEquals(EmailSpec.typeOptions, PhoneSpec.typeOptions)
        assertEquals(PhoneSpec.typeOptions, LinkSpec.typeOptions)
        assertEquals(CONTEXT_OPTIONS, OnlineServiceSpec.typeOptions)
    }

    // --- Issue #1665 / ADR 0008: If-Match on save, typed 412 -> conflict dialog, no auto-merge ---

    private fun revisionRecord(revision: Int, given: String = "Dana") = ContactRecordResponse(
        id = 5,
        uid = "u5",
        revision = revision,
        card = Card(
            name = Name(
                components = listOf(
                    com.mycorrhizal.crm.model.network.NameComponent(kind = "given", value = given)
                )
            )
        )
    )

    @Test
    fun `save sends the revision the contact had when the edit began`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { contactRepository.getContact(5) } returns Result.success(revisionRecord(4))
        coEvery {
            contactRepository.updateContact(
                5,
                any(),
                4
            )
        } returns Result.success(revisionRecord(5))

        val vm = createViewModel(5)
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()

        coVerify(exactly = 1) { contactRepository.updateContact(5, any(), 4) }
        assertFalse(vm.uiState.value.conflict)
    }

    @Test
    fun `a 412 on save raises the conflict state instead of an error toast`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { contactRepository.getContact(5) } returns Result.success(revisionRecord(4))
        coEvery { contactRepository.updateContact(5, any(), 4) } returns
            Result.failure(ApiError.PreconditionFailed("stale"))

        val vm = createViewModel(5)
        advanceUntilIdle()
        vm.onGivenNameChange("Edited")
        vm.save()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.conflict)
        assertNull(state.error)
        assertFalse(state.isSaving)
        assertNull(vm.events.value)
        // Nothing merged: the typed edit is still on screen.
        assertEquals("Edited", state.givenName)
    }

    @Test
    fun `keep editing dismisses the conflict and leaves the edit in place`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { contactRepository.getContact(5) } returns Result.success(revisionRecord(4))
        coEvery { contactRepository.updateContact(5, any(), 4) } returns
            Result.failure(ApiError.PreconditionFailed("stale"))

        val vm = createViewModel(5)
        advanceUntilIdle()
        vm.onGivenNameChange("Edited")
        vm.save()
        advanceUntilIdle()
        vm.onConflictKeepEditing()

        assertFalse(vm.uiState.value.conflict)
        assertEquals("Edited", vm.uiState.value.givenName)
    }

    @Test
    fun `load latest discards the edit, refetches, and the next save uses the new revision`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.getContact(5) } returns Result.success(revisionRecord(4))
            coEvery { contactRepository.updateContact(5, any(), 4) } returns
                Result.failure(ApiError.PreconditionFailed("stale"))
            coEvery {
                contactRepository.updateContact(
                    5,
                    any(),
                    6
                )
            } returns Result.success(revisionRecord(7))

            val vm = createViewModel(5)
            advanceUntilIdle()
            vm.onGivenNameChange("Edited")
            vm.save()
            advanceUntilIdle()

            coEvery {
                contactRepository.getContact(
                    5
                )
            } returns Result.success(revisionRecord(6, given = "Server"))
            vm.onConflictLoadLatest()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.conflict)
            assertEquals("Server", vm.uiState.value.givenName)
            vm.save()
            advanceUntilIdle()
            coVerify(exactly = 1) { contactRepository.updateContact(5, any(), 6) }
            assertEquals(ContactFormEvent.Saved, vm.events.value)
        }

    // --- ADR 0031 / issue #1287: the explicit per-address geocode lookup ---

    private fun recordWithAddresses(vararg addresses: Address) = ContactRecordResponse(
        id = 5,
        uid = "u5",
        card = Card(
            name = Name(
                components = listOf(
                    com.mycorrhizal.crm.model.network.NameComponent(kind = "given", value = "Dana")
                )
            ),
            addresses = addresses.toList()
        ),
        crm = CRMEnvelope()
    )

    private suspend fun kotlinx.coroutines.test.TestScope.editVm(
        vararg addresses: Address
    ): ContactFormViewModel {
        coEvery {
            contactRepository.getContact(
                5
            )
        } returns Result.success(recordWithAddresses(*addresses))
        val vm = createViewModel(5)
        advanceUntilIdle()
        return vm
    }

    private fun draftResult(coordinates: String) =
        Result.success(GeocodeDraftResponse(coordinates = coordinates, cached = false))

    private fun streetAddress(id: String?, street: String, sensitivity: String? = null) = Address(
        id = id,
        sensitivity = sensitivity,
        components = listOf(
            AddressComponent(kind = "name", value = street),
            AddressComponent(kind = "locality", value = "Springfield"),
            AddressComponent(kind = "postcode", value = "62701"),
            AddressComponent(kind = "country", value = "US")
        )
    )

    @Test
    fun `find coordinates sends the row's text to the draft route and writes the result onto the form only`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = editVm(streetAddress("a1", "1 Main St"), Address(id = "a2"))
            coEvery {
                mapRepository.geocodeAddressDraft(
                    5,
                    any()
                )
            } returns draftResult("geo:48.85,2.35")

            vm.onFindCoordinates("a1")
            assertEquals(setOf("a1"), vm.uiState.value.geocodeInFlight)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals("geo:48.85,2.35", state.addresses.first { it.id == "a1" }.coordinates)
            assertNull(state.addresses.first { it.id == "a2" }.coordinates)
            assertTrue(state.geocodeInFlight.isEmpty())
            assertTrue(state.geocodeErrors.isEmpty())
            coVerify(exactly = 1) {
                mapRepository.geocodeAddressDraft(
                    5,
                    GeocodeDraftRequest(
                        street = "1 Main St",
                        city = "Springfield",
                        region = "",
                        postal = "62701",
                        country = "US",
                        sensitivity = ""
                    )
                )
            }
            // Nothing is persisted by the lookup: no save, no update. Discard == leave.
            coVerify(exactly = 0) { contactRepository.updateContact(any(), any(), any()) }
        }

    @Test
    fun `an unsaved edit to the row is what gets geocoded`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = editVm(streetAddress("a1", "1 Main St"))
        vm.onAddressesChange(listOf(streetAddress("a1", "99 Edited Rd")))
        coEvery { mapRepository.geocodeAddressDraft(5, any()) } returns draftResult("geo:1,2")

        vm.onFindCoordinates("a1")
        advanceUntilIdle()

        coVerify(
            exactly = 1
        ) { mapRepository.geocodeAddressDraft(5, match { it.street == "99 Edited Rd" }) }
    }

    @Test
    fun `a new row with no id can be geocoded and is keyed by position`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = editVm(Address(id = "a1"))
            vm.onAddressesChange(listOf(Address(id = "a1"), streetAddress(null, "5 New Ave")))
            coEvery { mapRepository.geocodeAddressDraft(5, any()) } returns draftResult("geo:7,8")

            vm.onFindCoordinates("row-1")
            assertEquals(setOf("row-1"), vm.uiState.value.geocodeInFlight)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals("geo:7,8", state.addresses[1].coordinates)
            assertNull(state.addresses[0].coordinates)
            coVerify(
                exactly = 1
            ) { mapRepository.geocodeAddressDraft(5, match { it.street == "5 New Ave" }) }
        }

    @Test
    fun `removing an earlier new row mid-lookup does not move the result onto another address`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = editVm(Address(id = "a1"))
            val rowA = streetAddress("new-A", "1 A St")
            val rowB = streetAddress("new-B", "2 B St")
            vm.onAddressesChange(listOf(Address(id = "a1"), rowA, rowB))
            val response = kotlinx.coroutines.CompletableDeferred<Result<GeocodeDraftResponse>>()
            coEvery { mapRepository.geocodeAddressDraft(5, any()) } coAnswers { response.await() }

            vm.onFindCoordinates("new-B")
            advanceUntilIdle()
            // The user removes row A while the request is in flight.
            vm.onAddressesChange(listOf(Address(id = "a1"), rowB))
            response.complete(draftResult("geo:7,8"))
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(listOf("a1", "new-B"), state.addresses.map { it.id })
            assertNull(state.addresses.first { it.id == "a1" }.coordinates)
            assertEquals("geo:7,8", state.addresses.first { it.id == "new-B" }.coordinates)
            assertTrue(state.geocodeInFlight.isEmpty())
        }

    @Test
    fun `a failed lookup records the message by row key and leaves coordinates alone`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = editVm(Address(id = "a1", coordinates = "geo:1,2"))
            coEvery { mapRepository.geocodeAddressDraft(5, any()) } returns Result.failure(
                ApiError.Client(422, "geocoding is not enabled on this server")
            )

            vm.onFindCoordinates("a1")
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(
                "geocoding is not enabled on this server",
                state.geocodeErrors["a1"]?.message
            )
            assertEquals("geo:1,2", state.addresses.single().coordinates)
            assertTrue(state.geocodeInFlight.isEmpty())
        }

    @Test
    fun `retrying clears the previous error`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = editVm(Address(id = "a1"))
        coEvery {
            mapRepository.geocodeAddressDraft(
                5,
                any()
            )
        } returns Result.failure(ApiError.Client(422, "nope"))
        vm.onFindCoordinates("a1")
        advanceUntilIdle()
        assertEquals("nope", vm.uiState.value.geocodeErrors["a1"]?.message)

        coEvery { mapRepository.geocodeAddressDraft(5, any()) } returns draftResult("geo:1,2")
        vm.onFindCoordinates("a1")
        assertTrue(vm.uiState.value.geocodeErrors.isEmpty())
        advanceUntilIdle()
        assertEquals("geo:1,2", vm.uiState.value.addresses.single().coordinates)
    }

    @Test
    fun `private and secret addresses are never sent to the geocoder`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = editVm(
                Address(id = "p", sensitivity = "private"),
                Address(id = "s", sensitivity = "secret")
            )

            vm.onFindCoordinates("p")
            vm.onFindCoordinates("s")
            advanceUntilIdle()

            coVerify(exactly = 0) { mapRepository.geocodeAddressDraft(any(), any()) }
            assertTrue(vm.uiState.value.geocodeInFlight.isEmpty())
        }

    @Test
    fun `flipping a row to private after loading it as normal blocks the lookup`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = editVm(Address(id = "a1"))
            vm.onAddressesChange(listOf(Address(id = "a1", sensitivity = "private")))

            vm.onFindCoordinates("a1")
            advanceUntilIdle()

            coVerify(exactly = 0) { mapRepository.geocodeAddressDraft(any(), any()) }
        }

    @Test
    fun `a local profile never sends a geocode request and reports itself local`() =
        runTest(mainDispatcherRule.testDispatcher) {
            activeProfile.value = ServerProfile("loc", ServerProfileKind.Local, "On this device")
            val vm = editVm(Address(id = "a1"))
            assertTrue(vm.uiState.value.localProfile)

            vm.onFindCoordinates("a1")
            advanceUntilIdle()

            coVerify(exactly = 0) { mapRepository.geocodeAddressDraft(any(), any()) }
            assertTrue(vm.uiState.value.geocodeInFlight.isEmpty())
        }

    @Test
    fun `a remote profile is not local`() = runTest(mainDispatcherRule.testDispatcher) {
        assertFalse(editVm(Address(id = "a1")).uiState.value.localProfile)
    }

    @Test
    fun `a second tap while a lookup is in flight does not send another request`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = editVm(Address(id = "a1"))
            coEvery { mapRepository.geocodeAddressDraft(5, any()) } returns draftResult("geo:1,2")

            vm.onFindCoordinates("a1")
            vm.onFindCoordinates("a1")
            advanceUntilIdle()

            coVerify(exactly = 1) { mapRepository.geocodeAddressDraft(5, any()) }
        }

    @Test
    fun `an unknown row key or an unsaved contact does nothing`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val edit = editVm(Address(id = "a1"))
            edit.onFindCoordinates("missing")

            val create = createViewModel()
            create.onAddressesChange(listOf(Address(id = "a1")))
            create.onFindCoordinates("a1")
            advanceUntilIdle()

            coVerify(exactly = 0) { mapRepository.geocodeAddressDraft(any(), any()) }
        }

    @Test
    fun `sensitivity survives loading and saving the form`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = editVm(
            Address(
                id = "a1",
                sensitivity = "secret",
                coordinates = "geo:1,2",
                components = listOf(AddressComponent(kind = "name", value = "1 Secret Way"))
            )
        )

        val saved = vm.uiState.value.toInput(null).card?.addresses?.single()

        assertEquals("secret", saved?.sensitivity)
        assertEquals("geo:1,2", saved?.coordinates)
    }

    // --- Issue #1734: crm.ambient ---

    /** Loads contact 5 whose `crm.ambient` is [stored], optionally applies [edit], saves, and
     *  returns the `ContactRecordInput` that was PUT. */
    private fun kotlinx.coroutines.test.TestScope.saveWithAmbient(
        stored: Boolean?,
        edit: (ContactFormViewModel) -> Unit = {}
    ): ContactRecordInput {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(name = Name(full = "Dana White")),
            crm = CRMEnvelope(howWeMet = "Work", ambient = stored)
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        val captured = io.mockk.slot<ContactRecordInput>()
        coEvery {
            contactRepository.updateContact(
                5,
                capture(captured),
                any()
            )
        } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()
        vm.onGivenNameChange("Dana")
        edit(vm)
        vm.save()
        advanceUntilIdle()
        return captured.captured
    }

    @Test
    fun `the form reads crm ambient into state`() = runTest(mainDispatcherRule.testDispatcher) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(name = Name(full = "Dana White")),
            crm = CRMEnvelope(ambient = true)
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = createViewModel(5)
        advanceUntilIdle()

        assertEquals(true, vm.uiState.value.ambient)
    }

    @Test
    fun `an untouched true flag is sent back as true`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        assertEquals(true, saveWithAmbient(stored = true).crm?.ambient)
    }

    @Test
    fun `an untouched absent flag stays absent and is not invented as false`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        assertNull(saveWithAmbient(stored = null).crm?.ambient)
    }

    @Test
    fun `an untouched explicit false is sent back as false`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        assertEquals(false, saveWithAmbient(stored = false).crm?.ambient)
    }

    @Test
    fun `turning the toggle on writes true`() = runTest(mainDispatcherRule.testDispatcher) {
        assertEquals(true, saveWithAmbient(stored = null) { it.onAmbientChange(true) }.crm?.ambient)
    }

    @Test
    fun `turning the toggle off writes an explicit false so the server clears it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            assertEquals(
                false,
                saveWithAmbient(stored = true) { it.onAmbientChange(false) }.crm?.ambient
            )
        }

    @Test
    fun `saving other edits leaves the rest of crm alongside the flag`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val input = saveWithAmbient(stored = true)
        assertEquals("Work", input.crm?.howWeMet)
    }

    @Test
    fun `a new contact sends no flag until the toggle is used`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        advanceUntilIdle()
        assertNull(vm.uiState.value.toInput(null).crm?.ambient)

        vm.onAmbientChange(true)
        assertEquals(true, vm.uiState.value.toInput(null).crm?.ambient)
    }

    // Issue #2302 / ADR 0043: an `ent-` ORG/ADR is the server's projection of a linked entity, never
    // the contact's own value. The edit form must neither show it as editable nor write it back.

    private fun projectedRecord() = ContactRecordResponse(
        id = 5,
        card = Card(
            name = Name(
                full = "Dana White",
                components = listOf(
                    com.mycorrhizal.crm.model.network.NameComponent(kind = "given", value = "Dana")
                )
            ),
            organizations = listOf(Organization(id = "ent-l1", name = "Acme")),
            addresses = listOf(
                Address(id = "ent-l2", full = "1 High St"),
                Address(id = "a1", full = "2 Low St")
            )
        )
    )

    @Test
    fun `a projected address is not loaded into the editable addresses`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { contactRepository.getContact(5) } returns Result.success(projectedRecord())
        val vm = createViewModel(5)
        advanceUntilIdle()
        assertEquals(listOf("a1"), vm.uiState.value.addresses.map { it.id })
    }

    @Test
    fun `a projected organization is not the form's organization and typing one adds an own entry`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.getContact(5) } returns Result.success(projectedRecord())
            coEvery { contactRepository.updateContact(5, any(), any()) } returns
                Result.success(projectedRecord())
            val vm = createViewModel(5)
            advanceUntilIdle()
            assertEquals("", vm.uiState.value.organizationName)

            vm.onOrganizationNameChange("Globex")
            vm.save()
            advanceUntilIdle()

            coVerify {
                contactRepository.updateContact(
                    5,
                    match<ContactRecordInput> { input ->
                        val orgs = input.card?.organizations.orEmpty()
                        orgs.size == 1 && orgs.single().name == "Globex" &&
                            orgs.single().id?.startsWith("ent-") != true
                    },
                    any()
                )
            }
        }

    @Test
    fun `saving the form never sends a projected organization or address`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { contactRepository.getContact(5) } returns Result.success(projectedRecord())
        coEvery { contactRepository.updateContact(5, any(), any()) } returns
            Result.success(projectedRecord())
        val vm = createViewModel(5)
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    input.card?.organizations.orEmpty().none {
                        it.id?.startsWith(
                            "ent-"
                        ) == true
                    } &&
                        input.card?.addresses.orEmpty().none {
                            it.id?.startsWith(
                                "ent-"
                            ) == true
                        } &&
                        input.card?.addresses?.map { it.id } == listOf("a1")
                },
                any()
            )
        }
    }

    // --- Issue #3874: link-type service suggestions -------------------------

    private val configuredLinkTypes = listOf(
        LinkFieldType(
            id = "signal",
            name = "Signal",
            protocol = "https://signal.me/#p/{value}",
            category = "messaging",
            position = 1
        ),
        LinkFieldType(
            id = "instagram",
            name = "Instagram",
            protocol = "https://instagram.com/{value}",
            category = "social",
            position = 2
        ),
        LinkFieldType(
            id = "other",
            name = "Other service",
            protocol = "https://example.com/{value}",
            category = "other",
            position = 3
        )
    )

    @Test
    fun `link types load once and split messaging suggestions from all suggestions`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        coEvery { linkFieldTypeRepository.list() } returns Result.success(configuredLinkTypes)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(configuredLinkTypes, state.linkFieldTypes)
        assertEquals(listOf("Signal"), state.serviceSuggestionsMessaging)
        assertEquals(
            listOf("Signal", "Instagram", "Other service"),
            state.serviceSuggestionsAll
        )
        coVerify(exactly = 1) { linkFieldTypeRepository.list() }
    }

    @Test
    fun `a failed link-type load leaves suggestion lists empty without an error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        coEvery { linkFieldTypeRepository.list() } returns
            Result.failure(RuntimeException("offline"))
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.linkFieldTypes.isEmpty())
        assertTrue(state.serviceSuggestionsMessaging.isEmpty())
        assertTrue(state.serviceSuggestionsAll.isEmpty())
        assertNull(state.error)
        assertNull(state.errorRes)
    }

    @Test
    fun `an empty link-type list leaves suggestion lists empty without an error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        coEvery { linkFieldTypeRepository.list() } returns Result.success(emptyList())
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.linkFieldTypes.isEmpty())
        assertTrue(state.serviceSuggestionsMessaging.isEmpty())
        assertTrue(state.serviceSuggestionsAll.isEmpty())
        assertNull(state.error)
        assertNull(state.errorRes)
    }

    @Test
    fun `saving an online service keeps the picked service name and stores no type id`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val created = ContactRecordResponse(id = 9, card = Card(name = Name(full = "Carol King")))
        coEvery { contactRepository.createContact(any()) } returns Result.success(created)
        val vm = createViewModel()
        coEvery { linkFieldTypeRepository.list() } returns Result.success(configuredLinkTypes)
        advanceUntilIdle()

        vm.onGivenNameChange("Carol")
        vm.onSocialChange(listOf(OnlineService(service = "Instagram", uri = "alice")))
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.createContact(
                match<ContactRecordInput> { input ->
                    input.card?.socialProfiles?.single() ==
                        OnlineService(service = "Instagram", uri = "alice")
                }
            )
        }
    }

    @Test
    fun `cached link types from observe are available before the network refresh fails`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = createViewModel()
            io.mockk.every { linkFieldTypeRepository.observe() } returns
                kotlinx.coroutines.flow.flowOf(configuredLinkTypes)
            coEvery { linkFieldTypeRepository.list() } returns
                Result.failure(RuntimeException("offline"))
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(configuredLinkTypes, state.linkFieldTypes)
            assertEquals(
                listOf("Signal", "Instagram", "Other service"),
                state.serviceSuggestionsAll
            )
            assertNull(state.error)
            assertNull(state.errorRes)
            coVerify(exactly = 1) { linkFieldTypeRepository.list() }

            val spec = LinkAwareOnlineServiceSpec(state.linkFieldTypes)
            val row = spec.withValue(spec.withServiceName(spec.blank(), "Instagram"), "alice")
            assertEquals(OnlineService(service = "Instagram", user = "alice"), row)
        }

    @Test
    fun `brief cache gaps from observe do not clear the loaded link types`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = createViewModel()
            io.mockk.every { linkFieldTypeRepository.observe() } returns
                kotlinx.coroutines.flow.flowOf(configuredLinkTypes, emptyList())
            coEvery { linkFieldTypeRepository.list() } returns
                Result.failure(RuntimeException("offline"))
            advanceUntilIdle()

            assertEquals(configuredLinkTypes, vm.uiState.value.linkFieldTypes)
            assertEquals(
                listOf("Signal", "Instagram", "Other service"),
                vm.uiState.value.serviceSuggestionsAll
            )
        }

    // --- Issue #3889: canonical online-service user storage -----------------

    @Test
    fun `picking the service then typing a handle saves service and user with no uri`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val created = ContactRecordResponse(id = 9, card = Card(name = Name(full = "Carol King")))
        coEvery { contactRepository.createContact(any()) } returns Result.success(created)
        val vm = createViewModel()
        coEvery { linkFieldTypeRepository.list() } returns Result.success(configuredLinkTypes)
        advanceUntilIdle()

        val spec = LinkAwareOnlineServiceSpec(vm.uiState.value.linkFieldTypes)
        val row = spec.withValue(spec.withServiceName(spec.blank(), "Instagram"), "alice")
        vm.onGivenNameChange("Carol")
        vm.onSocialChange(listOf(row))
        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.createContact(
                match<ContactRecordInput> { input ->
                    val social = input.card?.socialProfiles?.single()
                    social == OnlineService(service = "Instagram", user = "alice") &&
                        social.uri == null
                }
            )
        }
    }

    @Test
    fun `an untouched legacy uri handle is shown and saved unchanged`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val legacy = OnlineService(id = "s1", service = "Instagram", uri = "alice")
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                socialProfiles = listOf(legacy)
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)
        val vm = createViewModel(5)
        coEvery { linkFieldTypeRepository.list() } returns Result.success(configuredLinkTypes)
        advanceUntilIdle()

        val state = vm.uiState.value
        val spec = LinkAwareOnlineServiceSpec(state.linkFieldTypes)
        assertEquals("alice", spec.value(state.socialProfiles.single()))

        vm.save()
        advanceUntilIdle()

        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    input.card?.socialProfiles?.single() == legacy
                },
                any()
            )
        }
    }

    @Test
    fun `with no link types loaded editing rows keeps the pre-existing behaviour`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val legacy = OnlineService(id = "s1", service = "Instagram", user = "alice")
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(
                name = Name(
                    full = "Dana White",
                    components = listOf(
                        com.mycorrhizal.crm.model.network.NameComponent(
                            kind = "given",
                            value = "Dana"
                        )
                    )
                ),
                socialProfiles = listOf(legacy)
            )
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, any(), any()) } returns Result.success(record)
        val vm = createViewModel(5)
        coEvery { linkFieldTypeRepository.list() } returns
            Result.failure(RuntimeException("offline"))
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.linkFieldTypes.isEmpty())
        val spec = LinkAwareOnlineServiceSpec(state.linkFieldTypes)
        val edited = spec.withValue(state.socialProfiles.single(), "bob")
        assertEquals(
            OnlineServiceSpec.withValue(legacy, "bob"),
            edited
        )

        vm.onSocialChange(listOf(edited))
        vm.save()
        advanceUntilIdle()
        coVerify {
            contactRepository.updateContact(
                5,
                match<ContactRecordInput> { input ->
                    input.card?.socialProfiles?.single() ==
                        OnlineService(id = "s1", service = "Instagram", uri = "bob")
                },
                any()
            )
        }
    }

    // --- #4187: a lookup follows its row, not its position ---

    private fun kotlinx.coroutines.test.TestScope.startGatedLookup(
        vm: ContactFormViewModel,
        rowKey: String
    ): kotlinx.coroutines.CompletableDeferred<Result<GeocodeDraftResponse>> {
        val response = kotlinx.coroutines.CompletableDeferred<Result<GeocodeDraftResponse>>()
        coEvery { mapRepository.geocodeAddressDraft(5, any()) } coAnswers { response.await() }
        vm.onFindCoordinates(rowKey)
        advanceUntilIdle()
        return response
    }

    @Test
    fun `removing an earlier existing address mid-lookup does not move a new row's result`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = editVm(Address(id = "a1"))
            val rowB = streetAddress(null, "2 B St")
            val rowC = streetAddress(null, "3 C St")
            vm.onAddressesChange(listOf(Address(id = "a1"), rowB, rowC))
            val response = startGatedLookup(vm, "row-1")

            vm.onAddressesChange(listOf(rowB, rowC))
            // The spinner moves with the row.
            assertEquals(setOf("row-0"), vm.uiState.value.geocodeInFlight)
            response.complete(draftResult("geo:7,8"))
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals("geo:7,8", state.addresses[0].coordinates)
            assertNull(state.addresses[1].coordinates)
            assertTrue(state.geocodeInFlight.isEmpty())
        }

    @Test
    fun `removing the target new row mid-lookup updates no other address`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = editVm(Address(id = "a1"))
            val rowB = streetAddress(null, "2 B St")
            val rowC = streetAddress(null, "3 C St")
            vm.onAddressesChange(listOf(Address(id = "a1"), rowB, rowC))
            val response = startGatedLookup(vm, "row-1")

            vm.onAddressesChange(listOf(Address(id = "a1"), rowC))
            assertTrue(vm.uiState.value.geocodeInFlight.isEmpty())
            response.complete(draftResult("geo:7,8"))
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(listOf(null, null), state.addresses.map { it.coordinates })
            assertTrue(state.geocodeErrors.isEmpty())
            assertTrue(state.geocodeAddressChanged.isEmpty())
        }

    @Test
    fun `editing a saved row's street mid-lookup drops the result and says the address changed`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = editVm(streetAddress("a1", "1 Main St"))
            val response = startGatedLookup(vm, "a1")

            vm.onAddressesChange(listOf(streetAddress("a1", "99 Edited Rd")))
            assertEquals(setOf("a1"), vm.uiState.value.geocodeInFlight)
            response.complete(draftResult("geo:7,8"))
            advanceUntilIdle()

            val state = vm.uiState.value
            assertNull(state.addresses.single().coordinates)
            assertEquals(setOf("a1"), state.geocodeAddressChanged)
            assertTrue(state.geocodeInFlight.isEmpty())

            // Asking again clears the notice and applies the new result.
            coEvery { mapRepository.geocodeAddressDraft(5, any()) } returns draftResult("geo:1,2")
            vm.onFindCoordinates("a1")
            assertTrue(vm.uiState.value.geocodeAddressChanged.isEmpty())
            advanceUntilIdle()
            assertEquals("geo:1,2", vm.uiState.value.addresses.single().coordinates)
        }

    @Test
    fun `editing a new row's street mid-lookup drops the result`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = editVm(Address(id = "a1"))
            vm.onAddressesChange(listOf(Address(id = "a1"), streetAddress(null, "2 B St")))
            val response = startGatedLookup(vm, "row-1")

            vm.onAddressesChange(listOf(Address(id = "a1"), streetAddress(null, "2 B Street")))
            response.complete(draftResult("geo:7,8"))
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(listOf(null, null), state.addresses.map { it.coordinates })
            assertTrue(state.geocodeInFlight.isEmpty())
            assertTrue(state.geocodeAddressChanged.isEmpty())
        }

    @Test
    fun `a failed lookup reports the error on the row that asked after an earlier row is removed`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = editVm(Address(id = "a1"))
            val rowB = streetAddress(null, "2 B St")
            vm.onAddressesChange(listOf(Address(id = "a1"), rowB))
            val response = startGatedLookup(vm, "row-1")

            vm.onAddressesChange(listOf(rowB))
            response.complete(Result.failure(ApiError.Client(422, "no match")))
            advanceUntilIdle()

            assertEquals(setOf("row-0"), vm.uiState.value.geocodeErrors.keys)
            assertTrue(vm.uiState.value.geocodeInFlight.isEmpty())

            // The error keeps following the row, and goes when the row does.
            vm.onAddressesChange(listOf(Address(id = "a1"), rowB))
            assertEquals(setOf("row-1"), vm.uiState.value.geocodeErrors.keys)
            vm.onAddressesChange(listOf(Address(id = "a1")))
            assertTrue(vm.uiState.value.geocodeErrors.isEmpty())
        }

    // --- #4192: the birth anniversary keeps its identity ---

    private val birthPlace = streetAddress(null, "1 Birth Rd")

    private fun birthAnniversary(date: AnniversaryDate) =
        Anniversary(id = "birth-1", kind = "birth", date = date, place = birthPlace)

    private fun kotlinx.coroutines.test.TestScope.savedAnniversaries(
        stored: List<Anniversary>?,
        edit: (ContactFormViewModel) -> Unit
    ): List<Anniversary> {
        val base = recordWithAddresses()
        val record = base.copy(card = base.card?.copy(anniversaries = stored))
        val input = io.mockk.slot<ContactRecordInput>()
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.updateContact(5, capture(input), any()) } returns
            Result.success(record)
        val vm = createViewModel(5)
        advanceUntilIdle()
        edit(vm)
        vm.save()
        advanceUntilIdle()
        return input.captured.card?.anniversaries.orEmpty()
    }

    @Test
    fun `editing the birthday preserves the birth anniversary id and place`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val wedding = Anniversary(
            id = "w1",
            kind = "wedding",
            date = AnniversaryDate(partial = PartialDate(2020, 6, 1)),
            place = birthPlace
        )
        val saved = savedAnniversaries(
            listOf(birthAnniversary(AnniversaryDate(partial = PartialDate(1990, 6, 15))), wedding)
        ) { it.onBirthdayChange("1990-07-04") }

        assertEquals(
            listOf(
                wedding,
                birthAnniversary(AnniversaryDate(partial = PartialDate(1990, 7, 4)))
            ),
            saved
        )
    }

    @Test
    fun `a blank birthday round-trips the existing birth anniversary`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val stored = birthAnniversary(AnniversaryDate(partial = PartialDate(1990, 6, 15)))
        val saved = savedAnniversaries(listOf(stored)) { it.onBirthdayChange("") }

        assertEquals(listOf(stored), saved)
    }

    @Test
    fun `an unchanged birthday is sent back exactly as loaded`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val stored = birthAnniversary(
            AnniversaryDate(
                partial = PartialDate(1990, 6, 15, calendarScale = "gregorian"),
                timestamp = "1990-06-15T04:00:00Z"
            )
        )
        val saved = savedAnniversaries(listOf(stored)) { it.onSurnameChange("White") }

        assertEquals(listOf(stored), saved)
    }

    @Test
    fun `adding a birthday when none existed sends a new birth anniversary`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val saved = savedAnniversaries(null) { it.onBirthdayChange("--12-25") }

        assertEquals(
            listOf(
                Anniversary(
                    kind = "birth",
                    date = AnniversaryDate(partial = PartialDate(month = 12, day = 25))
                )
            ),
            saved
        )
    }
}
