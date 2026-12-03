/**
 * auth.js — CSP-safe interactions for auth pages (login, register, reset-password).
 *
 * Features:
 *   1. Password show/hide toggle (data-toggle-password)
 *   2. Six-cell one-time code (data-code-cells): draws cells over the real input and submits
 *      once when the last digit lands. Without script the plain input still works.
 *
 * All bindings use data-* attributes — zero inline JS.
 * Shared confirm-dialog.js is loaded separately if a <dialog> is present.
 */
;(function () {
  'use strict';

  // ── password show/hide toggle ──────────────────────────────
  document.addEventListener('click', (e) => {
    const btn = e.target.closest('[data-toggle-password]');
    if (!btn) return;
    e.preventDefault();

    const input = document.getElementById(btn.getAttribute('data-toggle-password'));
    if (!input) return;

    const isVisible = btn.getAttribute('data-visible') === 'true';
    if (isVisible) {
      input.type = 'password';
      btn.setAttribute('data-visible', 'false');
      btn.setAttribute('aria-label', 'Show password');
      btn.setAttribute('aria-pressed', 'false');
    } else {
      input.type = 'text';
      btn.setAttribute('data-visible', 'true');
      btn.setAttribute('aria-label', 'Hide password');
      btn.setAttribute('aria-pressed', 'true');
    }
  });

  // ── six-cell one-time code ─────────────────────────────────
  function enhanceCodeField(field) {
    const input = field.querySelector('input');
    const box = field.querySelector('.code-field__box');
    const status = field.querySelector('.code-field__status');
    const form = input && input.form;
    if (!input || !box || !form) return;
    const length = parseInt(field.getAttribute('data-code-cells'), 10) || 6;

    const cells = document.createElement('div');
    cells.className = 'code-field__cells';
    cells.setAttribute('aria-hidden', 'true');
    for (let i = 0; i < length; i++) {
      const cell = document.createElement('span');
      cell.className = 'code-field__cell';
      cells.appendChild(cell);
    }
    box.appendChild(cells);
    field.classList.add('code-field--cells');

    let submitted = false;

    const render = () => {
      const value = input.value;
      Array.prototype.forEach.call(cells.children, (cell, i) => {
        cell.textContent = value[i] || '';
        cell.classList.toggle('code-field__cell--active', i === Math.min(value.length, length - 1));
      });
    };

    const caretToEnd = () => {
      const end = input.value.length;
      input.setSelectionRange(end, end);
    };

    const update = () => {
      const digits = input.value.replace(/\D/g, '').slice(0, length);
      if (digits !== input.value) input.value = digits;
      render();
      if (digits.length < length || submitted) return;
      // Readonly, not disabled: a disabled field is left out of the post.
      submitted = true;
      input.readOnly = true;
      if (status) status.textContent = field.getAttribute('data-code-checking') || '';
      if (typeof form.requestSubmit === 'function') form.requestSubmit();
      else form.submit();
    };

    input.addEventListener('input', update);
    // maxlength would cut "123 456" before the input event sees it, so a paste is read whole.
    input.addEventListener('paste', (e) => {
      const pasted = ((e.clipboardData || window.clipboardData).getData('text') || '').replace(/\D/g, '');
      if (!pasted || input.readOnly) return;
      e.preventDefault();
      input.value = pasted.length >= length ? pasted : input.value + pasted;
      update();
    });
    input.addEventListener('focus', caretToEnd);
    input.addEventListener('click', caretToEnd);
    // Back from the next page restores this one from cache: let the person edit again.
    window.addEventListener('pageshow', (e) => {
      if (!e.persisted) return;
      submitted = false;
      input.readOnly = false;
      if (status) status.textContent = '';
    });

    render();
  }

  document.querySelectorAll('[data-code-cells]').forEach(enhanceCodeField);
})();
