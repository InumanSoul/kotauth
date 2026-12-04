/**
 * menu.js — closes <details class="menu"> dropdowns (dropdownMenu in AdminComponents.kt).
 *
 * The menu opens and closes natively without JS. This adds:
 *   - Escape inside an open menu closes it and returns focus to its summary
 *   - a click outside an open menu closes it (clicks inside a <dialog>, such as
 *     the confirm dialog a menu item opened, are not "outside")
 *   - opening one menu closes the others
 */
;(function () {
  'use strict';

  const OPEN_MENUS = 'details.menu[open], details.ws-dropdown[open]';

  const closeMenu = (menu, focusSummary) => {
    menu.removeAttribute('open');
    if (focusSummary) {
      const summary = menu.querySelector(':scope > summary');
      if (summary) summary.focus();
    }
  };

  document.addEventListener('keydown', (e) => {
    if (e.key !== 'Escape') return;
    const menu = e.target.closest && e.target.closest(OPEN_MENUS);
    if (!menu) return;
    e.preventDefault();
    closeMenu(menu, true);
  });

  document.addEventListener('click', (e) => {
    if (e.target.closest('dialog')) return;
    document.querySelectorAll(OPEN_MENUS).forEach((menu) => {
      if (!menu.contains(e.target)) closeMenu(menu, false);
    });
  });

  // toggle does not bubble, so listen in the capture phase.
  document.addEventListener('toggle', (e) => {
    const opened = e.target;
    if (!opened.matches || !opened.matches(OPEN_MENUS)) return;
    document.querySelectorAll(OPEN_MENUS).forEach((menu) => {
      if (menu !== opened) closeMenu(menu, false);
    });
  }, true);
})();
