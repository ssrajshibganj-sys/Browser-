(function () {
  if (window.__FlowraTtsBot && window.__FlowraTtsBot.__version === 1) {
    return;
  }

  function isVisible(el) {
    if (!el || el.nodeType !== 1) return false;
    var style = window.getComputedStyle(el);
    if (!style || style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity || '1') === 0) {
      return false;
    }
    var rect = el.getBoundingClientRect();
    return rect.width > 2 && rect.height > 2;
  }

  function normText(el) {
    return ((el && (el.innerText || el.textContent)) || '')
      .replace(/\s+/g, ' ')
      .trim();
  }

  function simulateClick(el) {
    if (!el) return false;
    try {
      el.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'center' });
    } catch (e) {}
    try {
      var rect = el.getBoundingClientRect();
      var cx = rect.left + rect.width / 2;
      var cy = rect.top + rect.height / 2;
      var opts = {
        bubbles: true,
        cancelable: true,
        composed: true,
        view: window,
        clientX: cx,
        clientY: cy,
        button: 0
      };
      if (typeof PointerEvent !== 'undefined') {
        el.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, isPrimary: true }, opts)));
      }
      el.dispatchEvent(new MouseEvent('mousedown', opts));
      if (typeof PointerEvent !== 'undefined') {
        el.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, isPrimary: true }, opts)));
      }
      el.dispatchEvent(new MouseEvent('mouseup', opts));
      el.dispatchEvent(new MouseEvent('click', opts));
      if (typeof el.click === 'function') {
        el.click();
      }
      return true;
    } catch (e) {
      try {
        el.click();
        return true;
      } catch (err) {
        return false;
      }
    }
  }

  function findClickableAncestor(el) {
    var cur = el;
    var depth = 0;
    while (cur && depth < 6) {
      var tag = (cur.tagName || '').toLowerCase();
      var role = (cur.getAttribute && cur.getAttribute('role')) || '';
      if (
        tag === 'button' ||
        tag === 'a' ||
        role === 'button' ||
        role === 'option' ||
        role === 'menuitem' ||
        role === 'tab' ||
        cur.tabIndex >= 0 ||
        (cur.getAttribute && cur.getAttribute('mat-ripple') !== null)
      ) {
        return cur;
      }
      cur = cur.parentElement;
      depth++;
    }
    return el;
  }

  function setNativeInputValue(inputEl, text) {
    if (!inputEl) return false;
    try {
      inputEl.focus();
    } catch (e) {}

    var tag = (inputEl.tagName || '').toLowerCase();
    if (tag === 'textarea' || tag === 'input') {
      var proto = tag === 'textarea' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
      var desc = Object.getOwnPropertyDescriptor(proto, 'value');
      if (desc && desc.set) {
        desc.set.call(inputEl, text);
      } else {
        inputEl.value = text;
      }
      try {
        inputEl.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertFromPaste', data: text }));
      } catch (e) {
        inputEl.dispatchEvent(new Event('input', { bubbles: true }));
      }
      inputEl.dispatchEvent(new Event('change', { bubbles: true }));
      inputEl.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, key: ' ' }));
      return true;
    }

    if (inputEl.isContentEditable || inputEl.getAttribute('contenteditable') === 'true') {
      try {
        var selection = window.getSelection();
        var range = document.createRange();
        range.selectNodeContents(inputEl);
        selection.removeAllRanges();
        selection.addRange(range);
        var inserted = false;
        try {
          inserted = document.execCommand('insertText', false, text);
        } catch (e) {}
        if (!inserted || normText(inputEl).length < Math.min(8, text.length)) {
          inputEl.textContent = text;
        }
        try {
          inputEl.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertFromPaste', data: text }));
        } catch (e) {
          inputEl.dispatchEvent(new Event('input', { bubbles: true }));
        }
        inputEl.dispatchEvent(new Event('change', { bubbles: true }));
        inputEl.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, key: ' ' }));
        return true;
      } catch (e) {
        inputEl.textContent = text;
        inputEl.dispatchEvent(new Event('input', { bubbles: true }));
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
    // Fallback: locate message turns near "Copy" action buttons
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
    // Prefer an explicit script code block if Claude wrapped the entire script inside a fenced code block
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
    // Check if an Artifact panel is open on the right with script text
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
  // PART 2: GOOGLE AI STUDIO -> GEMINI 3.8 FLASH TTS AUTOMATION
  // ===========================================================================

  function findSpeechTextBox() {
    // Screenshot 1: "<gasp> That's a great idea! <laugh> (Type '<' for tags)"
    var inputs = Array.from(document.querySelectorAll('textarea, [contenteditable="true"], [role="textbox"]')).filter(isVisible);
    for (var i = 0; i < inputs.length; i++) {
      var el = inputs[i];
      var ph = (el.getAttribute('placeholder') || el.getAttribute('data-placeholder') || el.getAttribute('aria-label') || '').toLowerCase();
      var txt = normText(el).toLowerCase();
      if (
        ph.indexOf('gasp') !== -1 ||
        ph.indexOf("type '<'") !== -1 ||
        ph.indexOf('tags') !== -1 ||
        ph.indexOf('speech') !== -1 ||
        ph.indexOf('dialog') !== -1 ||
        txt.indexOf('gasp') !== -1
      ) {
        return el;
      }
    }
    // Fallback: if "Add speech block" or "Speaker 1" is on screen, pick the primary textarea/textbox inside the main area (excluding search inputs)
    var bodyTxt = normText(document.body).toLowerCase();
    if (bodyTxt.indexOf('add speech block') !== -1 || bodyTxt.indexOf('speaker 1') !== -1) {
      for (var j = 0; j < inputs.length; j++) {
        var candidate = inputs[j];
        var ph2 = (candidate.getAttribute('placeholder') || '').toLowerCase();
        if (ph2.indexOf('search') === -1) {
          var rect = candidate.getBoundingClientRect();
          if (rect.top > 110 && rect.width > 120) {
            return candidate;
          }
        }
      }
    }
    return null;
  }

  function findCreateNewDialogButton() {
    // Screenshot 4: "+ Create new dialog"
    var all = Array.from(document.querySelectorAll('button, [role="button"], a, div, span')).filter(isVisible);
    for (var i = 0; i < all.length; i++) {
      var t = normText(all[i]).toLowerCase();
      if (t === 'create new dialog' || t === '+ create new dialog' || (t.indexOf('create new dialog') !== -1 && t.length < 36)) {
        return findClickableAncestor(all[i]);
      }
    }
    return null;
  }

  function isModelSelectionOpen() {
    var searchBox = document.querySelector('input[placeholder*="Search for a model" i], input[aria-label*="Search for a model" i]');
    if (searchBox && isVisible(searchBox)) return true;
    var headings = Array.from(document.querySelectorAll('h1, h2, h3, div, span')).filter(isVisible);
    for (var i = 0; i < headings.length; i++) {
      if (normText(headings[i]).toLowerCase() === 'model selection') {
        return true;
      }
    }
    return false;
  }

  function isRunSettingsOpen() {
    var nodes = Array.from(document.querySelectorAll('h1, h2, h3, div, span')).filter(isVisible);
    for (var i = 0; i < nodes.length; i++) {
      if (normText(nodes[i]).toLowerCase() === 'run settings') {
        return true;
      }
    }
    return false;
  }

  function inspectAiStudioScreen() {
    var host = (window.location.hostname || '').toLowerCase();
    var isAiStudio = host.indexOf('aistudio.google.com') !== -1;
    var screen = 'UNKNOWN';
    if (!isAiStudio) {
      screen = 'NOT_AI_STUDIO';
    } else if (findSpeechTextBox()) {
      screen = 'DIALOG_EDITOR';
    } else if (findCreateNewDialogButton()) {
      screen = 'SPEECH_LANDING';
    } else if (isModelSelectionOpen()) {
      screen = 'MODEL_SELECTION';
    } else if (isRunSettingsOpen()) {
      screen = 'RUN_SETTINGS_OPEN';
    } else {
      screen = 'PLAYGROUND';
    }
    return JSON.stringify({
      isAiStudio: isAiStudio,
      url: window.location.href,
      screen: screen
    });
  }

  function aiStudioClickRunSettings() {
    if (isRunSettingsOpen()) {
      return JSON.stringify({ ok: true, alreadyOpen: true });
    }
    // Screenshot 3: top-right sliders/tune circular icon in Playground header
    var buttons = Array.from(document.querySelectorAll('button, [role="button"]')).filter(isVisible);
    var scored = [];
    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var rect = btn.getBoundingClientRect();
      if (rect.top > 130) continue; // Must be in top header bar
      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var title = (btn.getAttribute('title') || btn.getAttribute('mattooltip') || '').toLowerCase();
      var text = normText(btn).toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();
      var score = 0;
      if (aria.indexOf('run settings') !== -1 || title.indexOf('run settings') !== -1) score += 100;
      if (aria.indexOf('toggle run settings') !== -1 || aria.indexOf('settings') !== -1) score += 60;
      if (text === 'tune' || html.indexOf('tune') !== -1 || html.indexOf('sliders') !== -1) score += 50;
      if (rect.right >= window.innerWidth - 75 && rect.width <= 64 && rect.height <= 64) score += 35;
      if (score > 0) {
        scored.push({ btn: btn, score: score, right: rect.right });
      }
    }
    scored.sort(function (a, b) {
      return (b.score - a.score) || (b.right - a.right);
    });
    if (scored.length > 0) {
      var clicked = simulateClick(scored[0].btn);
      return JSON.stringify({ ok: clicked, score: scored[0].score });
    }
    return JSON.stringify({ ok: false, reason: 'Run settings button not found' });
  }

  function aiStudioClickModelSelectorCard() {
    if (isModelSelectionOpen()) {
      return JSON.stringify({ ok: true, alreadyOpen: true });
    }
    // Screenshot 5: Top model card inside Run settings drawer (e.g., "Gemini Hydrogen / gemini-4-hydrogen >")
    var candidates = Array.from(document.querySelectorAll('button, [role="button"], ms-model-selector, [class*="model-selector"], [class*="model-card"]')).filter(isVisible);
    var best = null;
    var bestScore = 0;
    for (var i = 0; i < candidates.length; i++) {
      var el = candidates[i];
      var rect = el.getBoundingClientRect();
      if (rect.top < 50 || rect.top > 360 || rect.width < 120) continue;
      var txt = normText(el).toLowerCase();
      if (!txt || txt.indexOf('system instructions') !== -1 || txt.indexOf('thinking level') !== -1) continue;
      var score = 0;
      if (txt.indexOf('gemini') !== -1 || txt.indexOf('gemma') !== -1 || txt.indexOf('imagen') !== -1 || txt.indexOf('veo') !== -1) score += 80;
      if (el.tagName.toLowerCase().indexOf('model-selector') !== -1 || (el.className || '').toString().toLowerCase().indexOf('model') !== -1) score += 50;
      if (rect.top >= 60 && rect.top <= 240) score += 25;
      if (score > bestScore) {
        bestScore = score;
        best = el;
      }
    }
    if (best) {
      var clicked = simulateClick(findClickableAncestor(best));
      return JSON.stringify({ ok: clicked, matchedText: normText(best).slice(0, 60) });
    }
    return JSON.stringify({ ok: false, reason: 'Model selector card not found in Run settings' });
  }

  function aiStudioSelectAudioCategory() {
    // Screenshot 2: "Audio" filter chip in Model selection
    var buttons = Array.from(document.querySelectorAll('button, [role="button"], [role="tab"], mat-chip, mat-chip-option, div, span')).filter(isVisible);
    for (var i = 0; i < buttons.length; i++) {
      var el = buttons[i];
      var txt = normText(el).toLowerCase();
      if (txt === 'audio') {
        var rect = el.getBoundingClientRect();
        if (rect.top > 70 && rect.top < 460 && rect.width < 160 && rect.height < 64) {
          var clicked = simulateClick(findClickableAncestor(el));
          return JSON.stringify({ ok: clicked, label: 'Audio' });
        }
      }
    }
    return JSON.stringify({ ok: false, reason: 'Audio category chip not found' });
  }

  function aiStudioSelectTtsModel(targetName, targetId) {
    var nameLower = (targetName || 'Gemini 3.8 Flash TTS').toLowerCase();
    var idLower = (targetId || 'gemini-3.8-flash-tts').toLowerCase();

    function findCard() {
      var nodes = Array.from(document.querySelectorAll('button, [role="button"], [role="option"], ms-model-card, div, li')).filter(isVisible);
      var best = null;
      var bestArea = Infinity;
      for (var i = 0; i < nodes.length; i++) {
        var el = nodes[i];
        var txt = normText(el).toLowerCase();
        if (txt.indexOf(idLower) !== -1 || txt.indexOf(nameLower) !== -1) {
          var rect = el.getBoundingClientRect();
          if (rect.top < 120) continue; // Skip search input or header
          var area = rect.width * rect.height;
          // Prefer the smallest card container that contains both the title and ID (or title)
          if (area > 400 && area < bestArea) {
            bestArea = area;
            best = el;
          }
        }
      }
      return best;
    }

    var card = findCard();
    if (card) {
      var clicked = simulateClick(findClickableAncestor(card));
      return JSON.stringify({ ok: clicked, foundDirectly: true, matched: normText(card).slice(0, 80) });
    }

    // Fallback: type model id into "Search for a model or agent" box so it filters immediately
    var searchInput = document.querySelector('input[placeholder*="Search for a model" i], input[aria-label*="Search for a model" i]');
    if (searchInput && isVisible(searchInput)) {
      setNativeInputValue(searchInput, targetId || 'gemini-3.8-flash-tts');
      return JSON.stringify({ ok: false, typedSearch: true, reason: 'Typed model ID in search box, retrying click' });
    }

    return JSON.stringify({ ok: false, reason: 'Target TTS model card not visible yet' });
  }

  function aiStudioClickCreateNewDialog() {
    if (findSpeechTextBox()) {
      return JSON.stringify({ ok: true, alreadyInEditor: true });
    }
    var btn = findCreateNewDialogButton();
    if (btn) {
      var clicked = simulateClick(btn);
      return JSON.stringify({ ok: clicked });
    }
    return JSON.stringify({ ok: false, reason: 'Create new dialog button not found' });
  }

  function aiStudioPasteScript(scriptText) {
    var box = findSpeechTextBox();
    if (!box) {
      return JSON.stringify({ ok: false, reason: 'Speech dialog text box not found' });
    }
    simulateClick(box);
    var injected = setNativeInputValue(box, scriptText || '');
    var currentVal = (box.value !== undefined ? box.value : (box.innerText || box.textContent || '')) || '';
    return JSON.stringify({
      ok: injected && currentVal.trim().length > 0,
      pastedLength: currentVal.length
    });
  }

  function aiStudioClickRunButton() {
    // Screenshot 1: Bottom-right "Run" button
    var buttons = Array.from(document.querySelectorAll('button, [role="button"]')).filter(isVisible);
    var best = null;
    var bestScore = 0;
    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var rect = btn.getBoundingClientRect();
      var txt = normText(btn).toLowerCase();
      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      if (txt.indexOf('run settings') !== -1 || aria.indexOf('run settings') !== -1) continue;

      var isRunLabel = txt === 'run' || txt.indexOf('run ') === 0 || aria === 'run' || aria.indexOf('run prompt') !== -1;
      if (!isRunLabel) continue;

      var score = 50;
      if (rect.top > window.innerHeight * 0.65) score += 60;
      if (rect.right > window.innerWidth * 0.6) score += 40;
      if (score > bestScore) {
        bestScore = score;
        best = btn;
      }
    }

    if (!best) {
      return JSON.stringify({ ok: false, disabled: false, reason: 'Run button not found' });
    }
    var isDisabled = !!best.disabled || best.getAttribute('aria-disabled') === 'true' || best.classList.contains('disabled');
    if (isDisabled) {
      return JSON.stringify({ ok: false, disabled: true, reason: 'Run button is still disabled' });
    }
    var clicked = simulateClick(best);
    return JSON.stringify({ ok: clicked, disabled: false });
  }

  window.__FlowraTtsBot = {
    __version: 1,
    inspectClaudeState: inspectClaudeState,
    inspectAiStudioScreen: inspectAiStudioScreen,
    aiStudioClickRunSettings: aiStudioClickRunSettings,
    aiStudioClickModelSelectorCard: aiStudioClickModelSelectorCard,
    aiStudioSelectAudioCategory: aiStudioSelectAudioCategory,
    aiStudioSelectTtsModel: aiStudioSelectTtsModel,
    aiStudioClickCreateNewDialog: aiStudioClickCreateNewDialog,
    aiStudioPasteScript: aiStudioPasteScript,
    aiStudioClickRunButton: aiStudioClickRunButton
  };
})();
