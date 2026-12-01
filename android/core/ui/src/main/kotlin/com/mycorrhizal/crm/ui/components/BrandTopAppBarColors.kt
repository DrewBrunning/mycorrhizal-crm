package com.mycorrhizal.crm.ui.components

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import com.mycorrhizal.crm.ui.theme.LocalBrandBarColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun brandTopAppBarColors(): TopAppBarColors {
    val bar = LocalBrandBarColors.current
    return TopAppBarDefaults.topAppBarColors(
        containerColor = bar.container,
        titleContentColor = bar.content,
        navigationIconContentColor = bar.content,
        actionIconContentColor = bar.content,
        scrolledContainerColor = bar.container
    )
}
