package com.safepath.app.presentation.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.safepath.app.presentation.dashboard.ParentDashboardScreen
import com.safepath.app.presentation.setup.ChildSetupScreen

@Composable
fun SafePathNavGraph() {
    val navController = rememberNavController()
    NavHost(navController = navController, startDestination = "child_setup") {
        composable("child_setup") {
            ChildSetupScreen(onOpenDashboard = { navController.navigate("parent_dashboard") })
        }
        composable("parent_dashboard") {
            ParentDashboardScreen(onBackToSetup = { navController.popBackStack() })
        }
    }
}
