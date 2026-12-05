/**
 * sign-in-methods.js — the "at least one way to sign in" hold on Authentication → Sign-in methods.
 *
 * Counts the method switches as edited plus the identity providers as the page was rendered (their
 * switches save on their own). While none is on, the first method switch carries a custom validity,
 * so dirty-form.js shows the form's invalid state, and the save bar's status says why. The server
 * refuses the same save; this only explains it before the request.
 *
 * Expected markup (AuthMethodsGridView.kt):
 *   [data-method-guard][data-providers-on][data-message][data-count-template] — the Methods card
 *     input[data-method-switch]  — a method's switch
 *     [data-method-fixed-on]     — a method that cannot be switched here and is on
 *     [data-method-count]        — "N of M on", rewritten from data-count-template
 *
 * Listens on the form, so it runs before dirty-form.js's document listeners.
 */
;(function () {
  'use strict';

  const card = document.querySelector('[data-method-guard]');
  const form = card && card.closest('form');
  if (!form) return;

  const switches = Array.from(card.querySelectorAll('input[data-method-switch]'));
  const fixedOn = card.querySelectorAll('[data-method-fixed-on]').length;
  const providersOn = Number(card.dataset.providersOn) || 0;
  const counter = card.querySelector('[data-method-count]');
  const status = form.id && document.querySelector(`[data-save-status="${CSS.escape(form.id)}"]`);
  const genericInvalid = status ? status.dataset.invalid : '';

  const update = () => {
    const on = switches.filter((s) => s.checked).length + fixedOn;
    const none = on === 0 && providersOn === 0;
    if (counter) {
      counter.textContent = card.dataset.countTemplate
        .replace('{count}', on)
        .replace('{total}', switches.length + fixedOn);
    }
    if (switches.length) switches[0].setCustomValidity(none ? card.dataset.message : '');
    if (status) status.dataset.invalid = none ? card.dataset.message : genericInvalid;
  };

  form.addEventListener('change', update);
  form.addEventListener('kotauth:discard', update);
  update();
})();
