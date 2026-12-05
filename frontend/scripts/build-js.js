#!/usr/bin/env node
/**
 * build-js.js — esbuild driver for all JS bundles.
 *
 * Concatenates source files and minifies via esbuild's stdin API.
 * Files are IIFEs — no module resolution needed.
 */
const esbuild = require('esbuild');
const fs = require('fs');
const path = require('path');

const root = path.resolve(__dirname, '../../');
const out = (file) => path.join(root, 'src/main/resources/static/js', file);
const src = (...parts) => path.join(root, 'frontend/js', ...parts);

const bundles = [
  {
    name: 'kotauth-admin.min.js',
    files: [
      src('vendor/htmx.min.js'),
      src('shared/htmx-config.js'),
      src('shared/confirm-dialog.js'),
      src('shared/password-validation.js'),
      src('shared/backup-slug-validation.js'),
      src('shared/toast.js'),
      src('admin/callback-template.js'),
      src('admin/settings.js'),
      src('admin/update-check.js'),
      src('admin/scope-rows.js'),
      src('admin/sign-in-methods.js'),
      src('admin/show-when.js'),
      src('admin/live-text.js'),
      src('admin/mfa-impact.js'),
      src('admin/dirty-form.js'),
      src('admin/local-time.js'),
      src('admin/image-slot.js'),
      src('admin/menu.js'),
      src('admin/username-suggest.js'),
    ],
  },
  {
    name: 'kotauth-auth.min.js',
    files: [
      src('auth/auth.js'),
      src('shared/password-toggle.js'),
      src('shared/confirm-dialog.js'),
      src('shared/password-validation.js'),
    ],
  },
  {
    name: 'kotauth-portal.min.js',
    files: [
      src('vendor/qrcode.min.js'),
      src('shared/confirm-dialog.js'),
      src('shared/password-toggle.js'),
      src('shared/password-validation.js'),
      src('shared/toast.js'),
      src('portal/mfa.js'),
      src('portal/recovery-codes.js'),
      src('portal/user-menu.js'),
    ],
  },
  {
    name: 'branding.min.js',
    files: [
      src('branding/branding.js'),
    ],
  },
  {
    name: 'kotauth-mfa-setup.min.js',
    files: [
      src('vendor/qrcode.min.js'),
      src('auth/mfa-setup.js'),
    ],
  },
  {
    name: 'kotauth-passkeys.min.js',
    files: [
      src('passkeys.js'),
    ],
  },
];

let failed = false;
for (const bundle of bundles) {
  try {
    // Concatenate all source files
    const contents = bundle.files.map((f) => fs.readFileSync(f, 'utf8')).join('\n');

    const result = esbuild.buildSync({
      stdin: { contents, loader: 'js' },
      minify: true,
      platform: 'browser',
      outfile: out(bundle.name),
      write: true,
    });

    if (result.errors.length > 0) {
      console.error('Errors in', bundle.name, result.errors);
      failed = true;
    } else {
      const size = fs.statSync(out(bundle.name)).size;
      console.log('Built', bundle.name, `(${(size / 1024).toFixed(1)} KB)`);
    }
  } catch (e) {
    console.error('Failed to build', bundle.name, e.message);
    failed = true;
  }
}
if (failed) process.exit(1);
