package me.floow.uikit.util

/**
 * Мультиплатформенная аннотация Preview.
 * На Android компилируется в `androidx.compose.ui.tooling.preview.Preview` для полной совместимости
 * с Android Studio и Android CLI (`android preview render`),
 * а на iOS — в `org.jetbrains.compose.ui.tooling.preview.Preview` без поломки сборки.
 */
@OptIn(ExperimentalMultiplatform::class)
@OptionalExpectation
expect annotation class Preview()
