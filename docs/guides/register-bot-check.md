# Bot check on the register page

A workspace that lets people sign themselves up can ask them to pass a bot check first. The
check runs only on the hosted register page (`/t/{slug}/register`), and it is off until an
operator turns it on. Kotauth supports [Cloudflare Turnstile](https://developers.cloudflare.com/turnstile/).

## Turning it on

1. In the Cloudflare dashboard, add a Turnstile widget for the host that serves Kotauth (for
   example `sso.example.com`). Copy its **site key** and **secret key**.
2. In the admin console, open the workspace's **Settings** and find **Bot Check on Sign-Up**.
   Paste both keys, tick **Check for bots on the register page** and save.

Or with the REST API (`workspace:write`):

```http
PATCH /t/{slug}/api/v1/workspace
Content-Type: application/json

{"botCheck": {"enabled": true, "provider": "TURNSTILE",
              "siteKey": "0x4AAAA...", "secretKey": "0x4AAAA..."}}
```

The check can't be turned on until both keys are set. The site key is public: the register page
hands it to the widget. The secret key is stored encrypted with `KAUTH_SECRET_KEY`. It is
write-only: the console and `GET /workspace` only say whether one is stored (`secretKeySet`).
Leave it blank, or leave it out of the request, to keep the stored one.

## What the register page does

While the check is on, the register page:

- loads Turnstile's script and shows its widget above the submit button. Nothing loads on any
  other page, and nothing loads while the check is off;
- sends a Content-Security-Policy that allows `https://challenges.cloudflare.com` in
  `script-src` and `frame-src`. Only the register page's policy names that origin;
- adds a hidden honeypot field. People never see it; a bot that fills it in is refused without
  asking Cloudflare.

On `POST /register`, after the form token and the rate limit and before anything is looked up or
written, Kotauth sends the widget's token to Turnstile's Siteverify endpoint with a five-second
timeout. A token Cloudflare refuses, a missing token or a filled-in honeypot gets the form back
with "We couldn't confirm you're not a robot" (HTTP 422), and no account is created.

## When Cloudflare can't be reached

By default the check fails closed: if Siteverify times out, errors, or refuses the workspace's
secret key, the sign-up is refused with HTTP 503 and the person is asked to try again in a few
minutes. A refused secret key is logged at error level, since nobody can sign up until an
operator fixes it.

Tick **Let sign-ups through when the provider can't be reached** (`"failOpen": true`) to let
sign-ups through during an outage instead. It never lets a refused token or a filled-in honeypot
through.

## Backups

A backup carries the provider, the site key and the fail-open choice, never the secret key
(`tenant.botCheck.secretKey` is listed among the redacted fields). An imported workspace has the
check off until an operator enters the secret key again and turns it back on.

## Translations

The page's strings are `BOT_CHECK_NOTICE`, `BOT_CHECK_FAILED`, `BOT_CHECK_UNAVAILABLE` and
`BOT_CHECK_HONEYPOT_LABEL`. The widget itself follows the page's language.
