package com.mycorrhizal.crm.data.di

import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.room.Room
import com.mycorrhizal.crm.data.auth.AndroidLocalAuthCapabilities
import com.mycorrhizal.crm.data.compat.DefaultServerCapabilitiesStore
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheSyncStateDao
import com.mycorrhizal.crm.data.local.CachedActivityDao
import com.mycorrhizal.crm.data.local.CachedCadencePolicyDao
import com.mycorrhizal.crm.data.local.CachedCircleDao
import com.mycorrhizal.crm.data.local.CachedCircleMemberDao
import com.mycorrhizal.crm.data.local.CachedContactDao
import com.mycorrhizal.crm.data.local.CachedContactTagDao
import com.mycorrhizal.crm.data.local.CachedConversationAgendaDao
import com.mycorrhizal.crm.data.local.CachedGiftDao
import com.mycorrhizal.crm.data.local.CachedHouseholdDao
import com.mycorrhizal.crm.data.local.CachedHouseholdMemberDao
import com.mycorrhizal.crm.data.local.CachedLifeEventDao
import com.mycorrhizal.crm.data.local.CachedLinkFieldTypeDao
import com.mycorrhizal.crm.data.local.CachedNoteDao
import com.mycorrhizal.crm.data.local.CachedOccasionEventDao
import com.mycorrhizal.crm.data.local.CachedPreferenceDao
import com.mycorrhizal.crm.data.local.CachedRelationshipEdgeDao
import com.mycorrhizal.crm.data.local.CachedReminderDao
import com.mycorrhizal.crm.data.local.CachedTagDao
import com.mycorrhizal.crm.data.local.CustomLinkActionDao
import com.mycorrhizal.crm.data.local.LocalDataCleaner
import com.mycorrhizal.crm.data.local.PendingInteractionDao
import com.mycorrhizal.crm.data.local.RoomCacheEncryption
import com.mycorrhizal.crm.data.local.RoomPassphraseStore
import com.mycorrhizal.crm.data.queue.DataStoreQueueRemovedNoticeStore
import com.mycorrhizal.crm.data.queue.QueueRemovalRecorder
import com.mycorrhizal.crm.data.queue.QueueRemovedNoticeStore
import com.mycorrhizal.crm.data.repository.ActivityRepositoryImpl
import com.mycorrhizal.crm.data.repository.ApiTokenRepositoryImpl
import com.mycorrhizal.crm.data.repository.AppSettingsRepositoryImpl
import com.mycorrhizal.crm.data.repository.AttachmentRepositoryImpl
import com.mycorrhizal.crm.data.repository.AuditRepositoryImpl
import com.mycorrhizal.crm.data.repository.AuthRepositoryImpl
import com.mycorrhizal.crm.data.repository.BirthdayFilterRepositoryImpl
import com.mycorrhizal.crm.data.repository.BulkOperationRepositoryImpl
import com.mycorrhizal.crm.data.repository.CadencePolicyRepositoryImpl
import com.mycorrhizal.crm.data.repository.CalendarSubscriptionRepositoryImpl
import com.mycorrhizal.crm.data.repository.CardDavSyncScopeRepositoryImpl
import com.mycorrhizal.crm.data.repository.CircleRepositoryImpl
import com.mycorrhizal.crm.data.repository.ContactFieldVisibilityRepositoryImpl
import com.mycorrhizal.crm.data.repository.ContactImageRepositoryImpl
import com.mycorrhizal.crm.data.repository.ContactRepositoryImpl
import com.mycorrhizal.crm.data.repository.ContactScoreRepositoryImpl
import com.mycorrhizal.crm.data.repository.ContactShareRepositoryImpl
import com.mycorrhizal.crm.data.repository.ContactSubscriptionRepositoryImpl
import com.mycorrhizal.crm.data.repository.ContactTimelineRepositoryImpl
import com.mycorrhizal.crm.data.repository.ConversationAgendaRepositoryImpl
import com.mycorrhizal.crm.data.repository.CustomLinkActionRepositoryImpl
import com.mycorrhizal.crm.data.repository.DuplicateRepositoryImpl
import com.mycorrhizal.crm.data.repository.EntityRepositoryImpl
import com.mycorrhizal.crm.data.repository.ExportRepositoryImpl
import com.mycorrhizal.crm.data.repository.ExternalActivityRepositoryImpl
import com.mycorrhizal.crm.data.repository.ExternalIdentityRepositoryImpl
import com.mycorrhizal.crm.data.repository.FeedRepositoryImpl
import com.mycorrhizal.crm.data.repository.FieldDefinitionRepositoryImpl
import com.mycorrhizal.crm.data.repository.GeoPulseRepositoryImpl
import com.mycorrhizal.crm.data.repository.GiftRepositoryImpl
import com.mycorrhizal.crm.data.repository.GraphRepositoryImpl
import com.mycorrhizal.crm.data.repository.HouseholdRepositoryImpl
import com.mycorrhizal.crm.data.repository.ImmichRepositoryImpl
import com.mycorrhizal.crm.data.repository.LifeEventRepositoryImpl
import com.mycorrhizal.crm.data.repository.LinkFieldTypeRepositoryImpl
import com.mycorrhizal.crm.data.repository.LocalAuthSettingsRepositoryImpl
import com.mycorrhizal.crm.data.repository.MapRepositoryImpl
import com.mycorrhizal.crm.data.repository.McpCallRepositoryImpl
import com.mycorrhizal.crm.data.repository.MergeRepositoryImpl
import com.mycorrhizal.crm.data.repository.NextcloudRepositoryImpl
import com.mycorrhizal.crm.data.repository.NoteRepositoryImpl
import com.mycorrhizal.crm.data.repository.NotificationSettingsRepositoryImpl
import com.mycorrhizal.crm.data.repository.OccasionEventRepositoryImpl
import com.mycorrhizal.crm.data.repository.OccasionObligationRepositoryImpl
import com.mycorrhizal.crm.data.repository.OfflineCacheDiagnosticsRepositoryImpl
import com.mycorrhizal.crm.data.repository.PaperlessRepositoryImpl
import com.mycorrhizal.crm.data.repository.PasskeyRepositoryImpl
import com.mycorrhizal.crm.data.repository.PendingInteractionRepositoryImpl
import com.mycorrhizal.crm.data.repository.PreferenceRepositoryImpl
import com.mycorrhizal.crm.data.repository.RelationshipEdgeRepositoryImpl
import com.mycorrhizal.crm.data.repository.ReminderRepositoryImpl
import com.mycorrhizal.crm.data.repository.SeafileRepositoryImpl
import com.mycorrhizal.crm.data.repository.ServerCompatibilityRepositoryImpl
import com.mycorrhizal.crm.data.repository.SessionsRepositoryImpl
import com.mycorrhizal.crm.data.repository.ShareGrantRepositoryImpl
import com.mycorrhizal.crm.data.repository.SystemEventRepositoryImpl
import com.mycorrhizal.crm.data.repository.SystemStatusRepositoryImpl
import com.mycorrhizal.crm.data.repository.TagRepositoryImpl
import com.mycorrhizal.crm.data.repository.TrackingSettingsRepositoryImpl
import com.mycorrhizal.crm.data.repository.TrashRepositoryImpl
import com.mycorrhizal.crm.data.repository.UserManagementRepositoryImpl
import com.mycorrhizal.crm.data.repository.WebhookRepositoryImpl
import com.mycorrhizal.crm.data.session.AppLockController
import com.mycorrhizal.crm.data.session.DefaultAppLockController
import com.mycorrhizal.crm.data.session.DefaultSessionManager
import com.mycorrhizal.crm.data.session.LazySessionTeardown
import com.mycorrhizal.crm.data.session.QueueOwnerCleanup
import com.mycorrhizal.crm.data.session.SessionDataCleaner
import com.mycorrhizal.crm.data.session.SessionExpiryWiring
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.data.session.SessionPrefsStorage
import com.mycorrhizal.crm.data.session.SessionTeardown
import com.mycorrhizal.crm.data.session.TokenStorage
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesStore
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.ApiTokenRepository
import com.mycorrhizal.crm.domain.repository.AppSettingsRepository
import com.mycorrhizal.crm.domain.repository.AttachmentRepository
import com.mycorrhizal.crm.domain.repository.AuditRepository
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.BirthdayFilterRepository
import com.mycorrhizal.crm.domain.repository.BulkOperationRepository
import com.mycorrhizal.crm.domain.repository.CadencePolicyRepository
import com.mycorrhizal.crm.domain.repository.CalendarSubscriptionRepository
import com.mycorrhizal.crm.domain.repository.CardDavSyncScopeRepository
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.domain.repository.ContactFieldVisibilityRepository
import com.mycorrhizal.crm.domain.repository.ContactImageRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ContactScoreRepository
import com.mycorrhizal.crm.domain.repository.ContactShareRepository
import com.mycorrhizal.crm.domain.repository.ContactSubscriptionRepository
import com.mycorrhizal.crm.domain.repository.ContactTimelineRepository
import com.mycorrhizal.crm.domain.repository.ConversationAgendaRepository
import com.mycorrhizal.crm.domain.repository.CustomLinkActionRepository
import com.mycorrhizal.crm.domain.repository.DuplicateRepository
import com.mycorrhizal.crm.domain.repository.EntityRepository
import com.mycorrhizal.crm.domain.repository.ExportRepository
import com.mycorrhizal.crm.domain.repository.ExternalActivityRepository
import com.mycorrhizal.crm.domain.repository.ExternalIdentityRepository
import com.mycorrhizal.crm.domain.repository.FeedRepository
import com.mycorrhizal.crm.domain.repository.FieldDefinitionRepository
import com.mycorrhizal.crm.domain.repository.GeoPulseRepository
import com.mycorrhizal.crm.domain.repository.GiftRepository
import com.mycorrhizal.crm.domain.repository.GraphRepository
import com.mycorrhizal.crm.domain.repository.HouseholdRepository
import com.mycorrhizal.crm.domain.repository.ImmichRepository
import com.mycorrhizal.crm.domain.repository.LifeEventRepository
import com.mycorrhizal.crm.domain.repository.LinkFieldTypeRepository
import com.mycorrhizal.crm.domain.repository.LocalAuthCapabilities
import com.mycorrhizal.crm.domain.repository.LocalAuthSettingsRepository
import com.mycorrhizal.crm.domain.repository.MapRepository
import com.mycorrhizal.crm.domain.repository.McpCallRepository
import com.mycorrhizal.crm.domain.repository.MergeRepository
import com.mycorrhizal.crm.domain.repository.NextcloudRepository
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.domain.repository.NotificationSettingsRepository
import com.mycorrhizal.crm.domain.repository.OccasionEventRepository
import com.mycorrhizal.crm.domain.repository.OccasionObligationRepository
import com.mycorrhizal.crm.domain.repository.OfflineCacheDiagnosticsRepository
import com.mycorrhizal.crm.domain.repository.OutboxOwnership
import com.mycorrhizal.crm.domain.repository.PaperlessRepository
import com.mycorrhizal.crm.domain.repository.PasskeyRepository
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import com.mycorrhizal.crm.domain.repository.PreferenceRepository
import com.mycorrhizal.crm.domain.repository.RelationshipEdgeRepository
import com.mycorrhizal.crm.domain.repository.ReminderRepository
import com.mycorrhizal.crm.domain.repository.SeafileRepository
import com.mycorrhizal.crm.domain.repository.ServerCompatibilityRepository
import com.mycorrhizal.crm.domain.repository.SessionsRepository
import com.mycorrhizal.crm.domain.repository.ShareGrantRepository
import com.mycorrhizal.crm.domain.repository.SystemEventRepository
import com.mycorrhizal.crm.domain.repository.SystemStatusRepository
import com.mycorrhizal.crm.domain.repository.TagRepository
import com.mycorrhizal.crm.domain.repository.TrackingSettingsRepository
import com.mycorrhizal.crm.domain.repository.TrashRepository
import com.mycorrhizal.crm.domain.repository.UserManagementRepository
import com.mycorrhizal.crm.domain.repository.WebhookRepository
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ArchivedProfileProvider
import com.mycorrhizal.crm.network.BaseUrlProvider
import com.mycorrhizal.crm.network.NetworkFactory
import com.mycorrhizal.crm.network.SessionExpiryNotifier
import com.mycorrhizal.crm.network.TokenProvider
import com.squareup.moshi.Moshi
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Clock
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

private val android.content.Context.queueRemovedNotices by preferencesDataStore(
    name = "queue_removed_notices"
)

/**
 * Core dependency graph. Binding at the lowest scope that covers each
 * dependency's lifecycle, per ticket §1.4:
 *  - @Singleton: OkHttp/ApiClient, Room database, session manager
 *  - Repositories are @Singleton here too — they hold no mutable UI state
 *    and are stateless wrappers over Api + Dao (a later phase may narrow to
 *    @ViewModelScoped; the ticket's recommendation is noted there).
 */
@Module
@InstallIn(SingletonComponent::class)
object DataModule {

    /** Issue #385: the Room mirror file name (must match AppDatabase's builder). */
    const val DB_NAME = "mycorrhizal-cache.db"

    @Provides
    @Singleton
    fun provideMoshi(): Moshi = NetworkFactory.moshi()

    /**
     * The device wall clock. Date-dependent UI ("today", recurrence prefill,
     * overdue grouping) injects this instead of calling [java.time.LocalDate.now]
     * so tests can pin a fixed day and a run at 23:59/DST cannot flake.
     */
    @Provides
    @Singleton
    fun provideClock(): Clock = Clock.systemDefaultZone()

    @Provides
    @Singleton
    fun provideApiClient(okHttpClient: okhttp3.OkHttpClient, moshi: Moshi): ApiClient =
        ApiClient(okHttpClient, moshi)

    // Room's Builder.addMigrations is vararg-only (the List-taking overload lives on the
    // unrelated MigrationContainer.Builder, not this one), so spreading REGISTERED_MIGRATIONS
    // is unavoidable here — a one-time call on the DB-open path, not a hot loop.
    @Provides
    @Singleton
    @Suppress("SpreadOperator")
    fun provideDatabase(
        @ApplicationContext context: android.content.Context,
        passphraseStore: RoomPassphraseStore
    ): AppDatabase {
        // Issue #385: the Room mirror (offline PII) is SQLCipher-encrypted. On
        // first launch of an encrypted build this also re-encrypts a
        // pre-existing plaintext DB in place (header-checked; see
        // RoomCacheEncryption) before Room opens it.
        val dbFile = context.getDatabasePath(DB_NAME)
        val passphrase = passphraseStore.getOrCreate()
        RoomCacheEncryption.ensureEncrypted(dbFile, passphrase)
        fun buildDatabase(): AppDatabase =
            Room.databaseBuilder( // # pragma: no cover — provideDatabase needs a real Android Keystore (RoomPassphraseStore); see RoomEncryptionGuardTest
                context,
                AppDatabase::class.java,
                DB_NAME
            )
                .openHelperFactory(SupportOpenHelperFactory(passphrase.toByteArray()))
                // T76/#480: REGISTERED_MIGRATIONS (Migrations.kt) is the single source of truth
                // for which version bumps have a hand-written migration — so pending_interactions
                // (a real not-yet-synced outbox) survives those bumps; the destructive fallback
                // remains for any other/unexpected version gap, per this cache's general
                // rebuild-from-server policy (see AppDatabase's doc comment).
                // MigrationVersionCoverageTest guards against a future gap being left unregistered
                // by accident.
                .addMigrations(*com.mycorrhizal.crm.data.local.REGISTERED_MIGRATIONS.toTypedArray()) // # pragma: no cover — provideDatabase needs a real Android Keystore (RoomPassphraseStore); see RoomEncryptionGuardTest
                // dropAllTables = true keeps the historical no-argument behaviour: an
                // unexpected version gap wipes the whole local cache, not just the tables
                // Room knows about (see DestructiveFallbackTest). The outbox is only ever
                // at risk for gaps MigrationVersionCoverageTest requires a migration for.
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
        // Issue #998: if dbFile is left encrypted with some other, now-lost
        // passphrase (e.g. a pre-fix build hit the RoomPassphraseStore
        // async-persist race), it will fail to open under `passphrase` no
        // matter how correctly that value was just persisted — recover by
        // wiping and rebuilding a fresh cache rather than boot-looping.
        return com.mycorrhizal.crm.data.local.RoomDatabaseRecovery.openOrRebuild(
            dbFile,
            ::buildDatabase
        ) // # pragma: no cover — provideDatabase needs a real Android Keystore (RoomPassphraseStore); see RoomEncryptionGuardTest
    }

    @Provides
    @Singleton
    fun provideRoomPassphraseStore(
        @ApplicationContext context: android.content.Context
    ): RoomPassphraseStore = RoomPassphraseStore(context)

    @Provides
    @Singleton
    fun provideSessionDataCleaner(
        @ApplicationContext context: android.content.Context,
        database: AppDatabase,
        queue: com.mycorrhizal.crm.data.queue.QueueDatabaseHolder,
        guard: com.mycorrhizal.crm.data.local.CacheSessionGuard
    ): SessionDataCleaner = LocalDataCleaner(context, database, queue, guard)

    @Provides
    fun provideCachedContactDao(db: AppDatabase): CachedContactDao = db.cachedContactDao()

    @Provides
    fun provideCachedActivityDao(db: AppDatabase): CachedActivityDao = db.cachedActivityDao()

    @Provides
    fun provideCachedNoteDao(db: AppDatabase): CachedNoteDao = db.cachedNoteDao()

    @Provides
    fun provideCachedReminderDao(db: AppDatabase): CachedReminderDao = db.cachedReminderDao()

    @Provides
    fun provideCachedCircleDao(db: AppDatabase): CachedCircleDao = db.cachedCircleDao()

    @Provides
    fun provideCachedCircleMemberDao(db: AppDatabase): CachedCircleMemberDao =
        db.cachedCircleMemberDao()

    @Provides
    fun provideCachedTagDao(db: AppDatabase): CachedTagDao = db.cachedTagDao()

    @Provides
    fun provideCachedContactTagDao(db: AppDatabase): CachedContactTagDao = db.cachedContactTagDao()

    @Provides
    fun provideCachedHouseholdDao(db: AppDatabase): CachedHouseholdDao = db.cachedHouseholdDao()

    @Provides
    fun provideCachedHouseholdMemberDao(db: AppDatabase): CachedHouseholdMemberDao =
        db.cachedHouseholdMemberDao()

    @Provides
    fun provideCachedRelationshipEdgeDao(db: AppDatabase): CachedRelationshipEdgeDao =
        db.cachedRelationshipEdgeDao()

    @Provides
    fun provideCachedLifeEventDao(db: AppDatabase): CachedLifeEventDao = db.cachedLifeEventDao()

    @Provides
    fun provideCachedGiftDao(db: AppDatabase): CachedGiftDao = db.cachedGiftDao()

    @Provides
    fun provideCachedPreferenceDao(db: AppDatabase): CachedPreferenceDao = db.cachedPreferenceDao()

    @Provides
    fun provideCachedConversationAgendaDao(db: AppDatabase): CachedConversationAgendaDao =
        db.cachedConversationAgendaDao()

    @Provides
    fun provideCachedCadencePolicyDao(db: AppDatabase): CachedCadencePolicyDao =
        db.cachedCadencePolicyDao()

    @Provides
    fun provideCachedLinkFieldTypeDao(db: AppDatabase): CachedLinkFieldTypeDao =
        db.cachedLinkFieldTypeDao()

    @Provides
    fun provideCachedOccasionEventDao(db: AppDatabase): CachedOccasionEventDao =
        db.cachedOccasionEventDao()

    @Provides
    fun provideCacheSyncStateDao(db: AppDatabase): CacheSyncStateDao = db.cacheSyncStateDao()

    @Provides
    fun providePendingInteractionDao(db: AppDatabase): PendingInteractionDao =
        db.pendingInteractionDao()

    @Provides
    fun provideCustomLinkActionDao(db: AppDatabase): CustomLinkActionDao = db.customLinkActionDao()

    @Provides
    @Singleton
    fun provideSessionExpiryNotifier(): SessionExpiryNotifier = SessionExpiryNotifier()

    @Provides
    @Singleton
    fun provideForbiddenNotifier(): com.mycorrhizal.crm.network.ForbiddenNotifier =
        com.mycorrhizal.crm.network.ForbiddenNotifier()

    /**
     * Issue #1826: re-reads `/users/me` after an authenticated 403 so a demoted
     * admin's UI updates without a restart. A `Provider` for the repository
     * breaks the cycle (its HTTP client depends on the session manager), and
     * the instance is created, and so started, when the main tree first
     * injects it (`PermissionChangeViewModel`).
     */
    @Provides
    @Singleton
    fun provideRoleRefresher(
        forbiddenNotifier: com.mycorrhizal.crm.network.ForbiddenNotifier,
        sessionManager: SessionManager,
        authRepository: javax.inject.Provider<AuthRepository>
    ): com.mycorrhizal.crm.data.session.RoleRefresher {
        val refresher = com.mycorrhizal.crm.data.session.RoleRefresher(
            forbiddenNotifier,
            sessionManager,
            fetchIsAdmin = { authRepository.get().fetchCurrentUser().getOrNull()?.isAdmin }
        )
        refresher.start(CoroutineScope(SupervisorJob() + Dispatchers.IO))
        return refresher
    }

    @Provides
    @Singleton
    fun provideQueueRemovedNoticeStore(
        @ApplicationContext context: android.content.Context
    ): QueueRemovedNoticeStore = DataStoreQueueRemovedNoticeStore(context.queueRemovedNotices)

    @Provides
    @Singleton
    fun provideQueueOwnerCleanup(
        queue: com.mycorrhizal.crm.data.queue.QueueDatabaseHolder,
        notices: QueueRemovedNoticeStore,
        clock: Clock
    ): QueueOwnerCleanup = QueueRemovalRecorder(queue, notices, clock)

    @Provides
    @Singleton
    fun provideSessionManager(
        tokenStorage: TokenStorage,
        prefsStorage: SessionPrefsStorage,
        localDataCleaner: SessionDataCleaner,
        sessionExpiryNotifier: SessionExpiryNotifier,
        // Issue #722: a `Provider` (not the manager itself) breaks the
        // cycle — DeviceGrantManager needs the session manager, which is the
        // very singleton this provider is building. The manager is only
        // resolved when a 401 actually arrives, by which point it exists.
        deviceGrantManager: javax.inject.Provider<com.mycorrhizal.crm.data.auth.DeviceGrantManager>,
        // Issue #957: FCM deregistration lives in feature:tracking, which
        // core:data cannot depend on, so the real SessionTeardown is
        // composed and Hilt-bound one layer up (the app module) — this
        // provider only knows the interface. A `Provider` for the same
        // reason as deviceGrantManager above: the real implementation
        // (AppSessionTeardown) needs ApiClient, ApiClient needs the shared
        // OkHttpClient, and that client's TokenProvider is bound to
        // SessionManager — the very singleton this provider is building.
        // Confirmed the hard way: eagerly injecting SessionTeardown here
        // compiled fine through kspDebugKotlin but failed Dagger's full
        // graph validation at hiltJavaCompileDebug with a DependencyCycle.
        sessionTeardown: javax.inject.Provider<SessionTeardown>,
        // ADR 0028 Decision 1: the profile list / active ID and the outbox
        // drain. The repository has no dependency on SessionManager, so no
        // Provider indirection is needed here.
        pendingInteractionRepository:
        com.mycorrhizal.crm.domain.repository.PendingInteractionRepository,
        outboxOwnership: OutboxOwnership,
        // A `Provider` breaks the cycle: the real drainer goes through
        // ApiClient → OkHttpClient → BaseUrlProvider, which is bound to the
        // SessionManager this provider is building. It is only resolved when a
        // switch actually tries to drain, by which point the manager exists.
        outboxDrainer: javax.inject.Provider<com.mycorrhizal.crm.data.session.OutboxDrainer>,
        profileSecretStorage: com.mycorrhizal.crm.data.session.ProfileSecretStorage,
        transitionGate: com.mycorrhizal.crm.data.session.SessionTransitionGate,
        outboxHold: com.mycorrhizal.crm.data.session.OutboxHold,
        queueCleanup: QueueOwnerCleanup,
        appDatabase: AppDatabase,
        queueDatabase: com.mycorrhizal.crm.data.queue.QueueDatabaseHolder,
        queueHolds: com.mycorrhizal.crm.data.queue.QueueHolds,
        clock: Clock,
        // ADR 0052: a Provider for the same cycle as the outbox drainer.
        queueSender: javax.inject.Provider<com.mycorrhizal.crm.data.queue.PendingWriteSender>,
        // Issue #1312: a Provider for the same cycle-avoidance reason as above.
        localServerHost: javax.inject.Provider<com.mycorrhizal.crm.data.local.LocalServerHost>
    ): DefaultSessionManager {
        val manager = DefaultSessionManager(
            tokenStorage,
            prefsStorage,
            localDataCleaner,
            sessionTeardown = LazySessionTeardown { sessionTeardown.get() },
            pendingInteractions = pendingInteractionRepository,
            outboxOwnership = outboxOwnership,
            outboxDrainer = com.mycorrhizal.crm.data.session.OutboxDrainer {
                outboxDrainer.get().drain()
            },
            profileSecretStorage = profileSecretStorage,
            transitionGate = transitionGate,
            outboxHold = outboxHold,
            queueCleanup = queueCleanup,
            dataAtRiskSource = com.mycorrhizal.crm.data.session.DatabaseDataAtRiskSource(
                appDatabase,
                queueDatabase,
                queueHolds,
                clock
            ),
            queueDrainer = com.mycorrhizal.crm.data.session.QueueDrainer {
                queueSender.get().drain(it)
            }
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        // Issue #678: a 401 on any API call must clear the session so the app
        // lands on the auth flow rather than a stuck or half-rendered screen.
        // The wiring is a plain class so the behavior is unit-tested.
        //
        // Issue #722: when this install holds a device grant, the 401 first
        // tries one grant exchange so an expired-but-valid session resumes
        // seamlessly; only a failed/absent refresh clears to the login screen.
        SessionExpiryWiring(
            sessionExpiryNotifier,
            manager,
            refresher = { generation ->
                deviceGrantManager.get().refreshSessionFromStoredGrant(generation)
            },
            // Issue #1312: a Local profile re-mints (restart the embedded server,
            // adopt its fresh token) instead of clearing to a login it doesn't have.
            // Issue #2051: the epoch captured when the 401 arrived rejects a
            // re-mint that resolves after the user logged out.
            localRemint = { generation, rejectedBearer ->
                com.mycorrhizal.crm.data.local.LocalSessionReminter(localServerHost.get(), manager)
                    .remint(rejectedBearer, generation)
            }
        ).start(scope)
        // Hydrate the stored JWT/server URL into memory asynchronously so a
        // returning user is already logged in on launch (H3 review fix).
        scope.launch { manager.init() }
        return manager
    }

    @Provides
    @Singleton
    fun provideDeviceGrantTokenStorage(
        @ApplicationContext context: android.content.Context
    ): com.mycorrhizal.crm.data.session.DeviceGrantTokenStorage =
        com.mycorrhizal.crm.data.session.EncryptedDeviceGrantTokenStorage(context)

    // Issue #722: the app-lock gate controller + its process-lifecycle wiring.
    // ProcessLifecycleOwner (not the Activity's lifecycle) is the source of
    // background/foreground events so launching one of the app's own
    // activities (e.g. the uCrop crop screen) never counts as backgrounding.
    @Provides
    @Singleton
    fun provideAppLockController(
        localAuthSettings: LocalAuthSettingsRepository,
        sessionManager: SessionManager
    ): DefaultAppLockController {
        val controller = DefaultAppLockController(localAuthSettings, sessionManager)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controller.start(scope)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = controller.onAppForegrounded()
            override fun onStop(owner: LifecycleOwner) = controller.onAppBackgrounded()
        })
        return controller
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class DataBindsModule {
    @Binds
    @Singleton
    abstract fun bindSessionManager(impl: DefaultSessionManager): SessionManager

    @Binds
    @Singleton
    abstract fun bindTokenProvider(impl: SessionManager): TokenProvider

    @Binds
    @Singleton
    abstract fun bindBaseUrlProvider(impl: SessionManager): BaseUrlProvider

    @Binds
    abstract fun bindArchivedProfileProvider(impl: SessionManager): ArchivedProfileProvider

    @Binds
    @Singleton
    abstract fun bindServerCapabilitiesStore(
        impl: DefaultServerCapabilitiesStore
    ): ServerCapabilitiesStore

    @Binds
    @Singleton
    abstract fun bindAuthRepository(impl: AuthRepositoryImpl): AuthRepository

    @Binds
    @Singleton
    abstract fun bindPasskeyRepository(impl: PasskeyRepositoryImpl): PasskeyRepository

    @Binds
    @Singleton
    abstract fun bindTrashRepository(impl: TrashRepositoryImpl): TrashRepository

    @Binds
    @Singleton
    abstract fun bindAuditRepository(impl: AuditRepositoryImpl): AuditRepository

    @Binds
    @Singleton
    abstract fun bindSystemEventRepository(impl: SystemEventRepositoryImpl): SystemEventRepository

    @Binds
    @Singleton
    abstract fun bindSystemStatusRepository(
        impl: SystemStatusRepositoryImpl
    ): SystemStatusRepository

    @Binds
    @Singleton
    abstract fun bindContactRepository(impl: ContactRepositoryImpl): ContactRepository

    // ADR 0052: the queue of unsent notes and activities.
    @Binds
    @Singleton
    abstract fun bindUnsentRepository(
        impl: com.mycorrhizal.crm.data.queue.UnsentRepositoryImpl
    ): com.mycorrhizal.crm.domain.repository.UnsentRepository

    @Binds
    @Singleton
    abstract fun bindHeldRepository(
        impl: com.mycorrhizal.crm.data.queue.HeldRepositoryImpl
    ): com.mycorrhizal.crm.domain.repository.HeldRepository

    @Binds
    @Singleton
    abstract fun bindRecoveryRepository(
        impl: com.mycorrhizal.crm.data.queue.RecoveryRepositoryImpl
    ): com.mycorrhizal.crm.domain.repository.RecoveryRepository

    @Binds
    abstract fun bindNetworkStatus(
        impl: com.mycorrhizal.crm.data.queue.AndroidNetworkStatus
    ): com.mycorrhizal.crm.data.queue.NetworkStatus

    @Binds
    @Singleton
    abstract fun bindActivityRepository(impl: ActivityRepositoryImpl): ActivityRepository

    @Binds
    @Singleton
    abstract fun bindNoteRepository(impl: NoteRepositoryImpl): NoteRepository

    @Binds
    @Singleton
    abstract fun bindReminderRepository(impl: ReminderRepositoryImpl): ReminderRepository

    @Binds
    @Singleton
    abstract fun bindCircleRepository(impl: CircleRepositoryImpl): CircleRepository

    @Binds
    @Singleton
    abstract fun bindCardDavSyncScopeRepository(
        impl: CardDavSyncScopeRepositoryImpl
    ): CardDavSyncScopeRepository

    @Binds
    @Singleton
    abstract fun bindBirthdayFilterRepository(
        impl: BirthdayFilterRepositoryImpl
    ): BirthdayFilterRepository

    @Binds
    @Singleton
    abstract fun bindTagRepository(impl: TagRepositoryImpl): TagRepository

    @Binds
    @Singleton
    abstract fun bindHouseholdRepository(impl: HouseholdRepositoryImpl): HouseholdRepository

    @Binds
    @Singleton
    abstract fun bindRelationshipEdgeRepository(
        impl: RelationshipEdgeRepositoryImpl
    ): RelationshipEdgeRepository

    @Binds
    @Singleton
    abstract fun bindLifeEventRepository(impl: LifeEventRepositoryImpl): LifeEventRepository

    @Binds
    @Singleton
    abstract fun bindGiftRepository(impl: GiftRepositoryImpl): GiftRepository

    @Binds
    @Singleton
    abstract fun bindGraphRepository(impl: GraphRepositoryImpl): GraphRepository

    @Binds
    @Singleton
    abstract fun bindMapRepository(impl: MapRepositoryImpl): MapRepository

    @Binds
    @Singleton
    abstract fun bindContactScoreRepository(
        impl: ContactScoreRepositoryImpl
    ): ContactScoreRepository

    @Binds
    @Singleton
    abstract fun bindPreferenceRepository(impl: PreferenceRepositoryImpl): PreferenceRepository

    @Binds
    @Singleton
    abstract fun bindFieldDefinitionRepository(
        impl: FieldDefinitionRepositoryImpl
    ): FieldDefinitionRepository

    @Binds
    @Singleton
    abstract fun bindConversationAgendaRepository(
        impl: ConversationAgendaRepositoryImpl
    ): ConversationAgendaRepository

    @Binds
    @Singleton
    abstract fun bindCadencePolicyRepository(
        impl: CadencePolicyRepositoryImpl
    ): CadencePolicyRepository

    @Binds
    @Singleton
    abstract fun bindLinkFieldTypeRepository(
        impl: LinkFieldTypeRepositoryImpl
    ): LinkFieldTypeRepository

    @Binds
    @Singleton
    abstract fun bindEntityRepository(impl: EntityRepositoryImpl): EntityRepository

    @Binds
    @Singleton
    abstract fun bindOfflineCacheDiagnosticsRepository(
        impl: OfflineCacheDiagnosticsRepositoryImpl
    ): OfflineCacheDiagnosticsRepository

    @Binds
    @Singleton
    abstract fun bindOccasionEventRepository(
        impl: OccasionEventRepositoryImpl
    ): OccasionEventRepository

    @Binds
    @Singleton
    abstract fun bindOccasionObligationRepository(
        impl: OccasionObligationRepositoryImpl
    ): OccasionObligationRepository

    @Binds
    @Singleton
    abstract fun bindMergeRepository(impl: MergeRepositoryImpl): MergeRepository

    @Binds
    @Singleton
    abstract fun bindBulkOperationRepository(
        impl: BulkOperationRepositoryImpl
    ): BulkOperationRepository

    @Binds
    @Singleton
    abstract fun bindDuplicateRepository(impl: DuplicateRepositoryImpl): DuplicateRepository

    @Binds
    @Singleton
    abstract fun bindAttachmentRepository(impl: AttachmentRepositoryImpl): AttachmentRepository

    @Binds
    @Singleton
    abstract fun bindContactFieldVisibilityRepository(
        impl: ContactFieldVisibilityRepositoryImpl
    ): ContactFieldVisibilityRepository

    @Binds
    @Singleton
    abstract fun bindContactImageRepository(
        impl: ContactImageRepositoryImpl
    ): ContactImageRepository

    @Binds
    @Singleton
    abstract fun bindExportRepository(impl: ExportRepositoryImpl): ExportRepository

    @Binds
    @Singleton
    abstract fun bindPendingInteractionRepository(
        impl: PendingInteractionRepositoryImpl
    ): PendingInteractionRepository

    @Binds
    @Singleton
    abstract fun bindOutboxOwnership(impl: PendingInteractionRepositoryImpl): OutboxOwnership

    @Binds
    @Singleton
    abstract fun bindCustomLinkActionRepository(
        impl: CustomLinkActionRepositoryImpl
    ): CustomLinkActionRepository

    @Binds
    @Singleton
    abstract fun bindExternalIdentityRepository(
        impl: ExternalIdentityRepositoryImpl
    ): ExternalIdentityRepository

    @Binds
    @Singleton
    abstract fun bindExternalActivityRepository(
        impl: ExternalActivityRepositoryImpl
    ): ExternalActivityRepository

    @Binds
    @Singleton
    abstract fun bindContactTimelineRepository(
        impl: ContactTimelineRepositoryImpl
    ): ContactTimelineRepository

    @Binds
    @Singleton
    abstract fun bindImmichRepository(impl: ImmichRepositoryImpl): ImmichRepository

    @Binds
    @Singleton
    abstract fun bindGeoPulseRepository(impl: GeoPulseRepositoryImpl): GeoPulseRepository

    @Binds
    @Singleton
    abstract fun bindPaperlessRepository(impl: PaperlessRepositoryImpl): PaperlessRepository

    @Binds
    @Singleton
    abstract fun bindSeafileRepository(impl: SeafileRepositoryImpl): SeafileRepository

    @Binds
    @Singleton
    abstract fun bindSessionsRepository(impl: SessionsRepositoryImpl): SessionsRepository

    @Binds
    @Singleton
    abstract fun bindNextcloudRepository(impl: NextcloudRepositoryImpl): NextcloudRepository

    @Binds
    @Singleton
    abstract fun bindServerCompatibilityRepository(
        impl: ServerCompatibilityRepositoryImpl
    ): ServerCompatibilityRepository

    @Binds
    @Singleton
    abstract fun bindTrackingSettingsRepository(
        impl: TrackingSettingsRepositoryImpl
    ): TrackingSettingsRepository

    @Binds
    @Singleton
    abstract fun bindContactShareRepository(
        impl: ContactShareRepositoryImpl
    ): ContactShareRepository

    @Binds
    @Singleton
    abstract fun bindShareGrantRepository(impl: ShareGrantRepositoryImpl): ShareGrantRepository

    @Binds
    @Singleton
    abstract fun bindWebhookRepository(impl: WebhookRepositoryImpl): WebhookRepository

    @Binds
    @Singleton
    abstract fun bindApiTokenRepository(impl: ApiTokenRepositoryImpl): ApiTokenRepository

    @Binds
    @Singleton
    abstract fun bindCalendarSubscriptionRepository(
        impl: CalendarSubscriptionRepositoryImpl
    ): CalendarSubscriptionRepository

    @Binds
    @Singleton
    abstract fun bindContactSubscriptionRepository(
        impl: ContactSubscriptionRepositoryImpl
    ): ContactSubscriptionRepository

    @Binds
    @Singleton
    abstract fun bindFeedRepository(impl: FeedRepositoryImpl): FeedRepository

    @Binds
    @Singleton
    abstract fun bindMcpCallRepository(impl: McpCallRepositoryImpl): McpCallRepository

    @Binds
    @Singleton
    abstract fun bindNotificationSettingsRepository(
        impl: NotificationSettingsRepositoryImpl
    ): NotificationSettingsRepository

    @Binds
    @Singleton
    abstract fun bindAppSettingsRepository(impl: AppSettingsRepositoryImpl): AppSettingsRepository

    @Binds
    @Singleton
    abstract fun bindUserManagementRepository(
        impl: UserManagementRepositoryImpl
    ): UserManagementRepository

    @Binds
    @Singleton
    abstract fun bindLocalAuthSettingsRepository(
        impl: LocalAuthSettingsRepositoryImpl
    ): LocalAuthSettingsRepository

    @Binds
    @Singleton
    abstract fun bindLocalAuthCapabilities(
        impl: AndroidLocalAuthCapabilities
    ): LocalAuthCapabilities

    @Binds
    @Singleton
    abstract fun bindAppLockController(impl: DefaultAppLockController): AppLockController

    @Binds
    @Singleton
    abstract fun bindDeviceGrantRepository(
        impl: com.mycorrhizal.crm.data.auth.DeviceGrantManager
    ): com.mycorrhizal.crm.domain.repository.DeviceGrantRepository

    // ADR 0028 Decision 1: the real outbox drain reuses the interaction-sync
    // mapping, so a profile switch can flush pending_interactions before it
    // discards the cache (or report the count the user must confirm).
    @Binds
    @Singleton
    abstract fun bindOutboxDrainer(
        impl: com.mycorrhizal.crm.data.repository.PendingInteractionFlusher
    ): com.mycorrhizal.crm.data.session.OutboxDrainer

    // Issue #1264: per-profile account-bundle export / reminder bookkeeping.
    @Binds
    @Singleton
    abstract fun bindBundleBackupRepository(
        impl: com.mycorrhizal.crm.data.repository.BundleBackupRepositoryImpl
    ): com.mycorrhizal.crm.domain.repository.BundleBackupRepository
}
