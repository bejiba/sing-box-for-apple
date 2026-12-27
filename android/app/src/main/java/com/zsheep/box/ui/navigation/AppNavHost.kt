package com.zsheep.box.ui.navigation

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.zsheep.box.R
import com.zsheep.box.ui.screens.ConnectionDetailsScreen
import com.zsheep.box.ui.screens.ConnectionListScreen
import com.zsheep.box.ui.screens.CoreScreen
import com.zsheep.box.ui.screens.DashboardScreen
import com.zsheep.box.ui.screens.DnsCacheScreen
import com.zsheep.box.ui.screens.EditProfileContentScreen
import com.zsheep.box.ui.screens.EditProfileScreen
import com.zsheep.box.ui.screens.ExternalControllerScreen
import com.zsheep.box.ui.screens.GeneralSettingsScreen
import com.zsheep.box.ui.screens.GroupsScreen
import com.zsheep.box.ui.screens.HotspotShareScreen
import com.zsheep.box.ui.screens.LogsScreen
import com.zsheep.box.ui.screens.MitMCertificateScreen
import com.zsheep.box.ui.screens.MitMHostnamesScreen
import com.zsheep.box.ui.screens.ModulesListScreen
import com.zsheep.box.ui.screens.NewProfileScreen
import com.zsheep.box.ui.screens.PerAppProxyScreen
import com.zsheep.box.ui.screens.ProfileOverrideScreen
import com.zsheep.box.ui.screens.ProfileReloadScreen
import com.zsheep.box.ui.screens.ProfilesScreen
import com.zsheep.box.ui.screens.RewriteHistoryScreen
import com.zsheep.box.ui.screens.RewriteRulesScreen
import com.zsheep.box.ui.screens.ServiceLogScreen
import com.zsheep.box.ui.screens.SettingsScreen
import com.zsheep.box.ui.screens.SubnetGroupEditorScreen
import com.zsheep.box.ui.screens.SubnetGroupListScreen
import com.zsheep.box.ui.screens.VisualConfigEditorScreen
import com.zsheep.box.ui.screens.VisualGroupsScreen
import com.zsheep.box.ui.screens.VisualProxiesScreen
import com.zsheep.box.ui.screens.VisualRuleSetsScreen
import com.zsheep.box.ui.screens.VisualRulesScreen
import com.zsheep.box.ui.screens.VpnSettingsScreen
import com.zsheep.box.ui.theme.SurgeTheme
import com.zsheep.box.ui.viewmodel.DashboardRuntimeHolder

private val TOP_LEVEL_ROUTES = setOf(AppRoutes.DASHBOARD, AppRoutes.GROUPS, AppRoutes.SETTINGS)

@Composable
fun AppNavHost(
    runtime: DashboardRuntimeHolder,
    onToggleVpn: () -> Unit,
    onRequestLocationPermission: () -> Unit,
) {
    val navController = rememberNavController()
    val colors = SurgeTheme.colors
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = currentRoute in TOP_LEVEL_ROUTES

    Scaffold(
        containerColor = colors.groupedBackground,
        bottomBar = {
            if (showBottomBar) {
                val tabBarBg = if (colors.isDark) Color(0xFF161618) else Color(0xFFF9F9F9)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(tabBarBg)
                        .navigationBarsPadding(),
                ) {
                    HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val tabs = listOf(
                            Triple(AppRoutes.DASHBOARD, stringResource(R.string.tab_dashboard), Icons.Default.Tune),
                            Triple(AppRoutes.GROUPS, stringResource(R.string.tab_groups), Icons.Default.GridView),
                            Triple(AppRoutes.SETTINGS, stringResource(R.string.tab_settings), Icons.Default.Settings),
                        )
                        tabs.forEach { (route, label, icon) ->
                            val selected = currentRoute == route
                            val tint = if (selected) colors.accentBlue else colors.tertiaryText
                            val interactionSource = remember { MutableInteractionSource() }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable(
                                        interactionSource = interactionSource,
                                        indication = null,
                                    ) {
                                        navController.navigate(route) {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                    .padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = label,
                                    tint = tint,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = label,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = tint,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = AppRoutes.DASHBOARD,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            composable(AppRoutes.DASHBOARD) {
                DashboardScreen(
                    runtime = runtime,
                    onToggleVpn = onToggleVpn,
                    onOpenConnections = { navController.navigate(AppRoutes.CONNECTIONS) },
                    onOpenDnsCache = { navController.navigate(AppRoutes.DNS_CACHE) },
                    onOpenProfiles = { navController.navigate(AppRoutes.PROFILES) },
                    onOpenNewProfile = { navController.navigate(AppRoutes.NEW_PROFILE) },
                    onOpenEditContent = { pid -> navController.navigate(AppRoutes.editProfileContent(pid)) },
                    onOpenVisualEditor = { pid -> navController.navigate(AppRoutes.visualEditor(pid)) },
                    onOpenRules = { pid -> navController.navigate(AppRoutes.visualRules(pid)) },
                    onOpenMitMCert = { pid -> navController.navigate(AppRoutes.mitmCert(pid)) },
                    onOpenMitMHostnames = { pid -> navController.navigate(AppRoutes.mitmHostnames(pid)) },
                    onOpenRewriteRules = { pid -> navController.navigate(AppRoutes.rewriteRules(pid)) },
                    onOpenRewriteHistory = { pid -> navController.navigate(AppRoutes.rewriteHistory(pid)) },
                    onOpenHotspotShare = { navController.navigate(AppRoutes.HOTSPOT_SHARE) },
                )
            }

            composable(AppRoutes.GROUPS) {
                GroupsScreen(
                    runtime = runtime,
                    onOpenSubnetList = { pid -> navController.navigate(AppRoutes.subnetList(pid)) },
                )
            }

            composable(AppRoutes.SETTINGS) {
                SettingsScreen(
                    runtime = runtime,
                    onOpenProfiles = { navController.navigate(AppRoutes.PROFILES) },
                    onOpenGeneral = { navController.navigate(AppRoutes.GENERAL_SETTINGS) },
                    onOpenLogs = { navController.navigate(AppRoutes.LOGS) },
                    onOpenVpnSettings = { navController.navigate(AppRoutes.VPN_SETTINGS) },
                    onOpenPerAppProxy = { navController.navigate(AppRoutes.PER_APP_PROXY) },
                    onOpenHotspotShare = { navController.navigate(AppRoutes.HOTSPOT_SHARE) },
                    onOpenProfileReload = { navController.navigate(AppRoutes.PROFILE_RELOAD) },
                    onOpenProfileOverride = { navController.navigate(AppRoutes.PROFILE_OVERRIDE) },
                    onOpenExternalController = { navController.navigate(AppRoutes.EXTERNAL_CONTROLLER) },
                    onOpenCoreInfo = { navController.navigate(AppRoutes.CORE_INFO) },
                    onOpenServiceLog = { navController.navigate(AppRoutes.SERVICE_LOG) },
                )
            }

            composable(AppRoutes.CONNECTIONS) {
                ConnectionListScreen(
                    runtime = runtime,
                    onBack = { navController.popBackStack() },
                    onOpenConnectionDetails = { id -> navController.navigate(AppRoutes.connectionDetails(id)) },
                )
            }

            composable(
                route = AppRoutes.CONNECTION_DETAILS,
                arguments = listOf(navArgument("connectionId") { type = NavType.StringType }),
            ) { entry ->
                val cid = Uri.decode(entry.arguments?.getString("connectionId").orEmpty())
                ConnectionDetailsScreen(
                    connectionId = cid,
                    runtime = runtime,
                    onBack = { navController.popBackStack() },
                )
            }

            composable(AppRoutes.DNS_CACHE) {
                DnsCacheScreen(runtime = runtime, onBack = { navController.popBackStack() })
            }

            composable(
                route = AppRoutes.SUBNET_LIST,
                arguments = listOf(navArgument("profileId") { type = NavType.LongType }),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                SubnetGroupListScreen(
                    profileId = pid,
                    onBack = { navController.popBackStack() },
                    onOpenEditor = { tag -> navController.navigate(AppRoutes.subnetEditor(pid, tag)) },
                )
            }

            composable(
                route = AppRoutes.SUBNET_EDITOR,
                arguments = listOf(
                    navArgument("profileId") { type = NavType.LongType },
                    navArgument("groupTag") { type = NavType.StringType },
                ),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                val tag = Uri.decode(entry.arguments?.getString("groupTag").orEmpty())
                SubnetGroupEditorScreen(
                    profileId = pid,
                    initialTag = tag,
                    onRequestLocationPermission = onRequestLocationPermission,
                    onBack = { navController.popBackStack() },
                )
            }

            composable(AppRoutes.PROFILES) {
                ProfilesScreen(
                    runtime = runtime,
                    onBack = { navController.popBackStack() },
                    onOpenNewProfile = { navController.navigate(AppRoutes.NEW_PROFILE) },
                    onOpenEditProfile = { pid -> navController.navigate(AppRoutes.editProfile(pid)) },
                    onOpenContent = { pid -> navController.navigate(AppRoutes.editProfileContent(pid)) },
                    onOpenVisualEditor = { pid -> navController.navigate(AppRoutes.visualEditor(pid)) },
                )
            }

            composable(AppRoutes.NEW_PROFILE) {
                NewProfileScreen(runtime = runtime, onBack = { navController.popBackStack() })
            }

            composable(
                route = AppRoutes.EDIT_PROFILE,
                arguments = listOf(navArgument("profileId") { type = NavType.LongType }),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                EditProfileScreen(
                    profileId = pid,
                    onBack = { navController.popBackStack() },
                    onOpenContent = { navController.navigate(AppRoutes.editProfileContent(it)) },
                    onOpenVisualEditor = { navController.navigate(AppRoutes.visualEditor(it)) },
                )
            }

            composable(
                route = AppRoutes.EDIT_PROFILE_CONTENT,
                arguments = listOf(navArgument("profileId") { type = NavType.LongType }),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                EditProfileContentScreen(profileId = pid, onBack = { navController.popBackStack() })
            }

            composable(
                route = AppRoutes.VISUAL_EDITOR,
                arguments = listOf(navArgument("profileId") { type = NavType.LongType }),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                VisualConfigEditorScreen(
                    profileId = pid,
                    onBack = { navController.popBackStack() },
                    onOpenProxies = { navController.navigate(AppRoutes.visualProxies(it)) },
                    onOpenGroups = { navController.navigate(AppRoutes.visualGroups(it)) },
                    onOpenRules = { navController.navigate(AppRoutes.visualRules(it)) },
                    onOpenRuleSets = { navController.navigate(AppRoutes.visualRuleSets(it)) },
                    onOpenHostnames = { navController.navigate(AppRoutes.mitmHostnames(it)) },
                    onOpenRewriteRules = { navController.navigate(AppRoutes.rewriteRules(it)) },
                    onOpenModules = { navController.navigate(AppRoutes.modulesList(it)) },
                    onOpenSubnetList = { navController.navigate(AppRoutes.subnetList(it)) },
                )
            }

            composable(
                route = AppRoutes.VISUAL_PROXIES,
                arguments = listOf(navArgument("profileId") { type = NavType.LongType }),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                VisualProxiesScreen(profileId = pid, onBack = { navController.popBackStack() })
            }

            composable(
                route = AppRoutes.VISUAL_GROUPS,
                arguments = listOf(navArgument("profileId") { type = NavType.LongType }),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                VisualGroupsScreen(
                    profileId = pid,
                    onBack = { navController.popBackStack() },
                    onOpenSubnetList = { navController.navigate(AppRoutes.subnetList(it)) },
                )
            }

            composable(
                route = AppRoutes.VISUAL_RULES,
                arguments = listOf(navArgument("profileId") { type = NavType.LongType }),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                VisualRulesScreen(profileId = pid, onBack = { navController.popBackStack() })
            }

            composable(
                route = AppRoutes.VISUAL_RULE_SETS,
                arguments = listOf(navArgument("profileId") { type = NavType.LongType }),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                VisualRuleSetsScreen(profileId = pid, onBack = { navController.popBackStack() })
            }

            composable(
                route = AppRoutes.MITM_CERT,
                arguments = listOf(navArgument("profileId") { type = NavType.LongType }),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                MitMCertificateScreen(profileId = pid, onBack = { navController.popBackStack() })
            }

            composable(
                route = AppRoutes.MITM_HOSTNAMES,
                arguments = listOf(navArgument("profileId") { type = NavType.LongType }),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                MitMHostnamesScreen(profileId = pid, onBack = { navController.popBackStack() })
            }

            composable(
                route = AppRoutes.REWRITE_RULES,
                arguments = listOf(navArgument("profileId") { type = NavType.LongType }),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                RewriteRulesScreen(profileId = pid, onBack = { navController.popBackStack() })
            }

            composable(
                route = AppRoutes.REWRITE_HISTORY,
                arguments = listOf(navArgument("profileId") { type = NavType.LongType }),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                RewriteHistoryScreen(profileId = pid, onBack = { navController.popBackStack() })
            }

            composable(
                route = AppRoutes.MODULES_LIST,
                arguments = listOf(navArgument("profileId") { type = NavType.LongType }),
            ) { entry ->
                val pid = entry.arguments?.getLong("profileId") ?: -1L
                ModulesListScreen(profileId = pid, onBack = { navController.popBackStack() })
            }

            composable(AppRoutes.VPN_SETTINGS) {
                VpnSettingsScreen(onBack = { navController.popBackStack() })
            }

            composable(AppRoutes.PER_APP_PROXY) {
                PerAppProxyScreen(onBack = { navController.popBackStack() })
            }

            composable(AppRoutes.HOTSPOT_SHARE) {
                HotspotShareScreen(
                    onBack = { navController.popBackStack() },
                    onOpenVpnSettings = { navController.navigate(AppRoutes.VPN_SETTINGS) },
                )
            }

            composable(AppRoutes.GENERAL_SETTINGS) {
                GeneralSettingsScreen(onBack = { navController.popBackStack() })
            }

            composable(AppRoutes.LOGS) {
                LogsScreen(runtime = runtime, onBack = { navController.popBackStack() })
            }

            composable(AppRoutes.SERVICE_LOG) {
                ServiceLogScreen(onBack = { navController.popBackStack() })
            }

            composable(AppRoutes.PROFILE_RELOAD) {
                ProfileReloadScreen(onBack = { navController.popBackStack() })
            }

            composable(AppRoutes.PROFILE_OVERRIDE) {
                ProfileOverrideScreen(onBack = { navController.popBackStack() })
            }

            composable(AppRoutes.EXTERNAL_CONTROLLER) {
                ExternalControllerScreen(runtime = runtime, onBack = { navController.popBackStack() })
            }

            composable(AppRoutes.CORE_INFO) {
                CoreScreen(onBack = { navController.popBackStack() })
            }
        }
    }
}
