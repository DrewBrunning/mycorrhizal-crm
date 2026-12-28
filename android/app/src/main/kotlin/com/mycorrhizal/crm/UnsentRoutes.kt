package com.mycorrhizal.crm

import androidx.navigation.NamedNavArgument
import androidx.navigation.NavType
import androidx.navigation.navArgument
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind

/** The note or activity form for an unsent item (ADR 0052). Contact 0 is no contact. */
internal fun unsentEditRoute(item: UnsentItem): String {
    val contactId = item.contacts.firstOrNull()?.id ?: 0
    val form = if (item.kind == UnsentKind.NOTE) "notes" else "activities"
    return "contacts/$contactId/$form/new?queuedId=${item.localId}"
}

internal fun queuedIdArgument(): NamedNavArgument = navArgument("queuedId") {
    type = NavType.StringType
    nullable = true
    defaultValue = null
}
