package com.bluechat.di

import com.bluechat.domain.notification.NotificationReplies

import com.bluechat.data.ble.KableCentralController
import com.bluechat.data.db.ChatDatabase
import com.bluechat.data.db.createDatabase
import com.bluechat.data.repository.ChatRepositoryImpl
import com.bluechat.data.repository.ContactRepositoryImpl
import com.bluechat.data.repository.ConversationDirectoryImpl
import com.bluechat.data.repository.ConversationRepositoryImpl
import com.bluechat.data.repository.MessageQueueRepositoryImpl
import com.bluechat.data.repository.PeerDirectoryImpl
import com.bluechat.domain.messaging.IncomingMessageCoordinator
import com.bluechat.domain.messaging.MessageSender
import com.bluechat.domain.messaging.MessageIntake
import com.bluechat.domain.notification.ConversationVisibility
import com.bluechat.domain.presence.PresenceTracker
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.ChatRepository
import com.bluechat.domain.repository.ContactRepository
import com.bluechat.data.conversation.GroupRelayStore
import com.bluechat.data.conversation.GroupReadTally
import com.bluechat.domain.conversation.GroupAudience
import com.bluechat.domain.conversation.GroupInvites
import com.bluechat.domain.conversation.TopicNames
import com.bluechat.domain.repository.ConversationDirectory
import com.bluechat.domain.repository.ConversationRepository
import com.bluechat.domain.repository.MessageQueueRepository
import com.bluechat.domain.repository.PeerDirectory
import com.bluechat.domain.session.BleSessionMonitor
import com.bluechat.data.interaction.InteractionStoreImpl
import com.bluechat.domain.group.GroupLeaving
import com.bluechat.domain.interaction.InteractionSender
import com.bluechat.domain.interaction.InteractionStore
import com.bluechat.presentation.chat.ChatViewModel
import com.bluechat.presentation.contacts.ContactsViewModel
import com.bluechat.presentation.group.AddMembersViewModel
import com.bluechat.presentation.group.NewGroupViewModel
import com.bluechat.presentation.topic.NewTopicViewModel
import com.bluechat.presentation.conversations.ConversationsViewModel
import com.bluechat.presentation.device.DeviceViewModel
import com.bluechat.presentation.navigation.ConversationDeepLinks
import com.bluechat.presentation.server.BroadcastChatViewModel
import com.bluechat.presentation.server.ServerViewModel
import com.bluechat.presentation.settings.SettingsViewModel
import com.bluechat.data.backup.BackupServiceImpl
import com.bluechat.data.identity.KeyPairIdentity
import com.bluechat.domain.backup.BackupService
import com.bluechat.presentation.backup.BackupViewModel
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.identity.RunningIdentity
import org.koin.core.module.dsl.singleOf
import org.koin.core.module.dsl.viewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.bind
import org.koin.dsl.module

val sharedModule = module {
    single { createDatabase(get()) }
    single { get<ChatDatabase>().chatMessageDao() }
    single { get<ChatDatabase>().pendingMessageDao() }
    single { get<ChatDatabase>().contactDao() }
    single { get<ChatDatabase>().conversationDao() }
    singleOf(::ChatRepositoryImpl) bind ChatRepository::class
    singleOf(::ContactRepositoryImpl) bind ContactRepository::class
    singleOf(::ConversationRepositoryImpl) bind ConversationRepository::class
    singleOf(::MessageQueueRepositoryImpl) bind MessageQueueRepository::class
    singleOf(::PeerDirectoryImpl) bind PeerDirectory::class
    singleOf(::ConversationDirectoryImpl) bind ConversationDirectory::class
    // M4: the relay's policy, handed to whichever peripheral server this platform binds.
    singleOf(::GroupAudience)
    singleOf(::GroupReadTally)
    singleOf(::GroupInvites)
    singleOf(::TopicNames)
    single { get<ChatDatabase>().groupRelayDao() }
    single { get<ChatDatabase>().interactionEventDao() }
    single { get<ChatDatabase>().groupReadDao() }
    singleOf(::GroupRelayStore)
    single { KableCentralController(get(), get(), get()) } bind BleController::class
    // M3: this install's key pair, from the platform's IdentityKeyStore, created on first use.
    single<LocalIdentity> { KeyPairIdentity.loadOrCreate(get()) }
    singleOf(::RunningIdentity)
    // M5: moving that key, and optionally the history, to another phone.
    single<BackupService> { BackupServiceImpl(get(), get(), get(), get(), get(), get(), get()) }
    // Spelled out, like the coordinator above: viewModelOf would also try to resolve the
    // dispatcher, which has a default and no binding.
    viewModel { BackupViewModel(get(), get()) }
    // Spelled out: singleOf would also try to inject the test-only `scope` parameter.
    single {
        IncomingMessageCoordinator(
            server = get(),
            bleController = get(),
            chatRepository = get(),
            peerDirectory = get(),
            messageNotifier = get(),
            conversationRepository = get(),
            conversationVisibility = get(),
            conversationDirectory = get(),
            groupReads = get(),
            groupInvites = get(),
            interactions = get(),
            identity = get(),
        )
    } bind MessageIntake::class
    single<InteractionStore> { InteractionStoreImpl(get()) }
    singleOf(::InteractionSender)
    singleOf(::GroupLeaving)
    singleOf(::ConversationVisibility)
    // Spelled out: singleOf would also try to inject the clock and tick parameters.
    single { PresenceTracker(bleController = get(), server = get(), contactRepository = get()) }
    singleOf(::ConversationDeepLinks)
    singleOf(::MessageSender)
    single { NotificationReplies(get(), get(), get<RunningIdentity>().replaced) }
    singleOf(::BleSessionMonitor)

    viewModelOf(::ContactsViewModel)
    viewModelOf(::NewGroupViewModel)
    viewModelOf(::NewTopicViewModel)
    // The group whose membership is being added to (M4 §4.3), by id.
    viewModel { params -> AddMembersViewModel(params.get(), get(), get(), get()) }
    viewModelOf(::ConversationsViewModel)
    viewModelOf(::DeviceViewModel)
    // The second parameter, the topic (M2), is null for a direct chat: read it by position,
    // since Koin's typed lookup cannot tell two String parameters apart.
    viewModel { params ->
        ChatViewModel(
            params[0], get(), get(), get(), get(), get(), get(),
            topicId = params.values.getOrNull(1) as String?,
            conversationDirectory = get(),
            radio = get(),
            sender = get(),
            interactions = get(),
            interactionSender = get(),
            identity = get(),
            groupLeaving = get(),
        )
    }
    viewModelOf(::ServerViewModel)
    viewModelOf(::BroadcastChatViewModel)
    viewModelOf(::SettingsViewModel)
}
