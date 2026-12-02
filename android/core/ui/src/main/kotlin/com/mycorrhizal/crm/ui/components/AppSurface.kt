@file:Suppress("MatchingDeclarationName") // AppSurface/AppCard are the primary API; SurfaceVariant is its option

package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.LocalThemeMetrics

enum class SurfaceVariant { Panel, Inset }

@Composable
fun AppSurface(
    modifier: Modifier = Modifier,
    variant: SurfaceVariant = SurfaceVariant.Panel,
    content: @Composable () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val container = when (variant) {
        SurfaceVariant.Panel -> scheme.surfaceContainer
        SurfaceVariant.Inset -> scheme.surfaceContainerLowest
    }
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = container,
        border = BorderStroke(LocalThemeMetrics.current.borderWidth, scheme.outlineVariant)
    ) { Box(Modifier.padding(12.dp)) { content() } }
}

@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    content: @Composable ColumnScope.() -> Unit
) {
    OutlinedCard(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.outlinedCardColors(containerColor = containerColor),
        border = BorderStroke(LocalThemeMetrics.current.borderWidth, borderColor),
        content = content
    )
}

@Composable
fun AppCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    content: @Composable ColumnScope.() -> Unit
) {
    OutlinedCard(
        onClick = onClick,
        modifier = modifier.focusRing(MaterialTheme.shapes.medium),
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.outlinedCardColors(containerColor = containerColor),
        border = BorderStroke(LocalThemeMetrics.current.borderWidth, borderColor),
        content = content
    )
}
