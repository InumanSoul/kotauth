/**
 * Branding page (BrandingViews.kt): tabs, theme controls, readability and the real-page preview.
 *
 * Bound through data-* attributes and ids only, so it runs under the console's CSP; copy comes from
 * data attributes on the page. The save bar's status and Discard belong to dirty-form.js: this script
 * follows Discard through the input/change events it replays and its kotauth:discard event.
 *
 * Expected markup:
 *   form#branding-form                                    — fields join it by form=
 *   [data-branding-tab] / [data-branding-panel]            — tabs and their panels
 *   [data-preset], #preset-note[data-match][data-custom]   — presets
 *   input[data-color-key], input[data-hex-key], [data-swatch-key] — colors
 *   [data-radius], #field-radius[data-radius-input]        — corners, in px
 *   #readability[data-passes][data-too-low] > [data-contrast][data-contrast-fg][data-contrast-bg]
 *   details#all-colors [data-contrast-summary][data-one][data-many][data-more][data-hide]
 *   input[name=themeLoginLayout], [data-split-only], input[name=themeShowSignInApp]
 *   [data-preview-page|state|device], #preview-stage, #preview-frame[data-preview-url]
 *   #preview-error, #preview-tab-title, #preview-favicon
 */
;(function () {
  'use strict';

  const form = document.getElementById('branding-form');
  const frame = document.getElementById('preview-frame');
  if (!form || !frame) return;

  const HEX = /^#[0-9a-f]{6}$/;
  const MAX_RADIUS = 40;
  const MIN_READABLE = 4.5;
  const PREVIEW_DELAY_MS = 300;
  const KEYS = ['accent', 'accentHover', 'accentFg', 'bg', 'surface', 'input', 'border', 'text', 'muted', 'error', 'success'];

  // Kept in step with PRESETS in BrandingViews.kt: the 11 colors in KEYS order, then the radius in px.
  const PRESETS = {
    dark: ['#1fbcff', '#0aaee8', '#05080a', '#0c0c0e', '#1e1e24', '#2a2a32', '#2e2e36', '#ededef', '#9494a0', '#ff8a9b', '#81c784', 8],
    light: ['#0a6ebd', '#085fa3', '#ffffff', '#f4f5f7', '#ffffff', '#f0f1f3', '#d5d7dc', '#111114', '#5f5f6b', '#b3261e', '#1b6e3a', 8],
    simple: ['#111114', '#333336', '#ffffff', '#ffffff', '#fafafa', '#f4f4f6', '#d0d0d5', '#111114', '#5f5f6b', '#b3261e', '#1b6e3a', 0],
  };

  const colorInput = (key) => document.querySelector(`input[data-color-key="${key}"]`);
  const colorOf = (key) => {
    const el = colorInput(key);
    return el ? el.value.toLowerCase() : '';
  };
  const radiusField = document.getElementById('field-radius');

  /* ── color math: WCAG 2.x, the same as contrastVerdict on the server ── */

  const channels = (hex) => {
    const n = parseInt(hex.slice(1), 16);
    return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
  };
  const lum = (hex) => {
    const c = channels(hex).map((v) => {
      const s = v / 255;
      return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    });
    return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
  };
  const ratio = (a, b) => {
    const x = lum(a);
    const y = lum(b);
    return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
  };
  const darken = (hex) => '#' + channels(hex).map((v) => Math.round(v * 0.86).toString(16).padStart(2, '0')).join('');
  const buttonText = (accent) => (ratio(accent, '#05080a') >= ratio(accent, '#ffffff') ? '#05080a' : '#ffffff');

  /* ── colors ── */

  // Shows a valid color in its swatch and hex field; with setInput, also writes the form field.
  const showColor = (key, hex, setInput) => {
    const value = hex.toLowerCase();
    if (!HEX.test(value)) return;
    const input = colorInput(key);
    if (setInput && input) input.value = value;
    const swatch = document.querySelector(`[data-swatch-key="${key}"]`);
    if (swatch) swatch.style.background = value;
    const hexField = document.getElementById(`hex-${key}`);
    if (hexField && document.activeElement !== hexField) hexField.value = value.toUpperCase();
  };

  const setAccent = (hex) => {
    showColor('accent', hex, true);
    showColor('accentHover', darken(hex), true);
    showColor('accentFg', buttonText(hex), true);
  };

  /* ── derived UI: readability, presets, corners, layout ── */

  const readability = document.getElementById('readability');
  const summary = document.querySelector('[data-contrast-summary]');
  const allColors = document.getElementById('all-colors');
  const presetNote = document.getElementById('preset-note');

  // Updates each check and returns how many fail.
  const renderReadability = () => {
    if (!readability) return 0;
    let failing = 0;
    readability.querySelectorAll('[data-contrast]').forEach((row) => {
      const fg = colorOf(row.dataset.contrastFg);
      const bg = colorOf(row.dataset.contrastBg);
      if (!HEX.test(fg) || !HEX.test(bg)) return;
      const r = ratio(fg, bg);
      const passes = r >= MIN_READABLE;
      if (!passes) failing += 1;
      const sample = row.querySelector('[data-contrast-sample]');
      if (sample) {
        sample.style.color = fg;
        sample.style.background = bg;
      }
      const verdict = row.querySelector('[data-contrast-verdict]');
      if (verdict) {
        const template = passes ? readability.dataset.passes : readability.dataset.tooLow;
        verdict.textContent = template.replace('{ratio}', r.toFixed(1));
        verdict.dataset.state = passes ? 'pass' : 'fail';
      }
    });
    return failing;
  };

  const renderSummary = (failing) => {
    if (!summary) return;
    const parts = [];
    if (failing === 1) parts.push(summary.dataset.one);
    else if (failing > 1) parts.push(summary.dataset.many.replace('{count}', failing));
    parts.push(allColors && allColors.open ? summary.dataset.hide : summary.dataset.more);
    summary.textContent = parts.join(' · ');
  };

  const radiusPx = () => {
    const v = radiusField ? radiusField.value.trim() : '';
    return v === '' ? null : Number(v);
  };

  const renderPresets = () => {
    const radius = radiusPx();
    const active = Object.keys(PRESETS).find((name) => {
      const values = PRESETS[name];
      return KEYS.every((key, i) => colorOf(key) === values[i]) && radius === values[KEYS.length];
    });
    document.querySelectorAll('[data-preset]').forEach((b) => {
      b.setAttribute('aria-pressed', String(b.dataset.preset === active));
    });
    if (presetNote) presetNote.textContent = active ? presetNote.dataset.match : presetNote.dataset.custom;
  };

  const renderCorners = () => {
    const radius = radiusPx();
    document.querySelectorAll('[data-radius]').forEach((b) => {
      b.setAttribute('aria-pressed', String(radius !== null && Number(b.dataset.radius) === radius));
    });
  };

  const splitOnly = document.querySelector('[data-split-only]');
  const renderLayout = () => {
    const layout = document.querySelector('input[name="themeLoginLayout"]:checked');
    if (splitOnly) splitOnly.hidden = !layout || layout.value !== 'SPLIT';
  };

  const renderDerived = () => {
    renderSummary(renderReadability());
    renderPresets();
    renderCorners();
    renderLayout();
  };

  /* ── preview ── */

  const stage = document.getElementById('preview-stage');
  const previewError = document.getElementById('preview-error');
  const tabTitle = document.getElementById('preview-tab-title');
  const favicon = document.getElementById('preview-favicon');
  const faviconField = document.querySelector('input[name="themeFaviconUrl"]');
  const previewUrl = frame.dataset.previewUrl;
  const preview = { page: 'signin', state: 'default' };
  let timer = null;
  let inflight = null;

  // An image URL the tab strip may load: http(s), or an uploaded image's same-origin path.
  const isImageUrl = (url) => /^https?:\/\//i.test(url) || /^\/t\/[a-z0-9-]+\/assets\//.test(url);

  const renderFavicon = () => {
    if (!favicon) return;
    const url = faviconField ? faviconField.value.trim() : '';
    const current = favicon.querySelector('img');
    if (!url || !isImageUrl(url)) {
      if (current) current.remove();
      return;
    }
    if (current && current.getAttribute('src') === url) return;
    const img = document.createElement('img');
    img.alt = '';
    img.src = url;
    favicon.replaceChildren(img);
  };

  // The parent can't read into the sandboxed frame, so the title comes from the fetched document.
  const showTitle = (html) => {
    if (tabTitle) tabTitle.textContent = new DOMParser().parseFromString(html, 'text/html').title;
  };

  const requestPreview = () => {
    clearTimeout(timer);
    timer = null;
    if (!previewUrl) return;
    if (inflight) inflight.abort();
    if (previewError) previewError.textContent = '';
    const controller = new AbortController();
    inflight = controller;
    const body = new URLSearchParams(new FormData(form));
    body.set('page', preview.page);
    body.set('state', preview.state);
    fetch(previewUrl, { method: 'POST', body, credentials: 'same-origin', signal: controller.signal })
      .then((res) => res.text().then((text) => ({ res, text })))
      .then(({ res, text }) => {
        if (controller.signal.aborted) return;
        inflight = null;
        if (res.status === 422) {
          if (previewError) previewError.textContent = text;
          return;
        }
        // A redirect means the session ended: keep the frame rather than draw the console's sign-in into it.
        if (!res.ok || res.redirected) return;
        frame.srcdoc = text;
        showTitle(text);
        if (previewError) previewError.textContent = '';
      })
      .catch(() => {
        if (inflight === controller) inflight = null;
      });
  };

  const schedulePreview = () => {
    clearTimeout(timer);
    timer = setTimeout(requestPreview, PREVIEW_DELAY_MS);
  };

  const pressOne = (attr, value) => {
    document.querySelectorAll(`[${attr}]`).forEach((b) => {
      b.setAttribute('aria-pressed', String(b.getAttribute(attr) === value));
    });
  };

  const showPage = (page) => {
    preview.page = page;
    pressOne('data-preview-page', page);
  };

  document.querySelectorAll('[data-preview-page]').forEach((b) => {
    b.addEventListener('click', () => {
      showPage(b.dataset.previewPage);
      requestPreview();
    });
  });
  document.querySelectorAll('[data-preview-state]').forEach((b) => {
    b.addEventListener('click', () => {
      preview.state = b.dataset.previewState;
      pressOne('data-preview-state', preview.state);
      requestPreview();
    });
  });
  // Desktop draws a real desktop-wide viewport, so the page's own breakpoints apply, scaled down to fit.
  const DESKTOP_WIDTH = 1280;
  const fitDesktop = () => {
    if (stage) stage.style.setProperty('--preview-scale', String(Math.min(1, stage.clientWidth / DESKTOP_WIDTH)));
  };
  if (stage) {
    fitDesktop();
    if (window.ResizeObserver) new ResizeObserver(fitDesktop).observe(stage);
  }

  document.querySelectorAll('[data-preview-device]').forEach((b) => {
    b.addEventListener('click', () => {
      pressOne('data-preview-device', b.dataset.previewDevice);
      if (stage) stage.dataset.device = b.dataset.previewDevice;
    });
  });

  /* ── tabs ── */

  const tabs = Array.from(document.querySelectorAll('[data-branding-tab]'));
  const selectTab = (tab, focus) => {
    tabs.forEach((t) => {
      const on = t === tab;
      t.setAttribute('aria-selected', String(on));
      t.tabIndex = on ? 0 : -1;
      const panel = document.querySelector(`[data-branding-panel="${t.dataset.brandingTab}"]`);
      if (panel) panel.hidden = !on;
    });
    if (focus) tab.focus();
  };
  tabs.forEach((tab, i) => {
    tab.addEventListener('click', () => selectTab(tab, false));
    tab.addEventListener('keydown', (e) => {
      const last = tabs.length - 1;
      const next = { ArrowRight: i === last ? 0 : i + 1, ArrowLeft: i === 0 ? last : i - 1, Home: 0, End: last }[e.key];
      if (next === undefined) return;
      e.preventDefault();
      selectTab(tabs[next], true);
    });
  });

  /* ── controls ── */

  document.querySelectorAll('[data-preset]').forEach((b) => {
    b.addEventListener('click', () => {
      const values = PRESETS[b.dataset.preset];
      if (!values) return;
      KEYS.forEach((key, i) => showColor(key, values[i], true));
      if (radiusField) radiusField.value = String(values[KEYS.length]);
      renderDerived();
      schedulePreview();
    });
  });

  document.querySelectorAll('[data-radius]').forEach((b) => {
    b.addEventListener('click', () => {
      if (radiusField) radiusField.value = b.dataset.radius;
      renderDerived();
      schedulePreview();
    });
  });

  if (radiusField) {
    radiusField.addEventListener('input', () => {
      const v = radiusPx();
      if (v === null || !Number.isFinite(v)) return;
      const clamped = Math.max(0, Math.min(MAX_RADIUS, v));
      if (clamped !== v) radiusField.value = String(clamped);
    });
  }

  document.querySelectorAll('input[data-color-key]').forEach((input) => {
    input.addEventListener('input', (e) => {
      const key = input.dataset.colorKey;
      const value = input.value.toLowerCase();
      if (!HEX.test(value)) return;
      // Discard replays events after restoring every field: only a person's edit derives the others.
      if (key === 'accent' && e.isTrusted) setAccent(value);
      else showColor(key, value, false);
    });
  });

  document.querySelectorAll('input[data-hex-key]').forEach((field) => {
    const key = field.dataset.hexKey;
    field.addEventListener('input', () => {
      const raw = field.value.trim().toLowerCase();
      const value = raw.charAt(0) === '#' ? raw : `#${raw}`;
      if (!HEX.test(value)) return;
      if (key === 'accent') setAccent(value);
      else showColor(key, value, true);
    });
    // A partial value left behind shows the field's color again.
    field.addEventListener('blur', () => {
      const value = colorOf(key);
      if (HEX.test(value)) field.value = value.toUpperCase();
    });
  });

  document.querySelectorAll('input[name="themeLoginLayout"], input[name="themeShowSignInApp"]').forEach((el) => {
    el.addEventListener('change', (e) => {
      // As the artboard does: Split and the application name are seen on the sign-in page.
      if (e.isTrusted && (el.name !== 'themeLoginLayout' || el.value === 'SPLIT')) showPage('signin');
    });
  });

  if (allColors) allColors.addEventListener('toggle', () => renderSummary(renderReadability()));

  // Any edit to the form, the events Discard replays included, redraws the derived UI and the preview.
  const onEdit = (e) => {
    const el = e.target;
    if (!el || (el.form !== form && !(el.dataset && el.dataset.hexKey))) return;
    renderDerived();
    renderFavicon();
    schedulePreview();
  };
  document.addEventListener('input', onEdit);
  document.addEventListener('change', onEdit);
  form.addEventListener('kotauth:discard', () => {
    KEYS.forEach((key) => showColor(key, colorOf(key), false));
    renderDerived();
    renderFavicon();
    requestPreview();
  });
})();
