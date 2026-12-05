/**
 * mfa-impact.js — how many users a stricter MFA policy would send to set up a second factor.
 *
 * Expected markup, inside the policy form:
 *   [data-mfa-impact="name"]  — the line; `name` is the policy radio group
 *     [data-stored]           — the saved policy
 *     [data-policies]         — every policy, least strict first, space-separated
 *     [data-counts]           — the users each of those policies would affect, in the same order
 *     [data-one][data-many]   — the sentence for one user, and for {count} users
 *
 * The line shows while the chosen policy is stricter than the saved one and affects someone. The
 * server renders it first; this keeps it current. Re-runs on kotauth:discard.
 */
;(function () {
  'use strict';

  document.querySelectorAll('form').forEach((form) => {
    const line = form.querySelector('[data-mfa-impact]');
    if (!line) return;
    const policies = line.dataset.policies.split(' ');
    const counts = line.dataset.counts.split(' ').map(Number);

    const update = () => {
      const checked = form.querySelector(`input[name="${CSS.escape(line.dataset.mfaImpact)}"]:checked`);
      const chosen = checked ? policies.indexOf(checked.value) : -1;
      const count = chosen < 0 ? 0 : counts[chosen];
      line.hidden = !(chosen > policies.indexOf(line.dataset.stored) && count > 0);
      line.textContent = count === 1 ? line.dataset.one : line.dataset.many.replace('{count}', count);
    };

    form.addEventListener('change', update);
    form.addEventListener('kotauth:discard', update);
    update();
  });
})();
