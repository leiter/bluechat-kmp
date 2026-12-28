package com.bluechat

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.savedstate.read
import com.bluechat.domain.model.Conversation
import com.bluechat.domain.identity.RunningIdentity
import com.bluechat.domain.repository.AppRestarter
import com.bluechat.domain.repository.ThemePreference
import com.bluechat.presentation.chat.ChatScreen
import com.bluechat.presentation.chat.ChatViewModel
import com.bluechat.presentation.contacts.ContactsScreen
import com.bluechat.presentation.group.AddMembersScreen
import com.bluechat.presentation.group.AddMembersViewModel
import com.bluechat.presentation.group.NewGroupScreen
import com.bluechat.presentation.topic.NewTopicScreen
import com.bluechat.presentation.group.NewGroupViewModel
import com.bluechat.presentation.topic.NewTopicViewModel
import com.bluechat.presentation.contacts.ContactsViewModel
import com.bluechat.presentation.conversations.ConversationsScreen
import com.bluechat.presentation.conversations.ConversationsUiState
import com.bluechat.presentation.conversations.ConversationsViewModel
import com.bluechat.presentation.conversations.NoChatOpen
import com.bluechat.presentation.device.DeviceScreen
import com.bluechat.presentation.device.DeviceViewModel
import com.bluechat.presentation.navigation.ConversationDeepLinks
import com.bluechat.presentation.navigation.Routes
import com.bluechat.presentation.server.BroadcastChatViewModel
import com.bluechat.presentation.server.ServerScreen
import com.bluechat.presentation.server.ServerViewModel
import com.bluechat.presentation.backup.BackupScreen
import com.bluechat.presentation.backup.BackupViewModel
import com.bluechat.presentation.backup.StartOverScreen
import com.bluechat.presentation.backup.rememberFilePicker
import com.bluechat.presentation.backup.rememberFileSaver
import com.bluechat.presentation.settings.SettingsScreen
import com.bluechat.presentation.settings.SettingsViewModel
import com.bluechat.ui.modifier.clearFocusOnTap
import com.bluechat.ui.theme.BluechatTheme
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/** From this width on, the chat list stays on the left and everything else opens beside it. */
private val TWO_PANE_MIN_WIDTH = 700.dp

@Composable
fun App() {
    val settingsViewModel = koinViewModel<SettingsViewModel>()
    val settingsState by settingsViewModel.state.collectAsStateWithLifecycle()

    val darkTheme = when (settingsState.themePreference) {
        ThemePreference.System -> isSystemInDarkTheme()
        ThemePreference.Light -> false
        ThemePreference.Dark -> true
    }

    BluechatTheme(darkTheme = darkTheme) {
        // After an import or a removal nothing else may be on screen, on a phone or beside it
        // in the other pane, until the app has started over with the key now stored (M5).
        val running = koinInject<RunningIdentity>()
        val restarter = koinInject<AppRestarter>()
        val replaced by running.replaced.collectAsStateWithLifecycle()
        replaced?.let {
            Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                StartOverScreen(it, canRestart = restarter.canRestart, onRestart = restarter::restart)
            }
            return@BluechatTheme
        }

        val navController = rememberNavController()
        val deepLinks = koinInject<ConversationDeepLinks>()
        val pendingDeepLink by deepLinks.pending.collectAsStateWithLifecycle()

        // Hoisted out of the NavHost: on a wide screen the list is not a destination but a
        // pane beside them all, and it has to be the same list (archive view, dismissed
        // error) when the window narrows and it becomes the start destination again.
        val conversationsViewModel = koinViewModel<ConversationsViewModel>()
        val conversationsState by conversationsViewModel.state.collectAsStateWithLifecycle()

        val backStackEntry by navController.currentBackStackEntryAsState()
        val selectedConversationId = backStackEntry?.let { entry ->
            val route = entry.destination.route
            val argument = entry.arguments?.read { getStringOrNull(Routes.CHAT_ARG) }
            val topic = entry.arguments?.read { getStringOrNull(Routes.TOPIC_ARG) }
            Routes.selectedConversationId(route, argument, conversationsState.conversations, topic)
        }

        // Everything opened from the list replaces whatever was open, rather than stacking on
        // it: in two panes the list is always there to choose from. In one pane the list is
        // only visible at the bottom of the stack, so this changes nothing there.
        val showFromList: (String) -> Unit = { route ->
            navController.navigate(route) {
                popUpTo(Routes.CONVERSATIONS)
                launchSingleTop = true
            }
        }
        // A conversation is history, so it opens whether or not the peer is in range. The chat
        // screen reports the live connection state, and the outbox holds anything sent while
        // disconnected. Which screen (client or server role) comes from the contact (#19).
        val openConversation: (Conversation) -> Unit = { conversation ->
            showFromList(Routes.forConversation(conversation, conversationsState.isServerSide(conversation)))
        }

        // E4: a tapped notification first returns to the list, then opens the conversation
        // exactly as a tap in the list would. Waits for the first database read, so a cold
        // start from a notification still finds it.
        LaunchedEffect(pendingDeepLink) {
            if (pendingDeepLink != null) navController.popBackStack(Routes.CONVERSATIONS, inclusive = false)
        }
        LaunchedEffect(pendingDeepLink, conversationsState.isLoaded) {
            val id = pendingDeepLink ?: return@LaunchedEffect
            if (!conversationsState.isLoaded) return@LaunchedEffect
            deepLinks.consume(id)
            conversationsState.conversations.find { it.conversationId == id }?.let(openConversation)
        }

        val conversationsPane: @Composable () -> Unit = {
            ConversationsPane(
                viewModel = conversationsViewModel,
                state = conversationsState,
                selectedConversationId = selectedConversationId,
                onOpen = openConversation,
                onShow = showFromList,
            )
        }

        Surface(
            color = MaterialTheme.colorScheme.background,
            // A tap on the page rather than on something puts the keyboard away: iOS has no
            // other way to dismiss it. Covers every screen and both panes.
            modifier = Modifier.fillMaxSize().clearFocusOnTap(),
        ) {
            BoxWithConstraints {
                val twoPane = maxWidth >= TWO_PANE_MIN_WIDTH
                val listWidth = (maxWidth * 0.4f).coerceIn(300.dp, 400.dp)
                Row {
                    if (twoPane) {
                        Box(Modifier.width(listWidth).fillMaxHeight()) {
                            conversationsPane()
                        }
                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    // The same NavHost, at the same place in the composition, in both layouts:
                    // resizing the window (Split View on an iPad, a foldable) keeps the back
                    // stack. Only what the bottom destination draws changes.
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        AppNavHost(
                            navController = navController,
                            twoPane = twoPane,
                            conversationsPane = conversationsPane,
                            settingsViewModel = settingsViewModel,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationsPane(
    viewModel: ConversationsViewModel,
    state: ConversationsUiState,
    selectedConversationId: String?,
    onOpen: (Conversation) -> Unit,
    onShow: (String) -> Unit,
) {
    // B5: scan for nearby contacts only while the list is on screen. As a destination that is
    // while it is the top of the stack; as a pane, while the app is in the foreground.
    LifecycleResumeEffect(viewModel) {
        viewModel.onVisibilityChanged(true)
        onPauseOrDispose { viewModel.onVisibilityChanged(false) }
    }

    ConversationsScreen(
        state = state,
        onConversationClicked = onOpen,
        onNewChat = { onShow(Routes.DEVICES) },
        onNewGroup = { onShow(Routes.NEW_GROUP) },
        onNewTopic = { onShow(Routes.NEW_TOPIC) },
        onTogglePinned = viewModel::togglePinned,
        onToggleMuted = viewModel::toggleMuted,
        onSetArchived = viewModel::setArchived,
        onDelete = viewModel::delete,
        onToggleShowArchived = viewModel::toggleShowArchived,
        onContacts = { onShow(Routes.CONTACTS) },
        onServerMode = { onShow(Routes.SERVER) },
        onSettingsClicked = { onShow(Routes.SETTINGS) },
        onDismissError = viewModel::dismissError,
        selectedConversationId = selectedConversationId,
    )
}

@Composable
private fun AppNavHost(
    navController: NavHostController,
    twoPane: Boolean,
    conversationsPane: @Composable () -> Unit,
    settingsViewModel: SettingsViewModel,
) {
    // C2: the app opens on conversations, not on a Bluetooth scanner. Finding a device is a
    // deliberate step ("New chat") rather than the first thing the app demands.
    NavHost(navController = navController, startDestination = Routes.CONVERSATIONS) {
        composable(Routes.CONVERSATIONS) {
            if (twoPane) {
                // The list is beside us already; this pane waits for a choice.
                NoChatOpen()
            } else {
                conversationsPane()
            }
        }

        composable(Routes.DEVICES) {
            val viewModel = koinViewModel<DeviceViewModel>()
            val state by viewModel.state.collectAsStateWithLifecycle()

            DeviceScreen(
                state = state,
                onStartScan = viewModel::startScan,
                onStopScan = viewModel::stopScan,
                onDeviceClicked = { deviceId ->
                    viewModel.connectToDevice(deviceId)
                    navController.navigate(Routes.chat(deviceId))
                },
                onToggleFavourite = viewModel::toggleFavourite,
                onStartServer = { navController.navigate(Routes.SERVER) },
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.CHAT, arguments = listOf(topicArgument)) { backStackEntry ->
            val deviceId = backStackEntry.arguments?.read { getStringOrNull(Routes.CHAT_ARG) } ?: return@composable
            val topic = backStackEntry.arguments?.read { getStringOrNull(Routes.TOPIC_ARG) }
            val viewModel = koinViewModel<ChatViewModel>(parameters = { parametersOf(deviceId, topic) })
            val state by viewModel.state.collectAsStateWithLifecycle()
            LifecycleResumeEffect(viewModel) {
                viewModel.onVisibilityChanged(true)
                onPauseOrDispose { viewModel.onVisibilityChanged(false) }
            }

            ChatScreen(
                state = state,
                onSendMessage = viewModel::sendMessage,
                // Shown only where the state says this phone hosts the group (M4 §4.3).
                onAddMembers = { navController.navigate(Routes.addMembers(it)) },
                // M6 §7: a vote can be started in any conversation, not only a group.
                onStartVote = viewModel::startVote,
                onAnswerVote = viewModel::answerVote,
                onCloseVote = viewModel::closeVote,
                // M6: offered only for a group we are a member of -- the ViewModel decides, and
                // a group we host has no such id.
                onLeaveGroup = viewModel::leaveGroup,
                onLeave = {
                    viewModel.disconnect()
                    navController.popBackStack()
                },
                onTextChanged = viewModel::onTextChanged,
                onConnect = viewModel::connect,
                // Disconnected there is nothing to drop, so leaving is only leaving.
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.NEW_GROUP) {
            val viewModel = koinViewModel<NewGroupViewModel>()
            val state by viewModel.state.collectAsStateWithLifecycle()

            // Made, so open it: the group is empty, and a group you cannot see is the whole
            // reason it could not be created from the app before. popUpTo keeps the picker out
            // of the back stack, so Back from the group returns to the list, not to a form
            // whose group already exists.
            LaunchedEffect(state.created) {
                state.created?.let { id ->
                    navController.navigate(Routes.chat(id)) {
                        popUpTo(Routes.CONVERSATIONS)
                    }
                }
            }

            NewGroupScreen(
                state = state,
                onTitleChanged = viewModel::onTitleChanged,
                onToggle = viewModel::onToggle,
                onCreate = viewModel::create,
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.NEW_TOPIC) {
            val viewModel = koinViewModel<NewTopicViewModel>()
            val state by viewModel.state.collectAsStateWithLifecycle()

            // A topic opens on its person's link, told which topic it is -- the same screen
            // the direct chat uses. popUpTo keeps the picker out of the back stack, so Back
            // returns to the list and not to a form whose topic already exists.
            LaunchedEffect(state.created) {
                state.created?.let { made ->
                    navController.navigate(
                        Routes.chat(
                            deviceId = made.peerAddress ?: made.conversationId,
                            topic = made.conversationId,
                        )
                    ) {
                        popUpTo(Routes.CONVERSATIONS)
                    }
                }
            }

            NewTopicScreen(
                state = state,
                onTitleChanged = viewModel::onTitleChanged,
                onSelect = viewModel::onSelect,
                onCreate = viewModel::create,
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.ADD_MEMBERS) { backStackEntry ->
            val groupId = backStackEntry.arguments?.read { getStringOrNull(Routes.GROUP_ARG) }
                ?: return@composable
            val viewModel = koinViewModel<AddMembersViewModel>(parameters = { parametersOf(groupId) })
            val state by viewModel.state.collectAsStateWithLifecycle()

            // Back to the group's chat once they are in. The screen stays open while nothing
            // has been added, so an error has somewhere to be read.
            LaunchedEffect(state.added) {
                state.added?.let { navController.popBackStack() }
            }

            AddMembersScreen(
                state = state,
                onToggle = viewModel::onToggle,
                onAdd = viewModel::add,
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.SERVER) {
            val viewModel = koinViewModel<ServerViewModel>()
            val state by viewModel.state.collectAsStateWithLifecycle()

            ServerScreen(
                state = state,
                onStartServer = viewModel::startServer,
                onStopServer = viewModel::stopServer,
                onClientClicked = { clientId -> navController.navigate(Routes.chat(clientId)) },
                onGroupChatClicked = { navController.navigate(Routes.BROADCAST) },
                // Leaving the screen deliberately does NOT stop the server: the foreground
                // service keeps it advertising in the background. Stopping is an explicit
                // act, via the button here or the notification action.
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.BROADCAST) {
            val viewModel = koinViewModel<BroadcastChatViewModel>()
            val state by viewModel.state.collectAsStateWithLifecycle()

            ChatScreen(
                state = state,
                onSendMessage = viewModel::sendMessage,
                onLeave = { navController.popBackStack() },
                fallbackTitle = "Group chat",
            )
        }

        composable(Routes.CONTACTS) {
            val viewModel = koinViewModel<ContactsViewModel>()
            val state by viewModel.state.collectAsStateWithLifecycle()
            LifecycleResumeEffect(viewModel) {
                viewModel.onVisibilityChanged(true)
                onPauseOrDispose { viewModel.onVisibilityChanged(false) }
            }

            ContactsScreen(
                state = state,
                onQueryChanged = viewModel::onQueryChanged,
                onRename = viewModel::rename,
                onSetBlocked = viewModel::setBlocked,
                onSetFavourite = viewModel::setFavourite,
                onDelete = viewModel::delete,
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.SETTINGS) {
            val settingsState by settingsViewModel.state.collectAsStateWithLifecycle()
            SettingsScreen(
                state = settingsState,
                onDisplayNameChanged = settingsViewModel::updateDisplayName,
                onThemeChanged = settingsViewModel::updateThemePreference,
                onDemoModeChanged = settingsViewModel::setDemoMode,
                onMoveToNewPhone = { navController.navigate(Routes.BACKUP) },
                onBack = { navController.popBackStack() },
            )
        }
        composable(Routes.BACKUP) {
            val backupViewModel = koinViewModel<BackupViewModel>()
            val backupState by backupViewModel.state.collectAsStateWithLifecycle()
            // The file itself is the platform's business: the saver and the picker are the
            // only parts of this that differ between Android and iOS (M5).
            val saver = rememberFileSaver(onSaved = backupViewModel::exportFinished)
            val picker = rememberFilePicker(onPicked = backupViewModel::fileChosen)
            BackupScreen(
                state = backupState,
                onKindChanged = backupViewModel::setKind,
                onPassphraseChanged = backupViewModel::setPassphrase,
                onConfirmationChanged = backupViewModel::setConfirmation,
                onImportPassphraseChanged = backupViewModel::setImportPassphrase,
                onExport = { backupViewModel.export(saver::save) },
                onChooseFile = picker::pick,
                onImport = backupViewModel::import,
                onCancelImport = backupViewModel::cancelImport,
                onDismissMessage = backupViewModel::dismissMessage,
                onAskToRemoveIdentity = backupViewModel::askToRemoveIdentity,
                onConfirmRemoval = backupViewModel::removeIdentity,
                onCancelRemoval = backupViewModel::cancelRemoval,
                onBack = { navController.popBackStack() },
            )
        }
    }
}

/** The optional `?topic=` of the chat routes (M2): absent for the direct chat. */
private val topicArgument = navArgument(Routes.TOPIC_ARG) {
    type = NavType.StringType
    nullable = true
    defaultValue = null
}
