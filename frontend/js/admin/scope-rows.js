/**
 * scope-rows.js — the API form's scopes as rows (scope, consent description, Remove).
 *
 * The form posts one field, the scopes textarea, one scope per line with its consent text after
 * the first space. Without JS that textarea is the editor. With JS the rows are a view over it:
 * every row edit rewrites the textarea, and a textarea change (typing in text mode, Discard)
 * rebuilds the rows. The row inputs have no name, so dirty-form.js counts only the textarea.
 *
 * Expected markup (ApiFormViews.kt):
 *   [data-scope-editor][data-flagged][data-declared][data-scope-max-length][data-label-*]
 *     [data-invalid-message][data-description-max]
 *     [data-scope-rows] hidden → [data-scope-row-list], button[data-scope-add]
 *     [data-scope-text] → textarea
 *   in the same card: button[data-scope-mode] hidden, [data-scope-count], [data-scope-empty]
 *
 * A row is marked invalid when a new scope isn't an RFC 6749 scope token of at most
 * [data-scope-max-length] characters (scopes in [data-declared] are exempt), repeats an earlier row,
 * or is empty with a description; the scopes the server refused ([data-flagged]) stay marked until
 * the first edit. Invalid rows carry a custom validity, so Save holds until they are fixed.
 */
(function () {
  'use strict';

  const editor = document.querySelector('[data-scope-editor]');
  if (!editor) return;
  const card = editor.closest('.ov-card') || editor;
  const textarea = editor.querySelector('textarea');
  const rowsBox = editor.querySelector('[data-scope-rows]');
  const list = editor.querySelector('[data-scope-row-list]');
  const textBox = editor.querySelector('[data-scope-text]');
  const addButton = editor.querySelector('[data-scope-add]');
  const modeButton = card.querySelector('[data-scope-mode]');
  const countEl = card.querySelector('[data-scope-count]');
  const emptyEl = card.querySelector('[data-scope-empty]');
  const headEl = editor.querySelector('[data-scope-head]');
  if (!textarea || !rowsBox || !list || !textBox || !addButton || !modeButton) return;

  const labels = editor.dataset;
  const SCOPE_TOKEN = /^[\x21\x23-\x5b\x5d-\x7e]+$/;
  const maxLength = Number(labels.scopeMaxLength) || 255;
  // Already declared on this API: the server keeps these as they are, so only repeats count against them.
  const declared = new Set((labels.declared || '').split('\n').filter(Boolean));
  let flagged = new Set((labels.flagged || '').split('\n').filter(Boolean));
  let mode = 'rows';

  // Same split as the server's parseScopeLines: the first space or tab ends the scope.
  const parse = (text) =>
    text
      .split('\n')
      .map((line) => line.trim())
      .filter(Boolean)
      .map((line) => {
        const cut = line.search(/[ \t]/);
        return cut < 0 ? { name: line, desc: '' } : { name: line.slice(0, cut), desc: line.slice(cut).trim() };
      });

  // A row without a scope has nothing to write: it is left out and marked instead.
  const serialize = (entries) =>
    entries
      .filter((e) => e.name)
      .map((e) => (e.desc ? `${e.name} ${e.desc}` : e.name))
      .join('\n');

  const rowEntries = () =>
    Array.from(list.querySelectorAll('[data-scope-row]')).map((row) => ({
      name: row.querySelector('[data-scope-name]').value.trim(),
      desc: row.querySelector('[data-scope-desc]').value.trim(),
    }));

  const problems = (entries) => {
    const seen = new Set();
    return entries.map((e) => {
      if (!e.name) return Boolean(e.desc);
      const malformed = !declared.has(e.name) && (!SCOPE_TOKEN.test(e.name) || e.name.length > maxLength);
      const bad = malformed || seen.has(e.name) || flagged.has(e.name);
      seen.add(e.name);
      return bad;
    });
  };

  const markRows = () => {
    const bad = problems(rowEntries());
    list.querySelectorAll('[data-scope-row]').forEach((row, i) => {
      const input = row.querySelector('[data-scope-name]');
      const message = mode === 'rows' && bad[i] ? labels.invalidMessage : '';
      input.setCustomValidity(message);
      if (message) input.setAttribute('aria-invalid', 'true');
      else input.removeAttribute('aria-invalid');
    });
    const textBad = mode === 'text' && problems(parse(textarea.value)).some(Boolean);
    textarea.setCustomValidity(textBad ? labels.invalidMessage : '');
    if (textBad || (mode === 'text' && flagged.size)) textarea.setAttribute('aria-invalid', 'true');
    else textarea.removeAttribute('aria-invalid');
  };

  const showCount = () => {
    const count = parse(textarea.value).length;
    if (countEl) countEl.textContent = String(count);
    if (emptyEl) emptyEl.hidden = count > 0;
  };

  const makeRow = (entry) => {
    const row = document.createElement('div');
    row.className = 'scope-rows__row';
    row.setAttribute('data-scope-row', '');

    const name = document.createElement('input');
    name.type = 'text';
    name.className = 'edit-row__field edit-row__field--mono scope-rows__field';
    name.value = entry.name;
    name.setAttribute('data-scope-name', '');
    name.setAttribute('aria-label', labels.labelName);
    name.setAttribute('autocomplete', 'off');
    name.setAttribute('spellcheck', 'false');

    const desc = document.createElement('input');
    desc.type = 'text';
    desc.className = 'edit-row__field';
    desc.value = entry.desc;
    desc.placeholder = labels.placeholderDescription;
    desc.maxLength = Number(labels.descriptionMax) || 200;
    desc.setAttribute('data-scope-desc', '');
    desc.setAttribute('aria-label', labels.labelDescription);

    const remove = document.createElement('button');
    remove.type = 'button';
    remove.className = 'btn btn--danger-text btn--sm';
    remove.textContent = labels.labelRemove;
    remove.setAttribute('data-scope-remove', '');

    row.append(name, desc, remove);
    return row;
  };

  const buildRows = () => {
    list.replaceChildren(...parse(textarea.value).map(makeRow));
  };

  const refresh = () => {
    if (headEl) headEl.hidden = !list.querySelector('[data-scope-row]');
    showCount();
    markRows();
  };

  const firstEdit = () => {
    flagged = new Set();
  };

  // Rows → text. A listener on the list runs before dirty-form.js's document listener,
  // so the count it shows already includes this edit.
  const writeText = () => {
    firstEdit();
    textarea.value = serialize(rowEntries());
    refresh();
  };

  const setMode = (next) => {
    mode = next;
    if (mode === 'rows') buildRows();
    rowsBox.hidden = mode !== 'rows';
    textBox.hidden = mode !== 'text';
    modeButton.textContent = mode === 'rows' ? modeButton.dataset.labelText : modeButton.dataset.labelRows;
    refresh();
  };

  list.addEventListener('input', writeText);

  list.addEventListener('click', (e) => {
    const remove = e.target.closest('[data-scope-remove]');
    if (!remove) return;
    const row = remove.closest('[data-scope-row]');
    const next = row.nextElementSibling || row.previousElementSibling;
    row.remove();
    writeText();
    const focusTarget = next ? next.querySelector('[data-scope-name]') : addButton;
    focusTarget.focus();
  });

  addButton.addEventListener('click', () => {
    const row = makeRow({ name: '', desc: '' });
    list.append(row);
    row.querySelector('[data-scope-name]').focus();
    refresh();
  });

  // Text → rows: typing in text mode, or dirty-form.js's Discard restoring the textarea.
  textarea.addEventListener('input', () => {
    firstEdit();
    if (mode === 'rows') buildRows();
    refresh();
  });

  modeButton.addEventListener('click', () => {
    setMode(mode === 'rows' ? 'text' : 'rows');
    if (mode === 'text') textarea.focus();
    else (list.querySelector('[data-scope-name]') || addButton).focus();
  });

  modeButton.hidden = false;
  setMode('rows');
})();
