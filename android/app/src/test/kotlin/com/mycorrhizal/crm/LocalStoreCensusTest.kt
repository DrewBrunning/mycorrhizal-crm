package com.mycorrhizal.crm

import com.mycorrhizal.crm.LocalStoreCensus.Kind
import com.mycorrhizal.crm.LocalStoreCensus.Protection.Encrypted
import com.mycorrhizal.crm.LocalStoreCensus.Protection.Exempt
import com.mycorrhizal.crm.LocalStoreCensus.SignOut.Retained
import com.mycorrhizal.crm.LocalStoreCensus.SignOut.Wiped
import com.mycorrhizal.crm.LocalStoreCensus.Store
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Issue #4660: every database, preference store and app-private file location the app's own code
// creates is classified here as encrypted-or-exempt and wiped-or-retained, with a reason. The
// source of every module is scanned, so a new creation site fails until it has a row, and a row
// whose site is gone fails as stale. The row's claims are checked against the source too: an
// "encrypted" store must use SQLCipher or openEncryptedPreferences, and a "wiped" one must name
// the call that wipes it. Behaviour of the wipe itself is pinned by LocalDataCleanerTest.
//
// Not covered: stores a library creates for itself (WorkManager, Firebase), which have no
// creation call in this tree. Keep the rows in step with docs/security/data-retention-lifecycle.md:
// a new store needs a lifecycle entry there as well as a row here.
class LocalStoreCensusTest {

    @Test
    fun `every local store in the app is classified and its claims hold`() {
        val roots = System.getProperty("localStoreCensus.roots").orEmpty()
        assertTrue(
            "localStoreCensus.roots missing: run via Gradle (app/build.gradle.kts wires it)",
            roots.isNotBlank()
        )
        val androidDir = File(System.getProperty("localStoreCensus.androidDir").orEmpty())
        val sources = roots.split(';')
            .flatMap { LocalStoreCensus.productionSources(File(it)) }
            .associate { it.relativeTo(androidDir).invariantSeparatorsPath to it.readText() }

        val problems = LocalStoreCensus.problems(sources, STORES)

        assertTrue(
            "Local stores and android/app/src/test/.../LocalStoreCensusTest.kt disagree " +
                "(issue #4660):\n" + problems.joinToString("\n"),
            problems.isEmpty()
        )
    }

    // --- the checker itself (a gate that has never failed proves nothing) -------------------

    private val prefsSource = """val p = context.getSharedPreferences("x", 0)"""
    private fun plain(file: String = "a.kt", reason: String = "r") =
        Store("s", file, Kind.SHARED_PREFERENCES, Exempt(reason), Retained(reason))

    @Test
    fun `an unclassified store fails and so does a second one in a classified file`() {
        val one = LocalStoreCensus.problems(mapOf("a.kt" to prefsSource), emptyList())
        assertTrue(one.single(), one.single().startsWith("UNCLASSIFIED a.kt"))

        val two = LocalStoreCensus.problems(
            mapOf("a.kt" to "$prefsSource\n$prefsSource"),
            listOf(plain())
        )
        assertTrue(two.single(), two.single().startsWith("UNCLASSIFIED a.kt"))
    }

    @Test
    fun `a row with no matching site is stale`() {
        val problems = LocalStoreCensus.problems(mapOf("a.kt" to ""), listOf(plain()))

        assertTrue(problems.single(), problems.single().startsWith("STALE s"))
    }

    @Test
    fun `every creation API is detected and comments are not`() {
        val source = """
            // getSharedPreferences(
             * preferencesDataStore(
            fun openEncryptedPreferences(context: Context) = Unit
            Room.inMemoryDatabaseBuilder(c, D::class.java)
            Room.databaseBuilder(c, D::class.java, "d")
            val a by preferencesDataStore(name = "a")
            val b by dataStore(fileName = "b", serializer = S)
            PreferenceDataStoreFactory.create { f }
            context.getSharedPreferences("p", 0)
            PreferenceManager.getDefaultSharedPreferences(context)
            openEncryptedPreferences(context, "e")
            class H : SQLiteOpenHelper(c, "h", null, 1)
            SQLiteDatabase.openOrCreateDatabase(f, "", null, null, null)
            File(context.filesDir, "x")
        """.trimIndent()

        assertEquals(
            listOf(
                Kind.ROOM,
                Kind.DATASTORE,
                Kind.DATASTORE,
                Kind.DATASTORE,
                Kind.SHARED_PREFERENCES,
                Kind.SHARED_PREFERENCES,
                Kind.ENCRYPTED_PREFERENCES,
                Kind.SQLITE,
                Kind.SQLITE,
                Kind.FILES
            ),
            LocalStoreCensus.sites(source)
        )
    }

    @Test
    fun `an encrypted claim needs the source to back it`() {
        val source = """Room.databaseBuilder(c, D::class.java, "d")"""
        val row = Store("s", "a.kt", Kind.ROOM, Encrypted, Retained("r"))

        val problems = LocalStoreCensus.problems(mapOf("a.kt" to source), listOf(row))
        assertTrue(problems.single(), problems.single().contains("SupportOpenHelperFactory"))

        val encrypted = "$source\n.openHelperFactory(SupportOpenHelperFactory(key))"
        assertEquals(
            emptyList<String>(),
            LocalStoreCensus.problems(mapOf("a.kt" to encrypted), listOf(row))
        )

        val prefs = Store("s", "a.kt", Kind.SHARED_PREFERENCES, Encrypted, Retained("r"))
        assertEquals(
            1,
            LocalStoreCensus.problems(mapOf("a.kt" to prefsSource), listOf(prefs)).size
        )
    }

    @Test
    fun `a wiped claim needs the wiping call and every reason must be written`() {
        val wiped = Store(
            "s",
            "a.kt",
            Kind.SHARED_PREFERENCES,
            Exempt("r"),
            Wiped("w.kt", "wipe()")
        )
        val sources = mapOf("a.kt" to prefsSource, "w.kt" to "// wipe()")

        val problems = LocalStoreCensus.problems(sources, listOf(wiped))
        assertTrue(problems.single(), problems.single().contains("wipe()"))

        assertEquals(
            2,
            LocalStoreCensus.problems(mapOf("a.kt" to prefsSource), listOf(plain(reason = " "))).size
        )
    }

    private companion object {
        const val DATA = "core/data/src/main/kotlin/com/mycorrhizal/crm/data"
        const val CLEANER = "$DATA/local/LocalDataCleaner.kt"
        const val SESSION = "$DATA/session/DefaultSessionManager.kt"

        val STORES = listOf(
            // Databases
            Store(
                "Room mirror (AppDatabase)",
                "$DATA/di/DataModule.kt",
                Kind.ROOM,
                Encrypted,
                // An expired session keeps the unsent outbox rows (#3453); sign-out does not.
                Wiped(CLEANER, "database.clearAllTables()")
            ),
            Store(
                "unsent queue and possible losses (mycorrhizal-queue.db)",
                "$DATA/queue/QueueDatabase.kt",
                Kind.ROOM,
                Encrypted,
                Wiped(CLEANER, "queue.wipe()")
            ),
            Store(
                "Room mirror, plaintext-to-SQLCipher migration (source open)",
                "$DATA/local/RoomCacheEncryption.kt",
                Kind.SQLITE,
                Exempt("opens a pre-#385 plaintext mirror only to re-encrypt it in place"),
                Wiped(CLEANER, "database.clearAllTables()")
            ),
            Store(
                "Room mirror, plaintext-to-SQLCipher migration (encrypted open)",
                "$DATA/local/RoomCacheEncryption.kt",
                Kind.SQLITE,
                Exempt("opens the same file with the passphrase; not a second store"),
                Wiped(CLEANER, "database.clearAllTables()")
            ),
            // Encrypted preference stores
            Store(
                "secure_session (bearer token)",
                "$DATA/session/EncryptedTokenStorage.kt",
                Kind.ENCRYPTED_PREFERENCES,
                Encrypted,
                Wiped(SESSION, "tokenStorage.clear(it)")
            ),
            Store(
                "secure_device_grant",
                "$DATA/session/DeviceGrantTokenStorage.kt",
                Kind.ENCRYPTED_PREFERENCES,
                Encrypted,
                Retained("survives sign-out by design so this device can sign in again (ADR 0014)")
            ),
            Store(
                "secure_oidc_pending (state nonce, PKCE verifier)",
                "$DATA/session/OidcPendingRequestStore.kt",
                Kind.ENCRYPTED_PREFERENCES,
                Encrypted,
                Retained(
                    "deleted when the callback returns, refused after 10 minutes; no user data"
                )
            ),
            Store(
                "secure_room (database passphrase)",
                "$DATA/local/RoomPassphraseStore.kt",
                Kind.ENCRYPTED_PREFERENCES,
                Encrypted,
                Retained("the key of the databases, which are emptied; holds no user data")
            ),
            Store(
                "backing file of the encrypted preference stores",
                "$DATA/security/TinkEncryptedPreferences.kt",
                Kind.SHARED_PREFERENCES,
                Exempt("holds only the ciphertext and wrapped keysets of the encrypted stores"),
                Retained("each store built on it is classified by its own row")
            ),
            // Plain preference stores
            Store(
                "session_prefs (server profiles)",
                "$DATA/session/DataStoreSessionPrefsStorage.kt",
                Kind.DATASTORE,
                Exempt("server addresses, profile labels and user ids; no credential"),
                Retained("pre-fills the login screen (#723); the signed-in user id is forgotten")
            ),
            Store(
                "queue_removed_notices",
                "$DATA/di/DataModule.kt",
                Kind.DATASTORE,
                Exempt("owner ids, counts and times; none of the removed content"),
                Retained("tells the previous owner what was removed; dropped with the profile")
            ),
            Store(
                "app_settings (theme, language, sort)",
                "$DATA/repository/AppSettingsRepositoryImpl.kt",
                Kind.DATASTORE,
                Exempt("display preferences only"),
                Retained("device preferences, not account data")
            ),
            Store(
                "local_auth_prefs (app lock)",
                "$DATA/repository/LocalAuthSettingsRepositoryImpl.kt",
                Kind.DATASTORE,
                Exempt("app-lock and screenshot settings; no credential"),
                Retained("device security settings must not relax on sign-out")
            ),
            Store(
                "tracking_prefs (toggles, watermarks, counts)",
                "$DATA/repository/TrackingSettingsRepositoryImpl.kt",
                Kind.DATASTORE,
                Exempt("toggles, timestamps, row ids and a count; no numbers or messages"),
                Retained("device settings; the watermarks stop old calls and texts being re-read")
            ),
            Store(
                "bundle_backup (last export times)",
                "$DATA/repository/BundleBackupRepositoryImpl.kt",
                Kind.DATASTORE,
                Exempt("profile ids and timestamps"),
                Retained("drives the back-up reminder; dropped when the profile is removed")
            ),
            Store(
                "device_registration (server-side device ids)",
                "feature/tracking/src/main/kotlin/com/mycorrhizal/crm/feature/tracking/" +
                    "DeviceRegistrationStore.kt",
                Kind.SHARED_PREFERENCES,
                Exempt("integer ids keyed by profile and server origin; not a credential"),
                Retained("removed once the server confirms deregistration, otherwise reused")
            ),
            Store(
                "app_lock (biometric vault)",
                "app/src/main/kotlin/com/mycorrhizal/crm/applock/BiometricUnlockVault.kt",
                Kind.SHARED_PREFERENCES,
                Exempt("a fixed plaintext wrapped by a Keystore key; no user data"),
                Retained("belongs to the device's app lock, not to a session")
            ),
            // The embedded server's data directory (its SQLite database and files)
            Store(
                "local-server data directory",
                "$DATA/di/LocalServerModule.kt",
                Kind.FILES,
                Exempt("app-private; the server encrypts sensitive fields with a Keystore key"),
                Retained("the only copy of a Local profile's data; 'Delete local data' removes it")
            ),
            Store(
                "local-server/keys.bin (wrapped server secrets)",
                "$DATA/di/LocalServerModule.kt",
                Kind.FILES,
                Exempt("the secrets in it are wrapped by an Android Keystore key"),
                Retained("needed to read the retained local-server data")
            )
        )
    }
}

/** Finds store creation sites in source text and checks them against the declared rows. */
internal object LocalStoreCensus {

    enum class Kind(val pattern: Regex) {
        ROOM(Regex("""\bdatabaseBuilder\s*[(<]""")),
        DATASTORE(
            Regex("""\b(preferencesDataStore|dataStore|\w*DataStoreFactory\.create\w*)\s*[({]""")
        ),
        SHARED_PREFERENCES(
            Regex(
                """\b(get(Default)?SharedPreferences|getPreferences|EncryptedSharedPreferences\.create)\s*\("""
            )
        ),
        ENCRYPTED_PREFERENCES(Regex("""(?<!fun )\bopenEncryptedPreferences\s*\(""")),
        SQLITE(Regex("""\b(openOrCreateDatabase|openDatabase)\s*\(|[:]\s*SQLiteOpenHelper\s*\(""")),
        FILES(Regex("""\.(filesDir|noBackupFilesDir)\b|\b(getDir|openFileOutput)\s*\("""))
    }

    sealed interface Protection {
        data object Encrypted : Protection
        data class Exempt(val reason: String) : Protection
    }

    sealed interface SignOut {
        /** [file] must contain [call], the statement that removes the data. */
        data class Wiped(val file: String, val call: String) : SignOut
        data class Retained(val reason: String) : SignOut
    }

    data class Store(
        val name: String,
        val file: String,
        val kind: Kind,
        val protection: Protection,
        val signOut: SignOut
    )

    private val sqlCipher = Regex("""openHelperFactory\(\s*SupportOpenHelperFactory\(""")

    fun productionSources(srcDir: File): List<File> = srcDir.listFiles().orEmpty()
        .filterNot { it.name.startsWith("test") || it.name.contains("Test") }
        .flatMap { set -> set.walk().filter { it.extension in listOf("kt", "java") }.toList() }

    private fun code(source: String) = source.lineSequence()
        .filterNot { line -> listOf("//", "*", "/*").any { line.trimStart().startsWith(it) } }
        .joinToString("\n")

    /** One entry per creation site, in source order. */
    fun sites(source: String): List<Kind> {
        val text = code(source)
        return Kind.entries
            .flatMap { kind -> kind.pattern.findAll(text).map { it.range.first to kind } }
            .sortedBy { it.first }
            .map { it.second }
    }

    fun problems(sources: Map<String, String>, stores: List<Store>): List<String> {
        val found = sources.flatMap { (file, text) -> sites(text).map { file to it } }
            .groupingBy { it }.eachCount()
        val declared = stores.groupBy { it.file to it.kind }

        val unclassified = found.filter { (key, count) -> count > declared[key].orEmpty().size }
            .map { (key, count) ->
                "UNCLASSIFIED ${key.first}: $count ${key.second} site(s), " +
                    "${declared[key].orEmpty().size} row(s). Add a row saying how it is " +
                    "encrypted (or why not) and wiped on sign-out (or why not)."
            }
        val stale = declared.filter { (key, rows) -> rows.size > (found[key] ?: 0) }
            .map { (key, rows) ->
                "STALE ${rows.joinToString { it.name }}: ${key.first} has " +
                    "${found[key] ?: 0} ${key.second} site(s)"
            }
        return unclassified + stale + stores.flatMap { claimProblems(it, sources) }
    }

    private fun claimProblems(store: Store, sources: Map<String, String>): List<String> {
        val source = code(sources[store.file].orEmpty())
        val protection = when (val claim = store.protection) {
            is Protection.Exempt ->
                "${store.name}: exemption needs a reason".takeIf { claim.reason.isBlank() }

            Protection.Encrypted -> when (store.kind) {
                Kind.ENCRYPTED_PREFERENCES -> null

                Kind.ROOM ->
                    "${store.name}: every databaseBuilder needs SupportOpenHelperFactory".takeIf {
                        sqlCipher.findAll(source).count() <
                            Kind.ROOM.pattern.findAll(source).count()
                    }

                else -> "${store.name}: a ${store.kind} store is not encrypted by the app"
            }
        }
        val signOut = when (val claim = store.signOut) {
            is SignOut.Retained ->
                "${store.name}: retention needs a reason".takeIf { claim.reason.isBlank() }

            is SignOut.Wiped ->
                "${store.name}: ${claim.file} no longer calls ${claim.call}".takeIf {
                    claim.call !in code(sources[claim.file].orEmpty())
                }
        }
        return listOfNotNull(protection, signOut)
    }
}
