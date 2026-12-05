package com.kauth.infrastructure.redis

import com.kauth.adapter.persistence.SessionSearchContract
import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeUserRepository
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName

/** [SessionSearchContract] against Redis, which matches in memory over names from the user and application stores. */
@Tag("redis")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RedisSessionSearchContractTest : SessionSearchContract() {
    private lateinit var redis: GenericContainer<*>
    private lateinit var holder: RedisClientHolder
    private lateinit var repo: RedisSessionRepository

    override val users = FakeUserRepository()
    override val apps = FakeApplicationRepository()
    override val sessions get() = repo

    private var nextTenant = 1

    @BeforeAll
    fun startRedis() {
        redis = GenericContainer(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379)
        redis.start()
        holder =
            RedisClientFactory.create(
                url = "redis://${redis.host}:${redis.firstMappedPort}",
                username = null,
                password = null,
                connectTimeoutMs = 1_000,
                commandTimeoutMs = 500,
            )
        repo = RedisSessionRepository(holder.commands, userRepository = users, applicationRepository = apps)
    }

    @AfterAll
    fun stopRedis() {
        holder.shutdown()
        redis.stop()
    }

    override fun newTenant(slug: String): TenantId = TenantId(nextTenant++)
}
