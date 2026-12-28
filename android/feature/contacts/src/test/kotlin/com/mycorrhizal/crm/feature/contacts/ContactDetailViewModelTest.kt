package com.mycorrhizal.crm.feature.contacts

import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.AttachmentRepository
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.CadencePolicyRepository
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.domain.repository.ContactFieldVisibilityRepository
import com.mycorrhizal.crm.domain.repository.ContactImageRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ContactScoreRepository
import com.mycorrhizal.crm.domain.repository.ConversationAgendaRepository
import com.mycorrhizal.crm.domain.repository.EntityRepository
import com.mycorrhizal.crm.domain.repository.ExternalActivityRepository
import com.mycorrhizal.crm.domain.repository.ExternalIdentityRepository
import com.mycorrhizal.crm.domain.repository.FieldDefinitionRepository
import com.mycorrhizal.crm.domain.repository.GiftRepository
import com.mycorrhizal.crm.domain.repository.HouseholdRepository
import com.mycorrhizal.crm.domain.repository.ImmichRepository
import com.mycorrhizal.crm.domain.repository.LifeEventRepository
import com.mycorrhizal.crm.domain.repository.LinkFieldTypeRepository
import com.mycorrhizal.crm.domain.repository.MemberHousehold
import com.mycorrhizal.crm.domain.repository.NextcloudRepository
import com.mycorrhizal.crm.domain.repository.OccasionObligationRepository
import com.mycorrhizal.crm.domain.repository.PaperlessRepository
import com.mycorrhizal.crm.domain.repository.PreferenceRepository
import com.mycorrhizal.crm.domain.repository.RelationshipEdgeRepository
import com.mycorrhizal.crm.domain.repository.ReminderRepository
import com.mycorrhizal.crm.domain.repository.SeafileRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.domain.repository.TagRepository
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.model.network.AttachmentListResponse
import com.mycorrhizal.crm.model.network.CRMEnvelope
import com.mycorrhizal.crm.model.network.CadencePolicy
import com.mycorrhizal.crm.model.network.CadencePolicyInput
import com.mycorrhizal.crm.model.network.Card
import com.mycorrhizal.crm.model.network.ContactEntityLink
import com.mycorrhizal.crm.model.network.ContactFieldKey
import com.mycorrhizal.crm.model.network.ContactFieldValuesInput
import com.mycorrhizal.crm.model.network.ContactFieldVisibility
import com.mycorrhizal.crm.model.network.ContactFieldVisibilityInput
import com.mycorrhizal.crm.model.network.ContactPhoto
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.ContactScoreResponse
import com.mycorrhizal.crm.model.network.ContactTargetClosenessResponse
import com.mycorrhizal.crm.model.network.ConversationAgenda
import com.mycorrhizal.crm.model.network.ExternalActivity
import com.mycorrhizal.crm.model.network.ExternalIdentity
import com.mycorrhizal.crm.model.network.FieldDefinition
import com.mycorrhizal.crm.model.network.FieldValue
import com.mycorrhizal.crm.model.network.Gift
import com.mycorrhizal.crm.model.network.ImmichPerson
import com.mycorrhizal.crm.model.network.LifeEvent
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.LinkFieldTypeInput
import com.mycorrhizal.crm.model.network.Name
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.model.network.OccasionObligation
import com.mycorrhizal.crm.model.network.PaperlessDocument
import com.mycorrhizal.crm.model.network.Preference
import com.mycorrhizal.crm.model.network.RelationshipEdge
import com.mycorrhizal.crm.model.network.ResolvedFieldVisibility
import com.mycorrhizal.crm.model.network.SeafileItem
import com.mycorrhizal.crm.model.network.SeafileLibrary
import com.mycorrhizal.crm.model.network.SeafileLinkRequest
import com.mycorrhizal.crm.model.network.WebDAVItem
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant

class ContactDetailViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val contactRepository = mockk<ContactRepository>()
    private val contactFieldVisibilityRepository = mockk<ContactFieldVisibilityRepository>()
    private val reminderRepository = mockk<ReminderRepository>()
    private val authRepository = mockk<AuthRepository>()
    private val fieldDefinitionRepository = mockk<FieldDefinitionRepository>()
    private val circleRepository = mockk<CircleRepository>()
    private val tagRepository = mockk<TagRepository>()
    private val externalIdentityRepository = mockk<ExternalIdentityRepository>()
    private val immichRepository = mockk<ImmichRepository>()
    private val externalActivityRepository = mockk<ExternalActivityRepository>()
    private val unsentItems = MutableStateFlow<List<UnsentItem>>(emptyList())
    private val unsentRepository = mockk<UnsentRepository> {
        every { observeItems() } returns unsentItems
    }
    private val paperlessRepository = mockk<PaperlessRepository>()
    private val seafileRepository = mockk<SeafileRepository>()
    private val nextcloudRepository = mockk<NextcloudRepository>()
    private val contactScoreRepository = mockk<ContactScoreRepository>()
    private val lifeEventRepository = mockk<LifeEventRepository>()
    private val giftRepository = mockk<GiftRepository>()
    private val preferenceRepository = mockk<PreferenceRepository>()
    private val conversationAgendaRepository = mockk<ConversationAgendaRepository>()
    private val relationshipEdgeRepository = mockk<RelationshipEdgeRepository>()
    private val attachmentRepository = mockk<AttachmentRepository>()
    private val cadencePolicyRepository = mockk<CadencePolicyRepository>()
    private val entityRepository = mockk<EntityRepository>()
    private val householdRepository = mockk<HouseholdRepository>()
    private val occasionObligationRepository = mockk<OccasionObligationRepository>()
    private val contactImageRepository = mockk<ContactImageRepository>()

    // Issue #3875: a cache-backed fake, so observe() and list() agree as they do in production.
    private val linkFieldTypeRepository = FakeLinkFieldTypeRepository()

    // Issue #3172: what the contact-page household lookup returns; empty = in no household.
    private var memberHouseholds: List<MemberHousehold> = emptyList()

    private fun viewModel(
        id: Int,
        dateFormat: String? = null,
        selfContactVCardUid: String? = null,
        enabledContactFields: List<String>? = null,
        fieldVisibility: ContactFieldVisibility = ContactFieldVisibility(),
        session: Flow<SessionState> = flowOf(
            SessionState(
                dateFormat = dateFormat,
                selfContactVCardUid = selfContactVCardUid,
                enabledContactFields = enabledContactFields
            )
        )
    ): ContactDetailViewModel {
        coEvery { contactRepository.getDeviceLookupKey(any()) } returns null
        every { authRepository.observeSession() } returns session
        coEvery { fieldDefinitionRepository.list() } returns Result.success(emptyList())
        coEvery {
            fieldDefinitionRepository.contactValues(
                any()
            )
        } returns Result.success(emptyList())
        stubMemberships()
        stubCompletions()
        stubExternalLinks()
        stubScore()
        stubCounts()
        coEvery {
            contactFieldVisibilityRepository.get(any())
        } returns Result.success(fieldVisibility)
        return ContactDetailViewModel(
            contactRepository,
            contactFieldVisibilityRepository,
            reminderRepository,
            authRepository,
            fieldDefinitionRepository,
            circleRepository,
            tagRepository,
            externalIdentityRepository,
            immichRepository,
            externalActivityRepository,
            unsentRepository,
            paperlessRepository,
            seafileRepository,
            nextcloudRepository,
            contactScoreRepository,
            lifeEventRepository,
            giftRepository,
            preferenceRepository,
            conversationAgendaRepository,
            relationshipEdgeRepository,
            attachmentRepository,
            cadencePolicyRepository,
            entityRepository,
            householdRepository,
            occasionObligationRepository,
            contactImageRepository,
            linkFieldTypeRepository,
            SavedStateHandle(mapOf("contactId" to id))
        )
    }

    /**
     * Issue #220/#236: default stubs for the External Links panel's loads
     * (run on every load()) — Immich plus the three file-system
     * "configured" gates.
     */
    private fun stubExternalLinks() {
        coEvery {
            externalIdentityRepository.listForContact(
                any()
            )
        } returns Result.success(emptyList())
        coEvery { immichRepository.isConfigured() } returns Result.success(false)
        coEvery { immichRepository.getContactSummary(any()) } returns Result.success(null)
        coEvery {
            externalActivityRepository.listForContact(
                any()
            )
        } returns Result.success(emptyList())
        coEvery { paperlessRepository.isConfigured() } returns Result.success(false)
        coEvery { seafileRepository.isConfigured() } returns Result.success(false)
        coEvery { nextcloudRepository.isConfigured() } returns Result.success(false)
    }

    /** M24: default stubs for the inline circle/tag editor loads (run on every load()). */
    private fun stubMemberships() {
        coEvery { circleRepository.circlesForContact(any()) } returns Result.success(emptyList())
        coEvery { circleRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery { tagRepository.tagsForContact(any()) } returns Result.success(emptyList())
        coEvery { tagRepository.list(any(), any()) } returns Result.success(emptyList())
    }

    /** M20: default stub for the completion-timeline load (run on every load()). */
    private fun stubCompletions() {
        coEvery { reminderRepository.listCompletions(any()) } returns Result.success(emptyList())
    }

    /**
     * Issue #383 (ADR-0023): default stub for the relationship health score
     * load (run on every load()) — a fetch failure everywhere else in this
     * test class simply leaves [ContactDetailUiState.score] null, so tests
     * that don't care about the score default to a successful fetch here.
     */
    private fun stubScore() {
        coEvery { contactScoreRepository.getScore(any()) } returns
            Result.success(ContactScoreResponse(score = 72, band = "moss"))
    }

    /** Issue #1763: default stubs for the drill-down count loads (run on every load()). */
    private fun stubCounts() {
        coEvery { householdRepository.listForMember(any()) } answers {
            Result.success(memberHouseholds)
        }
        coEvery { occasionObligationRepository.listForContact(any()) } returns
            Result.success(emptyList())
        coEvery { contactImageRepository.photos(any()) } returns Result.success(emptyList())
        coEvery { lifeEventRepository.listForContact(any()) } returns Result.success(emptyList())
        coEvery { giftRepository.listForContact(any()) } returns Result.success(emptyList())
        coEvery { preferenceRepository.listForContact(any()) } returns Result.success(emptyList())
        coEvery {
            conversationAgendaRepository.listForContact(
                any()
            )
        } returns Result.success(emptyList())
        coEvery {
            relationshipEdgeRepository.listForContact(
                any()
            )
        } returns Result.success(emptyList())
        coEvery {
            attachmentRepository.list(
                any()
            )
        } returns Result.success(AttachmentListResponse())
        coEvery {
            cadencePolicyRepository.listForContact(
                any()
            )
        } returns Result.success(emptyList())
    }

    @Test
    fun `loads the contact on init`() = runTest(mainDispatcherRule.testDispatcher) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertEquals("Dana White", state.contact?.card?.name?.full)
        assertNull(state.error)
    }

    @Test
    fun `loads the drill-down counts independently`() = runTest(mainDispatcherRule.testDispatcher) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        coEvery {
            lifeEventRepository.listForContact(
                "u5"
            )
        } returns Result.success(listOf(LifeEvent(), LifeEvent()))
        coEvery { giftRepository.listForContact("u5") } returns Result.success(listOf(Gift()))
        coEvery {
            preferenceRepository.listForContact(
                "u5"
            )
        } returns Result.success(listOf(Preference(), Preference(), Preference()))
        coEvery { conversationAgendaRepository.listForContact("u5") } returns
            Result.success(listOf(ConversationAgenda(), ConversationAgenda()))
        coEvery { relationshipEdgeRepository.listForContact("u5") } returns
            Result.success(
                listOf(
                    RelationshipEdge(),
                    RelationshipEdge(),
                    RelationshipEdge(),
                    RelationshipEdge()
                )
            )
        coEvery {
            cadencePolicyRepository.listForContact(
                "u5"
            )
        } returns Result.success(listOf(CadencePolicy()))
        coEvery {
            attachmentRepository.list(
                5
            )
        } returns Result.success(AttachmentListResponse(total = 6))
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(2, state.lifeEventCount)
        assertEquals(1, state.giftCount)
        assertEquals(3, state.preferenceCount)
        assertEquals(2, state.agendaCount)
        assertEquals(4, state.relationshipCount)
        assertEquals(1, state.cadenceCount)
        assertEquals(6, state.attachmentCount)
    }

    @Test
    fun `entity occasion and photo counts are set from successful fetches`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            val vm = viewModel(5)
            vm.setEntitiesSupported(true)
            coEvery { entityRepository.linksForContact(5) } returns
                Result.success(listOf(ContactEntityLink(), ContactEntityLink()))
            coEvery { occasionObligationRepository.listForContact("u5") } returns
                Result.success(
                    listOf(OccasionObligation(), OccasionObligation(), OccasionObligation())
                )
            coEvery { contactImageRepository.photos(5) } returns
                Result.success(List(5) { ContactPhoto(id = it) })
            vm.load()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(2, state.entityCount)
            assertEquals(3, state.occasionCount)
            assertEquals(5, state.photoCount)
        }

    @Test
    fun `failed entity occasion and photo fetches leave the counts null`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            val vm = viewModel(5)
            vm.setEntitiesSupported(true)
            val boom = Result.failure<Nothing>(RuntimeException("x"))
            coEvery { entityRepository.linksForContact(5) } returns boom
            coEvery { occasionObligationRepository.listForContact("u5") } returns boom
            coEvery { contactImageRepository.photos(5) } returns boom
            vm.load()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertNull(state.entityCount)
            assertNull(state.occasionCount)
            assertNull(state.photoCount)
        }

    @Test
    fun `photo count stays null when the server returns the 200 cap`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            val vm = viewModel(5)
            coEvery { contactImageRepository.photos(5) } returns
                Result.success(List(200) { ContactPhoto(id = it) })
            vm.load()
            advanceUntilIdle()
            assertNull(vm.uiState.value.photoCount)

            coEvery { contactImageRepository.photos(5) } returns
                Result.success(List(199) { ContactPhoto(id = it) })
            vm.load()
            advanceUntilIdle()
            assertEquals(199, vm.uiState.value.photoCount)
        }

    @Test
    fun `entity count is not loaded without the entities server feature`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            coEvery { entityRepository.linksForContact(5) } returns
                Result.success(listOf(ContactEntityLink()))
            val vm = viewModel(5)
            vm.setEntitiesSupported(false)
            advanceUntilIdle()

            assertNull(vm.uiState.value.entityCount)
            coVerify(exactly = 0) { entityRepository.linksForContact(any()) }
        }

    @Test
    fun `entity count loads when the feature flag arrives after the contact`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            coEvery { entityRepository.linksForContact(5) } returns
                Result.success(listOf(ContactEntityLink()))
            val vm = viewModel(5)
            advanceUntilIdle()
            assertNull(vm.uiState.value.entityCount)

            vm.setEntitiesSupported(true)
            advanceUntilIdle()
            assertEquals(1, vm.uiState.value.entityCount)
        }

    @Test
    fun `preference count excludes gift-tab preferences and the gifts row counts them`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)

            val vm = viewModel(5)
            coEvery { giftRepository.listForContact("u5") } returns Result.success(listOf(Gift()))
            coEvery { preferenceRepository.listForContact("u5") } returns Result.success(
                listOf(
                    Preference(category = "hobby"),
                    Preference(category = "food"),
                    Preference(category = "dislike_activity"),
                    Preference(category = "jewelry_other"),
                    Preference(category = "gift_other"),
                    Preference(category = "dislike"),
                    Preference(category = "clothing_size")
                )
            )
            advanceUntilIdle()

            val state = vm.uiState.value
            // Only what the Preferences screen actually lists.
            assertEquals(3, state.preferenceCount)
            // 1 gift + 3 gift-tab preferences + 1 clothing size (the Gifts screen's panel).
            assertEquals(5, state.giftRowCount)
        }

    @Test
    fun `gifts row count stays unknown when the gifts load fails`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)

            val vm = viewModel(5)
            coEvery { giftRepository.listForContact("u5") } returns
                Result.failure(ApiError.Server(500, "boom"))
            coEvery { preferenceRepository.listForContact("u5") } returns
                Result.success(listOf(Preference(category = "gift_other")))
            advanceUntilIdle()

            assertNull(vm.uiState.value.giftRowCount)
        }

    @Test
    fun `a failed count load leaves that count unknown without failing the screen`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        coEvery {
            lifeEventRepository.listForContact(
                "u5"
            )
        } returns Result.failure(ApiError.Server(500, "boom"))
        coEvery {
            attachmentRepository.list(
                5
            )
        } returns Result.failure(ApiError.Network(java.io.IOException("offline")))
        advanceUntilIdle()

        val state = vm.uiState.value
        assertNull(state.lifeEventCount)
        assertNull(state.attachmentCount)
        assertEquals("Dana White", state.contact?.card?.name?.full)
        assertNull(state.error)
    }

    @Test
    fun `a projected entry resolves the entity names behind it from the contact's links`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.getContact(5) } returns Result.success(
                ContactRecordResponse(
                    id = 5,
                    card = Card(
                        name = Name(full = "Dana White"),
                        addresses = listOf(
                            com.mycorrhizal.crm.model.network.Address(
                                id = "ent-l2",
                                full = "1 High"
                            )
                        )
                    )
                )
            )
            coEvery { entityRepository.linksForContact(5) } returns Result.success(
                listOf(
                    ContactEntityLink(id = "l1", entityName = "Acme"),
                    ContactEntityLink(id = "l2", entityName = "Lakeside Cabin")
                )
            )
            val vm = viewModel(5)
            advanceUntilIdle()

            assertEquals(
                mapOf("l1" to "Acme", "l2" to "Lakeside Cabin"),
                vm.uiState.value.projectedEntityNames
            )
        }

    // Issue #3172 (#3163 parity): the contact page's household block.
    private val home = com.mycorrhizal.crm.model.network.Household(
        id = "h1",
        name = "Home",
        address = com.mycorrhizal.crm.model.network.Address(
            components = listOf(
                com.mycorrhizal.crm.model.network.AddressComponent("locality", "Leeds")
            )
        )
    )

    @Test
    fun `a household member gets a block with role address and named co-members`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.getContact(5) } returns Result.success(
                ContactRecordResponse(
                    id = 5,
                    uid = "u5",
                    card = Card(name = Name(full = "Dana White"))
                )
            )
            memberHouseholds = listOf(
                com.mycorrhizal.crm.domain.repository.MemberHousehold(
                    home,
                    listOf(
                        com.mycorrhizal.crm.model.network.HouseholdMember(
                            id = 1,
                            householdId = "h1",
                            memberVCardUid = "u5",
                            role = "adult"
                        ),
                        com.mycorrhizal.crm.model.network.HouseholdMember(
                            id = 2,
                            householdId = "h1",
                            memberVCardUid = "u6"
                        )
                    )
                )
            )
            coEvery { contactRepository.resolveByUid(listOf("u6")) } returns Result.success(
                mapOf(
                    "u6" to com.mycorrhizal.crm.model.network.ContactSummary(
                        id = 8,
                        uid = "u6",
                        firstname = "Bob"
                    )
                )
            )

            val vm = viewModel(5)
            advanceUntilIdle()

            val block = vm.uiState.value.contactHouseholds.single()
            assertEquals(home, block.household)
            assertEquals("adult", block.role)
            assertEquals(
                listOf(HouseholdCoMember(uid = "u6", contactId = 8, name = "Bob")),
                block.coMembers
            )
        }

    @Test
    fun `a contact in no household has no block and a failed lookup shows none`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.getContact(5) } returns Result.success(
                ContactRecordResponse(id = 5, uid = "u5", card = Card(name = Name(full = "Dana")))
            )
            val vm = viewModel(5)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.contactHouseholds.isEmpty())

            coEvery { householdRepository.listForMember(any()) } returns
                Result.failure(com.mycorrhizal.crm.network.ApiError.Server(500, "down"))
            val failing = viewModel(5)
            advanceUntilIdle()
            assertTrue(failing.uiState.value.contactHouseholds.isEmpty())
            assertEquals(null, failing.uiState.value.error)
        }

    @Test
    fun `a contact without a vcard uid never asks for households`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.getContact(5) } returns Result.success(
                ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana")))
            )
            viewModel(5)
            advanceUntilIdle()

            io.mockk.coVerify(exactly = 0) { householdRepository.listForMember(any()) }
        }

    @Test
    fun `a contact without projected entries never asks for its entity links`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.getContact(5) } returns Result.success(
                ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
            )
            val vm = viewModel(5)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.projectedEntityNames.isEmpty())
            io.mockk.coVerify(exactly = 0) { entityRepository.linksForContact(any()) }
        }

    @Test
    fun `a failed links load leaves the chip on its generic fallback`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.getContact(5) } returns Result.success(
                ContactRecordResponse(
                    id = 5,
                    card = Card(
                        organizations = listOf(
                            com.mycorrhizal.crm.model.network.Organization(id = "ent-l1")
                        )
                    )
                )
            )
            coEvery { entityRepository.linksForContact(5) } returns
                Result.failure(ApiError.Network(java.io.IOException("offline")))
            val vm = viewModel(5)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.projectedEntityNames.isEmpty())
            assertNull(vm.uiState.value.error)
        }

    @Test
    fun `missing contact id sets an error`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = viewModel(0)
        advanceUntilIdle()

        assertEquals(R.string.contact_error_missing_id, vm.uiState.value.errorRes)
    }

    @Test
    fun `string contact id from navigation is parsed as an int`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // Navigation Compose stores route args as Strings unless NavType.IntType
        // is declared; the ViewModel must tolerate both shapes.
        val record = ContactRecordResponse(id = 9, card = Card(name = Name(full = "Erin")))
        coEvery { contactRepository.getContact(9) } returns Result.success(record)
        coEvery { contactRepository.getDeviceLookupKey(9) } returns null
        every { authRepository.observeSession() } returns flowOf(SessionState())
        coEvery { fieldDefinitionRepository.list() } returns Result.success(emptyList())
        coEvery {
            fieldDefinitionRepository.contactValues(
                any()
            )
        } returns Result.success(emptyList())
        coEvery { reminderRepository.listCompletions(any()) } returns Result.success(emptyList())
        stubExternalLinks()
        stubScore()
        stubCounts()

        val vm = ContactDetailViewModel(
            contactRepository,
            contactFieldVisibilityRepository,
            reminderRepository,
            authRepository,
            fieldDefinitionRepository,
            circleRepository,
            tagRepository,
            externalIdentityRepository,
            immichRepository,
            externalActivityRepository,
            unsentRepository,
            paperlessRepository,
            seafileRepository,
            nextcloudRepository,
            contactScoreRepository,
            lifeEventRepository,
            giftRepository,
            preferenceRepository,
            conversationAgendaRepository,
            relationshipEdgeRepository,
            attachmentRepository,
            cadencePolicyRepository,
            entityRepository,
            householdRepository,
            occasionObligationRepository,
            contactImageRepository,
            linkFieldTypeRepository,
            SavedStateHandle(mapOf("contactId" to "9"))
        )
        advanceUntilIdle()

        assertEquals("Erin", vm.uiState.value.contact?.card?.name?.full)
    }

    @Test
    fun `dateFormat reflects the signed-in user's date_format preference`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5, dateFormat = "us")
        advanceUntilIdle()

        assertEquals("us", vm.uiState.value.dateFormat)
    }

    @Test
    fun `dateFormat is null when the session carries no preference`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5, dateFormat = null)
        advanceUntilIdle()

        assertNull(vm.uiState.value.dateFormat)
    }

    @Test
    fun `server failure surfaces the error message`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { contactRepository.getContact(5) } returns Result.failure(
            ApiError.Client(404, "Contact not found")
        )

        val vm = viewModel(5)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertNull(state.contact)
        // The 404 is kept as a typed ApiError; localizedMessage() words it (ticket §2.4).
        assertEquals(404, (state.error as? ApiError.Client)?.code)
    }

    @Test
    fun `onErrorShown clears the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { contactRepository.getContact(5) } returns Result.failure(
            ApiError.Client(404, "Contact not found")
        )

        val vm = viewModel(5)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.error != null)

        vm.onErrorShown()
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `completeReminder reloads the contact`() = runTest(mainDispatcherRule.testDispatcher) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { reminderRepository.complete(7) } returns Result.success(null)

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.completeReminder(7)
        advanceUntilIdle()

        // complete() succeeded -> load() was re-run; the contact is still present.
        assertEquals("Dana White", vm.uiState.value.contact?.card?.name?.full)
    }

    @Test
    fun `completeReminder failure surfaces the error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { reminderRepository.complete(7) } returns Result.failure(
            ApiError.Client(404, "Reminder not found")
        )

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.completeReminder(7)
        advanceUntilIdle()

        assertEquals(404, (vm.uiState.value.error as? ApiError.Client)?.code)
    }

    @Test
    fun `custom field definitions and values load into state keyed by definition id`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.getDeviceLookupKey(5) } returns null
        every { authRepository.observeSession() } returns flowOf(SessionState())
        coEvery { fieldDefinitionRepository.list() } returns Result.success(
            listOf(FieldDefinition(id = "d1", label = "Coffee order", type = "string"))
        )
        coEvery { fieldDefinitionRepository.contactValues(5) } returns Result.success(
            listOf(FieldValue(id = 1, fieldDefinitionId = "d1", value = "Latte"))
        )
        coEvery { reminderRepository.listCompletions(any()) } returns Result.success(emptyList())

        stubExternalLinks()
        stubScore()
        stubCounts()

        val vm =
            ContactDetailViewModel(
                contactRepository, contactFieldVisibilityRepository, reminderRepository, authRepository, fieldDefinitionRepository, circleRepository, tagRepository, externalIdentityRepository, immichRepository, externalActivityRepository, unsentRepository, paperlessRepository, seafileRepository, nextcloudRepository, contactScoreRepository, lifeEventRepository, giftRepository, preferenceRepository, conversationAgendaRepository, relationshipEdgeRepository, attachmentRepository, cadencePolicyRepository, entityRepository, householdRepository,
                occasionObligationRepository,
                contactImageRepository,
                linkFieldTypeRepository,
                SavedStateHandle(
                    mapOf("contactId" to 5)
                )
            )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(1, state.fieldDefinitions.size)
        assertEquals("Coffee order", state.fieldDefinitions.first().label)
        assertEquals("Latte", state.fieldValuesByDefinitionId["d1"])
    }

    @Test
    fun `entity-targeted custom field definitions never reach the contact page`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.getDeviceLookupKey(5) } returns null
        every { authRepository.observeSession() } returns flowOf(SessionState())
        coEvery { fieldDefinitionRepository.list() } returns Result.success(
            listOf(
                FieldDefinition(
                    id = "d1",
                    label = "Coffee order",
                    type = "string",
                    target = "contact"
                ),
                FieldDefinition(id = "d2", label = "Legacy", type = "string", target = null),
                FieldDefinition(
                    id = "d3",
                    label = "Industry",
                    type = "string",
                    target = "organisation"
                ),
                FieldDefinition(id = "d4", label = "Breed", type = "string", target = "pet")
            )
        )
        coEvery { fieldDefinitionRepository.contactValues(5) } returns Result.success(emptyList())
        coEvery { reminderRepository.listCompletions(any()) } returns Result.success(emptyList())
        stubExternalLinks()
        stubScore()
        stubCounts()

        val vm =
            ContactDetailViewModel(
                contactRepository, contactFieldVisibilityRepository, reminderRepository, authRepository, fieldDefinitionRepository, circleRepository, tagRepository, externalIdentityRepository, immichRepository, externalActivityRepository, unsentRepository, paperlessRepository, seafileRepository, nextcloudRepository, contactScoreRepository, lifeEventRepository, giftRepository, preferenceRepository, conversationAgendaRepository, relationshipEdgeRepository, attachmentRepository, cadencePolicyRepository, entityRepository, householdRepository,
                occasionObligationRepository,
                contactImageRepository,
                linkFieldTypeRepository,
                SavedStateHandle(mapOf("contactId" to 5))
            )
        advanceUntilIdle()

        assertEquals(listOf("d1", "d2"), vm.uiState.value.fieldDefinitions.map { it.id })
    }

    @Test
    fun `a retired custom field never reaches the contact page even if the server sent it`() =
        runTest(
            mainDispatcherRule.testDispatcher
        ) {
            val record =
                ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            coEvery { contactRepository.getDeviceLookupKey(5) } returns null
            every { authRepository.observeSession() } returns flowOf(SessionState())
            coEvery { fieldDefinitionRepository.list() } returns Result.success(
                listOf(
                    FieldDefinition(id = "d1", label = "Coffee order", type = "string"),
                    FieldDefinition(
                        id = "d2",
                        label = "Old",
                        type = "string",
                        retiredAt = "2026-12-01T00:00:00Z"
                    )
                )
            )
            coEvery { fieldDefinitionRepository.contactValues(5) } returns
                Result.success(emptyList())
            coEvery { reminderRepository.listCompletions(any()) } returns
                Result.success(emptyList())
            stubExternalLinks()
            stubScore()
            stubCounts()

            val vm =
                ContactDetailViewModel(
                    contactRepository, contactFieldVisibilityRepository, reminderRepository, authRepository, fieldDefinitionRepository, circleRepository, tagRepository, externalIdentityRepository, immichRepository, externalActivityRepository, unsentRepository, paperlessRepository, seafileRepository, nextcloudRepository, contactScoreRepository, lifeEventRepository, giftRepository, preferenceRepository, conversationAgendaRepository, relationshipEdgeRepository, attachmentRepository, cadencePolicyRepository, entityRepository, householdRepository,
                    occasionObligationRepository,
                    contactImageRepository,
                    linkFieldTypeRepository,
                    SavedStateHandle(mapOf("contactId" to 5))
                )
            advanceUntilIdle()

            assertEquals(listOf("d1"), vm.uiState.value.fieldDefinitions.map { it.id })
        }

    @Test
    fun `a field-definitions fetch failure does not fail the contact load`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.getDeviceLookupKey(5) } returns null
        every { authRepository.observeSession() } returns flowOf(SessionState())
        coEvery { fieldDefinitionRepository.list() } returns Result.failure(
            ApiError.Server(500, "boom")
        )
        coEvery { fieldDefinitionRepository.contactValues(5) } returns Result.success(emptyList())
        coEvery { reminderRepository.listCompletions(any()) } returns Result.success(emptyList())

        stubExternalLinks()
        stubScore()
        stubCounts()

        val vm =
            ContactDetailViewModel(
                contactRepository, contactFieldVisibilityRepository, reminderRepository, authRepository, fieldDefinitionRepository, circleRepository, tagRepository, externalIdentityRepository, immichRepository, externalActivityRepository, unsentRepository, paperlessRepository, seafileRepository, nextcloudRepository, contactScoreRepository, lifeEventRepository, giftRepository, preferenceRepository, conversationAgendaRepository, relationshipEdgeRepository, attachmentRepository, cadencePolicyRepository, entityRepository, householdRepository,
                occasionObligationRepository,
                contactImageRepository,
                linkFieldTypeRepository,
                SavedStateHandle(
                    mapOf("contactId" to 5)
                )
            )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("Dana White", state.contact?.card?.name?.full)
        assertNull(state.error) // the custom-fields failure must not surface as the screen's error
        assertTrue(state.fieldDefinitions.isEmpty())
    }

    @Test
    fun `a field-values fetch failure does not fail the contact load`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.getDeviceLookupKey(5) } returns null
        every { authRepository.observeSession() } returns flowOf(SessionState())
        coEvery { fieldDefinitionRepository.list() } returns Result.success(
            listOf(FieldDefinition(id = "d1", label = "Coffee order", type = "string"))
        )
        coEvery {
            fieldDefinitionRepository.contactValues(
                5
            )
        } returns Result.failure(ApiError.Network(java.io.IOException("offline")))
        coEvery { reminderRepository.listCompletions(any()) } returns Result.success(emptyList())

        stubExternalLinks()
        stubScore()
        stubCounts()

        val vm =
            ContactDetailViewModel(
                contactRepository, contactFieldVisibilityRepository, reminderRepository, authRepository, fieldDefinitionRepository, circleRepository, tagRepository, externalIdentityRepository, immichRepository, externalActivityRepository, unsentRepository, paperlessRepository, seafileRepository, nextcloudRepository, contactScoreRepository, lifeEventRepository, giftRepository, preferenceRepository, conversationAgendaRepository, relationshipEdgeRepository, attachmentRepository, cadencePolicyRepository, entityRepository, householdRepository,
                occasionObligationRepository,
                contactImageRepository,
                linkFieldTypeRepository,
                SavedStateHandle(
                    mapOf("contactId" to 5)
                )
            )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("Dana White", state.contact?.card?.name?.full)
        assertNull(state.error)
        assertEquals(1, state.fieldDefinitions.size) // definitions still loaded independently
        assertTrue(state.fieldValuesByDefinitionId.isEmpty())
    }

    @Test
    fun `a value whose definition no longer exists is stored but never resolves without a matching definition`() =
        runTest(
            mainDispatcherRule.testDispatcher
        ) {
            // T84: definitions and values are fetched separately and can disagree (a definition
            // deleted after the value was set). The ViewModel does no filtering — it stores exactly
            // what the server returned; the render loop (which iterates definitions, not values,
            // see ContactDetailScreen's CustomFieldsSection) is what makes an orphaned value
            // unreachable, without needing special-case code or risking a crash.
            val record =
                ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            coEvery { contactRepository.getDeviceLookupKey(5) } returns null
            every { authRepository.observeSession() } returns flowOf(SessionState())
            coEvery { fieldDefinitionRepository.list() } returns Result.success(emptyList()) // zero definitions
            coEvery { fieldDefinitionRepository.contactValues(5) } returns Result.success(
                listOf(FieldValue(id = 1, fieldDefinitionId = "deleted-def", value = "orphaned"))
            )
            coEvery {
                reminderRepository.listCompletions(
                    any()
                )
            } returns Result.success(emptyList())

            stubExternalLinks()
            stubScore()
            stubCounts()

            val vm =
                ContactDetailViewModel(
                    contactRepository, contactFieldVisibilityRepository, reminderRepository, authRepository, fieldDefinitionRepository, circleRepository, tagRepository, externalIdentityRepository, immichRepository, externalActivityRepository, unsentRepository, paperlessRepository, seafileRepository, nextcloudRepository, contactScoreRepository, lifeEventRepository, giftRepository, preferenceRepository, conversationAgendaRepository, relationshipEdgeRepository, attachmentRepository, cadencePolicyRepository, entityRepository, householdRepository,
                    occasionObligationRepository,
                    contactImageRepository,
                    linkFieldTypeRepository,
                    SavedStateHandle(
                        mapOf("contactId" to 5)
                    )
                )
            advanceUntilIdle()

            val state = vm.uiState.value
            assertNull(state.error)
            assertTrue(state.fieldDefinitions.isEmpty())
            assertEquals("orphaned", state.fieldValuesByDefinitionId["deleted-def"]) // present but unreachable — no def to render it under
        }

    // --- M24: delete / archive / unarchive / export ---

    @Test
    fun `deleteContact emits ContactDeleted on success`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.deleteContact(5, any()) } returns Result.success(Unit)

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.deleteContact()
        advanceUntilIdle()

        assertEquals(ContactDetailEvent.ContactDeleted, vm.events.value)
        assertFalse(vm.uiState.value.isMutating)
        io.mockk.coVerify(exactly = 1) { contactRepository.deleteContact(5, any()) }
    }

    // --- Issue #1665 / ADR 0008: If-Match on delete, typed 412 -> conflict dialog ---

    @Test
    fun `deleteContact sends the revision the loaded contact carries`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            revision = 3,
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.deleteContact(5, 3) } returns Result.success(Unit)

        val vm = viewModel(5)
        advanceUntilIdle()
        vm.deleteContact()
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { contactRepository.deleteContact(5, 3) }
        assertEquals(ContactDetailEvent.ContactDeleted, vm.events.value)
    }

    @Test
    fun `a 412 on delete raises the conflict state, keeps the screen and does not toast`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                revision = 3,
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            coEvery {
                contactRepository.deleteContact(
                    5,
                    3
                )
            } returns Result.failure(ApiError.PreconditionFailed("stale"))

            val vm = viewModel(5)
            advanceUntilIdle()
            vm.deleteContact()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.conflict)
            assertNull(vm.uiState.value.error)
            assertFalse(vm.uiState.value.isMutating)
            assertNull(vm.events.value)

            vm.onConflictDismissed()
            assertFalse(vm.uiState.value.conflict)
        }

    @Test
    fun `load latest after a delete conflict refetches the contact with its new revision`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val stale = ContactRecordResponse(
                id = 5,
                uid = "u5",
                revision = 3,
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(stale)
            coEvery {
                contactRepository.deleteContact(
                    5,
                    3
                )
            } returns Result.failure(ApiError.PreconditionFailed("stale"))
            coEvery { contactRepository.deleteContact(5, 8) } returns Result.success(Unit)

            val vm = viewModel(5)
            advanceUntilIdle()
            vm.deleteContact()
            advanceUntilIdle()

            coEvery {
                contactRepository.getContact(
                    5
                )
            } returns Result.success(stale.copy(revision = 8))
            vm.onConflictLoadLatest()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.conflict)
            assertEquals(8, vm.uiState.value.contact?.revision)

            vm.deleteContact()
            advanceUntilIdle()
            io.mockk.coVerify(exactly = 1) { contactRepository.deleteContact(5, 8) }
        }

    @Test
    fun `a successful favorite toggle re-reads the revision so a later delete is not spuriously stale`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                revision = 3,
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            coEvery { contactRepository.favoriteContact(5) } returns Result.success(Unit)
            coEvery { contactRepository.deleteContact(5, 4) } returns Result.success(Unit)

            val vm = viewModel(5)
            advanceUntilIdle()
            // The favorite write bumps the server revision to 4.
            coEvery {
                contactRepository.getContact(
                    5
                )
            } returns Result.success(record.copy(revision = 4, isFavorite = true))
            vm.toggleFavorite()
            advanceUntilIdle()
            vm.deleteContact()
            advanceUntilIdle()

            io.mockk.coVerify(exactly = 1) { contactRepository.deleteContact(5, 4) }
        }

    @Test
    fun `deleteContact failure surfaces the error and keeps the screen alive`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery {
            contactRepository.deleteContact(
                5,
                any()
            )
        } returns Result.failure(ApiError.Server(500, "boom"))

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.deleteContact()
        advanceUntilIdle()

        assertEquals(null, vm.events.value)
        assertTrue(vm.uiState.value.error is ApiError.Server)
        assertFalse(vm.uiState.value.isMutating)
    }

    @Test
    fun `setArchived true calls archiveContact and reloads the contact`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.archiveContact(5) } returns Result.success(Unit)

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.setArchived(archived = true)
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { contactRepository.archiveContact(5) }
        // Reloaded after the flip.
        io.mockk.coVerify(atLeast = 2) { contactRepository.getContact(5) }
        assertEquals(null, vm.events.value)
        assertEquals(null, vm.uiState.value.error)
    }

    @Test
    fun `setArchived false calls unarchiveContact`() = runTest(mainDispatcherRule.testDispatcher) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.unarchiveContact(5) } returns Result.success(Unit)

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.setArchived(archived = false)
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { contactRepository.unarchiveContact(5) }
    }

    @Test
    fun `archive failure surfaces the error and does not reload`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery {
            contactRepository.archiveContact(
                5
            )
        } returns Result.failure(ApiError.Client(404, "Contact not found"))

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.setArchived(archived = true)
        advanceUntilIdle()

        assertEquals(404, (vm.uiState.value.error as? ApiError.Client)?.code)
        io.mockk.coVerify(exactly = 1) { contactRepository.getContact(5) }
    }

    // --- Issue #212: favorite toggle (web #173) ---

    @Test
    fun `toggleFavorite flips the header star optimistically and calls the repository`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(name = Name(full = "Dana White")),
            isFavorite = false
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.favoriteContact(5) } returns Result.success(Unit)

        val vm = viewModel(5)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.contact?.isFavorite!!)

        vm.toggleFavorite()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.contact?.isFavorite!!)
        io.mockk.coVerify(exactly = 1) { contactRepository.favoriteContact(5) }
        assertEquals(null, vm.uiState.value.error)
    }

    @Test
    fun `toggleFavorite on a favorite calls unfavorite and keeps the flip`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(name = Name(full = "Dana White")),
            isFavorite = true
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.unfavoriteContact(5) } returns Result.success(Unit)

        val vm = viewModel(5)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.contact?.isFavorite!!)

        vm.toggleFavorite()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.contact?.isFavorite!!)
        io.mockk.coVerify(exactly = 1) { contactRepository.unfavoriteContact(5) }
    }

    // Issue #1567: a detail fetch that started before the star toggle must not
    // clobber the optimistic flip when its (stale) response lands afterwards.
    @Test
    fun `a stale load response landing after a toggle does not undo the star`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val starred = ContactRecordResponse(
            id = 5,
            card = Card(name = Name(full = "Dana White")),
            isFavorite = true
        )
        val slow = CompletableDeferred<Result<ContactRecordResponse>>()
        var calls = 0
        coEvery {
            contactRepository.getContact(
                5
            )
        } coAnswers { if (calls++ == 0) Result.success(starred) else slow.await() }
        coEvery { contactRepository.unfavoriteContact(5) } returns Result.success(Unit)
        val vm = viewModel(5)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.contact?.isFavorite!!)

        vm.load() // second fetch, parked mid-flight (as in the E2E's slow GET)
        advanceUntilIdle()
        vm.toggleFavorite()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.contact?.isFavorite!!)

        slow.complete(Result.success(starred)) // stale pre-toggle snapshot arrives late
        advanceUntilIdle()
        assertFalse(
            "stale load must not re-star the contact",
            vm.uiState.value.contact?.isFavorite!!
        )
    }

    @Test
    fun `a load started after a settled toggle still reconciles the star from the server`() =
        runTest(
            mainDispatcherRule.testDispatcher
        ) {
            val starred = ContactRecordResponse(
                id = 5,
                card = Card(name = Name(full = "Dana White")),
                isFavorite = true
            )
            val unstarred = starred.copy(isFavorite = false)
            coEvery {
                contactRepository.getContact(
                    5
                )
            } returns Result.success(starred) andThen Result.success(unstarred)
            coEvery { contactRepository.unfavoriteContact(5) } returns Result.success(Unit)
            val vm = viewModel(5)
            advanceUntilIdle()
            vm.toggleFavorite()
            advanceUntilIdle()

            vm.load()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.contact?.isFavorite!!)
        }

    @Test
    fun `toggleFavorite rolls back on failure so the star can't disagree with the DB`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            card = Card(name = Name(full = "Dana White")),
            isFavorite = false
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery {
            contactRepository.favoriteContact(
                5
            )
        } returns Result.failure(ApiError.Server(500, "boom"))

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.toggleFavorite()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.contact?.isFavorite!!)
        assertTrue(vm.uiState.value.error is ApiError.Server)
    }

    // --- Issue #1798 (ADR 0023 amendment): target closeness + cadence offer ---

    private fun closenessOffer() = CadencePolicyInput(entityId = "u5", targetIntervalDays = 30)

    @Test
    fun `setTargetCloseness sets the tier, surfaces the offer, and refreshes revision and score`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                revision = 3,
                card = Card(name = Name(full = "Dana White")),
                crm = CRMEnvelope()
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            coEvery { contactRepository.setTargetCloseness(5, "close") } returns Result.success(
                ContactTargetClosenessResponse(
                    contactId = 5,
                    targetCloseness = "close",
                    defaultIntervalDays = 30,
                    cadencePolicyOffer = closenessOffer()
                )
            )

            val vm = viewModel(5)
            advanceUntilIdle()
            assertNull(vm.uiState.value.contact?.crm?.targetCloseness)

            vm.setTargetCloseness("close")
            advanceUntilIdle()

            assertEquals("close", vm.uiState.value.contact?.crm?.targetCloseness)
            assertEquals(closenessOffer(), vm.uiState.value.cadencePolicyOffer)
            assertEquals(null, vm.uiState.value.error)
            coVerify(exactly = 1) { contactRepository.setTargetCloseness(5, "close") }
            coVerify(exactly = 0) { contactRepository.clearTargetCloseness(any()) }
            // The write bumps the revision, so it is re-read (initial load + refresh).
            coVerify(atLeast = 2) { contactRepository.getContact(5) }
            // Target changes the interval Recency/Frequency normalize against.
            coVerify(atLeast = 2) { contactScoreRepository.getScore(5) }
        }

    @Test
    fun `setTargetCloseness null clears the target and the offer`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White")),
            crm = CRMEnvelope(targetCloseness = "close")
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.clearTargetCloseness(5) } returns Result.success(
            ContactTargetClosenessResponse(contactId = 5)
        )

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.setTargetCloseness(null)
        advanceUntilIdle()

        assertNull(vm.uiState.value.contact?.crm?.targetCloseness)
        assertNull(vm.uiState.value.cadencePolicyOffer)
        coVerify(exactly = 1) { contactRepository.clearTargetCloseness(5) }
        coVerify(exactly = 0) { contactRepository.setTargetCloseness(any(), any()) }
    }

    @Test
    fun `a failed target write surfaces the error and leaves the contact untouched`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana White")),
                crm = CRMEnvelope(targetCloseness = "close")
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            coEvery { contactRepository.setTargetCloseness(5, "casual") } returns
                Result.failure(ApiError.Server(500, "boom"))

            val vm = viewModel(5)
            advanceUntilIdle()

            vm.setTargetCloseness("casual")
            advanceUntilIdle()

            assertEquals("close", vm.uiState.value.contact?.crm?.targetCloseness)
            assertNull(vm.uiState.value.cadencePolicyOffer)
            assertTrue(vm.uiState.value.error is ApiError.Server)
            // Neither the revision re-read nor the score refetch happened.
            coVerify(exactly = 1) { contactRepository.getContact(5) }
            coVerify(exactly = 1) { contactScoreRepository.getScore(5) }
        }

    @Test
    fun `acceptCadenceOffer creates the offered policy, clears it, and refetches the score`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana White")),
                crm = CRMEnvelope(targetCloseness = "close")
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            coEvery { contactRepository.setTargetCloseness(5, "close") } returns Result.success(
                ContactTargetClosenessResponse(
                    contactId = 5,
                    targetCloseness = "close",
                    defaultIntervalDays = 30,
                    cadencePolicyOffer = closenessOffer()
                )
            )
            coEvery { cadencePolicyRepository.create(closenessOffer()) } returns Result.success(
                CadencePolicy(id = "c1", entityId = "u5", targetIntervalDays = 30)
            )

            val vm = viewModel(5)
            advanceUntilIdle()
            vm.setTargetCloseness("close")
            advanceUntilIdle()
            assertEquals(closenessOffer(), vm.uiState.value.cadencePolicyOffer)

            vm.acceptCadenceOffer()
            advanceUntilIdle()

            coVerify(exactly = 1) { cadencePolicyRepository.create(closenessOffer()) }
            assertNull(vm.uiState.value.cadencePolicyOffer)
            assertEquals(null, vm.uiState.value.error)
            // The resolved interval source flips, so the score is re-read.
            coVerify(atLeast = 2) { contactScoreRepository.getScore(5) }
        }

    @Test
    fun `a failed cadence offer keeps it so the user can retry`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White")),
            crm = CRMEnvelope(targetCloseness = "close")
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.setTargetCloseness(5, "close") } returns Result.success(
            ContactTargetClosenessResponse(
                contactId = 5,
                targetCloseness = "close",
                cadencePolicyOffer = closenessOffer()
            )
        )
        coEvery { cadencePolicyRepository.create(any()) } returns
            Result.failure(ApiError.Server(500, "boom"))

        val vm = viewModel(5)
        advanceUntilIdle()
        vm.setTargetCloseness("close")
        advanceUntilIdle()

        vm.acceptCadenceOffer()
        advanceUntilIdle()

        assertEquals(closenessOffer(), vm.uiState.value.cadencePolicyOffer)
        assertTrue(vm.uiState.value.error is ApiError.Server)
    }

    @Test
    fun `dismissCadenceOffer clears it without any request`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White")),
            crm = CRMEnvelope(targetCloseness = "close")
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.setTargetCloseness(5, "close") } returns Result.success(
            ContactTargetClosenessResponse(
                contactId = 5,
                targetCloseness = "close",
                cadencePolicyOffer = closenessOffer()
            )
        )

        val vm = viewModel(5)
        advanceUntilIdle()
        vm.setTargetCloseness("close")
        advanceUntilIdle()
        assertEquals(closenessOffer(), vm.uiState.value.cadencePolicyOffer)

        vm.dismissCadenceOffer()
        advanceUntilIdle()

        assertNull(vm.uiState.value.cadencePolicyOffer)
        coVerify(exactly = 0) { cadencePolicyRepository.create(any()) }
    }

    // --- Issue #832: Contact field settings (web parity) ---

    @Test
    fun `state resolves a never-configured session value to the default enabled set`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)

            val vm = viewModel(5, enabledContactFields = null)
            advanceUntilIdle()

            assertEquals(
                com.mycorrhizal.crm.model.network.DEFAULT_ENABLED_CONTACT_FIELDS,
                vm.uiState.value.enabledFields
            )
        }

    @Test
    fun `state resolves an explicit empty session value to no fields enabled`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)

            val vm = viewModel(5, enabledContactFields = emptyList())
            advanceUntilIdle()

            assertTrue(vm.uiState.value.enabledFields.isEmpty())
        }

    @Test
    fun `state resolves a populated session value to the matching keys`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5, enabledContactFields = listOf("emails", "keywords"))
        advanceUntilIdle()

        assertEquals(
            setOf(
                com.mycorrhizal.crm.model.network.ContactFieldKey.EMAILS,
                com.mycorrhizal.crm.model.network.ContactFieldKey.KEYWORDS
            ),
            vm.uiState.value.enabledFields
        )
    }

    // --- T90 / issue #831: "Mark as Me" self-contact pointer (web parity) ---

    @Test
    fun `state exposes the self contact vcard uid from the session`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5, selfContactVCardUid = "u5")
        advanceUntilIdle()

        assertEquals("u5", vm.uiState.value.selfContactVCardUid)
    }

    // Issue #3897 TC4: Settings > Account > Clear changes the session while this page is open.
    @Test
    fun `the self contact is gone from the open page once it is cleared in Settings`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, uid = "u5", card = Card(name = Name(full = "Dana White")))
        )
        val session = MutableStateFlow(SessionState(selfContactVCardUid = "u5"))
        val vm = viewModel(5, session = session)
        advanceUntilIdle()
        assertEquals("u5", vm.uiState.value.selfContactVCardUid)

        session.update { it.copy(selfContactVCardUid = null) }
        advanceUntilIdle()

        assertNull(vm.uiState.value.selfContactVCardUid)
    }

    @Test
    fun `toggleMe marks the contact as me by sending its own uid`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { authRepository.updateSelfContact("u5") } returns Result.success(Unit)

        // No self contact set yet — this contact isn't the pointer.
        val vm = viewModel(5, selfContactVCardUid = null)
        advanceUntilIdle()

        vm.toggleMe()
        advanceUntilIdle()

        coVerify(exactly = 1) { authRepository.updateSelfContact("u5") }
        assertEquals(null, vm.uiState.value.error)
        assertFalse(vm.uiState.value.isMutating)
    }

    // Issue #2206: the server flips `ambient` and bumps the revision on a mark/unmark, so the
    // contact must be re-read or the next save would 412 against our own write.
    @Test
    fun `toggleMe re-reads the contact so the bumped revision is not stale`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val before = ContactRecordResponse(
            id = 5,
            uid = "u5",
            revision = 3,
            card = Card(name = Name(full = "Dana White"))
        )
        val after = before.copy(revision = 4)
        coEvery { contactRepository.getContact(5) } returnsMany listOf(
            Result.success(before),
            Result.success(after)
        )
        coEvery { authRepository.updateSelfContact("u5") } returns Result.success(Unit)

        val vm = viewModel(5, selfContactVCardUid = null)
        advanceUntilIdle()
        assertEquals(3, vm.uiState.value.contact?.revision)

        vm.toggleMe()
        advanceUntilIdle()

        coVerify(exactly = 2) { contactRepository.getContact(5) }
        assertEquals(4, vm.uiState.value.contact?.revision)
    }

    @Test
    fun `toggleMe does not re-read the contact when the update fails`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { authRepository.updateSelfContact("u5") } returns
            Result.failure(ApiError.Server(500, "boom"))

        val vm = viewModel(5, selfContactVCardUid = null)
        advanceUntilIdle()
        vm.toggleMe()
        advanceUntilIdle()

        coVerify(exactly = 1) { contactRepository.getContact(5) }
    }

    @Test
    fun `toggleMe unmarks the contact by sending a null uid`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { authRepository.updateSelfContact(null) } returns Result.success(Unit)

        // This contact IS already the pointer.
        val vm = viewModel(5, selfContactVCardUid = "u5")
        advanceUntilIdle()

        vm.toggleMe()
        advanceUntilIdle()

        coVerify(exactly = 1) { authRepository.updateSelfContact(null) }
    }

    @Test
    fun `toggleMe surfaces an error on failure`() = runTest(mainDispatcherRule.testDispatcher) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery {
            authRepository.updateSelfContact(
                "u5"
            )
        } returns Result.failure(ApiError.Server(500, "boom"))

        val vm = viewModel(5, selfContactVCardUid = null)
        advanceUntilIdle()

        vm.toggleMe()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error is ApiError.Server)
        assertFalse(vm.uiState.value.isMutating)
    }

    @Test
    fun `toggleMe is a no-op without a loaded contact`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = viewModel(0)
        advanceUntilIdle()

        vm.toggleMe()
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 0) { authRepository.updateSelfContact(any()) }
    }

    @Test
    fun `exportVcf emits ExportReady with the raw bytes`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        val bytes = "BEGIN:VCARD\r\nEND:VCARD\r\n".toByteArray()
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.exportContactVcf("u5", null) } returns Result.success(bytes)

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.exportVcf()
        advanceUntilIdle()

        val event = vm.events.value
        assertTrue(event is ContactDetailEvent.ExportReady)
        val ready = event as ContactDetailEvent.ExportReady
        assertEquals(null, ready.version)
        assertEquals(bytes.contentToString(), ready.bytes.contentToString())
    }

    @Test
    fun `exportVcf failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery {
            contactRepository.exportContactVcf(
                "u5",
                3
            )
        } returns Result.failure(ApiError.Client(400, "bad request"))

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.exportVcf(version = 3)
        advanceUntilIdle()

        assertEquals(null, vm.events.value)
        assertEquals("bad request", vm.uiState.value.error?.message)
    }

    @Test
    fun `exportVcf without a contact uid is a no-op`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.exportVcf()
        advanceUntilIdle()

        assertEquals(null, vm.events.value)
        io.mockk.coVerify(exactly = 0) { contactRepository.exportContactVcf(any(), any()) }
    }

    // --- Issue #3358: Markdown export ---

    @Test
    fun `exportMarkdown share emits MarkdownReady with the document and default scope`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        val document = com.mycorrhizal.crm.model.network.ContactMarkdownDocument(
            "Dana White.md",
            "# Dana White\n".toByteArray()
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery {
            contactRepository.exportContactMarkdown(
                5,
                false
            )
        } returns Result.success(document)

        val vm = viewModel(5)
        advanceUntilIdle()
        vm.exportMarkdown(MarkdownExportMode.Share)
        advanceUntilIdle()

        assertEquals(
            ContactDetailEvent.MarkdownReady(MarkdownExportMode.Share, document),
            vm.events.value
        )
        assertEquals(false, vm.uiState.value.isMutating)
        // Same default as the vCard export: no sensitive flag, ever.
        io.mockk.coVerify(exactly = 1) { contactRepository.exportContactMarkdown(5, false) }
    }

    @Test
    fun `exportMarkdown save carries the save mode`() = runTest(mainDispatcherRule.testDispatcher) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        val document = com.mycorrhizal.crm.model.network.ContactMarkdownDocument(
            "d.md",
            byteArrayOf(1)
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery {
            contactRepository.exportContactMarkdown(
                5,
                false
            )
        } returns Result.success(document)

        val vm = viewModel(5)
        advanceUntilIdle()
        vm.exportMarkdown(MarkdownExportMode.Save)
        advanceUntilIdle()

        assertEquals(
            ContactDetailEvent.MarkdownReady(MarkdownExportMode.Save, document),
            vm.events.value
        )
    }

    @Test
    fun `exportMarkdown not found emits no document and surfaces the error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { contactRepository.exportContactMarkdown(5, false) } returns
            Result.failure(ApiError.Client(404, "not found"))

        val vm = viewModel(5)
        advanceUntilIdle()
        vm.exportMarkdown(MarkdownExportMode.Save)
        advanceUntilIdle()

        assertEquals(null, vm.events.value)
        assertEquals("not found", vm.uiState.value.error?.message)
        assertEquals(false, vm.uiState.value.isMutating)
    }

    @Test
    fun `exportMarkdown before the contact loads is a no-op`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { contactRepository.getContact(5) } returns
            Result.failure(ApiError.Client(404, "not found"))

        val vm = viewModel(5)
        advanceUntilIdle()
        vm.exportMarkdown(MarkdownExportMode.Share)
        advanceUntilIdle()

        assertEquals(null, vm.events.value)
        io.mockk.coVerify(exactly = 0) { contactRepository.exportContactMarkdown(any(), any()) }
    }

    // --- Issue #219: profile-photo upload ---

    @Test
    fun `uploadPhoto uploads the bytes and reloads the contact on success`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        val bytes = ByteArray(64) { it.toByte() }
        coEvery {
            contactRepository.uploadPhoto(
                5,
                bytes,
                "image/jpeg"
            )
        } returns Result.success(Unit)
        vm.uploadPhoto(bytes, "image/jpeg")
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { contactRepository.uploadPhoto(5, bytes, "image/jpeg") }
        // The contact is refetched so the new photoThumbnail/card.photoUri renders immediately.
        io.mockk.coVerify(atLeast = 2) { contactRepository.getContact(5) }
        assertFalse(vm.uiState.value.isMutating)
        assertEquals(null, vm.uiState.value.error)
    }

    @Test
    fun `uploadPhoto failure surfaces the error and does not reload`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        val bytes = ByteArray(64) { it.toByte() }
        coEvery { contactRepository.uploadPhoto(5, bytes, "image/jpeg") } returns
            Result.failure(ApiError.Client(400, "File too large. Maximum size is 10MB"))
        vm.uploadPhoto(bytes, "image/jpeg")
        advanceUntilIdle()

        assertEquals("File too large. Maximum size is 10MB", vm.uiState.value.error?.message)
        assertFalse(vm.uiState.value.isMutating)
        io.mockk.coVerify(exactly = 1) { contactRepository.getContact(5) }
    }

    // --- CON-01..04 style: the isMutating double-submit guard shared by
    // delete/archive/export/upload. Coverage-analysis follow-up: nothing
    // proved the early return in each of these actually blocks a second
    // concurrent call while one is in flight. ---

    @Test
    fun `deleteContact ignores a second call while the first is in flight`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        val gate = CompletableDeferred<Unit>()
        coEvery { contactRepository.deleteContact(5, any()) } coAnswers {
            gate.await()
            Result.success(Unit)
        }

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.deleteContact()
        advanceUntilIdle() // isMutating flips true and the coroutine suspends on the gate
        assertTrue(vm.uiState.value.isMutating)

        vm.deleteContact() // a second call while the first is still in flight must be a no-op

        gate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { contactRepository.deleteContact(5, any()) }
        assertEquals(ContactDetailEvent.ContactDeleted, vm.events.value)
    }

    @Test
    fun `setArchived ignores a second call while the first is in flight`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        val gate = CompletableDeferred<Unit>()
        coEvery { contactRepository.archiveContact(5) } coAnswers {
            gate.await()
            Result.success(Unit)
        }

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.setArchived(archived = true)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isMutating)

        vm.setArchived(archived = true)

        gate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { contactRepository.archiveContact(5) }
    }

    @Test
    fun `uploadPhoto ignores a second call while the first is in flight`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        val bytes = ByteArray(8) { it.toByte() }
        val gate = CompletableDeferred<Unit>()
        coEvery { contactRepository.uploadPhoto(5, bytes, "image/jpeg") } coAnswers {
            gate.await()
            Result.success(Unit)
        }

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.uploadPhoto(bytes, "image/jpeg")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isMutating)

        vm.uploadPhoto(bytes, "image/jpeg")

        gate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { contactRepository.uploadPhoto(5, bytes, "image/jpeg") }
    }

    @Test
    fun `isMutating is shared across actions -- exportVcf is blocked while deleteContact is in flight`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            val gate = CompletableDeferred<Unit>()
            coEvery { contactRepository.deleteContact(5, any()) } coAnswers {
                gate.await()
                Result.success(Unit)
            }

            val vm = viewModel(5)
            advanceUntilIdle()

            vm.deleteContact()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isMutating)

            // A completely different mutating action must also be blocked by the
            // same shared isMutating flag.
            vm.exportVcf()

            gate.complete(Unit)
            advanceUntilIdle()

            coVerify(exactly = 0) { contactRepository.exportContactVcf(any(), any()) }
        }

    // --- Issue #220: External Links panel + Immich ---

    @Test
    fun `external links and the immich summary load alongside the contact`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        // Re-stub after the helper's defaults (mockk last-registered-wins).
        coEvery { externalIdentityRepository.listForContact("u5") } returns Result.success(
            listOf(
                ExternalIdentity(
                    id = "i1",
                    entityId = "u5",
                    system = "paperless",
                    externalId = "doc-1"
                )
            )
        )
        coEvery { immichRepository.getContactSummary("u5") } returns Result.success(
            com.mycorrhizal.crm.model.network.ImmichPersonSummary(
                personName = "Alice",
                photoCount = 42
            )
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(1, state.externalIdentities.size)
        assertEquals("paperless", state.externalIdentities.first().system)
        assertEquals("Alice", state.immichSummary?.personName)
        assertEquals(42, state.immichSummary?.photoCount)
    }

    @Test
    fun `a contact without a vcard uid never loads external links`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 0) { externalIdentityRepository.listForContact(any()) }
        io.mockk.coVerify(exactly = 0) { immichRepository.getContactSummary(any()) }
    }

    @Test
    fun `immich configured flag reflects the user's connection`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        coEvery { immichRepository.isConfigured() } returns Result.success(true)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.immichConfigured)
    }

    @Test
    fun `deleteExternalIdentity reloads the panel on success`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { externalIdentityRepository.delete("i1") } returns Result.success(Unit)

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.deleteExternalIdentity("i1")
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { externalIdentityRepository.delete("i1") }
        // The panel is refetched after the delete.
        io.mockk.coVerify(atLeast = 2) { externalIdentityRepository.listForContact("u5") }
        assertFalse(vm.uiState.value.isExternalLinkMutating)
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `deleteExternalIdentity failure surfaces the error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery {
            externalIdentityRepository.delete(
                "i1"
            )
        } returns Result.failure(ApiError.Client(404, "External identity not found"))

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.deleteExternalIdentity("i1")
        advanceUntilIdle()

        assertEquals(404, (vm.uiState.value.error as? ApiError.Client)?.code)
        assertFalse(vm.uiState.value.isExternalLinkMutating)
    }

    @Test
    fun `unlinkImmichPerson clears the summary and reloads the panel`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { immichRepository.unlinkPerson("u5") } returns Result.success(Unit)

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.unlinkImmichPerson()
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { immichRepository.unlinkPerson("u5") }
        assertNull(vm.uiState.value.immichSummary)
        io.mockk.coVerify(atLeast = 2) { externalIdentityRepository.listForContact("u5") }
    }

    // --- Issue #836: external activities + Immich sync-now ---

    @Test
    fun `external activities load alongside the contact`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        coEvery { externalActivityRepository.listForContact("u5") } returns Result.success(
            listOf(
                ExternalActivity(
                    id = "a1",
                    entityId = "u5",
                    sourceSystem = "immich",
                    externalId = "asset-1",
                    type = "photo-appearance",
                    occurredAt = "2026-08-01T10:00:00Z"
                )
            )
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(1, state.externalActivities.size)
        assertEquals("photo-appearance", state.externalActivities.first().type)
    }

    @Test
    fun `syncImmich syncs then reloads the panel`() = runTest(mainDispatcherRule.testDispatcher) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { immichRepository.syncNow() } returns Result.success(Unit)

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.syncImmich()
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { immichRepository.syncNow() }
        // The panel is refetched after the sync (identities, summary, and activities).
        io.mockk.coVerify(atLeast = 2) { externalIdentityRepository.listForContact("u5") }
        io.mockk.coVerify(atLeast = 2) { externalActivityRepository.listForContact("u5") }
        assertFalse(vm.uiState.value.immichSyncing)
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `syncImmich failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { immichRepository.syncNow() } returns Result.failure(
            ApiError.Server(503, "Immich unreachable")
        )

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.syncImmich()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.immichSyncing)
        assertTrue(vm.uiState.value.error != null)
    }

    @Test
    fun `syncImmich ignores a second call while the first is in flight`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            val gate = CompletableDeferred<Unit>()
            coEvery { immichRepository.syncNow() } coAnswers {
                gate.await()
                Result.success(Unit)
            }

            val vm = viewModel(5)
            advanceUntilIdle()

            vm.syncImmich()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.immichSyncing)

            vm.syncImmich()

            gate.complete(Unit)
            advanceUntilIdle()

            coVerify(exactly = 1) { immichRepository.syncNow() }
        }

    @Test
    fun `loadImmichPeople populates the picker's person list`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery { immichRepository.listPeople() } returns Result.success(
            listOf(ImmichPerson(id = "p1", name = "Alice"), ImmichPerson(id = "p2", name = "Bob"))
        )
        vm.loadImmichPeople()
        advanceUntilIdle()

        assertEquals(2, vm.uiState.value.immichPeople.size)
        assertEquals("Alice", vm.uiState.value.immichPeople.first().name)
        assertFalse(vm.uiState.value.immichPeopleLoading)
    }

    @Test
    fun `linkImmichPerson links and loads the person's assets`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery { immichRepository.linkPerson("u5", any()) } returns Result.success(Unit)
        coEvery { immichRepository.listContactAssets("u5") } returns Result.success(
            listOf(com.mycorrhizal.crm.model.network.ImmichAssetSummary(id = "a1"))
        )
        vm.linkImmichPerson(ImmichPerson(id = "p1", name = "Alice"))
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { immichRepository.linkPerson("u5", any()) }
        assertEquals(1, vm.uiState.value.immichAssets.size)
        assertEquals("a1", vm.uiState.value.immichAssets.first().id)
    }

    @Test
    fun `pickImmichAsset hands the fetched bytes to the callback`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        val bytes = ByteArray(128) { it.toByte() }
        coEvery { immichRepository.getAssetImageBytes("u5", "a1") } returns Result.success(bytes)
        var handed: ByteArray? = null
        vm.pickImmichAsset("a1") { handed = it }
        advanceUntilIdle()

        assertEquals(bytes.contentToString(), handed?.contentToString())
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `pickImmichAsset failure surfaces the error without a callback`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery {
            immichRepository.getThumbnailBytes(
                "u5"
            )
        } returns Result.failure(ApiError.Server(503, "boom"))
        var handed = false
        vm.pickImmichAsset(null) { handed = true }
        advanceUntilIdle()

        assertFalse(handed)
        assertTrue(vm.uiState.value.error != null)
    }

    // --- isExternalLinkMutating / immichPeopleLoading double-submit guards
    // (coverage-analysis follow-up; same rationale as the isMutating tests
    // above). ---

    @Test
    fun `deleteExternalIdentity ignores a second call while the first is in flight`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            val gate = CompletableDeferred<Unit>()
            coEvery { externalIdentityRepository.delete("i1") } coAnswers {
                gate.await()
                Result.success(Unit)
            }

            val vm = viewModel(5)
            advanceUntilIdle()

            vm.deleteExternalIdentity("i1")
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isExternalLinkMutating)

            vm.deleteExternalIdentity("i1")

            gate.complete(Unit)
            advanceUntilIdle()

            coVerify(exactly = 1) { externalIdentityRepository.delete("i1") }
        }

    @Test
    fun `isExternalLinkMutating is shared -- unlinkImmichPerson is blocked while deleteExternalIdentity is in flight`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            val gate = CompletableDeferred<Unit>()
            coEvery { externalIdentityRepository.delete("i1") } coAnswers {
                gate.await()
                Result.success(Unit)
            }

            val vm = viewModel(5)
            advanceUntilIdle()

            vm.deleteExternalIdentity("i1")
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isExternalLinkMutating)

            vm.unlinkImmichPerson()

            gate.complete(Unit)
            advanceUntilIdle()

            coVerify(exactly = 0) { immichRepository.unlinkPerson(any()) }
        }

    @Test
    fun `loadImmichPeople ignores a second call while the first is in flight`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                uid = "u5",
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            val gate = CompletableDeferred<Unit>()
            coEvery { immichRepository.listPeople() } coAnswers {
                gate.await()
                Result.success(emptyList())
            }

            val vm = viewModel(5)
            advanceUntilIdle()

            vm.loadImmichPeople()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.immichPeopleLoading)

            vm.loadImmichPeople()

            gate.complete(Unit)
            advanceUntilIdle()

            coVerify(exactly = 1) { immichRepository.listPeople() }
        }

    // --- M24: inline circle/tag editors ---

    @Test
    fun `circles and tags load into the editors alongside the contact`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        // Re-stub after the helper's defaults (mockk last-registered-wins) and before the
        // membership-load coroutines are scheduled to run.
        coEvery { circleRepository.circlesForContact("u5") } returns Result.success(
            listOf(com.mycorrhizal.crm.model.network.Circle(id = "c1", name = "friends"))
        )
        coEvery { circleRepository.list(any(), any()) } returns Result.success(
            listOf(
                com.mycorrhizal.crm.model.network.Circle(id = "c1", name = "friends"),
                com.mycorrhizal.crm.model.network.Circle(id = "c2", name = "family")
            )
        )
        coEvery { tagRepository.tagsForContact("u5") } returns Result.success(
            listOf(com.mycorrhizal.crm.model.network.Tag(id = "t1", name = "close"))
        )
        coEvery { tagRepository.list(any(), any()) } returns Result.success(
            listOf(
                com.mycorrhizal.crm.model.network.Tag(id = "t1", name = "close"),
                com.mycorrhizal.crm.model.network.Tag(id = "t2", name = "work")
            )
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(listOf("friends"), state.contactCircles.map { it.name })
        assertEquals(2, state.allCircles.size)
        assertEquals(listOf("close"), state.contactTags.map { it.name })
        assertEquals(2, state.allTags.size)
    }

    @Test
    fun `addCircle writes the membership and refreshes the derivations`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { circleRepository.addMember("c2", "u5") } returns Result.success(
            com.mycorrhizal.crm.model.network.CircleMember(circleId = "c2", memberVCardUid = "u5")
        )

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.addCircle(com.mycorrhizal.crm.model.network.Circle(id = "c2", name = "family"))
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { circleRepository.addMember("c2", "u5") }
        // The derivation is refetched after the write.
        io.mockk.coVerify(atLeast = 2) { circleRepository.circlesForContact("u5") }
    }

    @Test
    fun `removeTag writes the untagging and refreshes the derivations`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { tagRepository.removeContact("t1", "u5") } returns Result.success(Unit)

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.removeTag(com.mycorrhizal.crm.model.network.Tag(id = "t1", name = "close"))
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { tagRepository.removeContact("t1", "u5") }
    }

    // --- M20: reminder completions on the timeline ---

    @Test
    fun `completions load alongside the contact`() = runTest(mainDispatcherRule.testDispatcher) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        // Re-stub after the helper's default (mockk last-registered-wins).
        coEvery { reminderRepository.listCompletions(5) } returns Result.success(
            listOf(
                com.mycorrhizal.crm.model.network.ReminderCompletion(
                    id = 1,
                    contactId = 5,
                    message = "Done with gift",
                    completedAt = "2026-08-12T10:00:00Z"
                )
            )
        )
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.completions.size)
        assertEquals("Done with gift", vm.uiState.value.completions[0].message)
    }

    @Test
    fun `a completions fetch failure does not fail the contact load`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery {
            reminderRepository.listCompletions(
                5
            )
        } returns Result.failure(ApiError.Server(500, "boom"))

        val vm = viewModel(5)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("Dana White", state.contact?.card?.name?.full)
        assertNull(state.error)
        assertTrue(state.completions.isEmpty())
    }

    @Test
    fun `undoCompletion deletes the completion and reloads the list`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { reminderRepository.deleteCompletion(7) } returns Result.success(Unit)
        coEvery { reminderRepository.listCompletions(5) } returns Result.success(emptyList())

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.undoCompletion(7)
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { reminderRepository.deleteCompletion(7) }
        // M20 test case 4: after the undo the completion list is refetched, so a deleted
        // completion is gone from the timeline (its pre-completion state).
        io.mockk.coVerify(exactly = 2) { reminderRepository.listCompletions(5) }
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `undoCompletion failure surfaces the error and keeps the completion`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)
        coEvery { reminderRepository.deleteCompletion(7) } returns Result.failure(
            ApiError.Client(404, "Reminder completion not found")
        )

        val vm = viewModel(5)
        advanceUntilIdle()

        vm.undoCompletion(7)
        advanceUntilIdle()

        assertEquals(404, (vm.uiState.value.error as? ApiError.Client)?.code)
    }

    // --- Issue #236: Paperless/Seafile/Nextcloud create/link pickers ---

    @Test
    fun `loadExternalLinks populates the three configured gates`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        // viewModel() applies its default (all-false) stubExternalLinks() stubs during
        // construction; override them afterward, then let init's launched coroutines run.
        val vm = viewModel(5)
        coEvery { paperlessRepository.isConfigured() } returns Result.success(true)
        coEvery { seafileRepository.isConfigured() } returns Result.success(true)
        coEvery { nextcloudRepository.isConfigured() } returns Result.success(false)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.paperlessConfigured)
        assertTrue(vm.uiState.value.seafileConfigured)
        assertFalse(vm.uiState.value.nextcloudConfigured)
    }

    @Test
    fun `loadPaperlessDocuments populates the picker's document list`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery { paperlessRepository.searchDocuments(null) } returns Result.success(
            listOf(PaperlessDocument(id = 1, title = "Lease"))
        )
        vm.loadPaperlessDocuments()
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.paperlessDocuments.size)
        assertEquals("Lease", vm.uiState.value.paperlessDocuments.first().title)
        assertFalse(vm.uiState.value.paperlessDocumentsLoading)
    }

    @Test
    fun `linkPaperlessDocument links then reloads the panel`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery { paperlessRepository.linkDocument("u5", "1") } returns Result.success(Unit)
        vm.linkPaperlessDocument(PaperlessDocument(id = 1, title = "Lease"))
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { paperlessRepository.linkDocument("u5", "1") }
        io.mockk.coVerify(atLeast = 2) { externalIdentityRepository.listForContact("u5") }
    }

    @Test
    fun `linkPaperlessDocument failure surfaces the error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery { paperlessRepository.linkDocument("u5", "1") } returns Result.failure(
            ApiError.Client(409, "Already linked")
        )
        vm.linkPaperlessDocument(PaperlessDocument(id = 1, title = "Lease"))
        advanceUntilIdle()

        assertEquals("Already linked", vm.uiState.value.error?.message)
    }

    @Test
    fun `loadSeafileLibraries populates the picker's top level`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery { seafileRepository.listLibraries() } returns Result.success(
            listOf(SeafileLibrary(id = "r1", name = "Docs"))
        )
        vm.loadSeafileLibraries()
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.seafileLibraries.size)
        assertNull(vm.uiState.value.seafileBrowseRepoId)
    }

    @Test
    fun `loadSeafileLibraries failure surfaces the error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery { seafileRepository.listLibraries() } returns Result.failure(
            ApiError.Server(500, "boom")
        )
        vm.loadSeafileLibraries()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error is ApiError.Server)
        assertFalse(vm.uiState.value.seafileBrowseLoading)
    }

    @Test
    fun `enterSeafileDir failure surfaces the error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery { seafileRepository.listDir("r1", "/") } returns
            Result.failure(ApiError.Client(404, "Directory not found"))
        vm.enterSeafileDir("r1")
        advanceUntilIdle()

        assertEquals(404, (vm.uiState.value.error as? ApiError.Client)?.code)
        assertFalse(vm.uiState.value.seafileBrowseLoading)
        // The failed directory is still recorded (matches the loading-flag reset
        // behaviour of the other browse failures) rather than silently reverting.
        assertEquals("r1", vm.uiState.value.seafileBrowseRepoId)
    }

    @Test
    fun `enterSeafileDir then backSeafileDir returns to the library list`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery { seafileRepository.listLibraries() } returns Result.success(
            listOf(SeafileLibrary(id = "r1", name = "Docs"))
        )
        coEvery { seafileRepository.listDir("r1", "/") } returns Result.success(
            listOf(SeafileItem(id = "f1", name = "doc.pdf", type = "file"))
        )
        vm.enterSeafileDir("r1")
        advanceUntilIdle()

        assertEquals("r1", vm.uiState.value.seafileBrowseRepoId)
        assertEquals(1, vm.uiState.value.seafileBrowseItems.size)

        vm.backSeafileDir()
        advanceUntilIdle()

        assertNull(vm.uiState.value.seafileBrowseRepoId)
        io.mockk.coVerify(exactly = 1) { seafileRepository.listLibraries() }
    }

    @Test
    fun `linkSeafileItem joins the browse path and reloads the panel`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery { seafileRepository.listDir("r1", "/") } returns Result.success(emptyList())
        vm.enterSeafileDir("r1")
        advanceUntilIdle()

        val expectedRequest = SeafileLinkRequest(
            repoId = "r1",
            path = "/doc.pdf",
            name = "doc.pdf",
            type = "file",
            size = 1024
        )
        coEvery { seafileRepository.linkItem("u5", expectedRequest) } returns Result.success(Unit)
        vm.linkSeafileItem(SeafileItem(id = "f1", name = "doc.pdf", type = "file", size = 1024))
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { seafileRepository.linkItem("u5", expectedRequest) }
        io.mockk.coVerify(atLeast = 2) { externalIdentityRepository.listForContact("u5") }
    }

    @Test
    fun `linkSeafileItem failure surfaces the error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery { seafileRepository.listDir("r1", "/") } returns Result.success(emptyList())
        vm.enterSeafileDir("r1")
        advanceUntilIdle()

        val expectedRequest = SeafileLinkRequest(
            repoId = "r1",
            path = "/doc.pdf",
            name = "doc.pdf",
            type = "file",
            size = 1024
        )
        coEvery { seafileRepository.linkItem("u5", expectedRequest) } returns
            Result.failure(ApiError.Client(409, "Already linked"))
        vm.linkSeafileItem(SeafileItem(id = "f1", name = "doc.pdf", type = "file", size = 1024))
        advanceUntilIdle()

        assertEquals("Already linked", vm.uiState.value.error?.message)
    }

    @Test
    fun `loadNextcloudDir populates the browse list at the given path`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery { nextcloudRepository.listDir("/Photos") } returns Result.success(
            listOf(WebDAVItem(name = "img.jpg", path = "/Photos/img.jpg", type = "file"))
        )
        vm.loadNextcloudDir("/Photos")
        advanceUntilIdle()

        assertEquals("/Photos", vm.uiState.value.nextcloudBrowsePath)
        assertEquals(1, vm.uiState.value.nextcloudBrowseItems.size)
        assertFalse(vm.uiState.value.nextcloudBrowseLoading)
    }

    @Test
    fun `loadNextcloudDir failure surfaces the error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        coEvery {
            nextcloudRepository.listDir(
                "/Photos"
            )
        } returns Result.failure(ApiError.Server(500, "boom"))
        vm.loadNextcloudDir("/Photos")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error is ApiError.Server)
        assertFalse(vm.uiState.value.nextcloudBrowseLoading)
    }

    @Test
    fun `linkNextcloudItem links then reloads the panel`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        val item = WebDAVItem(
            name = "img.jpg",
            path = "/Photos/img.jpg",
            type = "file",
            size = 2048
        )
        coEvery { nextcloudRepository.linkItem("u5", item) } returns Result.success(Unit)
        vm.linkNextcloudItem(item)
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 1) { nextcloudRepository.linkItem("u5", item) }
        io.mockk.coVerify(atLeast = 2) { externalIdentityRepository.listForContact("u5") }
    }

    @Test
    fun `linkNextcloudItem failure surfaces the error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(
            id = 5,
            uid = "u5",
            card = Card(name = Name(full = "Dana White"))
        )
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        val item = WebDAVItem(
            name = "img.jpg",
            path = "/Photos/img.jpg",
            type = "file",
            size = 2048
        )
        coEvery { nextcloudRepository.linkItem("u5", item) } returns
            Result.failure(ApiError.Client(409, "Already linked"))
        vm.linkNextcloudItem(item)
        advanceUntilIdle()

        assertEquals("Already linked", vm.uiState.value.error?.message)
    }

    // --- Issue #830: saveFieldValue (per-contact custom-field value editing) ---

    @Test
    fun `saveFieldValue upserts the definition into the existing set and sends the full replace`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)

            val vm = viewModel(5)
            // Overrides the helper's default any()-matched empty-list stub — must be set after
            // viewModel(5) so this more specific stub wins for the id-5 call load() is about to make.
            coEvery { fieldDefinitionRepository.contactValues(5) } returns Result.success(
                listOf(FieldValue(id = 1, fieldDefinitionId = "d1", value = "Latte"))
            )
            advanceUntilIdle()
            assertEquals("Latte", vm.uiState.value.fieldValuesByDefinitionId["d1"])

            val slot = slot<ContactFieldValuesInput>()
            coEvery {
                fieldDefinitionRepository.replaceContactValues(
                    5,
                    capture(slot)
                )
            } returns Result.success(
                listOf(
                    FieldValue(id = 1, fieldDefinitionId = "d1", value = "Latte"),
                    FieldValue(id = 2, fieldDefinitionId = "d2", value = "M")
                )
            )

            vm.saveFieldValue("d2", "M")
            advanceUntilIdle()

            val sent = slot.captured.fieldValues.associate { it.fieldDefinitionId to it.value }
            assertEquals(mapOf("d1" to "Latte", "d2" to "M"), sent)
            assertEquals("M", vm.uiState.value.fieldValuesByDefinitionId["d2"])
            assertNull(vm.uiState.value.savingFieldDefinitionId)
        }

    @Test
    fun `saveFieldValue with a null value omits the definition from the payload instead of sending null`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)
            coEvery { fieldDefinitionRepository.contactValues(5) } returns Result.success(
                listOf(FieldValue(id = 1, fieldDefinitionId = "d1", value = "Latte"))
            )

            val vm = viewModel(5)
            advanceUntilIdle()

            val slot = slot<ContactFieldValuesInput>()
            coEvery {
                fieldDefinitionRepository.replaceContactValues(
                    5,
                    capture(slot)
                )
            } returns Result.success(emptyList())

            vm.saveFieldValue("d1", null)
            advanceUntilIdle()

            assertTrue(slot.captured.fieldValues.none { it.fieldDefinitionId == "d1" })
            assertTrue(vm.uiState.value.fieldValuesByDefinitionId.isEmpty())
        }

    @Test
    fun `saveFieldValue ignores a second call while the first is in flight`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        advanceUntilIdle()

        val gate = CompletableDeferred<Unit>()
        coEvery { fieldDefinitionRepository.replaceContactValues(5, any()) } coAnswers {
            gate.await()
            Result.success(listOf(FieldValue(id = 1, fieldDefinitionId = "d1", value = "Latte")))
        }

        vm.saveFieldValue("d1", "Latte")
        advanceUntilIdle() // savingFieldDefinitionId flips to "d1" and the coroutine suspends on the gate
        assertEquals("d1", vm.uiState.value.savingFieldDefinitionId)

        vm.saveFieldValue("d2", "M") // a second call while the first is still in flight must be a no-op

        gate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { fieldDefinitionRepository.replaceContactValues(5, any()) }
    }

    @Test
    fun `saveFieldValue failure surfaces the error and clears savingFieldDefinitionId without mutating values`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)

            val vm = viewModel(5)
            coEvery { fieldDefinitionRepository.contactValues(5) } returns Result.success(
                listOf(FieldValue(id = 1, fieldDefinitionId = "d1", value = "Latte"))
            )
            advanceUntilIdle()

            coEvery { fieldDefinitionRepository.replaceContactValues(5, any()) } returns
                Result.failure(ApiError.Client(500, "boom"))

            vm.saveFieldValue("d1", "Espresso")
            advanceUntilIdle()

            assertEquals("boom", vm.uiState.value.error?.message)
            assertNull(vm.uiState.value.savingFieldDefinitionId)
            assertEquals("Latte", vm.uiState.value.fieldValuesByDefinitionId["d1"])
        }

    // --- Issue #4207: no full-replace PUT before the existing values are known ---

    private fun value(id: String, value: String) = FieldValue(fieldDefinitionId = id, value = value)

    private fun stubDana() {
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        )
        coEvery { fieldDefinitionRepository.replaceContactValues(5, any()) } returns
            Result.success(emptyList())
    }

    @Test
    fun `saveFieldValue is refused when the existing values failed to load`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDana()
            val vm = viewModel(5)
            coEvery { fieldDefinitionRepository.contactValues(5) } returns
                Result.failure(ApiError.Server(500, "boom"))
            advanceUntilIdle()

            vm.saveFieldValue("d1", "Latte")
            advanceUntilIdle()

            coVerify(exactly = 0) { fieldDefinitionRepository.replaceContactValues(any(), any()) }
            assertNull(vm.uiState.value.savingFieldDefinitionId)
        }

    @Test
    fun `saveFieldValue sends no request while the values are still loading`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDana()
            val vm = viewModel(5)
            val pending = CompletableDeferred<Result<List<FieldValue>>>()
            coEvery { fieldDefinitionRepository.contactValues(5) } coAnswers { pending.await() }
            advanceUntilIdle()

            vm.saveFieldValue("d1", "Latte")
            advanceUntilIdle()

            coVerify(exactly = 0) { fieldDefinitionRepository.replaceContactValues(any(), any()) }
        }

    @Test
    fun `a values answer requested before a save does not roll the save back`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDana()
            val vm = viewModel(5)
            val late = CompletableDeferred<Result<List<FieldValue>>>()
            var calls = 0
            coEvery { fieldDefinitionRepository.contactValues(5) } coAnswers {
                if (calls++ == 0) Result.success(listOf(value("d1", "Latte"))) else late.await()
            }
            coEvery { fieldDefinitionRepository.replaceContactValues(5, any()) } returns
                Result.success(listOf(value("d1", "Mocha")))
            advanceUntilIdle()
            vm.load() // second values request, parked
            advanceUntilIdle()
            vm.saveFieldValue("d1", "Mocha")
            advanceUntilIdle()

            late.complete(Result.success(listOf(value("d1", "Latte"))))
            advanceUntilIdle()

            assertEquals("Mocha", vm.uiState.value.fieldValuesByDefinitionId["d1"])
        }

    @Test
    fun `retrying a failed values load repeats only that request and allows saving`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDana()
            val vm = viewModel(5)
            coEvery { fieldDefinitionRepository.contactValues(5) } returnsMany listOf(
                Result.failure(ApiError.Server(500, "boom")),
                Result.success(listOf(value("d1", "Latte")))
            )
            advanceUntilIdle()
            assertFalse(vm.uiState.value.fieldValuesLoaded)
            assertEquals("boom", vm.uiState.value.fieldValuesError?.message)

            vm.loadFieldValues()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.fieldValuesLoaded)
            assertNull(vm.uiState.value.fieldValuesError)
            assertEquals("Latte", vm.uiState.value.fieldValuesByDefinitionId["d1"])
            coVerify(exactly = 1) { contactRepository.getContact(5) }
            coVerify(exactly = 1) { fieldDefinitionRepository.list() }
        }

    @Test
    fun `a failed values reload keeps the loaded set usable`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDana()
            val vm = viewModel(5)
            coEvery { fieldDefinitionRepository.contactValues(5) } returnsMany listOf(
                Result.success(listOf(value("d1", "Latte"))),
                Result.failure(ApiError.Server(500, "boom"))
            )
            advanceUntilIdle()
            vm.load()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.fieldValuesLoaded)
            assertNull(vm.uiState.value.fieldValuesError)
            assertEquals("Latte", vm.uiState.value.fieldValuesByDefinitionId["d1"])
        }

    // --- Issue #4208: field visibility load and save ordering ---

    private fun visibilityWith(state: String) =
        ContactFieldVisibility(overrides = mapOf("emails" to state))

    @Test
    fun `saving field visibility is refused when loading the overrides failed`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDana()
            coEvery { contactFieldVisibilityRepository.put(5, any()) } returns
                Result.success(ContactFieldVisibility())
            val vm = viewModel(5)
            coEvery { contactFieldVisibilityRepository.get(5) } returns
                Result.failure(ApiError.Server(500, "boom"))
            advanceUntilIdle()

            vm.saveFieldVisibility(ContactFieldVisibilityInput())
            advanceUntilIdle()

            coVerify(exactly = 0) { contactFieldVisibilityRepository.put(any(), any()) }
        }

    @Test
    fun `resetting field visibility is refused when loading the overrides failed`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDana()
            coEvery { contactFieldVisibilityRepository.reset(5) } returns
                Result.success(ContactFieldVisibility())
            val vm = viewModel(5)
            coEvery { contactFieldVisibilityRepository.get(5) } returns
                Result.failure(ApiError.Server(500, "boom"))
            advanceUntilIdle()

            vm.resetFieldVisibility()
            advanceUntilIdle()

            coVerify(exactly = 0) { contactFieldVisibilityRepository.reset(any()) }
        }

    @Test
    fun `a late field visibility load does not overwrite a save`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDana()
            val vm = viewModel(5)
            val late = CompletableDeferred<Result<ContactFieldVisibility>>()
            var calls = 0
            coEvery { contactFieldVisibilityRepository.get(5) } coAnswers {
                if (calls++ == 0) Result.success(visibilityWith("hide")) else late.await()
            }
            coEvery { contactFieldVisibilityRepository.put(5, any()) } returns
                Result.success(visibilityWith("show"))
            advanceUntilIdle()
            vm.load() // second GET, parked
            advanceUntilIdle()
            vm.saveFieldVisibility(
                ContactFieldVisibilityInput(overrides = mapOf("emails" to "show"))
            )
            advanceUntilIdle()

            late.complete(Result.success(visibilityWith("hide")))
            advanceUntilIdle()

            assertEquals("show", vm.uiState.value.fieldVisibility?.overrides?.get("emails"))
        }

    @Test
    fun `a field visibility load that throws is reported and can be retried`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDana()
            val vm = viewModel(5)
            var calls = 0
            coEvery { contactFieldVisibilityRepository.get(5) } coAnswers {
                if (calls++ == 0) error("socket closed") else Result.success(visibilityWith("show"))
            }
            advanceUntilIdle()
            assertNull(vm.uiState.value.fieldVisibility)
            assertTrue(vm.uiState.value.fieldVisibilityLoadError != null)

            vm.loadFieldVisibility()
            advanceUntilIdle()

            assertNull(vm.uiState.value.fieldVisibilityLoadError)
            assertEquals("show", vm.uiState.value.fieldVisibility?.overrides?.get("emails"))
        }

    // --- Issue #4186: a stale contact load must not roll back newer state ---

    private fun revised(revision: Int?, name: String = "Dana White") = ContactRecordResponse(
        id = 5,
        uid = "u5",
        revision = revision,
        card = Card(name = Name(full = name)),
        isFavorite = true
    )

    @Test
    fun `a stale load response landing after a favorite toggle does not restore an old revision`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val slow = CompletableDeferred<Result<ContactRecordResponse>>()
            var calls = 0
            coEvery { contactRepository.getContact(5) } coAnswers {
                when (calls++) {
                    0 -> Result.success(revised(3))
                    1 -> slow.await()
                    else -> Result.success(revised(4).copy(isFavorite = false))
                }
            }
            coEvery { contactRepository.unfavoriteContact(5) } returns Result.success(Unit)
            val vm = viewModel(5)
            advanceUntilIdle()
            vm.load()
            advanceUntilIdle()
            vm.toggleFavorite()
            advanceUntilIdle()

            slow.complete(Result.success(revised(3)))
            advanceUntilIdle()

            assertEquals(4, vm.uiState.value.contact?.revision)
            assertFalse(vm.uiState.value.contact?.isFavorite!!)
            assertFalse(vm.uiState.value.isLoading)
        }

    @Test
    fun `a stale load after toggleMe keeps the newer revision`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val slow = CompletableDeferred<Result<ContactRecordResponse>>()
            var calls = 0
            coEvery { contactRepository.getContact(5) } coAnswers {
                when (calls++) {
                    0 -> Result.success(revised(3))
                    1 -> slow.await()
                    else -> Result.success(revised(4))
                }
            }
            coEvery { authRepository.updateSelfContact("u5") } returns Result.success(Unit)
            val vm = viewModel(5)
            advanceUntilIdle()
            vm.load()
            advanceUntilIdle()
            vm.toggleMe()
            advanceUntilIdle()

            slow.complete(Result.success(revised(3, name = "Old Name")))
            advanceUntilIdle()

            assertEquals(4, vm.uiState.value.contact?.revision)
            assertEquals("Dana White", vm.uiState.value.contact?.card?.name?.full)
        }

    @Test
    fun `a stale load landing between the closeness write and the revision re-read keeps the new closeness`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val slow = CompletableDeferred<Result<ContactRecordResponse>>()
            val refresh = CompletableDeferred<Result<ContactRecordResponse>>()
            var calls = 0
            coEvery { contactRepository.getContact(5) } coAnswers {
                when (calls++) {
                    0 -> Result.success(revised(3))
                    1 -> slow.await()
                    else -> refresh.await()
                }
            }
            coEvery { contactRepository.setTargetCloseness(5, "close") } returns
                Result.success(ContactTargetClosenessResponse(targetCloseness = "close"))
            val vm = viewModel(5)
            advanceUntilIdle()
            vm.load()
            advanceUntilIdle()
            vm.setTargetCloseness("close")
            advanceUntilIdle()

            slow.complete(Result.success(revised(3)))
            advanceUntilIdle()

            assertEquals("close", vm.uiState.value.contact?.crm?.targetCloseness)
            refresh.complete(Result.success(revised(4)))
            advanceUntilIdle()
            assertEquals(4, vm.uiState.value.contact?.revision)
        }

    @Test
    fun `a load with a null revision is still applied`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.getContact(5) } returnsMany listOf(
                Result.success(revised(3)),
                Result.success(revised(null, name = "Older Server"))
            )
            val vm = viewModel(5)
            advanceUntilIdle()
            vm.load()
            advanceUntilIdle()

            assertEquals("Older Server", vm.uiState.value.contact?.card?.name?.full)
        }

    // --- Issue #383 (ADR-0023): relationship health score ---

    @Test
    fun `score loads into state alongside the contact`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val record = ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        coEvery { contactRepository.getContact(5) } returns Result.success(record)

        val vm = viewModel(5)
        // Re-stub after viewModel(5) — its own stubScore() default (any())
        // would otherwise win over a specific stub declared before it, since
        // mockk resolves overlapping matchers by declaration order.
        coEvery { contactScoreRepository.getScore(5) } returns Result.success(
            ContactScoreResponse(contactId = 5, score = 42, band = "russula")
        )
        advanceUntilIdle()

        val score = vm.uiState.value.score
        assertEquals(42, score?.score)
        assertEquals("russula", score?.band)
        coVerify { contactScoreRepository.getScore(5) }
    }

    @Test
    fun `a score fetch failure leaves score null without failing the contact load`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val record = ContactRecordResponse(
                id = 5,
                card = Card(name = Name(full = "Dana White"))
            )
            coEvery { contactRepository.getContact(5) } returns Result.success(record)

            val vm = viewModel(5)
            // Re-stub after viewModel(5) — see the note in the success test above.
            coEvery {
                contactScoreRepository.getScore(
                    5
                )
            } returns Result.failure(ApiError.Client(404, "not found"))
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals("Dana White", state.contact?.card?.name?.full)
            assertNull(state.error) // the score failure must not surface as the screen's error
            assertNull(state.score)
        }

    @Test
    fun `score is never fetched for the missing-contact-id case`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = viewModel(0)
        advanceUntilIdle()

        assertNull(vm.uiState.value.score)
        coVerify(exactly = 0) { contactScoreRepository.getScore(any()) }
    }

    @Test
    fun `loads the per-contact field visibility`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        )

        val vm = viewModel(
            5,
            fieldVisibility = ContactFieldVisibility(
                overrides = mapOf("emails" to "hide"),
                resolved = ResolvedFieldVisibility(
                    fields = mapOf("emails" to false, "phones" to true),
                    hideEmpty = true
                )
            )
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(ContactFieldKey.EMAILS in state.resolvedEnabledFields)
        assertTrue(ContactFieldKey.PHONES in state.resolvedEnabledFields)
        assertTrue(state.resolvedHideEmpty)
    }

    @Test
    fun `saving field visibility updates the resolved set and emits Saved`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        )
        coEvery {
            contactFieldVisibilityRepository.put(5, any())
        } returns Result.success(
            ContactFieldVisibility(
                overrides = mapOf("emails" to "hide"),
                resolved = ResolvedFieldVisibility(
                    fields = mapOf("emails" to false, "phones" to true),
                    hideEmpty = true
                )
            )
        )

        val vm = viewModel(5)
        advanceUntilIdle()
        vm.saveFieldVisibility(
            ContactFieldVisibilityInput(
                overrides = mapOf("emails" to "hide"),
                hideEmpty = "hide"
            )
        )
        advanceUntilIdle()

        assertEquals(ContactDetailEvent.FieldVisibilitySaved, vm.events.value)
        assertFalse(ContactFieldKey.EMAILS in vm.uiState.value.resolvedEnabledFields)
        assertTrue(vm.uiState.value.resolvedHideEmpty)
        assertFalse(vm.uiState.value.fieldVisibilitySaving)
    }

    @Test
    fun `resetting field visibility restores the account defaults`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        )
        coEvery { contactFieldVisibilityRepository.reset(5) } returns Result.success(
            ContactFieldVisibility(
                resolved = ResolvedFieldVisibility(
                    fields = mapOf("emails" to true, "phones" to false),
                    hideEmpty = false
                )
            )
        )

        val vm = viewModel(5)
        advanceUntilIdle()
        vm.resetFieldVisibility()
        advanceUntilIdle()

        assertEquals(ContactDetailEvent.FieldVisibilitySaved, vm.events.value)
        assertTrue(ContactFieldKey.EMAILS in vm.uiState.value.resolvedEnabledFields)
        assertFalse(vm.uiState.value.resolvedHideEmpty)
    }

    @Test
    fun `a failed field visibility save surfaces the error and keeps the dialog state`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        )
        coEvery {
            contactFieldVisibilityRepository.put(5, any())
        } returns Result.failure(ApiError.Client(400, "bad overrides"))

        val vm = viewModel(5)
        advanceUntilIdle()
        vm.saveFieldVisibility(ContactFieldVisibilityInput())
        advanceUntilIdle()

        assertEquals("bad overrides", vm.uiState.value.fieldVisibilityError?.message)
        assertFalse(vm.uiState.value.fieldVisibilitySaving)
        assertNull(vm.events.value)
    }

    // --- Issue #3875: link field types for the online-service rows ----------

    // Deliberately not in id or name order: the state must keep the repository's order.
    private val twitterType = LinkFieldType(
        id = "t-2",
        name = "X/Twitter",
        protocol = "https://x.com/{value}",
        category = "social",
        icon = "mdiTwitter",
        position = 1
    )
    private val instagramType = LinkFieldType(
        id = "t-1",
        name = "Instagram",
        protocol = "https://instagram.com/{value}",
        category = "social",
        icon = "mdiInstagram",
        position = 2
    )

    private fun stubDanaWhite() {
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(name = Name(full = "Dana White")))
        )
    }

    @Test
    fun `TC1 the refreshed link field types reach the state in repository order`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDanaWhite()
            linkFieldTypeRepository.refresh = {
                Result.success(listOf(twitterType, instagramType))
            }

            val vm = viewModel(5)
            assertEquals(emptyList<LinkFieldType>(), vm.uiState.value.linkFieldTypes)
            advanceUntilIdle()

            assertEquals(listOf(twitterType, instagramType), vm.uiState.value.linkFieldTypes)
            assertEquals("Dana White", vm.uiState.value.contact?.card?.name?.full)
            assertEquals(1, linkFieldTypeRepository.listCalls)
        }

    @Test
    fun `cached link field types are in the state while the refresh is still running`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDanaWhite()
            val response = CompletableDeferred<Result<List<LinkFieldType>>>()
            linkFieldTypeRepository.cache.value = listOf(twitterType)
            linkFieldTypeRepository.refresh = { response.await() }

            val vm = viewModel(5)
            advanceUntilIdle()
            assertEquals(1, linkFieldTypeRepository.listCalls)
            assertEquals(listOf(twitterType), vm.uiState.value.linkFieldTypes)

            response.complete(Result.success(listOf(twitterType, instagramType)))
            advanceUntilIdle()
            assertEquals(listOf(twitterType, instagramType), vm.uiState.value.linkFieldTypes)
        }

    @Test
    fun `a failed link field type refresh keeps the cached types and shows no error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDanaWhite()
            linkFieldTypeRepository.cache.value = listOf(twitterType, instagramType)
            linkFieldTypeRepository.refresh = {
                Result.failure(ApiError.Network(java.io.IOException("offline")))
            }

            val vm = viewModel(5)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(1, linkFieldTypeRepository.listCalls)
            assertEquals(listOf(twitterType, instagramType), state.linkFieldTypes)
            assertEquals("Dana White", state.contact?.card?.name?.full)
            assertNull(state.error)
            assertNull(state.errorRes)
        }

    @Test
    fun `TC9 offline with an empty cache leaves the link field types empty without an error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDanaWhite()
            linkFieldTypeRepository.refresh = {
                Result.failure(ApiError.Network(java.io.IOException("offline")))
            }

            val vm = viewModel(5)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(1, linkFieldTypeRepository.listCalls)
            assertEquals(emptyList<LinkFieldType>(), state.linkFieldTypes)
            assertEquals("Dana White", state.contact?.card?.name?.full)
            assertNull(state.error)
            assertNull(state.errorRes)
        }

    @Test
    fun `a later registry change reaches a contact page that is already open`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubDanaWhite()
            linkFieldTypeRepository.refresh = { Result.success(listOf(twitterType)) }
            val vm = viewModel(5)
            advanceUntilIdle()
            assertEquals(listOf(twitterType), vm.uiState.value.linkFieldTypes)

            linkFieldTypeRepository.cache.value = listOf(instagramType, twitterType)
            advanceUntilIdle()

            assertEquals(listOf(instagramType, twitterType), vm.uiState.value.linkFieldTypes)
        }

    // #4323: the contact's queued notes and activities, and one reload when one is sent.
    @Test
    fun `lists the contact's unsent items and reloads once when one leaves`() =
        runTest(mainDispatcherRule.testDispatcher) {
            fun queued(id: String, contactId: Int) = UnsentItem(
                localId = id,
                kind = UnsentKind.NOTE,
                contacts = listOf(UnsentContact(contactId, null)),
                note = NoteInput(content = id),
                activity = null,
                entryDate = null,
                createdAt = Instant.EPOCH,
                state = UnsentState.PENDING,
                neverSent = true,
                serverKeepsFailing = false,
                failure = null,
                canRetryFailure = false
            )
            stubDanaWhite()
            unsentItems.value = listOf(queued("mine", 5), queued("theirs", 6))
            val vm = viewModel(5)
            advanceUntilIdle()
            assertEquals(listOf("mine"), vm.uiState.value.unsent.map { it.localId })
            coVerify(exactly = 1) { contactRepository.getContact(5) }

            unsentItems.value = listOf(queued("mine", 5))
            advanceUntilIdle()
            coVerify(exactly = 1) { contactRepository.getContact(5) }

            unsentItems.value = emptyList()
            advanceUntilIdle()
            coVerify(exactly = 2) { contactRepository.getContact(5) }
            assertTrue(vm.uiState.value.unsent.isEmpty())
        }
}

/**
 * Issue #3875: mirrors `LinkFieldTypeRepositoryImpl`. A successful [list] replaces the
 * cache that [observe] emits; a failed one answers from a non-empty cache.
 */
private class FakeLinkFieldTypeRepository : LinkFieldTypeRepository {
    val cache = MutableStateFlow<List<LinkFieldType>>(emptyList())
    var refresh: suspend () -> Result<List<LinkFieldType>> = { Result.success(emptyList()) }
    var listCalls = 0
        private set

    override suspend fun list(): Result<List<LinkFieldType>> {
        listCalls++
        val result = refresh()
        result.getOrNull()?.let { cache.value = it }
        val cached = cache.value
        return if (result.isFailure && cached.isNotEmpty()) Result.success(cached) else result
    }

    override fun observe(): Flow<List<LinkFieldType>> = cache

    override suspend fun create(input: LinkFieldTypeInput): Result<LinkFieldType> =
        error("the contact page never creates link field types")

    override suspend fun update(id: String, input: LinkFieldTypeInput): Result<LinkFieldType> =
        error("the contact page never updates link field types")

    override suspend fun delete(id: String): Result<Unit> =
        error("the contact page never deletes link field types")

    override suspend fun reorder(ids: List<String>): Result<List<LinkFieldType>> =
        error("the contact page never reorders link field types")
}

