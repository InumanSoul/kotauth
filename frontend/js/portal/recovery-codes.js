/**
 * The recovery codes card on the portal's MFA page: a new set of codes once the user confirms
 * it's them again with an authenticator code or a passkey. The passkey ceremony and the codes
 * view come from the passkey script (window.Kotauth.passkeys), loaded on this page with it.
 *
 * Event delegation on data-recovery-action attributes keeps it CSP-compliant.
 */
(function () {
  'use strict';

  document.addEventListener('DOMContentLoaded', function () {
    var card = document.getElementById('recovery-codes-card');
    if (!card) return;

    var base = '/t/' + card.getAttribute('data-tenant-slug') + '/account/recovery-codes';
    var summary = card.querySelector('[data-step="summary"]');
    var confirm = card.querySelector('[data-step="confirm"]');
    var codes = card.querySelector('[data-step="codes"]');
    var error = card.querySelector('[data-regen-error]');
    var codeInput = document.getElementById('regen-code');

    function showError(message) {
      error.textContent = message;
      error.hidden = false;
    }

    function failure(status) {
      return status === 429 ? card.getAttribute('data-rate-limited') : card.getAttribute('data-error');
    }

    async function regenerate(body, button) {
      button.disabled = true;
      error.hidden = true;
      try {
        var response = await fetch(base + '/regenerate', {
          method: 'POST',
          credentials: 'include',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(body),
        });
        if (response.ok) {
          var data = await response.json();
          confirm.hidden = true;
          window.Kotauth.passkeys.showRecoveryCodes(codes, data.recovery_codes);
        } else {
          showError(failure(response.status));
        }
      } catch (_error) {
        showError(failure(0));
      }
      button.disabled = false;
    }

    async function regenerateWithPasskey(button) {
      button.disabled = true;
      error.hidden = true;
      var credential;
      try {
        credential = await window.Kotauth.passkeys.assertion(base + '/passkey/start');
      } catch (err) {
        showError(failure(err && err.status));
        button.disabled = false;
        return;
      }
      await regenerate({ credential: credential }, button);
    }

    card.addEventListener('click', function (event) {
      var target = event.target.closest('[data-recovery-action]');
      if (!target) return;
      switch (target.getAttribute('data-recovery-action')) {
        case 'show':
          summary.hidden = true;
          confirm.hidden = false;
          if (codeInput) codeInput.focus();
          break;
        case 'cancel':
          confirm.hidden = true;
          error.hidden = true;
          summary.hidden = false;
          break;
        case 'code': {
          var code = codeInput ? codeInput.value.trim() : '';
          if (codeInput) codeInput.value = '';
          regenerate({ code: code }, target);
          break;
        }
        case 'passkey':
          regenerateWithPasskey(target);
          break;
      }
    });
  });
})();
