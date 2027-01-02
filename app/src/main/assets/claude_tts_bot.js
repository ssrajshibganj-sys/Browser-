(function () {
  var BOT_VERSION = 12;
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
    if (rect.bottom < 0 || rect.top > window.innerHeight + 800) return false;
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

  var __colorCanvasCtx = null;
  function resolveCssColorRgba(colorStr) {
    if (!colorStr || colorStr === 'transparent' || colorStr === 'none') return null;
    // Fast path for standard rgb()/rgba()
    var m = colorStr.match(/^rgba?\(\s*(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)(?:\s*,\s*(\d*(?:\.\d+)?))?\s*\)$/i);
    if (m) {
      var aVal = m[4] !== undefined ? Math.round(parseFloat(m[4]) * 255) : 255;
      return { r: Math.round(parseFloat(m[1])), g: Math.round(parseFloat(m[2])), b: Math.round(parseFloat(m[3])), a: aVal };
    }
    // Universal path for modern CSS color spaces: oklch(), oklab(), hsl(), lab(), color(srgb ...), hex
    try {
      if (!__colorCanvasCtx) {
        var c = document.createElement('canvas');
        c.width = 1;
        c.height = 1;
        __colorCanvasCtx = c.getContext('2d', { willReadFrequently: true });
      }
      if (__colorCanvasCtx) {
        __colorCanvasCtx.clearRect(0, 0, 1, 1);
        __colorCanvasCtx.fillStyle = 'rgba(0,0,0,0)';
        __colorCanvasCtx.fillStyle = colorStr;
        __colorCanvasCtx.fillRect(0, 0, 1, 1);
        var d = __colorCanvasCtx.getImageData(0, 0, 1, 1).data;
        return { r: d[0], g: d[1], b: d[2], a: d[3] };
      }
    } catch (e) {}
    return null;
  }

  function parseRgb(colorStr) {
    return resolveCssColorRgba(colorStr);
  }

  function hasBlueAccentColor(colorStr) {
    var rgb = resolveCssColorRgba(colorStr);
    if (!rgb || rgb.a < 100) return false;
    return rgb.b >= 135 && rgb.b - rgb.r >= 25;
  }

  function isButtonDisabled(btn) {
    if (!btn) return true;
    if (
      !!btn.disabled ||
      btn.getAttribute('aria-disabled') === 'true' ||
      btn.classList.contains('disabled') ||
      btn.classList.contains('mat-mdc-button-disabled')
    ) {
      return true;
    }
    try {
      var st = window.getComputedStyle(btn);
      if (st.pointerEvents === 'none') return true;
      var op = parseFloat(st.opacity || '1');
      if (!isNaN(op) && op < 0.55) return true;
    } catch (e) {}
    return false;
  }

  function triggerReactOnClickIfPresent(el) {
    if (!el) return false;
    try {
      var keys = Object.keys(el);
      for (var i = 0; i < keys.length; i++) {
        if (keys[i].indexOf('__reactProps$') === 0) {
          var props = el[keys[i]];
          if (props && typeof props.onClick === 'function') {
            props.onClick({
              type: 'click',
              target: el,
              currentTarget: el,
              bubbles: true,
              cancelable: true,
              defaultPrevented: false,
              preventDefault: function () {},
              stopPropagation: function () {},
              persist: function () {},
              isDefaultPrevented: function () { return false; },
              isPropagationStopped: function () { return false; },
              nativeEvent: new MouseEvent('click', { bubbles: true, cancelable: true })
            });
            return true;
          }
        }
      }
    } catch (e) {}
    return false;
  }

  // Generic chunked large-payload transfer buffer so 80KB-500KB prompts/SRTs/images NEVER stall evaluateJavascript
  window.__flowraPayloadBuffers = window.__flowraPayloadBuffers || {};
  function payloadBufferReset(key) {
    window.__flowraPayloadBuffers[key || 'default'] = [];
    return JSON.stringify({ ok: true });
  }
  function payloadBufferAppend(key, chunk) {
    var k = key || 'default';
    if (!window.__flowraPayloadBuffers[k]) {
      window.__flowraPayloadBuffers[k] = [];
    }
    window.__flowraPayloadBuffers[k].push(chunk || '');
    return JSON.stringify({ ok: true, chunks: window.__flowraPayloadBuffers[k].length });
  }
  function payloadBufferConsume(key) {
    var k = key || 'default';
    var arr = window.__flowraPayloadBuffers[k];
    delete window.__flowraPayloadBuffers[k];
    return Array.isArray(arr) ? arr.join('') : '';
  }

  function findProseMirrorView(el) {
    if (!el) return null;
    try {
      if (el.pmViewDesc && el.pmViewDesc.view && el.pmViewDesc.view.state && typeof el.pmViewDesc.view.dispatch === 'function') {
        return el.pmViewDesc.view;
      }
      if (el.editor && el.editor.view && el.editor.view.state && typeof el.editor.view.dispatch === 'function') {
        return el.editor.view;
      }
      var cur = el.parentElement;
      var depth = 0;
      while (cur && depth < 5) {
        if (cur.pmViewDesc && cur.pmViewDesc.view && cur.pmViewDesc.view.state && typeof cur.pmViewDesc.view.dispatch === 'function') {
          return cur.pmViewDesc.view;
        }
        if (cur.editor && cur.editor.view && cur.editor.view.state && typeof cur.editor.view.dispatch === 'function') {
          return cur.editor.view;
        }
        cur = cur.parentElement;
        depth++;
      }
    } catch (e) {}
    return null;
  }

  function insertTextIntoProseMirror(inputEl, str) {
    if (!inputEl) return false;
    var expectedMin = Math.min(8, str.trim().length);

    // Method 1 (GOLD STANDARD for Claude TipTap/ProseMirror): Native EditorView transaction!
    // Atomically updates ProseMirror EditorState + React state for ANY text length (even 50,000+ chars)
    // WITHOUT triggering Claude's "PASTED" chip converter and WITHOUT desyncing React's empty check!
    var pmView = findProseMirrorView(inputEl);
    if (pmView) {
      try {
        var st = pmView.state;
        var docSize = st && st.doc && st.doc.content ? st.doc.content.size : 0;
        var tr = st.tr.insertText(str, 0, docSize);
        pmView.dispatch(tr);
        if (typeof pmView.focus === 'function') {
          try { pmView.focus(); } catch (e) {}
        }
        if (normText(inputEl).length >= expectedMin) {
          return true;
        }
      } catch (e) {}
    }

    // Method 2: Chunked document.execCommand('insertText') — flows cleanly through ProseMirror's
    // beforeinput/DOMObserver pipeline without hitting Claude's huge-paste "PASTED" chip converter!
    try {
      inputEl.focus({ preventScroll: true });
    } catch (e) {
      try { inputEl.focus(); } catch (err) {}
    }
    try {
      var sel = window.getSelection();
      var rng = document.createRange();
      rng.selectNodeContents(inputEl);
      sel.removeAllRanges();
      sel.addRange(rng);
      try { document.execCommand('delete', false, null); } catch (e) {}

      var chunkSize = 1500;
      var allChunksOk = true;
      for (var off = 0; off < str.length; off += chunkSize) {
        var part = str.slice(off, off + chunkSize);
        var chunkOk = false;
        try {
          chunkOk = document.execCommand('insertText', false, part);
        } catch (e) {}
        if (!chunkOk) {
          allChunksOk = false;
          break;
        }
      }
      if (allChunksOk && normText(inputEl).length >= expectedMin) {
        return true;
      }
    } catch (e) {}

    // Method 3: Build clean <p> nodes (ProseMirror's exact paragraph schema) + wake DOMObserver
    // with a real execCommand('insertText', false, ' ') at the end so ProseMirror syncs EditorState!
    try {
      while (inputEl.firstChild) {
        inputEl.removeChild(inputEl.firstChild);
      }
      var lines = str.split('\n');
      for (var li = 0; li < lines.length; li++) {
        var p = document.createElement('p');
        if (lines[li].length > 0) {
          p.textContent = lines[li];
        } else {
          p.appendChild(document.createElement('br'));
        }
        inputEl.appendChild(p);
      }
      var lastNode = inputEl.lastChild || inputEl;
      var selEnd = window.getSelection();
      var endRange = document.createRange();
      endRange.selectNodeContents(lastNode);
      endRange.collapse(false);
      selEnd.removeAllRanges();
      selEnd.addRange(endRange);
      try {
        document.execCommand('insertText', false, ' ');
      } catch (e) {}
      try {
        inputEl.dispatchEvent(new InputEvent('beforeinput', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: ' ' }));
      } catch (e) {}
      try {
        inputEl.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertText', data: ' ' }));
      } catch (e) {
        inputEl.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
      }
      return normText(inputEl).length >= expectedMin;
    } catch (e) {}

    return false;
  }

  function setNativeInputValue(inputEl, text) {
    if (!inputEl) return false;
    var str = text == null ? '' : String(text);
    try {
      inputEl.focus({ preventScroll: true });
    } catch (e) {
      try { inputEl.focus(); } catch (err) {}
    }

    var tag = (inputEl.tagName || '').toLowerCase();
    if (tag === 'textarea' || tag === 'input') {
      // CRITICAL for React controlled <textarea>/<input>: reset internal _valueTracker so React
      // recognizes the value changed and does NOT revert the field back to empty!
      var prevVal = inputEl.value;
      var proto = tag === 'textarea' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
      var desc = Object.getOwnPropertyDescriptor(proto, 'value');
      if (desc && desc.set) {
        desc.set.call(inputEl, str);
      } else {
        inputEl.value = str;
      }

      try {
        var tracker = inputEl._valueTracker;
        if (tracker && typeof tracker.setValue === 'function') {
          tracker.setValue(prevVal === str ? ('__flowra_prev_' + Date.now()) : (prevVal || ''));
        }
      } catch (e) {}

      // Dispatch lightweight events (NEVER stuff 90,000 chars into InputEvent.data which freezes Chromium!)
      try {
        var smallData = str.length <= 2048 ? str : null;
        inputEl.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertFromPaste', data: smallData }));
      } catch (e) {
        inputEl.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
      }
      inputEl.dispatchEvent(new Event('change', { bubbles: true, composed: true }));

      // Also fire React's synthetic onChange directly if present and value was somehow not synced
      try {
        var rKeys = Object.keys(inputEl);
        for (var rk = 0; rk < rKeys.length; rk++) {
          if (rKeys[rk].indexOf('__reactProps$') === 0) {
            var rProps = inputEl[rKeys[rk]];
            if (rProps && typeof rProps.onChange === 'function') {
              rProps.onChange({
                type: 'change',
                target: inputEl,
                currentTarget: inputEl,
                bubbles: true,
                preventDefault: function () {},
                stopPropagation: function () {},
                persist: function () {}
              });
            }
            break;
          }
        }
      } catch (e) {}
      return true;
    }

    if (
      inputEl.isContentEditable ||
      inputEl.getAttribute('contenteditable') === 'true' ||
      inputEl.getAttribute('contenteditable') === '' ||
      inputEl.getAttribute('role') === 'textbox'
    ) {
      var isProseMirror =
        (inputEl.classList && inputEl.classList.contains('ProseMirror')) ||
        !!findProseMirrorView(inputEl);
      if (isProseMirror) {
        var pmOk = insertTextIntoProseMirror(inputEl, str);
        try {
          var smallPmData = str.length <= 1024 ? str : null;
          inputEl.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertText', data: smallPmData }));
        } catch (e) {
          inputEl.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
        }
        inputEl.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
        if (pmOk) return true;
      }

      try {
        var selection = window.getSelection();
        var range = document.createRange();
        range.selectNodeContents(inputEl);
        selection.removeAllRanges();
        selection.addRange(range);

        // For non-ProseMirror contenteditable editors (e.g. Gemini), chunked insertText or ClipboardEvent
        var inserted = false;
        try {
          document.execCommand('selectAll', false, null);
          inserted = document.execCommand('insertText', false, str);
        } catch (e) {}

        if (!inserted || normText(inputEl).length < Math.min(8, str.trim().length)) {
          try {
            if (typeof DataTransfer !== 'undefined' && typeof ClipboardEvent !== 'undefined') {
              var dt = new DataTransfer();
              dt.setData('text/plain', str);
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

        if (normText(inputEl).length < Math.min(8, str.trim().length)) {
          inputEl.textContent = str;
        }

        try {
          var smallCeData = str.length <= 2048 ? str : null;
          inputEl.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertFromPaste', data: smallCeData }));
        } catch (e) {
          inputEl.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
        }
        inputEl.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
        return true;
      } catch (e) {
        inputEl.textContent = str;
        inputEl.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
        return true;
      }
    }
    return false;
  }

  // ===========================================================================
  // PART 1: CLAUDE.AI SCRIPT EXTRACTION & STREAMING MONITOR
  // ===========================================================================

  function isElementDisplayedNoViewport(el) {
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
      parseFloat(style.opacity || '1') === 0
    ) {
      return false;
    }
    var rect = el.getBoundingClientRect();
    return rect.width > 2 && rect.height > 2;
  }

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
      var list = Array.from(document.querySelectorAll(selectors[i])).filter(isElementDisplayedNoViewport);
      if (list.length > 0) {
        return list;
      }
    }
    var copyBtns = Array.from(document.querySelectorAll('button[aria-label*="Copy" i], button[data-testid*="copy" i]')).filter(isElementDisplayedNoViewport);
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
    var codeBlocks = Array.from(node.querySelectorAll('pre code')).filter(isElementDisplayedNoViewport);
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

  function makeClaudeSignature(str) {
    if (!str) return '';
    var s = str.replace(/\s+/g, ' ').trim();
    if (s.length <= 160) return s.length + ':' + s;
    return s.length + ':' + s.slice(0, 80) + '|' + s.slice(-80);
  }

  function extractFullClaudeMessageText(node) {
    if (!node) return '';
    var clone = node.cloneNode(true);
    var junk = clone.querySelectorAll('button, [role="toolbar"], svg, nav, footer, [data-testid*="action"]');
    for (var i = 0; i < junk.length; i++) {
      junk[i].remove();
    }
    return (clone.innerText || clone.textContent || '')
      .replace(/\u200b/g, '')
      .replace(/\n{3,}/g, '\n\n')
      .trim();
  }

  function inspectClaudeState() {
    var host = (window.location.hostname || '').toLowerCase();
    var isClaude = host.indexOf('claude.ai') !== -1;
    var streaming = isClaude ? isClaudeStreaming() : false;
    var nodes = isClaude ? getClaudeAssistantNodes() : [];
    var latestText = '';
    var fullMessageText = '';
    if (nodes.length > 0) {
      var lastNode = nodes[nodes.length - 1];
      latestText = cleanClaudeMessageText(lastNode);
      fullMessageText = extractFullClaudeMessageText(lastNode);
    }
    if (isClaude && latestText.length < 40) {
      var artifact = document.querySelector('[data-testid*="artifact"] pre, [class*="artifact"] .whitespace-pre-wrap, [class*="artifact"] article');
      if (artifact && isElementDisplayedNoViewport(artifact)) {
        var artText = (artifact.innerText || artifact.textContent || '').trim();
        if (artText.length > latestText.length) {
          latestText = artText;
        }
        if (artText.length > 0) {
          fullMessageText = fullMessageText ? (fullMessageText + '\n\n' + artText) : artText;
        }
      }
    }
    return JSON.stringify({
      isClaude: isClaude,
      isStreaming: streaming,
      hasResponse: latestText.length >= 20,
      messageCount: nodes.length,
      scriptLength: latestText.length,
      lastSignature: nodes.length + '#' + makeClaudeSignature(latestText),
      fullScript: latestText,
      fullMessageText: fullMessageText || latestText
    });
  }

  function findClaudePromptInput() {
    var selectors = [
      'div.ProseMirror[contenteditable="true"]',
      '[data-testid="chat-input"][contenteditable="true"]',
      '[data-testid="chat-input"]',
      'fieldset [contenteditable="true"]',
      '[contenteditable="true"][role="textbox"]',
      'textarea[placeholder*="Claude" i]',
      'textarea[placeholder*="Reply" i]',
      'textarea[placeholder*="How can I help" i]'
    ];
    for (var i = 0; i < selectors.length; i++) {
      var list = queryAllDeep(selectors[i]).filter(isInViewport);
      for (var j = 0; j < list.length; j++) {
        var r = list[j].getBoundingClientRect();
        if (r.width >= 100 && r.height >= 18) {
          return list[j];
        }
      }
    }
    return null;
  }

  function findClaudeComposerRoot(inputEl) {
    if (!inputEl) return document.body;
    var root = inputEl.closest('fieldset, form, [data-testid*="composer"], [class*="composer"]');
    if (root) return root;
    var cur = inputEl.parentElement;
    var depth = 0;
    while (cur && cur !== document.body && depth < 6) {
      var r = cur.getBoundingClientRect();
      if (r.width >= window.innerWidth * 0.6 && r.height >= 64 && r.height <= window.innerHeight * 0.55) {
        return cur;
      }
      cur = cur.parentElement;
      depth++;
    }
    return document.body;
  }

  function findClaudeUploadMenuOption() {
    var nodes = queryAllDeep('button, [role="menuitem"], [role="option"], [role="button"], label, li, div, span').filter(isInViewport);
    var best = null;
    var bestLen = 999;
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var txt = normText(el).toLowerCase();
      if (!txt || txt.length > 48) continue;
      if (
        txt === 'upload a file' ||
        txt === 'upload files' ||
        txt === 'upload file' ||
        txt === 'add files or photos' ||
        txt === 'add photos or files' ||
        txt === 'add files' ||
        txt === 'files and photos' ||
        txt === 'photos and files' ||
        txt === 'upload from device' ||
        txt === 'upload from computer' ||
        txt === 'choose file' ||
        txt === 'choose files' ||
        txt === 'add pdf' ||
        (txt.indexOf('upload') !== -1 && (txt.indexOf('file') !== -1 || txt.indexOf('device') !== -1 || txt.indexOf('pdf') !== -1 || txt.indexOf('doc') !== -1) && txt.length < 40) ||
        (txt.indexOf('add') !== -1 && txt.indexOf('file') !== -1 && txt.length < 36)
      ) {
        if (txt.length < bestLen) {
          bestLen = txt.length;
          best = el;
        }
      }
    }
    return best ? { target: findClickableAncestor(best, 80), labelEl: best } : null;
  }

  function findClaudeAttachButton(composerRoot) {
    var inputEl = findClaudePromptInput();
    var inputRect = inputEl ? inputEl.getBoundingClientRect() : null;
    var scope = composerRoot || document;
    var buttons = queryAllDeep('button, [role="button"]', scope).filter(isInViewport);
    if (buttons.length === 0) {
      buttons = queryAllDeep('button, [role="button"]').filter(isInViewport);
    }
    var best = null;
    var bestScore = 0;
    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var r = btn.getBoundingClientRect();
      if (r.width < 18 || r.width > 76 || r.height < 18 || r.height > 76) continue;
      if (r.left > window.innerWidth * 0.5) continue;
      // Ignore top navigation / sidebar toggle buttons at the top of the screen
      if (r.top < window.innerHeight * 0.16) continue;

      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var testId = (btn.getAttribute('data-testid') || '').toLowerCase();
      var txt = normText(btn).toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();

      if (
        aria.indexOf('sidebar') !== -1 ||
        aria.indexOf('navigation') !== -1 ||
        aria.indexOf('send') !== -1 ||
        aria.indexOf('voice') !== -1 ||
        aria.indexOf('mic') !== -1 ||
        aria.indexOf('model') !== -1 ||
        txt === 'chat'
      ) {
        continue;
      }

      var score = 0;
      if (
        aria.indexOf('upload') !== -1 ||
        aria.indexOf('attach') !== -1 ||
        aria.indexOf('add file') !== -1 ||
        aria.indexOf('add content') !== -1 ||
        aria.indexOf('file') !== -1 ||
        aria.indexOf('toggle menu') !== -1 ||
        aria.indexOf('open menu') !== -1
      ) {
        score += 150;
      }
      if (
        testId.indexOf('input-menu-plus') !== -1 ||
        testId.indexOf('input-menu') !== -1 ||
        testId.indexOf('upload') !== -1 ||
        testId.indexOf('attach') !== -1 ||
        testId.indexOf('file') !== -1 ||
        testId.indexOf('plus') !== -1
      ) {
        score += 170;
      }
      if (txt === '+' || html.indexOf('paperclip') !== -1 || html.indexOf('plus') !== -1) {
        score += 110;
      }
      // On claude.ai/new mobile, the '+' button sits at the far left of the composer toolbar right below the text input
      if (html.indexOf('<svg') !== -1 && txt.length === 0 && r.left <= 84) {
        score += 95;
      }
      if (inputRect && r.top >= inputRect.top - 12 && r.top <= inputRect.bottom + 90) {
        score += 65;
      }
      if (r.left <= 95 && r.top >= window.innerHeight * 0.25) {
        score += 40;
      }
      if (score > bestScore) {
        bestScore = score;
        best = btn;
      }
    }
    return best;
  }

  function isOrangeTerracottaColor(bgStr) {
    var rgb = resolveCssColorRgba(bgStr);
    if (!rgb || rgb.a < 110) return false;
    // Claude's signature orange/terracotta Send button (#c6613f, #d97757, #b85d3b, #ae5630, #cc785c, oklch/hsl/color(srgb) equivalents)
    return rgb.r >= 120 && rgb.g >= 35 && rgb.g <= 195 && rgb.b <= 145 && (rgb.r - rgb.b) >= 30;
  }

  function isTerracottaOrAccentColor(bgStr) {
    if (isOrangeTerracottaColor(bgStr)) return true;
    var rgb = resolveCssColorRgba(bgStr);
    if (!rgb || rgb.a < 145) return false;
    // High-contrast light/white button on dark theme
    if (rgb.r >= 200 && rgb.g >= 200 && rgb.b >= 200) return true;
    return false;
  }

  function inspectAccentColorDeep(el) {
    var result = { isOrange: false, isAccent: false, bg: '' };
    if (!el) return result;
    var nodesToCheck = [el];
    try {
      if (el.firstElementChild) nodesToCheck.push(el.firstElementChild);
      var inner = el.querySelectorAll ? el.querySelectorAll('div, span, svg') : [];
      for (var k = 0; k < Math.min(inner.length, 6); k++) {
        nodesToCheck.push(inner[k]);
      }
      // Also inspect a tight wrapper parentElement (<= 76x76) in case Claude styles the orange pill on a wrapper div
      var parent = el.parentElement;
      if (parent && parent !== document.body) {
        var pr = parent.getBoundingClientRect();
        if (pr.width >= 24 && pr.width <= 76 && pr.height >= 24 && pr.height <= 76) {
          nodesToCheck.push(parent);
        }
      }
    } catch (e) {}
    for (var i = 0; i < nodesToCheck.length; i++) {
      try {
        var st = window.getComputedStyle(nodesToCheck[i]);
        var bg = (st && st.backgroundColor) || '';
        if (isOrangeTerracottaColor(bg)) {
          return { isOrange: true, isAccent: true, bg: bg };
        }
        if (!result.isAccent && isTerracottaOrAccentColor(bg)) {
          result.isAccent = true;
          result.bg = bg;
        }
      } catch (e) {}
    }
    return result;
  }

  function isClaudeCandidateDisplayed(el) {
    if (!el || el.nodeType !== 1) return false;
    var style;
    try {
      style = window.getComputedStyle(el);
    } catch (e) {
      return false;
    }
    if (!style || style.display === 'none' || style.visibility === 'hidden') {
      return false;
    }
    var op = parseFloat(style.opacity || '1');
    if (!isNaN(op) && op <= 0.05) return false;
    var rect = el.getBoundingClientRect();
    return rect.width >= 18 && rect.height >= 18;
  }

  function isClaudeStopButton(btn) {
    if (!btn) return false;
    var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
    var title = (btn.getAttribute('title') || '').toLowerCase();
    var testId = (btn.getAttribute('data-testid') || '').toLowerCase();
    var txt = normText(btn).toLowerCase();
    return (
      aria.indexOf('stop') !== -1 ||
      title.indexOf('stop') !== -1 ||
      testId.indexOf('stop') !== -1 ||
      txt === 'stop' ||
      txt === 'stop generating'
    );
  }

  /**
   * Finds Claude's orange upward-arrow (↑) Send button ANYWHERE on screen (whether keyboard is open
   * or closed, whether disabled during upload or enabled, whether styled via oklch/rgb/parent wrapper,
   * OR positioned immediately to the right of the microphone / model bar inside the composer).
   */
  function findClaudeSendArrowButton(composerRoot) {
    var inputEl = findClaudePromptInput();
    var inputRect = inputEl ? inputEl.getBoundingClientRect() : null;
    // Include buttons even if temporarily pointer-events:none while PDF uploads, so caller distinguishes disabled vs missing!
    var allButtons = queryAllDeep('button, [role="button"]').filter(isClaudeCandidateDisplayed);

    // Pre-locate the microphone / voice button inside the composer so we know the exact Send button neighbor!
    var micRect = null;
    for (var m = 0; m < allButtons.length; m++) {
      var mb = allButtons[m];
      var ma = (mb.getAttribute('aria-label') || '').toLowerCase();
      var mt = (mb.getAttribute('title') || '').toLowerCase();
      var mid = (mb.getAttribute('data-testid') || '').toLowerCase();
      var mc = ma + ' ' + mt + ' ' + mid;
      if (mc.indexOf('mic') !== -1 || mc.indexOf('dictat') !== -1 || mc.indexOf('voice') !== -1 || mc.indexOf('record') !== -1) {
        var mr = mb.getBoundingClientRect();
        if (mr.top >= 60 && mr.width >= 18 && mr.width <= 76) {
          micRect = mr;
          break;
        }
      }
    }

    var best = null;
    var bestScore = 0;

    for (var i = 0; i < allButtons.length; i++) {
      var btn = allButtons[i];
      var r = btn.getBoundingClientRect();
      // Icon square/circle button size (typically 28x28 to 56x56 on mobile)
      if (r.width < 20 || r.width > 92 || r.height < 20 || r.height > 92) continue;
      // Ignore top navigation header (Share, Sidebar, etc.)
      if (r.top < 48) continue;

      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var title = (btn.getAttribute('title') || '').toLowerCase();
      var testId = (btn.getAttribute('data-testid') || '').toLowerCase();
      var txt = normText(btn).toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();
      var combined = aria + ' ' + title + ' ' + testId + ' ' + txt;

      // Hard exclusions: never match Stop, Mic, Voice, Attach, Close, Share, Copy, Model, Scroll-down
      if (
        combined.indexOf('stop') !== -1 ||
        combined.indexOf('attach') !== -1 ||
        combined.indexOf('upload') !== -1 ||
        combined.indexOf('microphone') !== -1 ||
        combined.indexOf('dictat') !== -1 ||
        combined.indexOf('record') !== -1 ||
        combined.indexOf('speech') !== -1 ||
        combined.indexOf('audio') !== -1 ||
        combined.indexOf('voice') !== -1 ||
        combined.indexOf('mic') !== -1 ||
        combined.indexOf('model') !== -1 ||
        combined.indexOf('style') !== -1 ||
        combined.indexOf('tool') !== -1 ||
        combined.indexOf('menu') !== -1 ||
        combined.indexOf('remove') !== -1 ||
        combined.indexOf('close') !== -1 ||
        combined.indexOf('delete') !== -1 ||
        combined.indexOf('share') !== -1 ||
        combined.indexOf('copy') !== -1 ||
        combined.indexOf('sidebar') !== -1 ||
        combined.indexOf('scroll') !== -1 ||
        combined.indexOf('feedback') !== -1 ||
        combined.indexOf('thumb') !== -1 ||
        combined.indexOf('retry') !== -1 ||
        combined.indexOf('edit') !== -1 ||
        combined.indexOf('plus') !== -1 ||
        combined.indexOf('toggle') !== -1 ||
        combined.indexOf('extended thinking') !== -1 ||
        combined.indexOf('search') !== -1
      ) {
        continue;
      }

      // Allow sr-only "Send message" / "Send prompt" / "Send" / "Submit" / "↑" / empty icon-only!
      var isAllowedText =
        txt.length === 0 ||
        txt === '↑' ||
        txt === 'send' ||
        txt === 'submit' ||
        txt.indexOf('send') !== -1 ||
        txt.indexOf('submit') !== -1;
      if (!isAllowedText) {
        continue;
      }

      var hasSvg = html.indexOf('<svg') !== -1;
      var colorInfo = inspectAccentColorDeep(btn);
      var isSquareIsh = Math.abs(r.width - r.height) <= 20;
      var inComposer = !!(composerRoot && composerRoot.contains(btn));
      var score = 0;

      // 1. PRIMARY SIGNAL: Claude's signature ORANGE/TERRACOTTA square button with an SVG icon!
      if (colorInfo.isOrange && hasSvg) {
        score += 480;
      } else if (colorInfo.isOrange) {
        score += 380;
      } else if (colorInfo.isAccent && hasSvg && isSquareIsh) {
        score += 200;
      }

      // 2. Semantic Send labels (aria-label="Send message", data-testid="send-button", sr-only "Send message")
      if (aria === 'send message' || aria === 'send' || aria.indexOf('send message') !== -1 || txt === 'send message') {
        score += 340;
      } else if (combined.indexOf('send') !== -1 || combined.indexOf('submit') !== -1) {
        score += 240;
      }
      if (btn.getAttribute('type') === 'submit') {
        score += 170;
      }

      // 3. POSITIONAL DETECTOR: Icon button sitting immediately to the right of the Mic button on the same row!
      if (
        micRect &&
        hasSvg &&
        isSquareIsh &&
        Math.abs(r.top - micRect.top) <= 26 &&
        r.left >= micRect.right - 6 &&
        r.left <= micRect.right + 96
      ) {
        score += 260;
      }

      // 4. Rightmost icon button inside composer toolbar row (below or beside the ProseMirror prompt box)
      if (hasSvg && isSquareIsh) {
        score += 55;
      }
      if (inComposer && hasSvg && isSquareIsh && r.right >= window.innerWidth - 72) {
        score += 150;
      } else if (r.right >= window.innerWidth - 68) {
        score += 85;
      } else if (r.right >= window.innerWidth * 0.62) {
        score += 35;
      }
      if (inputRect && r.top >= inputRect.top - 30 && r.top <= inputRect.bottom + 200) {
        score += 75;
      }
      if (inComposer) {
        score += 55;
      }
      if (!isButtonDisabled(btn)) {
        score += 30;
      }

      if (score > bestScore) {
        bestScore = score;
        best = btn;
      }
    }

    return bestScore >= 160 ? best : null;
  }

  function claudeInspectComposer(expectedPdfName) {
    var inputEl = findClaudePromptInput();
    var composerRoot = findClaudeComposerRoot(inputEl);
    var sendBtn = findClaudeSendArrowButton(composerRoot);
    var pdfLower = (expectedPdfName || '').toLowerCase();
    var hasAttachmentChip = false;
    var isUploading = false;

    // IMPORTANT: Never scan inputEl's own text for "uploading"/"extracting" because the user's
    // Claude Script prompt often contains words like "extracting concepts from PDF"!
    var nonInputComposerText = '';
    if (composerRoot) {
      var attNodes = queryAllDeep(
        '[data-testid*="file"], [data-testid*="attachment"], [data-testid*="thumbnail"], [data-testid*="document"], button[aria-label*="Remove" i]',
        composerRoot
      ).filter(isInViewport);
      for (var a = 0; a < attNodes.length; a++) {
        if (inputEl && (attNodes[a] === inputEl || inputEl.contains(attNodes[a]))) continue;
        hasAttachmentChip = true;
        nonInputComposerText += ' ' + normText(attNodes[a]).toLowerCase();
      }

      // Check progress/spinners ONLY outside the prompt textbox itself
      var spinners = queryAllDeep('[role="progressbar"], [aria-busy="true"], .animate-spin, [class*="spinner"]', composerRoot).filter(isInViewport);
      for (var s = 0; s < spinners.length; s++) {
        var sp = spinners[s];
        if (inputEl && (sp === inputEl || inputEl.contains(sp))) continue;
        var spRect = sp.getBoundingClientRect();
        if (spRect.width >= 8 && spRect.height >= 8) {
          isUploading = true;
          break;
        }
      }
      if (!isUploading && (nonInputComposerText.indexOf('uploading') !== -1 || nonInputComposerText.indexOf('processing') !== -1)) {
        isUploading = true;
      }

      if (!hasAttachmentChip) {
        var directChildren = composerRoot.children || [];
        for (var c = 0; c < directChildren.length; c++) {
          var ch = directChildren[c];
          if (inputEl && (ch === inputEl || ch.contains(inputEl))) continue;
          var ct = normText(ch).toLowerCase();
          if (
            (pdfLower && ct.indexOf(pdfLower.replace(/\.pdf$/i, '').slice(0, 14)) !== -1) ||
            ct.indexOf('.pdf') !== -1 ||
            ct.indexOf('pages') !== -1
          ) {
            hasAttachmentChip = true;
            break;
          }
        }
      }
    }

    var promptVal = inputEl
      ? ((inputEl.value !== undefined ? inputEl.value : (inputEl.innerText || inputEl.textContent || '')) || '').trim()
      : '';
    var sendDisabled = sendBtn ? isButtonDisabled(sendBtn) : true;
    var hasStopButton = false;
    try {
      var stopCandidates = queryAllDeep('button, [role="button"]', composerRoot || document).filter(isClaudeCandidateDisplayed);
      for (var st = 0; st < stopCandidates.length; st++) {
        if (isClaudeStopButton(stopCandidates[st])) {
          hasStopButton = true;
          break;
        }
      }
    } catch (e) {}

    // If Claude's Send button is actively ENABLED (not disabled), the attachment is ready even if a decorative spinner exists!
    if (sendBtn && !sendDisabled && promptVal.length > 0) {
      isUploading = false;
    }

    return JSON.stringify({
      hasInput: !!inputEl,
      promptLength: promptVal.length,
      hasAttachment: hasAttachmentChip,
      isUploading: isUploading,
      hasSendButton: !!sendBtn,
      sendEnabled: !!(sendBtn && !sendDisabled),
      hasStopButton: hasStopButton,
      isStreaming: isClaudeStreaming() || hasStopButton,
      pathname: (window.location && window.location.pathname) || ''
    });
  }

  function claudeTriggerFileUpload(skipDirectFileInput) {
    var inputEl = findClaudePromptInput();
    var composerRoot = findClaudeComposerRoot(inputEl);

    // 1. Prefer triggering Claude's native hidden <input type="file"> that accepts PDFs (unless skipped for user-gesture menu retry)
    if (!skipDirectFileInput) {
      var fileInputs = queryAllDeep('input[type="file"]', composerRoot);
      if (fileInputs.length === 0) {
        fileInputs = queryAllDeep('input[type="file"]');
      }
      var bestFi = null;
      for (var i = 0; i < fileInputs.length; i++) {
        var fi = fileInputs[i];
        if (fi.disabled) continue;
        var acc = (fi.getAttribute('accept') || '').toLowerCase();
        // Skip image-only inputs when uploading PDFs
        if (acc && acc.indexOf('image/') !== -1 && acc.indexOf('pdf') === -1 && acc.indexOf('*/*') === -1 && acc.indexOf('application/') === -1) {
          continue;
        }
        bestFi = fi;
        if (!acc || acc.indexOf('pdf') !== -1 || acc.indexOf('*/*') !== -1) {
          break;
        }
      }
      if (bestFi) {
        try {
          bestFi.click();
          return JSON.stringify({ ok: true, clickedFileInputDirectly: true });
        } catch (e) {}
      }
    }

    // 2. If upload menu is already open, report it
    if (findClaudeUploadMenuOption()) {
      return JSON.stringify({ ok: true, menuAlreadyOpen: true });
    }

    // 3. Otherwise click Claude's '+' Attach button (and return coords for native touch fallback)
    var attachBtn = findClaudeAttachButton(composerRoot);
    if (attachBtn) {
      var res = simulateSingleClick(attachBtn);
      return JSON.stringify({
        ok: res.clicked,
        clickedAttachButton: true,
        x: res.x,
        y: res.y,
        vw: res.vw,
        vh: res.vh
      });
    }

    return JSON.stringify({ ok: false, reason: 'Claude file upload input or attach button not found' });
  }

  function claudeClickUploadFileMenuItem() {
    var opt = findClaudeUploadMenuOption();
    if (opt) {
      var res = simulateSingleClick(opt.target, opt.labelEl);
      return JSON.stringify({
        ok: res.clicked,
        clickedMenuOption: true,
        x: res.x,
        y: res.y,
        vw: res.vw,
        vh: res.vh
      });
    }
    var fileInputs = queryAllDeep('input[type="file"]');
    for (var i = fileInputs.length - 1; i >= 0; i--) {
      var fi = fileInputs[i];
      if (fi.disabled) continue;
      var acc = (fi.getAttribute('accept') || '').toLowerCase();
      if (acc && acc.indexOf('image/') !== -1 && acc.indexOf('pdf') === -1 && acc.indexOf('*/*') === -1) continue;
      try {
        fi.click();
        return JSON.stringify({ ok: true, clickedFileInputDirectly: true });
      } catch (e) {}
    }
    return JSON.stringify({ ok: false, reason: 'Claude upload menu option not found yet' });
  }

  function claudeTypePrompt(promptText) {
    var box = findClaudePromptInput();
    if (!box) {
      return JSON.stringify({ ok: false, reason: 'Claude prompt box not found' });
    }
    var pt = getPointCoords(box, 0.4, 0.5);
    simulateSingleClick(box, box, 0.4, 0.5);
    var text = promptText || '';
    var ok = setNativeInputValue(box, text);
    var cur = ((box.value !== undefined ? box.value : (box.innerText || box.textContent || '')) || '').trim();
    var composerRoot = findClaudeComposerRoot(box);
    var sendBtn = findClaudeSendArrowButton(composerRoot);
    return JSON.stringify({
      ok: ok && cur.length >= Math.min(4, text.trim().length),
      textLength: cur.length,
      hasSendButton: !!sendBtn,
      sendEnabled: !!(sendBtn && !isButtonDisabled(sendBtn)),
      x: pt.x,
      y: pt.y,
      vw: pt.vw,
      vh: pt.vh
    });
  }

  function claudeTypePromptFromBuffer() {
    var text = payloadBufferConsume('claude_prompt');
    return claudeTypePrompt(text);
  }

  /**
   * Gently wakes ProseMirror/TipTap's EditorState if text is visible in the DOM
   * but Claude hasn't rendered/enabled the orange Send button yet.
   */
  function claudeWakeComposer() {
    var box = findClaudePromptInput();
    if (!box) return JSON.stringify({ ok: false });
    try {
      var pmView = findProseMirrorView(box);
      if (pmView && pmView.state && typeof pmView.dispatch === 'function') {
        var curText = (box.innerText || box.textContent || '').trim();
        var docText = (pmView.state.doc && pmView.state.doc.textContent) ? pmView.state.doc.textContent.trim() : '';
        if (curText.length > 0 && docText.length === 0) {
          pmView.dispatch(pmView.state.tr.insertText(curText, 0, pmView.state.doc.content.size));
        } else {
          var endPos = pmView.state.doc.content.size;
          pmView.dispatch(pmView.state.tr.insertText(' ', endPos, endPos));
        }
      } else {
        box.focus({ preventScroll: true });
        var sel = window.getSelection();
        var r = document.createRange();
        r.selectNodeContents(box);
        r.collapse(false);
        sel.removeAllRanges();
        sel.addRange(r);
        try { document.execCommand('insertText', false, ' '); } catch (e) {}
        try {
          box.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertText', data: ' ' }));
        } catch (e) {
          box.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
        }
      }
    } catch (e) {}
    var composerRoot = findClaudeComposerRoot(box);
    var sendBtn = findClaudeSendArrowButton(composerRoot);
    return JSON.stringify({
      ok: true,
      hasSendButton: !!sendBtn,
      sendEnabled: !!(sendBtn && !isButtonDisabled(sendBtn))
    });
  }

  function claudeBlurKeyboard() {
    try {
      if (document.activeElement && typeof document.activeElement.blur === 'function') {
        document.activeElement.blur();
      }
      var box = findClaudePromptInput();
      if (box && typeof box.blur === 'function') {
        box.blur();
      }
    } catch (e) {}
    return JSON.stringify({ ok: true });
  }

  /**
   * Measures FRESH post-blur coordinates of Claude's orange Send button WITHOUT clicking it,
   * so native Android MotionEvent taps hit the exact center even after the soft keyboard closes.
   */
  function claudeGetSendButtonCoords() {
    var inputEl = findClaudePromptInput();
    var composerRoot = findClaudeComposerRoot(inputEl);
    var btn = findClaudeSendArrowButton(composerRoot);
    if (!btn) {
      return JSON.stringify({ ok: false, isStop: isClaudeStreaming(), reason: 'Send button not found' });
    }
    if (isClaudeStopButton(btn)) {
      return JSON.stringify({ ok: false, isStop: true, reason: 'Stop button is visible (already streaming)' });
    }
    var r = btn.getBoundingClientRect();
    if (r.top < 4 || r.bottom > window.innerHeight - 4) {
      try {
        btn.scrollIntoView({ behavior: 'instant', block: 'nearest', inline: 'nearest' });
      } catch (e) {}
    }
    var colorInfo = inspectAccentColorDeep(btn);
    var pt = getPointCoords(btn);
    var disabled = isButtonDisabled(btn);
    return JSON.stringify({
      ok: !disabled,
      disabled: disabled,
      isStop: false,
      isOrange: colorInfo.isOrange,
      bg: colorInfo.bg,
      x: pt.x,
      y: pt.y,
      vw: pt.vw,
      vh: pt.vh,
      aria: (btn.getAttribute('aria-label') || normText(btn) || '').slice(0, 40)
    });
  }

  function claudeInspectSendDiagnostics() {
    var inputEl = findClaudePromptInput();
    var composerRoot = findClaudeComposerRoot(inputEl);
    var sendBtn = findClaudeSendArrowButton(composerRoot);
    var allBtns = queryAllDeep('button, [role="button"]', composerRoot || document).filter(isClaudeCandidateDisplayed);
    var colorInfo = sendBtn ? inspectAccentColorDeep(sendBtn) : { isOrange: false, bg: '' };
    var promptLen = inputEl
      ? ((inputEl.value !== undefined ? inputEl.value : (inputEl.innerText || inputEl.textContent || '')) || '').trim().length
      : 0;
    var sendDisabled = sendBtn ? isButtonDisabled(sendBtn) : true;
    var pt = sendBtn ? getPointCoords(sendBtn) : { x: 0, y: 0 };
    var summary =
      'promptLen=' + promptLen +
      ' btns=' + allBtns.length +
      ' sendFound=' + (!!sendBtn) +
      ' disabled=' + sendDisabled +
      ' orange=' + colorInfo.isOrange +
      ' pos=(' + Math.round(pt.x) + ',' + Math.round(pt.y) + ')' +
      ' stop=' + isClaudeStreaming() +
      ' path=' + ((window.location && window.location.pathname) || '');
    return JSON.stringify({ ok: true, summary: summary });
  }

  function claudeClickSendButton() {
    var inputEl = findClaudePromptInput();
    var composerRoot = findClaudeComposerRoot(inputEl);
    var btn = findClaudeSendArrowButton(composerRoot);
    if (!btn) {
      return JSON.stringify({ ok: false, disabled: false, reason: 'Claude orange Send arrow button not found' });
    }
    if (isClaudeStopButton(btn)) {
      return JSON.stringify({ ok: false, disabled: false, isStop: true, reason: 'Stop button already visible' });
    }
    var colorInfo = inspectAccentColorDeep(btn);
    var r = btn.getBoundingClientRect();
    if (r.top < 4 || r.bottom > window.innerHeight - 4) {
      try {
        btn.scrollIntoView({ behavior: 'instant', block: 'nearest', inline: 'nearest' });
      } catch (e) {}
    }
    if (isButtonDisabled(btn)) {
      var ptDisabled = getPointCoords(btn);
      return JSON.stringify({
        ok: false,
        disabled: true,
        isOrange: colorInfo.isOrange,
        bg: colorInfo.bg,
        x: ptDisabled.x,
        y: ptDisabled.y,
        vw: ptDisabled.vw,
        vh: ptDisabled.vh,
        reason: 'Claude Send button is still disabled (PDF may still be uploading)'
      });
    }

    // Dispatch click WITHOUT calling scrollIntoView('center') or blurring mid-click so coordinates stay rock-solid!
    var pt = getPointCoords(btn);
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
    var clicked = false;
    try {
      if (typeof PointerEvent !== 'undefined') {
        btn.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts)));
      }
      btn.dispatchEvent(new MouseEvent('mousedown', opts));
      if (typeof PointerEvent !== 'undefined') {
        btn.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts)));
      }
      btn.dispatchEvent(new MouseEvent('mouseup', opts));
      if (typeof btn.click === 'function') {
        btn.click();
      } else {
        btn.dispatchEvent(new MouseEvent('click', opts));
      }
      clicked = true;
    } catch (e) {
      try {
        btn.dispatchEvent(new MouseEvent('click', opts));
        clicked = true;
      } catch (err) {}
    }

    // If button didn't disable/disappear synchronously, also invoke React's own onClick and/or <form>.requestSubmit
    if (document.body.contains(btn) && !isButtonDisabled(btn) && !isClaudeStreaming()) {
      triggerReactOnClickIfPresent(btn);
    }
    if (document.body.contains(btn) && !isButtonDisabled(btn) && !isClaudeStreaming()) {
      try {
        var form = btn.form || (btn.closest && btn.closest('form'));
        if (form && typeof form.requestSubmit === 'function') {
          form.requestSubmit(btn.getAttribute('type') === 'submit' ? btn : undefined);
        }
      } catch (e) {}
    }

    return JSON.stringify({
      ok: clicked,
      disabled: false,
      isOrange: colorInfo.isOrange,
      bg: colorInfo.bg,
      x: pt.x,
      y: pt.y,
      vw: pt.vw,
      vh: pt.vh,
      aria: (btn.getAttribute('aria-label') || normText(btn) || '').slice(0, 40)
    });
  }

  function claudeSubmitWithEnter() {
    // Deprecated: kept as safe no-op export for compatibility — NEVER spam Enter/Backspace into Claude!
    return claudeClickSendButton();
  }

  // ===========================================================================
  // PART 2: GOOGLE AI STUDIO -> GEMINI 3.8 FLASH TTS + ALGENIB + FRIENDLY + PAUSE + DOWNLOAD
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
        if (ph2.indexOf('search') !== -1 || ph2.indexOf('voice style') !== -1) continue;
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

  function isSpeakerSettingsOpen() {
    var headings = queryAllDeep('h1, h2, h3, h4, div, span').filter(isInViewport);
    for (var i = 0; i < headings.length; i++) {
      var t = normText(headings[i]).toLowerCase();
      if (t === 'speaker settings') {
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

    if (!isAiStudio) {
      screen = 'NOT_AI_STUDIO';
    } else if (isSpeakerSettingsOpen()) {
      screen = 'SPEAKER_SETTINGS';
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
      if (rect.top < 0 || rect.top > 120 || rect.bottom > 140) continue;
      if (rect.width < 20 || rect.height < 20 || rect.width > 80 || rect.height > 80) continue;
      if (rect.left < window.innerWidth * 0.45) continue;

      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var title = (btn.getAttribute('title') || btn.getAttribute('mattooltip') || btn.getAttribute('data-test-id') || '').toLowerCase();
      var text = normText(btn).toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();
      var combined = aria + ' ' + title + ' ' + text + ' ' + html;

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

  function aiStudioClickModelSelectorCard() {
    if (isModelSelectionOpen()) {
      return JSON.stringify({ ok: true, alreadyOpen: true });
    }

    var headingEl = findRunSettingsHeading();
    if (!headingEl) {
      return JSON.stringify({ ok: false, reason: 'Run settings drawer is not open yet' });
    }

    var headerRect = headingEl.getBoundingClientRect();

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

    var best = null;
    var bestScore = -1;

    for (var i = 0; i < drawerNodes.length; i++) {
      var el = drawerNodes[i];
      var rect = el.getBoundingClientRect();

      if (rect.top < headerRect.bottom - 2) continue;
      if (rect.top > sysInstrTop - 10) continue;
      if (rect.bottom > sysInstrTop + 20) continue;
      if (rect.left < headerRect.left - 36) continue;
      if (rect.width < 130 || rect.height < 36 || rect.height > 260) continue;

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
      if (rect.height >= 55 && rect.height <= 215 && rect.width >= 180) {
        score += 30;
      }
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
      if (rect.top < 115) continue;

      var aria = (el.getAttribute('aria-label') || '').toLowerCase();
      if (aria.indexOf('copy') !== -1 || aria.indexOf('star') !== -1 || aria.indexOf('favorite') !== -1) {
        continue;
      }

      var area = rect.width * rect.height;
      if (area < 120) continue;
      var weightedArea = matchesExactTitle ? area * 0.1 : area;
      if (weightedArea < bestLabelArea) {
        bestLabelArea = weightedArea;
        bestLabel = el;
      }
    }

    if (!bestLabel) return null;

    var cardEl = findClickableAncestor(bestLabel, 320);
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

  function aiStudioSelectTtsModel(targetName, targetId) {
    var found = findTtsModelTarget(targetName, targetId);
    if (found) {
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
  // NEW STEP 7: Speaker 1 Voice -> "Algenib" (Speaker settings modal)
  // ---------------------------------------------------------------------------
  function findSpeaker1PillButton() {
    var nodes = queryAllDeep('button, [role="button"], div, span').filter(isInViewport);
    var best = null;
    var bestArea = Infinity;
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var txt = normText(el).toLowerCase();
      if (!txt || txt.length > 48) continue;
      if (txt.indexOf('speaker 1') === 0 || txt.indexOf('speaker 1 -') !== -1) {
        var rect = el.getBoundingClientRect();
        if (rect.top >= 70 && rect.top <= 420 && rect.height >= 20 && rect.height <= 68 && rect.width >= 60 && rect.width <= 320) {
          var area = rect.width * rect.height;
          if (area < bestArea) {
            bestArea = area;
            best = el;
          }
        }
      }
    }
    if (!best) return null;
    return { target: findClickableAncestor(best, 76), labelEl: best, text: normText(best) };
  }

  function aiStudioIsVoiceActive(targetVoice) {
    var vLower = (targetVoice || 'Algenib').toLowerCase();
    var pill = findSpeaker1PillButton();
    if (pill && pill.text.toLowerCase().indexOf(vLower) !== -1 && !isSpeakerSettingsOpen()) {
      return JSON.stringify({ ok: true, voice: pill.text, speakerSettingsOpen: false });
    }
    return JSON.stringify({
      ok: false,
      voice: pill ? pill.text : '',
      speakerSettingsOpen: isSpeakerSettingsOpen()
    });
  }

  function aiStudioOpenSpeakerSettings(targetVoice) {
    var vLower = (targetVoice || 'Algenib').toLowerCase();
    if (isSpeakerSettingsOpen()) {
      return JSON.stringify({ ok: true, alreadyOpen: true });
    }
    var pill = findSpeaker1PillButton();
    if (!pill) {
      return JSON.stringify({ ok: false, reason: 'Speaker 1 pill button not found' });
    }
    if (pill.text.toLowerCase().indexOf(vLower) !== -1) {
      return JSON.stringify({ ok: true, alreadySelected: true, voice: pill.text });
    }
    var res = simulateSingleClick(pill.target, pill.labelEl);
    return JSON.stringify({
      ok: res.clicked,
      x: res.x,
      y: res.y,
      vw: res.vw,
      vh: res.vh,
      matched: pill.text
    });
  }

  function isVoiceSelectedInSpeakerSettings(vLower) {
    var nodes = queryAllDeep('div, span, p').filter(isInViewport);
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var txt = normText(el).toLowerCase();
      var rect = el.getBoundingClientRect();
      if (rect.top >= 70 && rect.top <= 290 && txt.indexOf('current voice') !== -1 && txt.indexOf(vLower) !== -1) {
        return true;
      }
    }
    return false;
  }

  function aiStudioPickVoiceInSpeakerSettings(targetVoice) {
    var voiceName = targetVoice || 'Algenib';
    var vLower = voiceName.toLowerCase();

    if (!isSpeakerSettingsOpen()) {
      var pill = findSpeaker1PillButton();
      if (pill && pill.text.toLowerCase().indexOf(vLower) !== -1) {
        return JSON.stringify({ ok: true, voiceSelected: true, alreadyClosed: true });
      }
      return JSON.stringify({ ok: false, reason: 'Speaker settings modal is not open' });
    }

    if (isVoiceSelectedInSpeakerSettings(vLower)) {
      return JSON.stringify({ ok: true, voiceSelected: true });
    }

    // Search for the voice row in the list below the search bar (top > 240)
    var nodes = queryAllDeep('button, [role="button"], [role="option"], li, div, span, p').filter(isVisible);
    var bestRow = null;
    var bestArea = Infinity;
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var tag = (el.tagName || '').toLowerCase();
      if (tag === 'input' || tag === 'textarea') continue;
      var rect = el.getBoundingClientRect();
      if (rect.top < 260) continue; // Skip "Current voice" box and search box
      var txt = normText(el).toLowerCase();
      if (!txt || txt.length > 90) continue;
      if (txt.indexOf('current voice') !== -1) continue;
      if (txt === vLower || txt.indexOf(vLower + ' ') === 0 || (txt.indexOf(vLower) !== -1 && txt.indexOf('gravelly') !== -1)) {
        var area = rect.width * rect.height;
        if (area > 120 && area < bestArea) {
          bestArea = area;
          bestRow = el;
        }
      }
    }

    if (bestRow) {
      var clickTarget = findClickableAncestor(bestRow, 120);
      // Click safely on the LEFT side of the row (away from right-side Heart & Play icons!)
      var res = simulateSingleClick(clickTarget, bestRow, 0.25, 0.5);
      return JSON.stringify({
        ok: res.clicked,
        clickedRow: true,
        x: res.x,
        y: res.y,
        vw: res.vw,
        vh: res.vh,
        matched: normText(bestRow).slice(0, 50)
      });
    }

    // Type voiceName ("Algenib") into the Speaker settings search input
    var inputs = queryAllDeep('input').filter(isInViewport);
    for (var j = 0; j < inputs.length; j++) {
      var inp = inputs[j];
      var ir = inp.getBoundingClientRect();
      if (ir.top >= 140 && ir.top <= 420 && ir.width >= 100) {
        if ((inp.value || '').toLowerCase() !== vLower) {
          simulateSingleClick(inp);
          setNativeInputValue(inp, voiceName);
          return JSON.stringify({
            ok: false,
            typedSearch: true,
            reason: 'Typed ' + voiceName + ' in voice search box'
          });
        }
      }
    }

    return JSON.stringify({ ok: false, reason: 'Voice row ' + voiceName + ' not visible yet' });
  }

  function aiStudioIsVoicePickedInModal(targetVoice) {
    var vLower = (targetVoice || 'Algenib').toLowerCase();
    if (!isSpeakerSettingsOpen()) {
      var pill = findSpeaker1PillButton();
      return JSON.stringify({ ok: !!(pill && pill.text.toLowerCase().indexOf(vLower) !== -1) });
    }
    return JSON.stringify({ ok: isVoiceSelectedInSpeakerSettings(vLower) });
  }

  function aiStudioCloseSpeakerSettings() {
    if (!isSpeakerSettingsOpen()) {
      return JSON.stringify({ ok: true, alreadyClosed: true });
    }
    var buttons = queryAllDeep('button, [role="button"]').filter(isInViewport);
    var best = null;
    var bestScore = 0;
    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var rect = btn.getBoundingClientRect();
      if (rect.top > 150 || rect.left < window.innerWidth * 0.65) continue;
      if (rect.width > 72 || rect.height > 72) continue;
      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var txt = normText(btn).toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();
      var score = 0;
      if (aria.indexOf('close') !== -1 || txt === 'close' || txt === '✕' || txt === '×' || html.indexOf('close') !== -1) {
        score += 120;
      }
      if (rect.right >= window.innerWidth - 70) {
        score += 40;
      }
      if (score > bestScore) {
        bestScore = score;
        best = btn;
      }
    }
    if (best) {
      var res = simulateSingleClick(best);
      return JSON.stringify({ ok: res.clicked, x: res.x, y: res.y, vw: res.vw, vh: res.vh });
    }
    return JSON.stringify({ ok: false, reason: 'Speaker settings close (X) button not found' });
  }

  // ---------------------------------------------------------------------------
  // NEW STEP 8: Style -> "Friendly"
  // ---------------------------------------------------------------------------
  function isStyleDropdownOpen() {
    var styleInputs = queryAllDeep('input[placeholder*="voice style" i], textarea[placeholder*="voice style" i]').filter(isInViewport);
    if (styleInputs.length > 0) return true;
    var nodes = queryAllDeep('div, span, button, [role="option"], [role="menuitem"]').filter(isInViewport);
    var sawWhisper = false;
    var sawFriendly = false;
    for (var i = 0; i < nodes.length; i++) {
      var t = normText(nodes[i]).toLowerCase();
      if (t === 'whisper') sawWhisper = true;
      if (t === 'friendly') sawFriendly = true;
      if (sawWhisper && sawFriendly) return true;
    }
    return false;
  }

  function findStylePillButton(targetStyleLower) {
    var pill = findSpeaker1PillButton();
    var refTop = pill ? pill.labelEl.getBoundingClientRect().top : 140;
    var nodes = queryAllDeep('button, [role="button"], div, span').filter(isInViewport);
    var best = null;
    var bestScore = 0;
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var rect = el.getBoundingClientRect();
      if (rect.top < refTop - 40 || rect.top > refTop + 140) continue;
      if (rect.height < 20 || rect.height > 66 || rect.width < 48 || rect.width > 220) continue;
      var txt = normText(el).toLowerCase();
      if (!txt || txt.length > 36) continue;
      if (txt.indexOf('speaker 1') !== -1 || txt.indexOf('expression') !== -1) continue;
      var score = 0;
      if (txt === 'style' || txt.indexOf('style') === 0) score += 120;
      if (txt === targetStyleLower || txt.indexOf(targetStyleLower) === 0) score += 110;
      if (txt === 'whisper' || txt === 'narration' || txt === 'promote') score += 90;
      var tag = (el.tagName || '').toLowerCase();
      if (tag === 'button' || el.getAttribute('role') === 'button') score += 30;
      if (score > bestScore) {
        bestScore = score;
        best = el;
      }
    }
    if (!best) return null;
    return { target: findClickableAncestor(best, 72), labelEl: best, text: normText(best) };
  }

  function aiStudioIsStyleActive(targetStyle) {
    var sLower = (targetStyle || 'Friendly').toLowerCase();
    if (isStyleDropdownOpen()) {
      return JSON.stringify({ ok: false, dropdownOpen: true });
    }
    var pill = findStylePillButton(sLower);
    var active = !!(pill && pill.text.toLowerCase().indexOf(sLower) !== -1);
    return JSON.stringify({ ok: active, style: pill ? pill.text : '', dropdownOpen: false });
  }

  function aiStudioOpenStyleMenu(targetStyle) {
    var sLower = (targetStyle || 'Friendly').toLowerCase();
    if (isStyleDropdownOpen()) {
      return JSON.stringify({ ok: true, alreadyOpen: true });
    }
    var pill = findStylePillButton(sLower);
    if (!pill) {
      return JSON.stringify({ ok: false, reason: 'Style button not found' });
    }
    if (pill.text.toLowerCase().indexOf(sLower) !== -1) {
      return JSON.stringify({ ok: true, alreadySelected: true, style: pill.text });
    }
    var res = simulateSingleClick(pill.target, pill.labelEl);
    return JSON.stringify({ ok: res.clicked, x: res.x, y: res.y, vw: res.vw, vh: res.vh, matched: pill.text });
  }

  function aiStudioPickStyleOption(targetStyle) {
    var sLower = (targetStyle || 'Friendly').toLowerCase();
    if (!isStyleDropdownOpen()) {
      var pill = findStylePillButton(sLower);
      if (pill && pill.text.toLowerCase().indexOf(sLower) !== -1) {
        return JSON.stringify({ ok: true, alreadySelected: true });
      }
      return JSON.stringify({ ok: false, reason: 'Style dropdown is not open' });
    }

    var nodes = queryAllDeep('button, [role="option"], [role="menuitem"], li, div, span').filter(isInViewport);
    var best = null;
    var bestArea = Infinity;
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var tag = (el.tagName || '').toLowerCase();
      if (tag === 'input' || tag === 'textarea') continue;
      var txt = normText(el).toLowerCase();
      if (!txt || txt.length > 110) continue;
      if (txt === sLower || txt.indexOf(sLower + ' ') === 0) {
        var rect = el.getBoundingClientRect();
        if (rect.top < 160) continue; // Skip top pill
        var area = rect.width * rect.height;
        if (area > 120 && area < bestArea) {
          bestArea = area;
          best = el;
        }
      }
    }
    if (best) {
      var clickTarget = findClickableAncestor(best, 110);
      var res = simulateSingleClick(clickTarget, best);
      return JSON.stringify({ ok: res.clicked, x: res.x, y: res.y, vw: res.vw, vh: res.vh, matched: normText(best).slice(0, 50) });
    }
    return JSON.stringify({ ok: false, reason: 'Style option ' + targetStyle + ' not found' });
  }

  // ---------------------------------------------------------------------------
  // STEP 9 & 10: Paste script + Run button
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
      var html = (btn.innerHTML || '').toLowerCase();
      if (txt.indexOf('run settings') !== -1 || aria.indexOf('run settings') !== -1) continue;

      var hasSpinner =
        html.indexOf('mat-mdc-progress-spinner') !== -1 ||
        html.indexOf('progressbar') !== -1 ||
        html.indexOf('animate-spin') !== -1 ||
        html.indexOf('spinner') !== -1;

      var isStop =
        txt === 'stop' ||
        txt.indexOf('stop ') === 0 ||
        txt === 'cancel' ||
        txt === 'running' ||
        txt.indexOf('running') === 0 ||
        aria === 'stop' ||
        aria.indexOf('stop') === 0 ||
        aria.indexOf('stop generating') !== -1 ||
        aria.indexOf('cancel') !== -1 ||
        (rect.top > window.innerHeight * 0.72 && rect.right > window.innerWidth * 0.65 && (hasSpinner || html.indexOf('stop_circle') !== -1));

      var isRun =
        !isStop && (
          txt === 'run' ||
          txt.indexOf('run ') === 0 ||
          aria === 'run' ||
          aria.indexOf('run prompt') !== -1 ||
          aria.indexOf('run') === 0
        );
      if (!isRun && !isStop) continue;

      var score = 50;
      if (rect.top > window.innerHeight * 0.65) score += 70;
      if (rect.right > window.innerWidth * 0.55) score += 50;
      if (isStop) score += 20;
      if (score > bestScore) {
        bestScore = score;
        best = { btn: btn, isStop: isStop, txt: txt };
      }
    }
    return best;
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

  function parseMmSsToSeconds(txt) {
    if (!txt) return 0;
    var m = String(txt).trim().match(/^(\d{1,2}):(\d{2})$/);
    if (!m) return 0;
    return parseInt(m[1], 10) * 60 + parseInt(m[2], 10);
  }

  function getBottomPlayerDurationInfo() {
    var timeNodes = queryAllDeep('span, div, p').filter(isInViewport);
    var times = [];
    for (var t = 0; t < timeNodes.length; t++) {
      var tr = timeNodes[t].getBoundingClientRect();
      if (tr.top < window.innerHeight * 0.65) continue;
      var txt = normText(timeNodes[t]);
      if (/^\d{1,2}:\d{2}$/.test(txt)) {
        times.push({ txt: txt, secs: parseMmSsToSeconds(txt), left: tr.left });
      }
    }
    // Sort left-to-right: leftmost is current playback time (0:00), rightmost is total generated audio duration!
    times.sort(function (a, b) { return a.left - b.left; });
    if (times.length === 0) {
      return { totalText: '0:00', totalSeconds: 0, maxSeconds: 0 };
    }
    var rightmost = times[times.length - 1];
    var maxSec = 0;
    for (var k = 0; k < times.length; k++) {
      if (times[k].secs > maxSec) maxSec = times[k].secs;
    }
    return {
      totalText: rightmost.txt,
      totalSeconds: rightmost.secs,
      maxSeconds: maxSec
    };
  }

  // Snapshot existing <audio> srcs & blob store keys right BEFORE tapping Run so we NEVER
  // mistake a previous run's audio file for the new TTS generation!
  function aiStudioResetBeforeRun() {
    var oldAudioSrcs = {};
    var audioEls = queryAllDeep('audio');
    for (var i = 0; i < audioEls.length; i++) {
      var s = audioEls[i].currentSrc || audioEls[i].src || '';
      if (s) oldAudioSrcs[s] = true;
    }
    var oldBlobKeys = {};
    if (window.__flowraBlobStore) {
      var keys = Object.keys(window.__flowraBlobStore);
      for (var k = 0; k < keys.length; k++) {
        oldBlobKeys[keys[k]] = true;
      }
    }
    var dur = getBottomPlayerDurationInfo();
    window.__flowraAiStudioRunBaseline = {
      startedAt: Date.now(),
      oldAudioSrcs: oldAudioSrcs,
      oldBlobKeys: oldBlobKeys,
      baselineDurationText: dur.totalText,
      baselineDurationSec: dur.totalSeconds
    };
    return JSON.stringify({ ok: true, baselineDuration: dur.totalText });
  }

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

  // ---------------------------------------------------------------------------
  // NEW STEP 11 & 12: Auto-pause playing audio + wait for FULL TTS generation + click Download (↓)
  // ---------------------------------------------------------------------------
  function findBottomAudioButtons() {
    var buttons = queryAllDeep('button, [role="button"], a').filter(isInViewport);
    var playBtn = null;
    var pauseBtn = null;
    var downloadBtn = null;
    var bestDlScore = 0;

    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var rect = btn.getBoundingClientRect();
      // Bottom audio transport bar sits in the lowest 26% of the viewport
      if (rect.top < window.innerHeight * 0.68) continue;
      if (rect.left > window.innerWidth * 0.72) continue;

      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var title = (btn.getAttribute('title') || btn.getAttribute('mattooltip') || '').toLowerCase();
      var txt = normText(btn).toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();

      if (aria.indexOf('pause') !== -1 || title.indexOf('pause') !== -1 || txt === 'pause') {
        pauseBtn = btn;
      } else if (aria.indexOf('play') !== -1 || title.indexOf('play') !== -1 || txt === 'play_arrow' || txt === 'play') {
        playBtn = btn;
      }

      var dlScore = 0;
      if (aria.indexOf('download') !== -1 || title.indexOf('download') !== -1) dlScore += 200;
      if (txt === 'download' || txt === 'file_download' || txt === 'save_alt' || html.indexOf('download') !== -1) dlScore += 150;
      if (btn.hasAttribute('download')) dlScore += 160;
      if (rect.top >= window.innerHeight * 0.78 && rect.left < window.innerWidth * 0.40) dlScore += 45;
      if (dlScore > bestDlScore) {
        bestDlScore = dlScore;
        downloadBtn = btn;
      }
    }

    // Positional fallback matching AI Studio's bottom bar: [Play/Pause] [Download ↓] [ThumbsUp] [ThumbsDown]
    if (!downloadBtn && (playBtn || pauseBtn)) {
      var anchor = (playBtn || pauseBtn).getBoundingClientRect();
      var nearest = null;
      var nearestDx = 999;
      for (var j = 0; j < buttons.length; j++) {
        var b = buttons[j];
        if (b === playBtn || b === pauseBtn) continue;
        var r = b.getBoundingClientRect();
        if (Math.abs(r.top - anchor.top) < 30 && r.left >= anchor.right - 6 && r.left - anchor.right < 88) {
          var dx = r.left - anchor.right;
          if (dx < nearestDx) {
            nearestDx = dx;
            nearest = b;
          }
        }
      }
      downloadBtn = nearest;
    }

    return { playBtn: playBtn, pauseBtn: pauseBtn, downloadBtn: downloadBtn };
  }

  function aiStudioInspectAudioAndPause() {
    var baseline = window.__flowraAiStudioRunBaseline || { oldAudioSrcs: {}, oldBlobKeys: {}, baselineDurationSec: 0 };
    var didPause = false;
    var hasFreshAudio = false;
    var audioDurationSec = 0;

    var audioElements = queryAllDeep('audio');
    for (var i = 0; i < audioElements.length; i++) {
      var a = audioElements[i];
      if (!a.paused && !a.ended) {
        try {
          a.pause();
          a.muted = true;
          didPause = true;
        } catch (e) {}
      }
      var src = a.currentSrc || a.src || '';
      if (!src && a.querySelector) {
        var srcNode = a.querySelector('source');
        if (srcNode) src = srcNode.src || srcNode.getAttribute('src') || '';
      }
      var isNewSrc = !!(src && src.length > 10 && !baseline.oldAudioSrcs[src]);
      if (a.readyState >= 1 && isFinite(a.duration) && a.duration > 0.25) {
        audioDurationSec = Math.max(audioDurationSec, Math.round(a.duration));
      }
      if (isNewSrc && a.readyState >= 1 && isFinite(a.duration) && a.duration > 0.25) {
        hasFreshAudio = true;
      }
    }

    var bar = findBottomAudioButtons();
    if (bar.pauseBtn && !isButtonDisabled(bar.pauseBtn)) {
      simulateSingleClick(bar.pauseBtn);
      didPause = true;
    }

    var durInfo = getBottomPlayerDurationInfo();
    var effectiveDurSec = Math.max(durInfo.totalSeconds, durInfo.maxSeconds, audioDurationSec);
    var hasNonZeroDuration = effectiveDurSec > 0;

    // Detect if AI Studio is STILL generating (Stop button visible OR bottom spinner/progressbar active)
    var runInfo = findRunButtonInfo();
    var isGenerating = !!(runInfo && runInfo.isStop);
    if (!isGenerating) {
      var spinners = queryAllDeep('[role="progressbar"], mat-spinner, mat-progress-bar, .mat-mdc-progress-spinner').filter(isInViewport);
      for (var s = 0; s < spinners.length; s++) {
        var sr = spinners[s].getBoundingClientRect();
        if (sr.top > window.innerHeight * 0.55 && sr.width >= 10 && sr.height >= 4) {
          isGenerating = true;
          break;
        }
      }
    }

    var dlBtn = bar.downloadBtn;
    var dlEnabled = !!(dlBtn && !isButtonDisabled(dlBtn));

    // CRITICAL FIX: NEVER report downloadReady while generating OR while Download button is disabled OR while duration is 0:00!
    var dlReady = !isGenerating && dlEnabled && hasNonZeroDuration;
    var dlPt = dlBtn ? getPointCoords(dlBtn) : { x: 0, y: 0, vw: window.innerWidth || 1, vh: window.innerHeight || 1 };

    return JSON.stringify({
      pausedNow: didPause,
      isGenerating: isGenerating,
      hasNonZeroDuration: hasNonZeroDuration,
      durationText: durInfo.totalText,
      durationSeconds: effectiveDurSec,
      hasFreshAudio: hasFreshAudio,
      downloadReady: dlReady,
      downloadEnabled: dlEnabled,
      x: dlPt.x,
      y: dlPt.y,
      vw: dlPt.vw,
      vh: dlPt.vh
    });
  }

  function aiStudioClickDownloadAudio() {
    // 1. Check if a Download submenu item is already open (e.g. "Download WAV" / "Download audio")
    var menuItems = queryAllDeep('[role="menuitem"], [role="option"], button, a').filter(isInViewport);
    for (var m = 0; m < menuItems.length; m++) {
      var mt = normText(menuItems[m]).toLowerCase();
      if (mt === 'download wav' || mt === 'download audio' || mt === 'download mp3' || (mt.indexOf('download') === 0 && mt.indexOf('wav') !== -1)) {
        var mr = simulateSingleClick(menuItems[m]);
        return JSON.stringify({ ok: mr.clicked, clickedSubmenu: true, x: mr.x, y: mr.y, vw: mr.vw, vh: mr.vh });
      }
    }

    var bar = findBottomAudioButtons();
    var dlBtn = bar.downloadBtn;
    if (!dlBtn) {
      return JSON.stringify({ ok: false, reason: 'Bottom-left Download button not found' });
    }
    if (isButtonDisabled(dlBtn)) {
      return JSON.stringify({ ok: false, disabled: true, reason: 'Download button is still disabled' });
    }
    var res = simulateSingleClick(dlBtn);
    return JSON.stringify({ ok: res.clicked, x: res.x, y: res.y, vw: res.vw, vh: res.vh });
  }

  /**
   * Direct WAV/audio export fallback via window.StudioDownloadBridge — strictly exports ONLY a
   * FRESH post-Run <audio> element or post-Run cached audio Blob (never stale pre-Run blobs!).
   */
  function aiStudioDirectExportAudioBlob() {
    try {
      if (!window.StudioDownloadBridge) {
        return JSON.stringify({ ok: false, reason: 'StudioDownloadBridge unavailable' });
      }

      var baseline = window.__flowraAiStudioRunBaseline || { oldAudioSrcs: {}, oldBlobKeys: {} };
      var targetSrc = '';
      var cachedBlob = null;

      // Layer 1: Inspect live <audio> elements in DOM for a FRESH post-Run audio source
      var audioEls = queryAllDeep('audio');
      for (var i = audioEls.length - 1; i >= 0; i--) {
        var a = audioEls[i];
        var s = a.currentSrc || a.src || '';
        if (!s && a.querySelector) {
          var sn = a.querySelector('source');
          if (sn) s = sn.src || sn.getAttribute('src') || '';
        }
        if (s && !baseline.oldAudioSrcs[s] && (s.indexOf('blob:') === 0 || s.indexOf('data:audio') === 0 || s.indexOf('data:application/octet-stream') === 0 || s.indexOf('http') === 0)) {
          targetSrc = s;
          break;
        }
      }

      // Layer 2: Check window.__flowraBlobStore for the newest FRESH post-Run audio Blob
      if (!targetSrc && window.__flowraBlobStore) {
        var keys = Object.keys(window.__flowraBlobStore);
        for (var k = keys.length - 1; k >= 0; k--) {
          var keyUrl = keys[k];
          if (baseline.oldBlobKeys[keyUrl]) continue;
          var b = window.__flowraBlobStore[keyUrl];
          if (b && typeof b.size === 'number' && b.size > 4096) {
            var bt = (b.type || '').toLowerCase();
            if (bt.indexOf('audio/') === 0 || bt.indexOf('wav') !== -1 || bt.indexOf('mpeg') !== -1 || bt.indexOf('ogg') !== -1 || bt === '' || bt === 'application/octet-stream') {
              targetSrc = keyUrl;
              cachedBlob = b;
              break;
            }
          }
        }
      }

      if (!targetSrc && !cachedBlob) {
        return JSON.stringify({ ok: false, reason: 'No fresh post-Run audio blob found yet' });
      }

      var outFileName = 'ai_studio_tts_' + Date.now() + '.wav';
      var outMime = 'audio/wav';

      if (targetSrc.indexOf('data:') === 0) {
        window.StudioDownloadBridge.saveBase64DataToDestination(
          targetSrc,
          outFileName,
          outMime,
          'DOWNLOADS',
          '',
          ''
        );
        return JSON.stringify({ ok: true, mode: 'data_url', fileName: outFileName });
      }

      function streamBlobToBridge(blob, srcUrl) {
        if (!blob || !blob.size || blob.size < 128) return;
        var mime = blob.type && blob.type.indexOf('audio/') === 0 ? blob.type : outMime;
        var ext = mime.indexOf('mpeg') !== -1 ? '.mp3' : (mime.indexOf('ogg') !== -1 ? '.ogg' : '.wav');
        var fileName = 'ai_studio_tts_' + Date.now() + ext;
        var transferId = 'bot_tts_' + Date.now() + '_' + Math.floor(Math.random() * 100000);
        window.StudioDownloadBridge.startBlobTransfer(transferId, fileName, mime, 'DOWNLOADS', '', '');
        var chunkSize = 512 * 1024;
        var offset = 0;
        function pump() {
          if (offset >= blob.size) {
            window.StudioDownloadBridge.finishBlobTransfer(transferId, srcUrl || 'blob:ai-studio-tts');
            return;
          }
          var slice = blob.slice(offset, Math.min(offset + chunkSize, blob.size));
          offset += chunkSize;
          var reader = new FileReader();
          reader.onloadend = function () {
            if (reader.result) {
              window.StudioDownloadBridge.appendBlobChunk(transferId, reader.result);
              pump();
            } else {
              window.StudioDownloadBridge.finishBlobTransfer(transferId, srcUrl || 'blob:ai-studio-tts');
            }
          };
          reader.onerror = function () {
            window.StudioDownloadBridge.reportBlobTransferError(transferId, srcUrl || 'blob:ai-studio-tts', 'Chunk read failed');
          };
          reader.readAsDataURL(slice);
        }
        pump();
      }

      var storeBlob = cachedBlob || (window.__flowraBlobStore && window.__flowraBlobStore[targetSrc]) || null;
      if (storeBlob) {
        streamBlobToBridge(storeBlob, targetSrc);
        return JSON.stringify({ ok: true, mode: 'cached_blob', size: storeBlob.size });
      }

      fetch(targetSrc)
        .then(function (resp) { return resp.blob(); })
        .then(function (blob) { streamBlobToBridge(blob, targetSrc); })
        .catch(function () {
          try {
            var xhr = new XMLHttpRequest();
            xhr.open('GET', targetSrc, true);
            xhr.responseType = 'blob';
            xhr.onload = function () {
              if (xhr.response) streamBlobToBridge(xhr.response, targetSrc);
            };
            xhr.send();
          } catch (e2) {}
        });

      return JSON.stringify({ ok: true, mode: 'fetch_blob', srcPreview: targetSrc.slice(0, 60) });
    } catch (e) {
      return JSON.stringify({ ok: false, reason: String(e) });
    }
  }

  // ===========================================================================
  // PART 3: GOOGLE GEMINI WEB APP (gemini.google.com) -> "Srt file" -> UPLOAD -> JSON COPY
  // ===========================================================================

  function isGeminiSidebarOpen() {
    var nodes = queryAllDeep('a, button, div, span').filter(isInViewport);
    var sawNewChat = false;
    var sawLibraryOrNotebooks = false;
    for (var i = 0; i < nodes.length; i++) {
      var rect = nodes[i].getBoundingClientRect();
      if (rect.left > window.innerWidth * 0.7) continue;
      var t = normText(nodes[i]).toLowerCase();
      if (t === 'new chat') sawNewChat = true;
      if (t === 'library' || t === 'notebooks' || t === 'scheduled' || t === 'new notebook') sawLibraryOrNotebooks = true;
      if (sawNewChat && sawLibraryOrNotebooks) return true;
    }
    return false;
  }

  function geminiInspectScreen() {
    var host = (window.location.hostname || '').toLowerCase();
    var isGemini = host.indexOf('gemini.google.com') !== -1;
    var sidebarOpen = isGemini ? isGeminiSidebarOpen() : false;
    return JSON.stringify({
      isGemini: isGemini,
      url: window.location.href,
      sidebarOpen: sidebarOpen
    });
  }

  function geminiClickSidebarMenu() {
    if (isGeminiSidebarOpen()) {
      return JSON.stringify({ ok: true, alreadyOpen: true });
    }
    var buttons = queryAllDeep('button, [role="button"], a').filter(isInViewport);
    var best = null;
    var bestScore = 0;
    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var rect = btn.getBoundingClientRect();
      if (rect.top < 0 || rect.top > 120 || rect.left > 100) continue;
      if (rect.width < 18 || rect.width > 76 || rect.height < 18 || rect.height > 76) continue;
      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var txt = normText(btn).toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();
      var score = 0;
      if (aria.indexOf('main menu') !== -1 || aria.indexOf('navigation') !== -1 || aria.indexOf('sidebar') !== -1 || aria.indexOf('menu') !== -1) {
        score += 140;
      }
      if (txt === 'menu' || html.indexOf('menu') !== -1) score += 90;
      if (rect.left <= 64) score += 60;
      if (score > bestScore) {
        bestScore = score;
        best = btn;
      }
    }
    if (best) {
      var res = simulateSingleClick(best);
      return JSON.stringify({ ok: res.clicked, x: res.x, y: res.y, vw: res.vw, vh: res.vh });
    }
    return JSON.stringify({ ok: false, reason: 'Gemini top-left menu button not found' });
  }

  function geminiClickPinnedChat(chatName) {
    var targetLower = (chatName || 'Srt file').toLowerCase().trim();
    var nodes = queryAllDeep('a, button, [role="button"], [role="listitem"], div, span').filter(isInViewport);
    var best = null;
    var bestScore = 0;
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var rect = el.getBoundingClientRect();
      if (rect.left > window.innerWidth * 0.78 || rect.top < 150) continue;
      var txt = normText(el).toLowerCase();
      if (!txt || txt.length > 60) continue;
      var score = 0;
      if (txt === targetLower) score += 150;
      else if (txt.indexOf(targetLower) === 0) score += 110;
      else if (txt.indexOf(targetLower) !== -1) score += 70;
      else continue;

      // Prefer tighter clickable label/item
      if (rect.height >= 20 && rect.height <= 64) score += 40;
      if (score > bestScore) {
        bestScore = score;
        best = el;
      }
    }
    if (best) {
      var clickTarget = findClickableAncestor(best, 76);
      var res = simulateSingleClick(clickTarget, best, 0.35, 0.5);
      return JSON.stringify({ ok: res.clicked, x: res.x, y: res.y, vw: res.vw, vh: res.vh, matched: normText(best) });
    }
    return JSON.stringify({ ok: false, reason: 'Pinned chat "' + chatName + '" not found in sidebar' });
  }

  function findGeminiUploadFilesOption() {
    var nodes = queryAllDeep('button, [role="menuitem"], [role="option"], [role="button"], li, div, span').filter(isInViewport);
    var best = null;
    var bestLen = 999;
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var txt = normText(el).toLowerCase();
      if (
        txt === 'upload files' ||
        txt === 'upload file' ||
        txt === 'upload from device' ||
        txt === 'upload audio' ||
        (txt.indexOf('upload file') !== -1 && txt.length < 36)
      ) {
        if (txt.length < bestLen) {
          bestLen = txt.length;
          best = el;
        }
      }
    }
    return best ? { target: findClickableAncestor(best, 80), labelEl: best } : null;
  }

  function geminiClickPlusButton() {
    if (findGeminiUploadFilesOption()) {
      return JSON.stringify({ ok: true, menuAlreadyOpen: true });
    }
    var buttons = queryAllDeep('button, [role="button"]').filter(isInViewport);
    var best = null;
    var bestScore = 0;
    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var rect = btn.getBoundingClientRect();
      if (rect.top < window.innerHeight * 0.40 || rect.left > window.innerWidth * 0.35) continue;
      if (rect.width > 76 || rect.height > 76) continue;
      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var txt = normText(btn).toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();
      var score = 0;
      if (aria.indexOf('upload') !== -1 || aria.indexOf('add file') !== -1 || aria.indexOf('attach') !== -1 || aria.indexOf('open upload') !== -1) {
        score += 150;
      }
      if (txt === '+' || txt === 'add' || html.indexOf('add') !== -1 || html.indexOf('plus') !== -1) {
        score += 100;
      }
      if (rect.left <= 95 && rect.top >= window.innerHeight * 0.50) {
        score += 50;
      }
      if (score > bestScore) {
        bestScore = score;
        best = btn;
      }
    }
    if (best) {
      var res = simulateSingleClick(best);
      return JSON.stringify({ ok: res.clicked, x: res.x, y: res.y, vw: res.vw, vh: res.vh });
    }
    return JSON.stringify({ ok: false, reason: 'Gemini + upload button not found' });
  }

  function geminiClickUploadFilesItem() {
    var opt = findGeminiUploadFilesOption();
    if (opt) {
      var res = simulateSingleClick(opt.target, opt.labelEl);
      return JSON.stringify({ ok: res.clicked, clickedMenuOption: true, x: res.x, y: res.y, vw: res.vw, vh: res.vh });
    }
    // Fallback: directly trigger any hidden <input type="file"> on Gemini page
    var fileInputs = queryAllDeep('input[type="file"]');
    if (fileInputs.length > 0) {
      try {
        fileInputs[fileInputs.length - 1].click();
        return JSON.stringify({ ok: true, clickedFileInputDirectly: true });
      } catch (e) {}
    }
    return JSON.stringify({ ok: false, reason: 'Upload files menu option not visible yet' });
  }

  function findGeminiPromptInput() {
    var selectors = [
      'rich-textarea [contenteditable="true"]',
      '.ql-editor[contenteditable="true"]',
      '[contenteditable="true"][role="textbox"]',
      'textarea[placeholder*="Ask" i]',
      'textarea[aria-label*="prompt" i]'
    ];
    for (var i = 0; i < selectors.length; i++) {
      var list = queryAllDeep(selectors[i]).filter(isInViewport);
      for (var j = 0; j < list.length; j++) {
        var r = list[j].getBoundingClientRect();
        if (r.top > window.innerHeight * 0.35 && r.width > 100) {
          return list[j];
        }
      }
    }
    return null;
  }

  function geminiTypePrompt(promptText) {
    var box = findGeminiPromptInput();
    if (!box) {
      return JSON.stringify({ ok: false, reason: 'Gemini prompt box not found' });
    }
    var pt = getPointCoords(box, 0.4, 0.5);
    simulateSingleClick(box, box, 0.4, 0.5);
    var ok = setNativeInputValue(box, promptText || 'Do same as before');
    var cur = normText(box);
    return JSON.stringify({
      ok: ok && cur.length > 0,
      textLength: cur.length,
      x: pt.x,
      y: pt.y,
      vw: pt.vw,
      vh: pt.vh
    });
  }

  function geminiClickSendButton() {
    var buttons = queryAllDeep('button, [role="button"]').filter(isInViewport);
    var best = null;
    var bestScore = 0;
    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var rect = btn.getBoundingClientRect();
      if (rect.top < window.innerHeight * 0.35 || rect.right < window.innerWidth * 0.65) continue;
      if (rect.width > 76 || rect.height > 76) continue;
      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var txt = normText(btn).toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();
      if (aria.indexOf('microphone') !== -1 || aria.indexOf('voice') !== -1 || aria.indexOf('stop') !== -1) continue;
      var score = 0;
      if (aria.indexOf('send') !== -1 || aria.indexOf('submit') !== -1) score += 150;
      if (txt === 'send' || html.indexOf('send') !== -1) score += 110;
      if (score > bestScore) {
        bestScore = score;
        best = btn;
      }
    }
    if (!best) {
      return JSON.stringify({ ok: false, disabled: false, reason: 'Gemini Send button not found' });
    }
    if (isButtonDisabled(best)) {
      return JSON.stringify({ ok: false, disabled: true, reason: 'Gemini Send button is still disabled (file may still be uploading)' });
    }
    var res = simulateSingleClick(best);
    return JSON.stringify({ ok: res.clicked, disabled: false, x: res.x, y: res.y, vw: res.vw, vh: res.vh });
  }

  function isDisplayedInDom(el) {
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
      parseFloat(style.opacity || '1') === 0
    ) {
      return false;
    }
    var rect = el.getBoundingClientRect();
    return rect.width > 2 && rect.height > 2;
  }

  function scrollGeminiChatToBottom() {
    try {
      var candidates = queryAllDeep('infinite-scroller, .chat-history, [class*="chat-history"], [class*="conversation-container"], main');
      var bestScroller = null;
      var bestScrollable = 0;
      for (var i = 0; i < candidates.length; i++) {
        var el = candidates[i];
        var diff = (el.scrollHeight || 0) - (el.clientHeight || 0);
        if (diff > 60 && diff > bestScrollable) {
          var st = window.getComputedStyle(el);
          if (st && (st.overflowY === 'auto' || st.overflowY === 'scroll' || st.overflowY === 'overlay' || el.tagName.toLowerCase() === 'infinite-scroller')) {
            bestScrollable = diff;
            bestScroller = el;
          }
        }
      }
      if (bestScroller) {
        bestScroller.scrollTop = bestScroller.scrollHeight;
      } else {
        window.scrollTo(0, document.body.scrollHeight);
      }
      return true;
    } catch (e) {
      return false;
    }
  }

  function findGeminiFileOpenButtons() {
    var all = queryAllDeep('button, [role="button"], immersive-entry-chip, [class*="immersive-entry-chip"], [class*="artifact-card"], [data-test-id*="artifact"]').filter(isDisplayedInDom);
    var results = [];
    var seenBtns = new Set();

    for (var i = 0; i < all.length; i++) {
      var btn = all[i];
      var tag = (btn.tagName || '').toLowerCase();
      var txt = normText(btn).toLowerCase();
      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var r = btn.getBoundingClientRect();

      // Skip top navbar buttons and sidebar items
      if (r.width < 28 || r.height < 18) continue;

      var isExplicitOpenBtn =
        (txt === 'open' ||
          txt === 'view' ||
          txt === 'open_in_new open' ||
          txt === 'open canvas' ||
          (/^(open_in_new|article|code|description|draft)\s+open$/.test(txt)) ||
          (aria.indexOf('open') !== -1 && (aria.indexOf('canvas') !== -1 || aria.indexOf('code') !== -1 || aria.indexOf('file') !== -1 || aria.indexOf('document') !== -1 || aria.indexOf('word_timing') !== -1 || aria.indexOf('srt') !== -1 || aria.indexOf('json') !== -1))) &&
        r.width <= 190 &&
        r.height <= 74;

      var isChipCard =
        (tag === 'immersive-entry-chip' ||
          (btn.className || '').toString().toLowerCase().indexOf('immersive-entry-chip') !== -1 ||
          (btn.className || '').toString().toLowerCase().indexOf('artifact-card') !== -1) &&
        r.width >= 120 &&
        r.height >= 36 &&
        r.height <= 220;

      if (!isExplicitOpenBtn && !isChipCard) continue;

      // Avoid matching sidebar / menu / settings buttons
      if (txt.indexOf('open menu') !== -1 || aria.indexOf('menu') !== -1 || aria.indexOf('sidebar') !== -1 || aria.indexOf('new tab') !== -1 || aria.indexOf('settings') !== -1) {
        continue;
      }

      var clickTarget = btn;
      if (isChipCard) {
        var innerOpen = btn.querySelector ? btn.querySelector('button, [role="button"]') : null;
        if (innerOpen && isDisplayedInDom(innerOpen)) {
          clickTarget = innerOpen;
        }
      }
      if (seenBtns.has(clickTarget)) continue;

      var card = clickTarget.closest('immersive-entry-chip, [class*="immersive"], [class*="artifact"], [class*="code-block"], mat-card, section, article, div') || clickTarget.parentElement;
      // Walk up slightly if immediate wrapper only contains the word "Open"
      if (card && normText(card).length < 14 && card.parentElement) {
        card = card.parentElement;
      }
      var cardTxt = card ? normText(card) : normText(clickTarget);
      var cardLower = cardTxt.toLowerCase();

      if (
        isChipCard ||
        cardLower.indexOf('json') !== -1 ||
        cardLower.indexOf('word_timing') !== -1 ||
        cardLower.indexOf('wor') !== -1 ||
        cardLower.indexOf('srt') !== -1 ||
        cardLower.indexOf('timing') !== -1 ||
        cardLower.indexOf('subtitle') !== -1 ||
        cardLower.indexOf('code') !== -1 ||
        cardLower.indexOf('canvas') !== -1 ||
        cardLower.indexOf('open') !== -1
      ) {
        seenBtns.add(clickTarget);
        results.push({
          btn: clickTarget,
          docTop: Math.round(r.top + window.scrollY),
          cardTxt: cardTxt.slice(0, 120)
        });
      }
    }

    results.sort(function (a, b) { return a.docTop - b.docTop; });
    return results;
  }

  function findGeminiResponseTurns() {
    var primary = queryAllDeep('model-response, .response-container, [data-test-id*="model-response"]').filter(isDisplayedInDom);
    if (primary.length === 0) {
      primary = queryAllDeep('message-content, .model-response-text').filter(isDisplayedInDom);
    }
    // Deduplicate nested containers so each assistant turn is counted once
    var topLevel = [];
    for (var i = 0; i < primary.length; i++) {
      var el = primary[i];
      var nested = false;
      for (var j = 0; j < primary.length; j++) {
        if (i !== j && primary[j].contains(el)) {
          nested = true;
          break;
        }
      }
      if (!nested) topLevel.push(el);
    }
    return topLevel;
  }

  function hasTurnCompletedActionBar(turnEl) {
    if (!turnEl) return false;
    var root = turnEl.parentElement || turnEl;
    var btns = queryAllDeep('button, [role="button"]', root).filter(isDisplayedInDom);
    var hits = 0;
    for (var i = 0; i < btns.length; i++) {
      var aria = (btns[i].getAttribute('aria-label') || '').toLowerCase();
      var tooltip = (btns[i].getAttribute('mattooltip') || btns[i].getAttribute('title') || '').toLowerCase();
      var combined = aria + ' ' + tooltip;
      if (
        combined.indexOf('good response') !== -1 ||
        combined.indexOf('bad response') !== -1 ||
        combined.indexOf('thumbs up') !== -1 ||
        combined.indexOf('thumb_up') !== -1 ||
        combined.indexOf('copy response') !== -1 ||
        combined.indexOf('share & export') !== -1 ||
        combined.indexOf('share and export') !== -1 ||
        combined.indexOf('modify response') !== -1 ||
        combined.indexOf('more options') !== -1 ||
        combined.indexOf('redo') !== -1 ||
        combined.indexOf('listen') !== -1
      ) {
        hits++;
      }
    }
    return hits >= 2;
  }

  function findGeminiInlineCodeBlocks() {
    var nodes = queryAllDeep('pre code, pre, code-block .code-block-decoration + div, code-block pre, .code-container pre').filter(isDisplayedInDom);
    var results = [];
    var seen = new Set();
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (el.closest && el.closest('.cm-editor, [class*="immersive-editor"]')) continue;
      if (seen.has(el)) continue;
      var txt = (el.innerText || el.textContent || '').trim();
      if (txt.length < 30) continue;
      var looksLikeTimingOrSrt =
        txt.indexOf('-->') !== -1 ||
        txt.indexOf('"start"') !== -1 ||
        txt.indexOf('"end"') !== -1 ||
        txt.indexOf('"word"') !== -1 ||
        txt.indexOf('"words"') !== -1 ||
        txt.indexOf('"text"') !== -1 ||
        txt.indexOf('[') === 0 ||
        txt.indexOf('{') === 0;
      if (!looksLikeTimingOrSrt) continue;
      seen.add(el);
      var r = el.getBoundingClientRect();
      results.push({
        el: el,
        text: txt,
        docTop: Math.round(r.top + window.scrollY)
      });
    }
    results.sort(function (a, b) { return a.docTop - b.docTop; });
    return results;
  }

  function detectComposerStopAndIdle() {
    var buttons = queryAllDeep('button, [role="button"]').filter(isInViewport);
    var hasActiveStopBtn = false;
    var hasComposerIdleBtn = false;

    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      if (isButtonDisabled(btn)) continue;
      var r = btn.getBoundingClientRect();
      // Gemini's Stop / Send / Mic button always sits in the bottom-right composer zone
      if (r.top < window.innerHeight * 0.45 || r.right < window.innerWidth * 0.55) continue;
      if (r.width > 88 || r.height > 88) continue;

      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var tooltip = (btn.getAttribute('mattooltip') || btn.getAttribute('title') || '').toLowerCase();
      var txt = normText(btn).toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();
      var combined = aria + ' ' + tooltip + ' ' + txt;

      if (
        combined.indexOf('stop response') !== -1 ||
        combined.indexOf('stop generating') !== -1 ||
        aria === 'stop' ||
        tooltip === 'stop' ||
        txt === 'stop' ||
        (html.indexOf('stop-icon') !== -1 && combined.indexOf('send') === -1)
      ) {
        hasActiveStopBtn = true;
      } else if (
        combined.indexOf('microphone') !== -1 ||
        combined.indexOf('use microphone') !== -1 ||
        combined.indexOf('send message') !== -1 ||
        combined.indexOf('submit') !== -1 ||
        combined.indexOf('live') !== -1 ||
        aria === 'send'
      ) {
        hasComposerIdleBtn = true;
      }
    }

    return {
      hasActiveStopBtn: hasActiveStopBtn,
      hasComposerIdleBtn: hasComposerIdleBtn
    };
  }

  function isGeminiGenerating(latestTurn, latestTurnHasActionBar) {
    var composer = detectComposerStopAndIdle();
    if (composer.hasActiveStopBtn) {
      return true;
    }

    // If composer shows Mic/Send AND latest turn already has its completed action bar, generation is definitely done
    if (composer.hasComposerIdleBtn && latestTurnHasActionBar) {
      return false;
    }

    // Check active progress/spinner inside the latest turn only
    if (latestTurn && !latestTurnHasActionBar) {
      var spinners = queryAllDeep('mat-progress-bar, mat-spinner, [role="progressbar"], .loading-indicator, [class*="thinking-indicator"]', latestTurn).filter(isDisplayedInDom);
      if (spinners.length > 0 && !composer.hasComposerIdleBtn) {
        return true;
      }
    }

    return false;
  }

  function makeCompactSignature(str) {
    if (!str) return '';
    var s = str.replace(/\s+/g, ' ').trim();
    if (s.length <= 160) return s.length + ':' + s;
    return s.length + ':' + s.slice(0, 80) + '|' + s.slice(-80);
  }

  function geminiInspectChatState() {
    var openCards = findGeminiFileOpenButtons();
    var turns = findGeminiResponseTurns();
    var inlineCodes = findGeminiInlineCodeBlocks();

    var latestTurn = turns.length > 0 ? turns[turns.length - 1] : null;
    var latestTurnHasActionBar = hasTurnCompletedActionBar(latestTurn);
    var composer = detectComposerStopAndIdle();
    var generating = isGeminiGenerating(latestTurn, latestTurnHasActionBar);
    var viewerOpen = isGeminiViewerOpen();

    var lastTurnText = latestTurn ? normText(latestTurn) : '';
    var lastCardText = openCards.length > 0 ? openCards[openCards.length - 1].cardTxt : '';
    var lastCodeText = inlineCodes.length > 0 ? inlineCodes[inlineCodes.length - 1].text : '';

    var viewerLen = 0;
    if (viewerOpen) {
      try {
        var vInfo = extractViewerTextInternal();
        viewerLen = vInfo.text.length;
      } catch (e) {}
    }

    return JSON.stringify({
      isGenerating: generating,
      composerIdle: composer.hasComposerIdleBtn && !composer.hasActiveStopBtn,
      responseCount: turns.length,
      openCardCount: openCards.length,
      inlineCodeCount: inlineCodes.length,
      latestTurnHasActionBar: latestTurnHasActionBar,
      lastTurnSignature: makeCompactSignature(lastTurnText),
      lastCardSignature: openCards.length + '#' + makeCompactSignature(lastCardText),
      lastCodeSignature: inlineCodes.length + '#' + makeCompactSignature(lastCodeText),
      latestCardText: lastCardText,
      viewerOpen: viewerOpen,
      viewerContentLength: viewerLen
    });
  }

  function geminiScrollChatToBottom() {
    var ok = scrollGeminiChatToBottom();
    return JSON.stringify({ ok: ok });
  }

  function geminiClickLatestOpenCard() {
    if (isGeminiViewerOpen()) {
      return JSON.stringify({ ok: true, alreadyOpen: true });
    }
    scrollGeminiChatToBottom();
    var cards = findGeminiFileOpenButtons();
    if (cards.length === 0) {
      return JSON.stringify({ ok: false, reason: 'No JSON/SRT file card with Open button found yet' });
    }
    var latest = cards[cards.length - 1];
    try {
      latest.btn.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'center' });
    } catch (e) {}
    var res = simulateSingleClick(latest.btn);
    return JSON.stringify({
      ok: res.clicked,
      x: res.x,
      y: res.y,
      vw: res.vw,
      vh: res.vh,
      cardText: latest.cardTxt
    });
  }

  function isGeminiViewerOpen() {
    var btns = queryAllDeep('button, [role="button"]').filter(isInViewport);
    for (var i = 0; i < btns.length; i++) {
      var t = normText(btns[i]).toLowerCase();
      var aria = (btns[i].getAttribute('aria-label') || '').toLowerCase();
      var r = btns[i].getBoundingClientRect();
      if (r.top < 360) {
        if (
          t === 'export' ||
          t.indexOf('export ') === 0 ||
          t === 'share & export' ||
          aria.indexOf('copy contents') !== -1 ||
          aria.indexOf('close canvas') !== -1 ||
          aria.indexOf('close immersive') !== -1
        ) {
          return true;
        }
      }
    }
    var editors = queryAllDeep('.cm-editor, .cm-content, code-viewer, immersive-editor, [class*="immersive-editor"], .monaco-editor').filter(isInViewport);
    return editors.length > 0;
  }

  function readCodeMirrorDoc(rootEl) {
    if (!rootEl) return '';
    var candidates = [rootEl];
    if (rootEl.parentElement) candidates.push(rootEl.parentElement);
    try {
      var descendants = rootEl.querySelectorAll('.cm-content, .cm-scroller, .cm-line');
      for (var d = 0; d < Math.min(descendants.length, 8); d++) {
        candidates.push(descendants[d]);
      }
    } catch (e) {}

    for (var i = 0; i < candidates.length; i++) {
      var node = candidates[i];
      try {
        var view =
          (node.cmView && (node.cmView.view || node.cmView.rootView)) ||
          node.__cmView ||
          node.cm ||
          null;
        if (view && view.state && view.state.doc && typeof view.state.doc.toString === 'function') {
          var docStr = view.state.doc.toString().trim();
          if (docStr.length > 0) return docStr;
        }
      } catch (e) {}
    }
    return '';
  }

  function extractViewerTextInternal() {
    var bestText = '';
    var fromCmDoc = false;
    var title = '';

    // Grab title near viewer header (e.g. WORD_TIMING_..., *.json, *.srt)
    var headers = queryAllDeep('h1, h2, h3, div, span, input').filter(isInViewport);
    for (var h = 0; h < headers.length; h++) {
      var ht = headers[h].tagName && headers[h].tagName.toLowerCase() === 'input'
        ? (headers[h].value || '').trim()
        : normText(headers[h]);
      if (
        ht.indexOf('WORD_TIMING') !== -1 ||
        ht.indexOf('WOR') === 0 ||
        /\.json$/i.test(ht) ||
        /\.srt$/i.test(ht) ||
        /timing/i.test(ht)
      ) {
        var hr = headers[h].getBoundingClientRect();
        if (hr.top < 380 && ht.length >= 4 && ht.length <= 90) {
          title = ht;
          break;
        }
      }
    }

    // Layer 1: CodeMirror 6 internal doc state (100% untruncated!)
    var cmEditors = queryAllDeep('.cm-editor, .cm-content').filter(isDisplayedInDom);
    for (var c = 0; c < cmEditors.length; c++) {
      var fullDoc = readCodeMirrorDoc(cmEditors[c]);
      if (fullDoc.length > bestText.length) {
        bestText = fullDoc;
        fromCmDoc = true;
      }
    }

    // Layer 2: Full DOM <pre> / <code> / .cm-content / textarea / [role="code"] text
    if (!fromCmDoc) {
      var codeNodes = queryAllDeep('.cm-content, code-viewer pre, immersive-editor pre, [class*="immersive-editor"] pre, pre code, pre, code, [role="code"], textarea').filter(isDisplayedInDom);
      for (var i = 0; i < codeNodes.length; i++) {
        var node = codeNodes[i];
        var txt = (node.tagName && node.tagName.toLowerCase() === 'textarea'
          ? (node.value || '')
          : (node.innerText || node.textContent || '')).trim();
        var looksRelevant =
          txt.indexOf('-->') !== -1 ||
          txt.indexOf('"start"') !== -1 ||
          txt.indexOf('"words"') !== -1 ||
          txt.indexOf('"word"') !== -1 ||
          txt.indexOf('[') === 0 ||
          txt.indexOf('{') === 0 ||
          txt.length > 80;
        if (txt.length > bestText.length && looksRelevant) {
          bestText = txt;
        }
      }
    }

    var trimmed = bestText.trim();
    var looksTruncated = false;
    if (!fromCmDoc && trimmed.length > 0) {
      if (
        (trimmed.indexOf('[') === 0 && trimmed.slice(-1) !== ']') ||
        (trimmed.indexOf('{') === 0 && trimmed.slice(-1) !== '}')
      ) {
        looksTruncated = true;
      }
      // Also detect virtualized CodeMirror scroller where DOM only holds visible slice
      var scrollers = queryAllDeep('.cm-scroller').filter(isDisplayedInDom);
      if (scrollers.length > 0 && scrollers[0].scrollHeight > scrollers[0].clientHeight * 1.45) {
        looksTruncated = true;
      }
    }

    return {
      text: trimmed,
      title: title || (trimmed.indexOf('-->') !== -1 ? 'SUBTITLES.srt' : 'WORD_TIMING.json'),
      fromCmDoc: fromCmDoc,
      looksTruncated: looksTruncated
    };
  }

  /**
   * 4-layer FULL untruncated JSON/SRT text extractor for Gemini's opened file viewer.
   */
  function geminiExtractOpenedFileContent() {
    var extracted = extractViewerTextInternal();
    return JSON.stringify({
      ok: extracted.text.length >= 20,
      viewerOpen: isGeminiViewerOpen(),
      title: extracted.title,
      fromCmDoc: extracted.fromCmDoc,
      length: extracted.text.length,
      looksTruncated: extracted.looksTruncated,
      content: extracted.text
    });
  }

  /**
   * Fallback extractor when Gemini outputs SRT/JSON directly inside an inline code block (no Open card).
   */
  function geminiExtractInlineResponseCode() {
    scrollGeminiChatToBottom();
    var blocks = findGeminiInlineCodeBlocks();
    if (blocks.length > 0) {
      var latest = blocks[blocks.length - 1];
      var txt = latest.text.trim();
      var isSrt = txt.indexOf('-->') !== -1;
      // Also look for an inline "Copy" button near this code block
      var copyBtn = null;
      var wrapper = latest.el.closest('code-block, .code-block, model-response, message-content') || latest.el.parentElement;
      if (wrapper) {
        var btns = queryAllDeep('button, [role="button"]', wrapper).filter(isDisplayedInDom);
        for (var i = 0; i < btns.length; i++) {
          var aria = (btns[i].getAttribute('aria-label') || '').toLowerCase();
          var t = normText(btns[i]).toLowerCase();
          if (aria.indexOf('copy') !== -1 || t === 'copy' || t === 'copy code') {
            copyBtn = btns[i];
            break;
          }
        }
      }
      var copyPt = copyBtn ? getPointCoords(copyBtn) : { x: 0, y: 0, vw: window.innerWidth || 1, vh: window.innerHeight || 1 };
      return JSON.stringify({
        ok: txt.length >= 20,
        title: isSrt ? 'SUBTITLES.srt' : 'WORD_TIMING.json',
        length: txt.length,
        hasCopyButton: !!copyBtn,
        x: copyPt.x,
        y: copyPt.y,
        vw: copyPt.vw,
        vh: copyPt.vh,
        content: txt
      });
    }

    // Last resort: check latest model response text itself if it looks like SRT or JSON
    var turns = findGeminiResponseTurns();
    if (turns.length > 0) {
      var lastTxt = (turns[turns.length - 1].innerText || turns[turns.length - 1].textContent || '').trim();
      if (lastTxt.length >= 25 && (lastTxt.indexOf('-->') !== -1 || lastTxt.indexOf('"start"') !== -1 || lastTxt.indexOf('"words"') !== -1)) {
        return JSON.stringify({
          ok: true,
          title: lastTxt.indexOf('-->') !== -1 ? 'SUBTITLES.srt' : 'WORD_TIMING.json',
          length: lastTxt.length,
          hasCopyButton: false,
          content: lastTxt
        });
      }
    }

    return JSON.stringify({ ok: false, reason: 'No inline SRT/JSON code block found in latest Gemini response' });
  }

  function geminiClickViewerCopyOrExport() {
    // 1. Check if a "Copy contents" / "Copy code" / "Copy" menu item or viewer icon button is visible
    var items = queryAllDeep('button, [role="menuitem"], [role="option"], div, span').filter(isInViewport);
    for (var i = 0; i < items.length; i++) {
      var el = items[i];
      var txt = normText(el).toLowerCase();
      var aria = (el.getAttribute('aria-label') || '').toLowerCase();
      var tooltip = (el.getAttribute('mattooltip') || el.getAttribute('title') || '').toLowerCase();
      var html = (el.innerHTML || '').toLowerCase();
      var r = el.getBoundingClientRect();
      if (r.top > 520) continue;

      var isCopyAction =
        txt === 'copy contents' ||
        txt === 'copy code' ||
        txt === 'copy' ||
        aria === 'copy contents' ||
        aria === 'copy code' ||
        aria === 'copy' ||
        aria.indexOf('copy contents') !== -1 ||
        tooltip.indexOf('copy contents') !== -1 ||
        tooltip === 'copy' ||
        ((el.tagName || '').toLowerCase() === 'button' && r.top < 260 && (html.indexOf('content_copy') !== -1 || aria.indexOf('copy') !== -1));

      if (isCopyAction) {
        var res = simulateSingleClick(findClickableAncestor(el, 70), el);
        return JSON.stringify({ ok: res.clicked, copiedDirectly: true, x: res.x, y: res.y, vw: res.vw, vh: res.vh });
      }
    }

    // 2. Otherwise click "Export" / "Share & export" dropdown in the viewer header to reveal "Copy contents"
    var btns = queryAllDeep('button, [role="button"]').filter(isInViewport);
    for (var j = 0; j < btns.length; j++) {
      var t = normText(btns[j]).toLowerCase();
      var ba = (btns[j].getAttribute('aria-label') || '').toLowerCase();
      if (t === 'export' || t.indexOf('export ') === 0 || t === 'share & export' || ba.indexOf('export') !== -1) {
        var br = btns[j].getBoundingClientRect();
        if (br.top < 360) {
          var er = simulateSingleClick(btns[j]);
          return JSON.stringify({ ok: er.clicked, openedExport: true, x: er.x, y: er.y, vw: er.vw, vh: er.vh });
        }
      }
    }

    return JSON.stringify({ ok: false, reason: 'No Copy or Export button found in Gemini viewer' });
  }

  // ===========================================================================
  // PART 4: ARENA.AI (arena.ai) -> NEW CHAT -> CODE (</>) + claude-sonnet-5.6 -> SRT + MAIN PROMPT
  // ===========================================================================

  function findArenaPromptInput() {
    var selectors = [
      'textarea[placeholder*="Describe the website" i]',
      'textarea[placeholder*="Ask anything" i]',
      'textarea[placeholder*="Message" i]',
      'textarea[placeholder*="build" i]',
      'textarea',
      '[contenteditable="true"][role="textbox"]'
    ];
    for (var i = 0; i < selectors.length; i++) {
      var list = queryAllDeep(selectors[i]).filter(isInViewport);
      for (var j = 0; j < list.length; j++) {
        var el = list[j];
        var ph = (el.getAttribute('placeholder') || '').toLowerCase();
        if (ph.indexOf('search model') !== -1) continue;
        var r = el.getBoundingClientRect();
        if (r.width >= 120 && r.height >= 20 && r.top > window.innerHeight * 0.25) {
          return el;
        }
      }
    }
    return null;
  }

  function findArenaComposerContainer(inputEl) {
    if (!inputEl) return document.body;
    var root = inputEl.closest('form, [class*="composer"], [class*="input-container"], [class*="prompt"]');
    if (root) return root;
    var cur = inputEl.parentElement;
    var depth = 0;
    while (cur && cur !== document.body && depth < 5) {
      var r = cur.getBoundingClientRect();
      if (r.width >= window.innerWidth * 0.7 && r.height >= 72 && r.height <= window.innerHeight * 0.55) {
        return cur;
      }
      cur = cur.parentElement;
      depth++;
    }
    return document.body;
  }

  function isArenaModelPickerOpen() {
    var searchInputs = queryAllDeep('input[placeholder*="Search models" i], input[aria-label*="Search models" i]').filter(isInViewport);
    if (searchInputs.length > 0) return true;
    var nodes = queryAllDeep('div, span, h2, h3, p').filter(isInViewport);
    for (var i = 0; i < nodes.length; i++) {
      var t = normText(nodes[i]).toLowerCase();
      if (t === 'top text models' || t === 'top code models' || t === 'top image models' || t === 'deselect all') {
        return true;
      }
    }
    return false;
  }

  function isArenaCodeTabActiveInPicker() {
    var nodes = queryAllDeep('div, span, h2, h3, p').filter(isInViewport);
    for (var i = 0; i < nodes.length; i++) {
      var t = normText(nodes[i]).toLowerCase();
      if (t === 'top code models' || t.indexOf('top code models') === 0) {
        return true;
      }
    }
    return false;
  }

  function isArenaModalityMenuOpen() {
    var nodes = queryAllDeep('div, span, button, [role="menuitem"], [role="option"]').filter(isInViewport);
    for (var i = 0; i < nodes.length; i++) {
      var t = normText(nodes[i]).toLowerCase();
      if (t.indexOf('generate websites and apps') !== -1 || t.indexOf('auto-routes you to the right modality') !== -1) {
        return true;
      }
    }
    return false;
  }

  function findArenaModelSelectorPill(composerRoot) {
    var scope = composerRoot || findArenaComposerContainer(findArenaPromptInput());
    var buttons = queryAllDeep('button, [role="button"]', scope).filter(isInViewport);
    var best = null;
    var bestScore = 0;

    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var r = btn.getBoundingClientRect();
      if (r.width < 60 || r.height < 20 || r.height > 64) continue;
      if (r.top < window.innerHeight * 0.45) continue;

      var txt = normText(btn).toLowerCase();
      if (!txt || txt.length > 64) continue;
      if (txt === 'chat' || txt === 't' || txt === '+' || txt === 'auto' || txt === 'code' || txt === 'text' || txt === 'send') continue;

      var score = 0;
      if (
        txt.indexOf('gemini') !== -1 ||
        txt.indexOf('claude') !== -1 ||
        txt.indexOf('gpt') !== -1 ||
        txt.indexOf('deepseek') !== -1 ||
        txt.indexOf('llama') !== -1 ||
        txt.indexOf('qwen') !== -1 ||
        txt.indexOf('kimi') !== -1 ||
        txt.indexOf('mimo') !== -1 ||
        txt.indexOf('minimax') !== -1 ||
        txt.indexOf('sonnet') !== -1 ||
        txt.indexOf('opus') !== -1 ||
        txt.indexOf('max') !== -1 ||
        /[a-z0-9]+-[a-z0-9.-]+/.test(txt)
      ) {
        score += 180;
      }
      if (r.left >= window.innerWidth * 0.30) score += 60;
      if (r.width >= 95) score += 40;
      if (score > bestScore) {
        bestScore = score;
        best = btn;
      }
    }
    return best;
  }

  function findArenaModalityPill(composerRoot) {
    var scope = composerRoot || findArenaComposerContainer(findArenaPromptInput());
    var buttons = queryAllDeep('button, [role="button"]', scope).filter(isInViewport);
    var chatRect = null;
    for (var k = 0; k < buttons.length; k++) {
      var ct = normText(buttons[k]).toLowerCase();
      if (ct === 'chat' || ct.indexOf('chat') === 0) {
        chatRect = buttons[k].getBoundingClientRect();
        break;
      }
    }

    var best = null;
    var bestScore = 0;
    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var r = btn.getBoundingClientRect();
      if (r.top < window.innerHeight * 0.45) continue;
      if (r.width < 24 || r.width > 120 || r.height < 20 || r.height > 60) continue;

      var txt = normText(btn).toLowerCase();
      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();
      if (txt === '+' || txt === 'chat' || txt.indexOf('claude') !== -1 || txt.indexOf('gemini') !== -1 || txt.indexOf('gpt') !== -1) continue;

      var score = 0;
      if (txt === 't' || txt === '</>' || txt === 'code' || txt === 'text' || txt === 'auto' || txt === 'image') {
        score += 140;
      }
      if (aria.indexOf('modality') !== -1 || aria.indexOf('code') !== -1 || aria.indexOf('mode') !== -1) {
        score += 120;
      }
      if (chatRect && Math.abs(r.top - chatRect.top) < 22 && r.left > chatRect.right - 6 && r.left - chatRect.right < 120) {
        score += 130;
      }
      if (html.indexOf('chevron') !== -1 || html.indexOf('caret') !== -1 || html.indexOf('polyline') !== -1 || html.indexOf('<svg') !== -1) {
        score += 25;
      }
      if (score > bestScore) {
        bestScore = score;
        best = btn;
      }
    }
    return best;
  }

  function isArenaCodeModalityActive() {
    var inputEl = findArenaPromptInput();
    if (inputEl) {
      var ph = (inputEl.getAttribute('placeholder') || '').toLowerCase();
      if (ph.indexOf('website or app') !== -1 || ph.indexOf('want to build') !== -1 || ph.indexOf('code') !== -1) {
        return true;
      }
    }
    var modPill = findArenaModalityPill();
    if (modPill) {
      var txt = normText(modPill).toLowerCase();
      var aria = (modPill.getAttribute('aria-label') || '').toLowerCase();
      var html = (modPill.innerHTML || '').toLowerCase();
      if (txt === '</>' || txt === 'code' || aria.indexOf('code') !== -1 || html.indexOf('code') !== -1) {
        return true;
      }
    }
    return false;
  }

  function isArenaOnNewChat() {
    var nodes = queryAllDeep('h1, h2, h3, div, p').filter(isInViewport);
    for (var i = 0; i < nodes.length; i++) {
      var t = normText(nodes[i]).toLowerCase();
      if (t === 'what would you like to do?' || t.indexOf('what would you like to do') !== -1) {
        return true;
      }
    }
    return false;
  }

  function arenaInspectState(targetModel) {
    var host = (window.location.hostname || '').toLowerCase();
    var isArena = host.indexOf('arena.ai') !== -1 || host.indexOf('lmarena.ai') !== -1;
    var targetLower = (targetModel || 'claude-sonnet-5.6').toLowerCase();
    var inputEl = findArenaPromptInput();
    var modelPill = findArenaModelSelectorPill();
    var activeModelText = modelPill ? normText(modelPill) : '';
    var isTargetModelActive = activeModelText.toLowerCase().indexOf(targetLower) !== -1;
    var promptVal = inputEl
      ? ((inputEl.value !== undefined ? inputEl.value : (inputEl.innerText || inputEl.textContent || '')) || '').trim()
      : '';

    return JSON.stringify({
      isArena: isArena,
      url: window.location.href,
      isNewChat: isArenaOnNewChat(),
      hasInput: !!inputEl,
      promptLength: promptVal.length,
      isModelPickerOpen: isArenaModelPickerOpen(),
      isCodeTabActiveInPicker: isArenaCodeTabActiveInPicker(),
      activeModelText: activeModelText,
      isTargetModelActive: isTargetModelActive,
      isCodeModalityActive: isArenaCodeModalityActive(),
      isModalityMenuOpen: isArenaModalityMenuOpen()
    });
  }

  function arenaStartNewChat() {
    if (isArenaOnNewChat()) {
      return JSON.stringify({ ok: true, alreadyNewChat: true });
    }

    // 1. Check if sidebar "New Chat" item is already visible
    var items = queryAllDeep('a, button, [role="button"], div, span').filter(isInViewport);
    for (var i = 0; i < items.length; i++) {
      var t = normText(items[i]).toLowerCase();
      var r = items[i].getBoundingClientRect();
      if (t === 'new chat' && r.top < 240 && r.left < window.innerWidth * 0.7) {
        var nr = simulateSingleClick(findClickableAncestor(items[i], 64), items[i]);
        return JSON.stringify({ ok: nr.clicked, clickedSidebarNewChat: true, x: nr.x, y: nr.y, vw: nr.vw, vh: nr.vh });
      }
    }

    // 2. Otherwise tap the top-right circle (+) New Chat icon button shown in the Arena header
    var buttons = queryAllDeep('button, a, [role="button"]').filter(isInViewport);
    var best = null;
    var bestScore = 0;
    for (var j = 0; j < buttons.length; j++) {
      var btn = buttons[j];
      var br = btn.getBoundingClientRect();
      if (br.top < 0 || br.top > 130 || br.right < window.innerWidth * 0.72) continue;
      if (br.width < 18 || br.width > 76 || br.height < 18 || br.height > 76) continue;
      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var title = (btn.getAttribute('title') || '').toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();
      var score = 40;
      if (aria.indexOf('new chat') !== -1 || title.indexOf('new chat') !== -1 || aria.indexOf('new') !== -1) score += 160;
      if (html.indexOf('plus') !== -1 || html.indexOf('message') !== -1 || html.indexOf('<svg') !== -1) score += 60;
      if (br.right >= window.innerWidth - 70) score += 50;
      if (score > bestScore) {
        bestScore = score;
        best = btn;
      }
    }
    if (best) {
      var res = simulateSingleClick(best);
      return JSON.stringify({ ok: res.clicked, clickedTopRightNewChat: true, x: res.x, y: res.y, vw: res.vw, vh: res.vh });
    }

    return JSON.stringify({ ok: false, reason: 'Arena New Chat button not found' });
  }

  function arenaOpenModelPicker(targetModel) {
    if (isArenaModelPickerOpen()) {
      return JSON.stringify({ ok: true, alreadyOpen: true });
    }
    var pill = findArenaModelSelectorPill();
    if (!pill) {
      return JSON.stringify({ ok: false, reason: 'Arena model selector pill not found' });
    }
    var res = simulateSingleClick(pill);
    return JSON.stringify({
      ok: res.clicked,
      x: res.x,
      y: res.y,
      vw: res.vw,
      vh: res.vh,
      matched: normText(pill).slice(0, 60)
    });
  }

  function arenaSelectCodeTabInPicker() {
    if (isArenaCodeTabActiveInPicker()) {
      return JSON.stringify({ ok: true, alreadySelected: true });
    }
    if (!isArenaModelPickerOpen()) {
      return JSON.stringify({ ok: false, reason: 'Arena model picker is not open' });
    }

    var buttons = queryAllDeep('button, [role="tab"], [role="button"]').filter(isInViewport);
    var tTabRect = null;
    var bestExplicit = null;

    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var r = btn.getBoundingClientRect();
      if (r.top < 140 || r.top > window.innerHeight * 0.72) continue;
      if (r.width < 32 || r.width > 140 || r.height < 24 || r.height > 70) continue;

      var txt = normText(btn).toLowerCase();
      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var title = (btn.getAttribute('title') || '').toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();

      if (txt === 't' && r.left < window.innerWidth * 0.35) {
        tTabRect = r;
      }
      if (
        txt === '</>' ||
        txt === 'code' ||
        aria.indexOf('code') !== -1 ||
        title.indexOf('code') !== -1 ||
        html.indexOf('code') !== -1
      ) {
        bestExplicit = btn;
      }
    }

    if (bestExplicit) {
      var er = simulateSingleClick(bestExplicit);
      return JSON.stringify({ ok: er.clicked, matchedExplicit: true, x: er.x, y: er.y, vw: er.vw, vh: er.vh });
    }

    // Positional match: the </> Code icon tab sits immediately to the right of the 'T' tab!
    if (tTabRect) {
      var nearest = null;
      var nearestDx = 999;
      for (var j = 0; j < buttons.length; j++) {
        var b = buttons[j];
        var br = b.getBoundingClientRect();
        if (Math.abs(br.top - tTabRect.top) < 18 && br.left > tTabRect.right - 4 && br.width >= 32 && br.width <= 140) {
          var dx = br.left - tTabRect.right;
          if (dx < nearestDx) {
            nearestDx = dx;
            nearest = b;
          }
        }
      }
      if (nearest) {
        var pr = simulateSingleClick(nearest);
        return JSON.stringify({ ok: pr.clicked, matchedNextToT: true, x: pr.x, y: pr.y, vw: pr.vw, vh: pr.vh });
      }
    }

    return JSON.stringify({ ok: false, reason: 'Arena </> Code category tab not found in model picker' });
  }

  function arenaSelectModelInPicker(targetModel) {
    var desired = targetModel || 'claude-sonnet-5.6';
    var desiredLower = desired.toLowerCase();

    if (!isArenaModelPickerOpen()) {
      var pill = findArenaModelSelectorPill();
      if (pill && normText(pill).toLowerCase().indexOf(desiredLower) !== -1) {
        return JSON.stringify({ ok: true, alreadySelected: true });
      }
      return JSON.stringify({ ok: false, reason: 'Arena model picker is not open' });
    }

    // 1. Look for the exact model row inside the picker list (below search box/tabs)
    var nodes = queryAllDeep('button, [role="option"], [role="button"], li, div, span').filter(isDisplayedInDom);
    var bestRow = null;
    var bestArea = Infinity;
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var tag = (el.tagName || '').toLowerCase();
      if (tag === 'input' || tag === 'textarea') continue;
      var txt = normText(el).toLowerCase();
      if (!txt || txt.length > 90) continue;
      if (txt === desiredLower || txt.indexOf(desiredLower) !== -1) {
        var r = el.getBoundingClientRect();
        // Skip bottom composer pill behind modal
        if (r.top < 200 || r.height > 96 || r.width < 60) continue;
        var area = r.width * r.height;
        if (area < bestArea) {
          bestArea = area;
          bestRow = el;
        }
      }
    }

    if (bestRow) {
      try {
        bestRow.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'center' });
      } catch (e) {}
      var clickTarget = findClickableAncestor(bestRow, 96);
      var res = simulateSingleClick(clickTarget, bestRow, 0.35, 0.5);
      return JSON.stringify({
        ok: res.clicked,
        clickedModelRow: true,
        x: res.x,
        y: res.y,
        vw: res.vw,
        vh: res.vh,
        matched: normText(bestRow).slice(0, 60)
      });
    }

    // 2. If scrolled further down, type model name into "Search models" input to filter it right to the top!
    var searchInputs = queryAllDeep('input[placeholder*="Search models" i], input[aria-label*="Search models" i]').filter(isInViewport);
    if (searchInputs.length > 0) {
      var inp = searchInputs[0];
      if ((inp.value || '').toLowerCase() !== desiredLower) {
        simulateSingleClick(inp);
        setNativeInputValue(inp, desired);
        return JSON.stringify({
          ok: false,
          typedSearch: true,
          reason: 'Typed ' + desired + ' into Search models box'
        });
      }
    }

    return JSON.stringify({ ok: false, reason: 'Model ' + desired + ' not visible in Arena picker yet' });
  }

  function arenaEnsureCodeModality() {
    if (isArenaCodeModalityActive() && !isArenaModalityMenuOpen()) {
      return JSON.stringify({ ok: true, alreadySelected: true });
    }

    // 1. If modality menu is already open, click "Code — Generate websites and apps"
    if (isArenaModalityMenuOpen()) {
      var nodes = queryAllDeep('button, [role="menuitem"], [role="option"], [role="button"], li, div, span').filter(isInViewport);
      var best = null;
      var bestArea = Infinity;
      for (var i = 0; i < nodes.length; i++) {
        var el = nodes[i];
        var t = normText(el).toLowerCase();
        if (t === 'code' || (t.indexOf('code') === 0 && t.indexOf('generate websites and apps') !== -1) || t.indexOf('generate websites and apps') !== -1) {
          var r = el.getBoundingClientRect();
          if (r.height >= 20 && r.height <= 96 && r.width >= 80) {
            var area = r.width * r.height;
            if (area < bestArea) {
              bestArea = area;
              best = el;
            }
          }
        }
      }
      if (best) {
        var target = findClickableAncestor(best, 96);
        var cr = simulateSingleClick(target, best, 0.35, 0.5);
        return JSON.stringify({ ok: cr.clicked, clickedCodeOption: true, x: cr.x, y: cr.y, vw: cr.vw, vh: cr.vh });
      }
    }

    // 2. Otherwise click the modality pill (T v / </> v) in the bottom composer bar to open the menu
    var modPill = findArenaModalityPill();
    if (modPill) {
      var mr = simulateSingleClick(modPill);
      return JSON.stringify({ ok: mr.clicked, openedModalityMenu: true, x: mr.x, y: mr.y, vw: mr.vw, vh: mr.vh });
    }

    return JSON.stringify({ ok: false, reason: 'Arena modality button not found' });
  }

  function arenaPastePrompt(combinedText) {
    var box = findArenaPromptInput();
    if (!box) {
      return JSON.stringify({ ok: false, reason: 'Arena prompt text box not found' });
    }
    var pt = getPointCoords(box, 0.4, 0.4);
    simulateSingleClick(box, box, 0.4, 0.4);
    var text = combinedText || '';
    var ok = setNativeInputValue(box, text);
    var cur = ((box.value !== undefined ? box.value : (box.innerText || box.textContent || '')) || '').trim();
    return JSON.stringify({
      ok: ok && cur.length >= Math.min(10, text.trim().length),
      textLength: cur.length,
      tag: (box.tagName || '').toLowerCase(),
      x: pt.x,
      y: pt.y,
      vw: pt.vw,
      vh: pt.vh
    });
  }

  function arenaPastePromptFromBuffer() {
    var text = payloadBufferConsume('arena_prompt');
    return arenaPastePrompt(text);
  }

  function findArenaAttachPlusButton(composerRoot) {
    var inputEl = findArenaPromptInput();
    var scope = composerRoot || findArenaComposerContainer(inputEl);
    var buttons = queryAllDeep('button, [role="button"], label', scope).filter(isInViewport);
    if (buttons.length === 0) {
      buttons = queryAllDeep('button, [role="button"], label').filter(isInViewport);
    }

    // Locate the "Chat" pill in the bottom composer bar so we can also identify the '+' button directly to its left
    var chatRect = null;
    for (var k = 0; k < buttons.length; k++) {
      var ct = normText(buttons[k]).toLowerCase();
      var cr = buttons[k].getBoundingClientRect();
      if ((ct === 'chat' || ct.indexOf('chat') === 0) && cr.top >= window.innerHeight * 0.45) {
        chatRect = cr;
        break;
      }
    }

    var best = null;
    var bestScore = 0;
    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var r = btn.getBoundingClientRect();
      if (r.top < window.innerHeight * 0.42) continue;
      if (r.left > window.innerWidth * 0.45) continue;
      if (r.width < 18 || r.width > 74 || r.height < 18 || r.height > 74) continue;

      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var title = (btn.getAttribute('title') || '').toLowerCase();
      var txt = normText(btn).toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();

      if (
        txt === 'chat' ||
        txt === 't' ||
        txt === '</>' ||
        txt === 'code' ||
        txt === 'send' ||
        aria.indexOf('send') !== -1 ||
        aria.indexOf('model') !== -1 ||
        aria.indexOf('new chat') !== -1 ||
        aria.indexOf('sidebar') !== -1
      ) {
        continue;
      }

      var score = 0;
      if (
        aria.indexOf('upload') !== -1 ||
        aria.indexOf('attach') !== -1 ||
        aria.indexOf('add file') !== -1 ||
        aria.indexOf('file') !== -1 ||
        aria.indexOf('plus') !== -1 ||
        title.indexOf('upload') !== -1 ||
        title.indexOf('attach') !== -1 ||
        title.indexOf('file') !== -1
      ) {
        score += 180;
      }
      if (txt === '+' || html.indexOf('plus') !== -1 || html.indexOf('paperclip') !== -1 || html.indexOf('upload') !== -1) {
        score += 130;
      }
      // On Arena.ai mobile, the bottom-left '+' button sits immediately to the left of the 'Chat' pill
      if (chatRect && Math.abs(r.top - chatRect.top) < 24 && r.right <= chatRect.left + 8 && chatRect.left - r.right < 48) {
        score += 160;
      }
      if (html.indexOf('<svg') !== -1 && txt.length === 0 && r.left <= 72) {
        score += 95;
      }
      if (score > bestScore) {
        bestScore = score;
        best = btn;
      }
    }
    return best;
  }

  function findArenaUploadMenuOption() {
    var nodes = queryAllDeep('button, [role="menuitem"], [role="option"], [role="button"], label, li, div, span').filter(isInViewport);
    var best = null;
    var bestLen = 999;
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var txt = normText(el).toLowerCase();
      if (!txt || txt.length > 48) continue;
      if (
        txt === 'upload image' ||
        txt === 'upload images' ||
        txt === 'add image' ||
        txt === 'add images' ||
        txt === 'upload photo' ||
        txt === 'upload photos' ||
        txt === 'add photo' ||
        txt === 'add photos' ||
        txt === 'attach image' ||
        txt === 'attach images' ||
        txt === 'choose image' ||
        txt === 'upload file' ||
        txt === 'upload files' ||
        txt === 'upload a file' ||
        txt === 'attach file' ||
        txt === 'attach files' ||
        txt === 'add file' ||
        txt === 'add files' ||
        txt === 'add files or photos' ||
        txt === 'add photos or files' ||
        txt === 'upload from device' ||
        txt === 'upload from computer' ||
        txt === 'choose file' ||
        (txt.indexOf('upload') !== -1 && (txt.indexOf('image') !== -1 || txt.indexOf('photo') !== -1 || txt.indexOf('file') !== -1 || txt.indexOf('device') !== -1) && txt.length < 40) ||
        ((txt.indexOf('add') !== -1 || txt.indexOf('attach') !== -1) && (txt.indexOf('image') !== -1 || txt.indexOf('photo') !== -1 || txt.indexOf('file') !== -1) && txt.length < 36)
      ) {
        if (txt.length < bestLen) {
          bestLen = txt.length;
          best = el;
        }
      }
    }
    return best ? { target: findClickableAncestor(best, 80), labelEl: best } : null;
  }

  function findArenaImageFileInput(composer) {
    var fileInputs = queryAllDeep('input[type="file"]', composer);
    if (fileInputs.length === 0) {
      fileInputs = queryAllDeep('input[type="file"]');
    }
    var bestFi = null;
    var bestScore = -1;
    for (var i = 0; i < fileInputs.length; i++) {
      var fi = fileInputs[i];
      if (fi.disabled) continue;
      var acc = (fi.getAttribute('accept') || '').toLowerCase();
      // Skip audio-only or video-only inputs
      if (acc && (acc.indexOf('audio/') !== -1 || acc.indexOf('video/') !== -1) && acc.indexOf('image/') === -1 && acc.indexOf('*/*') === -1) {
        continue;
      }
      var score = 10;
      if (acc.indexOf('image/') !== -1 || acc.indexOf('.jpg') !== -1 || acc.indexOf('.jpeg') !== -1 || acc.indexOf('.png') !== -1) {
        score += 100;
      } else if (!acc || acc.indexOf('*/*') !== -1) {
        score += 50;
      }
      if (fi.multiple) {
        score += 30;
      }
      if (score > bestScore) {
        bestScore = score;
        bestFi = fi;
      }
    }
    return bestFi;
  }

  function arenaTriggerFileUpload(skipDirectFileInput) {
    var inputEl = findArenaPromptInput();
    var composer = findArenaComposerContainer(inputEl);

    // 1. Prefer triggering an image-compatible <input type="file"> directly when allowed
    if (!skipDirectFileInput) {
      var bestFi = findArenaImageFileInput(composer);
      if (bestFi) {
        try {
          bestFi.click();
          return JSON.stringify({
            ok: true,
            clickedFileInputDirectly: true,
            supportsMultiple: !!bestFi.multiple
          });
        } catch (e) {}
      }
    }

    // 2. If upload menu is already open, report it
    if (findArenaUploadMenuOption()) {
      return JSON.stringify({ ok: true, menuAlreadyOpen: true });
    }

    // 3. Click Arena.ai's bottom-left '+' button and return its coordinates for native touch fallback
    var plusBtn = findArenaAttachPlusButton(composer);
    if (plusBtn) {
      var res = simulateSingleClick(plusBtn);
      return JSON.stringify({
        ok: res.clicked,
        clickedPlusButton: true,
        x: res.x,
        y: res.y,
        vw: res.vw,
        vh: res.vh
      });
    }

    return JSON.stringify({ ok: false, reason: 'Arena.ai bottom-left + attach button not found' });
  }

  function arenaClickUploadMenuOption() {
    var opt = findArenaUploadMenuOption();
    if (opt) {
      var res = simulateSingleClick(opt.target, opt.labelEl);
      return JSON.stringify({
        ok: res.clicked,
        clickedMenuOption: true,
        x: res.x,
        y: res.y,
        vw: res.vw,
        vh: res.vh
      });
    }
    var bestFi = findArenaImageFileInput(null);
    if (bestFi) {
      try {
        bestFi.click();
        return JSON.stringify({ ok: true, clickedFileInputDirectly: true, supportsMultiple: !!bestFi.multiple });
      } catch (e) {}
    }
    return JSON.stringify({ ok: false, reason: 'Arena.ai image upload menu option not visible' });
  }

  function arenaInspectAttachment(expectedFileName) {
    var inputEl = findArenaPromptInput();
    var composer = findArenaComposerContainer(inputEl);
    var expectedLower = (expectedFileName || '').toLowerCase();
    var composerText = composer ? normText(composer).toLowerCase() : '';
    var hasAttachment = false;
    var isUploading = false;
    var imagePreviewCount = 0;

    if (composer) {
      // Count uploaded image thumbnail previews inside Arena's composer
      var imgs = queryAllDeep('img', composer).filter(isInViewport);
      for (var i = 0; i < imgs.length; i++) {
        var src = (imgs[i].getAttribute('src') || '').toLowerCase();
        var r = imgs[i].getBoundingClientRect();
        if (r.width >= 24 && r.height >= 24 && (src.indexOf('blob:') === 0 || src.indexOf('data:image') === 0 || src.indexOf('http') === 0)) {
          // Ignore tiny provider logos inside model selector pill
          if (!imgs[i].closest('button') || r.width >= 36) {
            imagePreviewCount++;
          }
        }
      }
      var chips = queryAllDeep(
        '[data-testid*="image"], [data-testid*="file"], [data-testid*="attachment"], [data-testid*="preview"], [class*="attachment"], [class*="file-chip"], button[aria-label*="Remove" i], button[aria-label*="Delete" i]',
        composer
      ).filter(isInViewport);
      if (imagePreviewCount > 0 || chips.length > 0) {
        hasAttachment = true;
      }
      var spinners = queryAllDeep('[role="progressbar"], [aria-busy="true"], .animate-spin, [class*="spinner"], [class*="loading"]', composer).filter(isInViewport);
      if (spinners.length > 0 || composerText.indexOf('uploading') !== -1) {
        isUploading = true;
      }
    }
    if (!hasAttachment && expectedLower && composerText.indexOf(expectedLower.replace(/\.(jpg|jpeg|png|pdf)$/i, '').slice(0, 14)) !== -1) {
      hasAttachment = true;
    }
    if (!hasAttachment && (composerText.indexOf('.jpg') !== -1 || composerText.indexOf('.png') !== -1 || composerText.indexOf('video_') !== -1)) {
      hasAttachment = true;
    }

    return JSON.stringify({
      hasAttachment: hasAttachment,
      imagePreviewCount: imagePreviewCount,
      isUploading: isUploading
    });
  }

  function arenaClickSendButton() {
    var inputEl = findArenaPromptInput();
    var composer = findArenaComposerContainer(inputEl);
    var buttons = queryAllDeep('button, [role="button"]', composer).filter(isInViewport);
    if (buttons.length === 0) {
      buttons = queryAllDeep('button, [role="button"]').filter(isInViewport);
    }

    var best = null;
    var bestScore = 0;
    for (var i = 0; i < buttons.length; i++) {
      var btn = buttons[i];
      var r = btn.getBoundingClientRect();
      if (r.top < window.innerHeight * 0.45 || r.right < window.innerWidth * 0.65) continue;
      if (r.width < 22 || r.width > 80 || r.height < 22 || r.height > 80) continue;

      var aria = (btn.getAttribute('aria-label') || '').toLowerCase();
      var typeAttr = (btn.getAttribute('type') || '').toLowerCase();
      var txt = normText(btn).toLowerCase();
      var html = (btn.innerHTML || '').toLowerCase();

      if (txt.indexOf('claude') !== -1 || txt.indexOf('gemini') !== -1 || txt === 'chat' || txt === '+' || aria.indexOf('stop') !== -1) {
        continue;
      }

      var score = 0;
      if (typeAttr === 'submit') score += 160;
      if (aria.indexOf('send') !== -1 || aria.indexOf('submit') !== -1) score += 180;
      if (txt === 'send' || html.indexOf('arrow-up') !== -1 || html.indexOf('send') !== -1) score += 100;
      if (txt.length === 0 && html.indexOf('<svg') !== -1 && r.right >= window.innerWidth - 75) score += 90;

      if (score > bestScore) {
        bestScore = score;
        best = btn;
      }
    }

    if (!best) {
      return JSON.stringify({ ok: false, disabled: false, reason: 'Arena Send button not found' });
    }
    if (isButtonDisabled(best)) {
      return JSON.stringify({ ok: false, disabled: true, reason: 'Arena Send button is disabled' });
    }
    var res = simulateSingleClick(best);
    return JSON.stringify({ ok: res.clicked, disabled: false, x: res.x, y: res.y, vw: res.vw, vh: res.vh });
  }

  function buildDataTransferFromBase64Files(filesArray) {
    var dt = new DataTransfer();
    var count = 0;
    for (var i = 0; i < filesArray.length; i++) {
      var item = filesArray[i];
      if (!item || !item.base64) continue;
      var binStr = atob(item.base64);
      var len = binStr.length;
      var bytes = new Uint8Array(len);
      for (var b = 0; b < len; b++) {
        bytes[b] = binStr.charCodeAt(b);
      }
      var file = new File([bytes], item.name || ('page_' + (i + 1) + '.jpg'), {
        type: item.mime || 'image/jpeg',
        lastModified: Date.now()
      });
      dt.items.add(file);
      count++;
    }
    return { dt: dt, count: count };
  }

  /**
   * Engine 1 (100% reliable, zero file-picker): injects JPG image File objects directly from
   * Flowra's persistent Arena Page Images folder into Arena.ai's <input type="file"> AND
   * falls back to synthetic ClipboardEvent('paste') / DragEvent('drop') on Arena's composer!
   */
  function arenaAttachBase64Images(filesJsonStr, mode) {
    try {
      var filesArray = typeof filesJsonStr === 'string' ? JSON.parse(filesJsonStr) : filesJsonStr;
      if (!Array.isArray(filesArray) || filesArray.length === 0) {
        return JSON.stringify({ ok: false, reason: 'No images provided' });
      }
      if (typeof DataTransfer === 'undefined' || typeof File === 'undefined') {
        return JSON.stringify({ ok: false, reason: 'DataTransfer/File API unavailable' });
      }

      var built = buildDataTransferFromBase64Files(filesArray);
      if (built.count === 0) {
        return JSON.stringify({ ok: false, reason: 'Decoded 0 image files' });
      }

      var inputEl = findArenaPromptInput();
      var composer = findArenaComposerContainer(inputEl);
      var chosenMode = mode || 'file_input';

      if (chosenMode === 'file_input') {
        var fi = findArenaImageFileInput(composer);
        if (fi) {
          var filesDesc = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'files');
          if (filesDesc && filesDesc.set) {
            filesDesc.set.call(fi, built.dt.files);
          } else {
            fi.files = built.dt.files;
          }
          fi.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
          fi.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
          return JSON.stringify({ ok: true, method: 'file_input', count: built.count });
        }
        chosenMode = 'paste_drop';
      }

      if (chosenMode === 'paste_drop') {
        var target = inputEl || composer || document.body;
        try { target.focus && target.focus(); } catch (e) {}
        var pasted = false;
        if (typeof ClipboardEvent !== 'undefined') {
          try {
            var pasteEv = new ClipboardEvent('paste', {
              bubbles: true,
              cancelable: true,
              composed: true,
              clipboardData: built.dt
            });
            target.dispatchEvent(pasteEv);
            pasted = true;
          } catch (e) {}
        }
        if (typeof DragEvent !== 'undefined') {
          try {
            var dropTarget = composer || target;
            dropTarget.dispatchEvent(new DragEvent('dragenter', { bubbles: true, cancelable: true, dataTransfer: built.dt }));
            dropTarget.dispatchEvent(new DragEvent('dragover', { bubbles: true, cancelable: true, dataTransfer: built.dt }));
            dropTarget.dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: built.dt }));
          } catch (e) {}
        }
        return JSON.stringify({ ok: true, method: pasted ? 'paste_and_drop' : 'drop', count: built.count });
      }

      return JSON.stringify({ ok: false, reason: 'No Arena file input or composer found' });
    } catch (e) {
      return JSON.stringify({ ok: false, reason: String(e) });
    }
  }

  function arenaAttachImagesFromBuffer(mode) {
    var jsonStr = payloadBufferConsume('arena_images');
    return arenaAttachBase64Images(jsonStr, mode);
  }

  window.__FlowraTtsBot = {
    __version: BOT_VERSION,
    // Chunked payload transfer buffer (for 80KB-500KB prompts/SRTs/images)
    payloadBufferReset: payloadBufferReset,
    payloadBufferAppend: payloadBufferAppend,
    // Claude
    inspectClaudeState: inspectClaudeState,
    claudeInspectComposer: claudeInspectComposer,
    claudeTriggerFileUpload: claudeTriggerFileUpload,
    claudeClickUploadFileMenuItem: claudeClickUploadFileMenuItem,
    claudeTypePrompt: claudeTypePrompt,
    claudeTypePromptFromBuffer: claudeTypePromptFromBuffer,
    claudeWakeComposer: claudeWakeComposer,
    claudeBlurKeyboard: claudeBlurKeyboard,
    claudeGetSendButtonCoords: claudeGetSendButtonCoords,
    claudeInspectSendDiagnostics: claudeInspectSendDiagnostics,
    claudeClickSendButton: claudeClickSendButton,
    claudeSubmitWithEnter: claudeSubmitWithEnter,
    // AI Studio
    inspectAiStudioScreen: inspectAiStudioScreen,
    aiStudioClickRunSettings: aiStudioClickRunSettings,
    aiStudioClickModelSelectorCard: aiStudioClickModelSelectorCard,
    aiStudioIsAudioSelectedOrModelVisible: aiStudioIsAudioSelectedOrModelVisible,
    aiStudioSelectAudioCategory: aiStudioSelectAudioCategory,
    aiStudioSelectTtsModel: aiStudioSelectTtsModel,
    aiStudioClickCreateNewDialog: aiStudioClickCreateNewDialog,
    aiStudioIsVoiceActive: aiStudioIsVoiceActive,
    aiStudioOpenSpeakerSettings: aiStudioOpenSpeakerSettings,
    aiStudioPickVoiceInSpeakerSettings: aiStudioPickVoiceInSpeakerSettings,
    aiStudioIsVoicePickedInModal: aiStudioIsVoicePickedInModal,
    aiStudioCloseSpeakerSettings: aiStudioCloseSpeakerSettings,
    aiStudioIsStyleActive: aiStudioIsStyleActive,
    aiStudioOpenStyleMenu: aiStudioOpenStyleMenu,
    aiStudioPickStyleOption: aiStudioPickStyleOption,
    aiStudioPasteScript: aiStudioPasteScript,
    aiStudioInspectSpeechBoxAndRun: aiStudioInspectSpeechBoxAndRun,
    aiStudioResetBeforeRun: aiStudioResetBeforeRun,
    aiStudioClickRunButton: aiStudioClickRunButton,
    aiStudioInspectAudioAndPause: aiStudioInspectAudioAndPause,
    aiStudioClickDownloadAudio: aiStudioClickDownloadAudio,
    aiStudioDirectExportAudioBlob: aiStudioDirectExportAudioBlob,
    // Gemini Web App
    geminiInspectScreen: geminiInspectScreen,
    geminiClickSidebarMenu: geminiClickSidebarMenu,
    geminiClickPinnedChat: geminiClickPinnedChat,
    geminiClickPlusButton: geminiClickPlusButton,
    geminiClickUploadFilesItem: geminiClickUploadFilesItem,
    geminiTypePrompt: geminiTypePrompt,
    geminiClickSendButton: geminiClickSendButton,
    geminiInspectChatState: geminiInspectChatState,
    geminiScrollChatToBottom: geminiScrollChatToBottom,
    geminiClickLatestOpenCard: geminiClickLatestOpenCard,
    geminiExtractOpenedFileContent: geminiExtractOpenedFileContent,
    geminiExtractInlineResponseCode: geminiExtractInlineResponseCode,
    geminiClickViewerCopyOrExport: geminiClickViewerCopyOrExport,
    // Arena.ai
    arenaInspectState: arenaInspectState,
    arenaStartNewChat: arenaStartNewChat,
    arenaOpenModelPicker: arenaOpenModelPicker,
    arenaSelectCodeTabInPicker: arenaSelectCodeTabInPicker,
    arenaSelectModelInPicker: arenaSelectModelInPicker,
    arenaEnsureCodeModality: arenaEnsureCodeModality,
    arenaPastePrompt: arenaPastePrompt,
    arenaPastePromptFromBuffer: arenaPastePromptFromBuffer,
    arenaTriggerFileUpload: arenaTriggerFileUpload,
    arenaClickUploadMenuOption: arenaClickUploadMenuOption,
    arenaInspectAttachment: arenaInspectAttachment,
    arenaAttachBase64Images: arenaAttachBase64Images,
    arenaAttachImagesFromBuffer: arenaAttachImagesFromBuffer,
    arenaClickSendButton: arenaClickSendButton
  };
})();
