package com.mycorrhizal.crm.data.local

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Issue #4611: orders the writes to one offline mirror within a session, so that a list response
 * requested before a newer list, edit, create or delete cannot overwrite it. The session boundary
 * is [CacheSessionGuard]'s job.
 *
 * A list takes a [ticket] before its request; every local write calls [wrote]. Apart from
 * [ticket], call these only inside [CacheSessionGuard.writeIfCurrent], whose mutex makes the
 * check and the database write one step.
 */
class CacheWriteOrder<K : Any> {
    private val sequence = AtomicLong()
    private val rows = ConcurrentHashMap<K, Long>()
    private val lists = ConcurrentHashMap<String, Long>()

    fun ticket(): Long = sequence.incrementAndGet()

    /** A server-confirmed create, edit or delete of [id] reached the mirror. */
    fun wrote(id: K) {
        rows[id] = ticket()
    }

    /** False when a list of [scope] requested after [ticket] has already been applied. */
    fun claimList(scope: String, ticket: Long): Boolean {
        val applied = lists.merge(scope, ticket, ::maxOf)
        return applied == ticket
    }

    /** Record the rows a list wrote, for lists of other scopes that share them. */
    fun listed(ids: Iterable<K>, ticket: Long) {
        ids.forEach { rows.merge(it, ticket, ::maxOf) }
    }

    /** The rows something newer than [ticket] holds: that list must neither write nor prune them. */
    fun newerThan(ticket: Long): Set<K> = rows.filterValues { it > ticket }.keys.toSet()
}
