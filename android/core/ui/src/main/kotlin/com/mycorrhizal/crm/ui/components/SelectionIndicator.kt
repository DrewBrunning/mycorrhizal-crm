package com.mycorrhizal.crm.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.LocalThemeExtras

fun Modifier.selectionIndicator(selected: Boolean, shape: Shape = RectangleShape): Modifier =
    if (!selected) {
        this
    } else {
        composed {
            val fill = LocalThemeExtras.current.selected
            val bar = MaterialTheme.colorScheme.primary
            drawWithContent {
                val path = Path().apply {
                    addOutline(
                        shape.createOutline(size, layoutDirection, this@drawWithContent)
                    )
                }
                clipPath(path) { drawRect(fill) }
                drawContent()
                val w = 3.dp.toPx()
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - w else 0f
                val barOrigin = Offset(x, 0f)
                val barSize = Size(w, size.height)
                clipPath(path) { drawRect(bar, topLeft = barOrigin, size = barSize) }
            }
        }
    }
