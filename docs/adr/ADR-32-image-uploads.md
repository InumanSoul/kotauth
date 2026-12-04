# ADR-32 — Uploaded branding images are processed on the server and stored in Postgres

**Status:** Accepted.

## Context

The workspace logo, favicon, sign-in background and application icons were URL fields only. An
operator had to host the image somewhere else, and a URL that later broke left the sign-in pages
without a logo. Letting the console take a file raises three questions: what the server accepts,
where the bytes live, and how an image is addressed.

## Decision

**The server decides what is stored.** The console takes PNG, JPEG or WebP, identified by magic
bytes, and nothing else: no SVG (script and external references), no GIF, no HEIC. The upload is
limited to 5 MiB, and the header is read before decoding so that an image over 40 megapixels or
10 000 px on a side is refused without allocating it. The image is decoded, scaled down only,
and re-encoded, so no metadata survives and the stored bytes are always an image the server
produced. Sizes: logo fits 512×128 and favicon 64×64 (square transparent canvas), both PNG; app
icon 256×256 PNG on a square transparent canvas; sign-in background at most 2560 px wide, JPEG at
quality 0.85 when every pixel is opaque and PNG when any is not, so a transparent design is never
flattened. A JPEG's EXIF orientation is applied.

**Postgres behind an `AssetStore` port.** Images are rows in `assets` (V85): one per workspace slot and one per application, each holding
the processed bytes and their SHA-256. A replacement or a removal deletes the old row. The domain depends on the port; the
adapter is the only code that knows about the table. Postgres means no new service to run and
images that follow the database through backups, replicas and restores. An object store is
the better home for user avatars, which are many and larger; the port lets an S3 adapter come with
that work.

**Content-addressed, public paths.** An image is served at `/t/{slug}/assets/{sha256}.png` or
`.jpg`, with no authentication (the sign-in pages need it before anyone signs in), `nosniff`,
`Content-Security-Policy: default-src 'none'` and immutable caching. A new image has a new path, so
caches never go stale. An image field accepts an asset path only when it is the image that field's
own slot holds, so a workspace cannot name another workspace's path, and two fields never share one
stored row. The email logo field refuses asset paths altogether; emails fall back to the uploaded
workspace logo when it is empty.

**Relative in storage, absolute at the edges.** The database holds the relative path, so images
survive a change of host or base URL. The path embeds the slug, which cannot be renamed; a
restore under a new slug keeps its images because the import rewrites each path. Emails and the REST API
(`iconUrl`) return an absolute URL, since they leave the host. A client that sends that URL back
unchanged keeps the icon.

**Console only.** There are no upload endpoints in the REST API. **Use URL instead** stays, and is
not deprecated: an operator with a CDN may prefer it. Setting a URL, removing the image, or
deleting the application releases the stored copy.

**Backups carry images.** The export includes each image. The import verifies the hash, processes
the image again, applies the 5 MiB and one-row-per-slot rules, rewrites the path to the new slug,
and clears any image URL whose image is missing. Those are returned as `clearedImageUrls`.
A refused import is rolled back.

## Consequences

- A WebP or PNG with an orientation flag is not rotated; only JPEG EXIF orientation is applied.
- Images grow the database. The caps keep each one small, and there is at most one row per slot.
- Images are public to anyone who knows the hash path. The path is not guessable, but it is not a
  secret, so private images do not belong in these slots.
- Moving images to object storage later changes the adapter, not the paths or the callers.
