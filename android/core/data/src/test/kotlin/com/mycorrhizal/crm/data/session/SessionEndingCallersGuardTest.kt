package com.mycorrhizal.crm.data.session

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #4326 (ADR 0052): ending a session, switching profile or removing one can delete unsent
 * data. A new call site has to go through [DataLossGate] (or be shown not to lose anything)
 * before it is added here.
 */
class SessionEndingCallersGuardTest {

    private val androidRoot: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    private val call = Regex(
        """(?<!fun )\b(clearSession|logout|switchProfile|removeProfile)\("""
    )

    /** File name to the calls reviewed in it, in order. */
    private val reviewed = mapOf(
        // Behind DataLossGate.
        "AppLockViewModel.kt" to "logout",
        "MainViewModel.kt" to "logout",
        "SessionsViewModel.kt" to "logout",
        "SettingsViewModel.kt" to "logout",
        "LoginViewModel.kt" to "removeProfile removeProfile switchProfile",
        "ServersViewModel.kt" to "removeProfile switchProfile",
        "AttachToRemoteCoordinator.kt" to "switchProfile",
        // The gate's callers above end up here; endSessionKeepingUnsent keeps everything.
        "AuthRepositoryImpl.kt" to "clearSession clearSession"
    )

    @Test
    fun `every call that ends a session has been reviewed`() {
        val found = androidRoot.walkTopDown()
            .onEnter { it.name != "build" }
            .filter { it.extension == "kt" }
            .filter { file ->
                val path = file.invariantSeparatorsPath
                "/src/" in path && !path.substringAfter("/src/").startsWith("test") &&
                    !path.substringAfter("/src/").startsWith("androidTest")
            }
            // The implementation and its expiry handling are what is being guarded.
            .filterNot { it.name in OWN }
            .mapNotNull { file ->
                val calls = file.readLines()
                    .filterNot { line -> COMMENT.containsMatchIn(line) }
                    .flatMap { line -> call.findAll(line).map { it.groupValues[1] } }
                if (calls.isEmpty()) null else file.name to calls.sorted().joinToString(" ")
            }
            .toMap()

        assertEquals(reviewed.toSortedMap(), found.toSortedMap())
    }

    private companion object {
        val OWN = setOf("DefaultSessionManager.kt", "SessionExpiryWiring.kt")
        val COMMENT = Regex("""^\s*(//|\*|/\*)""")
    }
}
