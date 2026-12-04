/**
 * image-slot.js — progressive enhancement for image upload slots (ImageSlotView.kt).
 *
 * Without it the slot still works: choose a file, press "Upload image". With it, a chosen file
 * is uploaded right away, so it can't be left behind when the page's own Save is pressed; a file
 * of the wrong type or over the server's limit is refused here instead, with the server's text.
 * When the page's main form has unsaved edits, the upload waits for the admin to press Upload,
 * since uploading reloads the page and would drop them.
 *
 * Expected markup:
 *   [data-image-slot]                                       — slot root
 *   input[type=file][accept][data-max-bytes][data-too-large][data-unsupported][data-unsaved] — file input
 *   input[form]                                             — the URL field, joined to the main form
 *   .image-slot__error                                      — inline message, hidden by default
 */
;(function () {
  'use strict';

  const selectChanged = (select) => {
    const options = Array.from(select.options);
    if (select.multiple) return options.some((o) => o.selected !== o.defaultSelected);
    const initial = Math.max(0, options.findIndex((o) => o.defaultSelected));
    return options.length > 0 && select.selectedIndex !== initial;
  };

  // Compared against the values the page was rendered with, so no snapshot has to be taken on load.
  const hasUnsavedChanges = (form) =>
    Array.from(form.elements).some((el) => {
      if (el.disabled || !el.name) return false;
      if (el.tagName === 'SELECT') return selectChanged(el);
      if (el.type === 'checkbox' || el.type === 'radio') return el.checked !== el.defaultChecked;
      if (el.tagName === 'TEXTAREA') return el.value !== el.defaultValue;
      if (el.tagName !== 'INPUT' || ['file', 'hidden', 'submit', 'button', 'reset'].includes(el.type)) return false;
      return el.value !== el.defaultValue;
    });

  document.querySelectorAll('[data-image-slot]').forEach((slot) => {
    const input = slot.querySelector('input[type="file"]');
    const error = slot.querySelector('.image-slot__error');
    if (!input || !input.form || !error) return;
    const urlField = slot.querySelector('input[form]');
    const mainForm = urlField ? urlField.form : null;

    const accepted = (input.getAttribute('accept') || '').split(',').map((t) => t.trim()).filter(Boolean);

    const refuse = (message) => {
      error.textContent = message || '';
      error.hidden = false;
      input.value = '';
    };

    input.addEventListener('change', () => {
      error.hidden = true;
      error.textContent = '';
      const file = input.files && input.files[0];
      if (!file) return;

      // An empty type means the browser couldn't tell; the server identifies the image by its bytes.
      if (accepted.length && file.type && !accepted.includes(file.type)) {
        refuse(input.dataset.unsupported);
        return;
      }
      const max = Number(input.dataset.maxBytes);
      if (max && file.size > max) {
        refuse(input.dataset.tooLarge);
        return;
      }

      if (mainForm && hasUnsavedChanges(mainForm)) {
        error.textContent = input.dataset.unsaved || '';
        error.hidden = false;
        return;
      }

      slot.setAttribute('aria-busy', 'true');
      input.form.querySelectorAll('button[type="submit"]').forEach((b) => { b.disabled = true; });
      input.form.submit();
    });
  });
})();
