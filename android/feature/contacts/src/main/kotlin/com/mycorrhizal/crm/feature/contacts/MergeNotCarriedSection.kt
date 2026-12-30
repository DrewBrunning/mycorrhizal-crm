package com.mycorrhizal.crm.feature.contacts

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.model.network.ContactMergeNotCarried
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.notCarriedFieldLabel

/**
 * Issue #4446: the values of the merged-away contact that the kept contact's own values block.
 * Information only, so the Merge button stays the one confirmation. Absent when [values] is empty.
 */
@Composable
internal fun NotCarriedSection(values: List<ContactMergeNotCarried>) {
    if (values.isEmpty()) return
    Column(modifier = Modifier.padding(top = 8.dp)) {
        Text(
            text = stringResource(R.string.merge_not_carried),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { heading() }
        )
        values.forEach { item ->
            Text(
                text = stringResource(
                    R.string.merge_not_carried_value,
                    notCarriedFieldLabel(item.field),
                    item.value
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}
