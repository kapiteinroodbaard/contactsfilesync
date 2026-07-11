package org.jw.contactsfilesync.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.jw.contactsfilesync.AppContainer
import org.jw.contactsfilesync.ContactsFileSyncApp
import org.jw.contactsfilesync.ui.conflicts.ConflictsScreen
import org.jw.contactsfilesync.ui.history.HistoryScreen
import org.jw.contactsfilesync.ui.home.HomeScreen
import org.jw.contactsfilesync.ui.onboarding.OnboardingScreen
import org.jw.contactsfilesync.ui.settings.SettingsScreen

object Routes {
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val SETTINGS = "settings"
    const val CONFLICTS = "conflicts"
    const val HISTORY = "history"
}

@Composable
fun rememberContainer(): AppContainer {
    val context = LocalContext.current
    return remember { (context.applicationContext as ContactsFileSyncApp).container }
}

@Composable
fun App() {
    val container = rememberContainer()
    val navController = rememberNavController()

    val onboardingComplete by produceState<Boolean?>(initialValue = null, container) {
        container.settings.onboardingComplete.collect { value = it }
    }

    when (onboardingComplete) {
        null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        else -> {
            val start = if (onboardingComplete == true) Routes.HOME else Routes.ONBOARDING
            NavHost(navController = navController, startDestination = start) {
                composable(Routes.ONBOARDING) {
                    OnboardingScreen(
                        container = container,
                        onFinished = {
                            navController.navigate(Routes.HOME) {
                                popUpTo(Routes.ONBOARDING) { inclusive = true }
                            }
                        },
                    )
                }
                composable(Routes.HOME) {
                    HomeScreen(
                        container = container,
                        onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                        onOpenConflicts = { navController.navigate(Routes.CONFLICTS) },
                        onOpenHistory = { navController.navigate(Routes.HISTORY) },
                    )
                }
                composable(Routes.SETTINGS) {
                    SettingsScreen(container = container, onBack = { navController.popBackStack() })
                }
                composable(Routes.CONFLICTS) {
                    ConflictsScreen(container = container, onBack = { navController.popBackStack() })
                }
                composable(Routes.HISTORY) {
                    HistoryScreen(container = container, onBack = { navController.popBackStack() })
                }
            }
        }
    }
}
