package com.kauth.adapter.web

import com.kauth.domain.model.ProviderKey
import java.lang.reflect.Modifier

@Suppress("unused")
object EnglishStrings {
    // Password fields
    const val PASSWORD = "Password"
    const val NEW_PASSWORD = "New password"
    const val CONFIRM_PASSWORD = "Confirm Password"

    fun passwordMinPlaceholder(minLength: Int) = "Minimum $minLength characters"

    // Password validation (client-side — mirrored in password-validation.js)

    // Empty lists — the one muted line (emptyLine) shown in place of an empty table
    const val EMPTY_REDIRECT_URIS = "No redirect URIs. Browser sign-in will fail for this application."
    const val EMPTY_LAUNCHER = "Not in the launcher. Set a launcher URL to show this app there."
    const val EMPTY_SIGNING_KEYS = "No signing keys yet."
    const val EMPTY_ROLES = "No roles in this workspace yet."
    const val EMPTY_GROUPS = "No groups in this workspace yet."
    const val EMPTY_API_KEYS = "No API keys yet."
    const val EMPTY_WORKSPACE_SESSIONS = "No active sessions."
    const val EMPTY_SESSIONS_NO_MATCH = "No sessions match."
    const val EMPTY_USER_SESSIONS = "No active sessions."
    const val EMPTY_USERS = "No users yet."
    const val EMPTY_USERS_CLEAR_FILTER = "Clear filters"
    const val EMPTY_USERS_FILTERED = "No users match this filter."
    const val EMPTY_USER_ATTRIBUTES = "No custom attributes. They reach tokens only once mapped to a claim in"
    const val EMPTY_USER_ATTRIBUTES_ACTION = "Settings → Claim mappers"
    const val EMPTY_WEBHOOKS = "No webhook endpoints yet."
    const val EMPTY_APPLICATIONS = "No applications yet."
    const val EMPTY_CLAIM_MAPPERS =
        "No claim mappers yet. Attributes don't appear in tokens until they are mapped to a claim."

    fun emptyUsersSearch(search: String) = "No users match \u201c$search\u201d."

    // Users list
    const val USERS_COL_USER = "User"
    const val USERS_COL_SECOND_FACTOR = "Second factor"
    const val USERS_COL_LAST_SIGN_IN = "Last sign-in"
    const val USERS_COL_STATUS = "Status"
    const val USERS_LAST_SIGN_IN_NEVER = "Never"
    const val USERS_SECOND_FACTOR_AUTHENTICATOR = "Authenticator"
    const val USERS_SECOND_FACTOR_PASSKEY = "Passkey"
    const val USERS_SECOND_FACTOR_BOTH = "Authenticator and passkey"
    const val USERS_SECOND_FACTOR_NONE = "None"
    const val USERS_STATUS_FILTER_LABEL = "Filter by status"
    const val USERS_STATUS_ALL = "All"
    const val USERS_STATUS_ACTIVE = "Active"
    const val USERS_STATUS_DISABLED = "Disabled"
    const val USERS_STATUS_LOCKED = "Locked"

    /** The list's range, as "Showing 26–50 of 92 users". */
    fun usersShowing(
        start: Long,
        end: Long,
        total: Long,
    ): String {
        val noun = if (total == 1L) "user" else "users"
        return if (start == end) "Showing $start of $total $noun" else "Showing $start\u2013$end of $total $noun"
    }

    // Create user
    const val CREATE_USER_TITLE = "Create user"
    const val CREATE_USER_CRUMB = "New"
    const val CREATE_USER_CANCEL = "Cancel"
    const val CREATE_USER_WHO_HEADING = "Who they are"
    const val CREATE_USER_ACCESS_HEADING = "How they get in the first time"
    const val USER_CREATED = "User created."
    const val USER_CREATED_INVITED = "User created and invite email sent."
    const val USER_CREATED_CREATE_ANOTHER = "Create another"

    // User detail — header actions
    const val USER_EDIT_PROFILE = "Edit profile"
    const val USER_RESET_PASSWORD_MENU = "Reset password"
    const val USER_MORE_MENU = "More"
    const val USER_EMAIL_RESET_LINK = "Email a reset link"
    const val USER_EMAIL_RESET_LINK_HINT = "The user picks a new password."
    const val USER_TEMP_PASSWORD = "Set a temporary password"
    const val USER_TEMP_PASSWORD_HINT = "They must change it at next sign-in."
    const val USER_TEMP_PASSWORD_CONFIRM =
        "Make this user set a new password at their next sign-in? A one-time link is shown for you to share with them."
    const val USER_TEMP_PASSWORD_INVITE_PENDING = "The invite is still pending. Resend it instead."
    const val USER_IMPERSONATE_HINT = "Recorded in the audit log."
    const val USER_REVOKE_ALL_SESSIONS = "Revoke all sessions"
    const val USER_REVOKE_ALL_SESSIONS_CONFIRM =
        "Revoke all active sessions for this user? They will be signed out everywhere."
    const val USER_REVOKE_ALL_SESSIONS_NONE = "No active sessions to revoke."
    const val USER_SEND_VERIFICATION = "Send verification email"
    const val USER_SEND_VERIFICATION_NEEDS_SMTP = "Set up email delivery to send verification emails."
    const val USER_RESEND_INVITE_NEEDS_SMTP = "Set up email delivery to resend the invite."
    const val USER_UNLOCK = "Unlock"
    const val USER_UNLOCK_HINT = "Clears the failed sign-in count."
    const val USER_DISABLE = "Disable user"
    const val USER_DISABLE_CONFIRM = "Disable this user? They will be unable to sign in until re-enabled."
    const val USER_ENABLE = "Enable user"
    const val USER_LOCKED_TITLE = "Account temporarily locked"
    const val USER_LOCKED_DESC =
        "Locked after repeated failed sign-in attempts. It unlocks when the lockout period ends, or unlock it " +
            "now from More."
    const val USER_TEMP_LINK_TITLE = "Temporary change-password link generated"
    const val USER_TEMP_LINK_COPY_NOW = "Copy it now. It is valid for 24 hours and will be displayed only once."
    const val USER_TEMP_LINK_SHARE =
        "Send this link to the user over a secure channel. The next time they sign in normally, they are " +
            "sent there too."

    // User detail — profile
    const val USER_PROFILE_HEADING = "Profile"
    const val USER_FULL_NAME_LABEL = "Full name"
    const val USER_EMAIL_LABEL = "Email"
    const val USER_EMAIL_VERIFIED = "Verified"
    const val USER_EMAIL_NOT_VERIFIED = "Not verified"
    const val USER_MEMBER_SINCE = "Member since"

    // User detail — roles and groups
    const val USER_ACCESS_HEADING = "Roles and groups"
    const val USER_ACCESS_MANAGE = "Manage"

    /** Read after [USER_ACCESS_MANAGE] by screen readers only, so the toggle names what it manages. */
    const val USER_ACCESS_MANAGE_HIDDEN = " roles and groups"
    const val USER_ACCESS_DONE = "Done"
    const val USER_ACCESS_ROLES = "Roles"
    const val USER_ACCESS_GROUPS = "Groups"
    const val USER_ACCESS_NONE = "None"
    const val USER_ACCESS_ADD = "Add"
    const val USER_ACCESS_REMOVE = "Remove"
    const val USER_ACCESS_ADD_ROLE = "Add a role"
    const val USER_ACCESS_ADD_GROUP = "Add to a group"
    const val USER_ACCESS_CHOOSE_ROLE = "Choose a role"
    const val USER_ACCESS_CHOOSE_GROUP = "Choose a group"
    const val USER_ACCESS_WORKSPACE_ROLES = "Workspace roles"
    const val USER_ACCESS_NO_ROLES_LEFT = "Every role in this workspace is already assigned."
    const val USER_ACCESS_NO_GROUPS_LEFT = "This user is already in every group."
    const val USER_ACCESS_GROUP_ROLES_HINT = "Roles a group adds go away when the user leaves the group."
    const val USER_ACCESS_APP_ROLES = "{app} roles"
    const val USER_ACCESS_GROUP_ADDS = "adds {roles}"
    const val USER_ACCESS_REMOVE_ROLE_CONFIRM =
        "Remove the role “{role}” from this user? Roles they get through a group stay."
    const val USER_ACCESS_REMOVE_GROUP_CONFIRM =
        "Remove this user from “{group}”? They lose the roles the group adds."

    // User detail — sessions
    const val USER_SESSIONS_HEADING = "Active sessions"
    const val USER_SESSIONS_COL_STARTED = "Started"
    const val USER_SESSIONS_COL_APPLICATION = "Application"
    const val USER_SESSIONS_COL_IP = "IP address"
    const val USER_SESSION_REVOKE = "Revoke"
    const val USER_SESSION_REVOKE_CONFIRM = "Revoke this session? The user will be signed out."

    // User detail — sign-in
    const val USER_SIGN_IN_HEADING = "Sign-in"
    const val USER_PASSWORD_LABEL = "Password"
    const val USER_PASSWORD_SET = "Set"
    const val USER_PASSWORD_SET_CHANGED = "Set · changed"
    const val USER_PASSWORD_NOT_SET = "Not set"
    const val USER_AUTHENTICATOR_LABEL = "Authenticator"
    const val USER_AUTHENTICATOR_ENROLLED = "Enrolled"
    const val USER_AUTHENTICATOR_NOT_ENROLLED = "Not enrolled"
    const val USER_AUTHENTICATOR_RESET = "Reset"
    const val USER_AUTHENTICATOR_RESET_CONFIRM =
        "Reset MFA for this user? All enrollments and recovery codes will be removed."
    const val USER_PASSKEYS_LABEL = "Passkeys"
    const val USER_PASSKEYS_NONE = "None"
    const val USER_PASSKEYS_RESET_ALL = "Reset all"
    const val USER_PASSKEYS_RESET_ALL_CONFIRM = "Remove all passkeys for this user? They will need to register again."
    const val USER_PASSKEY_REVOKE_CONFIRM = "Revoke this passkey? The user will need to register it again."
    const val USER_LINKED_ACCOUNTS_LABEL = "Linked accounts"
    const val USER_LINKED_ACCOUNTS_NONE = "None"
    const val USER_LINKED_ACCOUNTS_NONE_PASSWORD = "None — signs in with a password"
    const val USER_LAST_SIGN_IN_LABEL = "Last sign-in"
    const val USER_LINKED_ACCOUNT_LINKED = "linked"
    const val LINKED_IDENTITIES_HINT =
        "A link is what lets this person sign in through that provider. Unlinking removes it, and the " +
            "user is emailed. Removing a provider instead leaves the link in place but unusable."
    const val USER_PASSKEY_COUNT_ONE = "1 passkey"
    const val USER_PASSKEY_COUNT_MANY = "{count} passkeys"

    // User detail — custom attributes
    const val USER_ATTRIBUTES_HEADING = "Custom attributes"
    const val USER_ATTRIBUTES_ADD = "Add"
    const val USER_ATTRIBUTES_COL_KEY = "Key"
    const val USER_ATTRIBUTES_COL_VALUE = "Value"
    const val USER_ATTRIBUTE_DELETE = "Delete"
    const val USER_ATTRIBUTE_CONFIGURE_MAPPING = "Configure mapping \u2192"
    const val USER_ATTRIBUTE_DELETE_CONFIRM = "Delete attribute \u201c{key}\u201d?"
    const val USER_ATTRIBUTE_DELETE_MAPPED_CONFIRM =
        "Delete attribute \u201c{key}\u201d? The \u201c{claim}\u201d claim will stop appearing in tokens for this user."

    // User detail — impersonation and OTP activity
    const val USER_IMPERSONATIONS_HEADING = "Recent impersonations"
    const val USER_IMPERSONATIONS_COL_ADMIN = "Admin"
    const val USER_IMPERSONATIONS_COL_STARTED = "Started"
    const val USER_OTP_ACTIVITY_HEADING = "Recent OTP activity"
    const val USER_OTP_ACTIVITY_COL_IP = "IP"
    const val USER_OTP_ACTIVITY_COL_REASON = "Reason"
    const val USER_OTP_ACTIVITY_COL_WHEN = "When"
    const val USER_TEMP_LINK_COPY = "Copy"

    // User detail — outcomes named by ?saved=
    const val TOAST_ATTRIBUTE_SAVED = "Attribute saved."
    const val TOAST_ATTRIBUTE_DELETED = "Attribute deleted."
    const val TOAST_IMPERSONATION_ENDED = "Impersonation session ended."
    const val USER_RESET_EMAIL_FAILED = "Failed to send password reset email. Check SMTP configuration."
    const val USER_VERIFICATION_FAILED = "Failed to send verification email. Check SMTP configuration."
    const val USER_TEMP_PASSWORD_FAILED = "Could not generate a temporary password link. Try again."

    // Save bar — the status, Discard and Save in a settings page's sticky header
    const val SAVE_BAR_SAVE = "Save changes"
    const val FORM_CANCEL = "Cancel"
    const val SAVE_BAR_DISCARD = "Discard"
    const val SAVE_BAR_CLEAN = "No unsaved changes"
    const val SAVE_BAR_SAVED = "Saved"
    const val SAVE_BAR_ONE_CHANGE = "1 unsaved change"
    const val SAVE_BAR_MANY_CHANGES = "{count} unsaved changes"
    const val SAVE_BAR_INVALID = "Fix the highlighted fields"
    const val SAVE_BAR_UNSAVED_DOT = "Unsaved changes"

    // Toast messages — success feedback after form saves
    const val TOAST_SETTINGS_SAVED = "Settings saved."
    const val SETTINGS_PARTLY_SAVED = "Your other changes were saved, but this one was not: {reason}"
    const val TOAST_SIGN_IN_METHODS_SAVED = "Sign-in methods updated."
    const val TOAST_BRANDING_SAVED = "Branding saved."
    const val TOAST_EMAIL_DELIVERY_SAVED = "Email delivery settings saved."
    const val TOAST_EMAIL_TEST_SENT = "Test email sent."
    const val TOAST_IDP_SAVED = "Identity provider settings saved."
    const val TOAST_IDP_DELETED = "Identity provider deleted."
    const val TOAST_PROFILE_UPDATED = "Profile updated successfully."
    const val TOAST_PASSWORD_CHANGED = "Password changed successfully."
    const val TOAST_MFA_SETUP =
        "Authenticator set up successfully. Your account is now protected with two-factor authentication."
    const val TOAST_PROFILE_SAVED = "Profile saved."
    const val TOAST_RESET_EMAIL_SENT = "Password reset email sent successfully."
    const val TOAST_UNLOCKED = "Account unlocked successfully."
    const val TOAST_USER_DISABLED = "User disabled."
    const val TOAST_USER_ENABLED = "User enabled."
    const val TOAST_USER_SESSIONS_REVOKED = "All sessions revoked."
    const val TOAST_SESSION_REVOKED = "Session revoked."
    const val TOAST_WORKSPACE_SESSIONS_REVOKED = "All sessions revoked."
    const val TOAST_VERIFICATION_SENT = "Verification email sent."
    const val TOAST_PASSKEY_REVOKED = "Passkey revoked."
    const val TOAST_IDENTITY_UNLINKED = "Identity unlinked."
    const val TOAST_PASSKEYS_RESET = "All passkeys reset for this user."
    const val TOAST_MFA_RESET = "MFA reset for this user."
    const val TOAST_CONSENT_REVOKED = "Application access revoked."
    const val TOAST_ROLE_USER_ASSIGNED = "User assigned to role."
    const val TOAST_ROLE_USER_REMOVED = "User removed from role."
    const val TOAST_GROUP_MEMBER_ADDED = "Member added to group."
    const val TOAST_GROUP_MEMBER_REMOVED = "Member removed from group."

    // Sign-in errors
    const val SIGN_IN_WRONG_WORKSPACE =
        "This sign-in does not belong to this workspace. Please sign in again."

    // Portal — navigation and shell
    const val PORTAL_SIGN_OUT = "Sign out"
    const val PORTAL_MY_ACCOUNT = "My Account"
    const val PORTAL_ACCOUNT = "Account"

    // Portal — app launcher
    const val LAUNCHER_NAV = "Applications"
    const val LAUNCHER_PAGE_TITLE = "Applications"
    const val LAUNCHER_PAGE_SUBTITLE = "Apps you can access in this workspace"
    const val LAUNCHER_OPEN_IN_NEW_TAB = "Open in a new tab"
    const val LAUNCHER_EMPTY_TITLE = "No applications available"
    const val LAUNCHER_EMPTY_BODY =
        "Ask your workspace admin to grant you access to one or more applications."

    // Portal — login page (account portal entry)
    const val PORTAL_LOGIN_TITLE = "Account"
    const val PORTAL_LOGIN_SUBTITLE = "Sign in to manage your account"
    const val PORTAL_LOGIN_USERNAME = "Username"
    const val PORTAL_LOGIN_USERNAME_PLACEHOLDER = "Enter your username"
    const val PORTAL_LOGIN_PASSWORD = "Password"
    const val PORTAL_LOGIN_PASSWORD_PLACEHOLDER = "Enter your password"
    const val PORTAL_LOGIN_SUBMIT = "Sign in"
    const val PORTAL_LOGIN_FORGOT = "Forgot password?"

    // Portal — navigation labels
    const val PORTAL_NAV_PROFILE = "Profile"
    const val PORTAL_NAV_SECURITY = "Security"
    const val PORTAL_NAV_MFA = "Two-Factor Auth"
    const val PORTAL_NAV_SESSIONS = "Sessions"
    const val PORTAL_NAV_APP_ACCESS = "App access"
    const val PORTAL_APP_ACCESS_TITLE = "App access"
    const val PORTAL_APP_ACCESS_SUBTITLE = "Applications you allowed to access your account."
    const val PORTAL_APP_ACCESS_EMPTY = "You haven't allowed any application to access your account."
    const val PORTAL_APP_ACCESS_COL_APP = "Application"
    const val PORTAL_APP_ACCESS_COL_CAN = "Can"
    const val PORTAL_APP_ACCESS_APPROVED = "Allowed on {0}"
    const val PORTAL_APP_ACCESS_REVOKE = "Remove access"
    const val PORTAL_APP_ACCESS_REVOKE_CONFIRM =
        "Remove {0}'s access? You'll be signed out of it, and it will ask for your permission again next time."
    const val PORTAL_APP_ACCESS_REVOKED = "Access removed."
    const val PORTAL_TOPBAR_TITLE = "Account settings"

    // Portal — profile page
    const val PORTAL_PROFILE_TITLE = "Profile"
    const val PORTAL_PROFILE_SUBTITLE = "Manage your personal information"
    const val PORTAL_PROFILE_USERNAME = "Username"
    const val PORTAL_PROFILE_USERNAME_HINT = "Only an administrator can change your username."
    const val PORTAL_USERNAME_HINT = "You sign in with it. You can change it once every 30 days."
    const val PORTAL_USERNAME_COOLDOWN = "You can change your username again on {0}."
    const val PORTAL_USERNAME_SAVE = "Change username"
    const val PORTAL_USERNAME_CONFIRM =
        "Change your username? You'll sign in with the new one, and you can't change it again for 30 days."
    const val PORTAL_USERNAME_CHANGED = "Username changed."
    const val PORTAL_USERNAME_TOO_MANY = "Too many attempts. Try again in an hour."
    const val PORTAL_PROFILE_EMAIL = "Email address"
    const val PORTAL_PROFILE_FULL_NAME = "Full name"
    const val PORTAL_PROFILE_SAVE = "Save changes"
    const val PORTAL_DANGER_ZONE = "Danger zone"
    const val PORTAL_DELETE_ACCOUNT_TITLE = "Delete account"
    const val PORTAL_DELETE_ACCOUNT_DESC =
        "Permanently deletes your account, profile, and all associated data. This cannot be undone."
    const val PORTAL_DELETE_ACCOUNT_BUTTON = "Delete account"
    const val PORTAL_DELETE_CONFIRM_PREFIX = "Type "
    const val PORTAL_DELETE_CONFIRM_BUTTON = "Confirm delete"

    // Portal — security page
    const val PORTAL_SECURITY_TITLE = "Security"
    const val PORTAL_CHANGE_PASSWORD_SUBTITLE = "Change your account password"
    const val PORTAL_SESSIONS_REVOKE_OTHERS_CONFIRM =
        "Sign out of all other sessions? Only your current session will remain active."
    const val PORTAL_SESSIONS_REVOKE_CONFIRM =
        "Revoke this session? The user will be signed out immediately."
    const val PORTAL_SECURITY_CHANGE_PASSWORD = "Change password"
    const val PORTAL_SECURITY_CURRENT_PASSWORD = "Current password"
    const val PORTAL_SECURITY_SIGNOUT_NOTE = "Changing your password signs you out of all active sessions"
    const val PORTAL_SECURITY_ACTIVE_SESSIONS = "Active sessions"
    const val PORTAL_SECURITY_SESSIONS_SUBTITLE = "Devices currently signed into your account"
    const val PORTAL_SECURITY_REVOKE_OTHERS = "Revoke all others"
    const val PORTAL_SECURITY_NO_SESSIONS = "No active sessions found."
    const val PORTAL_SECURITY_TABLE_DEVICE = "Device / IP"
    const val PORTAL_SECURITY_TABLE_STARTED = "Started"
    const val PORTAL_SECURITY_TABLE_EXPIRES = "Expires"
    const val PORTAL_SECURITY_CURRENT_PILL = "Current"
    const val PORTAL_SECURITY_REVOKE = "Revoke"

    // Portal — MFA page
    const val PORTAL_MFA_TITLE = "Two-Factor Authentication"
    const val PORTAL_MFA_SUBTITLE = "Protect your account with an authenticator app"
    const val PORTAL_MFA_AUTHENTICATOR_APP = "Authenticator app"
    const val PORTAL_MFA_ACTIVE = "Active"
    const val PORTAL_MFA_PROTECTING = "Two-factor authentication is protecting your account."
    const val PORTAL_MFA_SIGNIN_HINT =
        "When you sign in you'll be asked for a 6-digit code from your authenticator app."
    const val PORTAL_MFA_REMOVE = "Remove authenticator"
    const val PORTAL_MFA_REMOVE_WARNING =
        "This will remove your authenticator app and disable two-factor authentication. " +
            "Your account will only be protected by your password."
    const val PORTAL_MFA_REMOVE_CONFIRM = "Yes, remove authenticator"
    const val PORTAL_MFA_CANCEL = "Cancel"
    const val PORTAL_MFA_NOT_CONFIGURED = "Not configured"
    const val PORTAL_MFA_SETUP_INTRO =
        "Use an authenticator app to generate one-time codes. Once enabled, you'll need your phone " +
            "every time you sign in. Save your recovery codes somewhere safe before finishing setup."
    const val PORTAL_MFA_COMPATIBLE_APPS = "Compatible Apps"
    const val PORTAL_MFA_SETUP_BUTTON = "Set up authenticator"
    const val PORTAL_MFA_SCAN_INSTRUCTION =
        "Open your authenticator app and scan the QR code below to add your account."
    const val PORTAL_MFA_MANUAL_KEY = "Can't scan? Enter this key manually: "
    const val PORTAL_MFA_RECOVERY_CODES_INTRO =
        "If you ever lose access to your authenticator app, use one of these codes to sign in. " +
            "Each code works only once."
    const val PORTAL_MFA_SAVE_CODES =
        "Save these codes now. They won't be shown again after you leave this page."
    const val PORTAL_MFA_COPY_CODES = "Copy codes"
    const val PORTAL_MFA_VERIFY_INSTRUCTION =
        "Enter the 6-digit code shown in your authenticator app to confirm everything is working."
    const val PORTAL_MFA_VERIFICATION_CODE = "Verification code"
    const val PORTAL_MFA_CONFIRM_SETUP = "Confirm setup"
    const val PORTAL_MFA_STEP_SCAN = "Scan this QR code"
    const val PORTAL_MFA_STEP_SAVE_CODES = "Save your recovery codes"
    const val PORTAL_MFA_STEP_VERIFY = "Verify your setup"
    const val PORTAL_MFA_CODES_SAVED = "I've saved my recovery codes in a safe place"

    // Portal — recovery codes card (MFA page) and the codes a first passkey comes with
    const val PORTAL_RECOVERY_CODES_TITLE = "Recovery codes"
    const val PORTAL_RECOVERY_CODES_LEFT =
        "{0} of 8 left. Each one signs you in once if you lose your passkey or authenticator app."
    const val PORTAL_RECOVERY_CODES_GENERATE = "Generate new codes"
    const val PORTAL_RECOVERY_CODES_CONFIRM = "Your old codes stop working."
    const val PORTAL_RECOVERY_CODES_ERROR = "We couldn't confirm it's you. Try again."
    const val PORTAL_RECOVERY_CODES_DONE = "Done"
    const val PASSKEY_RECOVERY_CODES_INTRO =
        "Your passkey comes with recovery codes. Each one signs you in once if you lose your passkey."

    // Portal — passkeys page
    const val PORTAL_NAV_PASSKEYS = "Passkeys"
    const val PORTAL_PASSKEYS_TITLE = "Passkeys"
    const val PORTAL_PASSKEYS_INTRO = "Sign in without a password using your device's biometrics or a hardware key."

    const val PORTAL_PASSKEYS_ADD_BUTTON = "Add a passkey"
    const val PORTAL_PASSKEYS_EMPTY_STATE = "You have no passkeys enrolled yet."
    const val PORTAL_PASSKEYS_CODES_REVOKED = "Your recovery codes stopped working when you removed a passkey."
    const val PORTAL_PASSKEYS_CODES_REVOKED_LINK = "Generate a new set."
    const val PORTAL_PASSKEYS_ADDED_ON = "Added"
    const val PORTAL_PASSKEYS_LAST_USED = "Last used"
    const val PORTAL_PASSKEYS_RENAME = "Rename"
    const val PORTAL_PASSKEYS_REVOKE = "Remove"
    const val PASSKEY_ADD_DIALOG_TITLE = "Add a passkey"
    const val PASSKEY_RENAME_DIALOG_TITLE = "Rename passkey"
    const val PASSKEY_REMOVE_CONFIRM = "Remove passkey \"{name}\"?"

    // Passkey inline components — error messages and form labels
    const val PASSKEY_CANCEL_BUTTON = "Cancel"
    const val PASSKEY_ERROR_ALREADY_ENROLLED = "That passkey is already registered on this account."
    const val PASSKEY_ERROR_CANCELLED = "Passkey action was cancelled."
    const val PASSKEY_ERROR_GENERIC = "We couldn't complete that. Please try again."
    const val PASSKEY_ERROR_UNSUPPORTED = "This browser doesn't support passkeys."
    const val PASSKEY_ERROR_VERIFICATION = "Your device could not be verified. Try a different passkey."
    const val PASSKEY_NAME_LABEL = "Passkey name"
    const val PASSKEY_NAME_PLACEHOLDER = "e.g. My phone"
    const val PASSKEY_SAVE_BUTTON = "Save"

    // Portal — confirm dialog
    const val PORTAL_CONFIRM_TITLE = "Confirm"
    const val PORTAL_CONFIRM_CANCEL = "Cancel"
    const val PORTAL_CONFIRM_OK = "Confirm"

    // Portal — user menu (avatar dropdown)
    const val PORTAL_USER_MENU_OPEN = "Open user menu"

    // Portal — connected accounts section (profile page)
    const val CONNECTED_ACCOUNTS_TITLE = "Connected accounts"
    const val CONNECTED_ACCOUNTS_SUBTITLE = "Social providers linked to your account"
    const val CONNECTED_ACCOUNTS_EMPTY = "No social accounts connected."
    const val CONNECTED_ACCOUNTS_DISCONNECT = "Disconnect"
    const val CONNECTED_ACCOUNTS_DISCONNECTED = "Account disconnected."
    const val CONNECTED_ACCOUNTS_DISCONNECT_CONFIRM =
        "Disconnect this account? You won't be able to sign in with it any more."
    const val CONNECTED_ACCOUNTS_ONLY_WAY =
        "This is your only way to sign in, so it can't be disconnected. Add another way to sign in first."

    // Impersonation banner (portal) — shown when an admin acts as a tenant user
    const val IMPERSONATION_BANNER_LEAD = "Impersonating"
    const val IMPERSONATION_BANNER_SIGNED_IN_AS = "Signed in as"
    const val IMPERSONATION_BANNER_AUDITED = "actions are recorded"
    const val IMPERSONATION_BANNER_END = "End session"
    const val IMPERSONATION_DISABLED_TOOLTIP = "Unavailable during impersonation"

    // Admin user-detail page — Impersonate action
    const val ADMIN_RESET_EMAIL_NEEDS_SMTP = "Set up email delivery to enable password reset emails"
    const val APP_DEFAULT_ROLE_SELECT_LABEL = "Default role"
    const val APP_DEFAULT_ROLE_PLACEHOLDER = "Select a role…"
    const val APP_SIGN_IN_LABEL = "Sign-in"
    const val APP_NO_INTERACTIVE_SIGN_IN =
        "None. This client has no interactive grant, so it never signs users in and needs no redirect URIs."
    const val ADMIN_SECURITY_SESSIONS_PER_APP_LABEL = "Sessions per application"
    const val ADMIN_SECURITY_SESSIONS_NO_LIMIT = "No limit"
    const val ADMIN_SECURITY_SESSIONS_PER_APP_HINT =
        "How many active sessions a user may hold in one application, for example one per device. " +
            "A new sign-in past the limit ends that user's oldest session in the app; other apps " +
            "are not affected. Leave empty for no limit."
    const val ADMIN_TOPBAR_SEARCH_LABEL = "Search users"
    const val ADMIN_TOPBAR_SEARCH_PLACEHOLDER = "Search users, apps, settings\u2026"
    const val ADMIN_USERS_FILTER_LABEL = "Filter users"
    const val ADMIN_USERS_FILTER_PLACEHOLDER = "Filter by username, email, name or exact subject…"
    const val ADMIN_ROLE_CHILD_PICKER_LABEL = "Role to include"
    const val ADMIN_GROUP_ROLE_PICKER_LABEL = "Role to add"

    const val BRANDING_COLOR_PICKER_SUFFIX = "color"
    const val BRANDING_COLOR_HEX_SUFFIX = "hex value"
    const val BRANDING_PREVIEW_SAMPLE_APP = "Your app"
    const val BRANDING_PREVIEW_SAMPLE_EMAIL = "you@example.com"

    const val IMPERSONATE_BUTTON = "Impersonate user"
    const val IMPERSONATE_CONFIRM =
        "You will be signed into the portal as this user. " +
            "All actions are recorded in the audit log."
    const val IMPERSONATION_ACTIVE_HEADING = "Impersonation in progress"
    const val IMPERSONATION_ACTIVE_USER = "Signed in as"
    const val IMPERSONATION_ACTIVE_SINCE = "Started"
    const val IMPERSONATION_STOP_BUTTON = "End impersonation"
    const val IMPERSONATION_STOP_CONFIRM =
        "End this impersonation session? You return to your own admin session, which was never " +
            "signed out."

    /**
     * Names the session that is about to be ended.
     *
     * The route has always revoked a prior impersonation before starting a new one, so this is a
     * description of what happens rather than a question about what should.
     */
    fun impersonateReplaceConfirm(currentTarget: String): String =
        "You are already impersonating $currentTarget. Starting a new session ends that one. Continue?"

    const val IMPERSONATE_FAILED_DISABLED = "Cannot impersonate a disabled user."
    const val IMPERSONATE_FAILED_LOCKED = "Cannot impersonate a temporarily locked user."
    const val IMPERSONATE_FAILED_GENERIC = "Could not start impersonation."

    // Disabled-state tooltips on the Impersonate button
    const val IMPERSONATE_BLOCKED_DISABLED = "Cannot impersonate a disabled user."
    const val IMPERSONATE_BLOCKED_LOCKED = "Cannot impersonate a temporarily locked user."
    const val IMPERSONATE_BLOCKED_PENDING = "Cannot impersonate a user who hasn't activated their account."

    // Invite Users feature
    const val INVITE_WELCOME_TITLE = "Welcome to"
    const val INVITE_ACCEPT_SUBTITLE = "Set a password to activate your account."
    const val INVITE_ACCEPT_SUBMIT = "Activate account"
    const val INVITE_ACCEPT_SUCCESS = "Your password has been set. Your account is now active."
    const val INVITE_ACCEPT_SIGN_IN = "Sign in to your account"
    const val INVITE_ACCEPT_SIGNED_IN = "Your password has been set and you're signed in."
    const val INVITE_ACCEPT_CONTINUE_TO_APP = "Continue to {0}"
    const val INVITE_ACCEPT_FORM_EXPIRED = "This form expired. Enter your new password again."

    // Admin: the application an invite returns the user to
    const val INVITE_APP_LABEL = "Return to application"
    const val INVITE_APP_NONE = "None (account portal)"
    const val INVITE_APP_KEEP = "Keep current application"
    const val INVITE_APP_HINT =
        "After setting a password the user is signed in and sent to this application's launcher URL."
    const val INVITE_RESEND_BUTTON = "Resend invite"
    const val INVITE_TOKEN_INVALID = "This invite link has expired or has already been used."
    const val INVITE_LOGIN_BLOCKED =
        "This account has a pending invitation. Check your email for the invite link, " +
            "or ask your administrator to resend it."
    const val INVITE_RADIO_SEND = "Email them an invitation"
    const val INVITE_RADIO_SEND_HINT = "They choose their own password from a link that works once."
    const val INVITE_RADIO_PASSWORD = "Set a password now"
    const val INVITE_RADIO_PASSWORD_HINT = "You pass it to them yourself. No email is sent."
    const val INVITE_RADIO_SMTP_HINT =
        "SMTP is not configured for this workspace. Set it up in Settings \u203a Email delivery to enable invite emails."
    const val TOAST_INVITE_SENT = "Invite email sent."
    const val TOAST_INVITE_RESENT = "Invite resent."
    const val TOAST_INVITE_SEND_FAILED =
        "User created, but the invite email could not be sent. Resend it from this page."
    const val BADGE_INVITE_PENDING = "Invite pending"

    // Key rotation
    const val TOAST_KEY_ROTATED =
        "Signing key rotated. The previous key remains active for token verification until retired."
    const val TOAST_KEY_RETIRED = "Key retired. Tokens signed with this key will no longer be accepted."

    // APIs / RFC 8707 Resource Indicators (v1.18.0)
    const val API_NAV_LABEL = "APIs"
    const val API_PAGE_TITLE = "APIs"
    const val API_PAGE_SUBTITLE =
        "An API is something your applications call with a token. Each one has an audience identifier, " +
            "sent as the aud claim, and a list of scopes it accepts."
    const val API_EMPTY_LINE = "No APIs yet."
    const val API_EMPTY_ACTION = "Register API"
    const val API_LIST_COLUMN_API = "API"
    const val API_LIST_COLUMN_SCOPES = "Scopes"
    const val API_LIST_COLUMN_USED_BY = "Used by"
    const val API_LIST_COLUMN_STATUS = "Status"
    const val API_LIST_ANY_SCOPE = "Any scope"
    const val API_LIST_ANY_SCOPE_NOTE =
        "means no scopes are listed, so a token for that API keeps every scope the application asked for."
    const val API_LIST_MORE = "+{count} more"
    const val API_LIST_MORE_APPS = "+{count}"
    const val API_LIST_NOT_USED = "\u2014"
    const val API_LIST_NOT_USED_LABEL = "Not used yet"
    const val API_APP_DISABLED = "(disabled)"
    const val API_STATUS_ENABLED = "Enabled"
    const val API_STATUS_DISABLED = "Disabled"
    const val API_ADD = "Register API"
    const val API_FORM_NEW_TITLE = "Register API"
    const val API_SECTION_IDENTITY = "Identity"
    const val API_FIELD_IDENTIFIER = "Audience identifier"
    const val API_FIELD_IDENTIFIER_HINT_NEW =
        "The aud claim your API checks: a URI such as https://api.example.com or a stable name such as " +
            "payment-api. It cannot be changed later."
    const val API_FIELD_IDENTIFIER_HINT_LOCKED = "The aud claim your API checks. It cannot be changed."
    const val API_FIELD_NAME = "Name"
    const val API_FIELD_NAME_HINT = "Shown in this console only."
    const val API_FIELD_DESCRIPTION = "Description"
    const val API_SCOPES_HEADING = "Scopes"
    const val API_SCOPES_HINT =
        "Tokens for this API are narrowed to these. The description is what users read on the consent screen."
    const val API_SCOPES_EMPTY =
        "No scopes listed. Tokens are not narrowed: an application keeps every scope it asks for."
    const val API_SCOPES_TEXT_LABEL = "Scopes, one per line"
    const val API_SCOPES_TEXT_HINT =
        "One scope per line. Text after the scope, on the same line, becomes its consent description."
    const val API_SCOPES_COLUMN_SCOPE = "Scope"
    const val API_SCOPES_COLUMN_DESCRIPTION = "Shown to users as"
    const val API_SCOPES_NAME_LABEL = "Scope name"
    const val API_SCOPES_DESCRIPTION_LABEL = "Consent description"
    const val API_SCOPES_DESCRIPTION_PLACEHOLDER = "Optional"
    const val API_SCOPES_REMOVE = "Remove"
    const val API_SCOPES_ADD = "Add scope"
    const val API_SCOPES_EDIT_AS_TEXT = "Edit as text"
    const val API_SCOPES_EDIT_AS_ROWS = "Edit as rows"
    const val API_SCOPES_ROW_INVALID =
        "Use up to {max} letters, digits and symbols, with no spaces, quotes or backslashes, and list each " +
            "scope once."
    const val API_SCOPES_ERROR_INVALID =
        "Not a valid scope: {scopes}. A scope is up to {max} letters, digits and symbols, with no spaces, " +
            "quotes or backslashes."
    const val API_SCOPES_ERROR_TOO_MANY = "An API can list at most {max} scopes."
    const val API_SCOPES_ERROR_DUPLICATE = "Listed more than once: {scopes}."
    const val API_USED_BY_HEADING = "Used by"
    const val API_USED_BY_HINT = "Applications authorized to request tokens for this API."
    const val API_USED_BY_EMPTY = "No application is authorized for this API yet."
    const val API_DISABLE_TITLE = "Disable this API"
    const val API_DISABLE_HINT =
        "Applications get an invalid_target error on their next token request. Tokens already issued work " +
            "until they expire."
    const val API_DISABLE_BUTTON = "Disable"
    const val API_DISABLE_CONFIRM =
        "Disable {name}? Applications get an invalid_target error on their next token request for it."
    const val API_ENABLE_TITLE = "This API is disabled"
    const val API_ENABLE_HINT = "Token requests for it are refused. Enable it to resume."
    const val API_ENABLE_BUTTON = "Enable"
    const val API_DELETE_CARD_TITLE = "Delete this API"
    const val API_DELETE_CARD_HINT_NONE = "Removes it. No application is authorized for it."
    const val API_DELETE_CARD_HINT_ONE =
        "Removes it and its 1 application authorization. Tokens already issued work until they expire."
    const val API_DELETE_CARD_HINT_MANY =
        "Removes it and its {count} application authorizations. Tokens already issued work until they expire."
    const val API_DELETE_TITLE = "Delete API"
    const val API_DELETE_INTRO = "Deleting {api} can't be undone."
    const val API_DELETE_EFFECT_REFUSED = "Token requests for it are refused at once."
    const val API_DELETE_EFFECT_TOKENS = "Tokens already issued for it aren't revoked. They work until they expire."
    const val API_DELETE_EFFECT_AUTHORIZATIONS = "Every application authorized for it loses that authorization."
    const val API_DELETE_EFFECT_AUDIT = "Its audit log entries are kept."
    const val API_DELETE_CONFIRM_LABEL = "Type the audience identifier {identifier} to confirm"
    const val API_DELETE_BUTTON = "Delete API"
    const val API_DELETE_MISMATCH = "Type the audience identifier exactly to confirm. Nothing was deleted."
    const val API_ERROR_IDENTIFIER = "Invalid audience identifier: {reason}."
    const val API_ERROR_NAME = "Name is required."
    const val API_ERROR_IDENTIFIER_TAKEN = "An API with that audience identifier already exists."
    const val API_ERROR_NOT_FOUND = "API not found."
    const val API_AUTHORIZED_CLIENTS_HEADING = "Authorized APIs"
    const val API_AUTHORIZED_CLIENTS_HINT =
        "Tick each API this client is allowed to request as the audience of a client-credentials token."
    const val API_AUTHORIZED_CLIENTS_EMPTY_LINE = "No APIs in this workspace yet."
    const val API_AUTHORIZED_CLIENTS_EMPTY_CTA = "Register API"
    const val API_AUTHORIZED_CLIENTS_ALL = "All"
    const val API_AUTHORIZED_CLIENTS_NONE = "None"
    const val TOAST_API_CREATED = "API registered."
    const val TOAST_API_UPDATED = "API updated."
    const val TOAST_API_DISABLED = "API disabled."
    const val TOAST_API_ENABLED = "API enabled."
    const val TOAST_API_DELETED = "API deleted."
    const val TOAST_AUTHORIZED_APIS_UPDATED = "Authorized APIs updated."

    // Grant types
    const val GRANT_TYPES_LABEL = "Grant types"
    const val GRANT_TYPES_HINT =
        "Which OAuth2 grants this application may use. Only the selected grants will be accepted at the " +
            "token endpoint."
    const val GRANT_AUTHORIZATION_CODE_HINT = "Browser sign-in. Requires at least one redirect URI."
    const val GRANT_CLIENT_CREDENTIALS_HINT =
        "Machine-to-machine. No user and no redirect URI. Confidential applications only."
    const val GRANT_REFRESH_TOKEN_HINT = "Allows exchanging a refresh token for a new access token."
    const val AUTHORIZED_APIS_CARD_TITLE = "Authorized APIs"
    const val AUTHORIZED_APIS_CARD_EMPTY_TITLE = "No APIs authorized"
    const val AUTHORIZED_APIS_CARD_EMPTY =
        "Token requests targeting an API will be refused until at least one API is authorized."
    const val AUTHORIZED_APIS_CARD_ACTION = "Manage"

    // Application detail page.
    const val APP_STATUS_ACTIVE = "Active"
    const val APP_STATUS_DISABLED = "Disabled"
    const val APP_OPEN_SIGN_IN = "Open sign-in page"
    const val APP_EDIT = "Edit"
    const val APP_MORE_MENU = "More"
    const val APP_DISABLE = "Disable application"
    const val APP_DISABLE_HINT = "Sign-ins and token requests are refused."
    const val APP_DISABLE_CONFIRM = "Disable {app}? Sign-ins and token requests are refused."
    const val APP_ENABLE = "Enable application"
    const val APP_ENABLE_HINT = "Sign-ins and token requests are accepted again."
    const val APP_DELETE_MENU = "Delete application\u2026"
    const val APP_OVERVIEW = "Overview"
    const val APP_CLIENT_ID = "Client ID"
    const val APP_DESCRIPTION = "Description"
    const val APP_NO_DESCRIPTION = "No description"
    const val APP_ACCESS_TYPE = "Access type"
    const val APP_ACCESS_PUBLIC = "Public"
    const val APP_ACCESS_PUBLIC_MEANING = " \u00b7 runs in a browser or on a device, without a secret"
    const val APP_ACCESS_CONFIDENTIAL = "Confidential"
    const val APP_ACCESS_CONFIDENTIAL_MEANING = " \u00b7 server-side app with a secret"
    const val APP_ACCESS_BEARER_ONLY = "Bearer-only"
    const val APP_ACCESS_BEARER_ONLY_MEANING = " \u00b7 only validates tokens, never signs anyone in"
    const val APP_GRANT_TYPES_NONE = "None"
    const val APP_CONSENT_SCREEN = "Consent screen"
    const val APP_CONSENT_SHOWN = "Shown"
    const val APP_CONSENT_NOT_SHOWN = "Not shown"
    const val APP_TOKEN_LIFETIMES = "Token lifetimes"
    const val APP_TOKEN_LIFETIMES_WORKSPACE = "Workspace defaults"
    const val APP_TOKEN_LIFETIMES_OWN = "Access token set on this application"
    const val APP_TOKEN_LIFETIMES_DETAIL = " \u00b7 access {access}, refresh {refresh}"
    const val DURATION_SECOND = "1 second"
    const val DURATION_SECONDS = "{n} seconds"
    const val DURATION_MINUTE = "1 minute"
    const val DURATION_MINUTES = "{n} minutes"
    const val DURATION_HOUR = "1 hour"
    const val DURATION_HOURS = "{n} hours"
    const val DURATION_DAY = "1 day"
    const val DURATION_DAYS = "{n} days"
    const val APP_REDIRECT_URIS = "Redirect URIs"
    const val APP_REDIRECT_URIS_HINT = "Where users may be sent after signing in. Origins are also allowed for CORS."
    const val APP_REDIRECT_URI_INPUT_LABEL = "New redirect URI"
    const val APP_REDIRECT_URI_PLACEHOLDER = "https://app.example.com/callback"
    const val APP_REDIRECT_URI_ADD = "Add"
    const val APP_REDIRECT_URI_HINT = "Start with https:// (http:// is accepted for localhost only)."
    const val APP_REDIRECT_URI_REMOVE = "Remove"
    const val APP_REDIRECT_URI_REMOVE_CONFIRM = "Remove {uri}? Sign-ins that return to it will fail."
    const val APP_REDIRECT_URI_REQUIRED = "Enter a redirect URI."
    const val APP_SECRET_TITLE = "Client secret"
    const val APP_SECRET_REGENERATE = "Regenerate\u2026"
    const val APP_SECRET_REGENERATE_WARNING = "The current secret stops working immediately."
    const val APP_SECRET_REGENERATE_SUBMIT = "Regenerate"
    const val APP_SECRET_MASKED_LABEL = "Hidden. Only a hash of it is stored."
    const val APP_SECRET_NEW_LABEL = "New client secret"
    const val APP_SECRET_SHOWN_ONCE = "Copy it now. It is shown once."
    const val APP_SECRET_NONE_PUBLIC = "None. Public applications have no secret; they prove who they are with PKCE."
    const val APP_SECRET_NONE_BEARER_ONLY = "None. Bearer-only applications have no secret; they only validate tokens."
    const val APP_LAUNCHER = "Launcher"
    const val APP_LAUNCHER_CONFIGURE = "Configure"
    const val APP_LAUNCHER_URL = "Launcher URL"
    const val APP_LAUNCHER_ICON = "Icon URL"
    const val APP_LAUNCHER_ICON_FALLBACK = "Using letter fallback"
    const val APP_LAUNCHER_VISIBILITY = "Visibility"
    const val APP_LAUNCHER_VISIBLE = "Visible"
    const val APP_LAUNCHER_HIDDEN = "Hidden"
    const val APP_LAUNCHER_ORDER = "Display order"
    const val APP_SIGN_IN_PAGE = "Sign-in page"
    const val APP_SIGN_IN_PAGE_CUSTOMIZE = "Customize"
    const val APP_SIGN_IN_PAGE_WORKSPACE_BEFORE = "Uses the workspace "
    const val APP_SIGN_IN_PAGE_WORKSPACE_LINK = "branding"
    const val APP_SIGN_IN_PAGE_WORKSPACE_AFTER = "."
    const val APP_SIGN_IN_PAGE_OWN = "Shows this application's own tagline or color, over the workspace "
    const val APP_DEFAULT_ROLES = "Default roles"
    const val APP_DEFAULT_ROLES_HINT =
        "Granted to users who sign up through this application. Users an admin creates don't get them."
    const val APP_DEFAULT_ROLES_EMPTY = "None."
    const val APP_DEFAULT_ROLES_ADD = "Add"
    const val APP_DEFAULT_ROLES_REMOVE = "Remove"

    // Delete an application (detail page, More menu).
    const val APP_DELETE_TITLE = "Delete application"
    const val APP_DELETE_INTRO = "Deleting {app} can't be undone."
    const val APP_DELETE_EFFECT_REFUSED = "Sign-ins and token requests with its client ID are refused at once."
    const val APP_DELETE_EFFECT_TOKENS = "Tokens already issued to it aren't revoked. They work until they expire."
    const val APP_DELETE_EFFECT_CLIENT_ID = "Its client ID can't be used again in this workspace."
    const val APP_DELETE_EFFECT_AUDIT = "Its audit log entries are kept."
    const val APP_DELETE_CONFIRM_LABEL = "Type the client ID {clientId} to confirm"
    const val APP_DELETE_BUTTON = "Delete application"
    const val APP_DELETE_MISMATCH = "Type the client ID exactly to confirm. Nothing was deleted."
    const val TOAST_APP_DELETED = "Application deleted."

    // Application forms — token audience
    const val APPLICATION_CONSENT_LABEL = "Ask users for consent"
    const val APPLICATION_CONSENT_DESC =
        "Users approve the scopes this application asks for before it signs them in, once per new scope. " +
            "Turn it off for your own applications."
    const val APPLICATION_AUDIENCE_LABEL = "Token audience"
    const val APPLICATION_AUDIENCE_PLACEHOLDER = "https://api.example.com"
    const val APPLICATION_AUDIENCE_HINT_PREFIX = "Sets the "
    const val APPLICATION_AUDIENCE_HINT_CLAIM = "aud"
    const val APPLICATION_AUDIENCE_HINT_SUFFIX =
        " claim in issued JWTs. Leave blank to use the client ID as the audience."

    // Application forms — per-client access-token lifetime
    const val APPLICATION_TOKEN_EXPIRY_LABEL = "Access token lifetime"
    const val APPLICATION_TOKEN_EXPIRY_HINT_PREFIX = "Seconds, from 60 to 86400. Leave blank to use the workspace's "
    const val APPLICATION_TOKEN_EXPIRY_HINT_SUFFIX = " seconds."

    // Application create and edit forms
    const val APPLICATION_FORM_CREATE_TITLE = "Create application"
    const val APPLICATION_FORM_CREATE_SUBTITLE_PREFIX = "Register a new OAuth2 / OIDC application in the "
    const val APPLICATION_FORM_CREATE_SUBTITLE_SUFFIX = " workspace."
    const val APPLICATION_FORM_EDIT_TITLE = "Edit application"
    const val APPLICATION_FORM_EDIT_SUBTITLE = "Update settings for {name}."
    const val APPLICATION_FORM_BASICS_HEADING = "Basics"
    const val APPLICATION_FORM_SIGN_IN_TOKENS_HEADING = "Sign-in and tokens"
    const val APPLICATION_FORM_REDIRECTS_HEADING = "Redirect URIs"
    const val APPLICATION_FORM_LAUNCHER_HEADING = "Launcher"
    const val APPLICATION_FORM_SIGN_IN_PAGE_HEADING = "Sign-in page"
    const val APPLICATION_FORM_CLIENT_ID = "Client ID"
    const val APPLICATION_FORM_CLIENT_ID_HINT_NEW = "Unique identifier, e.g. my-frontend. Immutable after creation."
    const val APPLICATION_FORM_CLIENT_ID_HINT_LOCKED = "Client ID is immutable, because it may appear in issued tokens."
    const val APPLICATION_FORM_NAME = "Name"
    const val APPLICATION_FORM_DESCRIPTION = "Description"
    const val APPLICATION_FORM_DESCRIPTION_HINT = "Optional."
    const val APPLICATION_FORM_DESCRIPTION_PLACEHOLDER = "Short description of this application"
    const val APPLICATION_FORM_ACCESS_TYPE = "Access type"
    const val APPLICATION_FORM_ACCESS_HINT =
        "Public apps run in a browser or on a device and have no secret. Confidential apps run on a server " +
            "and keep a secret. Bearer-only apps only validate tokens."
    const val APPLICATION_FORM_ACCESS_PUBLIC = "Public (browser, SPA or mobile app, no secret)"
    const val APPLICATION_FORM_ACCESS_CONFIDENTIAL = "Confidential (server-side app with a secret)"
    const val APPLICATION_FORM_ACCESS_BEARER = "Bearer only (resource server, validates tokens only)"
    const val APPLICATION_FORM_REDIRECTS_LABEL = "Redirect URIs"
    const val APPLICATION_FORM_REDIRECTS_HINT =
        "One URI per line. Their origins are automatically CORS-allowed for SPAs in this workspace."
    const val APPLICATION_FORM_LAUNCHER_URL = "Launcher URL"
    const val APPLICATION_FORM_LAUNCHER_URL_HINT =
        "Public URL the launcher tile navigates to. Leave blank to omit this app from the workspace " +
            "launcher. Origin must match one of the redirect URIs above."
    const val APPLICATION_FORM_LAUNCHER_SHOW = "Show in launcher"
    const val APPLICATION_FORM_LAUNCHER_SHOW_DESC = "Hide this app from the launcher without unsetting the URL above."
    const val APPLICATION_FORM_LAUNCHER_ORDER = "Display order"
    const val APPLICATION_FORM_LAUNCHER_ORDER_HINT =
        "Lower numbers appear first. Ties are broken alphabetically by name."
    const val APPLICATION_FORM_TAGLINE = "Tagline"
    const val APPLICATION_FORM_TAGLINE_PLACEHOLDER = "Invoicing for small businesses"
    const val APPLICATION_FORM_TAGLINE_HINT =
        "Shown on the left panel of the split sign-in layout while someone signs in to this application. " +
            "Blank uses the workspace's tagline."
    const val APPLICATION_FORM_BRAND_COLOR = "Brand colour"
    const val APPLICATION_FORM_BRAND_COLOR_HINT =
        "Hex colour for the split layout's panel and this application's icon. Buttons keep the workspace " +
            "accent. Blank uses the workspace colours."
    const val APPLICATION_FORM_SIGN_IN_PAGE_NOTE =
        "The sign-in pages also show this application's name and the icon set under Launcher."

    // Tenant backup / restore (v1.9.0)
    const val BACKUP_NAV_LABEL = "Backup"
    const val BACKUP_PAGE_TITLE = "Backup workspace"
    const val BACKUP_PAGE_SUBTITLE =
        "Export this workspace to an encrypted file. Use the file to restore the workspace " +
            "elsewhere, or to clone it into a staging environment."
    const val BACKUP_PASSPHRASE_LABEL = "Backup passphrase"
    const val BACKUP_PASSPHRASE_HINT =
        "16+ characters. The exported file is unreadable without it. " +
            "Kotauth never stores this passphrase, so keep it somewhere safe."
    const val BACKUP_CONFIRM_PASSPHRASE_LABEL = "Confirm passphrase"
    const val BACKUP_INCLUDE_SIGNING_KEYS_LABEL = "Include RSA signing keys"
    const val BACKUP_INCLUDE_SIGNING_KEYS_DESC =
        "Default off. Including the private signing keys lets the destination tenant verify tokens " +
            "issued before the backup; turn this on only when migrating a live tenant to a new deployment."
    const val BACKUP_INCLUDE_AUDIT_LOG_LABEL = "Include audit log"
    const val BACKUP_INCLUDE_AUDIT_LOG_DESC =
        "Default off. The audit log can be large and may be subject to retention policy."
    const val BACKUP_CONFIRM_SLUG_LABEL = "Type the workspace slug to confirm"
    const val BACKUP_CONFIRM_SLUG_HINT_PREFIX = "Type "
    const val BACKUP_CONFIRM_SLUG_HINT_SUFFIX = " exactly to enable the export button."
    const val BACKUP_DOWNLOAD_BUTTON = "Export & download"

    // Export-page top-of-form scope notice — informational, non-blocking
    const val BACKUP_SCOPE_NOTICE_TITLE = "Some secrets will not be included"
    const val BACKUP_SCOPE_NOTICE_BODY =
        "OAuth client secrets, social provider secrets, SMTP password, MFA seeds, and active sessions are " +
            "redacted from every export. After importing this workspace elsewhere, an operator will need to " +
            "regenerate them before the destination is fully functional."

    // Import-page top-of-form recovery notice — actionable list of what to redo after import
    const val IMPORT_RECOVERY_NOTICE_TITLE = "After import, regenerate these secrets"
    const val IMPORT_RECOVERY_NOTICE_BODY =
        "These items are not in the backup file and must be reconfigured before the imported workspace " +
            "is fully functional:"
    const val IMPORT_RECOVERY_OAUTH_SECRETS =
        "OAuth client secrets: regenerate per application after import."
    const val IMPORT_RECOVERY_SOCIAL_SECRETS =
        "Social provider client secrets: re-enter in Authentication › Sign-in methods."
    const val IMPORT_RECOVERY_SMTP_PASSWORD =
        "SMTP password: re-enter in Settings › Email delivery."
    const val IMPORT_RECOVERY_MFA_SEEDS =
        "MFA TOTP seeds and recovery codes: users must re-enroll after import."
    const val IMPORT_RECOVERY_SESSIONS =
        "Active sessions, authorization codes, and magic-link tokens were never exported."

    const val IMPORT_PAGE_TITLE = "Import workspace from backup"
    const val IMPORT_PAGE_SUBTITLE =
        "Restore a previously exported workspace as a new tenant on this deployment."
    const val IMPORT_FILE_LABEL = "Backup file (.json.enc)"
    const val IMPORT_NEW_SLUG_LABEL = "New workspace slug"
    const val IMPORT_NEW_SLUG_HINT =
        "Lowercase letters, digits, and hyphens. 2 to 50 characters. Must not match an existing workspace."
    const val IMPORT_PASSPHRASE_LABEL = "Backup passphrase"
    const val IMPORT_PASSPHRASE_HINT = "The passphrase used at export time."
    const val IMPORT_SUBMIT_BUTTON = "Import workspace"
    const val IMPORT_LINK_FROM_LIST = "Import from backup"
    const val IMPORT_LINK_FROM_CREATE = "Restoring from a backup? Import instead."

    /**
     * The console's shared vocabulary: column headers, action labels and state words that appear
     * on more than one page.
     *
     * Each was written out at every site, so the same word drifted between them — "Danger zone"
     * stood at four sites and "Active" at five, each free to be edited alone. Words that merely
     * coincide are kept apart: the registration state "Open" is not the "Open" on a row action,
     * and collapsing them would tie two unrelated strings together.
     */
    const val COL_NAME = "Name"
    const val COL_DESCRIPTION = "Description"
    const val COL_STATUS = "Status"
    const val COL_CLIENT_ID = "Client ID"
    const val COL_TYPE = "Type"
    const val COL_EMAIL = "Email"
    const val COL_CREATED = "Created"
    const val COL_EXPIRES = "Expires"
    const val COL_EVENT = "Event"
    const val COL_ROLES = "Roles"

    const val DANGER_ZONE_HEADING = "Danger zone"

    // Workspace delete (Settings → General danger zone).
    const val WORKSPACE_DELETE_TITLE = "Delete this workspace"
    const val WORKSPACE_DELETE_DESC =
        "Signs everyone out and stops its sign-in pages, tokens and admin API. Export a backup first."
    const val WORKSPACE_DELETE_EFFECT_STOPS =
        "Its sign-in pages, tokens, discovery document and admin API stop answering."
    const val WORKSPACE_DELETE_EFFECT_SESSIONS = "Every session is signed out."
    const val WORKSPACE_DELETE_EFFECT_KEPT = "Its data and audit log are kept, and its slug can't be used again."
    const val WORKSPACE_DELETE_REVEAL = "Delete workspace\u2026"
    const val WORKSPACE_DELETE_CONFIRM_LABEL = "Type the workspace slug to confirm the delete"
    const val WORKSPACE_DELETE_BUTTON = "Delete workspace"
    const val TOAST_WORKSPACE_DELETED = "Workspace deleted."

    // Sign-in methods page
    const val SIGN_IN_METHODS_PAGE_SUB = "How people sign in to this workspace's applications."
    const val SIGN_IN_FLOW_HINT = "Whether the sign-in page asks for the identifier on its own first."
    const val SIGN_IN_METHODS_SECTION = "Methods"
    const val SIGN_IN_METHODS_HINT =
        "Anyone enrolled in MFA is asked for a second factor after a password, email or social sign-in. " +
            "A passkey already counts as two."
    const val SIGN_IN_METHODS_PROVIDER_HELD = "Save or discard your changes above before switching a provider."
    const val SIGN_IN_METHODS_COUNT = "{count} of {total} on"
    const val SIGN_IN_METHODS_NONE_ON = "Turn on at least one method, or nobody will be able to sign in."
    const val SIGN_IN_METHODS_PROVIDERS_FOOTER = "Google, GitHub and any OpenID Connect provider are supported."
    const val SIGN_IN_METHODS_LINK_TTL_LABEL = "Link expiry"
    const val SIGN_IN_METHODS_LINK_TTL_HINT =
        "Minutes a sign-in link stays valid after it is sent, from {min} to {max}. " +
            "The email and the confirmation page quote this time."
    const val SIGN_IN_METHODS_LINK_TTL_INVALID = "Link expiry must be between {min} and {max} minutes."
    const val SIGN_IN_METHODS_CODE_LOCKOUT_LABEL = "Lock after failed codes"
    const val SIGN_IN_METHODS_CODE_LOCKOUT_HINT =
        "Codes used up on wrong guesses before the IP address that sent them is refused for the " +
            "lockout duration set in Passwords. The account itself is never locked. 0 turns this off. Maximum {max}."
    const val SIGN_IN_METHODS_CODE_LOCKOUT_INVALID = "Lock after failed codes must be between {min} and {max}."
    const val SIGN_IN_METHODS_PROVIDERS_SECTION = "Sign in with another account"
    const val SIGN_IN_METHODS_PROVIDERS_HINT = "Identity providers. Each one shows as a button on the sign-in page."
    const val SIGN_IN_METHODS_PROVIDERS_NONE = "No identity providers yet."
    const val SIGN_IN_METHODS_ADD_PROVIDER = "Add provider"
    const val SIGN_IN_METHODS_CONFIGURE = "Configure"
    const val AUTH_METHOD_PASSWORD_LABEL = "Password"
    const val AUTH_METHOD_PASSWORD_DESC = "Length and character rules are under Passwords."
    const val AUTH_METHOD_PASSKEY_LABEL = "Passkey"
    const val AUTH_METHOD_PASSKEY_DESC = "Fingerprint, face or device PIN. Users add one from the account portal."
    const val AUTH_METHOD_MAGIC_LINK_LABEL = "Email link"
    const val AUTH_METHOD_MAGIC_LINK_DESC = "A sign-in link sent by email. It works once."
    const val AUTH_METHOD_EMAIL_OTP_LABEL = "Email code"
    const val AUTH_METHOD_EMAIL_OTP_DESC = "A 6-digit code sent by email, entered after the address."
    const val AUTH_METHOD_SOCIAL_GOOGLE_LABEL = "Google"
    const val AUTH_METHOD_SOCIAL_GITHUB_LABEL = "GitHub"

    // Keys the sign-in methods service names for its aggregate provider row; the page lists providers itself.
    const val AUTH_METHOD_EXTERNAL_IDP_LABEL = "External identity providers"
    const val AUTH_METHOD_EXTERNAL_IDP_DESC =
        "Each provider is switched on and off where it is configured."

    const val REQUIREMENT_SMTP_REQUIRED = "SMTP required"
    const val REQUIREMENT_SMTP_LINK = "Set up SMTP"
    const val REQUIREMENT_OAUTH_CREDENTIALS_REQUIRED = "OAuth credentials required"
    const val REQUIREMENT_OAUTH_LINK = "Set up credentials"
    const val AUTH_METHODS_PASSWORD_OFF_WARNING =
        "Disabling passwords requires ≥1 other method and configured SMTP for magic-link recovery."

    // Passkeys card (Authentication → MFA and passkeys — v1.20)
    const val ADMIN_PASSKEYS_ENABLED_LABEL = "Passkey sign-in enabled"

    // Admin rail
    const val ADMIN_RAIL_OVERVIEW = "Overview"
    const val ADMIN_RAIL_APPS = "Apps"
    const val ADMIN_RAIL_DIRECTORY = "Directory"
    const val ADMIN_RAIL_AUTHENTICATION = "Authentication"
    const val ADMIN_RAIL_AUTHENTICATION_SHORT = "Auth"
    const val ADMIN_RAIL_LOGS = "Logs"
    const val ADMIN_RAIL_SETTINGS = "Settings"
    const val ADMIN_RAIL_NO_WORKSPACE_SUFFIX = ". Select a workspace first"

    // Admin sidebar items
    const val ADMIN_NAV_APPLICATIONS = "Applications"
    const val ADMIN_NAV_USERS = "Users"
    const val ADMIN_NAV_GROUPS = "Groups"
    const val ADMIN_NAV_ROLES = "Roles"
    const val ADMIN_NAV_SIGN_IN_METHODS = "Sign-in methods"
    const val ADMIN_NAV_SIGN_UP = "Sign-up"
    const val ADMIN_NAV_PASSWORDS = "Passwords"
    const val ADMIN_NAV_MFA = "MFA and passkeys"
    const val ADMIN_NAV_SESSIONS = "Sessions"
    const val ADMIN_NAV_GENERAL = "General"
    const val ADMIN_NAV_BRANDING = "Branding"
    const val ADMIN_NAV_ACCOUNT_PORTAL = "Account portal"
    const val ADMIN_NAV_EMAIL = "Email delivery"

    // Admin — Signing keys
    const val SIGNING_KEYS_SUBTITLE = "RS256 key pairs used to sign JWTs for this workspace."
    const val SIGNING_KEYS_ROTATE = "Rotate signing key"
    const val SIGNING_KEYS_ROTATE_CONFIRM =
        "Generate a new signing key? The current key will remain active for verification until manually retired."
    const val SIGNING_KEYS_COL_KEY_ID = "Key ID"
    const val SIGNING_KEYS_ACTIVE = "Active"
    const val SIGNING_KEYS_VERIFICATION_ONLY = "Verification only"
    const val SIGNING_KEYS_RETIRED = "Retired"
    const val SIGNING_KEYS_RETIRE = "Retire"
    const val SIGNING_KEYS_RETIRE_CONFIRM =
        "Retire this key? Active sessions and tokens signed by it will immediately stop working. " +
            "This cannot be undone."

    // Admin — API keys
    const val API_KEYS_SUBTITLE = "Machine-to-machine authentication."
    const val API_KEYS_CREATE = "Create API key"
    const val API_KEYS_CREATED = "API key created."
    const val API_KEYS_COPY = "Copy"
    const val API_KEYS_COL_PREFIX = "Prefix"
    const val API_KEYS_COL_SCOPES = "Scopes"
    const val API_KEYS_COL_LAST_USED = "Last used"
    const val API_KEYS_NEVER = "Never"
    const val API_KEYS_BOOTSTRAPPED = "Bootstrapped"
    const val API_KEYS_ACTIVE = "Active"
    const val API_KEYS_REVOKED = "Revoked"
    const val API_KEYS_ENV_MANAGED = "Env-managed"
    const val API_KEYS_ENV_MANAGED_HINT = "Managed via KAUTH_BOOTSTRAP_API_KEYS. Edit the env var to rotate or revoke."
    const val API_KEYS_ENV_MANAGED_ICON = "Bootstrap key information"
    const val API_KEYS_REVOKE = "Revoke"
    const val API_KEYS_REVOKE_CONFIRM = "Revoke this API key? This cannot be undone."
    const val API_KEYS_DELETE = "Delete"
    const val API_KEYS_DELETE_CONFIRM = "Delete this key? It is already revoked, so nothing that uses it will change."
    const val API_KEYS_DETAILS_SECTION = "Key details"
    const val API_KEYS_NAME = "Name"
    const val API_KEYS_NAME_PLACEHOLDER = "e.g. CI/CD pipeline"
    const val API_KEYS_NAME_HINT = "A descriptive label to identify this key."
    const val API_KEYS_EXPIRY = "Expiry"
    const val API_KEYS_EXPIRY_HINT = "Leave blank for keys that never expire."
    const val API_KEYS_SCOPES_SECTION = "Scopes"
    const val API_KEYS_SCOPES_PROMPT = "Select permissions for this key"
    const val API_KEYS_SCOPES_COUNT = "{selected} / {total} selected"
    const val API_KEYS_SCOPES_ALL = "All"
    const val API_KEYS_SCOPES_NONE = "None"
    const val TOAST_API_KEY_REVOKED = "API key revoked."
    const val TOAST_API_KEY_DELETED = "API key deleted."

    // Admin — Claim mappers
    const val CLAIM_MAPPERS_SUBTITLE =
        "Control which user attributes appear as claims in access and ID tokens. " +
            "Changes take effect on the next token issuance."
    const val CLAIM_MAPPERS_CREATE = "Create mapper"
    const val CLAIM_MAPPERS_EDIT = "Edit mapper"
    const val CLAIM_MAPPERS_COL_ATTRIBUTE = "Attribute key"
    const val CLAIM_MAPPERS_COL_CLAIM = "Claim name"
    const val CLAIM_MAPPERS_COL_ACCESS = "Access token"
    const val CLAIM_MAPPERS_COL_ID = "ID token"
    const val CLAIM_MAPPERS_DELETE = "Delete"
    const val CLAIM_MAPPERS_DELETE_CONFIRM =
        "Delete the mapper for '{attribute}'? The '{claim}' claim will stop appearing in tokens."
    const val CLAIM_MAPPERS_INCLUDED = "Included"
    const val CLAIM_MAPPERS_NOT_INCLUDED = "Not included"
    const val CLAIM_MAPPERS_FORM_SUBTITLE = "Project a user attribute into JWT claims under a custom name."
    const val CLAIM_MAPPERS_DETAILS_SECTION = "Mapper details"
    const val CLAIM_MAPPERS_ATTRIBUTE_HINT = "Must match exactly the key set on users via the attributes API."
    const val CLAIM_MAPPERS_CLAIM_HINT =
        "Avoid reserved OIDC names (sub, iss, aud, exp, iat, email, etc.). " +
            "Prefix with 'custom:' to prevent collisions."
    const val CLAIM_MAPPERS_VISIBILITY_SECTION = "Token visibility"
    const val CLAIM_MAPPERS_ACCESS_DESC =
        "Include this claim in the short-lived bearer token sent with API requests."
    const val CLAIM_MAPPERS_ID_DESC =
        "Include this claim in the OIDC id_token consumed by clients to display user info."

    // Admin — Backup and import
    const val BACKUP_OPTIONAL_SECTION = "Optional"
    const val BACKUP_SLUG_LABEL = "Workspace slug"
    const val IMPORT_SOURCE_SECTION = "Source"
    const val IMPORT_DESTINATION_SECTION = "Destination"
    const val IMPORT_KEPT_HEADING = "Kept from the backup, fix when you can"
    const val IMPORT_RESULT_TITLE = "Workspace imported"
    const val IMPORT_RESULT_SUBTITLE =
        "The workspace is ready. These values break today's rules, so the next save of each one will ask for a fix."
    const val IMPORT_RESULT_OPEN = "Open workspace"

    const val ADMIN_NAV_SIGNING_KEYS = "Signing keys"
    const val ADMIN_NAV_API_KEYS = "API keys"
    const val ADMIN_NAV_WEBHOOKS = "Webhooks"
    const val ADMIN_NAV_CLAIM_MAPPERS = "Claim mappers"

    const val ADMIN_SESSIONS_TITLE = "Active sessions"

    // Settings → Email delivery
    const val EMAIL_DELIVERY_TITLE = "Email delivery"
    const val EMAIL_DELIVERY_SUBTITLE = "The mail server that sends verification, password reset and sign-in emails."
    const val EMAIL_DELIVERY_SEND_TEST = "Send test email"
    const val EMAIL_DELIVERY_ENABLE = "Enable email delivery"
    const val EMAIL_DELIVERY_ENABLE_HINT = "When off, verification and reset emails will not be sent."
    const val EMAIL_DELIVERY_SERVER = "Server"
    const val EMAIL_DELIVERY_HOST = "Host"
    const val EMAIL_DELIVERY_PORT = "Port"
    const val EMAIL_DELIVERY_PORT_INVALID = "The SMTP port must be a number between 1 and 65535."
    const val EMAIL_DELIVERY_PORT_HINT = "Common: 25 (SMTP), 465 (SMTPS), 587 (STARTTLS)."
    const val EMAIL_DELIVERY_TLS = "Enable TLS / STARTTLS"
    const val EMAIL_DELIVERY_AUTH = "Authentication"
    const val EMAIL_DELIVERY_USERNAME = "Username"
    const val EMAIL_DELIVERY_PASSWORD = "Password"
    const val EMAIL_DELIVERY_PASSWORD_STORED = "Stored encrypted. Leave blank to keep existing password."
    const val EMAIL_DELIVERY_PASSWORD_NEW = "Enter the SMTP password. It is stored encrypted."
    const val EMAIL_DELIVERY_SENDER = "Sender"
    const val EMAIL_DELIVERY_FROM_ADDRESS = "From address"
    const val EMAIL_DELIVERY_FROM_NAME = "From name"

    // Applications list page
    const val APPLICATIONS_CREATE = "Create application"

    // Sign-up: what an email code does for an address with no account
    const val ADMIN_SECURITY_EMAIL_OTP_SIGNUP_DESC =
        "When on, a code sent to an address with no account creates one at sign-in. " +
            "When off, only existing users can sign in by code. " +
            "Either way the response looks the same, so it never reveals which addresses have accounts."

    // Admin — Account portal: self-service username change
    const val ADMIN_USERNAME_CHANGE_LABEL = "Username"
    const val ADMIN_USERNAME_CHANGE_DESC =
        "Adds an edit field to the profile page. A user can rename themselves once every {days} days. " +
            "Their sessions stay signed in, and tokens issued afterwards carry the new preferred_username."

    // Admin — register-page bot check (Sign-up page)
    const val ADMIN_BOT_CHECK_PROVIDER = "Provider"
    const val ADMIN_BOT_CHECK_SITE_KEY = "Site key"
    const val ADMIN_BOT_CHECK_SECRET_KEY = "Secret key"
    const val ADMIN_BOT_CHECK_SECRET_KEY_HINT = "From the provider's dashboard. Stored encrypted, never shown again."
    const val ADMIN_BOT_CHECK_SECRET_KEY_STORED = "Stored encrypted. Leave blank to keep it."
    const val ADMIN_BOT_CHECK_FAIL_OPEN_LABEL = "Let sign-ups through when the provider can't be reached"
    const val ADMIN_BOT_CHECK_FAIL_OPEN_DESC =
        "Off (recommended): sign-up waits until the provider answers. On: an outage lets sign-ups in unchecked."
    const val ADMIN_BOT_CHECK_UNKNOWN_PROVIDER = "Unknown bot check provider."
    const val ADMIN_BOT_CHECK_KEY_TOO_LONG = "Bot check keys are at most {max} characters."
    const val ADMIN_BOT_CHECK_NEEDS_KEYS =
        "The bot check needs a site key and a secret key before it can be turned on."

    // Admin — Sign-up page
    const val SIGN_UP_TITLE = "Sign-up"
    const val SIGN_UP_SUBTITLE = "Who can create an account, and what is checked before it can be used."
    const val SIGN_UP_REGISTRATION_SECTION = "Registration"
    const val SIGN_UP_OPEN_LABEL = "Let people create their own account"
    const val SIGN_UP_OPEN_DESC_ON = "The sign-in page shows a link to the register page."
    const val SIGN_UP_OPEN_DESC_OFF = "Accounts are created by an admin, by invitation or through provisioning."
    const val SIGN_UP_EMAIL_OTP_LABEL = "Create an account from an email code"
    const val SIGN_UP_NAME_FIELDS_INTRO =
        "Also shapes invite and profile forms. Applications receive the names as given_name and family_name."
    const val SIGN_UP_CHECKS_SECTION = "Checks before the account is usable"
    const val SIGN_UP_VERIFY_EMAIL_LABEL = "Verify the email address"
    const val SIGN_UP_VERIFY_EMAIL_DESC =
        "New users confirm their address before they can sign in. Needs email delivery to be working."
    const val SIGN_UP_BOT_LABEL = "Check for bots"
    const val SIGN_UP_BOT_DESC =
        "Asks the register page to tell people from bots before an account is created. " +
            "The provider's widget loads only while this is on."
    const val SIGN_UP_FORM_SECTION = "What the form asks for"
    const val SIGN_UP_FIELD_FULL_NAME = "Full name"
    const val SIGN_UP_FIELD_FIRST_NAME = "First name"
    const val SIGN_UP_FIELD_LAST_NAME = "Last name"
    const val SIGN_UP_FIELD_USERNAME = "Username"
    const val SIGN_UP_FIELD_EMAIL = "Email"
    const val SIGN_UP_FIELD_PASSWORD = "Password"
    const val SIGN_UP_USERNAME_NOTE = "Username is not asked for, because sign-in is by email."
    const val SIGN_UP_FORM_FOLLOWS = "Follows the name fields above and the identifier chosen in "

    // Admin — Passwords page
    const val PASSWORDS_TITLE = "Passwords"
    const val PASSWORDS_SUBTITLE = "Rules for new passwords, and what happens after repeated wrong ones."
    const val PASSWORDS_SUMMARY_SECTION = "What users are told"
    const val PASSWORDS_SUMMARY_DESC = "Shown under the password field on sign-up and password change."
    const val PASSWORDS_SUMMARY_COMMON = "Common passwords are not accepted."
    const val PASSWORDS_LENGTH_SECTION = "Length and reuse"
    const val PASSWORDS_MIN_LENGTH_LABEL = "Minimum length"
    const val PASSWORDS_HISTORY_LABEL = "Block reuse of the last"
    const val PASSWORDS_HISTORY_HINT = "Passwords a user cannot pick again. 0 allows reuse. Maximum 24."
    const val PASSWORDS_EXPIRY_LABEL = "Expire after"
    const val PASSWORDS_EXPIRY_HINT =
        "Days before a password must be changed. 0 means it never expires. Forced changes tend to " +
            "produce weaker passwords. Leave at 0 unless a policy you follow requires rotation."
    const val PASSWORDS_RULES_SECTION = "A password must"
    const val PASSWORDS_RULE_UPPERCASE = "Contain an uppercase letter"
    const val PASSWORDS_RULE_NUMBER = "Contain a number"
    const val PASSWORDS_RULE_SPECIAL = "Contain a special character"
    const val PASSWORDS_RULE_SPECIAL_HINT = "Any of ! @ # \$ % ^ & * and similar."
    const val PASSWORDS_RULE_COMMON = "Not be a common or breached password"
    const val PASSWORDS_RULE_COMMON_HINT = "Checked against a list of known leaked passwords. Recommended."
    const val PASSWORDS_HIBP_LABEL = "Also check Have I Been Pwned"
    const val PASSWORDS_HIBP_DESC =
        "Checks new passwords against the Have I Been Pwned breach list. Only the first 5 characters " +
            "of the password's SHA-1 hash leave the server. If the service can't be reached the " +
            "password is accepted, so an outage never blocks sign-up."
    const val PASSWORDS_LOCKOUT_SECTION = "Failed attempts"
    const val PASSWORDS_LOCKOUT_ATTEMPTS_LABEL = "Lock the account after"
    const val PASSWORDS_LOCKOUT_ATTEMPTS_HINT =
        "Wrong passwords in a row before the account is locked. 0 turns lockout off. Maximum 100."
    const val PASSWORDS_LOCKOUT_DURATION_LABEL = "Unlock after"
    const val PASSWORDS_LOCKOUT_DURATION_HINT =
        "Minutes before a locked account unlocks on its own, from 1 to 1440. Applies only while lockout is on."

    const val PASSWORDS_MIN_LENGTH_HINT =
        "Between {min} and {max} characters. Length protects more than character rules do. " +
            "12 or more is a good default."

    // Admin — Account portal page
    const val ACCOUNT_PORTAL_TITLE = "Account portal"
    const val ACCOUNT_PORTAL_SUBTITLE = "The pages where users manage their own account."
    const val ACCOUNT_PORTAL_LAYOUT_SECTION = "Navigation layout"
    const val ACCOUNT_PORTAL_LAYOUT_DESC = "How the account portal is laid out for every user of this workspace."
    const val ACCOUNT_PORTAL_LAYOUT_SIDEBAR = "Sidebar"
    const val ACCOUNT_PORTAL_LAYOUT_SIDEBAR_DESC = "Sections down the left. Best when most users are on desktop."
    const val ACCOUNT_PORTAL_LAYOUT_TABS = "Centered tabs"
    const val ACCOUNT_PORTAL_LAYOUT_TABS_DESC = "Sections across the top of one centered column. Best on phones."
    const val ACCOUNT_PORTAL_BRANDING_NOTE = "Colors, logo and font come from "
    const val ACCOUNT_PORTAL_SELF_SERVICE_SECTION = "What users can change themselves"
    const val ACCOUNT_PORTAL_SELF_SERVICE_DESC =
        "Name, password, authenticator app, passkeys and sessions are always available."
    const val ACCOUNT_PORTAL_ADDRESS_SECTION = "Portal address"
    const val ACCOUNT_PORTAL_OPEN = "Open portal"
    const val ACCOUNT_PORTAL_COPY = "Copy"
    const val ACCOUNT_PORTAL_COPIED = "Copied"
    const val ACCOUNT_PORTAL_LAYOUT_INVALID = "Not a recognised portal layout."

    // Admin — Sessions page
    const val SESSIONS_REVOKE_ALL = "Revoke all…"
    const val SESSIONS_REVOKE_ALL_SUBMIT = "Revoke all"
    const val SESSIONS_REVOKE_ALL_CONFIRM =
        "Revoke all {count} sessions? Everyone, including you in other browsers, is signed out."
    const val SESSIONS_REVOKE_ALL_CONFIRM_ONE =
        "Revoke the only active session? Everyone, including you in other browsers, is signed out."
    const val SESSIONS_REVOKE_CONFIRM = "Revoke this session for {user}?"
    const val SESSIONS_FILTER_LABEL = "Filter sessions"
    const val SESSIONS_FILTER_PLACEHOLDER = "Filter by user, application or IP address"
    const val SESSIONS_COL_USER = "User"
    const val SESSIONS_MACHINE = "Machine to machine"

    // Admin — Logs page
    const val LOGS_TITLE = "Audit log"
    const val LOGS_TABS_LABEL = "Event category"
    const val LOGS_TAB_ALL = "All"
    const val LOGS_TAB_SIGN_INS = "Sign-ins"
    const val LOGS_TAB_TOKENS = "Tokens"
    const val LOGS_TAB_ADMIN = "Admin changes"
    const val LOGS_TAB_FAILURES = "Failures"
    const val LOGS_SEARCH_LABEL = "Search events"
    const val LOGS_SEARCH_PLACEHOLDER = "Search by user, application or IP address"
    const val LOGS_RANGE_LABEL = "Time range"
    const val LOGS_RANGE_1H = "Last hour"
    const val LOGS_RANGE_24H = "Last 24 hours"
    const val LOGS_RANGE_7D = "Last 7 days"
    const val LOGS_RANGE_30D = "Last 30 days"
    const val LOGS_COL_TIME = "Time"
    const val LOGS_COL_USER = "User"
    const val LOGS_COL_APPLICATION = "Application"
    const val LOGS_COL_IP = "IP address"
    const val LOGS_EMPTY = "No events match."
    const val LOGS_CLEAR_FILTERS = "Clear filters"
    const val LOGS_FOOTER =
        "{rows} rows, {events} events. Identical events in a row are grouped. Open one to see the time span."
    const val LOGS_COUNT_BADGE = "× {n}"
    const val LOGS_TOTAL_CAPPED = "{cap}+ events match. Narrow the range or search to reach older ones."
    const val LOGS_DETAIL_CODE = "Event code"
    const val LOGS_DETAIL_OUTCOME = "Outcome"
    const val LOGS_DETAIL_TIME = "Exact time"
    const val LOGS_DETAIL_SPAN = "Time span"
    const val LOGS_DETAIL_BROWSER = "Browser"
    const val LOGS_EVENT_SESSION_CREATED = "Signed in"
    const val LOGS_EVENT_LOGIN_SUCCESS = "First step passed"
    const val LOGS_EVENT_UNKNOWN = "Unrecognised event"
    const val LOGS_OUTCOME_SUCCEEDED = "Succeeded"
    const val LOGS_OUTCOME_FAILED = "Failed"
    const val LOGS_OUTCOME_SENT = "Sent"
    const val LOGS_OUTCOME_BLOCKED = "Blocked"

    // Admin — webhook endpoint detail
    const val WEBHOOK_ENABLED = "Enabled"
    const val WEBHOOK_DISABLED = "Disabled"
    const val WEBHOOK_HEALTH_HEALTHY = "Healthy"
    const val WEBHOOK_HEALTH_SOME_FAILURES = "Some failures"
    const val WEBHOOK_HEALTH_FAILING = "Failing"
    const val WEBHOOK_HEALTH_NO_DELIVERIES = "No deliveries yet"
    const val WEBHOOK_SEND_TEST = "Send test event"
    const val WEBHOOK_TEST_SENT = "Test event sent."
    const val WEBHOOK_EDIT = "Edit"
    const val WEBHOOK_MORE = "More"
    const val WEBHOOK_DISABLE = "Disable endpoint"
    const val WEBHOOK_DISABLE_HINT = "Events are dropped, not queued."
    const val WEBHOOK_ENABLE = "Enable endpoint"
    const val WEBHOOK_DELETE = "Delete endpoint…"
    const val WEBHOOK_DELETE_CONFIRM = "Delete this endpoint? Its delivery history is deleted too."
    const val WEBHOOK_DELETE_SUBMIT = "Delete endpoint"
    const val WEBHOOK_FAILING_ALL = "This endpoint failed {bad} of its last {total} deliveries, all with {error}."
    const val WEBHOOK_FAILING_MOST_RECENT =
        "This endpoint failed {bad} of its last {total} deliveries, most recently with {error}."
    const val WEBHOOK_FAILING_CHECK = "Check that the URL is still right."
    const val WEBHOOK_DELIVERIES = "Deliveries"
    const val WEBHOOK_FILTER_LABEL = "Show deliveries"
    const val WEBHOOK_FILTER_ALL = "All"
    const val WEBHOOK_FILTER_FAILED = "Failed or retrying"
    const val WEBHOOK_COL_RESULT = "Result"
    const val WEBHOOK_COL_HTTP = "HTTP"
    const val WEBHOOK_COL_ATTEMPTS = "Attempts"
    const val WEBHOOK_SHOWING_NEWEST = "Showing the newest {n}."
    const val WEBHOOK_EMPTY_FAILED = "No failed deliveries."
    const val WEBHOOK_EMPTY = "No deliveries yet."
    const val WEBHOOK_RESULT_DELIVERED = "Delivered"
    const val WEBHOOK_RESULT_RETRYING = "Retrying"
    const val WEBHOOK_RESULT_QUEUED = "Queued"
    const val WEBHOOK_RESULT_FAILED = "Failed"
    const val WEBHOOK_ATTEMPTS_OF = "{n} of {max}"
    const val WEBHOOK_DETAIL_RESPONSE = "Response"
    const val WEBHOOK_DETAIL_BODY = "Response body"
    const val WEBHOOK_DETAIL_NEXT = "Next attempt"
    const val WEBHOOK_DETAIL_PAYLOAD = "Payload"
    const val WEBHOOK_RETRY_NOW = "Retry now"
    const val WEBHOOK_RESPONSE_TIMED = "{status} in {ms} ms."
    const val WEBHOOK_RESPONSE_UNTIMED = "{status}."
    const val WEBHOOK_HINT_NOT_FOUND = "The URL answered, but no route matched."
    const val WEBHOOK_HINT_REFUSED = "The receiver refused the request. Check that it verifies with the current secret."
    const val WEBHOOK_HINT_SERVER_ERROR = "The receiver had an error."
    const val WEBHOOK_HINT_REJECTED = "The receiver rejected the request."
    const val WEBHOOK_NO_RESPONSE_TIMEOUT = "No response: the request timed out."
    const val WEBHOOK_NO_RESPONSE_CONNECTION = "No response: the connection failed."
    const val WEBHOOK_NOT_SENT_ADDRESS = "Not sent: the address is not allowed."
    const val WEBHOOK_NO_RESPONSE_TLS = "No response: the TLS handshake failed."
    const val WEBHOOK_NO_RESPONSE = "No response."
    const val WEBHOOK_NOT_SENT_DISABLED = "Not sent: the endpoint was disabled."
    const val WEBHOOK_NO_DETAILS = "No details recorded."
    const val WEBHOOK_NOT_TRIED = "Not tried yet."
    const val WEBHOOK_ERROR_TIMEOUT = "a timeout"
    const val WEBHOOK_ERROR_CONNECTION = "a failed connection"
    const val WEBHOOK_ERROR_ADDRESS = "a refused address"
    const val WEBHOOK_ERROR_TLS = "a TLS handshake failure"
    const val WEBHOOK_ERROR_OTHER = "no response"
    const val WEBHOOK_ERROR_DISABLED = "the endpoint disabled"
    const val WEBHOOK_NEXT_IN_MINUTES = "In about {n} minutes (attempt {k} of {max})"
    const val WEBHOOK_NEXT_IN_ONE_MINUTE = "In about 1 minute (attempt {k} of {max})"
    const val WEBHOOK_NEXT_QUEUED = "Waiting for the first attempt"
    const val WEBHOOK_NEXT_SOON = "Soon (attempt {k} of {max})"
    const val WEBHOOK_NEXT_ALL_USED = "None. All attempts were used."
    const val WEBHOOK_NEXT_TEST_ONCE = "None. Test events are sent once."
    const val WEBHOOK_NEXT_DISABLED = "None. The endpoint was disabled."
    const val WEBHOOK_NEXT_NOT_NEEDED = "Not needed"
    const val WEBHOOK_HEALTH = "Health"
    const val WEBHOOK_HEALTH_RECENT = "Last 6 deliveries"
    const val WEBHOOK_HEALTH_COUNTS = "{d} delivered, {n} not"
    const val WEBHOOK_LAST_SUCCESS = "Last success"
    const val WEBHOOK_LAST_ERROR = "Last error"
    const val WEBHOOK_NEVER = "Never"
    const val WEBHOOK_NONE = "None"
    const val WEBHOOK_EVENTS_HERE = "Events sent here"
    const val WEBHOOK_CHANGE = "Change"
    const val WEBHOOK_SECRET = "Signing secret"
    const val WEBHOOK_SECRET_MASKED_LABEL = "Signing secret, hidden"
    const val WEBHOOK_SECRET_HELP =
        "Each request body is signed with HMAC-SHA256. Verify the signature header before trusting a payload."
    const val WEBHOOK_SECRET_OVERLAP = "The previous secret also works until {time}."
    const val WEBHOOK_SECRET_REGENERATE_WARNING =
        "The current secret keeps working for 24 hours. Update your receiver before then."
    const val WEBHOOK_SECRET_NEW_LABEL = "New signing secret"
    const val WEBHOOK_CREATED = "Webhook created."
    const val WEBHOOK_SECRET_SIGNATURE_HELP =
        "Verify each delivery with the X-KotAuth-Signature header: sha256= followed by the HMAC-SHA256 of the " +
            "raw body, keyed with this secret."
    const val WEBHOOK_SR_SEPARATOR = ", "
    const val WEBHOOK_SR_HTTP = ", HTTP "
    const val WEBHOOK_SR_ATTEMPT = ", attempt "
    const val WEBHOOK_EDIT_TITLE = "Edit endpoint"
    const val WEBHOOK_EDIT_SUBTITLE = "Change where {name} sends events and which events it sends."
    const val WEBHOOK_FIELD_URL = "Target URL"
    const val WEBHOOK_FIELD_URL_HINT = "Must be HTTPS for production use."
    const val WEBHOOK_FIELD_DESCRIPTION = "Description"
    const val WEBHOOK_FIELD_DESCRIPTION_PLACEHOLDER = "e.g. Slack alerts integration"
    const val WEBHOOK_DETAILS_HEADING = "Endpoint details"
    const val WEBHOOK_EVENTS_HEADING = "Events"
    const val WEBHOOK_EVENTS_PICK = "Select which events trigger this webhook"
    const val WEBHOOK_EVENTS_SELECTED = "{n} / {total} selected"
    const val WEBHOOK_EVENTS_ALL = "All"
    const val WEBHOOK_EVENTS_NONE = "None"
    const val WEBHOOK_COL_HOST = "URL host"
    const val WEBHOOK_COL_EVENTS = "Events"
    const val WEBHOOK_EVENT_COUNT_ONE = "1 event"
    const val WEBHOOK_EVENT_COUNT_MANY = "{n} events"
    const val WEBHOOKS_SUBTITLE =
        "Receive HTTP callbacks when security events occur. Payloads signed with HMAC-SHA256."
    const val WEBHOOK_CREATE = "Create endpoint"
    const val WEBHOOK_CREATE_SUBTITLE = "KotAuth will POST signed JSON payloads to your endpoint."
    const val WEBHOOK_HOST_UNKNOWN = "\u2014"
    const val WEBHOOK_FIELD_URL_PLACEHOLDER = "https://your-app.example.com/webhooks/kotauth"
    const val WEBHOOK_PAGE_TITLE = "{page} · {workspace}"
    const val ADMIN_CRUMB_WORKSPACES = "Workspaces"
    const val ADMIN_CRUMB_SETTINGS = "Settings"

    // Admin — Overview: what needs attention
    const val OVERVIEW_ATTENTION = "Needs attention"
    const val OVERVIEW_ATTENTION_NONE = "Nothing needs attention."
    const val OVERVIEW_SEVERITY_RED = "Urgent"
    const val OVERVIEW_SEVERITY_AMBER = "Warning"
    const val OVERVIEW_OPEN_SIGN_IN_PAGE = "Open sign-in page"
    const val OVERVIEW_OPEN_ACCOUNT_PORTAL = "Open account portal"
    const val OVERVIEW_WEBHOOK_FAILING = "A webhook is failing"
    const val OVERVIEW_WEBHOOK_FAILING_WHY = "{bad} of the last {n} deliveries to {url} failed."
    const val OVERVIEW_WEBHOOK_THIS_ENDPOINT = "this endpoint"
    const val OVERVIEW_WEBHOOK_FAILING_ACTION = "Open webhooks"
    const val OVERVIEW_EMAIL_UNVERIFIED = "Email addresses are not verified"
    const val OVERVIEW_EMAIL_UNVERIFIED_WHY = "Sign-up is open, so anyone can register with an address they do not own."
    const val OVERVIEW_EMAIL_UNVERIFIED_ACTION = "Review sign-up"
    const val OVERVIEW_USERS_NEED_FACTOR = "Users still need a second factor"
    const val OVERVIEW_USERS_NEED_FACTOR_WHY = "{n} users have none and will be sent to setup at their next sign-in."
    const val OVERVIEW_USERS_NEED_FACTOR_WHY_ONE = "1 user has none and will be sent to setup at their next sign-in."
    const val OVERVIEW_ADMINS_NO_FACTOR = "Admins have no second factor"
    const val OVERVIEW_ADMINS_NO_FACTOR_WHY = "{n} admins can sign in without a second factor."
    const val OVERVIEW_ADMINS_NO_FACTOR_WHY_ONE = "1 admin can sign in without a second factor."
    const val OVERVIEW_FACTOR_ACTION = "Review MFA"
    const val OVERVIEW_FAILED_BURST = "Repeated failed sign-in attempts"
    const val OVERVIEW_FAILED_BURST_WHY = "{count} failed sign-ins for {who} within 5 minutes, ending {time}."
    const val OVERVIEW_FAILED_BURST_ACTION = "Open logs"

    // Admin — Overview: tiles, recent activity, applications and setup
    const val OVERVIEW_USERS = "Users"
    const val OVERVIEW_USERS_NOTE = "{active} active · {disabled} disabled"
    const val OVERVIEW_APPLICATIONS = "Applications"
    const val OVERVIEW_APPLICATIONS_ALL_ACTIVE = "All active"
    const val OVERVIEW_APPLICATIONS_NOTE = "{active} active"
    const val OVERVIEW_SESSIONS = "Active sessions"
    const val OVERVIEW_SESSIONS_NOTE = "{users} users signed in"
    const val OVERVIEW_SESSIONS_NOTE_ONE = "1 user signed in"
    const val OVERVIEW_SIGN_INS = "Sign-ins, last 24 h"
    const val OVERVIEW_SIGN_INS_HINT = "Completed sign-ins"
    const val OVERVIEW_SIGN_INS_NOTE = "{failed} failed attempts"
    const val OVERVIEW_SIGN_INS_NOTE_ONE = "1 failed attempt"
    const val OVERVIEW_RECENT = "Recent activity"
    const val OVERVIEW_RECENT_ALL = "All logs"
    const val OVERVIEW_RECENT_NONE = "No activity yet."
    const val OVERVIEW_APPLICATION_META = "{clientId} · {type}"
    const val OVERVIEW_SETUP = "How this workspace is set up"
    const val OVERVIEW_SETUP_SIGN_UP = "Sign-up"
    const val OVERVIEW_SETUP_SIGN_UP_OPEN = "Open to anyone"
    const val OVERVIEW_SETUP_SIGN_UP_INVITE = "Invite only"
    const val OVERVIEW_SETUP_SIGN_IN = "Sign-in"
    const val OVERVIEW_SETUP_SIGN_IN_NONE = "No methods on"
    const val OVERVIEW_SETUP_SECOND_FACTOR = "Second factor"
    const val OVERVIEW_SETUP_LIFETIMES = "Token lifetimes"
    const val OVERVIEW_SETUP_LIFETIMES_VALUE = "Access {access} · refresh {refresh}"
    const val OVERVIEW_SETUP_EMAIL = "Email delivery"
    const val OVERVIEW_SETUP_EMAIL_ON = "On · {host}:{port}"
    const val OVERVIEW_SETUP_EMAIL_OFF = "Off"

    // Admin — Sessions page: the per-application limit card
    const val SESSION_LIMIT_SECTION = "Session limit"
    const val SESSION_LIMIT_SAVE = "Save limit"
    const val SESSIONS_TOKENS_NOTE =
        "Access tokens already issued stay valid until they expire. Lifetimes are set in "

    // Admin — General settings
    const val GENERAL_ADVANCED_SECTION = "Advanced"
    const val GENERAL_CORS_CREDENTIALS_LABEL = "Send credentials cross-origin"
    const val GENERAL_CORS_CREDENTIALS_DESC =
        "Off by default. Turn on only if a single-page app sends cookies cross-origin to Kotauth " +
            "(the backend-for-frontend pattern). Public clients using PKCE and bearer tokens don't need it."
    const val GENERAL_SUBTITLE = "The workspace's name, addresses and token lifetimes."
    const val GENERAL_TITLE = "General"
    const val GENERAL_WORKSPACE_SECTION = "Workspace"
    const val GENERAL_WORKSPACE_DESC = "How this workspace is named and where its sign-in pages live."
    const val GENERAL_NAME_LABEL = "Display name"
    const val GENERAL_SLUG_LABEL = "Slug"
    const val GENERAL_SLUG_FIXED = "Cannot be changed"
    const val GENERAL_PUBLIC_DOMAIN_PLACEHOLDER = "https://auth.example.com"
    const val GENERAL_ISSUER_LABEL = "Issuer URL"
    const val GENERAL_ISSUER_HINT =
        "The iss claim in tokens. Blank uses the public domain and the slug. " +
            "Changing it invalidates every token already issued."
    const val GENERAL_TOKENS_SECTION = "Token lifetimes"
    const val GENERAL_TOKENS_INTRO = "Defaults for every application. An application can set its own."
    const val GENERAL_ACCESS_LABEL = "Access token"
    const val GENERAL_ACCESS_HINT = "In seconds, at least 60. Typical: 3600 (1 hour)."
    const val GENERAL_REFRESH_LABEL = "Refresh token"
    const val GENERAL_REFRESH_HINT = "In seconds, longer than the access token. Typical: 86400 (1 day)."
    const val GENERAL_LIFETIME_MIN = "Must be at least 60 seconds."
    const val GENERAL_LIFETIME_ORDER = "Must be longer than the access token."
    const val GENERAL_LIFETIME_INVALID = "Token lifetimes must be whole numbers of seconds."
    const val GENERAL_LIFETIME_ORDER_REFUSED = "Refresh token expiry must be longer than the access token expiry."

    // A readable duration beside a field: "= 2 hours" (readableDuration, mirrored in live-text.js).
    const val DURATION_NOTE = "= {text}"

    const val PASSWORDS_NOTE_REUSE = "= reuse allowed"
    const val PASSWORDS_NOTE_NEVER_EXPIRES = "= never expires"
    const val PASSWORDS_SUMMARY_PENDING = "\u2026"

    const val ADMIN_NAME_FORMAT_SECTION = "Name fields"
    const val ADMIN_NAME_FORMAT_FULL_LABEL = "Full name"
    const val ADMIN_NAME_FORMAT_FULL_DESC = "One field for the whole name. This is the default."
    const val ADMIN_NAME_FORMAT_GIVEN_FAMILY_LABEL = "First and last name"
    const val ADMIN_NAME_FORMAT_GIVEN_FAMILY_DESC =
        "Two fields on sign-up, invite and profile forms. Both are stored and sent to applications " +
            "as given_name and family_name. Existing users keep their names until they edit them."
    const val ADMIN_NAME_FORMAT_INVALID = "Not a recognised name format."

    const val ADMIN_SIGN_IN_FLOW_SECTION = "Sign-in flow"
    const val ADMIN_SIGN_IN_FLOW_SINGLE_PAGE_LABEL = "One page"
    const val ADMIN_SIGN_IN_FLOW_SINGLE_PAGE_DESC =
        "The identifier, the password and every other method on one page. This is the default."
    const val ADMIN_IDENTIFIER_FIRST_LABEL = "Identifier first"
    const val ADMIN_IDENTIFIER_FIRST_DESC =
        "The sign-in page asks only for the identifier, then shows the password on a second step " +
            "(or the email link and code, on a workspace without passwords). Every identifier reaches " +
            "the second step, so the page never says whether an account exists."
    const val ADMIN_SIGNIN_IDENTIFIER_SECTION = "What users type to identify themselves"
    const val ADMIN_SIGNIN_IDENTIFIER_HINT = "Applies to every method below that asks for an identifier."
    const val ADMIN_SIGNIN_IDENTIFIER_USERNAME_LABEL = "Username"
    const val ADMIN_SIGNIN_IDENTIFIER_USERNAME_DESC = "Users sign in with their username."
    const val ADMIN_SIGNIN_IDENTIFIER_EMAIL_LABEL = "Email address"
    const val ADMIN_SIGNIN_IDENTIFIER_EMAIL_DESC =
        "Users sign in with their email. The username field is hidden at sign-up."
    const val ADMIN_SIGNIN_IDENTIFIER_EITHER_LABEL = "Username or email"
    const val ADMIN_SIGNIN_IDENTIFIER_EITHER_DESC =
        "Either works. If a value matches one account's username and another's email, " +
            "sign-in is refused rather than guessed."

    // MFA and passkeys page
    const val MFA_PAGE_SUBTITLE = "Who needs a second factor, and who has one."
    const val MFA_POLICY_SECTION = "Who needs a second factor"
    const val MFA_POLICY_OPTIONAL_LABEL = "Optional"
    const val MFA_POLICY_OPTIONAL_DESC = "Users may add an authenticator app or passkey, but are not asked to."
    const val MFA_POLICY_ADMINS_LABEL = "Required for admins"
    const val MFA_POLICY_ADMINS_DESC =
        "Admins need a second factor and set it up the next time they sign in. Other users may opt in."
    const val MFA_POLICY_EVERYONE_LABEL = "Required for everyone"
    const val MFA_POLICY_EVERYONE_DESC =
        "Every user needs a second factor. Anyone without one sets it up the next time they sign in."
    const val MFA_ENROLLMENT_SECTION = "Enrollment"
    const val MFA_STAT_AUTHENTICATOR = "Authenticator app"
    const val MFA_STAT_PASSKEY = "Passkey"
    const val MFA_STAT_NONE = "No second factor"
    const val MFA_STAT_OF_TOTAL = "of {total}"
    const val MFA_ENROLL_LINKS_HINT = "Send signed-in users straight to setup with these links."
    const val MFA_ENROLL_LINK_AUTHENTICATOR = "Authenticator"
    const val MFA_ENROLL_LINK_PASSKEY = "Passkey"
    const val MFA_PASSKEYS_OFF_TITLE = "Passkey sign-in is off"
    const val MFA_PASSKEYS_OFF_DESC = "Turn it on in Sign-in methods to let users add a passkey."
    const val MFA_PASSKEYS_OFF_LINK = "Open sign-in methods"
    const val MFA_PASSKEYS_ONLY_ONE =
        "1 user has only a passkey as a second factor, which doesn't count while passkey sign-in is off."
    const val MFA_PASSKEYS_ONLY_MANY =
        "{count} users have only a passkey as a second factor, which doesn't count while passkey sign-in is off."
    const val SIGN_IN_METHODS_PASSKEY_OFF_ONE =
        "1 user has only a passkey as their second factor. " +
            "Turning passkeys off sends them to authenticator setup at their next sign-in."
    const val SIGN_IN_METHODS_PASSKEY_OFF_MANY =
        "{count} users have only a passkey as their second factor. " +
            "Turning passkeys off sends them to authenticator setup at their next sign-in."
    const val SIGN_IN_METHODS_PASSKEY_OFF_CONFIRM = "Turn off passkeys"
    const val MFA_NOBODY_ENROLLED_TITLE = "Nobody has a second factor yet"
    const val MFA_NOBODY_ENROLLED_DESC =
        "Anyone the policy covers is asked to set up an authenticator app the next time they sign in."
    const val MFA_USERS_SECTION = "Users"
    const val MFA_COL_USER = "User"
    const val MFA_COL_EMAIL = "Email"
    const val MFA_COL_AUTHENTICATOR = "Authenticator app"
    const val MFA_COL_PASSKEYS = "Passkeys"
    const val MFA_AUTHENTICATOR_ENROLLED = "Enrolled {date}"
    const val MFA_NOT_ENROLLED = "Not set up"
    const val MFA_PASSKEYS_ONE = "1 passkey"
    const val MFA_PASSKEYS_MANY = "{count} passkeys"
    const val MFA_PASSKEYS_NONE = "None"
    const val MFA_EMPTY_USERS_LINE = "No users in this workspace."
    const val MFA_EMPTY_FILTER_LINE = "Nobody in this group."
    const val MFA_FILTER_LABEL = "Show users by second factor"
    const val MFA_FILTER_ALL = "All"
    const val MFA_FILTER_NONE = "No second factor"
    const val MFA_FILTER_PROTECTED = "Protected"
    const val MFA_IMPACT_ONE = "1 user will be asked to set up a second factor at next sign-in."
    const val MFA_IMPACT_MANY = "{count} users will be asked to set up a second factor at next sign-in."
    const val MFA_ENROLL_LINK_COPY = "Copy"

    const val TOAST_BACKUP_EXPORTED = "Backup exported. Download started."
    const val TOAST_BACKUP_IMPORTED = "Workspace imported successfully."

    /**
     * Restores of pre-1.24 backups rewrite usernames that the format rule now forbids. The
     * operator has to be told it happened; the full before-and-after list is in the audit log,
     * which is the only durable record a restore leaves.
     */
    fun toastBackupImported(
        rewrites: Int,
        newSubjects: Int,
        clearedImages: Int = 0,
    ): String {
        if (rewrites == 0 && newSubjects == 0 && clearedImages == 0) return TOAST_BACKUP_IMPORTED
        val parts = mutableListOf("Workspace imported.")
        if (rewrites > 0) {
            parts += "$rewrites username${if (rewrites == 1) " was" else "s were"} rewritten to meet the " +
                "username format rule — see the audit log for the full list."
        }
        if (newSubjects > 0) {
            parts += "The backup predates v1.31.0, so $newSubjects user${if (newSubjects == 1) "" else "s"} got a " +
                "new sub — apps that store sub must relink them."
        }
        if (clearedImages > 0) {
            parts += "$clearedImages image link${if (clearedImages == 1) " was" else "s were"} cleared because the " +
                "backup didn't include the image — see the audit log, then upload them again."
        }
        return parts.joinToString(" ")
    }

    // -------------------------------------------------------------------------
    // Auth pages — shared chrome (page titles use {0} = workspace name)
    // -------------------------------------------------------------------------
    const val AUTH_PAGE_TITLE_LOGIN = "{0} | Sign In"
    const val AUTH_PAGE_TITLE_FORGOT = "{0} | Forgot Password"
    const val AUTH_PAGE_TITLE_RESET = "{0} | Reset Password"
    const val AUTH_PAGE_TITLE_INVITE = "{0} | Accept Invitation"
    const val AUTH_PAGE_TITLE_MFA = "{0} | Two-Factor Authentication"
    const val AUTH_PAGE_TITLE_MFA_ENROLL = "{0} | Set Up Two-Factor Authentication"
    const val AUTH_PAGE_TITLE_REGISTER = "{0} | Create Account"
    const val AUTH_PAGE_TITLE_MAGIC_LINK = "{0} | Sign in with email"
    const val AUTH_PAGE_TITLE_EMAIL_OTP = "{0} | Sign in with email code"
    const val AUTH_PAGE_TITLE_EMAIL_SIGN_IN = "{0} | Sign in with email"
    const val AUTH_PAGE_TITLE_FORCE_CHANGE = "{0} | Change Password"
    const val AUTH_PAGE_TITLE_VERIFY_EMAIL = "{0} | Email Verification"
    const val AUTH_COPYRIGHT_TEMPLATE = "© {0} {1}. All rights reserved. Powered by"
    const val AUTH_KOTAUTH_LINK = "KotAuth"
    const val AUTH_BACK_TO_SIGN_IN = "Back to sign in"
    const val AUTH_CONTINUE_TO_APP = "to continue to {0}"
    const val AUTH_SHOW_PASSWORD = "Show password"
    const val AUTH_HIDE_PASSWORD = "Hide password"
    const val PASSWORD_HINT_LENGTH = "At least {0} characters."
    const val PASSWORD_HINT_LENGTH_INCLUDING = "At least {0} characters, including {1}."
    const val PASSWORD_HINT_UPPERCASE = "an uppercase letter"
    const val PASSWORD_HINT_NUMBER = "a number"
    const val PASSWORD_HINT_SPECIAL = "a special character"
    const val PASSWORD_HINT_AND = "and"
    const val NAME_GIVEN = "First name"
    const val NAME_FAMILY = "Last name"
    const val AUTH_ICON_SHOW = "show"
    const val AUTH_ICON_HIDE = "hide"
    const val PASSWORD_MIN_PLACEHOLDER = "Minimum {0} characters"

    // Login page
    const val LOGIN_WELCOME_BACK = "Welcome back"
    const val LOGIN_SUBTITLE = "Sign in to your account"
    const val LOGIN_REGISTRATION_SUCCESS = "Account created successfully. Please sign in."
    const val LOGIN_USERNAME = "Username"
    const val LOGIN_USERNAME_PLACEHOLDER = "Enter your username"

    // Login page — identifier field, per workspace sign-in identifier mode
    const val LOGIN_IDENTIFIER_EMAIL = "Email address"
    const val LOGIN_IDENTIFIER_EMAIL_PLACEHOLDER = "Enter your email address"
    const val LOGIN_IDENTIFIER_EITHER = "Username or email"
    const val LOGIN_IDENTIFIER_EITHER_PLACEHOLDER = "Username or email address"

    // Admin — security policy form validation
    const val SECURITY_POLICY_INVALID_LOGIN_IDENTIFIER_MODE = "Not a recognised sign-in identifier or sign-in flow."

    // Shared sign-in failure. Deliberately vague and mode-agnostic: it must not reveal
    // whether an account exists, nor which identifier namespace was matched.
    const val LOGIN_INVALID_CREDENTIALS = "Invalid sign-in details."
    const val LOGIN_PASSWORD_PLACEHOLDER = "Enter your password"
    const val LOGIN_SUBMIT = "Sign In"
    const val LOGIN_FORGOT_PASSWORD = "Forgot password?"
    const val AUTH_OR = "or"
    const val AUTH_CODE_CHECKING = "Checking your code…"
    const val AUTH_EMAIL_LINK_INSTEAD = "Email me a sign-in link instead"
    const val AUTH_EMAIL_CODE_INSTEAD = "Email me a sign-in code instead"
    const val LOGIN_EMAIL_LINK = "Email me a sign-in link"
    const val LOGIN_EMAIL_CODE = "Email me a sign-in code"
    const val LOGIN_EMAIL_CONTINUE = "Continue with email"
    const val LOGIN_NEW_TO = "New to {0}? "
    const val LOGIN_CREATE_ACCOUNT = "Create an account"
    const val EMAIL_SIGN_IN_TITLE = "Sign in with email"
    const val LOGIN_CONTINUE_GOOGLE = "Continue with Google"
    const val LOGIN_CONTINUE_GITHUB = "Continue with GitHub"
    const val LOGIN_PROVIDER_GOOGLE = "Google"
    const val LOGIN_PROVIDER_GITHUB = "GitHub"
    const val LOGIN_CONTINUE_GENERIC = "Continue with {provider}"
    const val AUTH_LOGIN_PASSKEY_BUTTON = "Sign in with a passkey"
    const val AUTH_LOGIN_MAGIC_LINK_BUTTON = "Sign in with a magic link"

    // Login page — passwordless mode (when tenant disables password sign-in)
    const val LOGIN_PASSWORDLESS_SUBTITLE = "Sign in with your email"
    const val LOGIN_PASSWORDLESS_EMAIL_LABEL = "Email address"
    const val LOGIN_PASSWORDLESS_EMAIL_PLACEHOLDER = "you@example.com"
    const val LOGIN_PASSWORDLESS_SUBMIT = "Send sign-in link"

    // Login page — identifier-first sign-in
    const val LOGIN_CONTINUE = "Continue"
    const val LOGIN_CHANGE_IDENTIFIER = "Change"
    const val LOGIN_CHANGE_IDENTIFIER_LABEL = "Sign in with a different account"
    const val LOGIN_STEP_PASSWORD_SUBTITLE = "Enter your password"
    const val LOGIN_STEP_PASSWORDLESS_SUBTITLE = "Choose how to sign in"
    const val LOGIN_SEND_EMAIL_CODE = "Email me a code"
    const val LOGIN_IDENTIFIER_REQUIRED = "Fill in this field to continue."
    const val LOGIN_TOO_MANY_ATTEMPTS = "Too many sign-in attempts. Please wait a moment and try again."

    // Registration page
    const val BOT_CHECK_NOTICE = "We check that you're not a robot."
    const val BOT_CHECK_FAILED = "We couldn't confirm you're not a robot. Complete the check and try again."
    const val BOT_CHECK_UNAVAILABLE = "We can't check for robots right now. Try again in a few minutes."
    const val BOT_CHECK_HONEYPOT_LABEL = "Leave this field empty"
    const val REGISTER_TITLE = "Create account"
    const val REGISTER_CLOSED_TITLE = "Registration is closed"
    const val REGISTER_CLOSED_BODY = "{0} does not accept new sign-ups. If you already have an account, sign in."
    const val REGISTER_SUBTITLE = "Fill in your details to get started"
    const val REGISTER_FORM_EXPIRED = "This form expired. Enter your password again to create your account."
    const val AUTH_ERROR_TENANT_NOT_FOUND = "Tenant not found."
    const val AUTH_ERROR_REGISTRATION_DISABLED = "Registration is not enabled for this tenant."
    const val AUTH_ERROR_USERNAME_TAKEN = "That username is already taken."
    const val AUTH_ERROR_EMAIL_TAKEN = "An account with that email already exists."
    const val AUTH_ERROR_WEAK_PASSWORD = "Password must be at least {0} characters."
    const val AUTH_ERROR_PASSWORD_LOGIN_DISABLED =
        "Password sign-in is disabled for this workspace. " +
            "Use the email link option or sign in with a configured social provider."
    const val EMAIL_OTP_ERROR_INVALID = "Wrong code. Try again or request a new one."
    const val EMAIL_OTP_ERROR_EXPIRED = "That code has expired. Request a new one."
    const val EMAIL_OTP_ERROR_TOO_MANY_ATTEMPTS = "Too many attempts. Try again later."
    const val EMAIL_OTP_ERROR_MISCONFIGURED = "Sign-in is misconfigured. Contact support."
    const val EMAIL_OTP_ERROR_WORKSPACE_NOT_FOUND = "Workspace not found."
    const val REGISTER_PASSWORDLESS_SUBTITLE = "Fill in your details and we'll email you a sign-in link to finish."
    const val REGISTER_FULL_NAME = "Full Name"
    const val REGISTER_EMAIL = "Email Address"
    const val REGISTER_USERNAME = "Username"
    const val REGISTER_SUBMIT = "Create Account"
    const val REGISTER_HAS_ACCOUNT = "Already have an account? "
    const val REGISTER_SIGN_IN = "Sign in"

    // Forgot password page
    const val FORGOT_TITLE = "Forgot password"
    const val FORGOT_SUBTITLE = "Enter your email address and we'll send you a link to reset your password."
    const val FORGOT_SENT_MESSAGE =
        "If an account exists for that email address, you'll receive a reset link shortly. " +
            "Check your spam folder if you don't see it."
    const val FORGOT_EMAIL_LABEL = "Email address"
    const val FORGOT_EMAIL_PLACEHOLDER = "you@example.com"
    const val FORGOT_SEND_RESET = "Send reset link"

    // Reset password page
    const val RESET_TITLE = "Reset password"
    const val RESET_LINK_EXPIRED_TITLE = "This link has expired"
    const val RESET_LINK_EXPIRED = "Password reset links only work for a short time. Ask for a new one."
    const val RESET_LINK_USED = "This reset link has already been used. Ask for a new one if you still need it."
    const val RESET_LINK_INVALID = "This reset link isn't valid. Ask for a new one."
    const val RESET_REQUEST_NEW = "Request a new link"
    const val RESET_SUCCESS = "Password changed successfully."
    const val RESET_SIGN_IN_NEW = "Sign in with your new password"
    const val RESET_SUBTITLE = "Enter your new password below."
    const val RESET_CHANGE_BUTTON = "Change password"

    // Magic-link request page
    const val MAGIC_LINK_TITLE = "Sign in with email"
    const val MAGIC_LINK_SUBTITLE_FORM =
        "Enter your email address and we'll send you a one-time link to sign in. " +
            "No password needed."
    const val MAGIC_LINK_SUBTITLE_SENT =
        "If an account exists for that email address, you'll receive a sign-in link " +
            "shortly. The link expires in {0} minutes."
    const val MAGIC_LINK_EMAIL_LABEL = "Email address"
    const val MAGIC_LINK_EMAIL_PLACEHOLDER = "you@example.com"
    const val MAGIC_LINK_SUBMIT = "Send sign-in link"

    // Magic-link error page
    const val MAGIC_LINK_ERROR_TITLE = "Sign-in link unavailable"

    // GET /authorize refused before the login page: the link that started sign-in is not trustworthy
    const val AUTH_PAGE_TITLE_AUTHORIZE_ERROR = "{0} | Sign-in stopped"
    const val AUTHORIZE_ERROR_TITLE = "Sign-in stopped"
    const val AUTHORIZE_ERROR_UNKNOWN_CLIENT =
        "The application that sent you here is not registered with {0}. Do not enter your password. " +
            "Go back to the application and try again, or contact its support."
    const val AUTHORIZE_ERROR_DISABLED_CLIENT =
        "The application that sent you here has been disabled in {0}, so you cannot sign in to it " +
            "right now. Contact its support."
    const val AUTHORIZE_ERROR_UNREGISTERED_REDIRECT_URI =
        "The application that sent you here asked to return you to an address it has not registered " +
            "with {0}. Sign-in has been stopped so your account is not handed to an unknown site. " +
            "Do not enter your password."
    const val AUTHORIZE_ERROR_DETAIL = "Error for the application developer: {0}"
    const val MAGIC_LINK_REQUEST_NEW = "Request a new link"

    // Email-OTP login pages (v1.13.0 — hosted browser flow)
    const val EMAIL_OTP_TITLE = "Sign in with email code"
    const val EMAIL_OTP_SUBTITLE_FORM =
        "Enter your email address and we'll send you a 6-digit code to sign in."
    const val EMAIL_OTP_EMAIL_LABEL = "Email address"
    const val EMAIL_OTP_EMAIL_PLACEHOLDER = "you@example.com"
    const val EMAIL_OTP_SEND_SUBMIT = "Send code"
    const val EMAIL_OTP_INVALID_EMAIL = "Enter a valid email address."
    const val EMAIL_OTP_VERIFY_TITLE = "Enter your sign-in code"
    const val EMAIL_OTP_VERIFY_SUBTITLE =
        "Check your inbox for a 6-digit code. It expires in 10 minutes."
    const val EMAIL_OTP_VERIFY_SUBTITLE_IDENTIFIER =
        "If an account matches {0}, we sent a 6-digit code to its email address. It expires in 10 minutes."
    const val EMAIL_OTP_VERIFY_RESENT =
        "A new code has been sent. The previous code is no longer valid."
    const val EMAIL_OTP_CODE_LABEL = "Sign-in code"
    const val EMAIL_OTP_CODE_PLACEHOLDER = "000000"
    const val EMAIL_OTP_VERIFY_SUBMIT = "Sign in"
    const val EMAIL_OTP_RESEND = "Resend code"
    const val EMAIL_OTP_USE_DIFFERENT_EMAIL = "Use a different email"
    const val EMAIL_OTP_USE_DIFFERENT_ACCOUNT = "Use a different account"
    const val EMAIL_OTP_ERROR_TITLE = "Sign-in code unavailable"

    // A brokered sign-in the workspace refused after the provider had already signed the person in
    const val AUTH_PAGE_TITLE_ACCESS_REFUSED = "{0} | Access not granted"
    const val JIT_REFUSED_TITLE = "Signed in, but not allowed in"
    const val JIT_REFUSED_AUTHENTICATED =
        "{0} signed you in successfully. Nothing is wrong with your password or your {0} account. " +
            "{1} has not granted this account access."
    const val JIT_REFUSED_EMAIL_NOT_VERIFIED_HEADING = "Your email address is not verified"
    const val JIT_REFUSED_EMAIL_NOT_VERIFIED_BODY =
        "{1} only creates accounts for addresses the provider has confirmed, and {0} has not " +
            "confirmed yours. Verify your email address with {0}, then sign in again."
    const val JIT_REFUSED_DOMAIN_NOT_ALLOWED_HEADING = "Your email domain is not on the allowed list"
    const val JIT_REFUSED_DOMAIN_NOT_ALLOWED_BODY =
        "{1} creates accounts only for people whose email address is on its list of approved " +
            "domains, and yours is not on it. Signing in again will not change this. Ask an " +
            "administrator of {1} to add your domain."
    const val JIT_REFUSED_USERNAME_CONFLICT_HEADING = "An account here already uses your email address"
    const val JIT_REFUSED_USERNAME_CONFLICT_BODY =
        "{1} already has an account whose sign-in name is your email address, and it is not this " +
            "one. Signing in again will not change this. Ask an administrator of {1} to sort the " +
            "two records out."
    const val JIT_REFUSED_REFERENCE = "Quote this reference to an administrator: {0}"

    // Force change password page
    const val FORCE_CHANGE_TITLE = "Change your password"
    const val FORCE_CHANGE_SUBTITLE_LINE1 = "An administrator has required you to change your password. "
    const val FORCE_CHANGE_SUBTITLE_LINE2 = "Pick a new one to continue."
    const val FORCE_CHANGE_SUCCESS =
        "Your password has been changed. All existing sessions have been signed out."
    const val FORCE_CHANGE_GO_SIGN_IN = "Go to sign in"
    const val FORCE_CHANGE_SUBMIT = "Change Password"

    // Verify email page
    const val VERIFY_EMAIL_TITLE = "Email verification"
    const val VERIFY_EMAIL_PROBLEM = "There was a problem with your verification link."
    const val VERIFY_EMAIL_SIGN_IN = "Sign in to your account"
    const val CHECK_EMAIL_TITLE = "Check your email"
    const val CHECK_EMAIL_BODY = "We sent a link to {0}. Open it to confirm your email and continue."
    const val CHECK_EMAIL_HINT = "Can't find it? Look in your spam folder, or send it again."
    const val CHECK_EMAIL_RESEND = "Send the link again"
    const val CHECK_EMAIL_RESENT = "If there's a link to send, it's on its way. It can take a minute to arrive."
    const val CHECK_EMAIL_USE_ANOTHER = "Use another email"
    const val VERIFY_EMAIL_CONFIRMED_TITLE = "Email confirmed"
    const val VERIFY_EMAIL_CONFIRMED = "Your email is confirmed. You can sign in now."
    const val VERIFY_EMAIL_LINK_INVALID = "This confirmation link isn't valid. Sign in to get a new one."
    const val VERIFY_EMAIL_LINK_EXPIRED = "This confirmation link has expired. Sign in to get a new one."

    // Social registration page
    const val SOCIAL_REG_TITLE = "One last step"
    const val SOCIAL_REG_SUBTITLE = "You're signing in with {0}. Choose a username to complete your account."
    const val SOCIAL_REG_EMAIL_FROM = "Email (from {0})"
    const val SOCIAL_REG_USERNAME_PLACEHOLDER = "letters, numbers, underscores"
    const val SOCIAL_REG_SUBMIT = "Create account"

    // Consent screen
    const val CONSENT_PAGE_TITLE = "Allow {0}"
    const val CONSENT_TITLE = "{0} wants to access your account"
    const val CONSENT_SIGNED_IN_AS = "Signed in as {0}"
    const val CONSENT_WILL_ALLOW = "This will let {0}:"
    const val CONSENT_SCOPE_OPENID = "Confirm who you are"
    const val CONSENT_SCOPE_PROFILE = "See your name and username"
    const val CONSENT_SCOPE_EMAIL = "See your email address"
    const val CONSENT_ALLOW = "Allow"
    const val CONSENT_DENY = "Deny"
    const val CONSENT_NOTE = "You can remove this access at any time from your account."
    const val CONSENT_EXPIRED_TITLE = "This request has expired"
    const val CONSENT_EXPIRED_BODY = "Go back to the application and sign in again."

    // MFA challenge page
    const val MFA_TAGLINE = "Two-factor authentication"
    const val MFA_VERIFY_IDENTITY = "Verify your identity"
    const val MFA_SUBTITLE = "Enter the 6-digit code from your authenticator app, or a recovery code."
    const val MFA_CODE_LABEL = "Authentication code"
    const val MFA_CODE_PLACEHOLDER = "Enter 6-digit code or recovery code"
    const val MFA_VERIFY_BUTTON = "Verify"
    const val MFA_PASSKEY_SUBTITLE = "Confirm it's you with one of your passkeys."
    const val MFA_PASSKEY_BUTTON = "Confirm with your passkey"
    const val MFA_USE_PASSKEY_INSTEAD = "Use a passkey instead"
    const val MFA_RECOVERY_CODE_INSTEAD = "Use a recovery code instead"
    const val MFA_RECOVERY_CODE_LABEL = "Recovery code"

    // Second-factor setup during sign-in. {0} = workspace name.
    const val MFA_ENROLL_TITLE = "Set up two-factor authentication"
    const val MFA_ENROLL_INTRO =
        "{0} requires a second step when you sign in. Set up an authenticator app now to continue."
    const val MFA_ENROLL_APPS =
        "Any authenticator app works, such as Google Authenticator, Microsoft Authenticator, 1Password or Bitwarden."
    const val MFA_ENROLL_START_BUTTON = "Set up authenticator app"
    const val MFA_ENROLL_SCAN_TITLE = "Scan the QR code"
    const val MFA_ENROLL_SCAN_SUBTITLE =
        "Scan it with your authenticator app, then enter the 6-digit code the app shows."
    const val MFA_ENROLL_QR_LABEL = "QR code for your authenticator app"
    const val MFA_ENROLL_MANUAL_KEY = "Can't scan it? Enter this key instead:"
    const val MFA_ENROLL_CODE_LABEL = "6-digit code"
    const val MFA_ENROLL_VERIFY_BUTTON = "Verify and continue"
    const val MFA_ENROLL_INVALID_CODE =
        "That code didn't match. Check that your device's clock is correct and try again."
    const val MFA_ENROLL_TOO_MANY_ATTEMPTS = "Too many attempts. Please wait a few minutes and try again."
    const val MFA_ENROLL_DONE_TITLE = "Two-factor authentication is on"
    const val MFA_ENROLL_RECOVERY_INTRO =
        "Save these recovery codes somewhere safe. Each one signs you in once if you lose your phone. " +
            "They won't be shown again."
    const val MFA_ENROLL_COPY_CODES = "Copy codes"
    const val MFA_ENROLL_COPIED = "Copied"
    const val MFA_ENROLL_CODES_SAVED = "I've saved my recovery codes"
    const val MFA_ENROLL_DONE_NO_CODES = "Your authenticator app is set up. Continue to finish signing in."
    const val MFA_ENROLL_CONTINUE = "Continue"

    // Transactional emails — see SmtpEmailAdapter. {0} is workspace name unless otherwise noted.
    // Subjects
    const val EMAIL_SUBJECT_VERIFY = "Verify your email address ({0})"
    const val EMAIL_SUBJECT_PASSWORD_RESET = "Reset your password ({0})"
    const val EMAIL_SUBJECT_ACCOUNT_LOCKED = "Your account has been locked ({0})"
    const val EMAIL_SUBJECT_PASSWORD_CHANGED = "Your password has been changed ({0})"
    const val EMAIL_SUBJECT_TEST = "KotAuth SMTP Test ({0})"
    const val EMAIL_SUBJECT_INVITE = "You've been invited to join {0}"
    const val EMAIL_SUBJECT_MAGIC_LINK = "Your sign-in link for {0}"
    const val EMAIL_SUBJECT_OTP = "Your sign-in code for {0}"

    // Greeting shared across emails. {0} = recipient name (HTML-escaped by builder).
    const val EMAIL_GREETING = "Hi {0},"

    // Headings — short titles rendered inside the email
    const val EMAIL_HEADING_VERIFY = "Verify your email address"
    const val EMAIL_HEADING_PASSWORD_RESET = "Reset your password"
    const val EMAIL_HEADING_ACCOUNT_LOCKED = "Your account has been locked"
    const val EMAIL_HEADING_PASSWORD_CHANGED = "Your password has been changed"
    const val EMAIL_HEADING_TEST = "SMTP Configuration Test"
    const val EMAIL_HEADING_INVITE = "You’ve been invited"
    const val EMAIL_HEADING_MAGIC_LINK = "Sign in to {0}"
    const val EMAIL_HEADING_OTP = "Your sign-in code"

    // Bodies — sentence(s) shown below heading. Placeholders documented per key.
    const val EMAIL_BODY_VERIFY = "Click the button below to verify your email address. This link expires in 24 hours."
    const val EMAIL_BODY_PASSWORD_RESET =
        "We received a request to reset your password. Click the button below to choose a new one. " +
            "This link expires in 1 hour."

    // {0} = workspace name, {1} = lockout duration ("15 minutes")
    const val EMAIL_BODY_ACCOUNT_LOCKED =
        "We temporarily locked your {0} account after several failed sign-in attempts. " +
            "Your account will automatically unlock in {1}. " +
            "If you'd like to regain access sooner, or if you don't recognize this activity, " +
            "you can reset your password now."

    // {0} = workspace name
    const val EMAIL_BODY_PASSWORD_CHANGED =
        "Your {0} password was successfully changed. " +
            "If you made this change, no action is needed. " +
            "If you did not make this change, reset your password immediately."

    // {0} = login URL — substituted by builder so HTML / text variants can format the URL differently.
    const val EMAIL_BODY_PASSWORD_CHANGED_LOGIN_HINT =
        "Sign in at {0} and use the Forgot password link."

    // {0} = workspace name
    const val EMAIL_BODY_TEST =
        "This email confirms that SMTP is correctly configured for {0}. " +
            "Email delivery (verification, password reset, notifications) is operational."

    // {0} = workspace name
    const val EMAIL_BODY_INVITE =
        "You’ve been added to {0}. " +
            "Click the button below to set your password and activate your account. " +
            "This link expires in 72 hours."

    // {0} = link expiry in minutes
    const val EMAIL_BODY_MAGIC_LINK =
        "Click the button below to sign in. This link expires in {0} minutes and can only be used once."

    // {0} = code expiry in minutes
    const val EMAIL_BODY_OTP =
        "Use this {0}-minute code to finish signing in. Don’t share it with anyone."

    // CTAs — button labels
    const val EMAIL_CTA_VERIFY = "Verify email address"
    const val EMAIL_CTA_PASSWORD_RESET = "Reset password"
    const val EMAIL_CTA_INVITE = "Set your password"
    const val EMAIL_CTA_MAGIC_LINK = "Sign in"
    const val EMAIL_SUBJECT_SIGNUP_EXISTING = "Someone tried to create an account with your email ({0})"
    const val EMAIL_HEADING_SIGNUP_EXISTING = "Someone tried to sign up with your email"
    const val EMAIL_BODY_SIGNUP_EXISTING =
        "Someone just tried to create a {0} account with this email address. You already have one, so nothing was created and nothing changed in your account. If it was you, sign in below."
    const val EMAIL_RESET_LINE_SIGNUP_EXISTING = "Forgot your password? Ask for a new one here: {0}"
    const val EMAIL_FOOTER_SIGNUP_EXISTING =
        "If it wasn't you, you can ignore this email. Nobody can use your account from this attempt."
    const val EMAIL_CTA_SIGN_IN = "Sign in"
    const val EMAIL_SUBJECT_SIGNUP_USERNAME_TAKEN = "Your {0} account wasn't created"
    const val EMAIL_HEADING_SIGNUP_USERNAME_TAKEN = "Choose another username"
    const val EMAIL_BODY_SIGNUP_USERNAME_TAKEN =
        "Someone just tried to create a {0} account with this email address, but the username they chose is already in use, so nothing was created. If it was you, sign up again with a different username."
    const val EMAIL_CTA_SIGNUP_AGAIN = "Sign up again"

    // Footers
    const val EMAIL_FOOTER_VERIFY = "If you did not create an account, you can safely ignore this email."
    const val EMAIL_FOOTER_PASSWORD_RESET = "If you did not request a password reset, you can safely ignore this email."
    const val EMAIL_FOOTER_PASSWORD_CHANGED =
        "For security, all active sessions were signed out when your password was changed."

    // Factor-change emails. {0} = workspace name; RECOVERY_CODE_USED body {1} = codes left;
    // EMAIL_FOOTER_FACTOR_CHANGED {0} = time of the change.
    const val EMAIL_SUBJECT_FACTOR_TOTP_ADDED = "Two-factor authentication was turned on ({0})"
    const val EMAIL_HEADING_FACTOR_TOTP_ADDED = "Two-factor authentication is on"
    const val EMAIL_BODY_FACTOR_TOTP_ADDED =
        "An authenticator app was set up for two-factor authentication on your {0} account."
    const val EMAIL_SUBJECT_FACTOR_TOTP_REMOVED = "Your authenticator app was removed ({0})"
    const val EMAIL_HEADING_FACTOR_TOTP_REMOVED = "Your authenticator app was removed"
    const val EMAIL_BODY_FACTOR_TOTP_REMOVED =
        "The authenticator app was removed from your {0} account, so sign-in no longer asks for its " +
            "codes."
    const val EMAIL_SUBJECT_FACTOR_TOTP_RESET_BY_ADMIN = "An administrator removed your authenticator app ({0})"
    const val EMAIL_HEADING_FACTOR_TOTP_RESET_BY_ADMIN = "Your authenticator app was removed"
    const val EMAIL_BODY_FACTOR_TOTP_RESET_BY_ADMIN =
        "An administrator removed the authenticator app from your {0} account. If the workspace " +
            "requires two-factor authentication, you'll set up a new one the next time you sign in."
    const val EMAIL_SUBJECT_FACTOR_RECOVERY_CODE_USED = "A recovery code was used to sign in ({0})"
    const val EMAIL_HEADING_FACTOR_RECOVERY_CODE_USED = "A recovery code was used"
    const val EMAIL_BODY_FACTOR_RECOVERY_CODE_USED =
        "One of your recovery codes was used to sign in to your {0} account. You have {1} recovery " +
            "codes left."
    const val EMAIL_SUBJECT_FACTOR_PASSKEY_ADDED = "A passkey was added to your account ({0})"
    const val EMAIL_HEADING_FACTOR_PASSKEY_ADDED = "A passkey was added"
    const val EMAIL_BODY_FACTOR_PASSKEY_ADDED =
        "A new passkey was added to your {0} account and can now be used to sign in."
    const val EMAIL_SUBJECT_FACTOR_PASSKEY_REMOVED = "A passkey was removed from your account ({0})"
    const val EMAIL_HEADING_FACTOR_PASSKEY_REMOVED = "A passkey was removed"
    const val EMAIL_BODY_FACTOR_PASSKEY_REMOVED =
        "A passkey was removed from your {0} account and can no longer be used to sign in."
    const val EMAIL_SUBJECT_FACTOR_PASSKEY_REMOVED_BY_ADMIN = "An administrator removed one of your passkeys ({0})"
    const val EMAIL_HEADING_FACTOR_PASSKEY_REMOVED_BY_ADMIN = "A passkey was removed"
    const val EMAIL_BODY_FACTOR_PASSKEY_REMOVED_BY_ADMIN =
        "An administrator removed a passkey from your {0} account. It can no longer be used to sign " +
            "in."
    const val EMAIL_SUBJECT_FACTOR_PASSKEYS_RESET_BY_ADMIN = "An administrator removed your passkeys ({0})"
    const val EMAIL_HEADING_FACTOR_PASSKEYS_RESET_BY_ADMIN = "Your passkeys were removed"
    const val EMAIL_BODY_FACTOR_PASSKEYS_RESET_BY_ADMIN =
        "An administrator removed all passkeys from your {0} account. None of them can be used to " +
            "sign in any more."
    const val EMAIL_SUBJECT_FACTOR_IDENTITY_UNLINKED = "A connected account was removed from your account ({0})"
    const val EMAIL_HEADING_FACTOR_IDENTITY_UNLINKED = "A connected account was removed"
    const val EMAIL_BODY_FACTOR_IDENTITY_UNLINKED =
        "A connected account was removed from your {0} account. You can no longer sign in through it."
    const val EMAIL_SUBJECT_FACTOR_IDENTITY_UNLINKED_BY_ADMIN = "An administrator removed a connected account ({0})"
    const val EMAIL_HEADING_FACTOR_IDENTITY_UNLINKED_BY_ADMIN = "A connected account was removed"
    const val EMAIL_BODY_FACTOR_IDENTITY_UNLINKED_BY_ADMIN =
        "An administrator removed a connected account from your {0} account. You can no longer sign " +
            "in through it."
    const val EMAIL_BODY_FACTOR_NOT_YOU =
        "If this wasn't you, reset your password and contact your {0} administrator right away."
    const val EMAIL_FOOTER_FACTOR_CHANGED = "This happened on {0}."

    const val EMAIL_FOOTER_ACCOUNT_LOCKED =
        "If you made these sign-in attempts, you can safely ignore this email. Your account will unlock automatically."
    const val EMAIL_FOOTER_TEST = "Sent by KotAuth to verify SMTP configuration."
    const val EMAIL_FOOTER_INVITE =
        "If you weren’t expecting this, you can safely ignore this email. " +
            "No account will be activated without clicking the link above."
    const val EMAIL_FOOTER_MAGIC_LINK = "If you did not request this link, you can safely ignore this email."
    const val EMAIL_FOOTER_OTP = "If you didn’t request a code, you can safely ignore this email."

    const val BRANDING_TABS_LABEL = "Branding sections"
    const val BRANDING_TAB_THEME = "Theme"
    const val BRANDING_TAB_BRAND = "Brand assets"
    const val BRANDING_TAB_LAYOUT = "Sign-in layout"
    const val BRANDING_PRESETS = "Start from a preset"
    const val BRANDING_PRESET_DARK = "Dark"
    const val BRANDING_PRESET_LIGHT = "Light"
    const val BRANDING_PRESET_SIMPLE = "Simple"
    const val BRANDING_PRESET_NOTE = "A preset replaces every color and the corner radius."
    const val BRANDING_PRESET_NOTE_CUSTOM =
        "Customized — picking a preset replaces every color and the corner radius."
    const val BRANDING_ACCENT = "Accent color"
    const val BRANDING_ACCENT_HINT =
        "Buttons and links. Hover shade and button text follow it automatically — override them under All colors."
    const val BRANDING_CORNERS = "Corners"
    const val BRANDING_CORNERS_SHARP = "Sharp"
    const val BRANDING_CORNERS_ROUNDED = "Rounded"
    const val BRANDING_CORNERS_PILL = "Pill"
    const val BRANDING_CORNERS_CUSTOM = "Corner radius in pixels"
    const val BRANDING_CORNERS_UNIT = "px"
    const val BRANDING_FONT = "Font"
    const val BRANDING_READABILITY = "Readability"
    const val BRANDING_READABILITY_HINT = "Contrast ratio against its background. Under 4.5 : 1 is hard to read."
    const val BRANDING_CHECK_BUTTON = "Button label"
    const val BRANDING_CHECK_BODY = "Body text"
    const val BRANDING_CHECK_MUTED = "Muted text"
    const val BRANDING_CHECK_ERROR = "Error message"
    const val BRANDING_CHECK_LINK = "Links on surface"
    const val BRANDING_CHECK_SAMPLE = "Aa"
    const val BRANDING_CONTRAST_PASSES = "{ratio} : 1 passes"
    const val BRANDING_CONTRAST_TOO_LOW = "{ratio} : 1 too low"
    const val BRANDING_ALL_COLORS = "All colors"
    const val BRANDING_ALL_COLORS_MORE = "10 more"
    const val BRANDING_ALL_COLORS_HIDE = "Hide"
    const val BRANDING_CONTRAST_WARNING_ONE = "1 contrast warning"
    const val BRANDING_CONTRAST_WARNING_MANY = "{count} contrast warnings"
    const val BRANDING_COLOR_ACCENT = "Accent"
    const val BRANDING_COLOR_ACCENT_HOVER = "Accent hover"
    const val BRANDING_COLOR_BUTTON_TEXT = "Button text"
    const val BRANDING_COLOR_PAGE_BG = "Page background"
    const val BRANDING_COLOR_SURFACE = "Surface"
    const val BRANDING_COLOR_INPUT_BG = "Input background"
    const val BRANDING_COLOR_BORDER = "Border"
    const val BRANDING_COLOR_TEXT = "Text"
    const val BRANDING_COLOR_MUTED = "Muted text"
    const val BRANDING_COLOR_ERROR = "Error"
    const val BRANDING_COLOR_SUCCESS = "Success"
    const val BRANDING_SUPPORT_EMAIL = "Support email"
    const val BRANDING_SUPPORT_EMAIL_HINT =
        "Optional. Shown in the footer of transactional emails. Not part of this preview."
    const val BRANDING_LAYOUT = "Sign-in layout"
    const val BRANDING_LAYOUT_CENTERED = "Centered"
    const val BRANDING_LAYOUT_SPLIT = "Split"
    const val BRANDING_LAYOUT_HINT =
        "Applies to sign-in, register and verification pages. Split adds a branded panel on the left; " +
            "on phones it sits above the form."
    const val BRANDING_TAGLINE = "Panel tagline"
    const val BRANDING_TAGLINE_HINT = "Falls back to the workspace name."
    const val BRANDING_PANEL_BG = "Panel background image"
    const val BRANDING_PANEL_BG_HINT = "Optional. Without one the panel uses the accent color."
    const val BRANDING_SHOW_SIGN_IN_APP = "Show the application being signed in to"
    const val BRANDING_SHOW_SIGN_IN_APP_HINT =
        "Adds “to continue to” with the application’s name and icon under your logo."
    const val BRANDING_LOCALE = "Fallback language"
    const val BRANDING_LOCALE_BROWSER = "Follow the browser"
    const val BRANDING_LOCALE_HINT =
        "Used when the browser asks for a language that is not loaded. Add bundles with KAUTH_I18N_BUNDLE_DIR."
    const val BRANDING_PREVIEW_LABEL = "Live preview"
    const val BRANDING_PREVIEW_PAGES = "Page"
    const val BRANDING_PREVIEW_SIGNIN = "Sign in"
    const val BRANDING_PREVIEW_REGISTER = "Register"
    const val BRANDING_PREVIEW_CODE = "Code"
    const val BRANDING_PREVIEW_STATES = "State"
    const val BRANDING_PREVIEW_DEFAULT = "Default"
    const val BRANDING_PREVIEW_ERROR = "Error"
    const val BRANDING_PREVIEW_SUCCESS = "Success"
    const val BRANDING_PREVIEW_DEVICES = "Device"
    const val BRANDING_PREVIEW_DESKTOP = "Desktop"
    const val BRANDING_PREVIEW_PHONE = "Phone"
    const val BRANDING_PREVIEW_CAPTION = "Real page · unsaved changes applied"
    const val BRANDING_PREVIEW_FRAME_TITLE = "Preview of the hosted page"

    // Admin — image upload slots (branding images, application icon)
    const val IMAGE_LOGO_FIELD = "Logo"
    const val IMAGE_FAVICON_FIELD = "Favicon"
    const val IMAGE_ICON_FIELD = "Icon"
    const val IMAGE_LOGO_HINT =
        "Sign-in pages, account portal and emails all use it. Shown at up to 180 × 48 px; " +
            "use a transparent background. Without one, the workspace name is shown."
    const val IMAGE_FAVICON_HINT = "Browser tab icon. See it in the tab above the preview."
    const val IMAGE_ICON_HINT = "Shown up to 256×256. Falls back to the first letter of the app name."
    const val IMAGE_FORMATS_HINT = "PNG, JPEG or WebP, up to 5 MB."
    const val IMAGE_UPLOAD = "Upload image"
    const val IMAGE_REMOVE = "Remove"
    const val IMAGE_USE_URL_INSTEAD = "Use URL instead"
    const val IMAGE_URL_FIELD = "Image URL"
    const val IMAGE_NONE = "No image"
    const val IMAGE_TOO_LARGE = "Images can be up to 5 MB."
    const val IMAGE_MISSING = "Choose an image to upload."
    const val IMAGE_RATE_LIMITED = "Too many uploads. Wait a minute and try again."
    const val IMAGE_UNSAVED_CHANGES = "Save your other changes first, or press Upload to discard them."
    const val IMAGE_UNSUPPORTED_TYPE = com.kauth.domain.service.IMAGE_UNSUPPORTED_TYPE
    const val IMAGE_TOO_MANY_PIXELS = com.kauth.domain.service.IMAGE_TOO_MANY_PIXELS
    const val IMAGE_UNREADABLE = com.kauth.domain.service.IMAGE_UNREADABLE
    const val IMAGE_FOREIGN_ASSET = com.kauth.domain.model.FOREIGN_ASSET_MESSAGE

    const val POST_MAGIC_LINK_TITLE = "Sign in complete"
    const val POST_MAGIC_LINK_INTRO =
        "Adding a passkey lets you sign in faster next time without a magic link."
    const val POST_MAGIC_LINK_ENROLL_CTA = "Enroll a passkey on this device"
    const val POST_MAGIC_LINK_SKIP_CTA = "Continue without a passkey"
    const val POST_MAGIC_LINK_PASSKEY_DEFAULT_NAME = "This device"

    // Admin — role and group detail
    const val RBAC_EDIT = "Edit"
    const val RBAC_CANCEL = "Cancel"
    const val RBAC_MORE_MENU = "More"
    const val RBAC_REMOVE = "Remove"
    const val RBAC_ADD = "Add"
    const val RBAC_NO_DESCRIPTION = "No description"
    const val RBAC_ADD_USER_PLACEHOLDER = "Add a user by name or username"

    const val ROLE_EDIT_HEADING = "Edit role"
    const val ROLE_DELETE = "Delete role\u2026"
    const val ROLE_KIND_WORKSPACE = "Workspace role"
    const val ROLE_KIND_APPLICATION = "Application role \u00b7 {app}"
    const val ROLE_HOLDERS_HEADING = "Who has this role"
    const val ROLE_HOLDERS_HINT = "Everyone who ends up with it, however they got it."
    const val ROLE_HOLDERS_COL_USER = "User"
    const val ROLE_HOLDERS_COL_REASON = "Has it because"
    const val ROLE_HOLDERS_EMPTY = "Nobody has this role yet."
    const val ROLE_HOLDERS_ADD_HINT =
        "Adding someone here assigns the role directly. To remove an inherited one, change the group."
    const val ROLE_REASON_DIRECT = "Assigned directly"
    const val ROLE_REASON_GROUP = "Group: {group}"
    const val ROLE_REASON_GROUP_FROM = "Group: {group}, from {parent}"
    const val ROLE_REASON_ROLE = "Role: {role}"
    const val ROLE_REASON_ROLE_THROUGH = "Role: {role}, through group {group}"
    const val ROLE_INCLUDES_HEADING = "Also grants"
    const val ROLE_INCLUDES_SOME = "Anyone with {role} also gets: {roles}."
    const val ROLE_INCLUDES_NONE = "Nothing else. Include other roles so {role} carries them too."
    const val ROLE_INCLUDE = "Include"
    const val ROLE_INCLUDES_CYCLE_HINT = "A role cannot include one that already includes it."
    const val ROLE_GROUPS_HEADING = "Given through groups"
    const val ROLE_GROUPS_HINT =
        "The groups this role is assigned to. Their members, and members of their subgroups, get it."
    const val ROLE_GROUPS_EMPTY = "This role is not assigned to any group."
    const val ROLE_TOKENS_HEADING = "In tokens"
    const val ROLE_TOKENS_HINT_WORKSPACE =
        "Every access token issued to a signed-in user carries it, with every role it also grants:"
    const val ROLE_TOKENS_HINT_APPLICATION = "Access tokens issued to {app} carry it, with every role it also grants:"
    const val ROLE_TOKENS_ONLY_FOR = "(only in tokens issued to {app})"
    const val ROLE_REMOVE_KEEPS = "{user} keeps it through {reasons}."

    const val RBAC_SHOWN_OF_TOTAL = "Showing {shown} of {total}."
    const val MEMBER_COUNT_ONE = "1 member"
    const val MEMBER_COUNT_MANY = "{count} members"

    const val GROUP_EDIT_HEADING = "Edit group"
    const val GROUP_DELETE = "Delete group\u2026"
    const val GROUP_DELETE_BLOCKED = "Delete or move its subgroups first."
    const val GROUP_TOP_LEVEL = "Top-level group"
    const val GROUP_INSIDE = "Inside "
    const val GROUP_MEMBERS_HEADING = "Members"
    const val GROUP_MEMBERS_EMPTY = "No members yet."
    const val GROUP_SUBGROUPS_HEADING = "Subgroups"
    const val GROUP_SUBGROUPS_HINT = "A subgroup\u2019s members get this group\u2019s roles too."
    const val GROUP_SUBGROUPS_EMPTY = "None."
    const val GROUP_CREATE_SUBGROUP = "Create subgroup"
    const val GROUP_ROLES_HEADING = "Roles every member gets"
    const val GROUP_ROLES_NONE = "None. Members get no roles from this group."
    const val GROUP_INHERITED_HEADING = "Inherited from parent"
    const val GROUP_INHERITED_TOP_LEVEL = "Nothing. This is a top-level group."
    const val GROUP_INHERITED_NONE = "Nothing. The groups above add no roles."
    const val GROUP_INHERITED_FROM = "from {group}"
    const val GROUP_PROVISIONING_HEADING = "Provisioning"
    const val GROUP_PROVISIONING_LOCAL_BEFORE = "Managed here. Groups an identity provider sends through "
    const val GROUP_PROVISIONING_LOCAL_LINK = "provisioning"
    const val GROUP_PROVISIONING_LOCAL_AFTER = " are managed by it."

    const val GROUP_ROLES_NOTE_ONE = "1 direct member gets {roles}."
    const val GROUP_ROLES_NOTE_MANY = "{count} direct members get {roles}."

    fun groupDeleteConfirm(groupName: String) = "Delete group $groupName?"

    const val ROLE_DELETE_CONFIRM = "Delete role {role}?"

    /** Confirmations for the Remove buttons on role and group detail. */
    object RbacRemoveConfirm {
        fun roleFromGroup(
            roleName: String,
            groupName: String,
        ) = "Remove role $roleName from group $groupName?"

        fun memberFromGroup(
            username: String,
            groupName: String,
        ) = "Remove $username from group $groupName?"

        fun childFromRole(
            childName: String,
            roleName: String,
        ) = "Remove $childName from role $roleName?"

        fun roleFromUser(
            roleName: String,
            username: String,
        ) = "Remove role $roleName from $username?"
    }

    // Admin — SCIM provisioning
    const val SCIM_NAV_LABEL = "Provisioning"
    const val SCIM_PAGE_TITLE = "Provisioning"
    const val SCIM_PAGE_SUBTITLE =
        "Let an identity provider create, update, and deactivate this workspace's users and groups over SCIM 2.0."

    const val SCIM_BADGE_NOT_CONNECTED = "Not connected"
    const val SCIM_SETUP_HEADING = "Connect an identity provider"
    const val SCIM_STEP_URL_TITLE = "Copy the base URL"
    const val SCIM_STEP_URL_HINT = "The same for every provisioning client in this workspace."
    const val SCIM_STEP_KEY_TITLE = "Create a provisioning key"
    const val SCIM_STEP_KEY_HINT_BEFORE = "An API key with the "
    const val SCIM_STEP_KEY_HINT_AFTER = " scope, sent as a bearer token."
    const val SCIM_KEY_NAME_LABEL = "Key name"
    const val SCIM_KEY_NAME_DEFAULT = "Provisioning"
    const val SCIM_KEY_DIALECT_HINT = "Pick your identity provider if it is listed. You can change it later."
    const val SCIM_KEY_CREATE_CTA = "Create key"
    const val SCIM_KEY_CREATE_ANOTHER = "Create another key"
    const val SCIM_KEY_SHOWN_ONCE = "Copy it now. It is shown once."
    const val SCIM_KEY_MANAGE_ONE = "Manage or revoke it under "
    const val SCIM_KEY_MANAGE_MANY = "Manage or revoke keys under "
    const val SCIM_API_KEYS_LINK = "Settings › API keys"
    const val SCIM_STEP_PASTE_TITLE = "Paste both into your identity provider"
    const val SCIM_PASTE_COL_IDP = "Identity provider"
    const val SCIM_PASTE_COL_URL = "Base URL goes in"
    const val SCIM_PASTE_COL_KEY = "Key goes in"

    /**
     * The one sentence that follows a freshly created secret.
     *
     * It was written four different ways on four surfaces, so the promise the product makes
     * about a value it will never show again varied by page.
     */
    const val SECRET_SHOWN_ONCE = "Copy it now. You will not see it again."

    /** The same policy stated as a standing fact rather than as a banner. */
    const val API_KEY_SHOWN_ONCE = "A key value is shown once, when you create it."

    const val SCIM_KEYS_COL_NAME = "Key"
    const val SCIM_KEYS_COL_DIALECT = "Dialect"
    const val SCIM_KEYS_COL_LAST_USED = "Last API use"
    const val SCIM_KEYS_COL_STATE = "State"
    const val SCIM_KEYS_NEVER_USED = "Never"

    /**
     * Deliberately not a green "connected" badge. Nothing in the audit log records an individual
     * SCIM request or the key that made it, so any timestamp shown here would be inferred rather
     * than observed — and an operator trusting a wrong "connected" is worse off than one told
     * plainly that the answer is not available yet.
     */
    const val SCIM_STATUS_UNKNOWN =
        "Not verified. KotAuth does not yet record individual SCIM requests in the audit log, so a successful " +
            "connection cannot be confirmed from here. Check your identity provider's own provisioning log."
    const val SCIM_STATUS_NO_KEY =
        "Not connected. This workspace has no API key holding the scim scope, so every provisioning request " +
            "is rejected."

    /**
     * Distinct from [SCIM_STATUS_NO_KEY]: the key table on the same page lists the revoked keys
     * with their badge, so telling the operator there is no such key contradicts the screen.
     */
    const val SCIM_STATUS_KEYS_REVOKED =
        "Not connected. Every API key holding the scim scope in this workspace is revoked, so every " +
            "provisioning request is rejected. Create a new key to reconnect."
    const val SCIM_STATUS_LAST_USE_HINT =
        "Last API use counts any request made with the key, not only provisioning requests."

    const val SCIM_BEHAVIOUR_HEADING = "What provisioning does"
    const val SCIM_DOES_USERS_TITLE = "Removed users are disabled, not deleted"
    const val SCIM_DOES_USERS_TEXT =
        "The account stays in the directory, so audit history and group membership survive."
    const val SCIM_DOES_GROUPS_TITLE = "Groups map to groups here"
    const val SCIM_DOES_GROUPS_TEXT =
        "Members are named by user id. A push that names a user this workspace does not have is rejected " +
            "as a whole, and no user is created."
    const val SCIM_DOES_GROUP_DELETE_TITLE = "Removed groups are deleted for good"
    const val SCIM_DOES_GROUP_DELETE_TEXT =
        "Memberships and role grants go with them. A group that still has subgroups is refused instead."

    const val SCIM_NOTES_HEADING = "Identity provider notes"
    const val SCIM_NOTES_INTRO =
        "Connectors differ in what they ask for and what they put on the wire. Pick the matching dialect when " +
            "you create the key. It is read from the key, never guessed from a request header."

    const val SCIM_DIALECT_FIELD_LABEL = "SCIM dialect"
    const val SCIM_DIALECT_FIELD_HINT =
        "Applies only to keys holding the scim scope. Leave it on the default unless your identity provider " +
            "is listed."

    const val SCIM_DIALECT_SAVE_CTA = "Save"
    const val SCIM_DIALECT_SAVED_TOAST = "Dialect updated. The next provisioning request uses it."

    /**
     * A bootstrapped key's dialect is the entry's optional `scimDialect` field, re-asserted on every
     * restart, so editing it here would last only until the next one. The row points at the field
     * that does own it rather than leaving the operator without a way to change it.
     */
    const val SCIM_DIALECT_ENV_MANAGED = "Env-managed"
    const val SCIM_DIALECT_ENV_MANAGED_HINT =
        "Managed via KAUTH_BOOTSTRAP_API_KEYS. Set the entry's \"scimDialect\" field there; every " +
            "restart re-applies it."
    const val SCIM_DIALECT_ENV_MANAGED_REFUSAL =
        "Bootstrapped keys keep the dialect set by KAUTH_BOOTSTRAP_API_KEYS. Set the entry's " +
            "\"scimDialect\" field there instead."

    /**
     * A submitted id outside the registry means a stale or tampered form, not a new provider: the
     * selector only ever offers registered ids, so the submission is refused rather than quietly
     * saved as something else.
     */
    const val SCIM_DIALECT_UNKNOWN_REFUSAL =
        "That SCIM dialect is not one this version offers. Reload the page and pick a dialect from the list."

    const val SCIM_DIALECT_RFC_LABEL = "Standard SCIM 2.0 (RFC 7644)"
    const val SCIM_DIALECT_ENTRA_LABEL = "Microsoft Entra ID"
    const val SCIM_DIALECT_OKTA_LABEL = "Okta"

    // Where each value goes, named as the identity provider's own form names the field.
    const val SCIM_DIALECT_RFC_URL_FIELD = "The SCIM base, endpoint or tenant URL field"
    const val SCIM_DIALECT_RFC_KEY_FIELD = "The bearer or secret token field"
    const val SCIM_DIALECT_ENTRA_URL_FIELD = "Tenant URL"
    const val SCIM_DIALECT_ENTRA_KEY_FIELD = "Secret Token"
    const val SCIM_DIALECT_OKTA_URL_FIELD = "SCIM connector base URL"
    const val SCIM_DIALECT_OKTA_KEY_FIELD = "API Token, with authentication mode HTTP Header"

    val SCIM_DIALECT_RFC_NOTES =
        listOf(
            "The default, and a pass-through: payloads are parsed exactly as RFC 7644 defines them.",
            "Use it for any connector that follows the spec, and as the starting point for one you are unsure about.",
            "Configure the client with the base URL above and the API key as a bearer token.",
        )

    val SCIM_DIALECT_ENTRA_NOTES =
        listOf(
            "Enterprise application → Provisioning asks for two fields: Tenant URL and Secret Token.",
            "Tenant URL is the base URL above; Secret Token is the API key.",
            "Its patch requests send `active` as the strings \"True\" and \"False\"; this dialect reads them as " +
                "the booleans the spec requires, so a deprovision is not silently ignored.",
        )

    val SCIM_DIALECT_OKTA_NOTES =
        listOf(
            "Provisioning → Integration asks for the SCIM connector base URL, the unique identifier field for " +
                "users (use userName), and the authentication mode (HTTP Header, with the API key as the bearer " +
                "token).",
            "Enable Push New Users, Push Profile Updates, and Push Groups; deactivation arrives as a patch on " +
                "`active`.",
            "Its group pushes carry an advisory `display` name beside each member id. KotAuth stores none of " +
                "it under any dialect; this dialect drops it before the request is checked, so a `display` of " +
                "the wrong type is tolerated here instead of rejecting the whole push. The id is kept, and it " +
                "is the only part that identifies anyone.",
        )

    /**
     * Markers for a record an identity provider owns via SCIM.
     *
     * KotAuth stores that an `externalId` was set, never which provider set it, so the copy names
     * no vendor. The overwrite warning is the reason the badge exists: without it an operator edits
     * a name here, the next sync reverts it, and nothing on screen explains why.
     */
    const val SCIM_IDP_MANAGED_HEADING = "Identity provider"
    const val SCIM_IDP_MANAGED_BADGE = "IdP-managed"
    const val SCIM_IDP_MANAGED_MAY_BE_OVERWRITTEN =
        "This record is provisioned by an identity provider. Changes made here may be overwritten by the " +
            "identity provider on its next sync. Edit it there instead."
    const val SCIM_IDP_EXTERNAL_ID_LABEL = "External ID"
    const val SCIM_IDP_EXTERNAL_ID_HINT =
        "The identifier the identity provider uses for this record. It is how a sync finds the record again."

    /**
     * The badge on a record created by the broker on a first sign-in.
     *
     * The SCIM warning cannot be reused verbatim: no sync ever runs over a brokered account, so
     * "may be overwritten on its next sync" would send an operator looking for a sync that does
     * not exist. Same badge, different reason for it.
     */
    const val IDP_MANAGED_BROKERED_ORIGIN =
        "This account was created on a first sign-in through an identity provider. The person " +
            "signs in there and has no password here unless they set one."

    /**
     * The SCIM name parts on the user create and edit forms.
     *
     * They are stored beside the display name, never derived from it: the SCIM mapper keeps
     * `name.givenName` and `name.familyName` independent of `fullName`, so the hint has to stop an
     * operator expecting one to rewrite the other.
     */
    const val USER_GIVEN_NAME_LABEL = "Given name"
    const val USER_SUBJECT_LABEL = "Subject (sub)"
    const val USER_FAMILY_NAME_LABEL = "Family name"
    const val USER_NAME_PARTS_HINT =
        "Optional. Stored separately from the display name, so filling these in never rewrites Full name."

    /**
     * The username field's format rule, shown on the create-user form and the user-detail edit
     * form. Usernames used to be permanent; they are now editable so a generated handle doesn't
     * have to stick forever.
     */
    const val USERNAME_LABEL = "Username"
    const val USERNAME_FORMAT_HINT = "Letters, digits, dots, underscores, hyphens, @, and +."

    /** Usernames are stored lowercased; uppercase input is accepted and normalized, not rejected. */
    const val USERNAME_LOWERCASE_HINT = "Saved in lowercase, regardless of how it's typed here."

    /** Create-user form only: username-suggest.js fills the field from the email until it is edited. */
    const val USERNAME_SUGGEST_HINT =
        "Suggested from the email. Edit it if you prefer another; it is saved in lowercase. " +
            "Left blank, one is generated."

    /** Group detail only: provisioning carries no roles, so the one thing the UI owns is safe to edit. */
    const val SCIM_IDP_MANAGED_ROLES_EDITABLE =
        "Role assignment is not provisioned and stays editable. Roles are assigned here and nowhere else, so a " +
            "sync never changes them."

    // ── Identity providers ──────────────────────────────────────────────────

    const val APP_ACCESS_HEADING = "Application access"
    const val APP_ACCESS_EMPTY = "This user hasn't approved any application on a consent screen."
    const val APP_ACCESS_COL_UPDATED = "Last approved"
    const val APP_ACCESS_REVOKE = "Revoke"
    const val APP_ACCESS_REVOKE_CONFIRM =
        "Revoke this application's access? Its sessions for this user end now, and the user sees " +
            "the consent screen again at their next sign-in to it."
    const val APP_ACCESS_HINT =
        "Applications that ask for consent, and what this user allowed them. Revoking ends that " +
            "application's sessions for the user."
    const val LINKED_IDENTITIES_UNLINK = "Unlink"
    const val LINKED_IDENTITIES_UNLINK_CONFIRM =
        "Unlink this identity? The user can no longer sign in through it. If the provider links " +
            "accounts by email, their next sign-in through it links it again."
    const val LINKED_IDENTITIES_UNLINK_LAST_CONFIRM =
        "This is the user's only way to sign in. After unlinking, they can't sign in until you set a " +
            "temporary password or send a reset email. Unlink anyway?"

    const val IDP_BUILT_IN = "Built-in adapter"
    const val IDP_JIT_OFF = "JIT off"
    const val IDP_STATUS_ENABLED = "Enabled"
    const val IDP_STATUS_DISABLED = "Disabled"
    const val IDP_STATUS_NOT_CONFIGURED = "Not configured"
    const val IDP_TILE_OAUTH2_HINT = "Built-in OAuth 2.0"

    // No vendor named here: a name in the UI reads as a provider this implementation has been
    // run against, and none has. See ADR-20.
    const val IDP_TILE_OIDC_HINT = "Any issuer with a discovery document"

    fun jitOnWithDomains(domainCount: Int): String =
        when (domainCount) {
            0 -> "JIT on \u00b7 no domains"
            1 -> "JIT on \u00b7 1 domain"
            else -> "JIT on \u00b7 $domainCount domains"
        }

    fun recentFailures(count: Int): String = if (count == 1) "1 recent failure" else "$count recent failures"

    // Identity provider diagnostics — the sign-in failures only a real sign-in can reveal
    const val IDP_FAILURES_HINT =
        "Sign-ins that reached this provider and did not end in a session. A callback URL the " +
            "provider does not recognise appears here and nowhere else. Testing the issuer's " +
            "discovery document cannot see it."
    const val IDP_FAILURES_EMPTY = "No sign-in failures recorded for this provider."
    const val IDP_FAILURES_COL_WHEN = "When (UTC)"
    const val IDP_FAILURES_COL_REASON = "Reason"
    const val IDP_FAILURES_COL_DOMAIN = "Email domain"
    const val IDP_FAILURES_COL_REFERENCE = "Reference"
    const val IDP_FAILURE_EMAIL_NOT_VERIFIED = "Provider did not verify the email address"
    const val IDP_FAILURE_DOMAIN_NOT_ALLOWED = "Email domain not on the allowed list"
    const val IDP_FAILURE_USERNAME_CONFLICT = "A local account already uses that email as its username"
    const val IDP_FAILURE_IDP_RETURNED_ERROR = "Rejected at the provider"
    const val IDP_FAILURE_UNRECOGNISED = "Unrecognised failure"

    const val IDP_ADD_TITLE = "Add an OIDC provider"
    const val IDP_ADD_BUTTON = "Add provider"
    const val IDP_DELETE_BUTTON = "Delete provider"
    const val IDP_DELETE_DESCRIPTION =
        "Anyone who signs in through this provider loses that route immediately. Accounts already " +
            "linked to it keep the link but cannot use it."
    const val IDP_DELETE_CONFIRM =
        "Delete this identity provider? Anyone who signs in through it loses that route immediately, " +
            "and accounts already linked to it keep the link but cannot use it."
    const val IDP_KEY_LABEL = "Provider key"

    // Deliberately not a real vendor: a named one in a form field reads as a provider this
    // implementation has been run against, and none has.
    const val IDP_KEY_PLACEHOLDER = "workforce-sso"
    const val IDP_KEY_HINT =
        "Lower-case letters, digits and hyphens. It appears in the callback URL and cannot be " +
            "changed once saved, because accounts already linked to this provider point at it."
    const val WORKSPACE_PUBLIC_DOMAIN_LABEL = "Public domain"
    const val WORKSPACE_PUBLIC_DOMAIN_HINT =
        "The origin your users sign in on, such as https://auth.example.com. The issuer, sign-in and " +
            "account pages, and every link Kotauth emails move to it. Point the domain at this instance " +
            "first. Leave blank to use the instance's own address."

    const val IDP_KEY_INVALID =
        "That is not a provider key. Use 1 to 32 lower-case letters, digits or hyphens."
    const val IDP_KIND_OIDC = "OpenID Connect"
    const val IDP_DISPLAY_NAME_LABEL = "Display name"
    const val IDP_DISPLAY_NAME_PLACEHOLDER = "Workforce SSO"
    const val IDP_DISPLAY_NAME_HINT = "Shown on the sign-in button. Defaults to the provider key."
    const val IDP_ISSUER_LABEL = "Issuer URL"
    const val IDP_ISSUER_PLACEHOLDER = "https://idp.example.com"
    const val IDP_ISSUER_HINT =
        "Required for OIDC. Must match the 'iss' claim of the issuer's ID tokens; discovery is " +
            "read from {issuer}/.well-known/openid-configuration."
    const val IDP_CLIENT_ID_LABEL = "Client ID"
    const val IDP_CLIENT_ID_PLACEHOLDER = "Client ID issued by the provider"
    const val IDP_CLIENT_SECRET_LABEL = "Client secret"
    const val IDP_SECRET_NEW_HINT = "Stored encrypted."
    const val IDP_SECRET_STORED_HINT = "Stored encrypted. Leave blank to keep existing secret."
    const val IDP_SCOPES_LABEL = "Scopes"
    const val IDP_SCOPES_HINT = "Space-separated. An OIDC provider must request 'openid'."
    const val IDP_AUTHORIZATION_ENDPOINT_LABEL = "Authorization endpoint"
    const val IDP_TOKEN_ENDPOINT_LABEL = "Token endpoint"
    const val IDP_JWKS_URI_LABEL = "JWKS URI"
    const val IDP_ENDPOINT_OVERRIDE_HINT =
        "Optional. Leave blank to use the value from the issuer's discovery document."

    // Just-in-time provisioning — the two columns that decide whether a brokered sign-in
    // may create a local account.
    const val IDP_JIT_TITLE = "Create accounts on first sign-in"
    const val IDP_JIT_ENABLE_LABEL = "Create accounts automatically"
    const val IDP_JIT_HINT =
        "When on, someone signing in through this provider for the first time gets an account " +
            "here, but only if the provider says their email is verified and its domain is " +
            "on the list below."
    const val IDP_TRUST_EMAIL_LABEL = "Trust this provider's email claim"
    const val IDP_TRUST_EMAIL_TOGGLE = "Treat the address as verified"
    const val IDP_TRUST_EMAIL_HINT =
        "Off by default: an account is created or matched only when the provider states the address " +
            "is verified. Some issuers never send that statement at all (Microsoft Entra ID among " +
            "them), so sign-in through them is refused until this is on. Turning it on also lets a " +
            "sign-in claim an existing account with the same address, and no domain list narrows " +
            "that. Turn it on only for an issuer whose addresses you control."
    const val IDP_JIT_DOMAINS_LABEL = "Allowed email domains"
    const val IDP_JIT_DOMAINS_EMPTY =
        "No domains listed, so no account is created automatically even with the toggle on. " +
            "An empty list is the feature switched off, never a wildcard."
    const val IDP_JIT_DOMAINS_HINT =
        "Untick a domain and save to remove it. Domains are stored lower-case; duplicates are " +
            "ignored."
    const val IDP_JIT_DOMAIN_ADD_LABEL = "Add a domain"
    const val IDP_JIT_DOMAIN_ADD_PLACEHOLDER = "example.com"
    const val IDP_JIT_DOMAIN_ADD_HINT = "A bare domain, one per save. It is added when you save the provider."

    // Test discovery — the setup aid, and the half of setup it cannot see.
    const val IDP_DISCOVERY_BUTTON = "Test discovery"
    const val IDP_CONNECTION_HEADING = "Connection"
    const val IDP_FAILURES_HEADING = "Recent sign-in failures"
    const val IDP_ADVANCED_SUMMARY = "Advanced endpoint overrides"
    const val IDP_ENABLE_ACTION = "Enable"
    const val IDP_DISABLE_ACTION = "Disable"
    const val IDP_CALLBACK_HINT_NEW =
        "Register this callback URL with the issuer. The provider key you enter below completes it."
    const val IDP_DISCOVERY_TITLE = "Discovery test"
    const val IDP_DISCOVERY_VERIFIED_TITLE = "What this test verified"
    const val IDP_DISCOVERY_KEYS_LABEL = "Signing keys published"
    const val IDP_DISCOVERY_KEYS_UNREAD = "The key set could not be read"
    const val IDP_DISCOVERY_NOT_VERIFIED_TITLE = "What this test did not verify"
    const val IDP_DISCOVERY_NOT_VERIFIED_REDIRECT =
        "Your redirect URI. Discovery reads what the issuer publishes; nothing here asks the " +
            "provider whether it will accept the callback URL below. A URL the provider does not " +
            "recognise is refused at the provider, after this page has said the endpoints resolve, " +
            "and shows up only under Recent sign-in failures."
    const val IDP_DISCOVERY_NOT_VERIFIED_CREDENTIALS =
        "Your client ID and client secret. Nothing in this test authenticates as this client. " +
            "The first request that does is a real sign-in."
    const val IDP_DISCOVERY_CALLBACK_LABEL = "Register this exact callback URL at the provider:"
    const val IDP_DISCOVERY_FAILED_TITLE = "Discovery did not resolve"

    /**
     * Human-readable name for a provider key. The two reserved keys keep their brand casing;
     * any other key is title-cased from its own value so a provider always has a label.
     */
    fun providerDisplayName(key: ProviderKey): String =
        when (key) {
            ProviderKey.GOOGLE -> LOGIN_PROVIDER_GOOGLE
            ProviderKey.GITHUB -> LOGIN_PROVIDER_GITHUB
            else ->
                key.value
                    .split("-")
                    .filter { it.isNotBlank() }
                    .joinToString(" ") { part -> part.replaceFirstChar { c -> c.uppercaseChar() } }
        }

    /**
     * All `const val String` declarations in this object, keyed by their field name.
     * Used by the translation infrastructure as the English source of truth for
     * `EnglishOnlyTranslation` and as the fallback inside `BundleTranslation`.
     *
     * Computed once via reflection — the cost is amortized over the application's
     * lifetime. Function-based templates (e.g. parameterized placeholders) are
     * intentionally excluded; those use `{0}`-style placeholders in template strings.
     */
    val byKey: Map<String, String> by lazy {
        EnglishStrings::class.java.declaredFields
            .asSequence()
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .associate { field ->
                field.isAccessible = true
                field.name to (field.get(null) as String)
            }
    }
}
