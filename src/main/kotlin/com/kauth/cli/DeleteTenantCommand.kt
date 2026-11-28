package com.kauth.cli

import com.kauth.config.EnvironmentConfig
import com.kauth.config.ServiceGraph
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.WorkspaceDeletionService
import com.kauth.infrastructure.DatabaseFactory
import kotlin.system.exitProcess

/**
 * `kauth.jar cli delete-tenant <slug> --confirm=<slug>`
 *
 * Soft-deletes a workspace, the same delete as the console and the admin API: it stops answering
 * on every route, its sessions are revoked, its rows and audit log are kept, and its slug stays
 * reserved. `master` cannot be deleted. The event is recorded in the master workspace's audit log.
 */
object DeleteTenantCommand {
    fun execute(args: List<String>) {
        val parsed =
            parse(args) ?: run {
                printUsage()
                exitProcess(1)
            }

        val config = EnvironmentConfig.load()
        DatabaseFactory.init(config, poolMaxSize = 2, poolMinIdle = 1)
        val services = ServiceGraph.create(config)

        val result =
            services.workspaceDeletionService.delete(
                slug = parsed.slug,
                confirmSlug = parsed.confirm,
                actor = WorkspaceDeletionService.Actor(via = "cli"),
            )
        when (result) {
            is AdminResult.Success -> {
                println(
                    "Deleted workspace '${parsed.slug}' (${result.value.sessionsRevoked} sessions revoked). " +
                        "Its data and audit log are kept; the slug stays reserved.",
                )
                exitProcess(0)
            }
            is AdminResult.Failure -> {
                System.err.println("Delete failed: ${result.error.message}")
                exitProcess(2)
            }
        }
    }

    internal data class Args(
        val slug: String,
        val confirm: String?,
    )

    internal fun parse(args: List<String>): Args? {
        if (args.isEmpty() || args[0].startsWith("--")) return null
        val confirm =
            args.drop(1).firstNotNullOfOrNull { arg ->
                if (arg.startsWith("--confirm=")) arg.removePrefix("--confirm=") else null
            } ?: return null
        return Args(args[0], confirm)
    }

    private fun printUsage() {
        System.err.println(
            """
            Usage: cli delete-tenant <slug> --confirm=<slug>

            Soft-deletes the workspace <slug>. --confirm must repeat the slug.
            The workspace stops answering (discovery, sign-in, tokens, admin API,
            console), its sessions and refresh tokens are revoked, and its slug
            stays reserved. Its data and audit log are kept, so
            verify-audit-chain still passes. The master workspace cannot be
            deleted. Export the workspace first if you need a copy.

            Example:
              java -jar kauth.jar cli delete-tenant acme-old --confirm=acme-old
            """.trimIndent(),
        )
    }
}
