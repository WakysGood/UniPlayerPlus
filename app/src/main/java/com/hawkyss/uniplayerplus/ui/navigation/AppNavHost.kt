package com.hawkyss.uniplayerplus.ui.navigation

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.hawkyss.uniplayerplus.ui.screens.GameSessionScreen
import com.hawkyss.uniplayerplus.ui.screens.HomeScreen
import com.hawkyss.uniplayerplus.ui.screens.RuntimesScreen
import com.hawkyss.uniplayerplus.ui.screens.SettingsScreen
import com.hawkyss.uniplayerplus.ui.screens.SplashScreen

object Routes {
    const val SPLASH = "splash"
    const val HOME = "home"
    const val SETTINGS_PATTERN = "settings?gameId={gameId}"
    const val RUNTIMES = "runtimes"
    const val SESSION_PATTERN = "session/{gameId}"

    fun settings(gameId: String? = null): String {
        return if (gameId.isNullOrBlank()) {
            "settings"
        } else {
            "settings?gameId=${Uri.encode(gameId)}"
        }
    }

    fun session(gameId: String): String {
        return "session/${Uri.encode(gameId)}"
    }
}

@Composable
fun AppNavHost(
    navController: NavHostController = rememberNavController()
) {
    NavHost(
        navController = navController,
        startDestination = Routes.SPLASH
    ) {
        composable(Routes.SPLASH) {
            SplashScreen(
                onContinueToHome = {
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.SPLASH) { inclusive = true }
                        launchSingleTop = true
                    }
                }
            )
        }
        composable(Routes.HOME) {
            HomeScreen(
                onNavigateToSettings = { gameId ->
                    navController.navigate(Routes.settings(gameId))
                },
                onNavigateToRuntimes = {
                    navController.navigate(Routes.RUNTIMES)
                },
                onLaunchGame = { gameId ->
                    if (gameId.isNotBlank()) {
                        navController.navigate(Routes.session(gameId))
                    }
                }
            )
        }
        composable(
            route = Routes.SETTINGS_PATTERN,
            arguments = listOf(
                navArgument("gameId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { backStackEntry ->
            val initialGameId = backStackEntry.arguments?.getString("gameId")
            SettingsScreen(
                initialGameId = initialGameId,
                onNavigateBack = {
                    navController.popBackStack()
                },
                onNavigateToRuntimes = {
                    navController.navigate(Routes.RUNTIMES)
                }
            )
        }
        composable(Routes.RUNTIMES) {
            RuntimesScreen(
                onNavigateBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(
            route = Routes.SESSION_PATTERN,
            arguments = listOf(
                navArgument("gameId") {
                    type = NavType.StringType
                }
            )
        ) { backStackEntry ->
            val gameId = backStackEntry.arguments?.getString("gameId").orEmpty()
            GameSessionScreen(
                gameId = gameId,
                onNavigateBack = {
                    navController.popBackStack()
                },
                onNavigateToRuntimes = {
                    navController.navigate(Routes.RUNTIMES)
                }
            )
        }
    }
}
