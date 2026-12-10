package com.mycorrhizal.crm.feature.imports

import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #3473: the Android import report consumes the same formula-injection
 * vectors as the Go export and the web report. The vectors live at the repo
 * root so a divergence in any one client fails against the same list.
 */
class ImportReviewFormulaVectorsTest {

    private data class Vector(val name: String, val input: String, val output: String)

    private fun repoRoot(): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            if (File(dir, "shared/csv-formula-vectors.json").isFile) return dir
            dir = dir.parentFile
        }
        error("shared/csv-formula-vectors.json not found above ${File(".").absolutePath}")
    }

    private fun sharedVectors(): List<Vector> {
        val file = File(repoRoot(), "shared/csv-formula-vectors.json")
        assertTrue("shared vector file must exist at $file", file.isFile)
        val type = Types.newParameterizedType(
            Map::class.java,
            String::class.java,
            Any::class.java
        )
        val adapter = Moshi.Builder().build().adapter<Map<String, Any>>(type)
        val parsed = adapter.fromJson(file.readText()) ?: error("empty vector file")

        @Suppress("UNCHECKED_CAST")
        val rows = parsed["vectors"] as List<Map<String, Any>>
        return rows.map {
            Vector(
                name = it["name"] as String,
                input = it["input"] as String,
                output = it["output"] as String
            )
        }
    }

    @Test
    fun `every shared vector is neutralized`() {
        val vectors = sharedVectors()
        assertTrue("the shared vector file must not be empty", vectors.isNotEmpty())
        vectors.forEach { vector ->
            assertEquals(
                "csvSafeCell must neutralize shared vector ${vector.name}",
                vector.output,
                csvSafeCell(vector.input)
            )
        }
    }

    @Test
    fun `ordinary leading whitespace without a leader is untouched`() {
        assertEquals(" Ada Lovelace", csvSafeCell(" Ada Lovelace"))
        assertEquals("   ", csvSafeCell("   "))
    }
}
