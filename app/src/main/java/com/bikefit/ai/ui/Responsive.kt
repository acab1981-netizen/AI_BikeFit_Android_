package com.bikefit.ai.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Класс размера окна (как WindowWidthSizeClass, но без лишних зависимостей).
 * Пороги стандартные: <600dp compact, 600..839 medium, >=840 expanded.
 */
enum class WindowSize { COMPACT, MEDIUM, EXPANDED }

/** Авто-адаптация под любой размер экрана/плотность: центрирует контент и ограничивает ширину на больших экранах. */
@Composable
fun ResponsiveScreen(
    modifier: Modifier = Modifier,
    contentMaxWidth: Dp = 720.dp,
    content: @Composable (size: WindowSize) -> Unit
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val size = when {
            maxWidth >= 840.dp -> WindowSize.EXPANDED
            maxWidth >= 600.dp -> WindowSize.MEDIUM
            else -> WindowSize.COMPACT
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxHeight()
                .widthIn(max = contentMaxWidth)
                .fillMaxWidth()
        ) {
            content(size)
        }
    }
}
