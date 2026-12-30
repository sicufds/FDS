package app.fds.webai

/**
 * 注入网页的通用脚本：找输入框、写入文字、点发送、读最后一条回复、判断是否还在生成。
 * 所有函数返回 JSON 字符串。网站差异靠 WebSiteConfig 里的选择器，这里尽量只写通用的找法，
 * 选择器没写或没命中时自动退回通用查找。页面不能反过来调用 FDS（不暴露任何 JavaScript 接口）。
 */
object WebAiDriver {
    const val VERSION = 10

    const val JS = """
(function(){
  if (window.__fds && window.__fds.v === 10) return;
  function vis(el){
    if(!el) return false;
    var r = el.getBoundingClientRect();
    var s = getComputedStyle(el);
    return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none';
  }
  function q(sel){ if(!sel) return null; try { return document.querySelector(sel); } catch(e){ return null; } }
  function qa(sel, root){
    if(!sel) return [];
    try { return Array.prototype.slice.call((root || document).querySelectorAll(sel)); } catch(e){ return []; }
  }
  // v5: tables inside a reply are turned into markdown tables (innerText flattens them into tabs and blank lines)
  function tableMd(t){
    var rows = Array.prototype.slice.call(t.rows || []);
    if (!rows.length) return '';
    var out = rows.map(function(r){
      return '| ' + Array.prototype.slice.call(r.cells).map(function(c){
        return (c.innerText || c.textContent || '').replace(/\s+/g, ' ').trim().replace(/\|/g, '/');
      }).join(' | ') + ' |';
    });
    var n = rows[0].cells.length || 1;
    out.splice(1, 0, '|' + new Array(n + 1).join(' --- |'));
    return out.join('\n');
  }
  // 1.9.126：网页的代码块编辑器（CodeMirror）只把看得见的几行放进网页，直接读只拿得到前几行。
  // 先从编辑器内部取完整内容，取不到再用 code 的 textContent。
  function codeFull(pre){
    try {
      var cm = pre.querySelector('.cm-content');
      if (cm && cm.cmView && cm.cmView.view && cm.cmView.view.state) return cm.cmView.view.state.doc.toString();
      var ed = (pre.matches && pre.matches('.cm-editor')) ? pre : pre.querySelector('.cm-editor');
      if (ed && ed.cmView && ed.cmView.view && ed.cmView.view.state) return ed.cmView.view.state.doc.toString();
      var code = pre.querySelector('code');
      if (code) return code.textContent || '';
    } catch(e) {}
    return '';
  }
  // 1.9.232：网页的代码块延迟渲染时 innerText 是空的，整块代码会被吞掉。
  // 有代码块时改为逐个节点生成文字：代码块取完整内容并加 ``` 围栏，表格转 markdown，按钮和图标跳过。
  var BLOCK = /^(P|DIV|SECTION|ARTICLE|H[1-6]|UL|OL|BLOCKQUOTE|HR)$/;
  function ser(n){
    if (n.nodeType === 3) return n.nodeValue;
    if (n.nodeType !== 1) return '';
    var t = n.tagName;
    if (t === 'BUTTON' || t === 'SVG' || t === 'svg' || t === 'STYLE' || t === 'SCRIPT' || t === 'TEXTAREA') return '';
    if (t === 'PRE' || (n.matches && n.matches('.cm-editor') && !n.closest('pre'))) {
      var lang = '';
      try { var c = n.querySelector('code[class*="language-"]'); if (c) { var m = /language-([\w+#-]+)/.exec(c.className); if (m) lang = m[1]; } } catch(e) {}
      var code = codeFull(n) || n.textContent || '';
      return '\n```' + lang + '\n' + code.replace(/\n+$/, '') + '\n```\n';
    }
    if (t === 'TABLE') return '\n' + tableMd(n) + '\n';
    if (t === 'BR') return '\n';
    var inner = '';
    for (var i = 0; i < n.childNodes.length; i++) inner += ser(n.childNodes[i]);
    if (t === 'LI') return '\n- ' + inner.trim() + '\n';
    if (t === 'CODE') return '`' + inner + '`';
    return BLOCK.test(t) ? '\n' + inner + '\n' : inner;
  }
  function textOf(el){
    if (!el) return '';
    try {
      if (el.querySelector('pre, .cm-editor')) return ser(el).replace(/\n{3,}/g, '\n\n').trim();
    } catch(e) {}
    var s = el.innerText || el.textContent || '';
    try {
      var pres = Array.prototype.filter.call(el.querySelectorAll('pre, .cm-editor'), function(c){
        return !(c.matches('.cm-editor') && c.closest('pre'));
      });
      for (var j = 0; j < pres.length; j++) {
        var full = codeFull(pres[j]);
        var seen = (pres[j].innerText || '').trim();
        if (!full || !seen || full.length <= seen.length) continue;
        var at = s.indexOf(seen);
        if (at >= 0) s = s.slice(0, at) + '\n```\n' + full + '\n```\n' + s.slice(at + seen.length);
      }
    } catch(e) {}
    try {
      var ts = el.querySelectorAll('table');
      for (var i = 0; i < ts.length; i++) {
        var raw = (ts[i].innerText || '').trim();
        var md = tableMd(ts[i]);
        if (!raw || !md) continue;
        var k = s.indexOf(raw);
        if (k >= 0) s = s.slice(0, k) + '\n' + md + '\n' + s.slice(k + raw.length);
      }
    } catch(e) {}
    return s;
  }
  function findInput(cfg){
    var list = qa(cfg.input).filter(vis);
    if (list.length === 0) {
      list = qa('textarea, [contenteditable=""], [contenteditable="true"], input[type="text"]').filter(vis);
    }
    list.sort(function(a,b){ return b.getBoundingClientRect().bottom - a.getBoundingClientRect().bottom; });
    return list[0] || null;
  }
  function setText(el, text){
    el.focus();
    if (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT') {
      var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, text);
      el.dispatchEvent(new Event('input', {bubbles: true}));
    } else {
      // Rich editors (ProseMirror and friends): select what is inside the box, then type into it like a paste.
      try {
        var sel = window.getSelection();
        var range = document.createRange();
        range.selectNodeContents(el);
        sel.removeAllRanges();
        sel.addRange(range);
      } catch(e) {}
      var ok = false;
      try { ok = document.execCommand('insertText', false, text); } catch(e) {}
      var probe = text.slice(0, 8);
      if (!ok || (el.innerText || el.textContent || '').indexOf(probe) < 0) {
        try {
          var dt = new DataTransfer();
          dt.setData('text/plain', text);
          el.dispatchEvent(new ClipboardEvent('paste', {clipboardData: dt, bubbles: true, cancelable: true}));
        } catch(e) {}
      }
    }
  }
  function enabled(el){ return el && !el.disabled && el.getAttribute('aria-disabled') !== 'true'; }
  function findSend(cfg, input){
    var el = q(cfg.send);
    if (el && vis(el) && enabled(el)) return el;
    var known = qa('button#composer-submit-button, button[data-testid="send-button"], [data-testid*="send"], form button[type="submit"]').filter(function(b){ return vis(b) && enabled(b); });
    if (known.length) return known[known.length - 1];
    // 1.9.177: anywhere on the page, a visible button labelled send/submit (ChatGPT renamed its button; the old
    // selectors and the 9-parent walk both missed it, so the text sat in the box). Pick the one nearest the box.
    try {
      var ir = input.getBoundingClientRect();
      var cands = qa('button, [role="button"]').filter(function(b){
        if (!vis(b) || !enabled(b)) return false;
        var s = ((b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('data-testid') || '') + ' ' + (b.title || '') + ' ' + (b.id || '')).toLowerCase();
        return /send|submit|发送|提交/.test(s) && !/voice|dictat|语音|听写|stop|停止/.test(s);
      });
      cands.sort(function(a, b){
        var ra = a.getBoundingClientRect(), rb = b.getBoundingClientRect();
        return (Math.abs(ra.top - ir.bottom) + Math.abs(ra.right - ir.right)) - (Math.abs(rb.top - ir.bottom) + Math.abs(rb.right - ir.right));
      });
      if (cands.length) return cands[0];
    } catch (e) {}
    var box = input;
    for (var i = 0; i < 9 && box && box.parentElement; i++) {
      box = box.parentElement;
      var btns = qa('button, [role="button"]', box).filter(function(b){ return vis(b) && enabled(b); });
      var named = btns.filter(function(b){
        var t = ((b.getAttribute('aria-label') || '') + ' ' + (b.title || '') + ' ' + (b.className || '') + ' ' + textOf(b)).toLowerCase();
        return t.indexOf('send') >= 0 || t.indexOf('发送') >= 0 || t.indexOf('submit') >= 0;
      });
      if (named.length) return named[named.length - 1];
      // 1.9.176: no longer click "the last button near the box" as a guess: on ChatGPT that is often the voice/dictation button,
      // so the text stayed in the box and nothing was sent. Without a real send button, press Enter instead.
    }
    return null;
  }
  // 1.9.190: quota/limit banners are often plain text in the page (ChatGPT "你已达到…使用上限"), not a dialog
  function limitLine(){
    try {
      // 1.9.210：聊天记录里的字不算（以前用户自己的问题里写了“额度用完”，就被当成网站限额）
      var skip = {};
      try {
        var ms = document.querySelectorAll('[data-message-author-role], [data-testid^="conversation-turn"], .ds-markdown, [class*="message"], [class*="Message"]');
        for (var k = 0; k < ms.length; k++) {
          var ml = (ms[k].innerText || '').split('\n');
          for (var j = 0; j < ml.length; j++) skip[ml[j].trim()] = 1;
        }
      } catch (e2) {}
      var lastQ = String(window.__fdsSent || '');
      var ls = (document.body.innerText || '').split('\n');
      for (var i = ls.length - 1; i >= 0 && i >= ls.length - 40; i--) {
        var t = ls[i].trim();
        if (skip[t] || (t.length > 0 && lastQ.indexOf(t) >= 0)) continue;
        if (t.length > 0 && t.length <= 160 && /达到.{0,10}(使用)?上限|使用限额|额度.{0,6}(用完|不足|耗尽)|usage limit|reached.{0,25}limit|out of (messages|quota)|too many requests|请求(过于|太)频繁/i.test(t)) return t;
      }
    } catch (e) {}
    return '';
  }
  // 1.9.190: something (e.g. DeepSeek's mobile sidebar) covers the input box: tap the dimmed backdrop to close it
  function unblock(input){
    try {
      var r = input.getBoundingClientRect();
      var cx = r.left + r.width / 2, cy = r.top + r.height / 2;
      var hit = document.elementFromPoint(cx, cy);
      if (!hit || input === hit || input.contains(hit) || hit.contains(input)) return false;
      var back = document.elementFromPoint(window.innerWidth - 4, cy);
      if (back && !back.contains(input)) { back.click(); return true; }
      document.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true}));
      return true;
    } catch (e) { return false; }
  }
  function pressEnter(el){
    ['keydown','keypress','keyup'].forEach(function(type){
      el.dispatchEvent(new KeyboardEvent(type, {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true, cancelable:true}));
    });
  }
  function isGenerating(cfg){
    if (cfg.generating && qa(cfg.generating).some(vis)) return true;
    return qa('[aria-label*="Stop" i], [aria-label*="停止"], [title*="停止"], [title*="Stop" i]').some(vis);
  }
  function dismissPopups(){
    try {
      var body = (document.body && (document.body.innerText || '')) || '';
      if (!/你更喜欢哪个|更喜欢哪个选项|Which response do you prefer|which do you prefer/i.test(body)) return false;
      var btns = Array.prototype.slice.call(document.querySelectorAll('button, [role="button"]'));
      for (var i = 0; i < btns.length; i++) {
        var t = (btns[i].innerText || btns[i].textContent || '').trim();
        if ((t === '跳过' || /^skip$/i.test(t)) && vis(btns[i])) { btns[i].click(); return true; }
      }
    } catch(e) {}
    return false;
  }
    var api = {v: 10};
  // One answer can be split into several reply blocks (thinking, tool use, then more text).
  // Take every reply block after our last message, not only the last block.
  function turnText(replies){
    var strip = function(s){ return s.replace(/^\s*(ChatGPT 说|ChatGPT said)[:：]\s*/, ''); };
    try {
      var users = qa('[data-message-author-role="user"], [data-turn="user"]');
      var lastUser = users.length ? users[users.length - 1] : null;
      var mine = lastUser ? replies.filter(function(e){
        return e !== lastUser && !lastUser.contains(e) && !e.contains(lastUser) &&
          (lastUser.compareDocumentPosition(e) & Node.DOCUMENT_POSITION_FOLLOWING);
      }) : [];
      // Drop blocks nested in another chosen block, so nothing is read twice.
      mine = mine.filter(function(e){ return !mine.some(function(o){ return o !== e && o.contains(e); }); });
      if (mine.length > 1) return mine.map(function(e){ return strip(textOf(e)).trim(); }).filter(function(s){ return s.length; }).join('\n\n');
    } catch (e) {}
    return strip(textOf(replies[replies.length - 1]));
  }
  api.status = function(cfg){
    dismissPopups();
    var input = findInput(cfg);
    var replies = qa(cfg.reply).filter(function(e){ return textOf(e).trim().length > 0; });
    if (!replies.length) {
      // The recipe's reply selector found nothing (the site changed?): try the usual shapes of an AI reply.
      var units = qa('[data-content-search-unit-key]').filter(function(e){ var t = textOf(e).trim(); return vis(e) && t.length > 0 && !/^(你说|You said)[:：]/.test(t); });
      if (units.length) replies = units;
      var generic = ['[data-message-author-role="assistant"]', '[data-turn="assistant"]', 'section[data-turn="assistant"]', '[data-testid*="assistant"]', '[class*="markdown"]', '.prose', '[class*="message-content"]', '[class*="answer"]'];
      for (var gi = 0; gi < generic.length && !replies.length; gi++) {
        replies = qa(generic[gi]).filter(function(e){ return vis(e) && textOf(e).trim().length > 0; });
      }
    }
    var diffText = '';
    if (!replies.length && window.__fdsAnchor) {
      // Last resort when no selector matches: the text that follows our own message on the page.
      // A long message of ours may be shown cut short, so the end of it may be missing: then anchor on its start,
      // and drop every line that is just part of what we sent (including "show more" and the dots).
      try {
        var all = (document.body.innerText || '');
        var start = -1;
        var at = all.lastIndexOf(window.__fdsAnchor);
        if (at >= 0) start = at + window.__fdsAnchor.length;
        else if (window.__fdsHead) {
          var hd = all.lastIndexOf(window.__fdsHead);
          if (hd >= 0) start = hd + window.__fdsHead.length;
        }
        if (start >= 0) {
          var rest = all.slice(start);
          // The reply ends where the page's own footer starts ("ChatGPT can make mistakes", "answer finished" and so on).
          var cutAt = rest.length;
          var ends = ['ChatGPT 可能会出错', 'ChatGPT 也可能会犯错', 'ChatGPT can make mistakes', '最新一条回复', '回答已完成', 'Latest reply', 'Answer complete'];
          for (var ei = 0; ei < ends.length; ei++) { var ci = rest.indexOf(ends[ei]); if (ci >= 0 && ci < cutAt) cutAt = ci; }
          rest = rest.slice(0, cutAt);
          var noise = /^(询问 ?ChatGPT|Ask ChatGPT|ChatGPT 也可能会犯错.*|ChatGPT 可能会出错.*|ChatGPT can make mistakes.*|用 .{0,24} 应对.*|升级至 ?Pro.*|升级到.*|Upgrade to .*|复制|Copy|分享|Share|重新生成|Regenerate|开始语音|听写|添加文件等内容|升级订阅|跳转到内容|[+＋]|好的回复|不好的回复|更多操作|切换模型|\.\.\.|…|显示更多|显示较少|Show more|Show less|你说：|ChatGPT 说：)$/i;
          var sentText = window.__fdsSent || '';
          diffText = rest.split('\n').map(function(l){ return l.trim(); }).filter(function(l){
            if (!l || noise.test(l) || /对话对你有帮助吗|conversation helpful so far/i.test(l)) return false;
            if (l.length >= 4 && sentText.indexOf(l) >= 0) return false;
            return true;
          }).join('\n');
        }
      } catch (e) {}
    }
    var pageError = '';
    try {
      var ls = (document.body.innerText || '').split('\n');
      for (var li = ls.length - 1; li >= 0 && li >= ls.length - 60; li--) {
        var lt = ls[li].trim();
        // 问题或回答里本来就有这句话的不算网页出错
        if (lt.length > 0 && lt.length <= 80 && (window.__fdsSent || '').indexOf(lt) < 0 && !(replies.length ? turnText(replies) : diffText).includes(lt) && /账户已切换|account (has )?(been )?switched|Something went wrong|出现了问题|出错了，请|发生错误|Network error|请重新发送消息|Error in message stream/i.test(lt)) { pageError = lt; break; }
      }
    } catch (e) {}
    var path = location.pathname || '';
    var loggedOut = !!(cfg.login && qa(cfg.login).some(vis)) || /sign[_-]?in|log[_-]?in|passport/i.test(path);
    var human = !!(cfg.human && qa(cfg.human).some(vis)) || /just a moment|attention required|请稍候|人机验证/i.test(document.title || '');
    var limitText = '';
    try {
      var alerts = document.querySelectorAll('[role=alert],[role=dialog],[class*=toast],[class*=Toast],[class*=modal],[class*=Modal],[class*=dialog],[class*=popup]');
      for (var i = 0; i < alerts.length && i < 20; i++) {
        if (!vis(alerts[i])) continue;
        var tx = textOf(alerts[i]);
        if (tx && tx.length <= 300) { limitText += tx + ' | '; }
      }
    } catch (e) {}
    return JSON.stringify({
      limitText: limitText.slice(0, 600), pageError: pageError, ready: !!input, url: location.href, title: document.title || '',
      loggedOut: loggedOut, human: human, generating: isGenerating(cfg),
      replies: replies.length || (diffText ? 1 : 0), last: replies.length ? turnText(replies) : diffText, diffUsed: !replies.length && !!diffText, genericUsed: !qa(cfg.reply).length && replies.length > 0
    });
  };
  api.send = function(cfg, text, mode){
    dismissPopups();
    var input = findInput(cfg);
    if (!input) return JSON.stringify({ok: false, err: 'no input'});
    var lim = limitLine();
    if (lim) return JSON.stringify({ok: false, err: 'limit', limit: lim});
    unblock(input);
    setText(input, text);
    window.__fdsSent = String(text);
    window.__fdsAnchor = String(text).trim().slice(-40);
    window.__fdsHead = String(text).trim().slice(0, 30);
    var tries = 0;
    // The send button often appears a moment after the text lands (the page has to notice it), so look a few times.
    (function attempt(){
      try {
        var btn = (mode === 'enter') ? null : findSend(cfg, input);
        if (btn) { btn.click(); return; }
      } catch(e) {}
      tries++;
      if (tries < 12) { setTimeout(attempt, 250); return; }
      try { input.focus(); pressEnter(input); } catch(e) {}
    })();
    return JSON.stringify({ok: true});
  };
  function inputText(input){ return (input.tagName === 'TEXTAREA' || input.tagName === 'INPUT') ? (input.value || '') : textOf(input); }
  // 发完后检查：pending=字还在输入框里没发出去；lost=输入框空了但页面上也找不到我们的话；sent=已经发出
  api.sentState = function(cfg){
    var input = findInput(cfg);
    var head = window.__fdsHead || '';
    var t = input ? inputText(input).trim() : '';
    // 1.9.174: text still in the box means it has not been sent, whatever the page body says (the body includes the box itself).
    if (t.length > 0) { var lm = limitLine(); return JSON.stringify(lm ? {s: 'limit', t: lm} : {s: 'pending'}); }
    var body = (document.body.innerText || '');
    if (head && (body.indexOf(head) >= 0 || body.indexOf(window.__fdsAnchor || '\u0001') >= 0)) return JSON.stringify({s: 'sent'});
    return JSON.stringify({s: t.length > 0 ? 'sent' : 'lost'});
  };
  // 1.9.179: where the send button is (CSS px, relative to the viewport), so Kotlin can tap it with a real touch.
  // ChatGPT ignores synthetic click()/Enter from scripts; a real touch on the WebView works like a finger.
  api.sendRect = function(cfg){ try { return sendRect0(cfg); } catch (e) { return JSON.stringify({ok: false, err: String(e).slice(0, 200)}); } };
  function sendRect0(cfg){
    var input = findInput(cfg);
    var b = input ? findSend(cfg, input) : null;
    if (!b) {
      // 1.9.183: findSend's visibility rules can reject a real, tappable button. Here we only need its position:
      // take the last button labelled send that has a size on screen and is not disabled.
      var all = qa('button, [role="button"]').filter(function(x){
        var s = ((x.getAttribute('aria-label') || '') + ' ' + (x.getAttribute('data-testid') || '')).toLowerCase();
        var r = x.getBoundingClientRect();
        return r.width > 0 && r.height > 0 && !x.disabled && /(^|\s)(send|发送)|send-button|submit/.test(s);
      });
      b = all.length ? all[all.length - 1] : null;
    }
    if (!b && input) {
      // 1.9.190: icon-only send buttons with no label (DeepSeek): the right-most, lowest clickable element with an icon in the composer
      var box = input, best = null, score = -1, ir = input.getBoundingClientRect();
      for (var i = 0; i < 6 && box.parentElement; i++) box = box.parentElement;
      qa('button, [role="button"], div, span', box).forEach(function(x){
        if (!x.querySelector || !x.querySelector('svg') || x.contains(input)) return;
        var r = x.getBoundingClientRect();
        if (r.width < 16 || r.width > 80 || r.height < 16 || r.height > 80) return;
        if (r.top < ir.top - 10) return;
        if (x.getAttribute('aria-disabled') === 'true' || x.disabled) return;
        var sc = r.right + r.bottom;
        if (sc > score) { score = sc; best = x; }
      });
      b = best;
    }
    if (!b) return JSON.stringify({ok: false});
    var r = b.getBoundingClientRect();
    return JSON.stringify({ok: true, x: r.left + r.width / 2, y: r.top + r.height / 2, dpr: window.devicePixelRatio || 1});
  }
  api.kick = function(cfg, text){
    var input = findInput(cfg);
    if (!input) return JSON.stringify({ok: false});
    if (inputText(input).trim().length === 0) setText(input, text);
    setTimeout(function(){
      try {
        var btn = findSend(cfg, input);
        if (btn) btn.click(); else { input.focus(); pressEnter(input); }
      } catch(e) {}
    }, 400);
    return JSON.stringify({ok: true});
  };
  api.diagnose = function(cfg){
    function brief(el){
      var r = el.getBoundingClientRect();
      return {tag: el.tagName, id: el.id || '', cls: String(el.className || '').slice(0, 60),
              ph: (el.getAttribute('placeholder') || '').slice(0, 30), vis: vis(el), w: Math.round(r.width), h: Math.round(r.height)};
    }
    var inputs = qa('textarea, [contenteditable=""], [contenteditable="true"], input').slice(0, 6).map(brief);
    var input = findInput(cfg);
    var btns = [];
    if (input) {
      var box = input;
      for (var i = 0; i < 8 && box.parentElement; i++) box = box.parentElement;
      btns = qa('button, [role="button"]', box).slice(-10).map(function(b){
        return {tag: b.tagName, label: ((b.getAttribute('aria-label') || '') + '|' + (b.title || '') + '|' + textOf(b)).slice(0, 30), cls: String(b.className || '').slice(0, 40), vis: vis(b)};
      });
    }
    var cand = qa('[class*="markdown"], [class*="message"], [class*="answer"], [class*="reply"]').slice(-6).map(function(e){
      return {tag: e.tagName, cls: String(e.className || '').slice(0, 50), len: textOf(e).length};
    });
    var blocks = [];
    try {
      var main = document.querySelector('main') || document.body;
      var leafs = qa('p, li, div, span', main).filter(function(e){
        var t = textOf(e).trim();
        if (t.length < 12 || !vis(e)) return false;
        for (var k = 0; k < e.children.length; k++) { if (textOf(e.children[k]).trim().length >= t.length * 0.8) return false; }
        return true;
      }).slice(-8);
      blocks = leafs.map(function(e){
        var chain = [], n = e;
        for (var d = 0; d < 5 && n && n !== document.body; d++, n = n.parentElement) {
          var da = [];
          for (var a = 0; a < n.attributes.length && da.length < 3; a++) { if (n.attributes[a].name.indexOf('data-') === 0) da.push(n.attributes[a].name + '=' + String(n.attributes[a].value).slice(0, 20)); }
          chain.push(n.tagName.toLowerCase() + '.' + String(n.className || '').slice(0, 40) + (da.length ? '[' + da.join(',') + ']' : ''));
        }
        return {len: textOf(e).trim().length, head: textOf(e).trim().slice(0, 14), chain: chain};
      });
    } catch (e) {}
    var sb = input ? findSend(cfg, input) : null;
    return JSON.stringify({url: location.href, title: document.title, sendFound: !!sb, blocks: blocks, sendLabel: sb ? ((sb.getAttribute('aria-label') || '') + '|' + (sb.getAttribute('data-testid') || '')) : '', inputs: inputs, buttons: btns, replyCandidates: cand,
                           replyCount: qa(cfg.reply).length, roles: qa('[data-message-author-role],[data-turn]').slice(-6).map(function(e){ return {tag: e.tagName, role: e.getAttribute('data-message-author-role') || e.getAttribute('data-turn') || '', len: textOf(e).length}; }), bodyTail: textOf(document.body).slice(-500)});
  };
  window.__fds = api;
  window.__fdsText = textOf;
})();
"""
}
