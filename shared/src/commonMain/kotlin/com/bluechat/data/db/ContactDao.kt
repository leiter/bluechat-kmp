package com.bluechat.data.db

import androidx.room.Dao
import androidx.room.Upsert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ContactDao {

    /**
     * Records that [contactId] is currently reachable at [transportId], creating the contact on
     * first sight.
     *
     * Written as an explicit upsert rather than `@Upsert` with an entity for two reasons. It
     * cannot clobber [ContactEntity.nickname], [ContactEntity.isFavourite] or
     * [ContactEntity.isBlocked] -- the columns the *user* owns -- with defaults reconstructed
     * from a packet. And it is a single statement, so it has no read-modify-write window; the
     * previous read-then-upsert could lose a favourite toggled between the two halves, since
     * inbound traffic and UI actions run on different coroutines.
     *
     * `COALESCE` is what keeps an announced name from being erased by a later message that
     * carries no name. [reachedAsServer] is deliberately *not* coalesced: it is a fact about
     * the connection this packet arrived on, and the most recent one is the only one worth
     * keeping. A peer that dialled us yesterday and that we dialled today is reachable today
     * through the central role.
     */
    @Query(
        """
        INSERT INTO contacts (
            contactId, announcedName, nickname, lastTransportId, lastReachedAsServer,
            firstSeenAt, lastSeenAt, isFavourite, isBlocked
        )
        VALUES (:contactId, :announcedName, NULL, :transportId, :reachedAsServer, :now, :now, 0, 0)
        ON CONFLICT(contactId) DO UPDATE SET
            lastTransportId = :transportId,
            lastReachedAsServer = :reachedAsServer,
            lastSeenAt = :now,
            announcedName = COALESCE(:announcedName, announcedName)
        """
    )
    suspend fun touch(
        contactId: String,
        transportId: String,
        announcedName: String?,
        reachedAsServer: Boolean,
        now: Long,
    )

    /** M1: what the peer's build can receive. Replaces, never merges: see PeerDirectory.recordProtocol. */
    @Query("UPDATE contacts SET protocolVersion = :protocolVersion, capabilities = :capabilities WHERE contactId = :contactId")
    suspend fun setProtocol(contactId: String, protocolVersion: Int, capabilities: String)

    /**
     * The contact [id] names, whether [id] is a peer id or a transport address.
     *
     * A chat's route argument is whichever of the two was known when it was opened (see
     * `Routes`), so a lookup that understood only the address left a chat opened from the chat
     * list with no name at all -- the title fell back to "Chat" (device session 2026-12-26).
     * The two never collide: a peer id is a key or an old UUID, an address is a MAC. The
     * ordering only makes the answer deterministic if they ever did.
     */
    @Query(
        "SELECT * FROM contacts WHERE contactId = :id OR lastTransportId = :id " +
            "ORDER BY CASE WHEN contactId = :id THEN 0 ELSE 1 END LIMIT 1",
    )
    fun observeByIdOrTransportId(id: String): Flow<ContactEntity?>

    @Query("SELECT * FROM contacts WHERE contactId = :contactId LIMIT 1")
    suspend fun findById(contactId: String): ContactEntity?

    @Query("SELECT * FROM contacts ORDER BY lastSeenAt DESC")
    fun observeAll(): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts WHERE isFavourite = 1 ORDER BY lastSeenAt DESC")
    fun observeFavourites(): Flow<List<ContactEntity>>

    @Query("SELECT isBlocked FROM contacts WHERE contactId = :contactId")
    suspend fun isBlocked(contactId: String): Boolean?

    @Query("UPDATE contacts SET isFavourite = :favourite WHERE contactId = :contactId")
    suspend fun setFavourite(contactId: String, favourite: Boolean)

    @Query("UPDATE contacts SET isBlocked = :blocked WHERE contactId = :contactId")
    suspend fun setBlocked(contactId: String, blocked: Boolean)

    /** A blank nickname is stored as `NULL`, so clearing an override falls back to the announced name. */
    @Query("UPDATE contacts SET nickname = :nickname WHERE contactId = :contactId")
    suspend fun setNickname(contactId: String, nickname: String?)

    @Query("DELETE FROM contacts WHERE contactId = :contactId")
    suspend fun delete(contactId: String)

    /** Every contact, for an export (M5). Ordered so two exports of one database match. */
    @Query("SELECT * FROM contacts ORDER BY contactId")
    suspend fun getAll(): List<ContactEntity>

    /**
     * Restores contacts as they were exported, nicknames, favourites and blocks included.
     * [touch] cannot do this: it exists to record a sighting and deliberately leaves the
     * fields the user owns alone.
     */
    @Upsert
    suspend fun upsertAll(contacts: List<ContactEntity>)

    /** Only "Remove this identity from this phone" (design §6.3) empties the table. */
    @Query("DELETE FROM contacts")
    suspend fun deleteAll()
}
