package ikken.store

import ikken.core.auth.User
import ikken.core.invitation.AcceptOutcome
import ikken.core.invitation.Invitation
import ikken.core.invitation.InvitationStore
import ikken.shared.Language
import ikken.shared.Role
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert

class SqlInvitationStore internal constructor(private val store: SqlStore) : InvitationStore {
    override suspend fun list(): List<Invitation> = store.transaction {
        InvitationsTable.selectAll().orderBy(InvitationsTable.createdAt).map { it.toInvitation() }
    }

    override suspend fun findById(id: String): Invitation? = find(id, by = InvitationsTable.id)

    override suspend fun findByEmail(email: String): Invitation? = find(email, by = InvitationsTable.email)

    override suspend fun findByTokenHash(tokenHash: String): Invitation? = find(tokenHash, by = InvitationsTable.tokenHash)

    override suspend fun save(invitation: Invitation): Unit = store.transaction {
        InvitationsTable.upsert {
            it[id] = invitation.id
            it[email] = invitation.email
            it[displayName] = invitation.displayName
            it[role] = invitation.role.dbValue
            it[language] = invitation.language.dbValue
            it[tokenHash] = invitation.tokenHash
            it[invitedBy] = invitation.invitedBy
            it[createdAt] = invitation.createdAt
            it[expiresAt] = invitation.expiresAt
            it[sent] = invitation.sent
        }
    }

    override suspend fun markSent(id: String, tokenHash: String) {
        store.transaction {
            InvitationsTable.update({ (InvitationsTable.id eq id) and (InvitationsTable.tokenHash eq tokenHash) }) { it[sent] = true }
        }
    }

    override suspend fun delete(id: String): Boolean = store.transaction { InvitationsTable.deleteWhere { InvitationsTable.id eq id } > 0 }

    override suspend fun accept(invitation: Invitation, user: User): AcceptOutcome = store.transaction {
        val current = (InvitationsTable.id eq invitation.id) and (InvitationsTable.tokenHash eq invitation.tokenHash)
        when {
            InvitationsTable.selectAll().where { current }.empty() -> AcceptOutcome.INVITATION_GONE
            store.users.select(user.email, by = UsersTable.email) != null -> AcceptOutcome.EMAIL_TAKEN
            else -> {
                store.users.insertRow(user)
                InvitationsTable.deleteWhere { current }
                AcceptOutcome.ACCEPTED
            }
        }
    }

    private suspend fun find(value: String, by: Column<String>): Invitation? = store.transaction {
        InvitationsTable.selectAll().where { by eq value }.singleOrNull()?.toInvitation()
    }

    private fun ResultRow.toInvitation() = Invitation(
        id = this[InvitationsTable.id],
        email = this[InvitationsTable.email],
        displayName = this[InvitationsTable.displayName],
        role = enumOf<Role>(this[InvitationsTable.role]),
        language = enumOf<Language>(this[InvitationsTable.language]),
        tokenHash = this[InvitationsTable.tokenHash],
        invitedBy = this[InvitationsTable.invitedBy],
        createdAt = this[InvitationsTable.createdAt],
        expiresAt = this[InvitationsTable.expiresAt],
        sent = this[InvitationsTable.sent],
    )
}
