package com.kauth.domain.util

/**
 * A scope token as RFC 6749 §3.3 defines it: one or more printable ASCII characters other than
 * space, double quote and backslash.
 */
fun isValidScopeToken(scope: String): Boolean =
    scope.isNotEmpty() && scope.all { it in '!'..'~' && it != '"' && it != '\\' }

/** Each scope that appears more than once, in the order of its first repeat. */
fun duplicateScopes(scopes: List<String>): List<String> {
    val seen = mutableSetOf<String>()
    return scopes.filterNot { seen.add(it) }.distinct()
}
