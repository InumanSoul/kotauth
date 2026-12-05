/**
 * show-when.js — shows a part of a form only while a control in the same form is in a given state.
 *
 * Expected markup:
 *   [data-show-when="name"]        — visible while the checkbox named `name` is on
 *   [data-show-when="name=VALUE"]  — visible while the radio named `name` has VALUE selected
 *   [data-hint-for="name"][data-hint-on][data-hint-off] — its text follows the checkbox `name`
 *
 * A hidden part is hidden with the `hidden` attribute and its inputs stay enabled, so a save still
 * posts them: switches post nothing when off, and a disabled input would be saved as off. The server
 * renders the initial state, so without this script the part keeps whatever it rendered with.
 *
 * Re-evaluates on change and on kotauth:discard (dirty-form.js, after it restores the controls).
 */
;(function () {
  'use strict';

  const isOn = (form, spec) => {
    const eq = spec.indexOf('=');
    const name = eq < 0 ? spec : spec.slice(0, eq);
    const control = form.elements.namedItem(name);
    if (!control) return true;
    if (eq >= 0) return control.value === spec.slice(eq + 1);
    return !!control.checked;
  };

  document.querySelectorAll('form').forEach((form) => {
    const parts = Array.from(form.querySelectorAll('[data-show-when]'));
    const hints = Array.from(form.querySelectorAll('[data-hint-for]'));
    if (!parts.length && !hints.length) return;

    const update = () => {
      parts.forEach((part) => { part.hidden = !isOn(form, part.dataset.showWhen); });
      hints.forEach((hint) => {
        hint.textContent = isOn(form, hint.dataset.hintFor) ? hint.dataset.hintOn : hint.dataset.hintOff;
      });
    };

    form.addEventListener('change', update);
    form.addEventListener('kotauth:discard', update);
    update();
  });
})();
