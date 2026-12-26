package com.mycorrhizal.crm.feature.contacts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.model.network.HouseholdRoles
import com.mycorrhizal.crm.model.network.formatHouseholdAddress
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.buttonFocusRing

/**
 * Issue #3172 (#3163 parity): one "Lives at" card per household the contact belongs to — household
 * name (opens the household), one address line, the contact's own role and the co-members (each
 * opens that contact). Emits nothing when the contact is in no household.
 */
internal fun LazyListScope.contactHouseholdItems(
    blocks: List<ContactHouseholdBlock>,
    onOpenHousehold: (String) -> Unit,
    onOpenContact: (Int) -> Unit
) {
    blocks.forEach { block ->
        item(key = "household-${block.household.id}") {
            ContactHouseholdCard(block, onOpenHousehold, onOpenContact)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ContactHouseholdCard(
    block: ContactHouseholdBlock,
    onOpenHousehold: (String) -> Unit,
    onOpenContact: (Int) -> Unit
) {
    SectionCard(stringResource(R.string.contact_household_lives_at)) {
        TextButton(
            onClick = { onOpenHousehold(block.household.id) },
            modifier = Modifier
                .padding(horizontal = 8.dp)
                .heightIn(min = 48.dp)
                .buttonFocusRing()
        ) {
            Text(text = block.household.name, style = MaterialTheme.typography.titleMedium)
        }
        val address = formatHouseholdAddress(block.household.address)
        if (address.isNotEmpty()) {
            HouseholdDetailLine(address)
        }
        val role = block.role?.takeIf { it.isNotBlank() }
        if (role != null) {
            HouseholdDetailLine(
                stringResource(R.string.contact_household_your_role, householdRoleLabel(role))
            )
        }
        if (block.coMembers.isNotEmpty()) {
            HouseholdDetailLine(stringResource(R.string.contact_household_also_here))
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                block.coMembers.forEach { member ->
                    val label = member.name ?: stringResource(R.string.contact_unknown)
                    val contactId = member.contactId
                    if (contactId != null) {
                        TextButton(
                            onClick = { onOpenContact(contactId) },
                            modifier = Modifier.heightIn(min = 48.dp).buttonFocusRing()
                        ) {
                            Text(label)
                        }
                    } else {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HouseholdDetailLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)
    )
}

/** The conventional roles are translated; any other token (the server does not enforce them) shows as typed. */
@Composable
private fun householdRoleLabel(role: String): String = when (role) {
    HouseholdRoles.ADULT -> stringResource(R.string.households_role_adult)
    HouseholdRoles.CHILD -> stringResource(R.string.households_role_child)
    HouseholdRoles.PET -> stringResource(R.string.households_role_pet)
    HouseholdRoles.ROOMMATE -> stringResource(R.string.households_role_roommate)
    else -> role
}
