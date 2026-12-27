package ru.whisperrig.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import ru.whisperrig.AppContainer
import ru.whisperrig.R

@Composable
fun WhisperRigRoot(container: AppContainer) {
    val appViewModel: AppViewModel = viewModel(
        factory = SimpleViewModelFactory { AppViewModel(container.authRepository) },
    )
    val session by appViewModel.state.collectAsStateWithLifecycle()
    val deepLink by container.deepLinks.request.collectAsStateWithLifecycle()
    val navController = rememberNavController()

    LaunchedEffect(session) {
        when (session) {
            is AppSessionState.LoggedIn -> container.notificationController.ensureStarted()
            AppSessionState.LoggedOut -> container.notificationController.onSessionEnded()
            AppSessionState.Loading -> Unit
        }
    }
    LaunchedEffect(session, deepLink) {
        if (session is AppSessionState.LoggedIn && deepLink != null) {
            val route = navController.currentBackStackEntry?.destination?.route
            if (route != null && route != "dashboard" && route != "splash" && route != "login") {
                if (!navController.popBackStack("dashboard", inclusive = false)) {
                    navController.navigate("dashboard") { launchSingleTop = true }
                }
            }
        }
    }

    NavHost(navController = navController, startDestination = "splash") {
        composable("splash") {
            SplashScreen()
            LaunchedEffect(session) {
                when (session) {
                    AppSessionState.Loading -> Unit
                    AppSessionState.LoggedOut -> navController.navigate("login") {
                        popUpTo("splash") { inclusive = true }
                    }
                    is AppSessionState.LoggedIn -> navController.navigate("dashboard") {
                        popUpTo("splash") { inclusive = true }
                    }
                }
            }
        }
        composable("login") {
            val loginViewModel: LoginViewModel = viewModel(
                factory = SimpleViewModelFactory {
                    LoginViewModel(container.authRepository, container.deviceName)
                },
            )
            val state by loginViewModel.state.collectAsStateWithLifecycle()
            val user = state.loggedInUser
            LaunchedEffect(user) {
                if (user != null) {
                    container.notificationController.onLoggedIn()
                    appViewModel.onLoggedIn(user)
                    navController.navigate("dashboard") {
                        popUpTo("login") { inclusive = true }
                    }
                }
            }
            LoginScreen(
                state = state,
                onServerUrlChange = loginViewModel::onServerUrlChange,
                onUsernameChange = loginViewModel::onUsernameChange,
                onPasswordChange = loginViewModel::onPasswordChange,
                onRememberChange = loginViewModel::onRememberDeviceChange,
                onSubmit = loginViewModel::submit,
            )
        }
        composable("dashboard") {
            val loggedIn = session as? AppSessionState.LoggedIn
            if (loggedIn == null) {
                return@composable
            }
            val dashboardViewModel: DashboardViewModel = viewModel(
                factory = SimpleViewModelFactory {
                    DashboardViewModel(container.dashboardRepository, container.authRepository)
                },
            )
            val state by dashboardViewModel.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.sessionEnded) {
                if (state.sessionEnded) {
                    dashboardViewModel.consumeSessionEnded()
                    appViewModel.onSessionEnded()
                    navController.navigate("login") {
                        popUpTo("dashboard") { inclusive = true }
                    }
                }
            }
            DashboardScreen(
                state = state,
                username = loggedIn.user.username,
                highlightSection = deepLink?.section,
                onHighlightSectionConsumed = container.deepLinks::consume,
                onOpenNotifications = { navController.navigate("notifications") },
                onStart = dashboardViewModel::start,
                onRefresh = dashboardViewModel::refresh,
                onLogout = dashboardViewModel::logout,
            )
        }
        composable("notifications") {
            NotificationSettingsScreen(
                store = container.notificationStore,
                controller = container.notificationController,
                onBack = { navController.popBackStack() },
            )
        }
    }
}

@Composable
private fun SplashScreen() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            CircularProgressIndicator(modifier = Modifier.padding(top = 16.dp))
        }
    }
}
