/**
 * local-time.js — rewrites server-rendered UTC timestamps into the viewer's time zone.
 *
 * Targets `<time data-local-time datetime="ISO">`. The visible text becomes
 * `Dec 3, 2026 21:48` (or `Dec 3, 2026` when `data-local-time="date"`); the
 * title becomes the full local timestamp with seconds and the zone name.
 * Without JS the server's UTC text stays.
 */
;(function () {
  'use strict';

  const dateParts = { month: 'short', day: 'numeric', year: 'numeric' };
  const shortFmt = new Intl.DateTimeFormat('en-US', {
    ...dateParts, hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
  });
  const dateFmt = new Intl.DateTimeFormat('en-US', dateParts);
  const fullFmt = new Intl.DateTimeFormat('en-US', {
    ...dateParts, hour: '2-digit', minute: '2-digit', second: '2-digit',
    hourCycle: 'h23', timeZoneName: 'short',
  });

  function partsOf(fmt, date) {
    const p = {};
    fmt.formatToParts(date).forEach((part) => { p[part.type] = part.value; });
    return p;
  }

  function dateText(p) {
    return p.month + ' ' + p.day + ', ' + p.year;
  }

  function localize(el) {
    const date = new Date(el.getAttribute('datetime'));
    if (isNaN(date.getTime())) return;

    if (el.getAttribute('data-local-time') === 'date') {
      el.textContent = dateText(partsOf(dateFmt, date));
    } else {
      const p = partsOf(shortFmt, date);
      el.textContent = dateText(p) + ' ' + p.hour + ':' + p.minute;
    }
    const f = partsOf(fullFmt, date);
    el.title = dateText(f) + ' ' + f.hour + ':' + f.minute + ':' + f.second + ' ' + f.timeZoneName;
  }

  function localizeWithin(root) {
    root.querySelectorAll('time[data-local-time]').forEach(localize);
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', () => localizeWithin(document));
  } else {
    localizeWithin(document);
  }

  // An outerHTML swap detaches the event target, so re-scan the whole page; localize is idempotent.
  document.addEventListener('htmx:afterSwap', () => localizeWithin(document));
}());
