/**
 * live-text.js — text on a settings form that follows what is typed into it.
 *
 * Expected markup:
 *   [data-pw-summary][data-length][data-length-including][data-upper][data-number][data-special][data-and][data-pending]
 *     [data-pw-sentence]  — the password sentence; its wording is only joined here, never written here
 *     [data-pw-common]    — shown while the common-password rule is ticked
 *   [data-zero-note="name"]                          — visible while the number field `name` reads 0
 *   [data-duration-for="name"][data-note][data-units] — "= 2 hours" for the seconds in `name`;
 *                                                       data-units is "1 day|{n} days|1 hour|…"
 *   input[data-min-message]                          — a value under its min gets this message
 *   input[data-gt-field][data-gt-message]            — a value not above the field `data-gt-field` gets it
 *   [data-error-for="name"]                          — shows that message under the field
 *
 * An error is also set as the field's custom validity, so dirty-form.js shows the invalid state.
 * The server renders every one of these first; this keeps them current. Re-runs on kotauth:discard.
 */
;(function () {
  'use strict';

  // Mirrors readableDuration in ApplicationDetailViews.kt: the largest unit the count divides into.
  const SIZES = [86400, 3600, 60];

  const humanize = (seconds, units) => {
    let i = SIZES.findIndex((size) => seconds >= size && seconds % size === 0);
    if (i < 0) i = SIZES.length;
    const size = i < SIZES.length ? SIZES[i] : 1;
    const count = seconds / size;
    return count === 1 ? units[i * 2] : units[i * 2 + 1].replace('{n}', count);
  };

  const whole = (control) => {
    const text = control ? control.value.trim() : '';
    return /^-?\d+$/.test(text) ? Number(text) : null;
  };

  const sentence = (form, summary) => {
    const min = form.elements.namedItem('passwordPolicyMinLength');
    const length = whole(min);
    const lo = min.min === '' ? -Infinity : Number(min.min);
    const hi = min.max === '' ? Infinity : Number(min.max);
    if (length === null || length < lo || length > hi) return summary.dataset.pending;
    const on = (name) => form.elements.namedItem(name) && form.elements.namedItem(name).checked;
    const required = [];
    if (on('passwordPolicyRequireUppercase')) required.push(summary.dataset.upper);
    if (on('passwordPolicyRequireNumber')) required.push(summary.dataset.number);
    if (on('passwordPolicyRequireSpecial')) required.push(summary.dataset.special);
    if (!required.length) return summary.dataset.length.replace('{0}', length);
    const listed = required.length === 1
      ? required[0]
      : `${required.slice(0, -1).join(', ')} ${summary.dataset.and} ${required[required.length - 1]}`;
    return summary.dataset.lengthIncluding.replace('{0}', length).replace('{1}', listed);
  };

  document.querySelectorAll('form').forEach((form) => {
    const summary = form.querySelector('[data-pw-summary]');
    const zeroNotes = Array.from(form.querySelectorAll('[data-zero-note]'));
    const durations = Array.from(form.querySelectorAll('[data-duration-for]'));
    const checked = Array.from(form.querySelectorAll('input[data-min-message], input[data-gt-field]'));
    if (!summary && !zeroNotes.length && !durations.length && !checked.length) return;

    const update = () => {
      if (summary) {
        summary.querySelector('[data-pw-sentence]').textContent = sentence(form, summary);
        const common = form.elements.namedItem('passwordPolicyBlacklistEnabled');
        summary.querySelector('[data-pw-common]').hidden = !(common && common.checked);
      }
      zeroNotes.forEach((note) => {
        note.hidden = whole(form.elements.namedItem(note.dataset.zeroNote)) !== 0;
      });
      durations.forEach((note) => {
        const seconds = whole(form.elements.namedItem(note.dataset.durationFor));
        note.textContent = seconds === null || seconds < 0
          ? ''
          : note.dataset.note.replace('{text}', humanize(seconds, note.dataset.units.split('|')));
      });
      checked.forEach((input) => {
        const value = whole(input);
        let message = '';
        if (value !== null && input.dataset.minMessage && value < Number(input.min)) {
          message = input.dataset.minMessage;
        } else if (value !== null && input.dataset.gtField) {
          const other = whole(form.elements.namedItem(input.dataset.gtField));
          if (other !== null && value <= other) message = input.dataset.gtMessage;
        }
        input.setCustomValidity(message);
        const slot = form.querySelector(`[data-error-for="${CSS.escape(input.name)}"]`);
        if (slot) {
          slot.textContent = message;
          slot.hidden = message === '';
        }
      });
    };

    form.addEventListener('input', update);
    form.addEventListener('change', update);
    form.addEventListener('kotauth:discard', update);
    update();
  });
})();
