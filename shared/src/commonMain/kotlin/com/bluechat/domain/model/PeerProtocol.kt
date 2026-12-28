package com.bluechat.domain.model

/**
 * What a peer's build can receive, as it announced in its last profile (M1, see
 * `doc/design-identity-conversations.md` §3).
 *
 * The rule this exists for: **never send a peer something it has not said it can receive.**
 * An older build drops a message type it does not know without a word, and ignores a field it
 * does not know -- so a new kind of message would vanish, and a message for a second
 * conversation would land in the 1:1 chat. A sender checks [supports] on the recipient's
 * contact and falls back to plain text (or offers nothing) when it is missing.
 *
 * [version] changes only when a change would be *misread* by an older build. Adding something
 * an older build can safely ignore is a new capability, not a new version.
 */
data class PeerProtocol(
    val version: Int,
    val capabilities: Set<String>,
) {
    fun supports(capability: String): Boolean = capability in capabilities

    companion object {
        /**
         * F1: this build seals every envelope after the handshake for a peer that announces this
         * too, and refuses such a peer's plaintext (`doc/design-f1-encryption.md`).
         */
        const val SEALED = "sealed"

        /**
         * M2: this build can receive a message carrying a `conversationId` -- a topic -- and
         * file it under that conversation instead of the direct chat. A build without this
         * ignores the field, so the message would land in the 1:1 chat (D9).
         */
        const val CONVERSATIONS = "conversations"

        /**
         * M4: this build can take part in a hosted group -- it signs its own group messages
         * ([com.bluechat.data.protocol.Envelope.Text.authorSignature]) and verifies the
         * signature on one the host relays to it (D10). A build without this cannot check who
         * wrote a relayed message, and its gate would refuse the relay outright, so a group
         * message is never sent to one.
         */
        const val GROUPS = "groups"

        /**
         * M6 §7: this build can receive a yes/no vote's events and fold them into state. A peer
         * without it is sent the question as a plain text message instead, so it can still
         * answer in words.
         */
        const val VOTES = "interaction.vote"

        /**
         * M6: understands `group-leave`, so a departure reaches it rather than leaving it with a
         * membership that still lists somebody gone. A build without it keeps a stale list; the
         * person has still left, because the host stops relaying them either way.
         */
        const val LEAVING = "groups.leave"

        /** The protocol version this build speaks. */
        const val VERSION = 1

        /**
         * What this build announces. M6 adds `interaction.<kind>`. Add the name here in the
         * same change that teaches this build to *receive* the feature, never before.
         */
        val CAPABILITIES: Set<String> = setOf(SEALED, CONVERSATIONS, GROUPS, VOTES, LEAVING)

        val LOCAL = PeerProtocol(VERSION, CAPABILITIES)

        /**
         * What a profile from a build before M1 decodes to: it sends neither field. Those builds
         * understand exactly what version 1 had (text, profile, read receipts, typing).
         */
        val LEGACY = PeerProtocol(version = 1, capabilities = emptySet())
    }
}
