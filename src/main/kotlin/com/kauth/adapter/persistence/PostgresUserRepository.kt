package com.kauth.adapter.persistence

import com.kauth.domain.model.RequiredAction
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.UserStatusFilter
import com.kauth.domain.port.UserRepository
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Persistence adapter — implements the UserRepository port using PostgreSQL + Exposed.
 *
 * All queries are scoped by tenantId. There is no API surface here that
 * allows cross-tenant access — the constraint is structural, not convention.
 */
class PostgresUserRepository : UserRepository {
    override fun findById(
        id: UserId,
        tenantId: TenantId,
    ): User? =
        transaction {
            UsersTable
                .selectAll()
                .where { (UsersTable.id eq id.value) and (UsersTable.tenantId eq tenantId.value) }
                .map { it.toUser() }
                .singleOrNull()
        }

    override fun findByUsername(
        tenantId: TenantId,
        username: String,
    ): User? =
        transaction {
            UsersTable
                .selectAll()
                .where { (UsersTable.tenantId eq tenantId.value) and (UsersTable.username eq username) }
                .map { it.toUser() }
                .singleOrNull()
        }

    override fun findByUsernameIgnoreCase(
        tenantId: TenantId,
        username: String,
    ): User? =
        transaction {
            UsersTable
                .selectAll()
                .where {
                    (UsersTable.tenantId eq tenantId.value) and
                        (UsersTable.username.lowerCase() eq username.trim().lowercase())
                }.map { it.toUser() }
                // UNIQUE (tenant_id, username) permits two rows differing only in case, so a
                // case-differing collision is still one match — singleOrNull() would fail open
                // here (return null) precisely on the collision this lookup exists to catch.
                .firstOrNull()
        }

    override fun findByEmail(
        tenantId: TenantId,
        email: String,
    ): User? =
        transaction {
            UsersTable
                .selectAll()
                .where { (UsersTable.tenantId eq tenantId.value) and (UsersTable.email eq email.lowercase()) }
                .map { it.toUser() }
                .singleOrNull()
        }

    override fun findBySubject(
        tenantId: TenantId,
        subject: String,
    ): User? =
        transaction {
            UsersTable
                .selectAll()
                .where { (UsersTable.tenantId eq tenantId.value) and (UsersTable.subject eq subject) }
                .singleOrNull()
                ?.toUser()
        }

    override fun findByExternalId(
        tenantId: TenantId,
        externalId: String,
    ): User? =
        transaction {
            UsersTable
                .selectAll()
                .where {
                    (UsersTable.tenantId eq tenantId.value) and
                        (UsersTable.externalId eq externalId)
                }.singleOrNull()
                ?.toUser()
        }

    override fun findByIds(
        ids: Collection<UserId>,
        tenantId: TenantId,
    ): List<User> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            transaction {
                ids.map { it.value }.distinct().chunked(IN_LIST_CHUNK).flatMap { chunk ->
                    UsersTable
                        .selectAll()
                        .where { (UsersTable.id inList chunk) and (UsersTable.tenantId eq tenantId.value) }
                        .map { it.toUser() }
                }
            }
        }

    override fun findUsernames(
        ids: Collection<UserId>,
        tenantId: TenantId,
    ): Map<UserId, String> =
        if (ids.isEmpty()) {
            emptyMap()
        } else {
            transaction {
                ids.map { it.value }.distinct().chunked(IN_LIST_CHUNK).flatMap { chunk ->
                    UsersTable
                        .select(UsersTable.id, UsersTable.username)
                        .where { (UsersTable.id inList chunk) and (UsersTable.tenantId eq tenantId.value) }
                        .map { UserId(it[UsersTable.id]) to it[UsersTable.username] }
                }
            }.toMap()
        }

    override fun findByTenantId(
        tenantId: TenantId,
        search: String?,
        limit: Int,
        offset: Int,
        status: UserStatusFilter?,
    ): List<User> =
        transaction {
            val query =
                UsersTable
                    .selectAll()
                    .where { UsersTable.tenantId eq tenantId.value }
            if (!search.isNullOrBlank()) query.andWhere { matchesSearch(search) }
            if (status != null) query.andWhere { UsersTable.enabled eq (status == UserStatusFilter.ACTIVE) }
            query
                .orderBy(UsersTable.id)
                .limit(limit)
                .offset(offset.toLong())
                .map { it.toUser() }
        }

    override fun countByTenantId(
        tenantId: TenantId,
        search: String?,
        status: UserStatusFilter?,
    ): Long =
        transaction {
            val query =
                UsersTable
                    .selectAll()
                    .where { UsersTable.tenantId eq tenantId.value }
            if (!search.isNullOrBlank()) query.andWhere { matchesSearch(search) }
            if (status != null) query.andWhere { UsersTable.enabled eq (status == UserStatusFilter.ACTIVE) }
            query.count()
        }

    // A subject matches whole: it is an identifier, and a fragment of a UUID finds strangers.
    private fun matchesSearch(search: String): Op<Boolean> {
        val term = "%${search.lowercase()}%"
        return (UsersTable.username.lowerCase() like term) or
            (UsersTable.email.lowerCase() like term) or
            (UsersTable.fullName.lowerCase() like term) or
            (UsersTable.subject eq search.trim())
    }

    override fun update(user: User): User =
        transaction {
            UsersTable.update({ UsersTable.id eq user.id!!.value }) {
                it[username] = user.username
                it[email] = user.email.lowercase()
                it[fullName] = user.fullName
                it[externalId] = user.externalId
                it[givenName] = user.givenName
                it[familyName] = user.familyName
                it[emailVerified] = user.emailVerified
                it[enabled] = user.enabled
                it[mfaEnabled] = user.mfaEnabled
                it[requiredActions] = user.requiredActions.map { a -> a.name }
            }
            user
        }

    override fun renameBySelf(
        userId: UserId,
        username: String,
        changedAt: Instant,
    ): User =
        transaction {
            UsersTable.update({ UsersTable.id eq userId.value }) {
                it[UsersTable.username] = username
                it[UsersTable.usernameSelfChangedAt] = changedAt.toOffsetDateTime()
            }
            UsersTable
                .selectAll()
                .where { UsersTable.id eq userId.value }
                .single()
                .toUser()
        }

    override fun updatePassword(
        userId: UserId,
        passwordHash: String,
        changedAt: Instant,
    ): User =
        transaction {
            val ts = changedAt.toOffsetDateTime()
            UsersTable.update({ UsersTable.id eq userId.value }) {
                it[UsersTable.passwordHash] = passwordHash
                it[UsersTable.lastPasswordChangeAt] = ts
            }
            UsersTable
                .selectAll()
                .where { UsersTable.id eq userId.value }
                .single()
                .toUser()
        }

    override fun save(user: User): User =
        transaction {
            val assignedSubject =
                user.subject ?: java.util.UUID
                    .randomUUID()
                    .toString()
            val insertedId =
                UsersTable.insert {
                    it[tenantId] = user.tenantId.value
                    it[username] = user.username
                    it[email] = user.email.lowercase()
                    it[passwordHash] = user.passwordHash
                    it[fullName] = user.fullName
                    it[externalId] = user.externalId
                    it[givenName] = user.givenName
                    it[familyName] = user.familyName
                    it[emailVerified] = user.emailVerified
                    it[enabled] = user.enabled
                    it[requiredActions] = user.requiredActions.map { a -> a.name }
                    it[subject] = assignedSubject
                } get UsersTable.id

            user.copy(id = UserId(insertedId), subject = assignedSubject)
        }

    override fun existsByUsername(
        tenantId: TenantId,
        username: String,
    ): Boolean =
        transaction {
            UsersTable
                .selectAll()
                .where { (UsersTable.tenantId eq tenantId.value) and (UsersTable.username eq username) }
                .count() > 0
        }

    override fun existsByEmail(
        tenantId: TenantId,
        email: String,
    ): Boolean =
        transaction {
            UsersTable
                .selectAll()
                .where { (UsersTable.tenantId eq tenantId.value) and (UsersTable.email eq email.lowercase()) }
                .count() > 0
        }

    override fun recordFailedLogin(
        userId: UserId,
        newCount: Int,
        lockedUntil: Instant?,
    ) = transaction {
        UsersTable.update({ UsersTable.id eq userId.value }) {
            it[failedLoginAttempts] = newCount
            it[UsersTable.lockedUntil] = lockedUntil?.let { ts -> OffsetDateTime.ofInstant(ts, ZoneOffset.UTC) }
        }
        Unit
    }

    override fun resetFailedLogins(userId: UserId) =
        transaction {
            UsersTable.update({ UsersTable.id eq userId.value }) {
                it[failedLoginAttempts] = 0
                it[lockedUntil] = null
            }
            Unit
        }

    override fun recordLogin(
        userId: UserId,
        at: Instant,
    ) = transaction {
        val ts = at.toOffsetDateTime()
        UsersTable.update({
            (UsersTable.id eq userId.value) and
                (UsersTable.lastLoginAt.isNull() or (UsersTable.lastLoginAt less ts))
        }) {
            it[lastLoginAt] = ts
        }
        Unit
    }

    private fun ResultRow.toUser(): User =
        User(
            id = UserId(this[UsersTable.id]),
            tenantId = TenantId(this[UsersTable.tenantId]),
            username = this[UsersTable.username],
            email = this[UsersTable.email],
            passwordHash = this[UsersTable.passwordHash],
            fullName = this[UsersTable.fullName],
            externalId = this[UsersTable.externalId],
            givenName = this[UsersTable.givenName],
            familyName = this[UsersTable.familyName],
            emailVerified = this[UsersTable.emailVerified],
            enabled = this[UsersTable.enabled],
            requiredActions =
                this[UsersTable.requiredActions]
                    .mapNotNull { name -> runCatching { RequiredAction.valueOf(name) }.getOrNull() }
                    .toSet(),
            lastPasswordChangeAt = this[UsersTable.lastPasswordChangeAt]?.toInstant(),
            mfaEnabled = this[UsersTable.mfaEnabled],
            failedLoginAttempts = this[UsersTable.failedLoginAttempts],
            lockedUntil = this[UsersTable.lockedUntil]?.toInstant(),
            failedOtpChallenges = this[UsersTable.failedOtpChallenges],
            createdAt = this[UsersTable.createdAt].toInstant(),
            subject = this[UsersTable.subject],
            usernameSelfChangedAt = this[UsersTable.usernameSelfChangedAt]?.toInstant(),
            lastLoginAt = this[UsersTable.lastLoginAt]?.toInstant(),
        )

    private fun Instant.toOffsetDateTime(): OffsetDateTime = OffsetDateTime.ofInstant(this, ZoneOffset.UTC)
}

/**
 * Ids per `IN (…)` query. Postgres takes at most 65,535 bind parameters in one statement, so a
 * caller-sized list (every holder of a role, say) is queried in chunks and the results merged.
 */
internal const val IN_LIST_CHUNK = 1_000
