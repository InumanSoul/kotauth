/**
 * dirty-form.js — unsaved changes for settings forms (saveBarActions in AdminComponents.kt).
 *
 * Each form[data-dirty-form] is compared against a snapshot taken when this script runs, never
 * against defaultValue: a colour input's value is sanitized and no longer matches its default.
 * The status counts the changed fields (a radio group is one), Discard puts the snapshot back, and
 * the current page's sidebar item shows a dot while any tracked form on the page has anything to
 * lose. A page may track more than one form: each has its own status, Discard and Save, in the
 * sticky header or in its card.
 * The server leaves the status empty unless it is "Saved"; this script fills in the clean text.
 *
 * Expected markup:
 *   form[data-dirty-form][id]                         — the tracked form
 *   [data-save-status=<form id>][data-clean][data-one][data-many][data-invalid] — status text
 *   button[data-discard][form=<form id>]              — hidden until the form has edits
 *   button[type=submit][form=<form id>].btn--primary  — Save; while the form is invalid it is
 *                                                       aria-disabled and a press shows the browser's
 *                                                       validation instead of submitting
 *   [data-unsaved-dot]                                — hidden sidebar dot
 *
 * Discard fires input and change on each restored control, then kotauth:discard on the form,
 * so dependent UI (branding preview and presets, conditional sections) can follow.
 *
 * Also exposes window.KotauthFormState for image-slot.js, which shares the snapshot logic.
 */
;(function () {
  'use strict';

  // A control's current state, or null for one that is skipped.
  const controlState = (el) => {
    if (el.disabled || !el.name) return null;
    if (el.tagName === 'SELECT') return Array.from(el.options).map((o) => o.selected).join(',');
    if (el.type === 'checkbox' || el.type === 'radio') return String(el.checked);
    if (el.tagName === 'TEXTAREA') return el.value;
    if (el.tagName !== 'INPUT' || ['file', 'hidden', 'submit', 'button', 'reset'].includes(el.type)) return null;
    return el.value;
  };

  const snapshot = (form) => new Map(Array.from(form.elements).map((el) => [el, controlState(el)]));

  const changedControls = (form, initial) =>
    Array.from(form.elements).filter((el) => {
      const state = controlState(el);
      return state !== null && (!initial.has(el) || initial.get(el) !== state);
    });

  // A radio group is one field however many of its buttons changed state.
  const changeCount = (form, initial) =>
    new Set(changedControls(form, initial).map((el) => (el.type === 'radio' ? `radio:${el.name}` : el))).size;

  const hasUnsavedChanges = (form, initial) => changedControls(form, initial).length > 0;

  const restoreControl = (el, state) => {
    if (el.tagName === 'SELECT') {
      const flags = state.split(',');
      Array.from(el.options).forEach((o, i) => { o.selected = flags[i] === 'true'; });
    } else if (el.type === 'checkbox' || el.type === 'radio') {
      el.checked = state === 'true';
    } else {
      el.value = state;
    }
  };

  window.KotauthFormState = { snapshot, hasUnsavedChanges };

  const unsavedDot = document.querySelector('[data-unsaved-dot]');
  const tracked = [];

  document.querySelectorAll('form[data-dirty-form][id]').forEach((form) => {
    const id = CSS.escape(form.id);
    const status = document.querySelector(`[data-save-status="${id}"]`);
    if (!status) return;
    tracked.push({
      form,
      status,
      initial: snapshot(form),
      discard: document.querySelector(`[data-discard][form="${id}"]`),
      saves: document.querySelectorAll(`button[type="submit"].btn--primary[form="${id}"]`),
      edited: false,
      dirty: false,
      invalid: false,
    });
  });
  if (!tracked.length) return;

  const render = (entry) => {
    const count = changeCount(entry.form, entry.initial);
    if (count > 0) entry.edited = true;
    entry.dirty = count > 0;

    let state;
    let text;
    if (count === 0) {
      // "Saved" stays from the redirect after a save until the first edit.
      state = entry.edited ? 'clean' : entry.status.dataset.state;
      text = state === 'saved' ? entry.status.textContent : entry.status.dataset.clean;
    } else if (!entry.form.checkValidity()) {
      state = 'invalid';
      text = entry.status.dataset.invalid;
    } else {
      state = 'dirty';
      text = count === 1 ? entry.status.dataset.one : entry.status.dataset.many.replace('{count}', count);
    }

    entry.status.dataset.state = state;
    if (entry.status.textContent !== text) entry.status.textContent = text;
    if (entry.discard) entry.discard.hidden = !entry.dirty;
    if (entry.invalid !== (state === 'invalid')) {
      entry.invalid = state === 'invalid';
      // aria-disabled, not disabled: the button stays focusable and its press can explain itself.
      entry.saves.forEach((b) => {
        if (entry.invalid) b.setAttribute('aria-disabled', 'true');
        else b.removeAttribute('aria-disabled');
      });
    }
    if (unsavedDot) unsavedDot.hidden = !tracked.some((t) => t.dirty);
  };

  const renderAll = () => tracked.forEach(render);
  renderAll();

  // Every entry, not just the event's form: a control outside the form can set a tracked one
  // without an event of its own (branding's hex fields set the colour input). Document listeners
  // run after the target's own, so the value is already set.
  document.addEventListener('input', renderAll);
  document.addEventListener('change', renderAll);
  // Some buttons set values without an event (chip-grid All/None, radius presets): look again after them.
  document.addEventListener('click', () => { setTimeout(renderAll, 0); });
  // Back from the next page restores this one from the cache, edited values and all.
  window.addEventListener('pageshow', (e) => { if (e.persisted) renderAll(); });

  tracked.forEach((entry) => {
    entry.saves.forEach((save) => {
      save.addEventListener('click', (e) => {
        if (save.getAttribute('aria-disabled') !== 'true') return;
        e.preventDefault();
        entry.form.reportValidity();
      });
    });
  });

  tracked.forEach((entry) => {
    if (!entry.discard) return;
    entry.discard.addEventListener('click', () => {
      const changed = changedControls(entry.form, entry.initial).filter((el) => entry.initial.get(el) != null);
      changed.forEach((el) => restoreControl(el, entry.initial.get(el)));
      // Let dependent UI (branding preview, conditional sections) follow the restored values.
      // A radio that was just unchecked gets no event: its checked sibling carries the change.
      changed
        .filter((el) => el.type !== 'radio' || el.checked)
        .forEach((el) => {
          el.dispatchEvent(new Event('input', { bubbles: true }));
          el.dispatchEvent(new Event('change', { bubbles: true }));
        });
      entry.form.dispatchEvent(new CustomEvent('kotauth:discard', { bubbles: true }));
      render(entry);
      // Discard hides itself; keep keyboard focus in the header rather than dropping it on the page.
      if (entry.saves[0]) entry.saves[0].focus();
    });
  });
})();
