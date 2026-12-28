package com.bluechat.data.repository

import kotlin.time.Clock
import com.bluechat.data.identity.PeerIds
import com.bluechat.data.db.CapabilityColumn
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.data.db.ContactDao
import com.bluechat.data.db.ContactEntity
import com.bluechat.domain.model.Contact
import com.bluechat.domain.repository.ContactRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class ContactRepositoryImpl(
    private val dao: ContactDao,
) : ContactRepository {

    override fun observeAll(): Flow<List<Contact>> =
        dao.observeAll().map { rows -> rows.map(ContactEntity::toDomain) }

    override fun observeFavourites(): Flow<List<Contact>> =
        dao.observeFavourites().map { rows -> rows.map(ContactEntity::toDomain) }

    override suspend fun setFavourite(contactId: String, favourite: Boolean) {
        dao.setFavourite(contactId, favourite)
    }

    override suspend fun toggleFavourite(contactId: String) {
        // Read-modify-write is acceptable here and nowhere else in this class: the only writer
        // of isFavourite is the user, and they cannot tap two stars at once.
        val current = dao.findById(contactId) ?: return
        dao.setFavourite(contactId, !current.isFavourite)
    }

    override suspend fun setNickname(contactId: String, nickname: String?) {
        dao.setNickname(contactId, nickname?.trim()?.takeIf { it.isNotEmpty() })
    }

    override suspend fun setBlocked(contactId: String, blocked: Boolean) {
        // `block`, not `setBlocked`: blocking somebody we have never met must work, and that is
        // the whole point of it in a group. See `ContactDao.block`.
        dao.block(contactId, blocked, Clock.System.now().toEpochMilliseconds())
    }

    override suspend fun isBlocked(contactId: String): Boolean = dao.isBlocked(contactId) == true

    override suspend fun delete(contactId: String) {
        dao.delete(contactId)
    }
}

internal fun ContactEntity.toDomain() = Contact(
    reachedAsServer = lastReachedAsServer,
    contactId = contactId,
    fingerprint = PeerIds.fingerprint(contactId),
    announcedName = announcedName,
    nickname = nickname,
    lastTransportId = lastTransportId,
    firstSeenAt = firstSeenAt,
    lastSeenAt = lastSeenAt,
    isFavourite = isFavourite,
    isBlocked = isBlocked,
    protocol = protocolVersion?.let { PeerProtocol(it, CapabilityColumn.decode(capabilities)) },
)
