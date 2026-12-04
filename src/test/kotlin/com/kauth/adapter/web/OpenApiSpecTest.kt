package com.kauth.adapter.web

import it.krzeminski.snakeyaml.engine.kmp.api.Load
import it.krzeminski.snakeyaml.engine.kmp.api.LoadSettings
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class OpenApiSpecTest {
    @Test
    fun `the REST API spec is valid YAML with its top-level sections`() {
        val text =
            checkNotNull(javaClass.getResourceAsStream("/openapi/v1.yaml")) { "openapi/v1.yaml is missing" }
                .bufferedReader()
                .use { it.readText() }

        val doc = Load(LoadSettings.builder().build()).loadFromString(text) as? Map<*, *>

        assertNotNull(doc, "the spec must be a YAML mapping")
        for (key in listOf("openapi", "paths", "components")) {
            assertTrue(doc.containsKey(key), "the spec has no top-level `$key`")
        }
    }
}
