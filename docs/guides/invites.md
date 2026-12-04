# Inviting users

An invite creates a user without a password and emails them a link that is valid for 72 hours.
The user opens it, chooses a password, and is signed in.

## Sending an invite

- **Console:** Directory → Users → **Create user**, choose **Email them an invitation**.
- **Admin API:** `POST /t/{slug}/api/v1/users/invite` with a key that has `users:write`.

The workspace needs SMTP configured (**Settings → Email delivery**). Without it the console
disables the invite option and the API answers `422`.

## Sending the user back to your application

By default an accepted invite ends in the account portal. When the invite comes from your own
application, name that application and the user goes back to it instead:

```http
POST /t/acme/api/v1/users/invite
Authorization: Bearer kauth_...
Content-Type: application/json

{ "email": "ada@example.com", "fullName": "Ada Lovelace", "clientId": "crm-web" }
```

In the console, pick it under **Return to application** on the new-user form.

After the user sets a password, the page shows **Continue to {application}**. It links to the
application's **launcher URL**, so set one on the application (Apps → Applications → the app →
Launcher). That URL should start your sign-in, for example by redirecting to Kotauth's
`/authorize`. Accepting the invite already signed the user in to the workspace, so `/authorize`
issues a code without showing the login form.

- **MFA still applies.** If the workspace requires a second factor, or your app asks for one with
  `acr_values`, `/authorize` sends the user to set one up or enter it before issuing the code.
- **Fallbacks.** The user goes to the account portal when the application has no launcher URL,
  has been disabled or deleted, or the invite named none.
- **Resending** (`POST /users/{userId}/resend-invite`, or **Resend invite** on the user's page)
  replaces the link and keeps the application. Send `{ "clientId": "..." }` to change it.

## What accepting does

- sets the password and marks the email as verified;
- clears the account's pending setup, including a forced password change;
- signs the user in for the workspace's SSO session lifetime (`KAUTH_SSO_SESSION_TTL_SECONDS`);
- records `USER_INVITE_ACCEPTED` and `LOGIN_SUCCESS` (with `method: invite`) in the audit log.

A disabled or locked account can't accept an invite. The link stays valid, so it works once the
account is enabled or unlocked.
