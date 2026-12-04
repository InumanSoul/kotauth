/**
 * image-slot.js — progressive enhancement for image upload slots (ImageSlotView.kt).
 *
 * Without it the slot still works: choose a file, press "Upload image". With it, the chosen
 * file is previewed before upload, and a file over the server's limit is refused here instead
 * of after a long upload. Previews use data: URLs, which the admin CSP allows for images.
 *
 * Expected markup:
 *   [data-image-slot]                            — slot root
 *   input[type=file][data-max-bytes][data-too-large] — file input
 *   .image-slot__preview                         — preview box
 *   .image-slot__error                           — inline error, hidden by default
 */
;(function () {
  'use strict';

  const showPreview = (box, dataUrl) => {
    let img = box.querySelector('img');
    if (!img) {
      box.textContent = '';
      img = document.createElement('img');
      img.alt = '';
      box.appendChild(img);
    }
    img.src = dataUrl;
  };

  document.querySelectorAll('[data-image-slot]').forEach((slot) => {
    const input = slot.querySelector('input[type="file"]');
    const box = slot.querySelector('.image-slot__preview');
    const error = slot.querySelector('.image-slot__error');
    if (!input || !box || !error) return;

    input.addEventListener('change', () => {
      error.hidden = true;
      error.textContent = '';
      const file = input.files && input.files[0];
      if (!file) return;

      const max = Number(input.dataset.maxBytes);
      if (max && file.size > max) {
        error.textContent = input.dataset.tooLarge || '';
        error.hidden = false;
        input.value = '';
        return;
      }

      const reader = new FileReader();
      reader.addEventListener('load', () => showPreview(box, reader.result));
      reader.readAsDataURL(file);
    });
  });
})();
