package com.example.npuagent.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController

sealed class Screen(val route: String, val label: String) {
    data object Chat : Screen("chat", "Chat")
    data object Terminal : Screen("terminal", "Terminal")
    data object Settings : Screen("settings", "Settings")
}

private val screens = listOf(Screen.Chat, Screen.Terminal, Screen.Settings)

@Composable
fun MainScreen(
    mainViewModel: MainViewModel = viewModel(),
    settingsViewModel: SettingsViewModel = viewModel()
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    Scaffold(
        bottomBar = {
            NavigationBar {
                screens.forEach { screen ->
                    NavigationBarItem(
                        icon = {
                            when (screen) {
                                Screen.Chat -> Icon(
                                    imageVector = Icons.Filled.Email,
                                    contentDescription = screen.label
                                )
                                Screen.Terminal -> Icon(
                                    imageVector = Icons.Filled.Build,
                                    contentDescription = screen.label
                                )
                                Screen.Settings -> Icon(
                                    imageVector = Icons.Filled.Settings,
                                    contentDescription = screen.label
                                )
                            }
                        },
                        label = { Text(screen.label) },
                        selected = currentDestination?.hierarchy?.any {
                            it.route == screen.route
                        } == true,
                        onClick = {
                            navController.navigate(screen.route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    )
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Screen.Chat.route,
            modifier = Modifier.padding(innerPadding)
        ) {
            composable(Screen.Chat.route) {
                ChatScreen(controller = mainViewModel.agentController)
            }
            composable(Screen.Terminal.route) {
                TerminalScreen(ptySession = mainViewModel.ptySession)
            }
            composable(Screen.Settings.route) {
                SettingsScreen(
                    viewModel = settingsViewModel,
                    onStartAgent = { mainViewModel.initializeAgent(settingsViewModel) },
                    onStopAgent = { mainViewModel.stopAgent() },
                    isAgentInitialized = mainViewModel.isInitialized,
                    downloadProgressState = mainViewModel.downloadProgress,
                    initErrorState = mainViewModel.initError
                )
            }
        }
    }
}
