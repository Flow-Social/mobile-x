package me.floow.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.AuthenticationManager
import org.koin.android.ext.android.getKoin

class MainActivity : ComponentActivity() {

	override fun onCreate(savedInstanceState: Bundle?) {
		val splashScreen = installSplashScreen()

		super.onCreate(savedInstanceState)

		val authenticationManager: AuthenticationManager = getKoin().get()
		val syncCoordinator: me.floow.app.notifications.DirectChatsSyncCoordinator = getKoin().get()
		syncCoordinator.start()
		handleGoogleOAuthIntent(intent, authenticationManager)

		splashScreen.setKeepOnScreenCondition {
			authenticationManager.authenticationStateFlow.value == AuthState.Restoring
		}

		enableEdgeToEdge()

		setContent {
			FlowApp()
		}

		if (savedInstanceState == null) pushDeepLinkIntent(intent)
	}

	override fun onNewIntent(intent: Intent) {
		val authenticationManager: AuthenticationManager = getKoin().get()
		setIntent(intent)

		handleGoogleOAuthIntent(intent, authenticationManager)

		pushDeepLinkIntent(intent)
		super.onNewIntent(intent)
	}

	override fun onResume() {
		super.onResume()
		// Failsafe: Ensure MainActivity window never retains FLAG_ALT_FOCUSABLE_IM
		window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
	}

	@Suppress("DEPRECATION")
	private fun pushDeepLinkIntent(intent: Intent) {
		intent.dataString?.let {
			me.floow.app.navigation.FlowDeepLinkHandler.openUri(it)
			return
		}
		// When Android renders an FCM alert itself, a tap delivers these values
		// as launch Intent extras, not as the URI made by our own renderer.
		val extras = intent.extras ?: return
		val fields = PUSH_ROUTE_FIELDS.mapNotNull { key ->
			when (val value = extras.get(key)) {
				is String -> key to value
				is Number -> key to value.toString()
				else -> null
			}
		}.toMap()
		if (fields.isNotEmpty()) me.floow.app.navigation.handlePushLink(fields)
	}

	private fun extractGoogleOAuthCode(intent: Intent): String? {
		val data = intent.data ?: return null
		if (data.scheme != GOOGLE_OAUTH_SCHEME) return null
		return runCatching { data.getQueryParameter("code") }.getOrNull()
	}

	private fun handleGoogleOAuthIntent(
		intent: Intent?,
		authenticationManager: AuthenticationManager,
	) {
		val code = intent?.let(::extractGoogleOAuthCode) ?: return
		lifecycleScope.launch {
			authenticationManager.handleGoogleOAuthCode(code)
		}
	}

	private companion object {
		val PUSH_ROUTE_FIELDS = listOf(
			"type", "deep_link", "url", "link", "conversation_id", "message_id", "sender_id",
			"sender_name", "sender_avatar_url", "post_id", "comment_id", "reply_to_comment_id",
			"thread_id", "notification_seq", "user_id", "recipient_user_id",
		)
		const val GOOGLE_OAUTH_SCHEME =
			"com.googleusercontent.apps.291755427997-hjaabnfaa435ikjlsocejeg5p9elraj8"
	}
}
