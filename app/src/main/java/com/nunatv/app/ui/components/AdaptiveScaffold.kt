package com.nunatv.app.ui.components

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nunatv.app.ui.navigation.Screen

@Composable
fun AdaptiveScaffold(
    isTv: Boolean,
    currentRoute: String?,
    onNavigate: (Screen) -> Unit,
    miniPlayerContent: @Composable () -> Unit = {},
    content: @Composable () -> Unit
) {
    val navItems = listOf(Screen.Home, Screen.YoutubeTv, Screen.Settings)
    val isPlayerActive = currentRoute == "player" || currentRoute?.startsWith("player") == true

    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Navigasi di sisi kiri jika TV atau saat layar horizontal (landscape) di HP
    val useSideNav = isTv || isLandscape

    if (isTv && isPlayerActive) {
        // Mode Fullscreen tanpa sidebar di Android TV saat memutar video
        Box(modifier = Modifier.fillMaxSize()) {
            content()
        }
        return
    }

    if (isTv) {
        // Compact TV Rail khusus tampilan TV (mengikuti aksen warna yang dipilih)
        val colorScheme = MaterialTheme.colorScheme
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(colorScheme.background)
        ) {
            Column(
                modifier = Modifier
                    .width(96.dp)
                    .fillMaxHeight()
                    .background(colorScheme.surfaceContainerLowest)
                    .focusGroup()
                    .padding(vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(32.dp)
                ) {
                    // Brand mark
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.LiveTv,
                                contentDescription = "nuna-tv",
                                tint = colorScheme.onPrimary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Text(
                            text = "nuna-tv",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                color = colorScheme.onSurface
                            ),
                            maxLines = 1
                        )
                    }

                    // Primary TV Navigation
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        navItems.forEach { screen ->
                            TvRailNavItem(
                                screen = screen,
                                selected = currentRoute == screen.route,
                                onClick = { onNavigate(screen) }
                            )
                        }
                    }
                }

                // Bottom profile initial badge
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(colorScheme.surfaceContainerHigh)
                        .border(2.dp, colorScheme.outlineVariant, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "N",
                        color = colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }
            }

            // Border kanan tipis
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(colorScheme.outlineVariant.copy(alpha = 0.4f))
            )

            Column(modifier = Modifier.weight(1f)) {
                Box(modifier = Modifier.weight(1f)) {
                    content()
                }
                miniPlayerContent()
            }
        }
    } else if (useSideNav) {
        var isSidebarFocused by remember { mutableStateOf(false) }

        val sidebarWidth by animateDpAsState(
            targetValue = if (isSidebarFocused) 196.dp else 72.dp,
            animationSpec = tween(durationMillis = 200),
            label = "tv_sidebar_width"
        )

        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            // Sidebar TV Adaptif: Membesar saat difokuskan remote, mengecil saat masuk ke konten menu
            Column(
                modifier = Modifier
                    .width(sidebarWidth)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .onFocusChanged { focusState ->
                        isSidebarFocused = focusState.hasFocus
                    }
                    .focusGroup()
                    .padding(vertical = 18.dp, horizontal = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Header Brand Nuna TV
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Nuna TV",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    AnimatedVisibility(
                        visible = isSidebarFocused,
                        enter = fadeIn(tween(150)),
                        exit = fadeOut(tween(100))
                    ) {
                        Text(
                            text = "NUNA TV",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 15.sp,
                            letterSpacing = 1.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Clip,
                            modifier = Modifier.padding(start = 12.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Item Navigasi Sidebar
                navItems.forEach { screen ->
                    val selected = currentRoute == screen.route
                    SidebarNavItem(
                        screen = screen,
                        selected = selected,
                        expanded = isSidebarFocused,
                        onClick = { onNavigate(screen) }
                    )
                }
            }

            // Garis pemisah tipis antara sidebar dan konten
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.outlineVariant)
            )

            Column(modifier = Modifier.weight(1f)) {
                Box(modifier = Modifier.weight(1f)) {
                    content()
                }
                miniPlayerContent()
            }
        }
    } else {
        // UI Layout HP / Touchscreen: Mini Player + Glassmorphic Floating Capsule Navbar
        val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
        val pillContainerColor = if (isDark) {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.94f)
        }
        val pillBorderColor = if (isDark) {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        } else {
            Color.White.copy(alpha = 0.85f)
        }

        Box(modifier = Modifier.fillMaxSize()) {
            // Konten utama memenuhi seluruh layar (Edge-to-Edge) sehingga mengalir bebas di bawah pill
            Box(modifier = Modifier.fillMaxSize()) {
                content()
            }

            // Floating MiniPlayer + Glassmorphic Pill Navbar (ikon + label)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                miniPlayerContent()
                AnimatedVisibility(
                    visible = !isPlayerActive,
                    enter = fadeIn(tween(180)) + slideInVertically(
                        initialOffsetY = { it },
                        animationSpec = tween(180)
                    ),
                    exit = fadeOut(tween(140)) + slideOutVertically(
                        targetOffsetY = { it },
                        animationSpec = tween(140)
                    )
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = RoundedCornerShape(percent = 50),
                            color = pillContainerColor,
                            shadowElevation = 12.dp,
                            tonalElevation = 4.dp,
                            border = BorderStroke(1.dp, pillBorderColor)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                navItems.forEach { screen ->
                                    val selected = currentRoute == screen.route
                                    val targetBgColor = if (selected) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.18f else 0.10f)
                                    } else {
                                        Color.Transparent
                                    }
                                    val targetContentColor = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }

                                    val animBgColor by animateColorAsState(
                                        targetValue = targetBgColor,
                                        animationSpec = tween(durationMillis = 200),
                                        label = "tab_bg_${screen.route}"
                                    )
                                    val animContentColor by animateColorAsState(
                                        targetValue = targetContentColor,
                                        animationSpec = tween(durationMillis = 200),
                                        label = "tab_fg_${screen.route}"
                                    )

                                    Column(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(percent = 50))
                                            .background(animBgColor)
                                            .clickable { onNavigate(screen) }
                                            .padding(horizontal = 20.dp, vertical = 8.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Icon(
                                            imageVector = screen.icon,
                                            contentDescription = screen.title,
                                            tint = animContentColor,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Text(
                                            text = screen.title,
                                            color = animContentColor,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvRailNavItem(
    screen: Screen,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    var isFocused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)

    val containerColor = when {
        selected -> colorScheme.primary.copy(alpha = 0.15f)
        isFocused -> colorScheme.surfaceContainerHigh
        else -> Color.Transparent
    }
    val contentColor = when {
        selected -> colorScheme.primary
        isFocused -> colorScheme.onSurface
        else -> colorScheme.onSurfaceVariant
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(containerColor, shape)
            .then(
                if (isFocused) {
                    Modifier.border(2.dp, colorScheme.primary, shape)
                } else {
                    Modifier
                }
            )
            .onFocusChanged { isFocused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = screen.icon,
            contentDescription = screen.title,
            tint = contentColor,
            modifier = Modifier.size(24.dp)
        )
        Text(
            text = screen.title,
            color = contentColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SidebarNavItem(
    screen: Screen,
    selected: Boolean,
    expanded: Boolean,
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)

    val containerColor = when {
        selected -> MaterialTheme.colorScheme.primaryContainer
        isFocused -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
        else -> Color.Transparent
    }

    val contentColor = when {
        selected -> MaterialTheme.colorScheme.onPrimaryContainer
        isFocused -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(shape)
            .background(containerColor, shape)
            .then(
                if (isFocused) {
                    Modifier.border(1.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f), shape)
                } else {
                    Modifier
                }
            )
            .onFocusChanged { isFocused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(20.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
        )

        Spacer(modifier = Modifier.width(10.dp))

        Icon(
            imageVector = screen.icon,
            contentDescription = screen.title,
            tint = contentColor,
            modifier = Modifier.size(22.dp)
        )

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(100))
        ) {
            Text(
                text = screen.title,
                color = contentColor,
                fontSize = 14.sp,
                fontWeight = if (selected || isFocused) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                modifier = Modifier.padding(start = 12.dp)
            )
        }
    }
}
