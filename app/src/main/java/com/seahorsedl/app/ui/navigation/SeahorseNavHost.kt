package com.seahorsedl.app.ui.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.seahorsedl.app.ui.history.HistoryScreen
import com.seahorsedl.app.ui.home.HomeScreen
import com.seahorsedl.app.ui.playlist.PlaylistScreen
import com.seahorsedl.app.ui.settings.SettingsScreen
import com.seahorsedl.app.ui.tasks.TasksScreen

@Composable
fun SeahorseRoot(
    sharedUrl: String?,
    onSharedUrlConsumed: () -> Unit
) {
    val navController = rememberNavController()

    NavHost(
        navController = navController,
        startDestination = HomeRoute,
        modifier = Modifier.fillMaxSize()
    ) {
        composable<HomeRoute> {
            HomeScreen(
                sharedUrl = sharedUrl,
                onSharedUrlConsumed = onSharedUrlConsumed,
                onOpenTasks = {
                    navController.navigate(TasksRoute) { launchSingleTop = true }
                },
                onOpenHistory = {
                    navController.navigate(HistoryRoute) { launchSingleTop = true }
                },
                onOpenSettings = {
                    navController.navigate(SettingsRoute) { launchSingleTop = true }
                },
                onOpenPlaylist = { url ->
                    navController.navigate(PlaylistRoute(url))
                }
            )
        }

        composable<TasksRoute> {
            TasksScreen(onBack = { navController.popBackStack() })
        }

        composable<PlaylistRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<PlaylistRoute>()
            PlaylistScreen(
                url = route.url,
                onBack = { navController.popBackStack() },
                onOpenTasks = {
                    navController.navigate(TasksRoute) { launchSingleTop = true }
                }
            )
        }

        composable<HistoryRoute> {
            HistoryScreen(onBack = { navController.popBackStack() })
        }

        composable<SettingsRoute> {
            SettingsScreen(onBack = { navController.popBackStack() })
        }
    }
}
