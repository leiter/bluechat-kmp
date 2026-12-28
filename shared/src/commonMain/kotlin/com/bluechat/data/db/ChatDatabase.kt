package com.bluechat.data.db

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor

/**
 * SCHEMA POLICY (decided 2026-11-17): there are no migrations.
 *
 * A schema change is a version bump and nothing else. Room drops every table and recreates
 * the database empty -- see [createDatabase]. Tests seed whatever preconditions they need.
 *
 * This is only defensible because the only two installs in existence are the test phones,
 * which get `pm clear` routinely anyway. The migration chain this replaced (five hand-written
 * `Migration` objects, v1 through v6) protected nobody, and was already partly fiction: Room
 * had never exported schemas 3 or 4, so two of its links were unvalidated. It also cost real
 * work during the Phase 9 merge, where two branches independently claimed version 3.
 *
 * Before this app is handed to anyone outside those two phones, the then-current schema must
 * be snapshotted as v1 and a genuine chain started from it. That is a release gate.
 */
@Database(
    entities = [
        ChatMessageEntity::class,
        PendingMessageEntity::class,
        ContactEntity::class,
        ConversationEntity::class,
        ConversationMemberEntity::class,
        GroupRelayEntity::class,
        GroupReadEntity::class,
        InteractionEventEntity::class,
    ],
    // 7: B1. `peers` grew into `contacts` and `favorite_devices` was dropped into it.
    // 8: C1. `conversations`, holding only per-conversation flags.
    // 9: #19. `contacts.lastReachedAsServer`, so the chat list knows which role can reach a
    //    peer without guessing from who is connected at the time.
    // 10: M1. `contacts.protocolVersion` and `contacts.capabilities`, what a peer can receive.
    // 11: M2. `chat_messages` and `pending_messages` keyed on `conversationId` (was `deviceId`),
    //     `chat_messages.senderId`, `conversations.kind/title/ownerId/createdAt`, and
    //     `conversation_members`, for topics.
    // 12: M3. No table changed: peer ids became public keys, and the bump wipes every contact
    //     and conversation still keyed on a pre-M3 UUID, which would otherwise linger beside the
    //     same person's new, verified contact.
    // 13: M4. `group_relay`, what a group's host holds for a member that was away (D3). The
    //     author's envelope is kept whole, because its signature covers fields `chat_messages`
    //     does not keep -- `sentAt` is the author's clock, `timestamp` is our arrival time.
    // 14: M4. `conversations.syncedUpTo`, the author's clock on the newest group message we
    //     hold, which is what a member's catch-up asks the host for (D3).
    // 15: M4. `group_read`, who has read which group message, which only a host writes; and
    //     `chat_messages.groupReaders/groupMembers`, the count a host sends the author back.
    // 16: M6. `interaction_events`, one append-only log for every interaction kind (§7). A
    // 17: M6. `conversations.leftAt`, so a group can be left without losing its history.
    // 18: M6. `conversation_members.joinedAt`, so a member added later is not given what was
    //     said before they were in the group.
    //     voter changing their mind writes a second answer rather than updating the first:
    //     state is a pure function of the events, so nothing in this table is ever rewritten.
    // No migrations -- see the schema policy above.
    version = 18,
)
@ConstructedBy(ChatDatabaseConstructor::class)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun chatMessageDao(): ChatMessageDao
    abstract fun pendingMessageDao(): PendingMessageDao
    abstract fun contactDao(): ContactDao
    abstract fun conversationDao(): ConversationDao
    abstract fun groupRelayDao(): GroupRelayDao
    abstract fun interactionEventDao(): InteractionEventDao
    abstract fun groupReadDao(): GroupReadDao
}

@Suppress("NO_ACTUAL_FOR_EXPECT")
expect object ChatDatabaseConstructor : RoomDatabaseConstructor<ChatDatabase> {
    override fun initialize(): ChatDatabase
}
