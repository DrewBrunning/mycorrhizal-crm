package com.mycorrhizal.crm.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.addPathNodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** #3887: MDI link-field-type vectors built from the generated table (#3885). */
class MdiLinkIconsTest {
    @Test
    fun `names are the table entries including the fallback`() {
        assertEquals(54, MdiLinkIcons.names.size)
        assertEquals(MdiLinkIconPaths.NAMES, MdiLinkIcons.names)
        assertEquals(54, MdiLinkIcons.names.toSet().size)
        assertTrue(MdiLinkIcons.names.contains("mdiLink"))
        assertEquals("mdiLink", MdiLinkIconPaths.FALLBACK)
        assertEquals(MdiLinkIconPaths.NAMES, MdiLinkIconPaths.PATHS.keys.toList())
    }

    @Test
    fun `isKnown is true only for the table entries`() {
        for (name in MdiLinkIconPaths.NAMES) {
            assertTrue("isKnown($name)", MdiLinkIcons.isKnown(name))
        }
        for (unknown in listOf(
            null,
            "",
            "  ",
            "mdiTumblr",
            "junk",
            "MDILINK",
            "mdiLink ",
            " mdiLink"
        )) {
            assertFalse("isKnown($unknown)", MdiLinkIcons.isKnown(unknown))
        }
    }

    @Test
    fun `every table entry builds a 24x24 black vector with its own name`() {
        val fallback = MdiLinkIcons.vectorFor(MdiLinkIconPaths.FALLBACK)
        assertEquals("mdiLink", fallback.name)
        for (name in MdiLinkIconPaths.NAMES) {
            val vector = MdiLinkIcons.vectorFor(name)
            assertEquals(name, vector.name)
            assertEquals(24f, vector.defaultWidth.value, 0f)
            assertEquals(24f, vector.defaultHeight.value, 0f)
            assertEquals(24f, vector.viewportWidth, 0f)
            assertEquals(24f, vector.viewportHeight, 0f)
            val paths = vector.root.filterIsInstance<VectorPath>()
            assertEquals("$name path count", 1, paths.size)
            val path = paths.single()
            assertEquals("$name fill", SolidColor(Color.Black), path.fill)
            assertEquals("$name fill alpha", 1f, path.fillAlpha, 0f)
            assertEquals(
                "$name path data",
                addPathNodes(MdiLinkIconPaths.PATHS[name]),
                path.pathData
            )
            if (name != MdiLinkIconPaths.FALLBACK) {
                assertNotSame("$name must not be the fallback vector", fallback, vector)
            }
        }
    }

    @Test
    fun `unknown or blank names return the cached fallback`() {
        val fallback = MdiLinkIcons.vectorFor("mdiLink")
        for (unknown in listOf(null, "", "  ", "mdiTumblr", "junk")) {
            assertSame("vectorFor($unknown)", fallback, MdiLinkIcons.vectorFor(unknown))
        }
    }

    @Test
    fun `vectors are built once and cached per name`() {
        val seen = mutableSetOf<ImageVector>()
        for (name in MdiLinkIcons.names) {
            val first = MdiLinkIcons.vectorFor(name)
            assertSame("vectorFor($name) on second call", first, MdiLinkIcons.vectorFor(name))
            assertTrue("vectorFor($name) returned a shared instance", seen.add(first))
        }
        assertEquals(54, seen.size)
        assertEquals(53, seen.count { it.name != MdiLinkIconPaths.FALLBACK })
    }

    @Test
    fun `every table path parses so a bad path fails here and not at runtime`() {
        val allowed = Regex("^[MmLlHhVvCcSsQqTtAaZz0-9eE.,+\\-\\s]+$")
        for (name in MdiLinkIconPaths.NAMES) {
            val raw = MdiLinkIconPaths.PATHS[name]
            assertNotNull("$name missing from PATHS", raw)
            val path = raw.orEmpty()
            assertTrue("$name path is blank", path.isNotBlank())
            assertTrue("$name has characters outside SVG path data", allowed.matches(path))
            val nodes = addPathNodes(path)
            assertTrue("$name parsed to no path nodes", nodes.isNotEmpty())
            assertTrue(
                "$name must start with a move command, got ${nodes.first()}",
                nodes.first() is PathNode.MoveTo || nodes.first() is PathNode.RelativeMoveTo
            )
            val vectorPath = MdiLinkIcons.vectorFor(
                name
            ).root.filterIsInstance<VectorPath>().single()
            assertEquals(
                "$name vector path differs from its table entry",
                nodes,
                vectorPath.pathData
            )
        }
    }
}
