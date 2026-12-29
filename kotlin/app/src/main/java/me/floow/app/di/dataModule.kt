package me.floow.app.di

import me.floow.data.repos.BumpRepositoryImpl
import me.floow.data.repos.ChatsRepositoryImpl
import me.floow.data.repos.FeedRepositoryImpl
import me.floow.data.repos.CategoryCatalogRepositoryImpl
import me.floow.data.repos.CommentsRepositoryImpl
import me.floow.data.repos.NotificationsRepositoryImpl
import me.floow.data.repos.NotificationsRealtimeRepositoryImpl
import me.floow.data.repos.PresenceRepositoryImpl
import me.floow.data.repos.PostsRepositoryImpl
import me.floow.data.repos.ProfileRepositoryImpl
import me.floow.data.repos.PushTokensRepositoryImpl
import me.floow.data.repos.UploadsRepositoryImpl
import me.floow.data.repos.UserProfileRepositoryImpl
import me.floow.data.repos.UsersRepositoryImpl
import me.floow.domain.data.repos.BumpRepository
import me.floow.domain.data.repos.CategoryCatalogRepository
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.data.repos.CommentsRepository
import me.floow.domain.data.repos.NotificationsRepository
import me.floow.domain.data.repos.NotificationsRealtimeRepository
import me.floow.domain.data.repos.PresenceRepository
import me.floow.domain.data.repos.PostsRepository
import me.floow.domain.data.repos.FeedRepository
import me.floow.domain.data.repos.ProfileRepository
import me.floow.domain.data.repos.PushTokensRepository
import me.floow.domain.data.repos.UploadsRepository
import me.floow.domain.data.repos.UserProfileRepository
import me.floow.data.media.MediaDownloadManager
import me.floow.domain.data.repos.UsersRepository
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

val dataModule = module {
    single<me.floow.shared.push.PushTokenRegistrar> {
        val context = androidContext()
        me.floow.shared.push.PushTokenRegistrarImpl(get(), get(), get()) {
            me.floow.app.push.PushTokenStorage.get(context)
        }
    }
	single<me.floow.domain.media.MediaDownloadController> { MediaDownloadManager(androidContext()) }
	single { get<me.floow.domain.media.MediaDownloadController>() as MediaDownloadManager }
	single<BumpRepository> { BumpRepositoryImpl(get()) }
	single<ProfileRepository> { ProfileRepositoryImpl(get(), get()) }
	single<UserProfileRepository> { UserProfileRepositoryImpl(get()) }
	single<CategoryCatalogRepository> { CategoryCatalogRepositoryImpl(get(), get()) }
	single<FeedRepository> { FeedRepositoryImpl(get(), get(), get()) }
	single<ChatsRepository> { ChatsRepositoryImpl(get(), get(), get(), get(), get(), get(), get()) }
	single<UsersRepository> { UsersRepositoryImpl(get(), get()) }
	single<PostsRepository> { PostsRepositoryImpl(get(), get()) }
	single<CommentsRepository> { CommentsRepositoryImpl(get(), get(), get()) }
	single<NotificationsRepository> { NotificationsRepositoryImpl(get(), get()) }
	single<NotificationsRealtimeRepository> { NotificationsRealtimeRepositoryImpl(get(), get(), get(), get(), get(), accountWork = get()) }
	single<PresenceRepository> { PresenceRepositoryImpl(get(), get(), get(), get(), get()) }
	single<PushTokensRepository> { PushTokensRepositoryImpl(get(), get()) }
	single<UploadsRepository> { UploadsRepositoryImpl(get(), get()) }
}
