package me.floow.uikit.chat.common

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
fun ChatTypingDots(
	modifier: Modifier = Modifier,
) {
	Row(
		modifier = modifier,
		horizontalArrangement = Arrangement.spacedBy(4.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		repeat(3) { index ->
			val transition = rememberInfiniteTransition(label = "chat_typing_dot_$index")
			val alpha = transition.animateFloat(
				initialValue = 0.3f,
				targetValue = 1f,
				animationSpec = infiniteRepeatable(
					animation = tween(durationMillis = 600, delayMillis = index * 160, easing = LinearEasing),
					repeatMode = RepeatMode.Reverse,
				),
				label = "chat_typing_dot_alpha_$index",
			)
			Box(
				modifier = Modifier
					.size(6.dp)
					.clip(CircleShape)
					.background(MaterialTheme.colorScheme.primary)
					.graphicsLayer { this.alpha = alpha.value },
			)
		}
	}
}

@Preview
@Composable
private fun ChatTypingDotsPreview() {
	FlowPreview(darkTheme = false) {
		ChatTypingDots(modifier = Modifier.padding(16.dp))
	}
}

@Preview
@Composable
private fun ChatTypingDotsDarkPreview() {
	FlowPreview(darkTheme = true) {
		ChatTypingDots(modifier = Modifier.padding(16.dp))
	}
}
