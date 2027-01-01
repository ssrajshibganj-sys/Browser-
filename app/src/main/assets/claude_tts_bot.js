(function () {
  var BOT_VERSION = 2;
  if (window.__FlowraTtsBot && window.__FlowraTtsBot.__version === BOT_VERSION) {
    return;
  }

  // ===========================================================================
  // SHARED DOM, SHADOW-DOM, SINGLE-CLICK & INPUT HELPERS
  // ===========================================================================

  function queryAllDeep(selector, root) {
    var results = [];
    var seen = new Set();
    var start = root || document;

    function visit(node) {
      if (!node || !node.querySelectorAll) return;
      try {
        var matched = node.querySelectorAll(selector);
        for (var i = 0; i < matched.length; i++) {
          var item = matched[i];
          if (!seen.has(item)) {
            seen.add(item);
            results.push(item);
          }
        }
      } catch (e) {}

      try {
        var all = node.querySelectorAll('*');
        for (var j = 0; j < all.length; j++) {
          if (all[j].shadowRoot) {
            visit(all[j].shadowRoot);
          }
        }
      } catch (e) {}
    }

    visit(start);
    return results;
  }

  function isVisible(el) {
    if (!el || el.nodeType !== 1) return false;
    var style;
    try {
      style = window.getComputedStyle(el);
    } catch (e) {
      return false;
    }
    if (
      !style ||
      style.display === 'none' ||
      style.visibility === 'hidden' ||
      style.pointerEvents === 'none' ||
      parseFloat(style.opacity || '1') === 0
    ) {
      return false;
    }
    var rect = el.getBoundingClientRect();
    if (rect.width <= 2 || rect.height <= 2) return false;
    if (rect.bottom < 0 || rect.top > window.innerHeight + 600) return false;
    return true;
  }

  function isInViewport(el) {
    if (!isVisible(el)) return false;
    var rect = el.getBoundingClientRect();
    return (
      rect.bottom > 0 &&
      rect.top < window.innerHeight &&
      rect.right > 0 &&
      rect.left < window.innerWidth
    );
  }

  function normText(el) {
    return ((el && (el.innerText || el.textContent)) || '')
      .replace(/\s+/g, ' ')
      .trim();
  }

  function getPointCoords(el, xRatio, yRatio) {
    var rect = el.getBoundingClientRect();
    var xr = typeof xRatio === 'number' ? xRatio : 0.5;
    var yr = typeof yRatio === 'number' ? yRatio : 0.5;
    var cx = Math.max(2, Math.min(window.innerWidth - 2, rect.left + rect.width * xr));
    var cy = Math.max(2, Math.min(window.innerHeight - 2, rect.top + rect.height * yr));
    return {
      x: Math.round(cx * 10) / 10,
      y: Math.round(cy * 10) / 10,
      vw: window.innerWidth || 1,
      vh: window.innerHeight || 1
    };
  }

  /**
   * Dispatches a SINGLE clean pointer/mouse click sequence without firing
   * duplicate click events (previously dispatchEvent('click') + el.click()
   * caused toggle buttons like Run Settings to open and immediately close!).
   */
  function simulateSingleClick(el, coordTargetEl, xRatio, yRatio) {
    if (!el) return { clicked: false, x: 0, y: 0, vw: window.innerWidth || 1, vh: window.innerHeight || 1 };
    var targetForCoords = coordTargetEl || el;
    try {
      targetForCoords.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'center' });
    } catch (e) {}

    var pt = getPointCoords(targetForCoords, xRatio, yRatio);
    var opts = {
      bubbles: true,
      cancelable: true,
      composed: true,
      view: window,
      clientX: pt.x,
      clientY: pt.y,
      button: 0,
      buttons: 1
    };

    try {
      if (typeof el.focus === 'function') {
        try { el.focus({ preventScroll: true }); } catch (e) {}
      }
      if (typeof PointerEvent !== 'undefined') {
        el.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts)));
      }
      el.dispatchEvent(new MouseEvent('mousedown', opts));
      if (typeof PointerEvent !== 'undefined') {
        el.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts)));
      }
      el.dispatchEvent(new MouseEvent('mouseup', opts));

      // Fire click EXACTLY ONCE
      if (typeof el.click === 'function') {
        el.click();
      } else {
        el.dispatchEvent(new MouseEvent('click', opts));
      }
      return { clicked: true, x: pt.x, y: pt.y, vw: pt.vw, vh: pt.vh };
    } catch (e) {
      try {
        el.dispatchEvent(new MouseEvent('click', opts));
        return { clicked: true, x: pt.x, y: pt.y, vw: pt.vw, vh: pt.vh };
      } catch (err) {
        return { clicked: false, x: pt.x, y: pt.y, vw: pt.vw, vh: pt.vh };
      }
    }
  }

  function findClickableAncestor(el, maxHeightPx) {
    var cur = el;
    var depth = 0;
    var heightLimit = maxHeightPx || (window.innerHeight * 0.65);
    while (cur && depth < 7) {
      if (cur === document.body || cur === document.documentElement) break;
      var rect = cur.getBoundingClientRect ? cur.getBoundingClientRect() : null;
      if (rect && rect.height > heightLimit) break;

      var tag = (cur.tagName || '').toLowerCase();
      var role = (cur.getAttribute && cur.getAttribute('role')) || '';
      var styleCursor = '';
      try {
        styleCursor = window.getComputedStyle(cur).cursor || '';
      } catch (e) {}

      if (
        tag === 'button' ||
        tag === 'a' ||
        role === 'button' ||
        role === 'option' ||
        role === 'menuitem' ||
        role === 'tab' ||
        cur.tabIndex >= 0 ||
        styleCursor === 'pointer' ||
        (cur.getAttribute && (
          cur.getAttribute('mat-ripple') !== null ||
          cur.getAttribute('jsaction') !== null
        ))
      ) {
        return cur;
      }
      cur = cur.parentElement || (cur.getRootNode && cur.getRootNode().host) || null;
      depth++;
    }
    return el;
  }

  function parseRgb(colorStr) {
    if (!colorStr) return null;
    var m = colorStr.match(/rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)/i);
    if (!m) return null;
    return { r: parseInt(m[1], 10), g: parseInt(m[2], 10), b: parseInt(m[3], 10) };
  }

  function hasBlueAccentColor(colorStr) {
    var rgb = parseRgb(colorStr);
    if (!rgb) return false;
    return rgb.b >= 135 && rgb.b - rgb.r >= 25;
  }

  function setNativeInputValue(inputEl, text) {
    if (!inputEl) return false;
    try {
      inputEl.focus();
    } catch (e) {}

    var tag = (inputEl.tagName || '').toLowerCase();
    if (tag === 'textarea' || tag === 'input') {
      try {
        inputEl.select && inputEl.select();
      } catch (e) {}

      var proto = tag === 'textarea' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
      var desc = Object.getOwnPropertyDescriptor(proto, 'value');
      if (desc && desc.set) {
        desc.set.call(inputEl, text);
      } else {
        inputEl.value = text;
      }

      try {
        inputEl.dispatchEvent(new InputEvent('beforeinput', { bubbles: true, composed: true, inputType: 'insertFromPaste', data: text }));
      } catch (e) {}
      try {
        inputEl.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertFromPaste', data: text }));
      } catch (e) {
        inputEl.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
      }
      inputEl.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
      inputEl.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, composed: true, key: ' ' }));
      return true;
    }

    if (
      inputEl.isContentEditable ||
      inputEl.getAttribute('contenteditable') === 'true' ||
      inputEl.getAttribute('contenteditable') === '' ||
      inputEl.getAttribute('role') === 'textbox'
    ) {
      try {
        var selection = window.getSelection();
        var range = document.createRange();
        range.selectNodeContents(inputEl);
        selection.removeAllRanges();
        selection.addRange(range);

        // 1. Try native execCommand('insertText') which fires real beforeinput/input for Angular/ProseMirror/CodeMirror
        var inserted = false;
        try {
          document.execCommand('selectAll', false, null);
          inserted = document.execCommand('insertText', false, text);
        } catch (e) {}

        // 2. Try synthetic ClipboardEvent('paste') if execCommand did not populate text
        if (!inserted || normText(inputEl).length < Math.min(8, text.length)) {
          try {
            if (typeof DataTransfer !== 'undefined' && typeof ClipboardEvent !== 'undefined') {
              var dt = new DataTransfer();
              dt.setData('text/plain', text);
              var pasteEv = new ClipboardEvent('paste', {
                bubbles: true,
                cancelable: true,
                composed: true,
                clipboardData: dt
              });
              inputEl.dispatchEvent(pasteEv);
            }
          } catch (e) {}
        }

        // 3. Fallback direct textContent + InputEvent
        if (normText(inputEl).length < Math.min(8, text.length)) {
          inputEl.textContent = text;
        }

        try {
          inputEl.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertFromPaste', data: text }));
        } catch (e) {
          inputEl.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
        }
        inputEl.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
        inputEl.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, composed: true, key: ' ' }));
        return true;
      } catch (e) {
        inputEl.textContent = text;
        inputEl.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
        return true;
      }
    }
    return false;
  }

  // ===========================================================================
  // PART 1: CLAUDE.AI SCRIPT EXTRACTION & STREAMING MONITOR
  // ===========================================================================

  function getClaudeAssistantNodes() {
    var selectors = [
      '.font-claude-response',
      '.font-claude-message',
      '[data-testid="assistant-message"]',
      '[data-is-streaming] .standard-markdown',
      '[data-is-streaming] .progressive-markdown',
      'div[data-test-render-count] .standard-markdown',
      'div[data-test-render-count] .font-claude-response'
    ];
    for (var i = 0; i < selectors.length; i++) {
      var list = Array.from(document.querySelectorAll(selectors[i])).filter(isVisible);
      if (list.length > 0) {
        return list;
      }
    }
    var copyBtns = Array.from(document.querySelectorAll('button[aria-label*="Copy" i], button[data-testid*="copy" i]')).filter(isVisible);
    var candidates = [];
    for (var j = 0; j < copyBtns.length; j++) {
      var parent = copyBtns[j].closest('div[data-test-render-count], article, [class*="message"], [class*="turn"]');
      if (parent && candidates.indexOf(parent) === -1) {
        candidates.push(parent);
      }
    }
    return candidates;
  }

  function cleanClaudeMessageText(node) {
    if (!node) return '';
    var codeBlocks = Array.from(node.querySelectorAll('pre code')).filter(isVisible);
    if (codeBlocks.length > 0) {
      var longestCode = codeBlocks.reduce(function (best, cur) {
        var t = (cur.innerText || cur.textContent || '').trim();
        return t.length > best.length ? t : best;
      }, '');
      if (longestCode.length >= 60) {
        return longestCode;
      }
    }

    var clone = node.cloneNode(true);
    var junk = clone.querySelectorAll('button, [role="toolbar"], svg, nav, footer, [data-testid*="action"]');
    for (var i = 0; i < junk.length; i++) {
      junk[i].remove();
    }
    var raw = (clone.innerText || clone.textContent || '')
      .replace(/\u200b/g, '')
      .replace(/\n{3,}/g, '\n\n')
      .trim();
    return raw;
  }

  function isClaudeStreaming() {
    if (document.querySelector('[data-is-streaming="true"]')) return true;
    var buttons = Array.from(document.querySelectorAll('button')).filter(isVisible);
    for (var i = 0; i < buttons.length; i++) {
      var aria = (buttons[i].getAttribute('aria-label') || '').toLowerCase();
      var txt = normText(buttons[i]).toLowerCase();
      if (aria.indexOf('stop response') !== -1 || aria === 'stop' || txt === 'stop generating') {
        return true;
      }
    }
    return false;
  }

  function inspectClaudeState() {
    var host = (window.location.hostname || '').toLowerCase();
    var isClaude = host.indexOf('claude.ai') !== -1;
    var streaming = isClaude ? isClaudeStreaming() : false;
    var nodes = isClaude ? getClaudeAssistantNodes() : [];
    var latestText = '';
    if (nodes.length > 0) {
      latestText = cleanClaudeMessageText(nodes[nodes.length - 1]);
    }
    if (isClaude && latestText.length < 40) {
      var artifact = document.querySelector('[data-testid*="artifact"] pre, [class*="artifact"] .whitespace-pre-wrap, [class*="artifact"] article');
      if (artifact && isVisible(artifact)) {
        var artText = (artifact.innerText || artifact.textContent || '').trim();
        if (artText.length > latestText.length) {
          latestText = artText;
        }
      }
    }
    return JSON.stringify({
      isClaude: isClaude,
      isStreaming: streaming,
      hasResponse: latestText.length >= 20,
      messageCount: nodes.length,
      scriptLength: latestText.length,
      fullScript: latestText
    });
  }

  // ===========================================================================
  // PART 2: GOOGLE AI STUDIO -> GEMINI 3.8 FLASH TTS AUTOMATION (v2)
  // ===========================================================================

  function findSpeechTextBox() {
    var inputs = queryAllDeep('textarea, [contenteditable="true"], [contenteditable=""], [role="textbox"]').filter(isInViewport);
    for (var i = 0; i < inputs.length; i++) {
      var el = inputs[i];
      var ph = (
        el.getAttribute('placeholder') ||
        el.getAttribute('data-placeholder') ||
        el.getAttribute('aria-label') ||
        ''
      ).toLowerCase();
      var txt = normText(el).toLowerCase();
      if (
        ph.indexOf('gasp') !== -1 ||
        ph.indexOf("type '<'") !== -1 ||
        ph.indexOf('tags') !== -1 ||
        ph.indexOf('speech') !== -1 ||
        ph.indexOf('dialog') !== -1 ||
        txt.indexOf('gasp') !== -1 ||
        txt.indexOf("type '<'") !== -1
      ) {
        return el;
      }
    }

    // Check if Speech Dialog Editor markers are visible on screen ("Add speech block", "Speaker 1", "+ Expression")
    var bodyTxt = normText(document.body).toLowerCase();
    var inSpeechEditor =
      bodyTxt.indexOf('add speech block') !== -1 ||
      (bodyTxt.indexOf('speaker 1') !== -1 && bodyTxt.indexOf('expression') !== -1);

    if (inSpeechEditor) {
      var best = null;
      var bestScore = 0;
      for (var j = 0; j < inputs.length; j++) {
        var candidate = inputs[j];
        var ph2 = (candidate.getAttribute('placeholder') || candidate.getAttribute('aria-label') || '').toLowerCase();
        if (ph2.indexOf('search') !== -1) continue;
        var rect = candidate.getBoundingClientRect();
        if (rect.top > 90 && rect.width > 120 && rect.height >= 28) {
          var score = rect.width + rect.height;
          if (score > bestScore) {
            bestScore = score;
            best = candidate;
          }
        }
      }
      return best;
    }
    return null;
  }

  function findCreateNewDialogButton() {
    var all = queryAllDeep('button, [role="button"], a, div, span').filter(isInViewport);
    var best = null;
    var bestLen = 999;
    for (var i = 0; i < all.length; i++) {
      var el = all[i];
      var t = normText(el).toLowerCase();
      if (
        t === 'create new dialog' ||
        t === '+ create new dialog' ||
        t === 'add create new dialog' ||
        (t.indexOf('create new dialog') !== -1 && t.length < 44)
      ) {
        if (t.length < bestLen) {
          bestLen = t.length;
          best = el;
        }
      }
    }
    return best ? { target: findClickableAncestor(best, 260), labelEl: best } : null;
  }

  function isModelSelectionOpen() {
    var searchInputs = queryAllDeep('input[placeholder*="Search for a model" i], input[aria-label*="Search for a model" i]').filter(isInViewport);
    if (searchInputs.length > 0) return true;
    var headings = queryAllDeep('h1, h2, h3, h4, div, span').filter(isInViewport);
    for (var i = 0; i < headings.length; i++) {
      var t = normText(headings[i]).toLowerCase();
      if (t === 'model selection') {
        var r = headings[i].getBoundingClientRect();
        if (r.top < 160) return true;
      }
    }
    return false;
  }

  function findRunSettingsHeading() {
    var nodes = queryAllDeep('h1, h2, h3, h4, div, span, p').filter(isInViewport);
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (normText(el).toLowerCase() === 'run settings') {
        var rect = el.getBoundingClientRect();
        if (rect.top >= 0 && rect.top <= 160 && rect.width <= 260) {
          return el;
        }
      }
    }
    return null;
  }

  function isRunSettingsOpen() {
    return !!findRunSettingsHeading();
  }

  function isOnPlaygroundScreen() {
    var url = (window.location.href || '').toLowerCase();
    if (url.indexOf('/prompts') !== -1 || url.indexOf('/live') !== -1 || url.indexOf('/generate-speech') !== -1) {
      return true;
    }
    var headers = queryAllDeep('h1, h2, div, span').filter(isInViewport);
    for (var i = 0; i < headers.length; i++) {
      var t = normText(headers[i]).toLowerCase();
      if (t === 'playground') {
        var r = headers[i].getBoundingClientRect();
        if (r.top < 120) return true;
      }
    }
    return false;
  }

  function inspectAiStudioScreen() {
    var host = (window.location.hostname || '').toLowerCase();
    var isAiStudio = host.indexOf('aistudio.google.com') !== -1;
    var screen = 'UNKNOWN';

    // Check overlays FIRST in visual z-order (Model selection -> Run settings -> Editor -> Landing -> Playground)
    if (!isAiStudio) {
      screen = 'NOT_AI_STUDIO';
    } else if (isModelSelectionOpen()) {
      screen = 'MODEL_SELECTION';
    } else if (isRunSettingsOpen()) {
      screen = 'RUN_SETTINGS_OPEN';
    } else if (findSpeechTextBox()) {
      screen = 'DIALOG_EDITOR';
    } else if (findCreateNewDialogButton()) {
      screen = 'SPEECH_LANDING';
    } else if (isOnPlaygroundScreen()) {
      screen = 'PLAYGROUND';
    } else {
      screen = 'OTHER_AI_STUDIO_PAGE';
    }

    return JSON.stringify({
      isAiStudio: isAiStudio,
      url: window.location.href,
      screen: screen
    });
  }

  // ---------------------------------------------------------------------------
  // STEP 3: Top-right Run settings sliders/tune icon on Playground header
  // ---------------------------------------------------------------------------
  function aiStudioClickRunSettings() {
    if (isModelSelectionOpen()) {
      return JSON.stringify({ ok: true, alreadyAtModels: true });
    }
    if (isRunSettingsOpen()) {
      return JSON.stringify({ ok: true, alreadyOpen: true });
    }

    var buttons = queryAllDeep('button, [role="button"], a, [tabindex="0"]').filter(isInViewport);
    var scored = [];

    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var rect = btn.getBoundingClientRect();
      // Must be in the top AI Studio header bar
      if (rect.top < 0 || rect.top > 120 || rect.bottom > 140) continue;
      if (rect.width < 20 || rect.height < 20 || rect.width > 80 || rect.height > 80) continue;
      // Must be on the right half of the header (never hamburger menu on the left)
      if (rect.left < window.innerWidth * 0.45) continue;

      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var title = (btn.getAttribute('title') || btn.getAttribute('mattooltip') || btn.getAttribute('data-test-id') || '').toLowerCase();
      var text = normText(btn).toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();
      var combined = aria + ' ' + title + ' ' + text + ' ' + html;

      // Exclude buttons we definitely do NOT want (+, menu, close, copy, compare, mute)
      if (
        aria.indexOf('create new') !== -1 ||
        aria.indexOf('new prompt') !== -1 ||
        aria.indexOf('new chat') !== -1 ||
        aria.indexOf('add') === 0 ||
        aria.indexOf('menu') !== -1 ||
        aria.indexOf('close') !== -1 ||
        aria.indexOf('compare') !== -1 ||
        aria.indexOf('more') !== -1 ||
        text === '+' ||
        text === 'add' ||
        text === 'menu' ||
        text === 'close' ||
        text === 'more_vert'
      ) {
        continue;
      }

      var score = 0;
      if (
        combined.indexOf('run settings') !== -1 ||
        combined.indexOf('run-settings') !== -1 ||
        combined.indexOf('toggle run settings') !== -1 ||
        combined.indexOf('right-panel') !== -1 ||
        combined.indexOf('right panel') !== -1
      ) {
        score += 150;
      }
      if (
        text === 'tune' ||
        text === 'sliders' ||
        text === 'instant_mix' ||
        text === 'discover_tune' ||
        combined.indexOf('tune') !== -1 ||
        combined.indexOf('sliders') !== -1 ||
        combined.indexOf('instant_mix') !== -1
      ) {
        score += 110;
      }
      if (
        aria.indexOf('settings') !== -1 ||
        title.indexOf('settings') !== -1 ||
        aria.indexOf('parameter') !== -1 ||
        aria.indexOf('config') !== -1
      ) {
        score += 80;
      }
      // On mobile AI Studio Playground, the Run settings sliders button is ALWAYS the rightmost top-bar icon
      if (rect.right >= window.innerWidth - 72) {
        score += 65;
      }

      if (score > 0) {
        scored.push({
          btn: btn,
          score: score,
          right: rect.right,
          aria: aria,
          text: text.slice(0, 30)
        });
      }
    }

    scored.sort(function (a, b) {
      return (b.score - a.score) || (b.right - a.right);
    });

    if (scored.length > 0) {
      var chosen = scored[0];
      var res = simulateSingleClick(chosen.btn);
      return JSON.stringify({
        ok: res.clicked,
        x: res.x,
        y: res.y,
        vw: res.vw,
        vh: res.vh,
        score: chosen.score,
        matched: chosen.aria || chosen.text || 'rightmost-header-btn'
      });
    }

    return JSON.stringify({ ok: false, reason: 'Run settings button not found in top bar' });
  }

  // ---------------------------------------------------------------------------
  // STEP 4: Top Model Selector Card inside Run settings drawer
  // ---------------------------------------------------------------------------
  function isElementTopmostAt(el, cx, cy) {
    try {
      if (typeof document.elementsFromPoint !== 'function') return true;
      var stack = document.elementsFromPoint(cx, cy);
      if (!stack || stack.length === 0) return true;
      var top = stack[0];
      return top === el || el.contains(top) || top.contains(el);
    } catch (e) {
      return true;
    }
  }

  function aiStudioClickModelSelectorCard() {
    if (isModelSelectionOpen()) {
      return JSON.stringify({ ok: true, alreadyOpen: true });
    }

    var headingEl = findRunSettingsHeading();
    if (!headingEl) {
      return JSON.stringify({ ok: false, reason: 'Run settings drawer is not open yet' });
    }

    var headerRect = headingEl.getBoundingClientRect();

    // Find the Run settings drawer container by walking up from "Run settings" heading
    var drawerRoot = null;
    var cur = headingEl.parentElement || (headingEl.getRootNode && headingEl.getRootNode().host) || null;
    var depth = 0;
    while (cur && depth < 12) {
      if (cur === document.body || cur === document.documentElement) break;
      var r = cur.getBoundingClientRect();
      if (r.height >= window.innerHeight * 0.5 && r.width >= 200 && r.left >= headerRect.left - 56) {
        drawerRoot = cur;
        var tag = (cur.tagName || '').toLowerCase();
        if (tag === 'aside' || tag.indexOf('sidenav') !== -1 || tag.indexOf('panel') !== -1 || tag.indexOf('run-settings') !== -1) {
          break;
        }
      }
      cur = cur.parentElement || (cur.getRootNode && cur.getRootNode().host) || null;
      depth++;
    }
    if (!drawerRoot) {
      drawerRoot = document;
    }

    // Find "System instructions" inside the drawer to establish a strict bottom boundary
    var sysInstrTop = headerRect.bottom + 270;
    var drawerNodes = queryAllDeep('*', drawerRoot).filter(isInViewport);
    for (var k = 0; k < drawerNodes.length; k++) {
      var nt = normText(drawerNodes[k]).toLowerCase();
      if (nt === 'system instructions') {
        var sr = drawerNodes[k].getBoundingClientRect();
        if (sr.left >= headerRect.left - 36 && sr.top > headerRect.bottom + 30 && sr.top < sysInstrTop) {
          sysInstrTop = sr.top;
        }
      }
    }

    // Scan ONLY elements inside the drawer strictly between "Run settings" header and "System instructions"
    var best = null;
    var bestScore = -1;

    for (var i = 0; i < drawerNodes.length; i++) {
      var el = drawerNodes[i];
      var rect = el.getBoundingClientRect();

      // Strictly below the Run settings header bar and above System instructions
      if (rect.top < headerRect.bottom - 2) continue;
      if (rect.top > sysInstrTop - 10) continue;
      if (rect.bottom > sysInstrTop + 20) continue;
      // Must be horizontally inside the drawer and card-sized
      if (rect.left < headerRect.left - 36) continue;
      if (rect.width < 130 || rect.height < 36 || rect.height > 260) continue;

      // Ensure this element is actually visible on top (not behind the Run settings backdrop!)
      var testX = rect.left + rect.width * 0.45;
      var testY = rect.top + rect.height * 0.45;
      if (!isElementTopmostAt(el, testX, testY)) continue;

      var txt = normText(el).toLowerCase();
      if (!txt || txt.length < 4) continue;
      if (
        txt.indexOf('run settings') !== -1 ||
        txt.indexOf('get code') !== -1 ||
        txt.indexOf('system instructions') !== -1 ||
        txt.indexOf('thinking level') !== -1 ||
        txt.indexOf('structured outputs') !== -1
      ) {
        continue;
      }

      var tag = (el.tagName || '').toLowerCase();
      var role = (el.getAttribute('role') || '').toLowerCase();
      var cls = (el.className || '').toString().toLowerCase();
      var aria = (el.getAttribute('aria-label') || '').toLowerCase();
      var testId = (el.getAttribute('data-test-id') || '').toLowerCase();
      var html = (el.innerHTML || '').toLowerCase();
      var cursor = '';
      try { cursor = window.getComputedStyle(el).cursor || ''; } catch (e) {}

      var score = 0;
      // Model name or model slug pattern (e.g. gemini-4-hydrogen, gemini-2.5-pro, gemma-3, etc.)
      if (
        txt.indexOf('gemini') !== -1 ||
        txt.indexOf('gemma') !== -1 ||
        txt.indexOf('imagen') !== -1 ||
        txt.indexOf('veo') !== -1 ||
        txt.indexOf('lyria') !== -1 ||
        txt.indexOf('learnlm') !== -1 ||
        txt.indexOf('tts') !== -1 ||
        /\b[a-z]+-[0-9a-z.-]+\b/i.test(txt)
      ) {
        score += 110;
      }
      if (
        tag.indexOf('model') !== -1 ||
        cls.indexOf('model') !== -1 ||
        aria.indexOf('model') !== -1 ||
        testId.indexOf('model') !== -1
      ) {
        score += 80;
      }
      if (tag === 'button' || role === 'button' || el.tabIndex >= 0 || cursor === 'pointer') {
        score += 65;
      }
      if (
        html.indexOf('chevron') !== -1 ||
        html.indexOf('keyboard_arrow_right') !== -1 ||
        html.indexOf('arrow_forward') !== -1 ||
        html.indexOf('navigate_next') !== -1 ||
        html.indexOf('<svg') !== -1
      ) {
        score += 35;
      }
      // Prefer the actual card height (approx 55..215px) rather than a tiny 1-line span or huge wrapper
      if (rect.height >= 55 && rect.height <= 215 && rect.width >= 180) {
        score += 30;
      }
      // Slightly prefer elements closer to the top right under "Run settings"
      if (rect.top <= headerRect.bottom + 45) {
        score += 20;
      }

      if (score > bestScore) {
        bestScore = score;
        best = el;
      }
    }

    if (best && bestScore > 0) {
      var clickTarget = findClickableAncestor(best, 260);
      // Ensure clickTarget did not climb out to include System instructions
      if (normText(clickTarget).toLowerCase().indexOf('system instructions') !== -1) {
        clickTarget = best;
      }
      var res = simulateSingleClick(clickTarget, best, 0.45, 0.45);
      return JSON.stringify({
        ok: res.clicked,
        x: res.x,
        y: res.y,
        vw: res.vw,
        vh: res.vh,
        score: bestScore,
        matchedText: normText(best).slice(0, 70)
      });
    }

    // Ultimate geometric fallback: hit-test the card zone right below "Run settings" heading
    var fbX = Math.min(window.innerWidth - 40, headerRect.left + 110);
    var fbY = Math.min(sysInstrTop - 25, headerRect.bottom + 72);
    if (fbY > headerRect.bottom + 15 && typeof document.elementFromPoint === 'function') {
      var fbEl = document.elementFromPoint(fbX, fbY);
      if (fbEl) {
        var fbTarget = findClickableAncestor(fbEl, 260);
        var fbRes = simulateSingleClick(fbTarget, fbEl);
        return JSON.stringify({
          ok: fbRes.clicked,
          x: Math.round(fbX * 10) / 10,
          y: Math.round(fbY * 10) / 10,
          vw: window.innerWidth || 1,
          vh: window.innerHeight || 1,
          fallbackPoint: true,
          matchedText: normText(fbTarget).slice(0, 70)
        });
      }
    }

    return JSON.stringify({ ok: false, reason: 'Model selector card not found in Run settings drawer' });
  }

  // ---------------------------------------------------------------------------
  // STEP 5a: Select "Audio" category chip in Model selection (skip if already active)
  // ---------------------------------------------------------------------------
  function findCategoryChipByName(nameLower) {
    var nodes = queryAllDeep('button, [role="button"], [role="tab"], mat-chip, mat-chip-option, div, span').filter(isInViewport);
    var best = null;
    var bestArea = Infinity;
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (normText(el).toLowerCase() !== nameLower) continue;
      var rect = el.getBoundingClientRect();
      if (rect.top >= 55 && rect.top <= 540 && rect.width >= 24 && rect.width <= 180 && rect.height >= 18 && rect.height <= 72) {
        var area = rect.width * rect.height;
        if (area < bestArea) {
          bestArea = area;
          best = el;
        }
      }
    }
    if (!best) return null;
    var clickable = findClickableAncestor(best, 80);
    return { labelEl: best, chipEl: clickable };
  }

  function isChipElementSelected(chipEl, labelEl) {
    var toCheck = [chipEl, labelEl, chipEl && chipEl.parentElement];
    for (var i = 0; i < toCheck.length; i++) {
      var node = toCheck[i];
      if (!node || !node.getAttribute) continue;
      if (
        node.getAttribute('aria-selected') === 'true' ||
        node.getAttribute('aria-pressed') === 'true' ||
        node.getAttribute('aria-checked') === 'true' ||
        node.getAttribute('data-selected') === 'true' ||
        node.getAttribute('data-active') === 'true'
      ) {
        return true;
      }
      var cls = (node.className || '').toString().toLowerCase();
      if (/\b(selected|active|checked|mat-mdc-chip-selected|mdc-evolution-chip--selected|is-selected)\b/.test(cls)) {
        return true;
      }
      try {
        var style = window.getComputedStyle(node);
        if (hasBlueAccentColor(style.borderColor) || hasBlueAccentColor(style.outlineColor)) {
          return true;
        }
      } catch (e) {}
    }

    // Compare borderColor against sibling category chips (e.g. Video / Images / Music)
    try {
      var audioBorder = window.getComputedStyle(chipEl).borderColor;
      var siblingNames = ['video', 'images', 'music', 'gemini'];
      var diffCount = 0;
      for (var s = 0; s < siblingNames.length; s++) {
        var sib = findCategoryChipByName(siblingNames[s]);
        if (sib && sib.chipEl) {
          var sibBorder = window.getComputedStyle(sib.chipEl).borderColor;
          if (sibBorder && audioBorder && sibBorder !== audioBorder && hasBlueAccentColor(audioBorder)) {
            diffCount++;
          }
        }
      }
      if (diffCount >= 2) return true;
    } catch (e) {}

    return false;
  }

  function findTtsModelTarget(targetName, targetId) {
    var nameLower = (targetName || 'Gemini 3.8 Flash TTS').toLowerCase();
    var idLower = (targetId || 'gemini-3.8-flash-tts').toLowerCase();

    var nodes = queryAllDeep('button, [role="button"], [role="option"], ms-model-card, div, span, p, h3, h4, li').filter(isVisible);
    var bestLabel = null;
    var bestLabelArea = Infinity;

    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var tag = (el.tagName || '').toLowerCase();
      if (tag === 'input' || tag === 'textarea') continue;

      var txt = normText(el).toLowerCase();
      if (!txt || txt.length > 260) continue;

      var matchesExactTitle = txt === nameLower || txt === idLower;
      var matchesContains = txt.indexOf(idLower) !== -1 || txt.indexOf(nameLower) !== -1;
      if (!matchesExactTitle && !matchesContains) continue;

      var rect = el.getBoundingClientRect();
      // Skip anything in the top search bar / modal title
      if (rect.top < 115) continue;

      // Skip small action icons like copy/star buttons on the right
      var aria = (el.getAttribute('aria-label') || '').toLowerCase();
      if (aria.indexOf('copy') !== -1 || aria.indexOf('star') !== -1 || aria.indexOf('favorite') !== -1) {
        continue;
      }

      var area = rect.width * rect.height;
      if (area < 120) continue;
      // Strongly prefer the smallest exact title/id label so coordinates land safely on the left text, NOT on star/copy icons
      var weightedArea = matchesExactTitle ? area * 0.1 : area;
      if (weightedArea < bestLabelArea) {
        bestLabelArea = weightedArea;
        bestLabel = el;
      }
    }

    if (!bestLabel) return null;

    var cardEl = findClickableAncestor(bestLabel, 320);
    // Make sure cardEl isn't one of the tiny right-side icon buttons
    if (cardEl && cardEl.getBoundingClientRect().width < 90) {
      cardEl = bestLabel;
    }
    return { cardEl: cardEl, labelEl: bestLabel };
  }

  function aiStudioIsAudioSelectedOrModelVisible(targetName, targetId) {
    var audio = findCategoryChipByName('audio');
    var audioSelected = audio ? isChipElementSelected(audio.chipEl, audio.labelEl) : false;
    var modelFound = !!findTtsModelTarget(targetName, targetId);
    return JSON.stringify({
      ok: audioSelected || modelFound,
      audioSelected: audioSelected,
      modelVisible: modelFound
    });
  }

  function aiStudioSelectAudioCategory(targetName, targetId) {
    var audio = findCategoryChipByName('audio');
    if (!audio) {
      // If Audio chip isn't found, check if target TTS model is already visible anyway
      if (findTtsModelTarget(targetName, targetId)) {
        return JSON.stringify({ ok: true, alreadySelected: true, modelAlreadyVisible: true });
      }
      return JSON.stringify({ ok: false, reason: 'Audio category chip not found' });
    }

    if (isChipElementSelected(audio.chipEl, audio.labelEl)) {
      var ptAlready = getPointCoords(audio.labelEl);
      return JSON.stringify({
        ok: true,
        alreadySelected: true,
        x: ptAlready.x,
        y: ptAlready.y,
        vw: ptAlready.vw,
        vh: ptAlready.vh
      });
    }

    var res = simulateSingleClick(audio.chipEl, audio.labelEl);
    return JSON.stringify({
      ok: res.clicked,
      alreadySelected: false,
      x: res.x,
      y: res.y,
      vw: res.vw,
      vh: res.vh,
      label: 'Audio'
    });
  }

  // ---------------------------------------------------------------------------
  // STEP 5b: Select Gemini 3.8 Flash TTS (gemini-3.8-flash-tts)
  // ---------------------------------------------------------------------------
  function aiStudioSelectTtsModel(targetName, targetId) {
    var found = findTtsModelTarget(targetName, targetId);
    if (found) {
      // Click card/label ONCE and return coordinates centered on the title text (away from star/copy icons!)
      var res = simulateSingleClick(found.cardEl, found.labelEl, 0.35, 0.5);
      return JSON.stringify({
        ok: res.clicked,
        foundDirectly: true,
        x: res.x,
        y: res.y,
        vw: res.vw,
        vh: res.vh,
        matched: normText(found.labelEl).slice(0, 80)
      });
    }

    // Fallback: type model id into "Search for a model or agent" box so it filters immediately
    var searchInputs = queryAllDeep('input[placeholder*="Search for a model" i], input[aria-label*="Search for a model" i]').filter(isInViewport);
    if (searchInputs.length > 0) {
      var searchInput = searchInputs[0];
      var desired = targetId || 'gemini-3.8-flash-tts';
      if ((searchInput.value || '').toLowerCase() !== desired.toLowerCase()) {
        simulateSingleClick(searchInput);
        setNativeInputValue(searchInput, desired);
        return JSON.stringify({
          ok: false,
          typedSearch: true,
          reason: 'Typed model ID in search box, retrying click'
        });
      }
    }

    return JSON.stringify({ ok: false, reason: 'Target TTS model card not visible yet' });
  }

  // ---------------------------------------------------------------------------
  // STEP 6: Tap "+ Create new dialog"
  // ---------------------------------------------------------------------------
  function aiStudioClickCreateNewDialog() {
    if (findSpeechTextBox()) {
      return JSON.stringify({ ok: true, alreadyInEditor: true });
    }
    var found = findCreateNewDialogButton();
    if (found) {
      var res = simulateSingleClick(found.target, found.labelEl);
      return JSON.stringify({
        ok: res.clicked,
        x: res.x,
        y: res.y,
        vw: res.vw,
        vh: res.vh
      });
    }
    return JSON.stringify({ ok: false, reason: 'Create new dialog button not found' });
  }

  // ---------------------------------------------------------------------------
  // STEP 7: Paste copied script into speech dialog box
  // ---------------------------------------------------------------------------
  function findRunButtonInfo() {
    var buttons = queryAllDeep('button, [role="button"]').filter(isInViewport);
    var best = null;
    var bestScore = 0;
    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var rect = btn.getBoundingClientRect();
      var txt = normText(btn).toLowerCase();
      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      if (txt.indexOf('run settings') !== -1 || aria.indexOf('run settings') !== -1) continue;

      var isStop = txt === 'stop' || txt.indexOf('stop ') === 0 || aria === 'stop' || aria.indexOf('stop generating') !== -1;
      var isRun = txt === 'run' || txt.indexOf('run ') === 0 || aria === 'run' || aria.indexOf('run prompt') !== -1 || aria.indexOf('run') === 0;
      if (!isRun && !isStop) continue;

      var score = 50;
      if (rect.top > window.innerHeight * 0.65) score += 70;
      if (rect.right > window.innerWidth * 0.55) score += 50;
      if (score > bestScore) {
        bestScore = score;
        best = { btn: btn, isStop: isStop, txt: txt };
      }
    }
    return best;
  }

  function isButtonDisabled(btn) {
    if (!btn) return true;
    return (
      !!btn.disabled ||
      btn.getAttribute('aria-disabled') === 'true' ||
      btn.classList.contains('disabled') ||
      btn.classList.contains('mat-mdc-button-disabled')
    );
  }

  function aiStudioPasteScript(scriptText) {
    var box = findSpeechTextBox();
    if (!box) {
      return JSON.stringify({ ok: false, reason: 'Speech dialog text box not found' });
    }
    var pt = getPointCoords(box, 0.35, 0.35);
    simulateSingleClick(box, box, 0.35, 0.35);
    var injected = setNativeInputValue(box, scriptText || '');
    var currentVal = (box.value !== undefined ? box.value : (box.innerText || box.textContent || '')) || '';
    var runInfo = findRunButtonInfo();
    var runEnabled = !!(runInfo && !runInfo.isStop && !isButtonDisabled(runInfo.btn));

    return JSON.stringify({
      ok: injected && currentVal.trim().length > 0,
      pastedLength: currentVal.length,
      runEnabled: runEnabled,
      x: pt.x,
      y: pt.y,
      vw: pt.vw,
      vh: pt.vh
    });
  }

  function aiStudioInspectSpeechBoxAndRun() {
    var box = findSpeechTextBox();
    var boxLen = 0;
    var pt = { x: 0, y: 0, vw: window.innerWidth || 1, vh: window.innerHeight || 1 };
    if (box) {
      var val = (box.value !== undefined ? box.value : (box.innerText || box.textContent || '')) || '';
      boxLen = val.trim().length;
      pt = getPointCoords(box, 0.35, 0.35);
    }
    var runInfo = findRunButtonInfo();
    var isRunningNow = !!(runInfo && runInfo.isStop);
    var runEnabled = !!(runInfo && !runInfo.isStop && !isButtonDisabled(runInfo.btn));
    return JSON.stringify({
      hasBox: !!box,
      boxLength: boxLen,
      runEnabled: runEnabled,
      isRunningNow: isRunningNow,
      x: pt.x,
      y: pt.y,
      vw: pt.vw,
      vh: pt.vh
    });
  }

  // ---------------------------------------------------------------------------
  // STEP 8: Click bottom-right "Run" button
  // ---------------------------------------------------------------------------
  function aiStudioClickRunButton() {
    var runInfo = findRunButtonInfo();
    if (!runInfo) {
      return JSON.stringify({ ok: false, disabled: false, alreadyRunning: false, reason: 'Run button not found' });
    }
    if (runInfo.isStop) {
      return JSON.stringify({ ok: true, disabled: false, alreadyRunning: true });
    }
    if (isButtonDisabled(runInfo.btn)) {
      var ptDisabled = getPointCoords(runInfo.btn);
      return JSON.stringify({
        ok: false,
        disabled: true,
        alreadyRunning: false,
        x: ptDisabled.x,
        y: ptDisabled.y,
        vw: ptDisabled.vw,
        vh: ptDisabled.vh,
        reason: 'Run button is still disabled'
      });
    }
    var res = simulateSingleClick(runInfo.btn);
    return JSON.stringify({
      ok: res.clicked,
      disabled: false,
      alreadyRunning: false,
      x: res.x,
      y: res.y,
      vw: res.vw,
      vh: res.vh
    });
  }

  window.__FlowraTtsBot = {
    __version: BOT_VERSION,
    inspectClaudeState: inspectClaudeState,
    inspectAiStudioScreen: inspectAiStudioScreen,
    aiStudioClickRunSettings: aiStudioClickRunSettings,
    aiStudioClickModelSelectorCard: aiStudioClickModelSelectorCard,
    aiStudioIsAudioSelectedOrModelVisible: aiStudioIsAudioSelectedOrModelVisible,
    aiStudioSelectAudioCategory: aiStudioSelectAudioCategory,
    aiStudioSelectTtsModel: aiStudioSelectTtsModel,
    aiStudioClickCreateNewDialog: aiStudioClickCreateNewDialog,
    aiStudioPasteScript: aiStudioPasteScript,
    aiStudioInspectSpeechBoxAndRun: aiStudioInspectSpeechBoxAndRun,
    aiStudioClickRunButton: aiStudioClickRunButton
  };
})();
