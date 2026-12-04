# Name fields

A workspace chooses how its own forms ask for a person's name: **Authentication → Sign-up → Name fields** in the
console, or `nameFormat` with `PATCH /workspace`.

| Setting | The forms ask for | Stored | In tokens |
|---|---|---|---|
| **Full name** (`FULL_NAME`, default) | One "Full name" field | `name` | `name` |
| **First and last name** (`GIVEN_FAMILY`) | "First name" and "Last name", both required | both parts, and `name` built as "First Last" | `name`, `given_name`, `family_name` |

The setting applies to the register page, finishing a sign-up through a social provider, invite
acceptance (only when the invite was sent without a name) and the account portal's profile.

- Switching changes no stored user. Someone who signed up under *Full name* keeps their name, and
  the portal shows empty first and last name fields until they fill them in.
- A full name is never split into parts. Applications that need the parts should ask the workspace
  to use *First and last name*, or read `given_name` and `family_name` when present.
- `given_name` and `family_name` appear in the ID token and the userinfo response only when the
  user has them. Parts set by an administrator or by SCIM are emitted too.
- Under *Full name*, editing the name in the portal leaves any parts an administrator set.

## Invites

An administrator can invite someone by email address alone. The invite page then asks the
invitee for a name, in the workspace's format, before they can set a password. An invite that
already carries a name asks for nothing more.
