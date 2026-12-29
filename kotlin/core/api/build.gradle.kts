@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)

import com.codingfeline.buildkonfig.compiler.FieldSpec
import java.util.Properties

@Suppress("DSL_SCOPE_VIOLATION")
plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.serialization)
    alias(libs.plugins.buildkonfig)
}

val unsignedReleaseGate = providers.gradleProperty("flowUnsignedRelease").orNull == "true"
val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (!unsignedReleaseGate && file.exists()) {
        file.inputStream().use { load(it) }
    }
}

val serverUrl = (project.findProperty("API_BASE_URL") as? String)
    ?: (project.findProperty("FLOW_API_BASE_URL") as? String)
    ?: localProps.getProperty("API_BASE_URL")
    ?: localProps.getProperty("FLOW_API_BASE_URL")
    ?: localProps.getProperty("api.base.url")
    ?: localProps.getProperty("flow.api.base.url")
    ?: (if (unsignedReleaseGate) null else System.getenv("API_BASE_URL"))
    ?: (if (unsignedReleaseGate) null else System.getenv("FLOW_API_BASE_URL"))
    ?: "https://flow.setka.cyou/api/v1"

val googleClientId = (project.findProperty("GOOGLE_CLIENT_ID") as? String)
    ?: localProps.getProperty("GOOGLE_CLIENT_ID")
    ?: (if (unsignedReleaseGate) null else System.getenv("GOOGLE_CLIENT_ID"))
    ?: "291755427997-hjaabnfaa435ikjlsocejeg5p9elraj8.apps.googleusercontent.com"

val googleRedirectUri = (project.findProperty("GOOGLE_REDIRECT_URI") as? String)
    ?: localProps.getProperty("GOOGLE_REDIRECT_URI")
    ?: (if (unsignedReleaseGate) null else System.getenv("GOOGLE_REDIRECT_URI"))
    ?: "com.googleusercontent.apps.291755427997-hjaabnfaa435ikjlsocejeg5p9elraj8:/"

buildkonfig {
    packageName = "me.floow.api.config"
    objectName = "AppBuildConfig"
    exposeObjectWithName = "AppBuildConfig"
    defaultConfigs {
        buildConfigField(FieldSpec.Type.STRING, "BASE_URL", serverUrl)
        buildConfigField(FieldSpec.Type.STRING, "GOOGLE_CLIENT_ID", googleClientId)
        buildConfigField(FieldSpec.Type.STRING, "GOOGLE_REDIRECT_URI", googleRedirectUri)
    }
}

kotlin {
    androidTarget()
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain {
            kotlin.srcDir("src/main/java")
            dependencies {
                implementation(libs.kotlinx.serialization.core)
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.coroutines)
                implementation(libs.ktor.core)
                implementation(libs.ktor.client.websockets)
                implementation(libs.ktor.client.content.negotiation)
                implementation(libs.ktor.serialization.kotlinx.json)
                implementation(project(":core:domain"))
            }
        }

        androidMain {
            dependencies {
                implementation(libs.ktor.cio)
            }
        }

        iosMain {
            dependencies {
                implementation(libs.ktor.client.darwin)
            }
        }
    }
}

extensions.configure<com.android.build.api.dsl.LibraryExtension>("android") {
    namespace = "me.floow.api"
    compileSdk = 35

    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
    }

    sourceSets.getByName("main") { java.setSrcDirs(emptyList<String>()) }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
