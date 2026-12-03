/**
 * password-toggle.js — show/hide for a password input (data-toggle-password="<input id>").
 *
 * New passwords are typed once, so this toggle is how a person checks what they typed. The button
 * carries its own translated labels in data-label-show / data-label-hide.
 */
;(function () {
  'use strict';

  document.addEventListener('click', (e) => {
    const btn = e.target.closest('[data-toggle-password]');
    if (!btn) return;
    e.preventDefault();

    const input = document.getElementById(btn.getAttribute('data-toggle-password'));
    if (!input) return;

    const show = btn.getAttribute('data-visible') !== 'true';
    input.type = show ? 'text' : 'password';
    btn.setAttribute('data-visible', String(show));
    btn.setAttribute('aria-pressed', String(show));
    const label = btn.getAttribute(show ? 'data-label-hide' : 'data-label-show');
    if (label) btn.setAttribute('aria-label', label);
  });
})();
