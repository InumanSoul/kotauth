/**
 * image-slot.js — progressive enhancement for image upload slots (ImageSlotView.kt).
 *
 * Without it the slot still works: choose a file, press "Upload image". With it, a chosen file
 * is uploaded right away, so it can't be left behind when the page's own Save is pressed; a file
 * of the wrong type or over the server's limit is refused here instead, with the server's text.
 *
 * Expected markup:
 *   [data-image-slot]                                       — slot root
 *   input[type=file][accept][data-max-bytes][data-too-large][data-unsupported] — file input
 *   .image-slot__error                                      — inline error, hidden by default
 */
;(function () {
  'use strict';

  document.querySelectorAll('[data-image-slot]').forEach((slot) => {
    const input = slot.querySelector('input[type="file"]');
    const error = slot.querySelector('.image-slot__error');
    if (!input || !input.form || !error) return;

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

      if (accepted.length && !accepted.includes(file.type)) {
        refuse(input.dataset.unsupported);
        return;
      }
      const max = Number(input.dataset.maxBytes);
      if (max && file.size > max) {
        refuse(input.dataset.tooLarge);
        return;
      }

      slot.setAttribute('aria-busy', 'true');
      input.form.querySelectorAll('button[type="submit"]').forEach((b) => { b.disabled = true; });
      input.form.submit();
    });
  });
})();
