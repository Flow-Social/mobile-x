package me.floow.uikit.components.buttons

import me.floow.uikit.theme.FlowIconSize

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun SolidOvalIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    val iconColor = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) {
        Color.White
    } else {
        Color.Black
    }
    StyledIconButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        buttonWidth = 60.dp,
        containerColor = Color(0xFFABABAB).copy(alpha = 0.03f),
        contentColor = iconColor,
        borderTopColor = Color.Black.copy(alpha = 0f),
        borderBottomColor = Color.Black.copy(alpha = 0.1f),
        icon = icon,
    )
}

@Composable
fun ImageCircularIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    StyledIconButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        buttonWidth = 40.dp,
        containerColor = Color.White.copy(alpha = 0.2f),
        contentColor = Color.White,
        borderTopColor = Color.White.copy(alpha = 0.25f),
        borderBottomColor = Color.White.copy(alpha = 0f),
        icon = icon,
    )
}

@Composable
private fun StyledIconButton(
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    buttonWidth: Dp,
    containerColor: Color,
    contentColor: Color,
    borderTopColor: Color,
    borderBottomColor: Color,
    icon: @Composable () -> Unit,
) {
    FilledIconButton(
        onClick = onClick,
        modifier = modifier.size(width = buttonWidth, height = 40.dp),
        enabled = enabled,
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(listOf(borderTopColor, borderBottomColor)),
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(FlowIconSize.Default), contentAlignment = Alignment.Center) {
                icon()
            }
        }
    }
}
