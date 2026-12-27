package com.mycorrhizal.crm.data.repository

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #4174: every repository that takes a Room mirror DAO also takes the
 * [com.mycorrhizal.crm.data.local.CacheSessionGuard], so a new one cannot forget it.
 */
class CacheSessionGuardStructureTest {

    private val constructor =
        Regex("""class (\w+) @Inject constructor\((.*?)\)\s*:""", RegexOption.DOT_MATCHES_ALL)
    private val mirrorDao = Regex(""":\s*Cached\w*Dao\b""")

    /** Reads the mirror for diagnostics and never writes a response into it. */
    private val readOnly = setOf("OfflineCacheDiagnosticsRepositoryImpl")

    @Test
    fun `every repository with a mirror DAO takes the session guard`() {
        val sources = File("src/main/kotlin/com/mycorrhizal/crm/data/repository")
            .walk()
            .filter { it.extension == "kt" }
            .toList()
        val mirroring = sources
            .flatMap { constructor.findAll(it.readText()).toList() }
            .filter { mirrorDao.containsMatchIn(it.groupValues[2]) }
        // Guards against the scan matching nothing and passing blind.
        assertTrue(mirroring.size >= MIRRORING_REPOSITORIES)

        val unguarded = mirroring
            .filterNot { it.groupValues[2].contains(": CacheSessionGuard") }
            .map { it.groupValues[1] }
            .filterNot { it in readOnly }

        assertEquals(emptyList<String>(), unguarded)
    }

    private companion object {
        const val MIRRORING_REPOSITORIES = 16
    }
}
