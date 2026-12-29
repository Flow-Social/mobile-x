package me.floow.uikit.util

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import coil3.ColorImage
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler
import me.floow.uikit.theme.FlowTheme
import me.floow.uikit.theme.backgroundDark
import me.floow.uikit.theme.backgroundLight
import me.floow.uikit.theme.surfaceVariantDark
import me.floow.uikit.theme.surfaceVariantLight

/**
 * Обертка для Compose Multiplatform Preview.
 * Применяет дизайн-систему Flow (FlowTheme), настраивает фон в зависимости от темы
 * и подключает AsyncImagePreviewHandler с видимым ColorImage (нейтральный цвет из токенов темы),
 * чтобы в превью сетевые картинки не оставались пустыми дырами.
 */
@OptIn(coil3.annotation.ExperimentalCoilApi::class)
@Composable
fun FlowPreview(
    darkTheme: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    FlowTheme(darkTheme = darkTheme) {
        val placeholderColor = if (darkTheme) surfaceVariantDark else surfaceVariantLight
        val previewHandler = AsyncImagePreviewHandler {
            ColorImage(placeholderColor.toArgb())
        }

        CompositionLocalProvider(
            LocalAsyncImagePreviewHandler provides previewHandler
        ) {
            Surface(
                modifier = modifier,
                color = if (darkTheme) backgroundDark else backgroundLight
            ) {
                Box {
                    content()
                }
            }
        }
    }
}
