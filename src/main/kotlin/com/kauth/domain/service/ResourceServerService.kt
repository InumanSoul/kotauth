package com.kauth.domain.service

import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditActor
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.AuthorizedApplication
import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.ResourceServerId
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.by
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.ResourceAuthorizationError
import com.kauth.domain.port.ResourceServerRepository
import com.kauth.domain.util.duplicateScopes
import com.kauth.domain.util.isValidScopeToken
import com.kauth.domain.util.validateResourceIdentifier

/** The longest text a scope's consent-screen description may hold. */
const val MAX_SCOPE_DESCRIPTION = 200

/** The longest scope name a save may add. */
const val MAX_SCOPE_LENGTH = 255

/** The most scopes a save may leave an API with, unless it already had more and adds none. */
const val MAX_SCOPES_PER_API = 100

// Caps the identifiers an authorization event lists, so one save can't bloat an audit row.
private const val MAX_AUDITED_APIS = 20

class ResourceServerService(
    private val repo: ResourceServerRepository,
    private val auditLog: AuditLogPort,
) {
    fun list(tenantId: TenantId): List<ResourceServer> = repo.findByTenantId(tenantId)

    /** Per API, the live applications authorized for it. APIs no application uses are absent. */
    fun usedBy(tenantId: TenantId): Map<ResourceServerId, List<AuthorizedApplication>> =
        repo.findAuthorizedApplications(tenantId)

    fun get(
        tenantId: TenantId,
        id: ResourceServerId,
    ): ResourceServer? = repo.findById(tenantId, id)

    fun create(
        tenantId: TenantId,
        identifier: String,
        name: String,
        description: String?,
        scopes: List<String> = emptyList(),
        scopeDescriptions: Map<String, String> = emptyMap(),
        actor: AuditActor? = null,
    ): ResourceServerResult<ResourceServer> {
        val trimmedIdentifier = identifier.trim()
        val trimmedName = name.trim()
        validateResourceIdentifier(trimmedIdentifier)?.let {
            return ResourceServerResult.Failure(ResourceServerError.InvalidIdentifier(it))
        }
        if (trimmedName.isBlank()) return ResourceServerResult.Failure(ResourceServerError.InvalidName)
        scopeProblems(scopes, alreadyDeclared = emptyList())?.let { return ResourceServerResult.Failure(it) }
        if (repo.findByIdentifier(tenantId, trimmedIdentifier) != null) {
            return ResourceServerResult.Failure(ResourceServerError.IdentifierAlreadyExists)
        }
        val created =
            repo.create(
                tenantId,
                trimmedIdentifier,
                trimmedName,
                description?.trim()?.ifBlank { null },
                scopes,
                describedScopes(scopes, scopeDescriptions),
            )
        recordApiEvent(AuditEventType.ADMIN_API_CREATED, created, actor)
        return ResourceServerResult.Success(created)
    }

    fun update(
        tenantId: TenantId,
        id: ResourceServerId,
        name: String,
        description: String?,
        scopes: List<String> = emptyList(),
        /** Null keeps the stored descriptions of the scopes that remain. */
        scopeDescriptions: Map<String, String>? = null,
        actor: AuditActor? = null,
    ): ResourceServerResult<ResourceServer> {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) return ResourceServerResult.Failure(ResourceServerError.InvalidName)
        val existing =
            repo.findById(tenantId, id)
                ?: return ResourceServerResult.Failure(ResourceServerError.NotFound)
        scopeProblems(scopes, existing.scopes)?.let { return ResourceServerResult.Failure(it) }
        val updated =
            repo.update(
                tenantId,
                id,
                trimmedName,
                description?.trim()?.ifBlank { null },
                scopes,
                describedScopes(scopes, scopeDescriptions ?: existing.scopeDescriptions),
            )
        if (updated.copy(createdAt = existing.createdAt) != existing) {
            recordApiEvent(AuditEventType.ADMIN_API_UPDATED, updated, actor)
        }
        return ResourceServerResult.Success(updated)
    }

    // A scope the API already declares is kept as it is, so an API saved before this check still saves.
    private fun scopeProblems(
        scopes: List<String>,
        alreadyDeclared: List<String>,
    ): ResourceServerError.InvalidScopes? {
        val added = scopes.filter { it !in alreadyDeclared }
        val invalid = added.filter { !isValidScopeToken(it) || it.length > MAX_SCOPE_LENGTH }.distinct()
        val duplicates = duplicateScopes(scopes)
        val tooMany =
            scopes.size > MAX_SCOPES_PER_API && (scopes.size > alreadyDeclared.size || added.isNotEmpty())
        if (invalid.isEmpty() && duplicates.isEmpty() && !tooMany) return null
        return ResourceServerError.InvalidScopes(invalid = invalid, duplicates = duplicates, tooMany = tooMany)
    }

    // Only declared scopes keep a description, so removing a scope drops its text too.
    private fun describedScopes(
        scopes: List<String>,
        descriptions: Map<String, String>,
    ): Map<String, String> =
        descriptions
            .filterKeys { it in scopes }
            .mapValues { (_, text) -> text.trim().take(MAX_SCOPE_DESCRIPTION) }
            .filterValues { it.isNotEmpty() }

    fun setEnabled(
        tenantId: TenantId,
        id: ResourceServerId,
        enabled: Boolean,
        actor: AuditActor? = null,
    ): ResourceServerResult<Unit> {
        val existing =
            repo.findById(tenantId, id)
                ?: return ResourceServerResult.Failure(ResourceServerError.NotFound)
        if (existing.enabled == enabled) return ResourceServerResult.Success(Unit)
        repo.setEnabled(tenantId, id, enabled)
        recordApiEvent(
            if (enabled) AuditEventType.ADMIN_API_ENABLED else AuditEventType.ADMIN_API_DISABLED,
            existing,
            actor,
        )
        return ResourceServerResult.Success(Unit)
    }

    fun delete(
        tenantId: TenantId,
        id: ResourceServerId,
        actor: AuditActor? = null,
    ): ResourceServerResult<Unit> {
        val existing =
            repo.findById(tenantId, id)
                ?: return ResourceServerResult.Failure(ResourceServerError.NotFound)
        repo.delete(tenantId, id)
        recordApiEvent(AuditEventType.ADMIN_API_DELETED, existing, actor)
        return ResourceServerResult.Success(Unit)
    }

    fun listAuthorized(clientPk: ApplicationId): List<ResourceServer> = repo.listAuthorizedFor(clientPk)

    fun setAuthorized(
        app: Application,
        resourceServerIds: List<ResourceServerId>,
        actor: AuditActor? = null,
    ): ResourceServerResult<Unit> {
        val before = repo.listAuthorizedFor(app.id).map { it.identifier }.toSet()
        repo.setAuthorizedResources(app.id, resourceServerIds)?.let { return it.toResult() }
        val after = repo.listAuthorizedFor(app.id).map { it.identifier }.toSet()
        if (after != before) {
            recordClientApisEvent(
                app,
                mapOf(
                    "apis" to after.size.toString(),
                    "added" to (after - before).auditList(),
                    "removed" to (before - after).auditList(),
                ),
                actor,
            )
        }
        return ResourceServerResult.Success(Unit)
    }

    /**
     * Replaces the scopes a client may request on one resource server it is already authorized for.
     * See ADR-23 — authorizing a client against an API does not grant every scope that API declares.
     */
    fun setAllowedScopes(
        app: Application,
        resourceServerId: ResourceServerId,
        scopes: Set<String>,
        actor: AuditActor? = null,
    ): ResourceServerResult<Unit> {
        val api =
            repo.findById(app.tenantId, resourceServerId)
                ?: return ResourceServerResult.Failure(ResourceServerError.NotFound)
        val before = repo.findAllowedScopes(app.id)[resourceServerId]
        repo.setAllowedScopes(app.id, resourceServerId, scopes)?.let { return it.toResult() }
        // An authorized API with no allowed scopes has no entry at all.
        if ((before ?: emptySet()) != scopes) {
            // A console save that adds an API and narrows its scopes records both events.
            recordClientApisEvent(app, mapOf("identifier" to api.identifier, "scopes" to scopes.size.toString()), actor)
        }
        return ResourceServerResult.Success(Unit)
    }

    /** The scopes a client may request, per resource server it is authorized for. */
    fun allowedScopesFor(clientPk: ApplicationId): Map<ResourceServerId, Set<String>> = repo.findAllowedScopes(clientPk)

    private fun Set<String>.auditList(): String = sorted().take(MAX_AUDITED_APIS).joinToString(",")

    private fun recordApiEvent(
        type: AuditEventType,
        api: ResourceServer,
        actor: AuditActor?,
    ) = auditLog.record(
        AuditEvent(
            tenantId = api.tenantId,
            userId = null,
            clientId = null,
            eventType = type,
            ipAddress = null,
            userAgent = null,
            details = mapOf("identifier" to api.identifier, "scopes" to api.scopes.size.toString()),
        ).by(actor),
    )

    private fun recordClientApisEvent(
        app: Application,
        details: Map<String, String>,
        actor: AuditActor?,
    ) = auditLog.record(
        AuditEvent(
            tenantId = app.tenantId,
            userId = null,
            clientId = app.id,
            eventType = AuditEventType.ADMIN_CLIENT_APIS_UPDATED,
            ipAddress = null,
            userAgent = null,
            details = mapOf("clientId" to app.clientId) + details,
        ).by(actor),
    )

    private fun ResourceAuthorizationError.toResult(): ResourceServerResult<Unit> =
        when (this) {
            is ResourceAuthorizationError.CrossTenant ->
                ResourceServerResult.Failure(ResourceServerError.CrossTenant)
            is ResourceAuthorizationError.UnknownClient ->
                ResourceServerResult.Failure(ResourceServerError.NotFound)
            is ResourceAuthorizationError.UnknownResource ->
                ResourceServerResult.Failure(ResourceServerError.NotFound)
            is ResourceAuthorizationError.NotAuthorizedForResource ->
                ResourceServerResult.Failure(ResourceServerError.NotFound)
            is ResourceAuthorizationError.UndeclaredScope ->
                ResourceServerResult.Failure(ResourceServerError.UndeclaredScope(scopes))
        }
}

sealed class ResourceServerResult<out T> {
    data class Success<T>(
        val value: T,
    ) : ResourceServerResult<T>()

    data class Failure(
        val error: ResourceServerError,
    ) : ResourceServerResult<Nothing>()
}

sealed class ResourceServerError {
    data class InvalidIdentifier(
        val reason: String,
    ) : ResourceServerError()

    object InvalidName : ResourceServerError()

    object IdentifierAlreadyExists : ResourceServerError()

    /**
     * New scopes that are not RFC 6749 scope tokens or are longer than [MAX_SCOPE_LENGTH], scopes
     * listed more than once, and whether the list grows past [MAX_SCOPES_PER_API].
     */
    data class InvalidScopes(
        val invalid: List<String>,
        val duplicates: List<String>,
        val tooMany: Boolean = false,
    ) : ResourceServerError()

    object NotFound : ResourceServerError()

    /** Scopes were granted to a client that the resource server does not declare. */
    data class UndeclaredScope(
        val scopes: Set<String>,
    ) : ResourceServerError()

    object CrossTenant : ResourceServerError()
}
