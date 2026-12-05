# Frontend Architecture

CSS, JavaScript, and htmx patterns for KotAuth's admin UI. Component-scoped CSS
source files compiled to two minified bundles at build time using LightningCSS.
CSP-safe JavaScript interactions via `data-*` attributes. Surgical htmx for
in-page state transitions. No Node.js in the final Docker image.

---

## Table of Contents

1. [Two-Bundle Strategy](#two-bundle-strategy)
2. [Folder Structure](#folder-structure)
3. [Tooling](#tooling)
4. [Design Tokens](#design-tokens)
5. [Theming Model](#theming-model)
6. [BEM Convention](#bem-convention)
7. [File Responsibilities](#file-responsibilities)
8. [Component Reference](#component-reference)
   - [Console layout rules](#console-layout-rules)
9. [Writing New Components](#writing-new-components)
10. [Kotlin Integration](#kotlin-integration)
11. [Build Pipeline](#build-pipeline)
12. [Dockerfile Integration](#dockerfile-integration)
13. [Development Workflow](#development-workflow)
14. [JavaScript — settings.js](#javascript--settingsjs)
15. [htmx Patterns](#htmx-patterns)
16. [Rules and Constraints](#rules-and-constraints)

---

## Two-Bundle Strategy

KotAuth compiles two separate CSS bundles instead of one monolithic file.

| Bundle | Entry point | Output | Audience |
|---|---|---|---|
| Admin | `frontend/css/index-admin.css` | `static/kotauth-admin.css` | Admin console (`/admin/**`) |
| Auth  | `frontend/css/index-auth.css`  | `static/kotauth-auth.css`  | Auth pages (`/login`, `/register`, etc.) |

**Why separate bundles?**

- Auth pages don't need shell layout, rail nav, or data table CSS — they just need a centered card.
- Admin is visually fixed (KotAuth dark theme). Auth is tenant-customizable (white-label).
- Smaller bundles = faster first-paint on the auth flow, which is the end-user critical path.
- The theming architecture is fundamentally different between the two (see [Theming Model](#theming-model)).

---

## Folder Structure

```
project-root/
│
├── frontend/                          ← CSS source — never served directly
│   └── css/
│       ├── index-admin.css            ← Admin bundle entry point (imports only)
│       ├── index-auth.css             ← Auth bundle entry point (imports only)
│       │
│       ├── base/
│       │   ├── tokens.css             ← Design tokens (admin bundle only)
│       │   ├── reset.css              ← Box-sizing and base body rules (both bundles)
│       │   └── typography.css         ← Font stack, links, code (admin bundle only)
│       │
│       ├── layout/                    ← Admin bundle only
│       │   ├── shell.css              ← .shell, .shell-body, body overflow
│       │   ├── topbar.css             ← .shell-topbar, .ws-dropdown, .topbar-*
│       │   ├── rail.css               ← .rail, .rail-item, .rail-brand
│       │   ├── sidebar.css            ← .ctx-panel, .ctx-item
│       │   └── content.css            ← .main, .content, .page-header, .breadcrumb
│       │
│       ├── components/                ← Admin bundle only
│       │   ├── button.css             ← .btn, .btn--primary/ghost/danger/warning/sm/icon
│       │   ├── badge.css              ← .badge, .badge--active/inactive/confidential/danger
│       │   ├── alert.css              ← .alert, .alert-error, .alert-success, .alert-warn
│       │   ├── card.css               ← .card, .card-body, .card-title (legacy)
│       │   ├── form.css               ← input, select, textarea, label, .field (legacy global)
│       │   ├── stat-card.css          ← .stat-grid, .stat-card, .stat-label, .stat-value
│       │   ├── table.css              ← .data-table, .data-table__name/meta/actions (BEM)
│       │   ├── empty-state.css        ← .empty-state, .empty-state__icon/title/desc/cta (BEM)
│       │   ├── ov-card.css            ← .ov-card, .ov-card__section-label/row/label/value (BEM)
│       │   ├── notice.css             ← .notice, .notice--success/error (BEM)
│       │   ├── copy-btn.css           ← .copy-btn hover/copied state (extends btn--ghost btn--icon)
│       │   ├── divider.css            ← .divider horizontal separator
│       │   ├── danger-zone.css        ← .danger-zone card for destructive actions
│       │   ├── typed-delete.css       ← .typed-delete__* typed delete confirmation
│       │   ├── section.css            ← .section, .section__header/title (legacy)
│       │   ├── toggle.css             ← .toggle switch component (BEM)
│       │   ├── check-row.css          ← .check-row checkbox row (BEM)
│       │   ├── radio-row.css          ← .radio-row radio button row (BEM)
│       │   ├── layout-choice.css      ← .layout-choice thumbnail radio cards
│       │   ├── chip-grid.css          ← .chip-grid, .scope-chip multi-select chips (BEM)
│       │   └── demo-banner.css        ← .demo-banner fixed top bar (both bundles)
│       │
│       ├── pages/                     ← Page-specific styles
│       │   ├── workspace-overview.css ← Workspace overview page
│       │   ├── app-detail.css         ← Application detail page
│       │   ├── user-detail.css        ← .user-header, .lock-icon, .edit-row/actions (BEM)
│       │   ├── directory-detail.css   ← Role/group detail columns, cards, rows; provisioning steps (BEM)
│       │   ├── branding.css           ← Branding settings page
│       │   └── settings.css           ← .toggle-row, .provider-header, .copy-field,
│       │                                 .key-table, .setup-row (settings pages)
│       │
│       ├── admin/                     ← Admin-specific pages (legacy)
│       │   ├── login.css              ← .login-shell, .brand-mark, .login-card
│       │   ├── form-card.css          ← .form-card, .form-section-title, .checkbox-row
│       │   └── welcome.css            ← Admin welcome page
│       │
│       └── auth/                      ← Auth bundle only
│           ├── shell.css              ← body centered layout
│           ├── brand.css              ← .brand, .brand-logo, .brand-name, .brand-tagline
│           ├── card.css               ← .card, .card-title, .card-subtitle (auth variant)
│           ├── form.css               ← input, label, .field (auth sizing)
│           ├── button.css             ← .btn (full-width auth primary)
│           ├── alert.css              ← .alert, .alert-error, .alert-success
│           ├── methods.css            ← .auth-divider, .auth-methods, .btn-method
│           ├── code-field.css         ← .code-field (six-cell one-time code)
│           └── misc.css               ← .footer-link, .divider
│
└── src/
    └── main/
        └── resources/
            └── static/
                ├── kotauth-admin.css  ← Compiled output — never edit by hand
                └── kotauth-auth.css   ← Compiled output — never edit by hand
```

**Rule:** `frontend/` is source. `resources/static/` is dist.
Nothing in `frontend/` is referenced directly from Kotlin or served to browsers.
Nothing in `resources/static/` is hand-edited.

---

## Tooling

### LightningCSS

A Rust-based CSS compiler distributed as an npm package (`lightningcss-cli`). It handles:

- `@import` resolution and bundling across all source files
- Vendor prefix injection
- Dead code elimination
- Minification

The CLI is installed locally into `frontend/node_modules/` via the `frontend/package.json` manifest. **Node.js is only needed at build time** — it is not present in the runtime Docker image.

### Installation

No manual installation required for local development or Docker builds. The Gradle `installCssDeps` task runs `npm ci --prefix frontend` automatically before any CSS compilation task.

**Prerequisites:** Node.js (≥ 12) and npm must be available on the developer's machine and in any CI environment that runs `./gradlew build` locally (not needed for Docker builds — the Dockerfile handles it).

The `lightningcss-cli` version is pinned in `frontend/package.json` and locked in `frontend/package-lock.json` for reproducible builds across all environments.

### Build Commands

```bash
# Admin bundle
./node_modules/.bin/lightningcss --bundle --minify --targets '>= 0.5%' \
  frontend/css/index-admin.css \
  -o src/main/resources/static/kotauth-admin.css

# Auth bundle
lightningcss --bundle --minify --targets '>= 0.5%' \
  frontend/css/index-auth.css \
  -o src/main/resources/static/kotauth-auth.css
```

Or use Gradle (which runs both automatically before packaging):

```bash
./gradlew compileCssAdmin compileCssAuth
# or just:
./gradlew build  # both CSS tasks run automatically before processResources
```

---

## Design Tokens

All tokens are defined in `frontend/css/base/tokens.css` and are used **exclusively** in the admin bundle. Token names follow the `--color-*` convention.

```css
/* frontend/css/base/tokens.css */

:root {
  /* Backgrounds */
  --color-bg:           #0c0c0e;
  --color-surface:      #131316;
  --color-card:         #18181c;
  --color-input:        #27272a;
  --color-row-hover:    rgba(255, 255, 255, 0.025);

  /* Borders */
  --color-border:       rgba(255, 255, 255, 0.07);
  --color-border-md:    rgba(255, 255, 255, 0.11);
  --color-border-em:    rgba(255, 255, 255, 0.18);

  /* Text */
  --color-text:         #f1f1f2;
  --color-muted:        #a2a2a9;
  --color-subtle:       #72727a;

  /* Accent — brand blue */
  --color-accent:         #1fbcff;
  --color-accent-hover:   #0ea5d9;
  --color-accent-bg:      rgba(31, 188, 255, 0.08);
  --color-accent-border:  rgba(31, 188, 255, 0.22);

  /* Semantic colors (green / red / amber) each have -bg and -border variants */

  /* Typography */
  --font-sans: 'IBM Plex Sans', system-ui, -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
  --font-mono: 'Inconsolata', 'SF Mono', 'Fira Code', 'Cascadia Code', monospace;

  /* Spacing: --space-1 (4px) through --space-10 (40px) */
  /* Page width */
  --page-width-wide: 1200px;  /* lists, detail and status pages */
  --page-width-form: 720px;   /* settings, create and edit forms */
  /* Radius:  --radius-none through --radius-xl are all 0 (square corners); --radius-full (9999px) for dots and avatars */
  /* Border shorthands: --border, --border-md, --border-em */
}
```

**Reference table:**

| Token | Value | Use |
|---|---|---|
| `--color-bg` | `#0c0c0e` | Page background |
| `--color-surface` | `#131316` | Topbar, rail, sidebar |
| `--color-card` | `#18181c` | Cards, panels |
| `--color-text` | `#f1f1f2` | Primary text |
| `--color-muted` | `#a2a2a9` | Labels, secondary |
| `--color-subtle` | `#72727a` | Hints, empty, disabled |
| `--color-accent` | `#1fbcff` | Brand blue, links, focus |
| `--color-green` | `#4ade80` | Active, success |
| `--color-red` | `#f87171` | Danger, error |
| `--color-amber` | `#fbbf24` | Warning, reversible |

---

## Theming Model

Auth pages and the admin console use **completely different theming approaches**.

### Admin console — fixed theme

The admin console always renders in KotAuth's default dark theme. Design tokens are hardcoded in `base/tokens.css` and are not overrideable at runtime.

### Auth pages — tenant white-label

Auth pages (`/login`, `/register`, `/reset-password`, etc.) are fully white-labeled per tenant. The visual identity is stored in the database as a `TenantTheme` record.

**How it works:**

1. A request arrives at an auth route.
2. The route loads the `Tenant` from the database, which includes a `TenantTheme`.
3. `AuthView.authHead()` calls `theme.toCssVars()` and injects the result as an inline `<style>` block in the page `<head>`, **before** the stylesheet `<link>`.
4. The auth stylesheet (`kotauth-auth.css`) uses `var(--color-accent)`, `var(--color-bg)`, etc. — it has no `:root {}` defaults of its own.
5. The injected variables are the only definitions — they win by default.

```html
<!-- Rendered in <head> — example with a custom brand -->
<style>
:root {
  --color-accent:       #e040fb;
  --color-bg:           #0f0015;
  --color-card:         #1a0d2e;
  /* ... all 9 tenant tokens ... */
}
</style>
<link rel="stylesheet" href="/static/kotauth-auth.css">
```

**Changing a tenant's visual identity requires only a database update — no recompile, no redeploy.**

### Token names emitted by `TenantTheme.toCssVars()`

| CSS variable | `TenantTheme` field | Purpose |
|---|---|---|
| `--color-accent` | `accentColor` | Brand color — buttons, links, focus |
| `--color-accent-hover` | `accentHoverColor` | Button hover state |
| `--color-bg` | `bgDeep` | Page background |
| `--color-card` | `bgCard` | Card / panel surface |
| `--color-input` | `bgInput` | Form input background |
| `--color-border` | `borderColor` | Border color |
| `--color-text` | `textPrimary` | Primary text |
| `--color-muted` | `textMuted` | Labels, secondary text |
| `--radius` | `borderRadius` | Border radius (single value, auth only) |

Auth CSS uses `--radius` for cards and `calc(var(--radius) - 2px)` for inputs and buttons.
Admin CSS uses fixed scale tokens (`--radius-md`, `--radius-lg`, etc.) from `tokens.css`.

---

## BEM Convention

All class names follow **Block__Element--Modifier** notation. This is the contract between CSS files and Kotlin view code.

### Syntax

```
.block                     Block — standalone component
.block__element            Element — child part of a block
.block--modifier           Modifier — variant of a block or element
.block__element--modifier  Element variant
```

### Rules

**No nesting in CSS.** Every selector is flat. Specificity stays at 0-1-0 for every rule.

```css
/* Correct */
.ov-card__row { ... }
.ov-card__row:hover { ... }

/* Wrong */
.ov-card .ov-card__row { ... }
```

**Modifier always alongside base class.**

```html
<!-- Correct -->
<span class="badge badge--active">Active</span>

<!-- Wrong — modifier without base -->
<span class="badge--active">Active</span>
```

**State via modifier class, never inline style.**

```html
<!-- Correct -->
<span class="badge ${if (active) "badge-active" else "badge-disabled"}">...</span>

<!-- Wrong -->
<span class="badge" style="color: green;">...</span>
```

### Existing class naming

Most existing classes in the admin console use a single-dash modifier convention (`.btn-ghost`, `.btn-danger`, `.badge-active`) for historical reasons. New components should follow strict BEM double-dash (`.btn--ghost`, `.badge--active`). `ov-card.css` is the reference example for all new work.

---

## File Responsibilities

| File | Bundle | Responsibility |
|---|---|---|
| `base/tokens.css` | Admin | All CSS custom properties — single source of truth for admin design values |
| `base/reset.css` | Both | Box-sizing reset, base body rules, the global `[hidden]` rule |
| `base/typography.css` | Admin | Font stack, link color, code font |
| `layout/shell.css` | Admin | `.shell`, `.shell-body`, body overflow |
| `layout/topbar.css` | Admin | Topbar, workspace switcher dropdown, search, avatar |
| `layout/rail.css` | Admin | Icon navigation rail |
| `layout/sidebar.css` | Admin | Context panel, section titles, nav items |
| `layout/content.css` | Admin | Main content area, `.page-header`, `.breadcrumb` |
| `components/button.css` | Admin | `.btn` + BEM modifiers (`--primary`, `--ghost`, `--danger`, `--warning`, `--sm`, `--icon`) |
| `components/badge.css` | Admin | `.badge` + BEM modifiers (`--active`, `--inactive`, `--confidential`, `--danger`) |
| `components/alert.css` | Admin | Inline feedback banners (legacy) |
| `components/card.css` | Admin | Generic card containers (legacy) |
| `components/form.css` | Admin | Global input/select/label rules (legacy — causes bleed, see note below) |
| `components/stat-card.css` | Admin | Metric stat grid |
| `components/table.css` | Admin | `.data-table` with `__id`, `__name`, `__email`, `__actions` |
| `components/empty-state.css` | Admin | `.empty-state` with `__icon` (SVG sized), `__title`, `__desc`, `__cta` |
| `components/ov-card.css` | Admin | `.ov-card` with `__section-label`, `__row`, `__label`, `__value` + modifiers |
| `components/notice.css` | Admin | `.notice` with `--success`, `--error` modifiers |
| `components/copy-btn.css` | Admin | `.copy-btn` hover/copied state (used with `btn--ghost btn--icon`) |
| `components/divider.css` | Admin | `.divider` horizontal separator |
| `components/danger-zone.css` | Admin | `.danger-zone` destructive action card |
| `components/typed-delete.css` | Admin | `.typed-delete__*` typed delete confirmation (`typedDeleteCard`) |
| `components/section.css` | Admin | `.section`, `.section__header`, `.section__title` (legacy) |
| `components/toggle.css` | Admin | `.toggle` switch component |
| `components/check-row.css` | Admin | `.check-row` labeled checkbox with global rule resets |
| `components/radio-row.css` | Admin | `.radio-row` labeled radio with global rule resets |
| `components/layout-choice.css` | Admin | `.layout-choice` thumbnail radio cards; ring through `:checked`, no JS |
| `components/chip-grid.css` | Admin | `.chip-grid`, `.scope-chip` multi-select chip grid |
| `components/demo-banner.css` | Both | `.demo-banner` sticky top bar for demo mode; scoped `.badge` + layout offsets for `.shell` and `.portal-shell` |
| `pages/workspace-overview.css` | Admin | Workspace overview page |
| `pages/app-detail.css` | Admin | Application page: `.app-header__handle`, `.app-uri` (redirect URI row), `.secret-card` and `.secret-regen` (masked secret, inline regenerate confirm) |
| `pages/apis.css` | Admin | APIs list and API form: `.api-list__*`, `.api-identifier`, `.scope-rows__*`, `.scope-text`, `.api-used-by__name` |
| `pages/user-detail.css` | Admin | `.user-header`, `.lock-icon`, `.edit-row`, `.edit-actions` |
| `pages/directory-detail.css` | Admin | Role and group detail: `.detail-columns`, `.detail-card__*`, `.detail-list__row`, `.reason-tags`, `.token-claim`; Provisioning: `.setup-steps` |
| `pages/branding.css` | Admin | Branding settings (preset-group, color-grid) |
| `pages/settings.css` | Admin | `.toggle-row`, `.provider-header`, `.copy-field`, `.key-table`, `.setup-row` |
| `admin/login.css` | Admin | Admin login page layout |
| `admin/form-card.css` | Admin | Settings and edit form cards (legacy) |
| `admin/welcome.css` | Admin | Admin welcome page |
| `auth/shell.css` | Auth | Body centered layout |
| `auth/brand.css` | Auth | Tenant brand header |
| `auth/card.css` | Auth | Auth card with shadow |
| `auth/form.css` | Auth | Auth form inputs (larger sizing) |
| `auth/button.css` | Auth | Full-width primary button |
| `auth/alert.css` | Auth | Auth feedback banners (hardcoded functional colors) |
| `auth/methods.css` | Auth | Sign-in alternatives: the "or" divider and the method buttons |
| `auth/code-field.css` | Auth | Six-cell one-time code input (enhanced by `auth.js`) |
| `auth/misc.css` | Auth | Footer links and dividers |

> **Known issue — `components/form.css` global bleed:** This file has global `label { text-transform: uppercase }` and `input { width: 100%; padding: 0.6rem }` rules that infect BEM components using `<label>` and `<input>` elements. BEM components (check-row, radio-row, toggle, scope-chip) include explicit resets to counteract this. A future cleanup should scope these rules to `.field label` or similar.

---

## Component Reference

### `ov-card` — primary card component

The ov-card is the standard container for detail pages, settings forms, and any key-value layout. Cards stack with 20px gap via `.ov-card + .ov-card { margin-top: 20px }`.

```css
.ov-card                          /* card container */
.ov-card__section-label           /* flex header row: title left, actions right */
.ov-card__section-label--danger   /* red-tinted variant for danger zones */
.ov-card__intro                   /* one muted sentence under the section label: what the card is for */
.ov-card__row                     /* grid row: 152px label + 1fr value */
.ov-card__row--stacked            /* vertical: label above value */
.ov-card__label                   /* row label */
.ov-card__value                   /* row value (flex, centered) */
.ov-card__value--mono             /* monospace accent (IDs, keys) */
.ov-card__value--muted            /* secondary text */
.ov-card__value--empty            /* placeholder for unset fields */
.ov-card__actions                 /* footer action bar */
```

Kotlin usage — read-only card:

```kotlin
div("ov-card") {
    div("ov-card__section-label") { +"Profile" }
    div("ov-card__row") {
        span("ov-card__label") { +"Client ID" }
        span("ov-card__value") {
            span("ov-card__value--mono") { +app.clientId }
            copyBtn(app.clientId)
        }
    }
}
```

Kotlin usage — section label with actions:

```kotlin
div("ov-card") {
    div("ov-card__section-label") {
        span { +"Active Sessions" }
        div { /* action buttons go here */ }
    }
    /* table or content */
}
```

### `edit-row` — form row for editable fields

Used inside ov-cards for settings and edit forms. Grid layout matching ov-card__row proportions.

```css
.edit-row                /* grid: 160px label + 1fr field */
.edit-row__label         /* left label column */
.edit-row__field         /* input with border and focus state */
.edit-row__field--mono   /* monospace variant */
.edit-row__field--select /* styled select with chevron background */
.edit-row__hint          /* helper text below field */
.edit-actions            /* save/cancel action bar with top border */
```

### `data-table` — list page table

```css
.data-table              /* full-width bordered table */
.data-table__name        /* the row's identity; on an <a> in column one, the row link */
.data-table__email       /* secondary text cell */
.data-table__meta        /* monospace muted technical value (slug, client_id, UUID) */
.data-table__actions     /* right-aligned action buttons: a div inside the cell (or the cell itself, kept a table cell) */
```

**Row identity rule.** The thing a human uses to tell one row from another leads
column one and carries the link, as `__name`. Technical identifiers sit beside it
as inert `__meta`. `AdminTableIdentityTest` guards this; `.data-table__id`, which
styled the reverse, was retired in v1.25.2.

**The row is the link.** An `a.data-table__name` in the first cell stretches over the
whole row (`::after`), so a click anywhere opens the item and keyboard users get one
tab stop per row. There are no "View" buttons. `.data-table__meta` and
`.data-table__email` sit above the stretched link so their text can still be selected
and copied. The only buttons in a row are destructive ones, styled
`btn btn--danger-text` (red text) and lifted above the link so pressing them never
follows it. `rowChevronCell()` adds the trailing chevron for linked rows.

`scrollingDataTable { … }` puts a table straight into the page inside `.table-scroll`,
which scrolls sideways when the table is wider than the viewport instead of widening
the page.

### `key-table` — compact sub-table for detail pages

Used for child resources inside a detail page (composite roles, assigned users, webhook history).

```css
.key-table               /* bordered table with hover rows */
.key-table__name         /* bold primary cell */
.key-table__meta         /* monospace secondary cell */
```

### `empty-state` — empty list placeholder

```css
.empty-state             /* centered card with dashed border */
.empty-state__icon       /* 32×32 icon box — color: var(--color-muted) */
.empty-state__icon svg   /* 16×16 constrained SVG icon */
.empty-state__title      /* short heading */
.empty-state__desc       /* body text, max 260px */
.empty-state__cta        /* optional accent action button */
```

`emptyState()` is only for a whole page's first run, before anything exists. An empty
list, table or card uses `emptyLine(text) { … }`: one muted `.empty-line` paragraph with
an optional inline `a.empty-line__action`. It never repeats the header's primary button.
Put the whole sentence, punctuation included, in the string constant.

### `chip-grid` — multi-select chips

Used for scope selection (API keys) and event selection (webhooks).

```css
.chip-grid               /* flex-wrap grid of chips */
.chip-grid__header       /* header row with count and All/None buttons */
.chip-grid__count        /* "3 / 12 selected" live counter */
.scope-chip              /* individual checkbox chip */
```

### `copy-field` — monospace value + copy button

Inline field for one-time-visible secrets and callback URLs.

```css
.copy-field              /* flex container with border */
.copy-field__value       /* mono, user-select:all, ellipsis overflow */
.copy-field__btn         /* border-left separator, SVG icon, hover accent */
```

### `copy-btn` — inline copy button

Small icon button using `btn btn--ghost btn--icon copy-btn`. Uses `data-copy` attribute for CSP-safe clipboard access via `settings.js`.

```css
.copy-btn:hover          /* accent border and color */
.copy-btn[data-copied]   /* green check feedback state */
```

### Page width — `PageKind` and `pageBody`

Every admin page renders its content column through `pageBody(kind) { … }`:

| `PageKind` | Class | Max width | Use |
|---|---|---|---|
| `WIDE` | `.content-inner--wide` | `--page-width-wide` (1200px) | Lists, detail and status pages |
| `FORM` | `.content-inner--form` | `--page-width-form` (720px) | Settings, create and edit forms |

Never set a width on a page with a literal; pick the kind.

### Page header — `adminPage` / `pageHeader`

`adminPage(ancestors…, title = …, actions = { … })` renders the breadcrumb and header
from one source of truth (the trailing crumb defaults to the title). `pageHeader(…)` is
the same header without a breadcrumb, for top-level pages. Actions sit on the right.

Pass `sticky = true` on any page with a Save or Create action. `.page-header--sticky`
pins the header to the top of the content scroller (its negative `top` and
`margin-top` equal `--content-pad-top`, so it sits flush with the scroller's edge) and
becomes static below 900px. From 900px up, a scroller holding a sticky header gets
`scroll-padding-top: var(--sticky-header-clearance)`, so a focused field, a
`reportValidity()` jump or an anchor target lands below the band, not
under it (WCAG 2.4.11). Raise the token if a header grows taller.

### Save bar and unsaved changes — `saveBarActions` + `dirty-form.js`

Settings pages put `saveBarActions(formId, saved)` in their sticky header's `actions`.
The form carries `id` and `data-dirty-form`; the header's buttons join it with `form=`.

A second form on the page that saves on its own (the session limit card on Sessions,
`session-limit-form`) is tracked the same way: it carries its own `id` and `data-dirty-form`
and calls `saveBarActions` in its card's `.ov-card__actions`, so its status, Discard and
Save sit in the card and the header keeps speaking for the main form only.

- **Status** (`.save-bar__status`, `aria-live="polite"`): "No unsaved changes" (muted),
  "N unsaved change(s)" (amber), "Fix the highlighted fields" when the form is invalid,
  "Saved" (green) straight after a save. The server renders it empty unless it is
  "Saved"; `dirty-form.js` fills in "No unsaved changes" when it starts.
- **Discard** is hidden until the form has edits. It restores the snapshot taken at
  load, fires `input` and `change` on each restored control, then `kotauth:discard` on
  the form so dependent UI (branding preview, conditional sections) can follow.
- **Save** is `aria-disabled` while the form is invalid; pressing it runs
  `reportValidity()` instead of submitting. `settings.js` turns it into "Saving…" on
  submit, including Save buttons joined by `form=`.
- **Sidebar dot**: the current page's sidebar item shows `sidebar__dot--unsaved` (amber,
  `aria-label="Unsaved changes"`) while any tracked form on the page has edits.
- The snapshot is compared, never `defaultValue`, so colour inputs and pre-filled selects
  read clean on load. On `pageshow` from the back/forward cache everything resets.

Without JS, the form still submits, Discard and the dot stay hidden, and the status
says nothing rather than claim "No unsaved changes" after edits. `image-slot.js` reads
`window.KotauthFormState` from this script; without it, uploads simply don't wait for
unsaved edits.

### Scope rows — `scope-rows.js`

The API form edits scopes as rows (scope, consent text, **Remove**) over one textarea that posts
one scope per line, consent text after the first space. Without JS the textarea is the editor.
With JS every row edit rewrites the textarea, and a textarea change (typing in **Edit as text**
mode, Discard) rebuilds the rows. Row inputs carry no `name`, so `dirty-form.js` counts only the
textarea. A row is invalid, and holds Save, when a new scope is not an RFC 6749 scope token of at
most `data-scope-max-length` characters, repeats an earlier row, or is empty with a description;
scopes in `data-declared` are exempt, and the ones the server refused (`data-flagged`) stay marked
until the first edit. The markup comes from `ApiFormViews.kt`; styles are in `pages/apis.css`.

### Image slot — `imageSlot`

`imageSlot` shows an image field with its preview, upload, remove and **Use URL instead**. Its
`currentUrl` is the stored image; `renderedUrl` (default `currentUrl`) is what the URL field
shows, and differs only when a refused save re-renders the form with a typed URL, so the typed
value is kept instead of being replaced by the stored one.

### Switch — `switchControl` / `switchRow`

A switch turns one feature on or off. It is a real checkbox with `role="switch"` inside
`label.toggle` (`.toggle__track`, `.toggle__thumb`), so the form posts the same field
without JS. `switchRow(name, checked, label, description)` lays out title and
description on the left and the switch on the right (`.toggle-row`). Both take `inputAttrs`,
extra attributes on the checkbox for a page's script: `data-autosubmit` makes `settings.js` submit
the switch's own form on change (a provider's switch on Sign-in methods, with a `<noscript>`
button as its no-JS fallback), and `data-method-switch` feeds `sign-in-methods.js`, which holds
Save while every method and provider is off.

`data-show-when` (`show-when.js`) shows a part of a form only while a control in the same form is
on: `data-show-when="name"` follows a checkbox, `data-show-when="name=VALUE"` a radio. A hidden
part is hidden with the `hidden` attribute and its inputs stay enabled, never disabled or removed:
a switch posts nothing when off, so a disabled one would be saved as off. Render the part visible
from the server whenever the stored value is on, so the page works without JS. `descAttrs` on
`switchRow` carries `data-hint-for`, `data-hint-on` and `data-hint-off` for a hint that follows its
switch.

`mfa-impact.js` keeps the line under the MFA policy radios current: `data-mfa-impact="name"` carries
the saved policy (`data-stored`), every policy least strict first (`data-policies`), how many users
each would send to set up a second factor (`data-counts`) and the one/many sentences
(`data-one`, `data-many` with `{count}`). It shows only while the chosen policy is stricter than the
saved one and affects someone, and re-runs on `kotauth:discard`. The server renders the line first.

`live-text.js` keeps text derived from a form current. The server renders every one of these first,
so a page without JS reads right: `data-pw-summary` joins the password fragments (carried as data
attributes from the same keys as `passwordHintText`), `data-zero-note` shows a note while a number
field reads 0, `data-duration-for` writes "= 2 hours" for a seconds field, and `data-min-message`
and `data-gt-field` set a field's custom validity so the save bar holds while a lifetime is wrong.

An element with the `hidden` attribute stays hidden in the console, the hosted pages and the
portal: `base/reset.css` ends with `[hidden] { display: none !important; }`, so a component class
that sets `display` can no longer show it. Use `hidden`, never a
component's own modifier, for anything a script or the server turns off.

A card whose header holds a `dropdownMenu` takes `.ov-card--menu` so the list is not clipped; the
header is `div.ov-card__section-label` with an `h2.ov-card__title` and the menu or an
`.ov-card__count`.

Use a radio list to pick one of several options, and plain checkboxes for a list of
requirements (password rules, roles).

### Danger zone — `dangerZone` / `dangerZoneCard`

`dangerZone { dangerZoneCard(…) }` renders a red-bordered `.danger-zone` with a plain
heading; each `.danger-zone__card` has its title and hint on the left and a red outline
action on the right. Destructive actions are never in the primary position.
`enableToggleButtonClass(currentlyEnabled)` gives Disable the red outline and Enable a
ghost button. Confirmations use the in-page confirm dialog (see
`FRONTEND_COMPONENTS.md`); workspace delete keeps its typed confirmation.

**Delete workspace** is a `<details class="workspace-delete">` inside the zone. Its summary is the
danger item ("Delete workspace…") and its body is the same `typedDeleteCard` that Delete
application and Delete API use (`typed-delete.css`), so the typed confirmation reads the same on
all three. It works without JS; a refused delete re-renders the page with the section open and
what was typed kept.

### Confirm bar — `details.confirm-bar`

A destructive page-wide action that needs a confirmation but no dialog ("Revoke all…" on
Sessions) is a `<details class="confirm-bar">` placed right after the page header
(`confirm-bar.css`). Its summary is the action, `.btn.btn--danger`, lifted into the header's
right edge; opening it shows a red bar under the header with the question, a Cancel link back
to the page and a danger submit that POSTs the action. It works without JS, and the header
keeps room for the button through `.page-header:has(+ .confirm-bar)`.

### Dates — `timestamp`

Every point in time goes through `timestamp(instant)` (or `timestampOr(instant, "—")` when
it may be missing):

```html
<time datetime="2026-12-03T21:48:05Z" title="2026-12-03T21:48:05Z" data-local-time="">Dec 3, 2026 21:48 UTC</time>
```

`local-time.js` rewrites the text into the viewer's time zone as `Dec 3, 2026 21:48`
(24-hour) and sets `title` to the full local timestamp with seconds and the zone name. It
runs on load and after every htmx swap. `timestamp(instant, dateOnly = true)` renders
`Dec 3, 2026` for date-only values (`data-local-time="date"`). Without JS the UTC text
stays.

### Menu — `dropdownMenu`

A short list of actions behind one button ("More ▾", "Reset password ▾"):

```kotlin
dropdownMenu("More", align = MenuAlign.END) {
    link("/admin/…/sessions", "View sessions")
    divider()
    post("/admin/…/reset", "Send reset link", hint = "Emails a one-time link")
    post("/admin/…/delete", "Delete user", confirm = "Delete user alice?", danger = true)
    post("/admin/…/verify", "Send verification", disabledReason = "Email delivery is off.")
}
```

It renders `details.menu > summary.btn.btn--ghost` (the label, then an `aria-hidden` ▾)
and `div.menu__list` with the items in order (`menu.css`); `divider()` is an `hr`. It is a
disclosure, not an ARIA `menu`: there is no arrow-key navigation, so it carries no
`menu`/`menuitem` roles and Tab moves through the items. `link` is a plain link; `post` is a
one-button form; `confirm` goes through the in-page confirm dialog; `danger` is red text;
`disabledReason` renders an `aria-disabled` button with the reason in place of the hint
and no form. `MenuAlign.END` anchors the list to the button's right edge, `START` to its left.

Without JS the summary opens and closes the menu. `menu.js` adds: Esc inside an open
menu closes it and returns focus to the summary; a click outside closes it (clicks in a
`<dialog>`, such as the confirm dialog, do not count); opening one menu closes the others,
the workspace switcher included.

### List toolbar — search and a segmented filter

A list page puts its search box and its filter on one row, `div.list-toolbar`, with the
summary and a Clear filters link under the table in `div.list-footer` (`table.css`). The
filter is a `nav.segmented` of plain links, one per view of the list, the current one marked
`aria-current="true"` (`segmented.css`); it works without JS. On the user list the search
box swaps `#user-list-content` through htmx and refreshes the filter links out of band, so a
link keeps the search term typed since the page loaded. Sessions uses the same search box, swapping
`#session-list-content`; its search runs on the server over every active session.

### Console layout rules

| Area | Rule |
|---|---|
| Widths | Lists, detail and status pages max 1200px (`PageKind.WIDE`); forms max 720px (`PageKind.FORM`). Tokens only. |
| Page header | Breadcrumb, title, actions on the right. Sticky on any page with a Save or Create action. |
| Saving | Sticky header shows the unsaved-changes status, Discard only when dirty, and "Save changes". Save is held while the form is invalid, with the reason in the status. |
| Sidebar dot | Means "unsaved changes on this page" (amber). It does not mark the active item. |
| Rows | A table row is one link to the item. No "View" buttons. Inline row buttons only for destructive actions, as red text. |
| Empty states | One muted line with an inline action (`emptyLine`). Never a second copy of the header's primary button. `emptyState` only for a whole page's first run. |
| Booleans | Switch to turn a feature on or off; radio list to pick one; checkboxes for a list of requirements. |
| Danger | Red text or red outline, never the primary position. Confirm with the in-page dialog, or a confirm bar for a page-wide action. |
| Text | Sentence case for every button, heading, section label, form label, page title, breadcrumb and sidebar item. Proper nouns and acronyms keep their case (SMTP, API, SCIM, OAuth, OIDC, MFA, JWT, Google, GitHub). |
| Dates | One format, `Dec 3, 2026 21:48`, in the viewer's time zone, exact timestamp on hover (`timestamp`). Without JS: the same format in UTC, suffixed " UTC". |

### Other BEM components

| Component | File | Purpose |
|---|---|---|
| `.toggle` | `toggle.css` | On/off switch (label + track + thumb); render with `switchControl` / `switchRow` |
| `.check-row` | `check-row.css` | Labeled checkbox with description |
| `.radio-row` | `radio-row.css` | Labeled radio button with description |
| `.layout-choice` | `layout-choice.css` | Thumbnail radio card with an inline SVG sketch and "Best when" copy |
| `.notice` | `notice.css` | Alert banner (`--success`, `--error`) |
| `.segmented` | `segmented.css` | Row of links showing one list several ways (All / Active / Disabled) |
| `.setup-steps` | `directory-detail.css` | Numbered setup steps in a card (`__step` with `id="step-N"`, `__num`, `__title`, `__hint`, `__form`), a status line under them (`__status`) |
| `.badge` | `badge.css` | Status pills (`--active`, `--inactive`, `--confidential`, `--danger`) |
| `.page-header` | `content.css` | Page title with breadcrumb and action buttons; `__count` is a list's count beside its title |
| `.confirm-bar` | `confirm-bar.css` | Inline, no-JS confirmation under the page header (`__toggle`, `__panel`, `__message`, `__actions`) |
| `.breadcrumb` | `content.css` | Navigation breadcrumb trail |

---

## Writing New Components

### Step 1 — Name the block

```
Good:  session-card, permission-row, token-display, webhook-endpoint
Bad:   green-box, right-panel, big-card, colored-thing
```

### Step 2 — Create the file

Admin component → `frontend/css/components/my-component.css`
Auth component  → `frontend/css/auth/my-component.css`

### Step 3 — Write flat BEM rules, use tokens only

```css
/* frontend/css/components/session-card.css */

.session-card {
  background: var(--color-card);
  border: var(--border-md);
  border-radius: var(--radius-xl);
  padding: var(--space-4);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
}

.session-card__app   { font-size: 13px; font-weight: 500; color: var(--color-text); }
.session-card__meta  { font-size: 11px; color: var(--color-muted); margin-top: 2px; }
.session-card__ip    { font-family: var(--font-mono); font-size: 11px; color: var(--color-subtle); }
.session-card--revoked { opacity: 0.5; }
```

### Step 4 — Register in the entry point

```css
/* In frontend/css/index-admin.css, components section: */
@import "./components/session-card.css";
```

### Step 5 — Run the build

```bash
./gradlew compileCssAdmin
```

---

## Kotlin Integration

Kotlin view files contain class name strings and structural HTML only. Zero visual knowledge — no colors, no pixel values, no style attributes.

```kotlin
// Correct — BEM badge with modifier
span("badge badge--active") {
    span("badge__dot") {}
    +"Active"
}

// Wrong — hardcoded color in Kotlin
div { style = "color: #4ade80; padding: 8px;" }
```

### View Architecture

Views follow a pure function pattern: `data in → HTML out`. Each page has a top-level function (e.g. `userDetailPageImpl`) that returns an `HTML.() -> Unit` lambda. Shared components live in `AdminComponents.kt` as extension functions on `DIV`.

Key helpers in `AdminComponents.kt`:

| Helper | Purpose |
|---|---|
| `ovCard { }` | Wraps content in `.ov-card` |
| `ovRow(label) { }` | Grid row with label + custom value |
| `ovRowMono(label, value, copyable)` | Monospace accent row with optional copy button |
| `ovRowText(label, value)` | Plain text row |
| `ovRowMuted(label, value)` | Secondary/muted row |
| `ovSectionLabel(label)` | Section divider inside an ov-card |
| `breadcrumb(vararg crumbs)` | Breadcrumb trail |
| `primaryLink(href, label, icon)` | Accent link button with SVG icon |
| `emptyState(icon, title, desc)` | Empty list placeholder |
| `copyBtn(text)` | CSP-safe copy-to-clipboard button |
| `postButton(action, label)` | Inline POST form with submit button |
| `dangerZoneCard(title, desc) { }` | Destructive action card |

### SVG Icons

Icons are inline SVGs loaded from `src/main/resources/static/icons/`. Use `inlineSvgIcon(name, ariaLabel)` in any `HTMLTag` context. Icons use `currentColor` for stroke/fill, inheriting from the parent's CSS `color` property.

Available icons: `admin`, `arrow-small`, `arrow-t-r`, `code`, `copy`, `edit`, `external-link`, `globe`, `lock`, `logout`, `open-sm`, `plus`, `pulse`, `rail-*`, `redirect`, `search`, `slug`, `user`, `warning`.

---

## Build Pipeline

Three Gradle tasks handle CSS — all wired to run automatically before `processResources`.

```kotlin
// build.gradle.kts

val lightningCssBin = "frontend/node_modules/.bin/lightningcss"

// Step 1 — install lightningcss-cli from the lockfile (cached after first run)
val installCssDeps = tasks.register<Exec>("installCssDeps") {
    description = "Installs LightningCSS CLI into frontend/node_modules via npm ci"
    group = "build"
    commandLine("npm", "ci", "--prefix", "frontend")
    inputs.files("frontend/package.json", "frontend/package-lock.json")
    outputs.dir("frontend/node_modules")
}

// Step 2a — admin bundle
val compileCssAdmin = tasks.register<Exec>("compileCssAdmin") {
    description = "Compiles the admin bundle (index-admin.css → kotauth-admin.css)"
    group = "build"
    dependsOn(installCssDeps)
    commandLine(lightningCssBin, "--bundle", "--minify", "--targets", ">= 0.5%",
        "frontend/css/index-admin.css", "-o", "src/main/resources/static/kotauth-admin.css")
    inputs.dir("frontend/css")
    outputs.file("src/main/resources/static/kotauth-admin.css")
}

// Step 2b — auth bundle
val compileCssAuth = tasks.register<Exec>("compileCssAuth") {
    description = "Compiles the auth bundle (index-auth.css → kotauth-auth.css)"
    group = "build"
    dependsOn(installCssDeps)
    commandLine(lightningCssBin, "--bundle", "--minify", "--targets", ">= 0.5%",
        "frontend/css/index-auth.css", "-o", "src/main/resources/static/kotauth-auth.css")
    inputs.dir("frontend/css")
    outputs.file("src/main/resources/static/kotauth-auth.css")
}

tasks.named("processResources") {
    dependsOn(compileCssAdmin, compileCssAuth)
}
```

`inputs.dir` / `outputs.file` on each task enables Gradle incremental builds — compilation is skipped when nothing in `frontend/css/` has changed. `installCssDeps` is similarly cached against `package.json` and `package-lock.json`.

---

## Dockerfile Integration

```
Stage 1  frontend-build — node:26-slim + npm ci + lightningcss-cli
Stage 2  kotlin-build   — eclipse-temurin:17-jdk (copies CSS from Stage 1, skips all CSS tasks)
Stage 3  runtime        — eclipse-temurin:25-jre, no Node, no build tools
```

The build compiles the CSS bundles in a Node stage, copies the output into the Kotlin stage,
and runs Gradle with the CSS tasks excluded — so the runtime image carries no Node.js, no npm
and no LightningCSS.

The authoritative version is the [`Dockerfile`](../Dockerfile) at the repository root. It is not
reproduced here: a second copy drifts from the first, and this document previously described a
`gradle:8-jdk17` build stage and an 85 MB runtime that had not been accurate for several releases.


---

## Development Workflow

### Prerequisites

Node.js (≥ 12) and npm must be installed on the developer's machine. The first `./gradlew build` call installs `lightningcss-cli` automatically via `npm ci --prefix frontend`.

### Building CSS locally

```bash
./gradlew compileCssAdmin    # admin bundle only
./gradlew compileCssAuth     # auth bundle only
./gradlew compileCssAdmin compileCssAuth  # both
./gradlew build              # full build (includes CSS)
```

### Watch mode

```bash
# Using entr (brew install entr / apt install entr)
# Make sure deps are installed first: ./gradlew installCssDeps
find frontend/css -name '*.css' | entr sh -c \
  'npm run build --prefix frontend'
```

Or directly via npm scripts defined in `frontend/package.json`:

```bash
cd frontend
npm run build          # compile both bundles once
npm run build:admin    # admin bundle only
npm run build:auth     # auth bundle only
npm run watch          # watch mode via entr (requires entr installed)
```

Drop `--minify` in `frontend/package.json` scripts during development for readable DevTools output. Remember to restore it before committing.

---

## JavaScript — `settings.js`

All client-side interactions use a single CSP-safe script: `src/main/resources/static/js/settings.js`. It runs as an IIFE with `'use strict'` and binds behavior exclusively through `data-*` attributes — zero inline event handlers anywhere in the Kotlin views.

### Data attributes

| Attribute | Element | Behavior |
|---|---|---|
| `data-copy="text"` | `<button>` | Copies `text` to clipboard. Shows a checkmark SVG for 1.5s feedback. Sets `[data-copied]` for CSS styling. |
| `data-confirm="message"` | `<button>` | Opens the in-page confirm `<dialog>` (`confirm-dialog.js`) before the action. Prevents default on cancel. |
| `data-chips-all="gridId"` | `<button>` | Checks all checkboxes in the `#gridId` chip-grid. Updates the count. |
| `data-chips-none="gridId"` | `<button>` | Unchecks all checkboxes in the `#gridId` chip-grid. Updates the count. |
| `data-scope-toggle="targetId"` | `<select>` | Shows `#targetId` when value is `"application"`, hides it otherwise. |

### Chip-grid live count

Any `change` event on `.chip-grid input[type="checkbox"]` automatically recalculates the `.chip-grid__count` text to `"N / M selected"`.

### Adding new interactions

1. Define a `data-*` attribute name.
2. Add a delegated listener in `settings.js` (always on `document`, using `e.target.closest('[data-*]')`).
3. Reference the attribute in Kotlin: `attributes["data-my-thing"] = "value"`.
4. Never use inline `onclick`, `onchange`, or any `on*` attribute — this violates CSP.

---

## htmx Patterns

KotAuth uses htmx for targeted, in-page interactions — not for navigation. The guiding principle: **use htmx for localized state transitions on the same URL, not as a page router.**

### When to use htmx

| Pattern | Example | Why it fits |
|---|---|---|
| **Inline edit/read toggle** | Profile section: read mode → edit mode → save → read mode | Same URL, same context, two states of the same content |
| **Inline form save** | Toggle a setting, save a field — swap just the notice banner ("Saved!") | High-frequency action, user stays in context |
| **Row-level actions** | Revoke a session — remove the row, update the count | Surgical DOM update, no page flash |
| **Live filtering** | User list search — swap just the table body | Filter feels instant, URL stays bookmarkable |
| **Delete with fade** | Remove a table row with `hx-swap="outerHTML swap:0.2s"` | Smooth removal without full reload |

### When NOT to use htmx

| Anti-pattern | Why it doesn't fit |
|---|---|
| **Page-to-page navigation** (e.g. General → Email delivery → Account portal) | You're building a SPA router. Every route needs two render paths (full page + fragment). URL management, active nav state, breadcrumb, and `<title>` all need updating. Complexity cost far exceeds the marginal speed gain on low-frequency settings pages. |
| **Full form submissions that redirect** | Standard POST → redirect → GET is simple, reliable, and works with browser back/forward. Only htmx-ify if the redirect is unnecessary (user stays on the same page). |

### Implementation pattern

Kotlin side — the view function renders both the swappable target and the trigger:

```kotlin
// Trigger button
button(classes = "btn btn--ghost btn--sm") {
    attributes["hx-get"] = "/admin/workspaces/$slug/users/$id/edit-fragment"
    attributes["hx-target"] = "#profile-section"
    attributes["hx-swap"] = "outerHTML"
    +"Edit Profile"
}

// Swappable target (rendered by a shared fragment function)
div {
    id = "profile-section"
    div("ov-card") {
        div("ov-card__section-label") { +"Profile" }
        /* ... read-only content ... */
    }
}
```

Route side — detect htmx requests and return fragments:

```kotlin
get("/edit-fragment") {
    val html = renderFragment { userProfileEditFragment(workspace, user) }
    call.respondText(html, ContentType.Text.Html)
}
```

The `renderFragment()` helper in `AdminComponents.kt` renders a `DIV.() -> Unit` lambda to an HTML string without the full `<!DOCTYPE>` shell.

### Rules

1. **Always use `id` targets.** The swapped element must have a stable `id` that both the full page render and the fragment render produce identically.
2. **Fragment functions are pure.** They take data parameters and return HTML. They don't access `call`, `session`, or any HTTP context.
3. **Full page must still work.** A browser refresh on any URL must render the complete page with shell. htmx fragments are a progressive enhancement, not a replacement.
4. **Use `hx-swap="outerHTML"`** for section replacements. The fragment replaces the entire target element (including its `id`), so the next swap still has a valid target.

---

## Rules and Constraints

### Never do this

```kotlin
// ❌ Inline styles
div { style = "color: #4ade80; padding: 8px;" }

// ❌ Hardcoded color in Kotlin logic
val color = if (active) "#4ade80" else "#f87171"

// ❌ Modifier without base class
span(classes = "badge-active")
```

```css
/* ❌ Hardcoded values in CSS — use tokens */
.my-thing { color: #6b6b75; }
.my-thing { color: var(--color-muted); }  /* correct */

/* ❌ Nested selectors */
.ov-card .ov-card__row { ... }   /* wrong */
.ov-card__row { ... }            /* correct */
```

### File discipline

| Action | Where |
|---|---|
| Add a design token | `base/tokens.css` only |
| Add a tenant-theme variable | `TenantTheme.kt` field + `auth/*.css` via `var()` |
| Add a new admin component | `components/my-component.css` + import in `index-admin.css` |
| Add a new auth component | `auth/my-component.css` + import in `index-auth.css` |
| Page-specific overrides | `admin/` or `auth/` + import in entry point |
| Edit compiled output | **Never** |
| Commit compiled output | **Never** (gitignored — generated at build time) |
