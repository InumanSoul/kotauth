package com.kauth.domain.service

/** The MFA policies a workspace can set, least strict first. */
val MFA_POLICIES: List<String> = listOf("optional", "required_admins", "required")

/** The role whose holders "required_admins" covers, of any scope. */
const val MFA_ADMIN_ROLE_NAME = "admin"
