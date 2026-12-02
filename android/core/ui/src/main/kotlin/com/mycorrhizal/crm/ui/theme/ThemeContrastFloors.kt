package com.mycorrhizal.crm.ui.theme

/**
 * The minimum WCAG contrast ratios each [ThemeTier] promises. They mirror the lower bounds of
 * `RULES` in `scripts/themes/grounds.mjs`, which the theme standard enforces on the JSON palettes
 * (#3076). Shared so the checks that test the promise read one set of numbers: `ThemeContrastTest`
 * over the generated palette pairs, and the on-device `ComposeA11yChecksTest` over rendered text
 * (#3169).
 */
data class ThemeContrastFloors(
    /** `text.primary` on every ground. */
    val textPrimary: Double,
    /** Any other text: `text.secondary`, colour-as-text and contrast text. */
    val text: Double,
    /** Icons, focus rings and other non-text marks. */
    val nonText: Double,
    /** `border.strong`, the outline of an interactive field. */
    val border: Double,
    /** `border.subtle`, a separator that is not the only cue. */
    val subtle: Double
) {
    companion object {
        fun forTier(tier: ThemeTier): ThemeContrastFloors = when (tier) {
            ThemeTier.STANDARD -> ThemeContrastFloors(
                textPrimary = 7.0,
                text = 4.5,
                nonText = 3.0,
                border = 3.0,
                subtle = 1.2
            )

            ThemeTier.HIGH_CONTRAST -> ThemeContrastFloors(
                textPrimary = 10.0,
                text = 7.0,
                nonText = 4.5,
                border = 4.5,
                subtle = 4.5
            )

            ThemeTier.LOW_CONTRAST -> ThemeContrastFloors(
                textPrimary = 3.0,
                text = 3.0,
                nonText = 3.0,
                border = 3.0,
                subtle = 1.2
            )
        }
    }
}
