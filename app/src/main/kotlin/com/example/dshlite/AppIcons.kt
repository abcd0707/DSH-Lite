package com.example.dshlite

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Python 生成的矢量图标统一入口，颜色跟随 Mochi 主题前景色。 */
@Composable
fun AppIcon(
    resId: Int,
    tint: Color,
    size: Dp = 22.dp,
    modifier: Modifier = Modifier,
) {
    androidx.compose.foundation.Image(
        painter = painterResource(resId),
        contentDescription = null,
        modifier = modifier.size(size),
        colorFilter = ColorFilter.tint(tint),
    )
}

@Composable
fun AppIconPainter(resId: Int): Painter = painterResource(resId)
