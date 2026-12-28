package com.mycorrhizal.crm.domain.repository

import kotlinx.coroutines.flow.Flow

/**
 * ADR 0052 (issue #4327): notes and activities written for [oldServerUrl] while the profile now
 * points at [newServerUrl]. They are not sent until the user says it is the same server.
 */
data class HeldItems(
    val oldServerUrl: String,
    val newServerUrl: String,
    val items: List<UnsentItem>
)

/**
 * Everything held for one old address, the one question the user answers: the notes and
 * activities, and the calls and texts of issue #4316. [oldServerUrl] is null for calls and texts
 * whose address was never recorded.
 */
data class HeldGroup(
    val oldServerUrl: String?,
    val newServerUrl: String,
    val items: List<UnsentItem> = emptyList(),
    val interactions: Int = 0
) {
    val count: Int get() = items.size + interactions
}

/** The question about items held for another server address. */
interface HeldRepository {
    /** The next group to settle, asked about already or not; null when nothing is held. */
    fun observeGroup(): Flow<HeldGroup?>

    /** [observeGroup] while the user has not answered "Not the same" since signing in. */
    fun observeQuestion(): Flow<HeldGroup?>

    /** "Same server, new address": releases [group] to the live address and sends it. */
    suspend fun sameServer(group: HeldGroup)

    /** "Not the same": everything stays held and the question is not asked again. */
    suspend fun notTheSame()

    /** Discards [group]; its notes and activities are recorded as possible losses. */
    suspend fun discardAll(group: HeldGroup)
}
