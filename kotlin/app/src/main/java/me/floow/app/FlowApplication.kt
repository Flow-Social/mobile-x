package me.floow.app

import android.app.Application
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import me.floow.app.di.flowModules
import me.floow.app.notifications.DirectMessagesReadSyncScheduler
import me.floow.app.push.ChatNotificationLifecycleObserver
import me.floow.app.push.ForegroundVisibleChatStore
import me.floow.app.push.PushNotificationChannels
import me.floow.app.push.PushTokenSyncScheduler
import me.floow.app.notifications.NotificationsReadSyncScheduler
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.data.repos.DirectMessagesOutgoingRetryScheduler
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult
import kotlinx.coroutines.launch
import me.floow.app.rescue.RescueSyncManager
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin

class FlowApplication : Application() {
	private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
	override fun onCreate() {
		super.onCreate()

		me.floow.database.AndroidDatabaseContext.set(this)
		me.floow.shared.auth.AndroidTokenContext.set(this)
		me.floow.api.util.AndroidApiContext.set(this)
		if (GlobalContext.getKoinApplicationOrNull() == null) {
			startKoin {
				androidContext(this@FlowApplication)
				modules(flowModules())
			}
		}
		val koin = GlobalContext.getKoinApplicationOrNull()?.koin
		koin?.get<me.floow.shared.media.outbox.PostOutbox>()?.scheduleBackground = {
			me.floow.app.posts.PendingPostsSyncWorker.schedule(this@FlowApplication)
		}
		ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
			override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
				me.floow.domain.lifecycle.AppLifecycleBridge.onAppForeground()
			}
			override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
				me.floow.domain.lifecycle.AppLifecycleBridge.onAppBackground()
			}
		})

		koin?.getOrNull<ForegroundVisibleChatStore>()?.let { foregroundVisibleChatStore ->
			ProcessLifecycleOwner.get().lifecycle.addObserver(
				ChatNotificationLifecycleObserver(foregroundVisibleChatStore)
			)
		}

		val imageLoader = ImageLoader.Builder(this)
			.components {
				add(OkHttpNetworkFetcherFactory())
			}
			.crossfade(false)
			.memoryCache {
				MemoryCache.Builder()
					.maxSizePercent(this, 0.25)
					.build()
			}
			.diskCache {
				DiskCache.Builder()
					.directory(cacheDir.resolve("flow_image_cache"))
					.maxSizeBytes(me.floow.domain.media.MediaCacheBudget.IMAGES_BYTES)
					.build()
			}
			.build()

		SingletonImageLoader.setSafe { imageLoader }

		applicationScope.launch {
			PushNotificationChannels.ensureCreated(this@FlowApplication)
			// Remove work persisted by builds that contained the no-op keep-alive worker.
			androidx.work.WorkManager.getInstance(this@FlowApplication).cancelUniqueWork("push_keep_alive")
			PushTokenSyncScheduler.ensurePeriodic(this@FlowApplication)
			NotificationsReadSyncScheduler.ensurePeriodic(this@FlowApplication, channel = "replies")
			DirectMessagesReadSyncScheduler.ensurePeriodic(this@FlowApplication)
		}

		applicationScope.launch {
			val appKoin = koin ?: return@launch
			val auth = appKoin.getOrNull<AuthenticationManager>() ?: return@launch
			auth.authenticationStateFlow
				.map { state ->
					val result = (state as? AuthState.HasResult)?.authenticationResult as? AuthenticationResult.Success
					result?.takeUnless { it.isRegistration }
				}
				.distinctUntilChanged()
				.collect { session ->
					if (session != null) {
						PushTokenSyncScheduler.enqueueNow(this@FlowApplication)
						appKoin.getOrNull<DirectMessagesOutgoingRetryScheduler>()?.enqueue()
					} else {
						PushTokenSyncScheduler.cancelImmediate(this@FlowApplication)
					}
				}
		}

		applicationScope.launch(Dispatchers.IO) {
			koin?.getOrNull<RescueSyncManager>()?.syncIfNeeded()
		}
	}
}
