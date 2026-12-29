package me.floow.shared.di

import me.floow.shared.login.auth.AndroidAuthRepository
import me.floow.shared.login.uilogic.AuthRepository
import org.koin.core.module.dsl.factoryOf
import org.koin.dsl.bind
import org.koin.dsl.module

val sharedModule = module {
	factoryOf(::AndroidAuthRepository) bind AuthRepository::class
}
