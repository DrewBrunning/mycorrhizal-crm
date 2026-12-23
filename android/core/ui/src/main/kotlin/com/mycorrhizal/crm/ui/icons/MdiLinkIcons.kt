package com.mycorrhizal.crm.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap

/**
 * MDI link-field-type icon vectors (#3887), built lazily from the generated
 * [MdiLinkIconPaths] table (#3885). Unknown, blank or null names resolve to the
 * table's fallback glyph. Icons are decorative: callers pass
 * `contentDescription = null` and tint through `Icon(tint = ...)`.
 */
object MdiLinkIcons {
    private const val SIZE_DP = 24
    private const val VIEWPORT = 24f

    private val cache = ConcurrentHashMap<String, ImageVector>()

    /** The 53 table icons plus the fallback entry, in table order. */
    val names: List<String> = MdiLinkIconPaths.NAMES

    /** True only for exact keys of [MdiLinkIconPaths.PATHS] (the fallback included). */
    fun isKnown(mdiName: String?): Boolean =
        mdiName != null && MdiLinkIconPaths.PATHS.containsKey(mdiName)

    /** The icon for [mdiName], or the fallback icon when the name is not in the table. */
    fun vectorFor(mdiName: String?): ImageVector {
        val key = mdiName?.takeIf { isKnown(it) } ?: MdiLinkIconPaths.FALLBACK
        return cache.computeIfAbsent(key) { name -> build(name) }
    }

    private fun build(name: String): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = SIZE_DP.dp,
        defaultHeight = SIZE_DP.dp,
        viewportWidth = VIEWPORT,
        viewportHeight = VIEWPORT
    ).addPath(
        pathData = addPathNodes(MdiLinkIconPaths.PATHS[name]),
        fill = SolidColor(Color.Black)
    ).build()
}
