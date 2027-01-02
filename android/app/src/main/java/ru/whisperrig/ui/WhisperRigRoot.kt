package ru.whisperrig.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import ru.whisperrig.AppContainer
import ru.whisperrig.R
import ru.whisperrig.audio.AndroidJarvisAudioPlayer
import ru.whisperrig.audio.AndroidJarvisRecorder
import ru.whisperrig.data.NotificationSection
import ru.whisperrig.notifications.DeepLinkRequest

internal object Routes {
    const val SPLASH = "splash"
    const val LOGIN = "login"
    const val DASHBOARD = "dashboard"
    const val SERVER = "server"
    const val DOCKER = "docker"
    const val DISPATCHER = "dispatcher"
    const val AGENTS = "agents"
    const val LEADS = "leads"
    const val LEAD_DETAIL = "lead/{leadId}"
    const val LEAD_ID_ARG = "leadId"
    const val YOUTRACK = "youtrack"
    const val OPENCODE = "opencode"
    const val JARVIS = "jarvis"
    const val MORE = "more"
    const val SETTINGS = "settings"
    const val NOTIFICATIONS = "notifications"

    const val LEADS_REFRESH_KEY = "leads_refresh"

    val shellRoutes = setOf(
        DASHBOARD, SERVER, DOCKER, DISPATCHER, AGENTS, LEADS, LEAD_DETAIL, YOUTRACK, OPENCODE, JARVIS,
        MORE, SETTINGS, NOTIFICATIONS,
    )
    val mainTabs = setOf(DASHBOARD, YOUTRACK, OPENCODE, SERVER, MORE)
}

internal fun leadDetailRoute(leadId: String): String =
    "lead/" + java.net.URLEncoder.encode(leadId, Charsets.UTF_8.name()).replace("+", "%20")

internal data class NavItem(val route: String, val labelRes: Int, val icon: ImageVector)

internal val bottomItems = listOf(
    NavItem(Routes.DASHBOARD, R.string.nav_dashboard, Icons.Filled.Home),
    NavItem(Routes.YOUTRACK, R.string.nav_youtrack, YouTrackIcon),
    NavItem(Routes.OPENCODE, R.string.nav_opencode, OpenCodeIcon),
    NavItem(Routes.SERVER, R.string.nav_server, Icons.Filled.Build),
    NavItem(Routes.MORE, R.string.nav_more, Icons.Filled.MoreVert),
)

internal val railItems = listOf(
    NavItem(Routes.DASHBOARD, R.string.nav_dashboard, Icons.Filled.Home),
    NavItem(Routes.YOUTRACK, R.string.nav_youtrack, YouTrackIcon),
    NavItem(Routes.OPENCODE, R.string.nav_opencode, OpenCodeIcon),
    NavItem(Routes.SERVER, R.string.nav_server, Icons.Filled.Build),
    NavItem(Routes.DOCKER, R.string.nav_docker, Icons.Filled.Menu),
    NavItem(Routes.DISPATCHER, R.string.nav_dispatcher, Icons.AutoMirrored.Filled.List),
    NavItem(Routes.AGENTS, R.string.nav_agents, Icons.Filled.Menu),
    NavItem(Routes.LEADS, R.string.nav_leads, Icons.Filled.Person),
    NavItem(Routes.JARVIS, R.string.nav_jarvis, JarvisMicIcon),
    NavItem(Routes.NOTIFICATIONS, R.string.nav_notifications, Icons.Filled.Notifications),
    NavItem(Routes.SETTINGS, R.string.nav_settings, Icons.Filled.Settings),
)

/** «Лиды» видны в рельсе только при включённом флаге доступа. */
internal fun visibleRailItems(showLeads: Boolean): List<NavItem> =
    if (showLeads) railItems else railItems.filterNot { it.route == Routes.LEADS }

/** Активный пункт нижнего меню: разделы не из меню (например, «Диспетчер») относятся к «Ещё». */
internal fun bottomBarActiveRoute(currentRoute: String): String =
    if (bottomItems.any { it.route == currentRoute }) currentRoute else Routes.MORE

@Composable
fun WhisperRigRoot(container: AppContainer) {
    val appViewModel: AppViewModel = viewModel(
        factory = SimpleViewModelFactory { AppViewModel(container.authRepository) },
    )
    val session by appViewModel.state.collectAsStateWithLifecycle()
    val deepLink by container.deepLinks.request.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: Routes.SPLASH
    val loggedIn = session as? AppSessionState.LoggedIn
    val showNav = loggedIn != null && currentRoute in Routes.shellRoutes

    fun navigateTo(route: String, popToDashboard: Boolean = false) {
        if (route == currentRoute) return
        if (route == Routes.MORE) {
            // «Ещё» всегда открывает свежий список, а не последний вложенный раздел.
            navController.navigate(Routes.MORE) {
                popUpTo(Routes.DASHBOARD) { inclusive = false }
                launchSingleTop = true
                restoreState = false
            }
            return
        }
        navController.navigate(route) {
            launchSingleTop = true
            if (route in Routes.mainTabs || popToDashboard) {
                popUpTo(Routes.DASHBOARD) { saveState = route in Routes.mainTabs }
                restoreState = route in Routes.mainTabs
            }
        }
    }

    fun endSessionFromScreen() {
        container.deepLinks.consume()
        Routes.shellRoutes.forEach { route -> navController.clearBackStack(route) }
        appViewModel.onSessionEnded()
        navController.navigate(Routes.LOGIN) {
            popUpTo(Routes.DASHBOARD) { inclusive = true }
            launchSingleTop = true
        }
    }

    LaunchedEffect(session) {
        when (session) {
            is AppSessionState.LoggedIn -> container.notificationController.ensureStarted()
            AppSessionState.LoggedOut -> container.notificationController.onSessionEnded()
            AppSessionState.Loading -> Unit
        }
    }
    LaunchedEffect(session, deepLink, currentRoute) {
        val request = deepLink
        if (session is AppSessionState.LoggedIn && request != null) {
            if (currentRoute == Routes.SPLASH || currentRoute == Routes.LOGIN) {
                return@LaunchedEffect
            }
            when (request.section) {
                NotificationSection.SERVER -> {
                    container.deepLinks.consume()
                    navigateTo(Routes.SERVER)
                }
                NotificationSection.DOCKER -> {
                    container.deepLinks.consume()
                    navigateTo(Routes.DOCKER, popToDashboard = true)
                }
                NotificationSection.DISPATCHER -> {
                    container.deepLinks.consume()
                    navigateTo(Routes.DISPATCHER, popToDashboard = true)
                }
                NotificationSection.YOUTRACK -> {
                    container.deepLinks.consume()
                    navigateTo(Routes.YOUTRACK)
                }
                NotificationSection.OPENCODE -> {
                    container.deepLinks.consume()
                    navigateTo(Routes.OPENCODE)
                }
                NotificationSection.JARVIS -> {
                    container.deepLinks.consume()
                    navigateTo(Routes.JARVIS, popToDashboard = true)
                }
                else -> {
                    if (request.section == NotificationSection.DASHBOARD) container.deepLinks.consume()
                    if (currentRoute != Routes.DASHBOARD) {
                        if (!navController.popBackStack(Routes.DASHBOARD, inclusive = false)) {
                            navigateTo(Routes.DASHBOARD)
                        }
                    }
                }
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wide = maxWidth >= 840.dp
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            // ScaffoldDefaults.contentWindowInsets включают statusBars и displayCutout,
            // поэтому верхняя панель не уходит под статус-бар и в ландшафте.
            contentWindowInsets = if (showNav) {
                ScaffoldDefaults.contentWindowInsets
            } else {
                WindowInsets(0, 0, 0, 0)
            },
            bottomBar = {
                if (showNav && !wide) {
                    AppBottomBar(
                        currentRoute = currentRoute,
                        onNavigate = { route -> navigateTo(route) },
                    )
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (showNav && wide) {
                    AppNavigationRail(
                        currentRoute = currentRoute,
                        showLeads = loggedIn?.leadsAccess == true,
                        onNavigate = { route -> navigateTo(route) },
                    )
                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    AppNavHost(
                        navController = navController,
                        container = container,
                        appViewModel = appViewModel,
                        session = session,
                        deepLink = deepLink,
                        wide = wide,
                        onSessionEnded = { endSessionFromScreen() },
                    )
                }
            }
        }
    }
}

@Composable
private fun AppBottomBar(currentRoute: String, onNavigate: (String) -> Unit) {
    val activeRoute = bottomBarActiveRoute(currentRoute)
    // При крупном шрифте подписи пяти пунктов не помещаются по ширине и обрезаются снизу,
    // поэтому остаются иконки, а название пункта уходит в contentDescription для TalkBack.
    val largeFont = isLargeFont()
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        bottomItems.forEach { item ->
            val label = stringResource(item.labelRes)
            NavigationBarItem(
                selected = item.route == activeRoute,
                onClick = { onNavigate(item.route) },
                icon = {
                    Icon(
                        item.icon,
                        contentDescription = if (largeFont) label else null,
                    )
                },
                label = if (largeFont) {
                    null
                } else {
                    { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                },
                alwaysShowLabel = true,
            )
        }
    }
}

@Composable
private fun AppNavigationRail(currentRoute: String, showLeads: Boolean, onNavigate: (String) -> Unit) {
    // Ширина шире стандартных 80 dp, чтобы длинные подписи вроде «Уведомления» не упирались в края.
    // При крупном шрифте подписи рельса скрываются, как в нижнем меню: название остаётся в contentDescription.
    val largeFont = isLargeFont()
    NavigationRail(
        modifier = Modifier.width(96.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        visibleRailItems(showLeads).forEach { item ->
            val label = stringResource(item.labelRes)
            NavigationRailItem(
                selected = item.route == currentRoute,
                onClick = { onNavigate(item.route) },
                icon = { Icon(item.icon, contentDescription = if (largeFont) label else null) },
                label = if (largeFont) {
                    null
                } else {
                    { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                },
                alwaysShowLabel = true,
            )
        }
    }
}

@Composable
private fun AppNavHost(
    navController: NavHostController,
    container: AppContainer,
    appViewModel: AppViewModel,
    session: AppSessionState,
    deepLink: DeepLinkRequest?,
    wide: Boolean,
    onSessionEnded: () -> Unit,
) {
    NavHost(navController = navController, startDestination = Routes.SPLASH) {
        composable(Routes.SPLASH) {
            SplashScreen()
            LaunchedEffect(session) {
                when (session) {
                    AppSessionState.Loading -> Unit
                    AppSessionState.LoggedOut -> navController.navigate(Routes.LOGIN) {
                        popUpTo(Routes.SPLASH) { inclusive = true }
                    }
                    is AppSessionState.LoggedIn -> navController.navigate(Routes.DASHBOARD) {
                        popUpTo(Routes.SPLASH) { inclusive = true }
                    }
                }
            }
        }
        composable(Routes.LOGIN) {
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
                    navController.navigate(Routes.DASHBOARD) {
                        popUpTo(Routes.LOGIN) { inclusive = true }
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
        composable(Routes.DASHBOARD) {
            val loggedIn = session as? AppSessionState.LoggedIn ?: return@composable
            val dashboardViewModel: DashboardViewModel = viewModel(
                factory = SimpleViewModelFactory {
                    DashboardViewModel(
                        container.dashboardRepository,
                        container.authRepository,
                        container.notificationDelivery,
                        container.callController::onCallState,
                    )
                },
            )
            val state by dashboardViewModel.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.sessionEnded) {
                if (state.sessionEnded) {
                    dashboardViewModel.consumeSessionEnded()
                    onSessionEnded()
                }
            }
            DashboardScreen(
                state = state,
                username = loggedIn.user.username,
                highlightSection = deepLink?.section,
                onHighlightSectionConsumed = container.deepLinks::consume,
                onOpenNotifications = { navController.navigate(Routes.NOTIFICATIONS) { launchSingleTop = true } },
                onStart = dashboardViewModel::start,
                onRefresh = dashboardViewModel::refresh,
                onLogout = dashboardViewModel::logout,
            )
        }
        composable(Routes.NOTIFICATIONS) {
            NotificationSettingsScreen(
                store = container.notificationStore,
                controller = container.notificationController,
                onBack = { navController.popBackStack() },
            )
        }
        composable(Routes.SERVER) {
            val serverViewModel: ServerViewModel = viewModel(
                factory = SimpleViewModelFactory {
                    ServerViewModel(
                        server = container.serverRepository,
                        dashboard = container.dashboardRepository,
                        auth = container.authRepository,
                    )
                },
            )
            val state by serverViewModel.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.sessionEnded) {
                if (state.sessionEnded) {
                    serverViewModel.consumeSessionEnded()
                    onSessionEnded()
                }
            }
            ServerScreen(
                state = state,
                onStart = serverViewModel::start,
                onRefresh = serverViewModel::refresh,
                onSelectLogUnit = serverViewModel::selectLogUnit,
                onSelectLogLines = serverViewModel::selectLogLines,
                onLoadLogs = serverViewModel::loadLogs,
                onOpenAction = serverViewModel::openAction,
                onDismissDialog = serverViewModel::dismissDialog,
                onRequestConfirmation = serverViewModel::requestConfirmation,
                onWordChange = serverViewModel::updateWord,
                onDismissPending = serverViewModel::dismissPending,
                onConfirmAction = serverViewModel::confirmAction,
            )
        }
        composable(Routes.DOCKER) {
            val dockerViewModel: DockerViewModel = viewModel(
                factory = SimpleViewModelFactory {
                    DockerViewModel(container.dockerRepository, container.authRepository)
                },
            )
            val state by dockerViewModel.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.sessionEnded) {
                if (state.sessionEnded) {
                    dockerViewModel.consumeSessionEnded()
                    onSessionEnded()
                }
            }
            DockerScreen(
                state = state,
                onStart = dockerViewModel::start,
                onRefresh = dockerViewModel::refresh,
                onSelectContainer = dockerViewModel::selectContainer,
                onSelectLogLines = dockerViewModel::selectLogLines,
                onLoadLogs = dockerViewModel::loadLogs,
                onOpenAction = dockerViewModel::openAction,
                onDismissDialog = dockerViewModel::dismissDialog,
                onRequestConfirmation = dockerViewModel::requestConfirmation,
                onDismissPending = dockerViewModel::dismissPending,
                onConfirmAction = dockerViewModel::confirmAction,
            )
        }
        composable(Routes.DISPATCHER) {
            val dispatcherViewModel: DispatcherViewModel = viewModel(
                factory = SimpleViewModelFactory {
                    DispatcherViewModel(container.dispatcherRepository, container.authRepository)
                },
            )
            val state by dispatcherViewModel.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.sessionEnded) {
                if (state.sessionEnded) {
                    dispatcherViewModel.consumeSessionEnded()
                    onSessionEnded()
                }
            }
            DispatcherScreen(
                state = state,
                onStart = dispatcherViewModel::start,
                onRefresh = dispatcherViewModel::refresh,
                onOpenAction = dispatcherViewModel::openAction,
                onDismissDialog = dispatcherViewModel::dismissDialog,
                onRequestConfirmation = dispatcherViewModel::requestConfirmation,
                onDismissPending = dispatcherViewModel::dismissPending,
                onConfirmAction = dispatcherViewModel::confirmAction,
                onOpenLog = dispatcherViewModel::openLog,
                onSelectLogLines = dispatcherViewModel::selectLogLines,
                onReloadLog = dispatcherViewModel::reloadLog,
            )
        }
        composable(Routes.YOUTRACK) {
            val youTrackViewModel: YouTrackViewModel = viewModel(
                factory = SimpleViewModelFactory {
                    YouTrackViewModel(container.youTrackRepository, container.authRepository)
                },
            )
            val state by youTrackViewModel.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.sessionEnded) {
                if (state.sessionEnded) {
                    youTrackViewModel.consumeSessionEnded()
                    onSessionEnded()
                }
            }
            YouTrackScreen(
                state = state,
                onStart = youTrackViewModel::start,
                onStopPolling = youTrackViewModel::stopPolling,
                onRefresh = youTrackViewModel::refresh,
                onSelectBoard = youTrackViewModel::selectBoard,
                onSelectMode = youTrackViewModel::selectMode,
                onOpenBoards = youTrackViewModel::openBoards,
                onCloseBoards = youTrackViewModel::closeBoards,
                onToggleCompact = youTrackViewModel::toggleCompact,
                onSelectColumn = youTrackViewModel::selectColumn,
                onSearchInput = youTrackViewModel::updateSearchInput,
                onSearchSubmit = youTrackViewModel::submitSearch,
                onOpenIssue = youTrackViewModel::openIssue,
                onCloseIssue = youTrackViewModel::closeIssue,
                onRetryIssue = youTrackViewModel::retryIssue,
                onDetailStateChange = youTrackViewModel::updateDetailState,
                onDetailAssigneeChange = youTrackViewModel::updateDetailAssignee,
                onSaveIssue = youTrackViewModel::saveIssue,
                onCommentDraftChange = youTrackViewModel::updateCommentDraft,
                onSubmitComment = youTrackViewModel::submitComment,
                onOpenCreate = youTrackViewModel::openCreate,
                onCloseCreate = youTrackViewModel::closeCreate,
                onCreateProjectChange = youTrackViewModel::updateCreateProject,
                onCreateSummaryChange = youTrackViewModel::updateCreateSummary,
                onCreateDescriptionChange = youTrackViewModel::updateCreateDescription,
                onCreateStateChange = youTrackViewModel::updateCreateState,
                onCreateAssigneeChange = youTrackViewModel::updateCreateAssignee,
                onSubmitCreate = youTrackViewModel::submitCreate,
            )
        }
        composable(Routes.OPENCODE) {
            val openCodeViewModel: OpenCodeViewModel = viewModel(
                factory = SimpleViewModelFactory {
                    OpenCodeViewModel(container.openCodeRepository, container.authRepository)
                },
            )
            val state by openCodeViewModel.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.sessionEnded) {
                if (state.sessionEnded) {
                    openCodeViewModel.consumeSessionEnded()
                    onSessionEnded()
                }
            }
            OpenCodeScreen(
                state = state,
                onStart = openCodeViewModel::start,
                onRefresh = openCodeViewModel::refresh,
                onSelectProject = openCodeViewModel::selectProject,
                onSelectSession = openCodeViewModel::selectSession,
                onRetrySessions = openCodeViewModel::retrySessions,
                onRetryMessages = openCodeViewModel::retryMessages,
                onSelectCreateAgent = openCodeViewModel::selectCreateAgent,
                onSelectCreateModel = openCodeViewModel::selectCreateModel,
                onCreateSession = openCodeViewModel::createSession,
                onSelectAgent = openCodeViewModel::selectAgent,
                onSelectModel = openCodeViewModel::selectModel,
                onInputChange = openCodeViewModel::updateInput,
                onAddAttachment = openCodeViewModel::addAttachment,
                onAttachmentError = openCodeViewModel::reportAttachmentError,
                onRemoveAttachment = openCodeViewModel::removeAttachment,
                onSend = openCodeViewModel::sendMessage,
                onInterrupt = openCodeViewModel::interrupt,
                onReplyPermission = openCodeViewModel::replyPermission,
                onToggleSubscription = openCodeViewModel::toggleSubscription,
            )
        }
        composable(Routes.JARVIS) {
            val context = LocalContext.current
            val recorder = remember(context) { AndroidJarvisRecorder(context.applicationContext) }
            val player = remember { AndroidJarvisAudioPlayer() }
            val jarvisViewModel: JarvisViewModel = viewModel(
                factory = SimpleViewModelFactory {
                    JarvisViewModel(
                        repository = container.jarvisRepository,
                        server = container.serverRepository,
                        auth = container.authRepository,
                        recorder = recorder,
                        player = player,
                    )
                },
            )
            val state by jarvisViewModel.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.sessionEnded) {
                if (state.sessionEnded) {
                    jarvisViewModel.consumeSessionEnded()
                    onSessionEnded()
                }
            }
            JarvisScreen(
                state = state,
                onStart = jarvisViewModel::start,
                onRefresh = jarvisViewModel::refresh,
                onOpenServiceAction = jarvisViewModel::openServiceAction,
                onDismissDialog = jarvisViewModel::dismissServiceDialog,
                onRequestConfirmation = jarvisViewModel::requestServiceConfirmation,
                onDismissPending = jarvisViewModel::dismissServicePending,
                onConfirmAction = jarvisViewModel::confirmServiceAction,
                onToggleAlarm = jarvisViewModel::toggleAlarm,
                onTestAlarm = jarvisViewModel::testAlarm,
                onToggleOpenCode = jarvisViewModel::toggleOpenCode,
                onOpenCreateReminder = jarvisViewModel::openCreateReminder,
                onOpenEditReminder = jarvisViewModel::openEditReminder,
                onCloseReminderForm = jarvisViewModel::closeReminderForm,
                onReminderKindChange = jarvisViewModel::updateReminderKind,
                onReminderTextChange = jarvisViewModel::updateReminderText,
                onReminderDueChange = jarvisViewModel::updateReminderDue,
                onSubmitReminder = jarvisViewModel::submitReminder,
                onRequestDeleteReminder = jarvisViewModel::requestDeleteReminder,
                onDismissDeleteReminder = jarvisViewModel::dismissDeleteReminder,
                onConfirmDeleteReminder = jarvisViewModel::confirmDeleteReminder,
                onCommandInputChange = jarvisViewModel::updateCommandInput,
                onSubmitCommand = jarvisViewModel::submitCommand,
                onSynthesizeChange = jarvisViewModel::setSynthesize,
                onStartVoice = jarvisViewModel::startVoice,
                onStopVoice = jarvisViewModel::stopVoice,
                onCancelVoice = jarvisViewModel::cancelVoice,
                onVoicePermissionDenied = jarvisViewModel::reportVoicePermissionDenied,
                onPlayVoiceAnswer = jarvisViewModel::playVoiceAnswer,
            )
        }
        composable(Routes.AGENTS) {
            val loggedIn = session as? AppSessionState.LoggedIn
            val agentsViewModel: AgentsViewModel = viewModel(
                factory = SimpleViewModelFactory {
                    AgentsViewModel(container.agentsRepository)
                },
            )
            val state by agentsViewModel.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.sessionEnded) {
                if (state.sessionEnded) {
                    agentsViewModel.consumeSessionEnded()
                    onSessionEnded()
                }
            }
            AgentsScreen(
                state = state,
                username = loggedIn?.user?.username.orEmpty(),
                onStart = agentsViewModel::start,
                onRefresh = agentsViewModel::refreshOverview,
                onOpenAgent = agentsViewModel::openAgent,
                onOpenSkill = agentsViewModel::openSkill,
                onOpenFile = agentsViewModel::openFile,
                onBack = agentsViewModel::goBack,
                onRetryDetail = agentsViewModel::retryDetail,
            )
        }
        composable(Routes.LEADS) { backStackEntry ->
            val leadsViewModel: LeadsViewModel = viewModel(
                factory = SimpleViewModelFactory {
                    LeadsViewModel(container.leadsRepository, container.authRepository)
                },
            )
            val state by leadsViewModel.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.sessionEnded) {
                if (state.sessionEnded) {
                    leadsViewModel.consumeSessionEnded()
                    onSessionEnded()
                }
            }
            val refreshFlag by backStackEntry.savedStateHandle
                .getStateFlow(Routes.LEADS_REFRESH_KEY, false)
                .collectAsStateWithLifecycle()
            LaunchedEffect(refreshFlag) {
                if (refreshFlag) {
                    backStackEntry.savedStateHandle[Routes.LEADS_REFRESH_KEY] = false
                    leadsViewModel.refresh()
                }
            }
            LeadsScreen(
                state = state,
                wide = wide,
                onStart = leadsViewModel::start,
                onRefresh = leadsViewModel::refresh,
                onViewModeChange = leadsViewModel::setViewMode,
                onStatusFilterChange = leadsViewModel::selectStatusFilter,
                onPeriodChange = leadsViewModel::selectPeriod,
                onSearchInputChange = leadsViewModel::onSearchInputChange,
                onSearchSubmit = leadsViewModel::submitSearch,
                onMatchChange = leadsViewModel::selectMatch,
                onLoadMore = leadsViewModel::loadMore,
                onLoadMoreColumn = leadsViewModel::loadMoreColumn,
                onUpdateStatus = leadsViewModel::updateStatus,
                onRetryTelegram = leadsViewModel::retryTelegram,
                onDismissNotice = leadsViewModel::clearNotice,
                onOpenLead = { leadId ->
                    navController.navigate(leadDetailRoute(leadId)) { launchSingleTop = true }
                },
            )
        }
        composable(Routes.LEAD_DETAIL) { backStackEntry ->
            val leadId = backStackEntry.arguments?.getString(Routes.LEAD_ID_ARG).orEmpty()
            val detailViewModel: LeadDetailViewModel = viewModel(
                factory = SimpleViewModelFactory {
                    LeadDetailViewModel(container.leadsRepository, container.authRepository)
                },
            )
            val state by detailViewModel.state.collectAsStateWithLifecycle()
            LaunchedEffect(leadId) { detailViewModel.start(leadId) }
            LaunchedEffect(state.sessionEnded) {
                if (state.sessionEnded) {
                    detailViewModel.consumeSessionEnded()
                    onSessionEnded()
                }
            }
            LeadDetailScreen(
                state = state,
                onBack = { navController.popBackStack() },
                onReload = detailViewModel::retryLoad,
                onNameChange = detailViewModel::onNameChange,
                onMessengerChange = detailViewModel::onMessengerChange,
                onContactChange = detailViewModel::onContactChange,
                onBusinessAreaChange = detailViewModel::onBusinessAreaChange,
                onRequestTextChange = detailViewModel::onRequestTextChange,
                onStatusChange = detailViewModel::onStatusChange,
                onSave = detailViewModel::save,
                onNoteDraftChange = detailViewModel::onNoteDraftChange,
                onAddNote = detailViewModel::addNote,
                onStartEditNote = detailViewModel::startEditNote,
                onNoteEditTextChange = detailViewModel::onNoteEditTextChange,
                onCancelEditNote = detailViewModel::cancelEditNote,
                onSaveNote = detailViewModel::saveNote,
                onDeleteNote = detailViewModel::deleteNote,
                onRetryTelegram = detailViewModel::retryTelegram,
                onDeleteLead = detailViewModel::deleteLead,
                onDismissNotice = detailViewModel::clearNotice,
                onDismissNoteNotice = detailViewModel::clearNoteNotice,
                onLeadDeleted = {
                    navController.previousBackStackEntry
                        ?.savedStateHandle
                        ?.set(Routes.LEADS_REFRESH_KEY, true)
                    navController.popBackStack()
                },
            )
        }
        composable(Routes.MORE) {
            val loggedIn = session as? AppSessionState.LoggedIn
            MoreScreen(
                onOpenDispatcher = { navController.navigate(Routes.DISPATCHER) { launchSingleTop = true } },
                onOpenAgents = { navController.navigate(Routes.AGENTS) { launchSingleTop = true } },
                onOpenJarvis = { navController.navigate(Routes.JARVIS) { launchSingleTop = true } },
                onOpenDocker = { navController.navigate(Routes.DOCKER) { launchSingleTop = true } },
                onOpenNotifications = { navController.navigate(Routes.NOTIFICATIONS) { launchSingleTop = true } },
                onOpenSettings = { navController.navigate(Routes.SETTINGS) { launchSingleTop = true } },
                showLeads = loggedIn?.leadsAccess == true,
                onOpenLeads = { navController.navigate(Routes.LEADS) { launchSingleTop = true } },
            )
        }
        composable(Routes.SETTINGS) {
            val loggedIn = session as? AppSessionState.LoggedIn ?: return@composable
            val themeMode by container.themeController.mode.collectAsStateWithLifecycle()
            val settingsViewModel: SettingsViewModel = viewModel(
                factory = SimpleViewModelFactory {
                    SettingsViewModel(container.settingsRepository, container.authRepository)
                },
            )
            val state by settingsViewModel.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.sessionEnded) {
                if (state.sessionEnded) {
                    settingsViewModel.consumeSessionEnded()
                    onSessionEnded()
                }
            }
            SettingsScreen(
                state = state,
                username = loggedIn.user.username,
                onStart = settingsViewModel::start,
                onRefresh = settingsViewModel::refresh,
                onCategoryChange = settingsViewModel::setCategory,
                onQuietEnabledChange = settingsViewModel::setQuietEnabled,
                onQuietStartChange = settingsViewModel::setQuietStart,
                onQuietEndChange = settingsViewModel::setQuietEnd,
                onSaveQuietHours = settingsViewModel::saveQuietHours,
                onRequestRevoke = settingsViewModel::requestRevoke,
                onCancelRevoke = settingsViewModel::cancelRevoke,
                onConfirmRevoke = settingsViewModel::confirmRevoke,
                onOpenNotifications = {
                    navController.navigate(Routes.NOTIFICATIONS) { launchSingleTop = true }
                },
                themeMode = themeMode,
                onThemeModeChange = container.themeController::setMode,
                onLogout = settingsViewModel::logout,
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
