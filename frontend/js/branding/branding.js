/**
 * Branding page — live preview, color sync, preset application.
 *
 * All bindings use data-* attributes (no inline event handlers) so the
 * page works under a strict Content-Security-Policy without 'unsafe-inline'.
 *
 * Expected data attributes (rendered by brandingPageImpl):
 *   data-preset="dark|light|simple"   — theme preset buttons
 *   data-radius="0px|8px|40px"        — border-radius preset buttons
 *   data-radius-input                 — the freeform radius text input
 *   data-color-key="{key}"            — native <input type="color"> elements
 *   data-hex-key="{key}"              — hex text input elements
 *
 * Expected DOM IDs:
 *   preview-card, preview-body, preview-btn, preview-logo-placeholder,
 *   field-radius, swatch-{key}, native-{key}, hex-{key},
 *   field-themeLogoUrl, field-themeLoginBackgroundUrl (URL fields of the image slots)
 */
(function () {
  'use strict';

  /* ── preview CSS variable map ── */
  const previewVars = {
    'accent':    '--pm-accent',
    'accent-fg': '--pm-accent-fg',
    'surface':   '--pm-card',
    'input-bg':  '--pm-input',
    'border':    '--pm-border',
    'text':      '--pm-text',
    'muted':     '--pm-muted',
    'error':     '--pm-error',
    'success':   '--pm-success'
  };

  const previewEl   = document.getElementById('preview-card');
  const previewBody = document.getElementById('preview-body');

  /* ── core sync functions ── */

  const applyPreviewVar = (key, value) => {
    const v = previewVars[key];
    if (v) previewEl.style.setProperty(v, value);
    if (key === 'page-bg') previewBody.style.background = value;
    if (key === 'accent') document.getElementById('preview-btn').style.background = value;
    if (key === 'accent-fg') document.getElementById('preview-btn').style.color = value;
  };

  const syncColor = (key, value) => {
    document.getElementById(`swatch-${key}`).style.background = value;
    document.getElementById(`hex-${key}`).value = value.toUpperCase();
    applyPreviewVar(key, value);
  };

  const syncHex = (key, value) => {
    const c = value.charAt(0) === '#' ? value : `#${value}`;
    if (/^#[0-9A-Fa-f]{6}$/.test(c)) {
      document.getElementById(`swatch-${key}`).style.background = c;
      document.getElementById(`native-${key}`).value = c;
      applyPreviewVar(key, c);
    }
  };

  const syncRadius = (value) => {
    previewEl.style.setProperty('--pm-radius', value);
    previewEl.querySelectorAll('.auth-mock__field, .auth-mock__btn').forEach((el) => {
      el.style.borderRadius = value;
    });
  };

  // An image URL the preview may load: http(s), or an uploaded image's same-origin path.
  const isImageUrl = (url) => /^https?:\/\//i.test(url) || /^\/t\/[a-z0-9-]+\/assets\//.test(url);

  const syncPreviewLogo = (url) => {
    const ph = document.getElementById('preview-logo-placeholder');
    if (url && isImageUrl(url)) {
      const img = document.createElement('img');
      img.src = url;
      img.style.cssText = 'max-width:100%;max-height:100%;object-fit:contain;';
      img.onerror = () => { ph.textContent = 'LOGO'; };
      ph.innerHTML = '';
      ph.appendChild(img);
    } else {
      ph.textContent = 'LOGO';
    }
  };

  /* ── preset definitions ── */
  const presets = {
    dark: {
      accent: '#1FBCFF', 'accent-hover': '#0AAEE8', 'accent-fg': '#05080a',
      'page-bg': '#0C0C0E', 'surface': '#1E1E24',
      'input-bg': '#2A2A32', border: '#2E2E36',
      text: '#EDEDEF', muted: '#9494A0', error: '#FF8A9B', success: '#81C784', radius: '8px'
    },
    light: {
      accent: '#0A6EBD', 'accent-hover': '#085FA3', 'accent-fg': '#FFFFFF',
      'page-bg': '#F4F5F7', 'surface': '#FFFFFF',
      'input-bg': '#F0F1F3', border: '#E0E1E4',
      text: '#111114', muted: '#6B6B75', error: '#B42318', success: '#067647', radius: '8px'
    },
    simple: {
      accent: '#111114', 'accent-hover': '#333336', 'accent-fg': '#FFFFFF',
      'page-bg': '#FFFFFF', 'surface': '#FAFAFA',
      'input-bg': '#F4F4F6', border: '#DDDDE0',
      text: '#111114', muted: '#6B6B75', error: '#B42318', success: '#067647', radius: '0px'
    }
  };

  /* ── active preset detection ── */

  // Which preset (if any) the saved theme currently matches. Nothing persists the
  // choice, so it is derived from the colour fields rather than assumed — otherwise
  // the page claims "Dark" is active however the workspace is actually themed.
  const markActivePreset = () => {
    const group = document.querySelector('[data-preset]')?.closest('.preset-group');
    if (!group) return;
    const currentValue = (key) => {
      if (key === 'radius') return document.getElementById('field-radius')?.value;
      return document.getElementById(`native-${key}`)?.value;
    };
    const matches = (preset) =>
      Object.entries(preset).every(([key, val]) => {
        const actual = currentValue(key);
        if (actual == null) return false;
        return String(actual).toLowerCase() === String(val).toLowerCase();
      });

    group.querySelectorAll('.preset-btn').forEach((b) => b.classList.remove('preset-btn--active'));
    for (const [name, preset] of Object.entries(presets)) {
      if (!matches(preset)) continue;
      group.querySelector(`[data-preset="${name}"]`)?.classList.add('preset-btn--active');
      return;
    }
  };

  markActivePreset();

  // The radius preset that matches the radius field, if any.
  const markActiveRadius = () => {
    const field = document.getElementById('field-radius');
    const group = document.querySelector('[data-radius]')?.closest('.preset-group');
    if (!field || !group) return;
    group.querySelectorAll('.preset-btn').forEach((b) => {
      b.classList.toggle('preset-btn--active', b.dataset.radius === field.value);
    });
  };

  // The save bar's Discard put the saved values back (dirty-form.js); the presets follow them.
  document.addEventListener('kotauth:discard', () => {
    markActivePreset();
    markActiveRadius();
  });

  /* ── event wiring ── */

  // Theme preset buttons: [data-preset]
  document.querySelectorAll('[data-preset]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const p = presets[btn.dataset.preset];
      if (!p) return;
      const group = btn.closest('.preset-group');
      group.querySelectorAll('.preset-btn').forEach((b) => {
        b.classList.remove('preset-btn--active');
      });
      btn.classList.add('preset-btn--active');
      for (const [key, val] of Object.entries(p)) {
        if (key === 'radius') {
          document.getElementById('field-radius').value = val;
          syncRadius(val);
          continue;
        }
        const native = document.getElementById(`native-${key}`);
        if (native) {
          native.value = val;
          syncColor(key, val);
        }
      }
    });
  });

  // Border-radius preset buttons: [data-radius]
  document.querySelectorAll('[data-radius]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const group = btn.closest('.preset-group');
      group.querySelectorAll('.preset-btn').forEach((b) => {
        b.classList.remove('preset-btn--active');
      });
      btn.classList.add('preset-btn--active');
      const value = btn.dataset.radius;
      document.getElementById('field-radius').value = value;
      syncRadius(value);
    });
  });

  // Freeform radius text input: [data-radius-input]
  const radiusInput = document.querySelector('[data-radius-input]');
  if (radiusInput) {
    radiusInput.addEventListener('input', () => {
      const rg = radiusInput.previousElementSibling;
      rg.querySelectorAll('.preset-btn').forEach((b) => {
        b.classList.remove('preset-btn--active');
      });
      syncRadius(radiusInput.value);
    });
  }

  // Native color picker inputs: [data-color-key]
  document.querySelectorAll('[data-color-key]').forEach((el) => {
    el.addEventListener('input', () => {
      syncColor(el.dataset.colorKey, el.value);
    });
  });

  // Hex text inputs: [data-hex-key]
  document.querySelectorAll('[data-hex-key]').forEach((el) => {
    el.addEventListener('input', () => {
      syncHex(el.dataset.hexKey, el.value);
    });
  });

  // Logo URL field of the logo image slot
  const logoInput = document.getElementById('field-themeLogoUrl');
  if (logoInput) {
    syncPreviewLogo(logoInput.value);
    logoInput.addEventListener('input', () => {
      syncPreviewLogo(logoInput.value);
    });
  }

  /* ── SPLIT layout live preview ── */
  const mockEl        = document.getElementById('preview-mock');
  const panelEl       = document.getElementById('preview-panel-split');
  const panelTagline  = document.getElementById('preview-panel-tagline');
  const layoutSelect  = document.getElementById('themeLoginLayout');
  const taglineInput  = document.getElementById('field-login-tagline');
  const bgInput       = document.getElementById('field-themeLoginBackgroundUrl');

  const workspaceFallback = panelTagline ? panelTagline.textContent : '';

  const syncLayout = (value) => {
    if (!mockEl) return;
    if (value === 'SPLIT') mockEl.classList.add('auth-mock--split');
    else mockEl.classList.remove('auth-mock--split');
  };
  const syncTagline = (value) => {
    if (!panelTagline) return;
    panelTagline.textContent = (value && value.trim()) ? value : workspaceFallback;
  };
  const syncPanelBg = (value) => {
    if (!panelEl) return;
    if (value && isImageUrl(value)) {
      const safe = value.replace(/'/g, '%27');
      panelEl.style.backgroundImage = `url('${safe}')`;
    } else {
      panelEl.style.backgroundImage = '';
    }
  };

  if (layoutSelect) {
    layoutSelect.addEventListener('change', () => syncLayout(layoutSelect.value));
  }
  if (taglineInput) {
    taglineInput.addEventListener('input', () => syncTagline(taglineInput.value));
  }
  if (bgInput) {
    bgInput.addEventListener('input', () => syncPanelBg(bgInput.value));
  }
})();
