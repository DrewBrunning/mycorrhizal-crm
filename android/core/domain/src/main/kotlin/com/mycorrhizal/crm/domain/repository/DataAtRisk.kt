package com.mycorrhizal.crm.domain.repository

/**
 * ADR 0052 (issue #4326): everything on this phone that a wipe would delete for good, counted
 * for every owner. Counts only, never content.
 *
 * [unreadable] says the database holding some of it could not be opened, so its content is
 * unknown and has to be treated as at risk.
 *
 * [sendable] is how many of the unsent items and interactions a send could take on now, for the
 * signed-in user. It puts nothing more at risk, so [any] and [grewFrom] ignore it.
 */
data class DataAtRisk(
    val unsentItems: Int,
    val interactions: Int,
    val possibleLosses: Int,
    val unreadable: Boolean = false,
    val sendable: Int = 0
) {
    val any: Boolean get() = unreadable || unsentItems + interactions + possibleLosses > 0

    /** True when something is at risk now that [shown] did not tell the user about. */
    fun grewFrom(shown: DataAtRisk): Boolean = unsentItems > shown.unsentItems ||
        interactions > shown.interactions ||
        possibleLosses > shown.possibleLosses ||
        (unreadable && !shown.unreadable)
}

/**
 * The data-loss confirmation being shown. [round] changes every time the counts are taken
 * again, which unticks the dialog's box.
 */
data class DataLossPrompt(
    val risk: DataAtRisk,
    val canSend: Boolean = false,
    val sending: Boolean = false,
    val round: Int = 0
)

/** What the user chose in the data-loss dialog. */
enum class DataLossChoice { Confirm, SendNow, Cancel }
