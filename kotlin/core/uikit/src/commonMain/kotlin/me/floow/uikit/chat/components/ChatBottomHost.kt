package me.floow.uikit.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import me.floow.uikit.chat.input.ChatInputController

@Composable
fun ChatBottomHost(
	controller: ChatInputController,
	actualImeHeightPx: Int,
	modifier: Modifier = Modifier,
	onComposerHeightChanged: (Int) -> Unit = {},
	composer: @Composable ColumnScope.() -> Unit,
	emojiPanel: @Composable BoxScope.() -> Unit,
) {
	val density = LocalDensity.current
	val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
	val chatBg = if (isDark) Color(0xFF121217) else Color(0xFFF6F6F6)
	val panelBackground = if (controller.showEmojiPanel) MaterialTheme.colorScheme.surface else chatBg

	val bottomSpacerHeightPx = controller.bottomPanelHeightPx(actualImeHeightPx)
	val bottomSpacerHeightDp = with(density) { bottomSpacerHeightPx.toDp() }

	// This layer belongs to the host so switching composer content never removes it.
	val background = remember(chatBg, panelBackground) {
		Brush.verticalGradient(
			listOf(
				chatBg.copy(alpha = 0.0f),
				chatBg.copy(alpha = 0.45f),
				chatBg.copy(alpha = 0.90f),
				panelBackground,
			),
		)
	}

	Column(
		modifier = modifier
			.fillMaxWidth()
			.background(background)
			.navigationBarsPadding(),
	) {
		Column(modifier = Modifier.fillMaxWidth().onSizeChanged { onComposerHeightChanged(it.height) }) {
			composer()
		}

		Box(
			modifier = Modifier
				.testTag("chat_bottom_spacer")
				.fillMaxWidth()
				.height(bottomSpacerHeightDp)
				.background(panelBackground),
		) {
			if (controller.showEmojiPanel && bottomSpacerHeightPx > 0) {
				Box(
					modifier = Modifier
						.testTag("chat_emoji_panel")
						.matchParentSize(),
				) {
					emojiPanel()
				}
			}
		}
	}
}
