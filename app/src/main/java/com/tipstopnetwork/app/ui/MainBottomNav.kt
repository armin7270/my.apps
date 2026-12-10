package com.tipstopnetwork.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ListAlt
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tipstopnetwork.app.ui.theme.GlassSurface
import com.tipstopnetwork.app.ui.theme.UacColors

/**
 * Primary navigation of the Aurora redesign (design spec §2): a floating,
 * rounded glass bar with four destinations — Connect / Activity / Settings /
 * Changelog. It sits above the current destination-based routing in
 * [MainScreen]; the drawer stays available as the secondary "all tools" menu.
 */
internal enum class MainTab {
    CONNECT,
    ACTIVITY,
    SETTINGS,
    CHANGELOG,
}

/** Which bottom-bar tab a drawer destination belongs to. */
internal fun DrawerDestination.toMainTab(): MainTab = when (this) {
    DrawerDestination.LIVE_LOGS -> MainTab.ACTIVITY
    DrawerDestination.SETTINGS,
    DrawerDestination.ADVANCED_SETTINGS,
    DrawerDestination.POW_SETTINGS,
    DrawerDestination.TOR_SETTINGS,
    DrawerDestination.DIRECT_SETTINGS,
    DrawerDestination.WG_SETTINGS,
    DrawerDestination.GEPH_SETTINGS,
    DrawerDestination.FOXY_SETTINGS,
    DrawerDestination.FALCON_SETTINGS -> MainTab.SETTINGS
    DrawerDestination.CHANGELOG -> MainTab.CHANGELOG
    else -> MainTab.CONNECT
}

/**
 * Destinations where the floating bar is shown. Full-screen editors and
 * per-engine settings pages keep their own chrome (back button) and are
 * reached from the Settings tab, so the bar hides there instead of covering
 * their bottom actions.
 */
internal fun DrawerDestination.showsBottomNav(): Boolean = when (this) {
    DrawerDestination.HOME,
    DrawerDestination.CONFIGS,
    DrawerDestination.LIVE_LOGS,
    DrawerDestination.GAME_DNS,
    DrawerDestination.CLEAN_IP,
    DrawerDestination.APP_BYPASS,
    DrawerDestination.BATTERY,
    DrawerDestination.SETTINGS,
    DrawerDestination.SUPPORT,
    DrawerDestination.CHANGELOG -> true
    else -> false
}

private data class MainTabItem(
    val tab: MainTab,
    val icon: ImageVector,
    val english: String,
    val persian: String,
)

private val MainTabItems = listOf(
    MainTabItem(MainTab.CONNECT, Icons.Rounded.Shield, "Connect", "اتصال"),
    MainTabItem(MainTab.ACTIVITY, Icons.AutoMirrored.Rounded.ListAlt, "Activity", "فعالیت"),
    MainTabItem(MainTab.SETTINGS, Icons.Rounded.Tune, "Settings", "تنظیمات"),
    MainTabItem(MainTab.CHANGELOG, Icons.Rounded.History, "Changelog", "تغییرات"),
)

@Composable
internal fun AuroraBottomNav(
    selected: MainTab,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = UacColors.DisconnectedBlue
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(WindowInsets.safeDrawing.asPaddingValues())
            .padding(horizontal = 18.dp)
            .padding(bottom = 12.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        GlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .height(66.dp),
            shape = RoundedCornerShape(33.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                MainTabItems.forEach { item ->
                    val isSelected = item.tab == selected
                    val label = homeText(item.english, item.persian)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                            .clip(RoundedCornerShape(27.dp))
                            .then(
                                if (isSelected) {
                                    Modifier
                                        .background(accent)
                                        .border(
                                            1.dp,
                                            Color.White.copy(alpha = 0.28f),
                                            RoundedCornerShape(27.dp),
                                        )
                                } else {
                                    Modifier
                                },
                            )
                            .clickable(role = Role.Tab) { onSelect(item.tab) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = label,
                                tint = if (isSelected) Color.White else UacColors.TextSecondary,
                                modifier = Modifier.size(21.dp),
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = label,
                                color = if (isSelected) Color.White else UacColors.TextSecondary,
                                fontSize = 10.5.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                fontFamily = homeLocalizedFont(),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
