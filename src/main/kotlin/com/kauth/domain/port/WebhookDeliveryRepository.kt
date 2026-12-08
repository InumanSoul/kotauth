package com.kauth.domain.port

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookDelivery
import java.time.Instant

/**
 * Port — persistence for webhook delivery records: the delivery engine's claims and outcomes, and the endpoint page's reads.
 * Implemented by [PostgresWebhookDeliveryRepository].
 */
@Suppress("TooManyFunctions") // one port for the delivery engine and the endpoint page
interface WebhookDeliveryRepository {
    /** Inserts a new delivery record and returns it with the generated [id]. */
    fun save(delivery: WebhookDelivery): WebhookDelivery

    /**
     * Writes the outcome of the attempt that [claimAttempt] numbered `delivery.attempts` (status, attempts,
     * lastAttemptAt, responseStatus, durationMs, responseSnippet, error and nextAttemptAt), only while the stored
     * attempts still equal that number. False when a later claim has taken over, in which case nothing changes.
     */
    fun recordOutcome(delivery: WebhookDelivery): Boolean

    /**
     * The newest [perEndpoint] deliveries of each of [endpointIds] that belongs to [tenantId], newest first, in
     * one statement. An endpoint of another workspace, or with no deliveries, has no entry. Test pings are
     * left out: they say nothing about the endpoint's health.
     */
    fun recentForEndpoints(
        tenantId: TenantId,
        endpointIds: List<Int>,
        perEndpoint: Int = 6,
    ): Map<Int, List<WebhookDelivery>>

    /** Returns a single delivery by its own ID. */
    fun findById(id: Int): WebhookDelivery?

    /** Returns a single delivery when its endpoint belongs to [tenantId]. */
    fun findById(
        id: Int,
        tenantId: TenantId,
    ): WebhookDelivery?

    /**
     * Takes the right to make the next attempt: increments attempts, sets lastAttemptAt to [now] and nextAttemptAt
     * to [leaseUntil], only while attempts still equals [expectedAttempts] and the delivery is not delivered. True
     * when this caller won. The lease keeps the row out of [findDue] while the attempt is in flight; the outcome's
     * [recordOutcome] replaces it, and a worker that dies mid-send leaves it to expire.
     */
    fun claimAttempt(
        id: Int,
        expectedAttempts: Int,
        now: Instant,
        leaseUntil: Instant,
    ): Boolean

    /**
     * Pending deliveries whose next attempt is due at [now], plus those with none scheduled (fresh ones, and
     * retries written before next attempts were stored), oldest first.
     */
    fun findDue(
        now: Instant,
        limit: Int = 50,
    ): List<WebhookDelivery>

    /**
     * The deliveries of one endpoint of [tenantId], newest first. [failedOnly] keeps those that failed or are
     * waiting to retry (pending after at least one attempt).
     */
    fun findForEndpoint(
        tenantId: TenantId,
        endpointId: Int,
        failedOnly: Boolean,
        limit: Int = 50,
    ): List<WebhookDelivery>

    /** How many deliveries [findForEndpoint] would return without a limit. */
    fun countForEndpoint(
        tenantId: TenantId,
        endpointId: Int,
        failedOnly: Boolean,
    ): Int

    /**
     * When the newest delivered, non-test delivery of one endpoint of [tenantId] last went out (its last attempt, or
     * its creation when it has none); null when there is none.
     */
    fun latestDelivered(
        endpointId: Int,
        tenantId: TenantId,
    ): Instant?

    /** Deletes every delivery created before [cutoff] and returns how many went. */
    fun purgeOlderThan(cutoff: Instant): Int
}
