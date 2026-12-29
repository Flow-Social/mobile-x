package me.floow.app.di

import me.floow.chatssearch.di.usersearchModule
import me.floow.comments.di.commentsModule
import me.floow.shared.di.sharedCommonModule
import org.koin.core.module.Module

private fun productionModules(): List<Module> {
    return listOf(
        apiModule,
        authModule,
        databaseModule,
        dataModule,
        domainModule,
        sharedCommonModule,
        appModule,
        usersearchModule,
        commentsModule,
    )
}

fun flowModules(): List<Module> = productionModules()
