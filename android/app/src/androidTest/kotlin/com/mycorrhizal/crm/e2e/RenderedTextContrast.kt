package com.mycorrhizal.crm.e2e

import android.graphics.Bitmap
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.google.android.apps.common.testing.accessibility.framework.utils.contrast.BitmapImage
import com.google.android.apps.common.testing.accessibility.framework.utils.contrast.ContrastSwatch
import com.google.android.apps.common.testing.accessibility.framework.utils.contrast.ContrastUtils
import java.util.Locale

/**
 * Rendered text contrast for Compose screens (#3169).
 *
 * ATF's own `TextContrastCheck` is `NOT_RUN` on a hierarchy built from `AccessibilityNodeInfo`,
 * because it cannot tell that a Compose text node is a `TextView`. This pass does the same
 * measurement itself. For every visible, enabled node with non-empty text, it crops the node's
 * screen bounds out of the `UiAutomation` screenshot and estimates the foreground and background
 * with ATF's own [ContrastSwatch]. In single-foreground mode, that splits the crop's colours at
 * their average luminance and takes the most frequent colour on each side, the estimate
 * `TextContrastCheck` uses. A node below [floor] becomes a finding.
 *
 * Disabled nodes are skipped. WCAG 1.4.3 exempts inactive components, and Material draws them at
 * 38% alpha on purpose.
 */
internal class RenderedTextContrast(private val screenshot: Bitmap, private val floor: Double) {

    private val image = BitmapImage(
        if (screenshot.config == Bitmap.Config.HARDWARE) {
            screenshot.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            screenshot
        }
    )

    /** Text nodes whose contrast this pass measured. */
    var measured = 0
        private set

    /** The lowest ratio measured and its node's text, for the log; null before a measurement. */
    var lowest: Pair<Double, String>? = null
        private set

    /** Returns one line per text node below [floor], naming [screen] and [themeId]. */
    fun findings(root: AccessibilityNodeInfo, screen: String, themeId: String): List<String> {
        val out = mutableListOf<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
            measure(node)?.let { (bounds, swatch, ratio) ->
                val lowestSoFar = lowest?.first ?: Double.MAX_VALUE
                if (ratio < lowestSoFar) lowest = ratio to truncated(node.text)
                if (ratio < floor) {
                    val text = truncated(node.text)
                    val measuredRatio = "%.2f".format(Locale.US, ratio)
                    val foreground = foregroundHex(swatch)
                    val background = ContrastUtils.colorToHexString(swatch.backgroundColor)
                    out += "[$screen] $themeId: text \"$text\" at $bounds " +
                        "measured $measuredRatio:1, below the tier's $floor:1 text floor " +
                        "(fg $foreground on bg $background)"
                }
            }
        }
        return out
    }

    private fun measure(node: AccessibilityNodeInfo): Triple<Rect, ContrastSwatch, Double>? {
        if (node.text.isNullOrBlank() || !node.isVisibleToUser || !node.isEnabled) return null
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val onScreen = bounds.intersect(0, 0, image.width, image.height)
        if (!onScreen || bounds.width() < 2 || bounds.height() < 2) return null
        val swatch = ContrastSwatch(
            image.crop(bounds.left, bounds.top, bounds.width(), bounds.height()),
            false
        )
        measured++
        // A crop with one colour has no foreground: the text is drawn in the background colour,
        // which is the failure this pass exists to catch, so it measures 1:1.
        return Triple(bounds, swatch, swatch.contrastRatios.minOrNull() ?: 1.0)
    }

    private fun foregroundHex(swatch: ContrastSwatch): String =
        swatch.foregroundColors.firstOrNull()?.let(ContrastUtils::colorToHexString) ?: "none"

    private fun truncated(text: CharSequence?): String {
        val s = text.toString().replace('\n', ' ')
        return if (s.length <= MAX_TEXT) s else s.take(MAX_TEXT - 1) + "…"
    }

    private companion object {
        const val MAX_TEXT = 40
    }
}
