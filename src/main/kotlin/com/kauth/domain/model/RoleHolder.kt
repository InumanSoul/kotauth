package com.kauth.domain.model

/** A user who ends up with a role, with every way they got it, each listed once. */
data class RoleHolder(
    val user: User,
    val reasons: List<RoleReason>,
) {
    val isDirect: Boolean get() = RoleReason.Direct in reasons
}

/** The first holders of a role by username, how many hold it in all, and how many get it through each group. */
data class RoleHolderList(
    val shown: List<RoleHolder>,
    val total: Int,
    /** Per group the role is assigned to, how many holders get it through that group or one below it. */
    val viaGroup: Map<GroupId, Int>,
)

/** One way a user ends up with a role. */
sealed interface RoleReason {
    /** The role is assigned to the user. */
    data object Direct : RoleReason

    /** The user is a member of [group]; [grantedBy] holds the role and is [group] itself or a group above it. */
    data class ViaGroup(
        val group: Group,
        val grantedBy: Group = group,
    ) : RoleReason

    /**
     * The user holds [role], which includes this one, possibly through further roles. [through] is
     * the group that gives the user [role], or null when [role] is assigned to the user.
     */
    data class ViaRole(
        val role: Role,
        val through: ViaGroup? = null,
    ) : RoleReason
}
