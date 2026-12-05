# Bot check on the register page

A workspace that lets people sign themselves up can ask them to pass a bot check first. The
check runs only on the hosted register page (`/t/{slug}/register`), and it is off until an
operator turns it on. Kotauth supports [Cloudflare Turnstile](https://developers.cloudflare.com/turnstile/).

## Turning it on

1. In the Cloudflare dashboard, add a Turnstile widget for the host that serves Kotauth (for
   example `sso.example.com`). Copy its **site key** and **secret key**.
2. In the admin console, open the workspace's **Authentication → Sign-up** and turn on **Let people create their own account**.
   Under **Check for bots**, tick it, paste both keys and save.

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
with "We couldn't confirm you're not a robot" (HTTP 422), and no account is created. So does a
token Cloudflare accepts but that was solved somewhere else: Siteverify reports the hostname and
action it was solved for, and Kotauth accepts only the host of `KAUTH_BASE_URL` or the workspace's
public URL, with the action `register`. Cloudflare's published test secret keys answer for
`example.com` whatever the page, so with those the host and action aren't checked.

The bot check covers the register page only. Sign-in, forgot-password and the email-code pages are
protected by their rate limits.

## When Cloudflare can't be reached

By default the check fails closed: if Siteverify times out, can't be reached, answers 5xx or 429,
or reports its own internal error, the sign-up is refused with HTTP 503 and the person is asked to
try again in a few minutes.

Tick **Let sign-ups through when the provider can't be reached** (`"failOpen": true`) to let
sign-ups through during an outage instead. It never lets a refused token or a filled-in honeypot
through.

## When the keys are wrong

Fail-open covers an outage, never a configuration mistake. If Siteverify refuses the workspace's
secret key, or refuses the request itself (any other 4xx), every sign-up is refused with HTTP 503
and the error is logged at error level until an operator fixes the keys. The same happens when the
stored secret key can't be decrypted, for example after `KAUTH_SECRET_KEY` changed: the check stays
on, sign-ups are refused, and the stored value is kept until someone enters the secret key again.

## Backups

A backup carries the provider, the site key and the fail-open choice, never the secret key
(`tenant.botCheck.secretKey` is listed among the redacted fields). An imported workspace has the
check off until an operator enters the secret key again and turns it back on.

## Translations

The page's strings are `BOT_CHECK_NOTICE`, `BOT_CHECK_FAILED`, `BOT_CHECK_UNAVAILABLE` and
`BOT_CHECK_HONEYPOT_LABEL`. The widget itself follows the page's language.
