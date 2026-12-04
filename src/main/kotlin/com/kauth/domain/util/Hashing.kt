package com.kauth.domain.util

import java.security.MessageDigest

/** SHA-256 hex digest of a string. Pure JDK — no framework dependency. */
fun sha256Hex(input: String): String = sha256Hex(input.toByteArray(Charsets.UTF_8))

/** SHA-256 hex digest of raw bytes. */
fun sha256Hex(input: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(input).joinToString("") { "%02x".format(it) }
