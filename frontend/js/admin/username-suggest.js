/**
 * username-suggest.js — fills Create user's username from the email (createUserPageImpl in UserViews.kt).
 *
 * While the admin has not typed a username of their own, the field follows the email's local part,
 * lowercased, with characters outside [a-z0-9._-] dropped. Clearing the field hands it back to the
 * suggestion. The server's username rules still decide what is saved.
 */
;(function () {
  'use strict';

  const suggestFrom = (email) => email.split('@')[0].toLowerCase().replace(/[^a-z0-9._-]/g, '');

  document.addEventListener('input', (e) => {
    const field = e.target;
    if (!(field instanceof HTMLInputElement)) return;
    const form = field.closest('[data-username-suggest]');
    if (!form) return;
    const username = form.querySelector('[data-username-target]');
    if (!username) return;

    if (field === username) {
      username.dataset.edited = username.value === '' ? '' : 'true';
      return;
    }
    if (!field.hasAttribute('data-username-source') || username.dataset.edited === 'true') return;
    username.value = suggestFrom(field.value);
  });
})();
