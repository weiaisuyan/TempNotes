/* ============================================================
   随记 v2 · 前端  (build 2026-11-08-1410)
   JS → C#：chrome.webview.postMessage("cmd|a|b…")
   C# → JS：window.api.*
   ============================================================ */
(function () {
  "use strict";

var APPJS_VER = "2026-12-23-2853.6";
  window.__appjsVer = APPJS_VER;

  /* ---------- DOM ---------- */
  var listEl = document.getElementById("list");
  var wrapEl = document.querySelector(".list-wrap");
  var topBtn = document.getElementById("totop");
  var doneBtn = document.getElementById("todone");
  var inputEl = document.getElementById("composer");
  var composerWrap = document.querySelector(".composer-wrap");
  var composerHint = document.getElementById("composerHint");
  var composerClear = document.getElementById("composerClear");
  var hintEl = document.getElementById("hint");
  var searchBar = document.getElementById("searchbar");
  var batchBar = document.getElementById("batchbar");
  var colorPop = document.getElementById("colorpop");
  var priPop = document.getElementById("pripop");
  var settingsPanel = document.getElementById("settings");
  var trashPanel = document.getElementById("trashpanel");
  var trashList = document.getElementById("trashlist");

  /* ---------- 状态 ---------- */
  var notes = [];
  var trash = [];
  var trashAtts = [];   // 回收站里的附件（从待办上摘下来的，文件还在）
  var selectedId = null;
  var editingId = null;
  var sortable = null;
  var sortables = [];
  var hintTimer = null;
  var batchMode = false;
  var batchSel = {};
  var query = "";
  /* v2835：卡片里最多渲染这么多字符。
     起因是有人把 158 万字符的会话记录存成了待办：整篇塞进 DOM 后一次重建要 1.3–1.9s
     （4.9 万个节点、3.75MB HTML），而界面上本来也只显示 15 行。
     超过这个数就只渲染前面一段 + 一条「全文 N 字 · 展开」，点开走大文本查看器。 */
  var TEXT_LIMIT = 1200;
  /* v2813：优先级名称（= 颜色的名字，最多 5 字）与筛选态。
     labels 的索引与 NOTE_COLORS 一一对应，由 C# 的 labels.json 推下来（window.api.setState）；
     fkey 是纯前端视图态：null=全部 / 颜色 hex / "__none__"=没设优先级，绝不落盘。 */
  var labels = ["", "", "", "", "", "", "", "", "", ""];
  var fkey = null;
  var stripEl = document.getElementById("fstrip");
  var _nmTimer = 0;        // 设置里改名后重绘卡片的防抖
  var _fDragPt = null;     // 筛选视图里「想拖」的起点（用来弹提醒）
var settings = { palette: 9, topmost: false, autoStart: false, rightDone: true, closeToTray: false, ocrEngine: "baidu", ocrKey: "", ocrSecret: "", ocrSpaceKey: "" };
  var lastOrderSnap = null;
  var undoStopTimer = null;

  /* ---------- 通信 ---------- */
  function send(m) {
    if (window.chrome && window.chrome.webview) {
      window.chrome.webview.postMessage(m);
      return true;
    }
    return false;
  }

  /* ---------- 诊断：空 catch 统一落到 bridge.log ----------
     以前空 catch 把异常整个吞掉：界面表现成「点了没反应」「偶发失效」，而 bridge.log 里一个字都没有，
     只能靠复现猜。现在每个空 catch 记一条，带位置和错误消息。

     三条硬约束（改了就等于回到老路）：
       1. diag 自己绝不抛 —— 内部全程 try 包住，否则会顶掉本来该继续执行的流程；
       2. 同一位点 5 秒内只记一条 —— 有些能力检测是「每次都抛」的，不限流会刷爆 bridge.log 和磁盘；
       3. 全程最多 200 条 —— 到顶就停，宁可少记也不拖慢界面。
     位点是 app.js 的行号（替换时记下的；之后增删行会让它偏移，配合错误消息够定位）。
     想在控制台临时关掉：window.__diagOff = true */
  var _diagSeen = {}, _diagCount = 0;
  function diag(where, e) {
    try {
      if (window.__diagOff || _diagCount >= 200) return;
      var now = Date.now();
      if (_diagSeen[where] && now - _diagSeen[where] < 5000) return;
      _diagSeen[where] = now;
      _diagCount++;
      var msg = (e && (e.message || e.name)) || String(e);
      send("dbg|catch " + where + " " + String(msg).replace(/[|\r\n]/g, " ").slice(0, 200));
    } catch (e2) { }
  }

  /* 首次加载时 DOMContentLoaded 可能早于 WebView2 注入 chrome.webview，
     直接 send 会静默丢失（表现为 C# 收不到 ready、列表空白），所以启动消息带重试。 */
  function sendRetry(m, tries) {
    tries = tries || 0;
    if (send(m)) return;
    if (tries > 60) return;
    setTimeout(function () { sendRetry(m, tries + 1); }, 50);
  }

  /* v2812：把「用户正在编辑 / 正在拖拽」告诉 C#。
     C# 那边每秒会扫一次磁盘，但绝不能在用户打字、拖卡片、输入法组词时重绘，
     否则光标会跳、拖动会断。这里只在状态真的变化时才发一条消息，开销可忽略。 */
  var _busySent = false;
  var _lastTypingAt = 0;
  function _markTyping() { _lastTypingAt = Date.now(); }
  function _isEditingNow() {
    var a = document.activeElement;
    if (!a) return false;
    var focused = a.tagName === "TEXTAREA" || a.tagName === "INPUT";
    if (!focused) {
      try { focused = !!(a.closest && a.closest("[contenteditable='true']")); } catch (e) { focused = false; }
    }
    if (!focused) return false;
    // 以前只要焦点还在输入框就算「正在编辑」，于是一整天不刷新：
    // 双机场景下另一台改了，这边点着输入框就永远不更新。改成「最近 1.2 秒真的在打字」。
    return (Date.now() - _lastTypingAt) < 1200;
  }
  function _syncBusy() {
    var busy = false;
    try { busy = _isEditingNow() || !!_sortDragging || !!_attDrag; } catch (e) { busy = _isEditingNow(); }
    if (busy === _busySent) {
      // 忙态要定期复核：停手 1.2 秒后应自动放开，否则 C# 永远收不到 busy|0。
      if (busy) setTimeout(_syncBusy, 1300);
      return;
    }
    _busySent = busy;
    try { send("busy|" + (busy ? "1" : "0")); } catch (e2) { diag("L127", e2); }
    if (busy) setTimeout(_syncBusy, 1300);
  }
  function _syncBusySoon() { setTimeout(_syncBusy, 40); }
  document.addEventListener("focusin", _syncBusySoon, true);
  document.addEventListener("focusout", _syncBusySoon, true);
  document.addEventListener("compositionstart", _syncBusySoon, true);
  document.addEventListener("compositionend", _syncBusySoon, true);
  document.addEventListener("keydown", _markTyping, true);
  document.addEventListener("compositionupdate", _markTyping, true);
  document.addEventListener("input", function () { _markTyping(); setTimeout(_syncBusy, 150); }, true);
  document.addEventListener("mouseup", _syncBusySoon, true);
  document.addEventListener("keyup", function () { setTimeout(_syncBusy, 250); }, true);
  window.addEventListener("blur", function () { setTimeout(_syncBusy, 120); });

  if (window.chrome && window.chrome.webview) {
    window.chrome.webview.addEventListener("message", function (e) {
      var mm = String(e.data == null ? "" : e.data);

      if (mm.indexOf("vcursor|") === 0) {
        var vv = parseFloat(mm.split("|")[1]);
        if (!isNaN(vv)) _virtualY = vv;
        return;
      }
      // C# 发现左键已经松开（可能松在窗口外，Chromium 收不到 mouseup），
      // 补一次合成事件让 SortableJS 正常收尾，否则拖动状态会卡死。
      // 注意：本项目的 Sortable 走 PointerEvent（supportPointer=true），
      // 它监听的是 pointerup，不是 mouseup —— 只补 mouseup 收不了尾，
      // 这正是「松手了还在滑、底边红框一直闪」的根因。
      if (mm === "mouseup") {
        if (_sortDragging) forceFinishSortDrag();
        else {
          try {
            document.dispatchEvent(new MouseEvent("mouseup", { bubbles: true, cancelable: true }));
          } catch (err) { diag("L161", err); }
        }
      }
    });
  }

  /* ---------- 小工具 ---------- */
  function on(id, fn) { var el = document.getElementById(id); if (el) el.onclick = fn; return el; }
  function showHint(t, ms) {
    if (!hintEl) return;

    hintEl.classList.add("show");
    hintEl.textContent = t;

    // 用 Web Animations API：每次都是新建一个动画实例 → 一定会重播。
    // 之前靠 class 重排触发 CSS animation，连点几次后浏览器会合并样式变更，动画就不播了。
    try {
      if (hintEl._anim) { hintEl._anim.cancel(); hintEl._anim = null; }
      hintEl._anim = hintEl.animate(
        [
          { opacity: 0, transform: "translateX(-50%) translateY(12px) scale(.95)" },
          { opacity: 1, transform: "translateX(-50%) translateY(0) scale(1)" }
        ],
        { duration: 340, easing: "cubic-bezier(.22,1,.36,1)", fill: "none" }
      );
    } catch (e) { diag("L186", e); }

    if (hintTimer) clearTimeout(hintTimer);
    hintTimer = setTimeout(function () {
      hintEl.classList.remove("show");
    }, ms || 1800);
  }

  function esc(s) {
    return String(s == null ? "" : s).replace(/[&<>"']/g, function (c) {
      return { "&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;" }[c];
    });
  }

  /* ---------- 真实进度条（和 .hint 同一个位置） ----------
     拖入大文件时，用户唯一想知道的是「还在处理吗、到哪了」。
     能拿到真实数字的地方就给真实数字，拿不到的地方给「在处理中」的横扫条：
       · 系统把文件交给页面（微信聊天记录几百 MB）→ 无回调，横扫条
       · 页面分片上传 → 真实字节数，百分比
       · C# 解压 + 建待办 → 真实条数，第 N/M 条 */
  var _progEl = null, _progHideTimer = 0;
  function progEnsure() {
    if (_progEl && _progEl.parentNode) return _progEl;
    _progEl = document.createElement("div");
    _progEl.id = "prog";
    _progEl.innerHTML = '<div class="pgt"></div><div class="pgs"></div>' +
                        '<div class="pgb"><i></i></div>';
    /* 等太久（源文件读不出来）时这张卡本身变成「取消」按钮：
       点一下 = 把这一批没传完的 token 全 upcancel，卡片立刻收掉。 */
    _progEl.addEventListener("click", function () {
      if (!_progEl.__cancelable) return;
      _progEl.__cancelable = false;
      cancelUploads("已取消上传");
    });
    document.body.appendChild(_progEl);
    return _progEl;
  }
  function progShow(title, sub, pct) {
    try {
      var el = progEnsure();
      el.querySelector(".pgt").textContent = title || "";
      el.querySelector(".pgs").textContent = sub || "";
      var bar = el.querySelector(".pgb i");
      if (pct == null) {
        el.classList.add("ind");
      } else {
        el.classList.remove("ind");
        bar.style.width = Math.max(0, Math.min(100, pct)).toFixed(1) + "%";
      }
      el.style.pointerEvents = el.__cancelable ? "auto" : "none";
      el.style.cursor = el.__cancelable ? "pointer" : "";
      el.classList.add("show");
      clearTimeout(_progHideTimer);
    } catch (e) { diag("L239", e); }
  }
  function progHide(delay) {
    clearTimeout(_progHideTimer);
    _progHideTimer = setTimeout(function () {
      if (_progEl) _progEl.classList.remove("show");
    }, delay == null ? 800 : delay);
  }
  function fmtMB(bytes) {
    if (!bytes) return "0 MB";
    if (bytes >= 1073741824) return (bytes / 1073741824).toFixed(1) + " GB";
    return (bytes / 1048576).toFixed(bytes >= 10485760 ? 0 : 1) + " MB";
  }

  /* 页面里任何未捕获异常都写进 bridge.log（以前是纯静默：卡片灰了不动、
     整个列表不再刷新，日志里一个字都没有，只能靠重启恢复）。 */
  function logJsError(where, e) {
    try {
      var msg = (e && (e.message || e)) + "";
      var st = (e && e.stack) ? String(e.stack).split("\n").slice(0, 3).join(" | ") : "";
      send("dbg|JS 异常 @" + where + " : " + msg.slice(0, 200) + (st ? (" || " + st.slice(0, 300)) : ""));
    } catch (e2) { diag("L260", e2); }
  }
  window.addEventListener("error", function (ev) {
    logJsError("window.onerror", ev && (ev.error || ev.message));
  });
  window.addEventListener("unhandledrejection", function (ev) {
    logJsError("promise", ev && ev.reason);
  });
  function fmtTime(ms) {
    if (!ms) return "";
    var d = new Date(ms);
    return String(d.getHours()).padStart(2,"0") + ":" + String(d.getMinutes()).padStart(2,"0");
  }
  function fmtStamp(ms) {
    if (!ms) return "";
    var d = fmtDay(ms), t = fmtTime(ms);
    return d ? (d + " " + t) : t;
  }

  function searchTerms(q) {
    return String(q == null ? "" : q)
      .normalize("NFKC")
      .toLowerCase()
      .replace(/[\u0300-\u036f]/g, "")
      .trim()
      .split(/\s+/)
      .filter(function (x, i, arr) { return x && arr.indexOf(x) === i; });
  }
  /* v2835：搜索用的 haystack 缓存。
     以前每敲一个键都把每条笔记重新 normalize("NFKC")+toLowerCase() 一遍，
     那条 158 万字符的笔记一次就要 2 秒；现在按 id + 变更指纹缓存，全文照样能搜到，
     只在内容真的变了之后重算一次。 */
  var _hayCache = {};
  function hayStamp(n) {
    var ls = linksOf(n), st = (n.updated || 0) + "|" + String(n.text || "").length + "|" + ((n.atts || []).length) + "|L" + ls.length;
    for (var i = 0; i < ls.length; i++) st += "|" + String(ls[i].url || "").length + "," + String(ls[i].title || "").length + "," + String(ls[i].author || "").length;
    return st;
  }
  function noteHaystack(n) {
    var key = n.id || "";
    var stamp = hayStamp(n);
    var c = _hayCache[key];
    if (c && c.stamp === stamp) return c.hay;
    var parts = [n.text || "", n.display || ""];
    linksOf(n).forEach(function (lk) { parts.push(lk.title || "", lk.author || "", lk.url || ""); });
    (n.atts || []).forEach(function (a) { if (a && a.name) parts.push(a.name); });
    var hay = parts.join("\n").normalize("NFKC").toLowerCase().replace(/[\u0300-\u036f]/g, "");
    _hayCache[key] = { stamp: stamp, hay: hay };
    return hay;
  }
  /* 空闲时预先把长文的 haystack 建好，第一次搜索就不用等那一下 */
  var _hayTimer = 0;
  function warmHaystacks(arr) {
    clearTimeout(_hayTimer);
    _hayTimer = setTimeout(function () {
      var list = (arr || notes).filter(function (n) { return String(n.text || "").length > 50000; });
      var i = 0;
      (function step() {
        var t0 = performance.now();
        while (i < list.length && performance.now() - t0 < 30) { noteHaystack(list[i]); i++; }
        if (i < list.length) setTimeout(step, 16);
      })();
    }, 2500);
  }
  function noteMatches(n, terms) {
    if (!terms || !terms.length) return true;
    var hay = noteHaystack(n);
    for (var i = 0; i < terms.length; i++) if (hay.indexOf(terms[i]) < 0) return false;
    return true;
  }
  function rxEsc(s) {
    return String(s).replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  }
  /* ---------- Markdown 渲染（常用子集） ----------
     顺序很重要：先整段转义，再把 ``` 围栏块 / `行内代码` 抽成占位符，
     否则里面的 * _ # > 会被后面的大胆/斜体/块级规则吃掉。
     支持：# 标题 1-6、**粗** __粗__、*斜* _斜_、~~删除~~、`代码`、
           ```围栏代码块```、> 引用、- / * / + 无序、1. 有序、
           - [ ] / - [x] 任务项、--- 分隔线、[文字](http…) 链接。
     搜索态（query 非空）仍然走 hlText 的纯文本高亮 —— 高亮要按字符定位，
     套在解析后的 HTML 上会错位。 */
  /* v2835：超长正文的截断与字数显示 */
  function clipText(t, limit) {
    var s = String(t == null ? "" : t);
    if (!limit || s.length <= limit) return s;
    var head = s.slice(0, limit);
    // 截断点落在未闭合的 ``` 围栏里时补一个收尾，否则剩下半个代码块会被当成整段代码
    if (((head.match(/```/g) || []).length) % 2) head += "\n```\n";
    return head;
  }
  function isClipped(n) {
    return !!n && String(noteFullText(n)).length > TEXT_LIMIT;
  }
  function fmtChars(n) {
    n = n || 0;
    if (n >= 10000) return (Math.round(n / 1000) / 10).toString().replace(/\.0$/, "") + " 万";
    return String(n).replace(/\B(?=(\d{3})+(?!\d))/g, ",");
  }

  /* v2835：回收站列表的一行预览。先截断再压缩空白，别对 158 万字符跑正则。 */
  var TRASH_PREVIEW = 120;
  function trashPreview(t) {
    var s = String(t == null ? "" : t);
    if (s.length > 400) s = s.slice(0, 400);
    s = s.replace(/[\s\u00a0]+/g, " ").trim();
    if (!s) return "（无正文）";
    return s.length > TRASH_PREVIEW ? s.slice(0, TRASH_PREVIEW) + "…" : s;
  }

  function mdHtml(t) {
    var stash = [];
    function keep(html) {
      var k = "\u0000" + stash.length + "\u0000";
      stash.push(html);
      return k;
    }
    var s = esc(t == null ? "" : t);

    // 1) 围栏代码块
    s = s.replace(/```([a-zA-Z0-9_+-]*)\n([\s\S]*?)```/g, function (m, lang, code) {
      var body = code.replace(/\n$/, "");
      return keep('<pre class="md-pre"><code>' + body + "</code></pre>");
    });
    // 2) 行内代码
    s = s.replace(/`([^`\n]+)`/g, function (m, c) {
      return keep('<code class="md-inline">' + c + "</code>");
    });

    /* URL 先抠出来存着，强调规则跑完再放回去。
       以前 `_..._` 会把 URL 里的下划线当斜体标记：既吃掉下划线，
       又会把 <i> 塞进 [标题](url) 的 url 里 → 属性被写坏 + 标签不成对，
       不成对的 <i> 会被浏览器跨元素重开，把后面所有卡片的正文和附件全包进斜体。
       实测一次能泄漏出几十个 <i>，附件块因此被挤成行内宽度、缩略图跑到卡片外。 */
    function inline(x) {
      var urls = [];
      /* v2843：URL 的字符集里必须排除 `*`。
         以前 `**https://…**` 这一行（链接卡的标题行）会把 URL 后面那对 `**`
         一起吞进占位符，粗体规则拿到时已经不成对 ⇒ 星号原样显示、也不加粗。
         `*` 在未编码的 URL 里本来就不合法，排除它零风险。
         `~` 仍然允许（`https://…/~user/` 是真实存在的写法），
         只把结尾的 `~` 当作强调标记退回给后面的删除线规则。 */
      x = x.replace(/https?:\/\/[^\s"'<>)\]*]+/g, function (m) {
        var tail = "";
        var mt = /[.,;:!?。，；：！？~]+$/.exec(m);
        if (mt) { tail = mt[0]; m = m.slice(0, m.length - tail.length); }
        var k = "\u0001" + urls.length + "\u0001";
        urls.push(m);
        return k + tail;
      });

      x = x
        .replace(/\*\*([^*\n]+)\*\*/g, "<b>$1</b>")
        /* 下划线强调只认「两侧是空白/标点」的写法：
           文件名 img_v3_0217h_…、URL 里的 __biz=… 都不该变成斜体 */
        .replace(/(^|[\s(\[{（【《:：,，。、;；!！?？])__([^_\n]+)__(?=$|[\s)\]{}）】》:：,，。、;；!！?？])/g,
          "$1<b>$2</b>")
        .replace(/(^|[^*])\*([^*\n]+)\*/g, "$1<i>$2</i>")
        .replace(/(^|[\s(\[{（【《:：,，。、;；!！?？])_([^_\n]+)_(?=$|[\s)\]{}）】》:：,，。、;；!！?？])/g,
          "$1<i>$2</i>")
        .replace(/~~([^~\n]+)~~/g, "<del>$1</del>");

      x = x.replace(/\u0001(\d+)\u0001/g, function (m, i) { return urls[+i]; });

      return x
        .replace(/&lt;(https?:\/\/[^\s&]+)&gt;/g,
          '<a class="md-a" data-href="$1" title="$1">$1</a>')
        .replace(/\[([^\]\n]+)\]\((https?:\/\/[^\s)]+)\)/g,
          '<a class="md-a" data-href="$2" title="$2">$1</a>');
    }

    /* 保险：强调标签必须成对。多出来的闭合标签丢掉，没闭合的开标签删掉。
       只要有半个标签漏进 innerHTML，浏览器就会跨元素重开它，
       一张卡片的斜体就能污染整屏（附件被包进行内上下文 → 缩略图跑位）。 */
    function balanceEmph(html) {
      var stack = [], out = "", last = 0, m;
      var re = /<(\/?)(i|b|del)>/g;
      while ((m = re.exec(html)) !== null) {
        out += html.slice(last, m.index);
        last = re.lastIndex;
        if (!m[1]) {
          stack.push({ tag: m[2], pos: out.length });
          out += m[0];
        } else {
          var k = -1;
          for (var j = stack.length - 1; j >= 0; j--) {
            if (stack[j].tag === m[2]) { k = j; break; }
          }
          if (k < 0) continue;          // 多余的闭合标签：丢掉
          stack.length = k;             // 同时闭合它后面的嵌套
          out += m[0];
        }
      }
      out += html.slice(last);
      if (stack.length) {
        var res = "", p = 0;
        for (var q = 0; q < stack.length; q++) {
          res += out.slice(p, stack[q].pos);
          p = stack[q].pos + ("<" + stack[q].tag + ">").length;
        }
        res += out.slice(p);
        out = res;
      }
      return out;
    }

    var lines = s.split("\n");
    var out = [], list = null, buf = [];
    function closeList() {
      if (!list) return;
      var tag = list.task ? "ul" : list.tag;
      out.push("<" + tag + ' class="' + (list.task ? "md-tasks" : "md-list") + '">' +
        list.items.join("") + "</" + tag + ">");
      list = null;
    }
    function flushPara() {
      if (!buf.length) return;
      out.push("<p>" + buf.join("<br>") + "</p>");
      buf = [];
    }
    function ensureList(tag, task, nested) {
      if (nested && list) { list.nest = true; return; }
      if (!list || list.tag !== tag || list.task !== task) {
        closeList();
        list = { tag: tag, task: task, items: [], nest: false };
      } else list.nest = false;
    }
    function pushLi(html) {
      if (!list) return false;
      if (list.nest && list.items.length) {
        // 缩进 2 空格以上的项挂进上一个 <li>，只支持一层（再深也只当同一层）
        var prev = list.items[list.items.length - 1];
        if (/<\/ul><\/li>$/.test(prev)) {
          // 上一条已经带嵌套列表 → 继续往那个 <ul> 里追加，别开第二个
          list.items[list.items.length - 1] = prev.replace(/<\/ul><\/li>$/, html + "</ul></li>");
        } else {
          list.items[list.items.length - 1] =
            prev.replace(/<\/li>$/, '<ul class="md-list">' + html + "</ul></li>");
        }
        return true;
      }
      list.items.push(html);
      return true;
    }

    /* ---- GFM 表格 ---- */
    function isSepRow(row) {
      var t = String(row).trim();
      if (t.indexOf("-") < 0) return false;
      return /^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)+\|?$/.test(t);
    }
    function rowCells(row) {
      var t = String(row).trim();
      if (t.charAt(0) === "|") t = t.slice(1);
      if (t.charAt(t.length - 1) === "|") t = t.slice(0, -1);
      return t.split("|").map(function (c) { return c.trim(); });
    }
    function alignOf(c) {
      var l = c.charAt(0) === ":", r = c.charAt(c.length - 1) === ":";
      return l && r ? "center" : r ? "right" : l ? "left" : "";
    }
    function tableHtml(headRow, sepRow, bodyRows) {
      var hs = rowCells(headRow), al = rowCells(sepRow).map(alignOf);
      var h = "<thead><tr>";
      for (var q = 0; q < hs.length; q++) {
        h += "<th" + (al[q] ? ' style="text-align:' + al[q] + '"' : "") + ">" +
          inline(hs[q]) + "</th>";
      }
      h += "</tr></thead><tbody>";
      for (var r = 0; r < bodyRows.length; r++) {
        var cs = rowCells(bodyRows[r]);
        h += "<tr>";
        for (var c2 = 0; c2 < hs.length; c2++) {
          h += "<td" + (al[c2] ? ' style="text-align:' + al[c2] + '"' : "") + ">" +
            inline(cs[c2] || "") + "</td>";
        }
        h += "</tr>";
      }
      return '<div class="md-tblwrap"><table class="md-tbl">' + h + "</tbody></table></div>";
    }

    for (var i = 0; i < lines.length; i++) {
      var raw = lines[i].replace(/\s+$/, "");
      if (!raw.trim()) { flushPara(); closeList(); continue; }

      // 单独占一行的代码块占位符：必须当块级元素直接输出。
      // 塞进 <p> 里的话浏览器会自动闭合 <p>，留下一个空段落带 margin，块之间凭空多一条空隙。
      var mph = /^\u0000(\d+)\u0000$/.exec(raw.trim());
      if (mph) { flushPara(); closeList(); out.push(stash[+mph[1]] || ""); continue; }

      // 缩进（2 空格 = 嵌套一层）
      var ind = raw.match(/^\s*/)[0].replace(/\t/g, "  ").length;
      var ln = ind ? raw.replace(/^\s+/, "") : raw;
      var nested = ind >= 2;

      // 表格：当前行含 |，下一行是分隔行
      if (ln.indexOf("|") >= 0 && i + 1 < lines.length && isSepRow(lines[i + 1])) {
        flushPara(); closeList();
        var tbody = [], tj = i + 2;
        while (tj < lines.length) {
          var nl = lines[tj];
          if (!nl.trim() || nl.indexOf("|") < 0) break;
          tbody.push(nl); tj++;
        }
        out.push(tableHtml(ln, lines[i + 1], tbody));
        i = tj - 1;
        continue;
      }

      if (!nested) {
        var mh = /^(#{1,6})\s+(.*?)\s*#*$/.exec(ln);
        if (mh) {
          flushPara(); closeList();
          var lv = mh[1].length;
          out.push("<h" + lv + ' class="md-h">' + inline(mh[2]) + "</h" + lv + ">");
          continue;
        }
        if (/^(-{3,}|\*{3,}|_{3,})$/.test(ln.trim())) {
          flushPara(); closeList();
          out.push('<hr class="md-hr">');
          continue;
        }
        var mq = /^&gt;\s?(.*)$/.exec(ln);
        if (mq) {
          flushPara(); closeList();
          out.push('<blockquote class="md-q">' + inline(mq[1]) + "</blockquote>");
          continue;
        }
      }

      var mt = /^[-*+]\s+\[([ xX])\]\s+(.*)$/.exec(ln);
      if (mt) {
        flushPara();
        ensureList("ul", true, nested && list && list.task);
        var done = mt[1] !== " ";
        pushLi('<li class="md-task' + (done ? " done" : "") + '">' +
          '<i class="md-box">' + (done ? "✓" : "") + "</i><span>" + inline(mt[2]) + "</span></li>");
        continue;
      }
      var mu = /^[-*+]\s+(.*)$/.exec(ln);
      if (mu) {
        flushPara();
        ensureList("ul", false, nested && list && !list.task);
        pushLi("<li>" + inline(mu[1]) + "</li>");
        continue;
      }
      var mo = /^(\d+)[.)]\s+(.*)$/.exec(ln);
      if (mo) {
        flushPara();
        ensureList("ol", false, nested && list && list.tag === "ol");
        pushLi("<li>" + inline(mo[2]) + "</li>");
        continue;
      }
      closeList();
      buf.push(inline(ln));
    }
    flushPara(); closeList();

    var html = out.join("");
    html = html.replace(/\u0000(\d+)\u0000/g, function (m, idx) { return stash[+idx] || ""; });
    return balanceEmph(html);
  }

  function hlText(t, q) {
    var terms = String(q == null ? "" : q).trim().split(/\s+/)
      .filter(function (x, i, arr) { return x && arr.indexOf(x) === i; })
      .sort(function (a, b) { return b.length - a.length; });
    if (!terms.length) return esc(t);
    var re = new RegExp("(" + terms.map(rxEsc).join("|") + ")", "gi");
    var s = String(t), out = "", last = 0, m;
    while ((m = re.exec(s)) !== null) {
      if (m[0].length === 0) { re.lastIndex++; continue; }
      out += esc(s.slice(last, m.index));
      out += '<mark class="hl">' + esc(m[0]) + '</mark>';
      last = m.index + m[0].length;
    }
    return out + esc(s.slice(last));
  }

  function fmtDay(ms) {
    if (!ms) return "";
    var d = new Date(ms), n = new Date();
    if (d.getFullYear()===n.getFullYear() && d.getMonth()===n.getMonth() && d.getDate()===n.getDate()) return "";
    return (d.getMonth()+1) + "/" + d.getDate();
  }
  function find(id) {
    for (var i = 0; i < notes.length; i++) if (notes[i].id === id) return notes[i];
    return null;
  }

  /* ---------- 拖动活动区：上 = 输入框下沿，下 = 列表底 ---------- */
  function dragBounds() {
    var lt = 0, lb = window.innerHeight;
    try {
      var ca = document.querySelector(".composer-area");
      if (ca) lt = Math.round(ca.getBoundingClientRect().bottom);
      else if (wrapEl) lt = Math.round(wrapEl.getBoundingClientRect().top);
    } catch (e) { diag("L656", e); }
    try {
      if (wrapEl) lb = Math.round(wrapEl.getBoundingClientRect().bottom);
    } catch (e2) { diag("L659", e2); }
    if (lb <= lt) lb = lt + 200;
    return { top: lt, bottom: lb };
  }

  /* ---------- 拖动时卡片允许的活动范围：只在自己的 zone 内 ---------- */
  function dragZoneBounds() {
    var bd = dragBounds();
    if (!_dragZoneEl) return bd;
    try {
      var r = _dragZoneEl.getBoundingClientRect();
      var top = Math.max(bd.top, Math.round(r.top));
      var bottom = Math.min(bd.bottom, Math.round(r.bottom));
      if (bottom - top < 40) return bd;    // zone 太矮就别钳了，避免卡死
      return { top: top, bottom: bottom };
    } catch (e) { return bd; }
  }

  /* ---------- 拖动：边缘滚动（距离衰减 + 时间衰减）---------- */
  var _sortDragging = false;
  var _edgeRaf = 0;
  var _scrollVel = 0;        // 当前滚动速度 px/s（带平滑，避免生硬的开关感）
  var _lastTs = 0;
  var _lastClientY = null;   // 最近一次真实 mousemove 的 Y（滚动意图的主依据）
  var _lastClientX = null;   // 同上，X（合成 pointerup 需要真实坐标，不能用 0,0）
  var _virtualY = null;      // C# 送的原始位移推出来的 Y（只在没有真实光标时兜底）
  var _mvN = 0;
  var _grabY = 0;            // 按下时鼠标在卡片内的 Y 偏移（抓取点）
  var _cardH = 0;
  var _dragDoneState = false;
  var _dragZoneEl = null;
  var _lastFbTop = null;
  var _qTimer = null;     // 搜索防抖计时器
  var _pressY = null;
  var _dragStartCenterY = null;   // 按下时卡片中心在视口里的 Y（自动滚动的距离基准）
  var _dragStartFbTop = null;     // 按下时幽灵的视口 top（用来防止贴边卡片被钳制拽走）
  var _dragHomeParent = null;     // 按下时卡片在哪个容器（拖到别的区要还原到这里）
  var _dragHomeNext = null;       // 按下时卡片的下一个兄弟（还原顺序用）
  var _dragHomeOrder = null;      // 按下时该区所有卡片的 id 顺序（回弹时按它重排，见 restoreHomeOrder）
  var _dragItem = null;           // 本次被拖的卡片（原生层吞掉 mouseup 时兜底复位）
  var _dragInst = null;           // 本次拖动用的 Sortable 实例（强制收尾要清它的内部状态）
  var _dragStartedAt = 0;         // 本次拖动开始时间（太早的 buttons=0 不算松手）
  var _dragMvN = 0;               // 本次拖动的 mousemove 帧数
  var _dragMvLast = 0;            // 上一帧时间
  var _dragMvMaxGap = 0;          // 最大帧间隔（判断「拖不动」是不是页面收不到移动）
  var _dragListTop = 0, _dragListBottom = 0, _dragListH = 0;   // 拖动开始时缓存，避免每帧读布局
  var _limitCls = "";      // 当前边界反馈："" | "limit-top" | "limit-bottom"
  var _limitDbgDone = false;   // 本次拖动是否已记录「顶到上边界」的几何诊断（只记一次）
  var _boundsDumped = false;   // 本次拖动是否已记录活动区/窗口尺寸诊断
  var _dbgN = 0;      // 按下瞬间的意图坐标（滚动的起点基准）   // 拖动中 fallback 的最后位置，用于松手回弹   // 本次拖动所在的 zone（卡片不许离开它）   // 本次被拖卡片是否已完成            // 被抓卡片高度

  if (window.chrome && window.chrome.webview) {
    window.chrome.webview.addEventListener("message", function (e) {
      var m = String(e.data == null ? "" : e.data);
      if (m.indexOf("vcursor|") === 0) {
        var parts = m.split("|");
        var yy = parseFloat(parts[1]);
        _virtualY = isNaN(yy) ? _virtualY : yy;
      }
    });
  }

  /* 滚动意图只看「真实光标」，Raw Input 的 _virtualY 只做兜底。
     Raw Input 的位移是设备计数，和屏幕像素不是 1:1（DPI/指针加速都会放大），
     一旦让它抢优先级，手在正常移动、列表却不动。真实光标已经足够：
     指针停在边缘区时 rAF 会按最后位置持续滚，不需要「继续往外推」的额外信号。 */
  function pointerY() {
    if (_lastClientY != null) return _lastClientY;
    if (_virtualY != null) return _virtualY;
    var fb = document.querySelector(".sortable-fallback");
    if (fb) {
      var b = fb.getBoundingClientRect();
      return b.top + b.height / 2;
    }
    return null;
  }

  /* 自动滚动 = react-beautiful-dnd（Atlassian）那一套，业内最成熟的方案。
     模型：以「被拖卡片在视口里的中心点」到滚动容器上下沿的距离为准，
       · 距边 > 25% 容器高        → 不滚
       · 距边 25% → 5% 之间       → 二次缓动加速（t²）
       · 距边 < 5%                → 满速 28px/帧 ≈ 1680px/s
     本项目额外两条约束：
       · 方向门槛：只按「拖动方向那一侧」的边算（从最顶上往下拖不会被判成要往上滚）
       · 距离基准用「手的位置」——卡片贴边后就钳住了，不能再拿它判断意图 */
  var RB_SCROLL = { startFrom: 0.25, maxAt: 0.05, maxPxPerFrame: 18, minV: 40 };
  // 边缘滚动的「启动延迟」：卡片本来就在边上时，指针按下就已经贴着手位，
  // dist 只有几像素甚至为负 → 直接满速，用户感觉是「一按住稍微一拖就飞出去」。
  // 现在要求指针在触发区里持续待够 EDGE_HOLD_MS 才真的开始滚（真要继续往外推）。
  var EDGE_HOLD_MS = 120;
  var _edgeHoldAt = 0;      // 指针进入触发区的时刻（0 = 当前不在触发区）
  var _edgeHoldDir = 0;     // 进入时的方向（换方向要重新计时）

  function scrollTargetSpeed() {
    if (!wrapEl) return 0;

    var r = { top: _dragListTop, bottom: _dragListBottom, height: _dragListH };
    // 滚动意图必须用「手的位置」，不能用被钳制后的卡片位置：
    // 卡片贴到列表底就停住了，卡片中心不再变化 → 永远判不出「还在往下推」→ 列表不滚 → 表现为拖不动。
    var cy = pointerY();
    if (cy == null) return 0;

    // 方向必须按「手在滚动容器里的上半/下半」判断，**不能**用「相对按下点的位移」：
    // 把卡片从列表顶部拖到底部、再往回拖时，手会一路退回按下点，
    // dir = cy - _dragStartCenterY 恰好归零；而光标被 ClipCursor 钉在按下点附近上不去，
    // dir 永远到不了负值 ⇒ 表现就是「往上拖只在当前这一屏里能动，列表再也不滚」。
    // （用户实测：第一条带附件的卡片拖到底部后，只能拖到本屏顶部，再往上不滚。）
    var mid = (r.top + r.bottom) / 2;
    var dir = (cy < mid) ? -1 : 1;

    var h = r.height || 1;
    var startFrom = h * RB_SCROLL.startFrom;      // 654px 的列表 → 163px
    var maxAt = h * RB_SCROLL.maxAt;              // → 33px
    // 距离必须减掉「抓取点偏移 grabY」：
    // 卡片被钳在列表上沿时，手的位置是 listTop+grabY，而不是 listTop。
    // 以前直接用 cy-r.top，抓得越靠下（带附件的高卡片很常见）算出的距离越大，
    // 抓到 160px 以下时永远进不了触发区 —— 表现就是「往上拖根本不滚 / 拖不动」。
    // 下沿同理：卡片底边贴住 listBottom-keep 时，手在 listBottom-keep+grabY。
    var grab = _grabY || 0;
    var keep = Math.min(_cardH || 56, 56);
    // 下沿的「贴边手位」可能算到窗口外面去（抓得越靠下越离谱）：
    // 光标被 ClipCursor 关在窗口里，到不了那个位置 → 距离永远很大 → 滚速恒为 0，
    // 表现就是「抓着卡片下半部分往下拖，卡片顶到窗口底就拖不动了」。
    // 所以贴边手位必须再夹一次到「窗口内可达」的位置。
    var upEdge = Math.max(r.top + grab, 8);
    var downEdge = Math.min(r.bottom - keep + grab, (window.innerHeight || 800) - 8);
    if (downEdge < upEdge) downEdge = upEdge;
    var dist = (dir > 0) ? (downEdge - cy) : (cy - upEdge);
    if (dist < 0) dist = 0;                       // 指针已越过贴边手位：按贴边算，别让负距离放大判定
    if (dist > startFrom) { _edgeHoldAt = 0; _edgeHoldDir = 0; return 0; }
    // 方向换了要重新计时：从上边界滑到下边界时不能沿用一个早就在跑的时间戳
    if (_edgeHoldDir !== dir) { _edgeHoldDir = dir; _edgeHoldAt = 0; }
    if (!_edgeHoldAt) { _edgeHoldAt = Date.now(); return 0; }   // 刚进触发区：先不动
    if (Date.now() - _edgeHoldAt < EDGE_HOLD_MS) return 0;      // 还在启动延迟内

    var maxV = RB_SCROLL.maxPxPerFrame * 60;
    var sign = (dir > 0) ? 1 : -1;
    if (dist <= maxAt) return sign * maxV;

    var pz = 1 - (dist - maxAt) / (startFrom - maxAt);   // 0（刚进触发区）→ 1（贴边）
    var v = pz * pz * maxV;
    if (v < RB_SCROLL.minV) v = RB_SCROLL.minV;          // 别卡在边界上不动
    return sign * v;
  }

  function scrollStep(ts) {
    if (!_sortDragging) { _edgeRaf = 0; _scrollVel = 0; _lastTs = 0; return; }
    _edgeRaf = requestAnimationFrame(scrollStep);
    if (!_lastTs) { _lastTs = ts; return; }
    var dt = (ts - _lastTs) / 1000;
    _lastTs = ts;
    if (dt <= 0) return;
    if (dt > 0.1) dt = 0.1;                    // 掉帧/切后台别一步跳很远

    var target = scrollTargetSpeed();
    // 只做很轻的平滑（0.08s），保证「位置 → 速度」是即时、可预期的；
    // rbd 本身是每帧直接取值，过度平滑会让人放不准。
    var k = 1 - Math.pow(0.0015, dt / 0.08);
    _scrollVel += (target - _scrollVel) * k;
    if (Math.abs(_scrollVel) < 3) { _scrollVel = 0; return; }
    if (!wrapEl) return;

    var maxTop = Math.max(0, wrapEl.scrollHeight - wrapEl.clientHeight);
    var want = wrapEl.scrollTop + _scrollVel * dt;
    if (want <= 0) { want = 0; _scrollVel = 0; }
    else if (want >= maxTop) { want = maxTop; _scrollVel = 0; }
    wrapEl.scrollTop = want;
  }

  function startEdgeScroll() {
    if (_edgeRaf) return;
    _scrollVel = 0; _lastTs = 0;
    _edgeHoldAt = 0; _edgeHoldDir = 0;
    _edgeRaf = requestAnimationFrame(scrollStep);
  }
  function stopEdgeScroll() {
    if (_edgeRaf) { cancelAnimationFrame(_edgeRaf); _edgeRaf = 0; }
    _scrollVel = 0; _lastTs = 0;
    _edgeHoldAt = 0; _edgeHoldDir = 0;
  }

  /* ---------- 拖附件 / 外部文件时的边缘自动滚动 ----------
     拖待办条本来就有边缘滚动；拖附件和从资源管理器拖文件进来以前完全没有，
     指针顶到列表上下沿也不会滚，想放到这一屏以外的待办就没办法了。

     速度模型和上面 rbd 那套一致（越贴边越快，二次缓动），只是去掉了
     「按拖动方向判定」那一条：拖文件时手指可能已经越过边界，方向判定会误伤。 */
  var _edgeDragRaf = 0, _edgeDragVel = 0, _edgeDragLastTs = 0;
  var _edgeDragPt = null;         // {x,y} 指针（视口坐标）
  var _edgeDragOn = false;
  var _edgeDragRefresh = null;    // 滚完一帧后重算落点（内容动了，指针没动）

  /* 驱动是否还有效：拖附件 / 拖外部文件。拖拽结束（或事件丢失）后一定要停，
     否则这个 rAF 会一直拿旧指针位置去写 scrollTop，和用户的滚动互相拉扯。 */
  function edgeDragValid() {
    return !!(_attDrag || _extOn);
  }

  function edgeDragSpeed(x, y) {
    if (!wrapEl) return 0;
    var r = wrapEl.getBoundingClientRect();
    if (x < r.left || x > r.right + 10) return 0;   // 指针不在列表这一列，不滚
    var h = r.height || 1;
    var startFrom = h * 0.18;
    var maxAt = h * 0.05;
    var dTop = y - r.top, dBot = r.bottom - y;
    if (dTop > startFrom && dBot > startFrom) return 0;
    var sign = (dTop <= dBot) ? -1 : 1;
    var dist = Math.max(0, Math.min(dTop, dBot));
    var maxV = 1800;                                 // px/s
    if (dist <= maxAt) return sign * maxV;
    var pz = 1 - (dist - maxAt) / (startFrom - maxAt);
    return sign * Math.max(pz * pz * maxV, 60);
  }

  function edgeDragStep(ts) {
    if (!_edgeDragOn || !_edgeDragPt || !wrapEl) {
      _edgeDragRaf = 0; _edgeDragVel = 0; _edgeDragLastTs = 0; return;
    }
    if (!edgeDragValid()) { edgeDragStop(); return; }
    // 外部拖入如果已经 700ms 没有 dragover（Esc 取消、落到窗口外），
    // 说明拖拽其实结束了，只是页面没收到 dragend —— 立刻收手，别拿旧指针拉滚动。
    if (!_attDrag && _extOn && _lastDragOverAt && (Date.now() - _lastDragOverAt > 700)) {
      cleanupDropUi();
      edgeDragStop();
      return;
    }
    _edgeDragRaf = requestAnimationFrame(edgeDragStep);
    if (!_edgeDragLastTs) { _edgeDragLastTs = ts; return; }
    var dt = (ts - _edgeDragLastTs) / 1000;
    _edgeDragLastTs = ts;
    if (dt <= 0) return;
    if (dt > 0.1) dt = 0.1;

    var target = edgeDragSpeed(_edgeDragPt.x, _edgeDragPt.y);
    var k = 1 - Math.pow(0.0015, dt / 0.08);
    _edgeDragVel += (target - _edgeDragVel) * k;
    if (Math.abs(_edgeDragVel) < 3) { _edgeDragVel = 0; return; }

    var maxTop = Math.max(0, wrapEl.scrollHeight - wrapEl.clientHeight);
    var want = wrapEl.scrollTop + _edgeDragVel * dt;
    var clamped = false;
    if (want <= 0) { want = 0; _edgeDragVel = 0; clamped = true; }
    else if (want >= maxTop) { want = maxTop; _edgeDragVel = 0; clamped = true; }
    if (Math.abs(want - wrapEl.scrollTop) < 0.5) return;
    wrapEl.scrollTop = want;
    if (!clamped && _edgeDragRefresh) {
      try { _edgeDragRefresh(); } catch (e) { diag("L906", e); }
    }
  }

  function edgeDragStart(refresh, x, y) {
    _edgeDragRefresh = refresh;
    if (!_edgeDragPt) _edgeDragPt = { x: 0, y: 0 };   // 复用一个对象，别每次 mousemove 都造
    _edgeDragPt.x = x; _edgeDragPt.y = y;
    _edgeDragOn = true;
    if (!_edgeDragRaf) {
      _edgeDragVel = 0; _edgeDragLastTs = 0;
      _edgeDragRaf = requestAnimationFrame(edgeDragStep);
    }
  }
  function edgeDragStop() {
    _edgeDragOn = false;
    _edgeDragRefresh = null;
    _edgeDragPt = null;
    if (_edgeDragRaf) { cancelAnimationFrame(_edgeDragRaf); _edgeDragRaf = 0; }
    _edgeDragVel = 0; _edgeDragLastTs = 0;
  }

  /* ---------- 拖动：被拖卡片位置钳制 ---------- */
  var _fbTopAdj = 0;          // 当前给 fallback 额外加的纵向偏移（只写 style.top）
  var _fbCur = null;          // 本帧的 fallback 元素，换元素时把偏移复位
  var _fbBase = 0;            // SortableJS 写的原始 style.top（px）
  var _fbShift = 0;           // 折叠超高卡片时用 marginTop 做的整体位移（负值=上移）
  var _fbFixedLeft = 0;       // 幽灵钉死的那一列（视口 left）

  /** 从 SortableJS 写的 transform 里取纵向位移（它只用 matrix/translate3d 移动卡片） */
  /* 把 Sortable 写在 transform 里的横向位移清零（纵向不动）。
     比「每帧反写 style.left」干净：这是同一个属性、同一个任务里覆盖，
     不会出现「rAF 还没跑，浏览器已经把卡片画歪了一帧」的那种轻微左右漂。 */
  function lockFbX(fb) {
    if (!fb) return;
    var tf = fb.style.transform || "";
    var m = /matrix\(([^)]+)\)/.exec(tf);
    if (m) {
      var v = m[1].split(",").map(parseFloat);
      if (v.length >= 6 && v[4] !== 0) {
        v[4] = 0;
        fb.style.transform = "matrix(" + v.join(",") + ")";
      }
      return;
    }
    var m2 = /translate3d\(([^)]+)\)/.exec(tf);
    if (m2) {
      var p3 = m2[1].split(",");
      if (p3.length >= 2) fb.style.transform = "translate3d(0px," + p3[1] + "," + (p3[2] || "0px") + ")";
      return;
    }
    var m3 = /translate\(([^)]+)\)/.exec(tf);
    if (m3) {
      var p2 = m3[1].split(",");
      if (p2.length >= 2) fb.style.transform = "translate(0px," + p2[1] + ")";
    }
  }

  function fbTransformX(fb) {
    var tf = fb.style.transform || "";
    var m = /matrix\(([^)]+)\)/.exec(tf);
    if (m) {
      var v = m[1].split(",").map(parseFloat);
      return v.length >= 6 ? v[4] : 0;
    }
    var m2 = /translate(?:3d)?\(([^)]+)\)/.exec(tf);
    if (m2) {
      var p2 = m2[1].split(",").map(parseFloat);
      return p2.length >= 2 ? p2[0] : 0;
    }
    return 0;
  }

  function fbTransformY(fb) {
    var tf = fb.style.transform || "";
    var m = /matrix\(([^)]+)\)/.exec(tf);
    if (m) {
      var v = m[1].split(",").map(parseFloat);
      return v.length >= 6 ? v[5] : 0;
    }
    var m2 = /translate(?:3d)?\(([^)]+)\)/.exec(tf);
    if (m2) {
      var p2 = m2[1].split(",").map(parseFloat);
      return p2.length >= 2 ? p2[1] : 0;
    }
    return 0;
  }

  function forceFallbackPos(fb, rect) {
    if (!fb) return rect || null;

    var rb0 = rect || fb.getBoundingClientRect();
    if (fb !== _fbCur) {
      _fbCur = fb; _fbTopAdj = 0;
      var t0 = parseFloat(fb.style.top);
      _fbBase = isNaN(t0) ? 0 : t0;
      // 幽灵的「左边那一列」= 它布局位置（style.left，不含 transform），之后一直钉住
      var lf = parseFloat(fb.style.left);
      _fbFixedLeft = isNaN(lf) ? rb0.left : lf;
      try { fb.style.left = _fbFixedLeft + "px"; } catch (e0) { diag("L1005", e0); }
      lockFbX(fb);
      // 第一次看到幽灵时记录它「按下那一刻」的视口位置。
      if (_dragStartFbTop == null) _dragStartFbTop = rb0.top;
      _fbShift = 0;
    }

    lockFbX(fb);
    var h = rb0.height || 1;
    // 原始位置只由 SortableJS 的 transform 决定 —— 不读上一次自己写过的 top，
    // 否则「先钳制、再往回拖」会差 2px（会被人眼看到）。
    var logicalTop = _fbBase + fbTransformY(fb) + _fbShift;
    // 下界不再要求「整张卡片都在可视区」：贴底那张卡本来就只有一部分露出来，
    // 要求整张可见等于按下的瞬间把它往上拽 20~40px，手一往下拖就顶死（用户实测拖不动）。
    // 现在只保证至少 56px 还看得见，卡片可以跟着手继续往下走。
    var keepVisible = Math.min(h, 56);
    // 上界：允许幽灵的逻辑位置再往上半个卡片高（视觉由下面的 clip-path 裁掉）。
    // 原因：幽灵被钳在 _dragListTop 时，它的中心正好等于本区第一张卡片中心
    // （第一张卡片顶部通常就在列表顶边），SortableJS 判「没越过中线」⇒ 怎么拖都
    // 插不到第一位，用户看到的就是「往上拖只闪红边、第一条不让位」。
    // 卡片越高越容易撞上这条线，低卡没事 ⇒ 表现为「偶发」。
    var topLimit = _dragListTop - Math.round(h * 0.6);  // 往上不许盖输入框
    var bottomLimit = _dragListBottom - keepVisible;    // 往下至少留 56px 可见
    // 按下时已经超出这条线的卡片（贴边/半张露出来）不许被「纠正」回去：
    // 否则先跳一下、再往下拖时永远顶在这条线上 —— 用户看到的就是「拖不动」。
    if (_dragStartFbTop != null) {
      if (_dragStartFbTop < topLimit) topLimit = _dragStartFbTop;
      if (_dragStartFbTop > bottomLimit) bottomLimit = _dragStartFbTop;
    }
    var wantTop = logicalTop;
    if (wantTop < topLimit) wantTop = topLimit;
    else if (wantTop > bottomLimit) wantTop = bottomLimit;
    var adj = wantTop - logicalTop;
    if (adj !== _fbTopAdj) {
      fb.style.top = (_fbBase + adj) + "px";
      _fbTopAdj = adj;
    }
    // 水平锁死：幽灵只许上下走（横向由 lockFbX 把 transform 的 x 清零 + left 固定）
    var wantLeft = _fbFixedLeft;

    var rb = {
      top: wantTop, bottom: wantTop + h,
      left: wantLeft, right: wantLeft + (rb0.width || 0), width: rb0.width, height: h
    };

    // 上面就是视觉钳制：卡片被推出列表上/下边界时停在边界上。
    // 只改 style.top（SortableJS 只写 transform），不跟它抢 transform 所有权。
    // 以前用 SetCursorPos 把光标拉回来 → 光标每 8ms 在边界和手之间来回跳，
    // 卡片跟着跳；现在光标完全交给用户，卡片自己停在边上。
    //
    // 硬裁剪兜底：卡片比列表还高时，任何情况下都不画到列表外
    //    （上 = 输入框下沿，下 = 列表底）。只写 clip-path，不碰 transform。
    try {
      var cutTop = Math.max(0, Math.round(_dragListTop - rb.top));
      var cutBottom = Math.max(0, Math.round(rb.bottom - _dragListBottom));
      var cp = (cutTop > 0 || cutBottom > 0)
        ? "inset(" + cutTop + "px 0px " + cutBottom + "px 0px)" : "";
      if ((fb.style.clipPath || "") !== cp) fb.style.clipPath = cp;
    } catch (e0) { diag("L1063", e0); }

    // ③ 只锁水平（tx=0），垂直不碰
    var tf = fb.style.transform || "";
    var mt = /matrix\(([^)]+)\)/.exec(tf);
    if (mt) {
      var v = mt[1].split(",").map(parseFloat);
      if (v.length >= 6 && v[4] !== 0) {
        fb.style.transform = "matrix(" + v[0] + "," + v[1] + "," + v[2] + "," +
                             v[3] + ",0," + v[5] + ")";
      }
    } else {
      var mt2 = /translate(?:3d)?\(([^)]+)\)/.exec(tf);
      if (mt2) {
        var p2 = mt2[1].split(",").map(parseFloat);
        var ty2 = p2.length >= 2 ? p2[1] : 0;
        fb.style.transform = "translate3d(0px," + ty2 + "px,0)";
      }
    }
    return rb;
  }

  /* ---------- 筛选态排序：把可见项的新顺序填回它们在完整列表里的原槽位 ----------
     筛选时 DOM 只有匹配项，直接按 DOM 重建整表会丢没匹配到的笔记。
     这里只重排「匹配到的那些」占用的位置，其余项原地不动。
     数据对不上（长度/状态不符）返回 null，调用方放弃这次写入。 */
  function mergeVisibleOrder(ids, map) {
    var seen = {};
    ids.forEach(function (id) { seen[id] = 1; });
    var newBy = { 0: [], 1: [] }, slots = { 0: [], 1: [] };
    ids.forEach(function (id) {
      var nn = map[id];
      if (nn) newBy[nn.status === 1 ? 1 : 0].push(nn);
    });
    notes.forEach(function (n, i) {
      if (seen[n.id]) slots[n.status === 1 ? 1 : 0].push(i);
    });
    if (newBy[0].length !== slots[0].length || newBy[1].length !== slots[1].length) return null;
    var merged = notes.slice();
    [0, 1].forEach(function (st) {
      for (var q = 0; q < slots[st].length; q++) merged[slots[st][q]] = newBy[st][q];
    });
    return merged;
  }

  /* ---------- 松手时：卡片从「拖拽中最后的位置」滑到「预览落点」 ----------
     revert=true 是「拖到另一个区、松手回原位」：路程长、要慢一点、起步要软，
     所以换一条别那么冲的曲线；普通落位仍然是干脆的 swift-out。 */
  function slideToSlot(el, fromTop, revert) {
    if (!el) return;
    if (fromTop == null) {
      var py = pointerY();
      if (py == null) return;
      fromTop = py - (_grabY || 0);
    }
    requestAnimationFrame(function () {
      try {
        var toTop = el.getBoundingClientRect().top;
        var d = toTop - fromTop;
        if (window.__noteDbg) send("dbg|slide d=" + Math.round(d) + " rev=" + (revert ? 1 : 0));
        if (Math.abs(d) < 1) return;
        el.style.zIndex = "5";
        var a = el.animate(
          [
            { transform: "translateY(" + (-d) + "px)" },
            { transform: "none" }
          ],
          revert
            ? { duration: 620, easing: "cubic-bezier(.33,.02,.2,1)" }
            : { duration: 540, easing: "cubic-bezier(.16,1,.3,1)" }
        );
        a.onfinish = function () { try { el.style.zIndex = ""; } catch (e) { diag("L1134", e); } };
        a.oncancel = function () { try { el.style.zIndex = ""; } catch (e) { diag("L1135", e); } };
      } catch (e) { diag("L1136", e); }
    });
  }

  /* 指针是不是已经落在「另一个区」里：是 = 这次拖放不算数，卡片回原位。
     不能再用「离开本区矩形」判断：未完成区在最上面，往上拖必然越过它的上沿，
     以前那样会被误判成跨区 → 一松手就弹回原位（用户看到的「往上拖拖不动」）。
     现在只看指针是否真的压在另一个区上；上方空白/输入框/下方空白都不算。 */
  function pointerOutOfZone(myZone) {
    try {
      if (!myZone || !listEl) return false;
      var py = pointerY();
      if (py == null) return false;
      var zs = listEl.querySelectorAll(".zone");
      var inMine = false, topMost = Infinity, bottomMost = -Infinity;
      for (var i = 0; i < zs.length; i++) {
        var z = zs[i];
        var r = z.getBoundingClientRect();
        if (r.top < topMost) topMost = r.top;
        if (r.bottom > bottomMost) bottomMost = r.bottom;
        if (py >= r.top && py <= r.bottom) {
          if (z === myZone) inMine = true;
          else return true;                    // 压在别的区上 → 这次拖放不算数
        }
      }
      // 指针落在所有 zone 之外时：
      // · 下方（列表底部那 64px 留白）→ 这次拖放不成立，落到本区末尾（用户 2026-11-09 定案）
      // · 上方 → **不算无效**：往上拖本来就是要插到第一位；而且高卡片拖到顶时，
      //   指针会被允许跑到列表上方（C# 的 topSlack 放宽了光标上界），
      //   这里若仍判无效，用户看到的就是「只闪红边、第一条不让位」。
      if (!inMine && py > bottomMost) return true;
      return false;
    } catch (e) { return false; }
  }

  /* 把被拖的卡片按「按下时的顺序」放回原容器。
     只 insertBefore(item, _dragHomeNext) 会落到错的序号上：那个「下一个兄弟」
     在拖动过程中也被 SortableJS 挪过位置，索引早就不是原位了
     （用户实测：从顶部拖到底部松手，卡片停在第 5 位左右，不是原位）。
     这里按按下时抓的 id 快照重排；不在快照里的节点（拖动中途新建/筛选换过 DOM 的）
     追加到末尾，保证一个都不丢。 */
  function restoreHomeOrder(item) {
    if (!item || !_dragHomeParent) return;
    if (!_dragHomeOrder || !_dragHomeOrder.length) {
      try { _dragHomeParent.insertBefore(item, _dragHomeNext); } catch (e) { diag("L1180", e); }
      return;
    }
    var byId = {};
    _dragHomeParent.querySelectorAll(".note").forEach(function (c) {
      byId[c.getAttribute("data-id")] = c;
    });
    var selfId = item.getAttribute("data-id");
    if (selfId && !byId[selfId]) byId[selfId] = item;
    _dragHomeOrder.forEach(function (id) {
      var el = byId[id];
      if (el) { try { _dragHomeParent.appendChild(el); } catch (e) { diag("L1191", e); } }
    });
    _dragHomeParent.querySelectorAll(".note").forEach(function (c) {
      if (_dragHomeOrder.indexOf(c.getAttribute("data-id")) < 0) {
        try { _dragHomeParent.appendChild(c); } catch (e) { diag("L1195", e); }
      }
    });
  }

  /* ---------- 拖动插入指示线 ----------
     超长卡片（带一堆图片那种）拖起来会把指针整个盖住，用户根本看不见自己拖到哪，
     只能靠猜 —— 表现为「好几个位置都换不了位」。这里画一条线，落点算法和
     SortableJS 的指针判定完全一致，用户看到线在哪儿就知道松手会插到哪儿。 */
  var _dropLineEl = null;
  var _dropLineOn = false;

  function ensureDropLine() {
    if (_dropLineEl && _dropLineEl.parentNode) return _dropLineEl;
    var d = document.createElement("div");
    d.id = "__dropline";
    document.body.appendChild(d);
    _dropLineEl = d;
    return d;
  }

  function hideDropLine() {
    if (_dropLineEl) _dropLineEl.style.opacity = "0";
    _dropLineOn = false;
  }

  function updateDropLine() {
    if (!_sortDragging || !_dragItem || !_dragZoneEl) { hideDropLine(); return; }
    var py = pointerY();
    if (py == null) { hideDropLine(); return; }
    var zone = _dragZoneEl;
    var cards = zone.querySelectorAll(".note");
    var target = null, before = true;
    for (var i = 0; i < cards.length; i++) {
      var c = cards[i];
      if (c === _dragItem) continue;
      var r = c.getBoundingClientRect();
      if (py < r.top + r.height / 2) { target = c; before = true; break; }
      target = c; before = false;
    }
    if (!target) { hideDropLine(); return; }
    var tr = target.getBoundingClientRect();
    var wr = zone.getBoundingClientRect();
    var line = ensureDropLine();
    line.style.left = Math.round(wr.left + 8) + "px";
    line.style.width = Math.max(60, Math.round(wr.width - 16)) + "px";
    line.style.top = Math.round((before ? tr.top : tr.bottom) - 1) + "px";
    line.style.opacity = "1";
    _dropLineOn = true;
  }

  /* 快速甩动时，指针会一步跨到列表上沿那条「不属于任何卡片的边界带」
     （输入框底边 = 第一张卡顶边），或一路甩到最底下。SortableJS 在这两处
     命中不到卡片就整帧跳过，占位停在上一次的位置 —— 用户看到的是
     「最上面几张不让位，松手落到第 2、3 位」，而且拖得越快越容易中，慢拖看不出来。
     这里每帧按指针把占位钉到两端，判定口径与 Sortable 一致（越过卡片中线才换位），
     所以不会跟它打架：它算对了这里是空操作，它跳过了这里补上。
     松手前还会再钉一次（onEnd 里），避免最后一帧没跑到 rAF。 */
  function pinDragItemByPointer() {
    if (!_sortDragging || !_dragItem || !_dragZoneEl) return;
    var py = pointerY();
    if (py == null) return;
    var cards = _dragZoneEl.querySelectorAll(".note");
    if (!cards.length) return;
    var first = cards[0];
    var last = cards[cards.length - 1];
    if (first !== _dragItem) {
      var rf = first.getBoundingClientRect();
      if (py < rf.top + rf.height / 2) {
        try { _dragZoneEl.insertBefore(_dragItem, first); } catch (e0) { diag("L1264", e0); }
        return;
      }
    }
    if (last !== _dragItem) {
      var rl = last.getBoundingClientRect();
      if (py > rl.top + rl.height / 2) {
        try { _dragZoneEl.appendChild(_dragItem); } catch (e1) { diag("L1271", e1); }
      }
    }
  }

  /* ---------- 跨区视觉拦截：离开自己那一区就变淡 + 禁止标记 ---------- */
  function updateOutZoneHint() {
    try {
      var fb = document.querySelector(".sortable-fallback");
      if (!fb) return;
      if (!_dragZoneEl) { fb.classList.remove("out-zone"); return; }
      // 和松手判定用同一套逻辑，视觉与结果才不会打架
      fb.classList.toggle("out-zone", pointerOutOfZone(_dragZoneEl));
    } catch (e) { diag("L1284", e); }
  }

  /* 已经顶到边上、而且这个方向也没法再滚了 → 红边闪动，卡片本身不动 */
  function updateLimitHint(rb) {
    if (!wrapEl) return;
    // 提示条贴到「列表可视区」的上/下沿，而不是窗口边缘 —— 贴窗口会盖住输入框和标题栏
    try {
      var gTop = document.querySelector(".edge-glow.top");
      var gBot = document.querySelector(".edge-glow.bottom");
      if (gTop) gTop.style.top = Math.round(_dragListTop) + "px";
      if (gBot) gBot.style.bottom = Math.max(0, Math.round(window.innerHeight - _dragListBottom)) + "px";
    } catch (e5) { diag("L1296", e5); }
    var lim = "";
    try {
      var maxTop = wrapEl.scrollHeight - wrapEl.clientHeight;
      // 判定基准：指针到边界，或**卡片边缘**到边界，任一成立就提示。
      // · 只看指针（上一版）：抓在卡片下部往上拖时，卡片顶端早就顶到列表上沿了，
      //   指针却还在下面几百像素 → 红边死活不亮（用户 2026-11-09 反馈）。
      // · 只看卡片（更早的版本）：抓在卡片下部时卡片顶端越界了、红边闪了，
      //   但指针还在第 2 张卡上，Sortable 不换位 → 红边「骗人」。
      // 现在两个都算，各司其职：红边 = 已经到头了；#__dropline = 真正会插在哪里。
      var py2 = pointerY();
      if (py2 != null) {
        var cardTopY = py2 - (_grabY || 0);
        var cardBotY = cardTopY + (_cardH || 0);
        if ((py2 <= _dragListTop + 24 || cardTopY <= _dragListTop + 1) && wrapEl.scrollTop <= 0) lim = "limit-top";
        else if ((py2 >= _dragListBottom - 24 || cardBotY >= _dragListBottom - 1) && wrapEl.scrollTop >= maxTop - 1) lim = "limit-bottom";
      } else {
        var rb2 = rb || { top: 0, bottom: 0 };
        if (rb2.top <= _dragListTop + 1 && wrapEl.scrollTop <= 0) lim = "limit-top";
        else if (rb2.bottom >= _dragListBottom - 1 && wrapEl.scrollTop >= maxTop - 1) lim = "limit-bottom";
      }
    } catch (e) { diag("L1317", e); }
    if (lim === "limit-top" && !_limitDbgDone) {
      _limitDbgDone = true;
      try {
        var fbd = document.querySelector(".sortable-fallback");
        var fdr = fbd ? fbd.getBoundingClientRect() : null;
        var z0 = _dragZoneEl;
        var first0 = z0 ? z0.querySelector(".note") : null;
        var r10 = first0 ? first0.getBoundingClientRect() : null;
        var idx0 = -1;
        try {
          if (z0 && _dragItem) {
            idx0 = Array.prototype.indexOf.call(z0.querySelectorAll(".note"), _dragItem);
          }
        } catch (e3) { diag("L1331", e3); }
        send("dbg|limittop py=" + Math.round(py) + " grab=" + Math.round(_grabY) +
          " listTop=" + Math.round(_dragListTop) +
          " startFbTop=" + (_dragStartFbTop == null ? "null" : Math.round(_dragStartFbTop)) +
          " fbTop=" + (fdr ? Math.round(fdr.top) : "null") +
          " fbC=" + (fdr ? Math.round(fdr.top + fdr.height / 2) : "null") +
          " h=" + (fdr ? Math.round(fdr.height) : "null") +
          " firstTop=" + (r10 ? Math.round(r10.top) : "null") +
          " firstC=" + (r10 ? Math.round(r10.top + r10.height / 2) : "null") +
          " idx=" + idx0 + " scrollTop=" + Math.round(wrapEl.scrollTop));
      } catch (e4) { diag("L1341", e4); }
    }
    if (lim === _limitCls) return;
    _limitCls = lim;
    wrapEl.classList.remove("limit-top", "limit-bottom");
    document.body.classList.remove("limit-top", "limit-bottom");
    if (lim) {
      wrapEl.classList.add(lim);
      document.body.classList.add(lim);
    }
  }

  function clearLimitHint() {
    _limitCls = "";
    if (wrapEl) wrapEl.classList.remove("limit-top", "limit-bottom");
    document.body.classList.remove("limit-top", "limit-bottom");
  }

  function startClampLoop() {
    _fbTopAdj = 0; _fbCur = null; _fbShift = 0;
    var dead = 0;                      // 连续多少帧没有幽灵元素
    var tick = function () {
      if (!_sortDragging) return;
      try {
        var fb = document.querySelector(".sortable-fallback");
        if (fb) {
          dead = 0;
          var rb0 = fb.getBoundingClientRect();  // 钳制前：指针把卡片推到了哪
          var rb = forceFallbackPos(fb, rb0);    // 返回钳制后的实际位置
          _lastFbTop = rb ? rb.top : rb0.top;    // 松手回弹的起点必须是「看得见的位置」
          updateLimitHint(rb);
          pinDragItemByPointer();
        } else if (++dead > 12) {
          // 拖动中幽灵必须一直在。连续 12 帧没了 = 原生层把 mouseup 吞了
          // （热区抢走、窗口失焦、ClipCursor 边界），Sortable 永远收不了尾：
          // 列表自己一直滚、底边红框一直闪。这里强制复位。
          hardEndSortDrag();
          return;
        }
      } catch (e) { diag("L1380", e); }
      requestAnimationFrame(tick);
    };
    requestAnimationFrame(tick);
  }

  /* 结束一次「原生层把 pointerup 吞掉了」的拖动。
     正确做法是补一个真正的 pointerup —— 本项目 Sortable 的 supportPointer=true，
     它监听的是 pointerup 而不是 mouseup，只补 mouseup 它根本不收尾。
     补发后 Sortable 自己走 onEnd，DOM/数据/动画都按正常路径结束；
     再留一道 220ms 兜底，万一还没收尾就强制复位。 */
  function forceFinishSortDrag() {
    if (!_sortDragging) return;
    var x = (_lastClientX == null) ? 10 : _lastClientX;
    var y = (_lastClientY == null) ? (_dragListTop + 10) : _lastClientY;
    try {
      var pe = null;
      try {
        pe = new PointerEvent("pointerup", {
          bubbles: true, cancelable: true, view: window,
          pointerId: 1, pointerType: "mouse", isPrimary: true,
          button: 0, buttons: 0, clientX: x, clientY: y
        });
      } catch (e0) { pe = null; }
      if (pe) document.dispatchEvent(pe);
      document.dispatchEvent(new MouseEvent("mouseup", {
        bubbles: true, cancelable: true, view: window,
        button: 0, buttons: 0, clientX: x, clientY: y
      }));
    } catch (e1) { diag("L1409", e1); }
    setTimeout(function () {
      if (_sortDragging) hardEndSortDrag();
    }, 220);
  }

  /* 最后一道兜底：停滚、灭红框、幽灵摘掉、卡片放回原位，
     并且把 Sortable 的内部状态（_dragEl）清干净 ——
     不清的话下一次 mousedown 会被 _prepareDragStart 直接忽略，
     用户看到的就是「一个都拖不动了」。 */
  function hardEndSortDrag() {
    var it = _dragItem;
    var inst = _dragInst;
    var fromTop = _lastFbTop;
    _sortDragging = false; document.body.classList.remove("sorting");
    _dragItem = null;
    _dragInst = null;
    _dragZoneEl = null;
    _lastFbTop = null;
    try { stopEdgeScroll(); } catch (e0) { diag("L1428", e0); }
    try { clearLimitHint(); } catch (e1) { diag("L1429", e1); }
    try { hideDropLine(); } catch (e1b) { diag("L1430", e1b); }
    try {
      var fbs = document.querySelectorAll(".sortable-fallback");
      for (var i = 0; i < fbs.length; i++) {
        if (fbs[i].parentNode) fbs[i].parentNode.removeChild(fbs[i]);
      }
    } catch (e5) { diag("L1436", e5); }
    try {
      if (it) {
        if (_dragHomeParent && _dragHomeOrder && _dragHomeOrder.length)
          restoreHomeOrder(it);      // 同 onEnd 的 outZone 分支：按按下时的 id 快照回位
        it.classList.remove("sortable-fallback", "ghost", "chosen", "dragging");
        it.style.transform = "";
        it.style.top = "";
        it.style.left = "";
        it.style.position = "";
        it.style.width = "";
        it.style.height = "";
        it.style.margin = "";
        it.style.zIndex = "";
        it.style.pointerEvents = "";
      }
    } catch (e3) { diag("L1452", e3); }
    if (inst) {
      try { if (inst._loopId) clearInterval(inst._loopId); } catch (e6) { diag("L1454", e6); }
      try { if (inst._dragStartTimer) clearTimeout(inst._dragStartTimer); } catch (e7) { diag("L1455", e7); }
      try { inst._offMoveEvents(); } catch (e8) { diag("L1456", e8); }
      try { inst._offUpEvents(); } catch (e9) { diag("L1457", e9); }
      try { inst._nulling(); } catch (e10) { diag("L1458", e10); }
    }
    _dragHomeParent = null;
    _dragHomeNext = null;
    _dragHomeOrder = null;
    try { send("dragend"); } catch (e2) { diag("L1463", e2); }
    try { reportAllAtts(true); } catch (e4) { diag("L1464", e4); }
    slideToSlot(it, fromTop, true);
    send("dbg|hardend 强制复位 inst=" + (inst ? 1 : 0));
  }

  /* ---------- 配色 ---------- */
  var PALETTES = [
    { i:1,  n:"纯中性石墨", bg:"#101010", card:"#3A3A3A", line:"#525252", text:"#EDEDED", muted:"#A8A8A8", accent:"#6EA8FF" },
    { i:2,  n:"提亮中性灰", bg:"#171717", card:"#3E3E3E", line:"#585858", text:"#F0F0F0", muted:"#B0B0B0", accent:"#6EA8FF" },
    { i:3,  n:"极黑高反差", bg:"#050505", card:"#313131", line:"#4E4E4E", text:"#F5F5F5", muted:"#B5B5B5", accent:"#6EA8FF" },
    { i:4,  n:"石板灰",     bg:"#14171A", card:"#393E43", line:"#50575E", text:"#EEF1F3", muted:"#A9B2B9", accent:"#5B9DFF" },
    { i:5,  n:"暖炭棕",     bg:"#14100C", card:"#403830", line:"#5A4C40", text:"#F2EDE6", muted:"#B5A695", accent:"#E0A062" },
    { i:6,  n:"深咖",       bg:"#17110D", card:"#41372F", line:"#5C4E42", text:"#F5EFE8", muted:"#BCAC9A", accent:"#D9975A" },
    { i:7,  n:"暖沙米",     bg:"#1A1611", card:"#403A31", line:"#5C5347", text:"#F6F1E9", muted:"#C0B5A4", accent:"#E3B071" },
    { i:8,  n:"中亮暖灰",   bg:"#1C1A17", card:"#423C35", line:"#5E564C", text:"#F5F2ED", muted:"#BFB7AB", accent:"#E0A96A" },
    { i:9,  n:"深墨绿",     bg:"#060606", card:"#2E3C37", line:"#44574F", text:"#EAF3EF", muted:"#A2B8B0", accent:"#4FBF95" },
    { i:10, n:"深橄榄",     bg:"#12140E", card:"#3B4034", line:"#545A47", text:"#F0F3E8", muted:"#B4BAA4", accent:"#9DBF5A" },
    { i:11, n:"深青灰",     bg:"#0D1214", card:"#323D41", line:"#4A575D", text:"#EAF1F3", muted:"#A3B4BA", accent:"#3FB2C4" },
    { i:12, n:"深紫罗兰",   bg:"#100D14", card:"#40394A", line:"#584E64", text:"#F1EDF6", muted:"#B3A9BE", accent:"#A87BE0" },
    { i:13, n:"深酒红",     bg:"#140F10", card:"#443437", line:"#5D464B", text:"#F5EDEE", muted:"#BFA9AC", accent:"#E07A80" },
    { i:14, n:"玫瑰灰",     bg:"#151013", card:"#44393F", line:"#5D4B54", text:"#F6EEF2", muted:"#C0ABB4", accent:"#E28AA8" },
    { i:15, n:"深蓝灰",     bg:"#0E1014", card:"#343D4E", line:"#4E5A6C", text:"#EEF1F7", muted:"#AAB4C3", accent:"#5B9DFF" },
    { i:16, n:"深靛蓝",     bg:"#0E1018", card:"#363C50", line:"#4C536B", text:"#EDF0F8", muted:"#A7B0C6", accent:"#6E86E8" }
  ];
  // 优先级/标记色板（v2739）：10 色，取自 Notion 深色模式那套色相的适配版。
  // 顺序按色相走（红→灰），用户记规律：越靠前越"热"。末位灰=弱标记。
  /* 老笔记里存的是旧色板的 hex（比如 #E5534B / #C9A227）。换板后它们不在新 10 色里，
     渲染时按 RGB 距离吸附到最近的新色 —— 只影响显示，不改 notes.json。 */
  function normColor(c) {
    if (!c) return c;
    if (NOTE_COLORS.indexOf(c.toUpperCase()) >= 0) return c;
    var m = /^#?([0-9a-f]{6})$/i.exec(c);
    if (!m) return c;
    var v = parseInt(m[1], 16), r = (v >> 16) & 255, g = (v >> 8) & 255, b = v & 255;
    var best = NOTE_COLORS[0], bd = 1e9;
    for (var i = 0; i < NOTE_COLORS.length; i++) {
      var h = parseInt(NOTE_COLORS[i].slice(1), 16);
      var dr = ((h >> 16) & 255) - r, dg = ((h >> 8) & 255) - g, db = (h & 255) - b;
      var d = dr * dr + dg * dg + db * db;
      if (d < bd) { bd = d; best = NOTE_COLORS[i]; }
    }
    return best;
  }

  var NOTE_COLORS = [
    "#E2645C",  // 红
    "#E08A4B",  // 橙
    "#D9B94E",  // 黄
    "#7FAF7A",  // 绿
    "#5FA8A0",  // 青
    "#5B9DFF",  // 蓝
    "#8E7BE0",  // 紫
    "#D07BA8",  // 粉
    "#A9866B",  // 棕
    "#8FA3AE"   // 灰
  ];

  /* ---------- 优先级名称（v2813） ----------
     名字属于「颜色」，不属于某一条笔记：同一颜色的待办永远显示同一个名字，改名全体生效，
     用户理解成「给优先级条起个名字」。所以按优先级筛选只有一个维度，不会出现同名不同色的歧义。 */
  function colorIndex(hex) {
    if (!hex) return -1;
    var u = String(hex).toUpperCase();
    for (var i = 0; i < NOTE_COLORS.length; i++)
      if (NOTE_COLORS[i].toUpperCase() === u) return i;
    return -1;
  }

  function labelOf(hex) {
    var i = colorIndex(normColor(hex));
    return i < 0 ? "" : (labels[i] || "");
  }

  function hasLabels() {
    for (var i = 0; i < NOTE_COLORS.length; i++) if ((labels[i] || "").trim()) return true;
    return false;
  }

  /* 一个字都不许带空白、最长 5 字（C# 侧同样截断，这里只是让输入框立刻听话） */
  function clipName(s) {
    s = String(s == null ? "" : s).replace(/\s+/g, "");
    return s.length > 5 ? s.slice(0, 5) : s;
  }

  function takeLabels(arr) {
    var out = ["", "", "", "", "", "", "", "", "", ""];
    if (arr && arr.length)
      for (var i = 0; i < out.length && i < arr.length; i++) out[i] = clipName(arr[i]);
    return out;
  }

  /* 筛选条里 chip 的先后顺序（0..9 的一个排列）。存在 labels.json 里，两端共用。 */
  var labelOrder = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9];
  function takeOrder(arr) {
    var seen = {}, out = [];
    if (arr && arr.length) {
      for (var i = 0; i < arr.length; i++) {
        var v = parseInt(arr[i], 10);
        if (v >= 0 && v < NOTE_COLORS.length && !seen[v]) { seen[v] = 1; out.push(v); }
      }
    }
    for (var j = 0; j < NOTE_COLORS.length; j++) if (!seen[j]) out.push(j);
    return out;
  }
  function saveOrder() {
    send("labelorder|" + labelOrder.join(","));
  }

  function filterName(k) {
    if (k === "__none__") return "未设优先级";
    return labelOf(k) || "这个颜色";
  }

  function matchFilter(n) {
    if (!fkey) return true;
    var cc = normColor(n.color) || "";
    if (fkey === "__none__") return !cc;
    return cc.toUpperCase() === fkey.toUpperCase();
  }

  /* chip 上的数字 = 这一色「还没完成」的条数（已完成的也算在筛选结果里，但不计数） */
  function countFor(key) {
    var c = 0;
    for (var i = 0; i < notes.length; i++) {
      var n = notes[i];
      if (n.status === 1) continue;
      var cc = normColor(n.color) || "";
      if (key === "__none__") { if (!cc) c++; }
      else if (cc && cc.toUpperCase() === key) c++;
    }
    return c;
  }

  function hasNoColorNotes() {
    for (var i = 0; i < notes.length; i++) if (!normColor(notes[i].color)) return true;
    return false;
  }

  /* ---------- 拖到边界的提示色（前端本地偏好，存 localStorage） ----------
     默认暖红 #FF6F61。CSS 侧用 --edge-r/g/b 三个分量拼 rgba，
     这样渐变、边框、外发光都跟着一个色走，不用改多处。 */
  var EDGE_COLORS = ["#FF6F61", "#FFA94D", "#FFD43B", "#51CF66", "#4DABF7", "#B197FC", "#FF8FB1"];

  function applyEdgeColor(hex) {
    if (!/^#[0-9a-fA-F]{6}$/.test(hex)) return;
    var v = parseInt(hex.slice(1), 16);
    var st = document.documentElement.style;
    st.setProperty("--edge-r", String((v >> 16) & 255));
    st.setProperty("--edge-g", String((v >> 8) & 255));
    st.setProperty("--edge-b", String(v & 255));
    try { localStorage.setItem("edgeHintColor", hex); } catch (e) { diag("L1614", e); }
  }

  function edgeColorNow() {
    var c = null;
    try { c = localStorage.getItem("edgeHintColor"); } catch (e) { diag("L1619", e); }
    return (c && /^#[0-9a-fA-F]{6}$/.test(c)) ? c.toUpperCase() : EDGE_COLORS[0];
  }

  function renderEdgeColors() {
    var host = document.getElementById("edgeColors");
    if (!host) return;
    var cur = edgeColorNow();
    host.innerHTML = EDGE_COLORS.map(function (c) {
      return '<i data-c="' + c + '" style="background:' + c + '"' +
        (c.toUpperCase() === cur ? ' class="on"' : '') + '></i>';
    }).join("");
    host.querySelectorAll("i").forEach(function (el) {
      el.onclick = function () {
        applyEdgeColor(el.getAttribute("data-c"));
        renderEdgeColors();
      };
    });
  }

  // 启动时恢复上次选的颜色（没有就用默认）
  (function () {
    try { applyEdgeColor(edgeColorNow()); } catch (e) { diag("L1641", e); }
  })();

  /* ---------- 提示闪烁节奏（慢 / 标准 / 快 / 不闪） ---------- */
  var EDGE_PULSES = [
    { k: "slow", n: "慢", v: "edgePulse 2.4s ease-in-out infinite" },
    { k: "std", n: "标准", v: "edgePulse 1.6s ease-in-out infinite" },
    { k: "fast", n: "快", v: "edgePulse 0.75s ease-in-out infinite" },
    { k: "vfast", n: "极快", v: "edgePulse 0.35s ease-in-out infinite" },
    { k: "off", n: "不闪", v: "none" }
  ];

  function edgePulseNow() {
    var k = null;
    try { k = localStorage.getItem("edgePulse"); } catch (e) { diag("L1655", e); }
    for (var i = 0; i < EDGE_PULSES.length; i++) if (EDGE_PULSES[i].k === k) return EDGE_PULSES[i];
    return EDGE_PULSES[1];      // 默认「标准」
  }

  function applyEdgePulse(k) {
    var item = EDGE_PULSES[1];
    for (var i = 0; i < EDGE_PULSES.length; i++) if (EDGE_PULSES[i].k === k) item = EDGE_PULSES[i];
    document.documentElement.style.setProperty("--edge-pulse-anim", item.v);
    try { localStorage.setItem("edgePulse", item.k); } catch (e) { diag("L1664", e); }
  }

  function renderEdgePulses() {
    var host = document.getElementById("edgePulses");
    if (!host) return;
    var cur = edgePulseNow().k;
    host.innerHTML = EDGE_PULSES.map(function (p) {
      return '<b data-k="' + p.k + '"' + (p.k === cur ? ' class="on"' : '') + '>' + p.n + '</b>';
    }).join("");
    host.querySelectorAll("b").forEach(function (el) {
      el.onclick = function () {
        applyEdgePulse(el.getAttribute("data-k"));
        renderEdgePulses();
      };
    });
  }

  (function () { try { applyEdgePulse(edgePulseNow().k); } catch (e) { diag("L1682", e); } })();

  function applyPalette(i) {
    var p = null;
    for (var k = 0; k < PALETTES.length; k++) if (PALETTES[k].i === i) p = PALETTES[k];
    if (!p) p = PALETTES[8];
    var st = document.documentElement.style;
    st.setProperty("--bg", p.bg);
    st.setProperty("--card", p.card);
    st.setProperty("--line", p.line);
    st.setProperty("--text", p.text);
    st.setProperty("--muted", p.muted);
    st.setProperty("--accent", p.accent);
    send("__setbg|" + p.bg);
    send("__setaccent|" + p.accent);
  }
  /* 优先级名称：名字属于「颜色」而不是某一条笔记 —— 同色的卡共用一个名字，改一次全变。
     留空 = 这个优先级不显示标签（也就是不露脸、不进筛选条）。 */
  function renderLabelGrid() {
    var host = document.getElementById("labelGrid");
    if (!host) return;
    host.innerHTML = NOTE_COLORS.map(function (c, i) {
      return '<div class="lgrow"><i style="background:' + c + '"></i>' +
             '<input class="lgin" type="text" data-i="' + i + '" spellcheck="false" ' +
             'autocomplete="off" placeholder="' + (i + 1) + ' 号色" value="' + esc(labels[i] || "") + '">' +
             '</div>';
    }).join("");
    host.querySelectorAll(".lgin").forEach(function (el) {
      var i = parseInt(el.getAttribute("data-i"), 10);
      // v2829：这里以前写死 maxlength="5"，但中文输入法上屏前的拼音也算长度 ——
      // "xuesheng" 8 个字母直接超限，浏览器就不让开始输入（表现为"根本打不出字"），
      // "kaifa" 5 个字母刚好卡在边上。所以上限只能在「上屏之后」按字数算，见 clipName。
      var ime = false;
      var commit = function () {
        var raw = el.value;
        var v = clipName(raw);
        if (v !== raw) el.value = v;
        if ((labels[i] || "") === v) return;
        var old = labels[i] || "";
        labels[i] = v;
        send("label|" + i + "|" + encodeURIComponent(v));
        // 正在筛的颜色被清掉名字 → 它的 chip 会消失，视图必须回落，否则就「筛着一样看不见的东西」
        if (!v && fkey === NOTE_COLORS[i]) {
          fkey = null;
          showHint("「" + (old || "这个优先级") + "」的名字清空了，筛选已回到全部");
        }
        renderStrip();
        render();
      };
      el.addEventListener("compositionstart", function () { ime = true; });
      el.addEventListener("compositionend", function () { ime = false; commit(); });
      el.addEventListener("input", function (e) {
        // 拼音还没上屏时不要动它：一旦此刻回写 / 重画，输入法候选框会被打断
        if (ime || e.isComposing) return;
        commit();
      });
      el.addEventListener("blur", function () { ime = false; commit(); });
      el.addEventListener("keydown", function (e) {
        if (e.key === "Enter" && !e.isComposing) { e.preventDefault(); el.blur(); }
      });
    });
  }

  function renderPalettes() {
    var host = document.getElementById("palettes");
    if (!host) return;
    host.innerHTML = PALETTES.map(function (p) {
      return '<div class="pal' + (p.i === settings.palette ? " on" : "") + '" data-p="' + p.i + '" ' +
             'style="background:linear-gradient(135deg,' + p.bg + ' 0%,' + p.card + ' 60%,' + p.accent + ' 100%)" ' +
             'title="' + p.n + '">' + p.i + "</div>";
    }).join("");
    host.querySelectorAll(".pal").forEach(function (el) {
      el.onclick = function () {
        var i = parseInt(el.getAttribute("data-p"), 10);
        settings.palette = i;
        applyPalette(i);
        send("palette|" + i);
        renderPalettes();
      };
    });
  }

  /* ---------- 附件 ---------- */
  var SVG_VIDEO = '<svg viewBox="0 0 40 40" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"><rect x="4" y="9" width="32" height="22" rx="3.5"/><path d="m16.5 15.5 8 4.5-8 4.5z" fill="currentColor" stroke="none"/></svg>';
  var SVG_IMAGE = '<svg viewBox="0 0 40 40" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" stroke-linecap="round"><rect x="4" y="8" width="32" height="24" rx="3.5"/><circle cx="13" cy="16" r="2.6"/><path d="m7 29 8-8.5 5.5 5 4.5-4.5 6.5 8"/></svg>';
  var SVG_DOC = '<svg viewBox="0 0 40 40" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" stroke-linecap="round"><path d="M11 3.5h13.5L34 13v22.5a2.5 2.5 0 0 1-2.5 2.5h-20A2.5 2.5 0 0 1 9 35.5v-29A2.5 2.5 0 0 1 11 3.5z"/><path d="M24.5 3.5V13H34"/></svg>';

  var SVG_X = '<svg viewBox="0 0 10 10" aria-hidden="true"><path d="M1.2 1.2 L8.8 8.8 M8.8 1.2 L1.2 8.8" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" fill="none"/></svg>';
  var SVG_PLAY = '<svg viewBox="0 0 10 10" aria-hidden="true">' +
    '<path d="M3 1.9 L8.5 5 L3 8.1 Z" fill="currentColor" stroke="currentColor" ' +
    'stroke-width="1.1" stroke-linejoin="round"/></svg>';

  /* 文件名：主体可以省略，后缀单独一段、永远可见（缩略图和文件图标一致） */
  function attNameHtml(name) {
    var s = String(name == null ? "" : name);
    var dot = s.lastIndexOf(".");
    var base = s, ext = "";
    if (dot > 0 && s.length - dot <= 9) { base = s.slice(0, dot); ext = s.slice(dot); }
    return '<div class="nm"><span class="bn">' + esc(base) + '</span>' +
           (ext ? '<span class="ex">' + esc(ext) + '</span>' : '') + '</div>';
  }

  /* 文件类型角标：Windows 没有关联图标时（apk/exe/zip…）不摆白纸，用和 Android 同色系的扩展名块 */
  var EXT_COLORS = {
    pdf: "#E2645C",
    doc: "#5B9DFF", docx: "#5B9DFF", rtf: "#5B9DFF", pages: "#5B9DFF",
    xls: "#7FAF7A", xlsx: "#7FAF7A", csv: "#7FAF7A", numbers: "#7FAF7A",
    ppt: "#E08A4B", pptx: "#E08A4B", key: "#E08A4B",
    zip: "#D9B94E", rar: "#D9B94E", "7z": "#D9B94E", tar: "#D9B94E", gz: "#D9B94E",
    exe: "#8E7BE0", msi: "#8E7BE0", bat: "#8E7BE0", cmd: "#8E7BE0", apk: "#8E7BE0", dmg: "#8E7BE0",
    txt: "#8FA3AE", md: "#8FA3AE", log: "#8FA3AE",
    jpg: "#5FA8A0", jpeg: "#5FA8A0", png: "#5FA8A0", gif: "#5FA8A0", webp: "#5FA8A0", heic: "#5FA8A0", bmp: "#5FA8A0",
    mp4: "#D07BA8", mov: "#D07BA8", mkv: "#D07BA8", avi: "#D07BA8",
    psd: "#A9866B", ai: "#A9866B", sketch: "#A9866B", fig: "#A9866B"
  };
  var FORCE_BADGE = { apk: 1, exe: 1, msi: 1, zip: 1, rar: 1, "7z": 1, tar: 1, gz: 1, dmg: 1 };
  function fileExt(name) {
    var s = String(name == null ? "" : name);
    var i = s.lastIndexOf(".");
    return i > 0 ? s.slice(i + 1).toLowerCase() : "";
  }
  function fileBadgeHtml(name) {
    var ext = fileExt(name);
    var label = (ext || "file").slice(0, 4).toUpperCase();
    var c = EXT_COLORS[ext] || "#8FA3AE";
    return '<span class="extbadge" style="--ec:' + c + '"><span class="extt">' + esc(label) + '</span></span>';
  }

  function attHtml(a) {
    var inner;
    if (a.thumb) {
      inner = '<img class="thumb" draggable="false" src="' + esc(a.thumb) + '" alt="" ' +
              'onerror="try{window.__needThumb&&window.__needThumb(this)}catch (e) { diag("L1814", e); }">';
      if (a.kind === "video") inner += '<span class="play">' + SVG_PLAY + '</span>';
      return '<div class="att has-thumb" data-att="' + esc(a.id) + '" data-kind="' + esc(a.kind || "file") + '" title="' + esc(a.name) + '">' +
             inner + attNameHtml(a.name) +
             '<div class="x" data-act="delatt">' + SVG_X + '</div></div>';
    }
    var ext = fileExt(a.name);
    var forceBadge = !!FORCE_BADGE[ext];
    if (a.fileIcon && !forceBadge) inner = '<img class="sysico" draggable="false" src="' + esc(a.fileIcon) + '" alt="">';
    // 还没抽到首帧时不要摆一个 40px 的大播放器图标，改成深色小块 + 小播放标
    else if (a.kind === "video" && !forceBadge) inner = '<span class="vidph">' + SVG_PLAY + '</span>';
    else if (a.kind === "image" && !forceBadge) inner = '<span class="ico">' + SVG_IMAGE + '</span>';
    else if (a.kind === "file" || forceBadge) inner = fileBadgeHtml(a.name);
    else inner = '<span class="ico">' + SVG_DOC + '</span>';

    var needAttr = (a.kind === "image" || a.kind === "video")
      ? ' data-needthumb="1"'
      : ((!a.fileIcon && !forceBadge) ? ' data-needicon="1"' : '');
    return '<div class="att"' + needAttr +
           ' data-att="' + esc(a.id) + '" data-kind="' + esc(a.kind || "file") + '" title="' + esc(a.name) + '">' +
           '<div class="thumbbox">' + inner + '</div>' +
           attNameHtml(a.name) +
           '<div class="x" data-act="delatt">' + SVG_X + '</div></div>';
  }

  /* 缩略图自愈：后台生成完成和全量推送经常撞车（DTO 里 thumb 是空的那一刻正好在生成），
     结果卡片永久停在类型图标上。这里补一条兜底：缺图就向 C# 要一次，
     img 加载失败（文件刚被清、URL 过期）也走同一条。每个附件每次运行只问一次。 */
  var _thumbAsked = {};
  function askThumb(ids) {
    if (!ids || !ids.length) return;
    var want = [];
    for (var i = 0; i < ids.length; i++) {
      var id = ids[i];
      if (!id || _thumbAsked[id]) continue;
      _thumbAsked[id] = 1;
      want.push(id);
    }
    if (want.length) { try { send("thumbneed|" + want.join(",")); } catch (e) { diag("L1852", e); } }
  }
  /* 图片加载失败（缓存被清/缩略图文件丢了）：先把这格换成类型图标，别留一个空白方块，
     再向 C# 要一次缩略图；生成好会走 setAttThumb 把这格换回真图。 */
  function attBoxForImg(a) {
    var box = a.querySelector(".thumbbox");
    if (box) return box;
    box = document.createElement("div");
    box.className = "thumbbox";
    a.insertBefore(box, a.firstChild);
    return box;
  }
  window.__needThumb = function (img) {
    try {
      var a = img && img.closest ? img.closest(".att") : null;
      if (!a) return;
      var kind = a.getAttribute("data-kind");
      var box = attBoxForImg(a);
      box.innerHTML = kind === "video"
        ? '<span class="vidph">' + SVG_PLAY + '</span>'
        : '<span class="ico">' + SVG_IMAGE + '</span>';
      // 播放标跟着旧图一起没了，重新挂上（真图回来时 setAttThumb 会再补一次）
      var id = a.getAttribute("data-att");
      if (id) askThumb([id]);
    } catch (e) { diag("L1858", e); }
  };
  /* 文件图标加载失败：同样先退回内置文档图标，再要一次系统图标 */
  window.__needIcon = function (img) {
    try {
      var a = img && img.closest ? img.closest(".att") : null;
      if (!a) return;
      var box = attBoxForImg(a);
      box.innerHTML = '<span class="ico">' + SVG_DOC + '</span>';
      var id = a.getAttribute("data-att");
      if (id) {
        a.setAttribute("data-needicon", "1");
        delete _iconAsked[id];
        askMissingIcons();
      }
    } catch (e) { diag("L0", e); }
  };
  function askMissingThumbs() {
    if (!listEl) return;
    var ids = [];
    listEl.querySelectorAll('.att[data-needthumb="1"]').forEach(function (a) {
      var id = a.getAttribute("data-att");
      if (id) ids.push(id);
    });
    askThumb(ids);
    askMissingIcons();
  }

  /* 文件类附件的系统图标自愈：DTO 生成那一刻附件实体还没同步到本机，fileIcon 就是空，
     卡片会一直停在通用文档图标。这里按「每次运行每格最多问一次 + 3 秒节流」向 C# 要，
     C# 只补这一格（setAttIcon），不重排列表；没取到（iconFail）就清标记，下次窗口聚焦再试。 */
  var _iconAsked = {};
  var _iconAskAt = 0;
  function askMissingIcons() {
    if (!listEl) return;
    var now = Date.now();
    if (now - _iconAskAt < 3000) return;
    _iconAskAt = now;
    var want = [];
    listEl.querySelectorAll('.att[data-needicon="1"]').forEach(function (a) {
      var id = a.getAttribute("data-att");
      if (!id || _iconAsked[id]) return;
      _iconAsked[id] = 1;
      want.push(id);
    });
    if (want.length) { try { send("iconneed|" + want.join(",")); } catch (e) { diag("L1888", e); } }
  }

  /* 从别的窗口切回来时补一轮：OneDrive 常常在程序启动之后才把 blob/缩略图落盘 */
  window.addEventListener("focus", function () {
    setTimeout(function () { try { askMissingThumbs(); } catch (e) { diag("L1893", e); } }, 350);
  });

  function reportOneAtt(el) {
    if (_sortDragging) return;
    if (!el.getAttribute("data-att")) return;      // 外部拖入的占位槽不是真附件
    var r = el.getBoundingClientRect();
    if (r.width < 8 || r.height < 8) return;
    send("attrects|" + el.getAttribute("data-att") + "," +
      Math.round(r.left) + "," + Math.round(r.top) + "," +
      Math.round(r.width) + "," + Math.round(r.height));
  }

  /* 滚动/重渲染后把所有可见附件热区重算一遍。
     以前滚动时发的是空串 —— C# 会把所有透明窗口藏起来，指针就直接落到卡片上，
     表现就是「滚动之后角标点不动、附件也拖不动，非得先把鼠标在每个附件上晃一遍」。 */
  var _attRaf = 0;
  var _attHideTimer = 0;
  var _attHidden = false;
  var _attRects = "";
  var _attForce = false;
  var _scrollBusy = false;
  var _scrollRaf = 0;
  var _lastScrollAt = 0;
  var _topBtnOn = false;
  var _doneBtnOn = false;
  var _prevNoteIds = {};
  var _dropNewPending = false;
  var _dropFlashId = null;
  var _dropPreviewEl = null;
  var _dropTargetEl = null;
  var _lastDragOverAt = 0;
  var _dragFileCount = 1;
  var _dragHintShown = false;   // 一轮拖拽只提示一次「松开后开始导入」
  var _upCount = 0, _upFinished = 0;   // 这一批拖入几个文件、已完成几个（进度条阶段 2→3）
  var _upCanceled = false;             // 用户点了进度卡取消：整批收尾时别再报「已保存」
  var _upChatZip = false;  // 这一批里有没有微信聊天记录包：那条路的进度由 C# 逐条回报、自己收尾
  var _upDraft = false;    // 这一批是「加进输入框草稿」：收尾话术不同，也不做整表重渲染
var _dragKind = "file";   // "file" | "text"：这一轮拖进来的是文件还是文字/链接
  var _topScrollRaf = 0;
  var _wheelTarget = 0;      // 热区转发的滚轮：累计目标位置
  var _wheelRaf = 0;
  var _wheelAnim = false;
  var _wheelAt = 0;

  /* 热区转发滚轮的补间：每帧吃掉剩余距离的 28%，连续滚轮会自然叠加。 */
  function wheelStep() {
    _wheelRaf = 0;
    if (!wrapEl) { _wheelAnim = false; return; }
    // 超过 280ms 没有新的滚轮就收手：绝不能让这条补间在用户已经改用手滚/其它方式时
    // 还把 scrollTop 往旧目标上拽（那样表现就是「滚一小段就卡住/被拉回去」）。
    if (Date.now() - _wheelAt > 280) { _wheelAnim = false; return; }
    var cur = wrapEl.scrollTop;
    var d = _wheelTarget - cur;
    if (Math.abs(d) < 0.5) {
      wrapEl.scrollTop = _wheelTarget;
      _wheelAnim = false;
      return;
    }
    wrapEl.scrollTop = cur + d * 0.28;
    _wheelRaf = requestAnimationFrame(wheelStep);
  }

  /* 一段滚动从开始到停手的整个过程里，热区层必须「冻结」：
     1) 一开头让 C# 把全部附件热区收起来（只发一次 atthide）；
     2) 滚动中不扫描 DOM、不发 attrects、不恢复热区 —— 每次恢复都是十几个
        分层窗 Show + 重新置顶，慢速滚动（一格一停）时几乎每格都要来一轮，
        这是滚轮卡顿的主因；
     3) 停手 400ms 后按新位置一次性恢复；鼠标一动可以提前恢复，hover 不迟钝。 */
  function beginScrollBurst() {
    if (_sortDragging || _scrollBusy) return;
    _scrollBusy = true;
    _attHidden = true;
    // 必须让 C# 把热区全收起来，否则滚动会「卡住」：
    // 热区是盖在缩略图上的原生窗，滚轮落在它身上就进不了 Chromium —— 只能靠
    // C# 转发一格过来。以前缩略图那一大片区域几乎每次滚轮都被吃掉，
    // 于是滚动变成「一格一格转发」，稍微有一点抖动就表现为滚不动 / 滚一小段就停。
    // 收起之后整块区域都还给页面，走的是 Chromium 原生平滑滚动，手感才对。
    // 代价只有一次「把窗口挪出屏幕」（一个 ~1.8ms），不是以前那种 Hide/Show 的几十毫秒。
    send("atthide");
  }
  function endScrollBurst() {
    if (!_scrollBusy) return;
    _scrollBusy = false;
    _attHidden = false;
    // 热区被收起过，即使矩形没变也必须重新上报一次，否则不会重新出现。
    reportAllAtts(true);
  }
  function scheduleAttRestore() {
    if (_attHideTimer) clearTimeout(_attHideTimer);
    _attHideTimer = setTimeout(function () {
      _attHideTimer = 0;
      endScrollBurst();
    }, 260);
  }

  function reportAllAtts(force) {
    if (_sortDragging) return;
    if (force) _attForce = true;
    // 滚动中扫出来的矩形下一帧就过期了，还会把刚收起来的热区全 Show 回来。
    // 先记下「欠一次强制上报」，停手后由 endScrollBurst() 补。
    if (_scrollBusy) return;
    _attHidden = false;
    if (_attRaf) return;
    _attRaf = requestAnimationFrame(function () {
      _attRaf = 0;
      if (_attHidden) return;
      var mustSend = _attForce;
      _attForce = false;
      var parts = [];
      var btnRects = [];
      var wrapR = wrapEl ? wrapEl.getBoundingClientRect() : null;
      if (topBtn && topBtn.classList.contains("on")) btnRects.push(topBtn.getBoundingClientRect());
      if (doneBtn && doneBtn.classList.contains("on")) btnRects.push(doneBtn.getBoundingClientRect());
      listEl.querySelectorAll(".att").forEach(function (el) {
        // 外部拖入的占位槽（.att-slot）没有 data-att：它不是真附件，
        // 报上去会让 C# 建一个 id=null 的热区，白吃掉这块区域的点击。
        if (!el.getAttribute("data-att")) return;
        var r = el.getBoundingClientRect();
        if (r.width < 8 || r.height < 8) return;
        if (r.bottom < 0 || r.top > window.innerHeight) return;
        // 附件跑到「列表可视区」之外时不要建热区：热区是原生 Topmost 独立窗口，
        // 会比 HTML 层级还高。超长卡片被拖到标题栏区域后，它的缩略图会把
        // 「批量编辑」「设置」这些按钮整个盖住，点下去等于点在热区上（用户 2026-11-09 实测）。
        if (wrapR && (r.top < wrapR.top - 2 || r.bottom > wrapR.bottom + 2)) return;
        // 右下角圆钮是 HTML 层；附件热区是原生 Topmost 窗口，会盖住按钮。
        // 只要矩形相交就不建热区（不能只判中心点：按钮边缘仍会被热区吃掉）。
        for (var bi = 0; bi < btnRects.length; bi++) {
          var br = btnRects[bi];
          var pad = 2;
          if (r.left < br.right + pad && r.right > br.left - pad &&
              r.top < br.bottom + pad && r.bottom > br.top - pad) return;
        }
        parts.push(el.getAttribute("data-att") + "," +
          Math.round(r.left) + "," + Math.round(r.top) + "," +
          Math.round(r.width) + "," + Math.round(r.height));
      });
      var payload = parts.join(";");
      // 滚动结束后位置常常没变；内容相同就不要再穿过 WebView2 消息通道。
      if (!mustSend && payload === _attRects) return;
      _attRects = payload;
      send("attrects|" + payload);
    });
  }

  /* 「等动画跑完再补报一次」的合并定时器：同一批渲染/动画只留最后一次。
     force=true 的报一定会穿过消息通道（不受 _attRects 去重影响）。 */
  var _attResyncTimer = 0;
  function scheduleAttResync(ms) {
    if (_attResyncTimer) clearTimeout(_attResyncTimer);
    _attResyncTimer = setTimeout(function () {
      _attResyncTimer = 0;
      try { reportAllAtts(true); } catch (e) { diag("L2044", e); }
    }, Math.max(80, ms || 0));
  }

  function updateTopButton() {
    if (!wrapEl || !topBtn) return;
    var on = !_sortDragging && !batchMode && wrapEl.scrollTop > 140;
    if (on === _topBtnOn) return;
    _topBtnOn = on;
    topBtn.classList.toggle("on", on);
    topBtn.tabIndex = on ? 0 : -1;
    topBtn.setAttribute("aria-hidden", on ? "false" : "true");
    // 按钮出现/消失会改变它遮挡的附件区域，必须让 C# 重新报一次热区，
    // 否则按钮刚出现时仍会被上一次的 Topmost 热区盖住。
    reportAllAtts(true);
  }

  function updateDoneButton() {
    if (!wrapEl || !doneBtn) return;
    var zone = listEl ? listEl.querySelector(".zone-done") : null;
    var on = false;
    if (zone && !_sortDragging && !batchMode) {
      var wr = wrapEl.getBoundingClientRect();
      var zr = zone.getBoundingClientRect();
      // 已完成区还没进入视口下沿时，给一个入口；滚过去后自动收起
      on = zr.top > wr.bottom - 56;
    }
    if (on === _doneBtnOn) return;
    _doneBtnOn = on;
    doneBtn.classList.toggle("on", on);
    doneBtn.tabIndex = on ? 0 : -1;
    doneBtn.setAttribute("aria-hidden", on ? "false" : "true");
    reportAllAtts(true);
  }

  function cancelTopScroll() {
    if (_topScrollRaf) {
      cancelAnimationFrame(_topScrollRaf);
      _topScrollRaf = 0;
    }
  }

  function flashButton(btn) {
    if (!btn) return;
    btn.classList.add("done");
    setTimeout(function () { btn.classList.remove("done"); }, 900);
  }

  function animateScrollTo(target, done, durMs) {
    if (!wrapEl) return;
    cancelTopScroll();
    // 热区转发的滚轮补间也在写 scrollTop：不先停掉它，按钮动画会跟它互相拉扯，
    // 表现就是「滚到半路被拽住」。全页任何时刻只允许一条滚动动画。
    if (_wheelRaf) { cancelAnimationFrame(_wheelRaf); _wheelRaf = 0; }
    _wheelAnim = false;
    var start = wrapEl.scrollTop;
    var dist = target - start;
    if (Math.abs(dist) < 1) {
      updateTopButton(); updateDoneButton();
      if (done) done();
      return;
    }
    var t0 = performance.now();
    var dur = durMs || Math.min(680, 260 + Math.abs(dist) * 0.12);
    function step(now) {
      var p = Math.min(1, (now - t0) / dur);
      var e = 1 - Math.pow(1 - p, 3);
      wrapEl.scrollTop = start + dist * e;
      if (p < 1) {
        _topScrollRaf = requestAnimationFrame(step);
        return;
      }
      _topScrollRaf = 0;
      wrapEl.scrollTop = target;
      updateTopButton(); updateDoneButton();
      reportAllAtts(true);
      if (done) done();
    }
    _topScrollRaf = requestAnimationFrame(step);
  }

  function scrollToTop() {
    if (!wrapEl) return;
    if (wrapEl.scrollTop <= 0) {
      flashButton(topBtn);
      showHint("已在顶部", 1200);
      return;
    }
    animateScrollTo(0, function () {
      flashButton(topBtn);
      showHint("已到顶部", 1200);
    });
  }

  function scrollToDone() {
    if (!wrapEl || !listEl) return;
    var zone = listEl.querySelector(".zone-done");
    if (!zone) { showHint("还没有已完成的待办", 1600); return; }
    var top = zone.getBoundingClientRect().top - wrapEl.getBoundingClientRect().top + wrapEl.scrollTop - 6;
    animateScrollTo(Math.max(0, top), function () {
      flashButton(doneBtn);
      showHint("已到已完成", 1200);
    });
  }

  function flashNote(id) {
    if (!listEl || !id) return;
    var el = null;
    try {
      el = listEl.querySelector('.note[data-id="' + String(id).replace(/"/g, "") + '"]');
    } catch (e) { return; }
    if (!el) return;
    el.classList.remove("pop");
    void el.offsetWidth;   // 强制重排，保证连点两次也能重播
    el.classList.add("pop");
    setTimeout(function () { el.classList.remove("pop"); }, 1150);
  }

  /* ---------- 渲染 ---------- */
  var _addPending = false;   // 按 Enter 新建：等这次 setNotes 回来做「滑到顶 + 闪一下」
  var _flipPrev = null;
  /* 筛选条：只有「至少一个优先级起了名字」才出现 —— 没起名字时页面跟以前完全一样。
     chip 数字只数没完成的；0 条的 chip 留着变暗，位置不跳。 */
  var _stripSig = "";   // 上次画出来的内容指纹：没变就一颗 chip 都不重建
  function renderStrip() {
    if (!stripEl) return;
    if (!stripEl._wheel) {
      stripEl._wheel = 1;
      // 竖滚轮 → 横向滚动（这一条永远不换行）
      stripEl.addEventListener("wheel", function (e) {
        if (stripEl.scrollWidth > stripEl.clientWidth) {
          e.preventDefault();
          stripEl.scrollLeft += (e.deltaY || 0);
        }
      }, { passive: false });
    }
    // 正在筛的颜色如果被改名清空了，就没有对应 chip 可高亮 —— 直接回「全部」
    if (fkey && fkey !== "__none__" && !labelOf(fkey)) fkey = null;

    if (!hasLabels()) {
      if (stripEl.classList.contains("on") || stripEl.innerHTML) {
        stripEl.classList.remove("on");
        stripEl.innerHTML = "";
      }
      _stripSig = "";
      return;
    }
    stripEl.classList.add("on");

    // 先把要画的东西算干净（顺序 / 名字 / 条数），顺便拼一个内容指纹
    var rows = [];
    for (var oi = 0; oi < labelOrder.length; oi++) {
      var li = labelOrder[oi];
      var lname = (labels[li] || "").trim();
      if (!lname) continue;
      var lc = NOTE_COLORS[li];
      rows.push({ idx: li, name: lname, key: lc, cnt: countFor(lc) });
    }
    var hasNone = hasNoColorNotes();
    var noneCnt = hasNone ? countFor("__none__") : 0;
    var sigParts = [fkey || ""];
    for (var si = 0; si < rows.length; si++) sigParts.push(rows[si].idx + ":" + rows[si].name + ":" + rows[si].cnt);
    sigParts.push(hasNone ? ("none:" + noneCnt) : "none:-");
    var sig = sigParts.join("|");

    /* 内容没变就直接返回，绝不重建 DOM。
       输入框兼做搜索：每敲一个键都会走 render()，而重建会让 .chip.on 从「无背景」
       再淡入一遍（CSS 有 .3s 过渡），看起来就是每按一下键那颗 chip 被按了一下。 */
    if (sig === _stripSig && stripEl.querySelectorAll(".chip").length) return;
    _stripSig = sig;

    /* 重画会把 chip 全部换新，正在拖的那颗会变成孤儿：先干净收掉这次拖动（不写盘） */
    if (_chipPtr || _chipDrag) {
      _chipPtr = null;
      _chipDrag = null;
      if (_chipGhost) { try { _chipGhost.parentNode.removeChild(_chipGhost); } catch (e0) { diag("L2215", e0); } _chipGhost = null; }
      stopChipAutoScroll();
      document.body.classList.remove('chip-dragging');
    }

    /* 选中态（.on）与选中色一律**写进 HTML**，插入后不再改 class/style：
       否则新元素会从「无背景」过渡到「有背景」，每次重建都要闪一下。 */
    var fk = fkey || "";
    var html = '<button type="button" class="chip' + (fk === "" ? " on" : "") + '" data-key="">全部</button>';
    for (var rj = 0; rj < rows.length; rj++) {
      var rr = rows[rj];
      var isOn = (fk === rr.key);
      var cls = "chip" + (isOn ? " on" : (rr.cnt ? "" : " dim"));
      var st = isOn ? ' style="background:' + rr.key + '3d;border-color:' + rr.key + '8f;color:' + rr.key + '"' : "";
      html += '<button type="button" class="' + cls + '" data-idx="' + rr.idx +
              '" data-key="' + rr.key + '"' + st + '>' +
              '<i style="background:' + rr.key + '"></i>' + esc(rr.name) +
              '<span class="n">' + rr.cnt + '</span></button>';
    }
    if (hasNone) {
      var onN = (fk === "__none__");
      var clsN = "chip" + (onN ? " on" : (noneCnt ? "" : " dim"));
      html += '<button type="button" class="' + clsN + '" data-key="__none__">' +
              '<i class="none"></i>未设<span class="n">' + noneCnt + '</span></button>';
    }
    var _sc = stripEl.scrollLeft;   // 重画会把 scrollLeft 打回 0，先记下来，画完再放回去
    stripEl.innerHTML = html;
    stripEl.scrollLeft = _sc;

    Array.prototype.forEach.call(stripEl.querySelectorAll(".chip"), function (el) {
      var k = el.getAttribute("data-key");
      el.onclick = function () {
        if (Date.now() - _chipNoClick < 300) return;   // 刚拖完松手：这次 click 不该再切筛选
        setFilter(k || null);
      };
    });
    bindChipDrag();
  }

  /* ---------- chip 按住拖动换顺序 ----------
     跟卡片拖拽是一套心智：按住、移动超过一点才进入拖动，松手落位。
     只有「有名字的颜色」能挪；「全部」永远在开头，「未设」永远在末尾。 */
  var _chipDrag = null;
  var _chipNoClick = 0;   // 刚拖完的时间戳，用来吞掉那次误触的 click
  var _chipGhost = null;  // 跟着光标走的拖影
  var _chipAutoRaf = 0;   // 拖到筛选条边上时的自动横向滚动
  var _chipAutoDir = 0;   // -1 往左 / +1 往右 / 0 不动
  var _chipLastX = 0;
  /* 让位动画：DOM 一动，先把每颗 chip 用 transform 拉回它原来的位置，再放回去 ——
     观感跟列表里卡片拖动时的让位一致，而不是"啪"地跳一格。 */
  function flipChips(move) {
    var nodes = Array.prototype.slice.call(stripEl.querySelectorAll(".chip"));
    var first = [];
    var i;
    for (i = 0; i < nodes.length; i++) first.push(nodes[i].getBoundingClientRect());
    move();
    for (i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (n === _chipDrag) continue;            // 被拖的那颗由系统拖影跟着光标，不拉回去
      var a = first[i], b = n.getBoundingClientRect();
      var dx = a.left - b.left, dy = a.top - b.top;
      if (!dx && !dy) continue;
      n.style.transition = "none";
      n.style.transform = "translate(" + dx + "px," + dy + "px)";
      void n.offsetWidth;                        // 强制回流，让下面这帧从"原位"开始
      n.style.transition = "transform .34s cubic-bezier(.22,.72,.28,1)";
      n.style.transform = "";
    }
  }
  /* 拖动用指针事件自己做，不用浏览器原生拖放：
     原生拖放时"能不能放下"的光标由浏览器决定，经过别的 chip 的边框、卡片、列表空白处
     就会冒出禁止图标，而且 dropEffect 在脚本里改不动。自己拖光标就完全可控。 */
  var _chipPtr = null;      // 按住但还没拖起来
  function bindChipDrag() {
    if (stripEl._dragBound) return;
    stripEl._dragBound = 1;

    stripEl.addEventListener("pointerdown", function (e) {
      if (e.button !== 0 || e.isPrimary === false) return;
      var el = e.target.closest ? e.target.closest(".chip") : null;
      if (!el || !el.getAttribute("data-idx")) return;      // 全部 / 未设 不参与
      _chipPtr = { el: el, x: e.clientX, y: e.clientY, on: false, id: e.pointerId, homeNext: el.nextSibling };
    });

    document.addEventListener("pointermove", function (e) {
      var p = _chipPtr;
      if (!p) return;
      if (!p.on) {
        if (Math.abs(e.clientX - p.x) + Math.abs(e.clientY - p.y) < 5) return;   // 5px 内算点击，不打断切筛选
        p.on = true;
        _chipDrag = p.el;
        p.el.classList.add('dragging');
        document.body.classList.add('chip-dragging');
        try { p.el.setPointerCapture(p.id); } catch (e0) { diag("L2308", e0); }
        /* 原生拖放时浏览器自带一个跟手的拖影；自己拖就得造一个：那颗 chip 的复印件跟着光标走,
           原位那颗淡下去当占位,让位动画照旧 */
        var r0 = p.el.getBoundingClientRect();
        p.gx = e.clientX - r0.left;
        p.gy = e.clientY - r0.top;
        _chipGhost = p.el.cloneNode(true);
        _chipGhost.removeAttribute('data-idx');
        _chipGhost.className = 'chip chip-ghost';
        /* 拖影在 body 里（不在筛选条内），拿不到 .fstrip .chip 的样式，
           所以把原 chip 的实际样式抄过来，保证长得一模一样 */
        var cs = getComputedStyle(p.el);
        ['display','alignItems','justifyContent','gap','height','padding','borderRadius','borderWidth','borderStyle','borderColor','background','color','fontSize','lineHeight','fontWeight','fontFamily','letterSpacing','whiteSpace','boxSizing','fontVariantNumeric'].forEach(function(k){
          if (cs[k]) _chipGhost.style[k] = cs[k];
        });
        _chipGhost.style.position = 'fixed';
        _chipGhost.style.margin = '0';
        _chipGhost.style.left = r0.left + 'px';
        _chipGhost.style.top = r0.top + 'px';
        _chipGhost.style.width = r0.width + 'px';
        _chipGhost.style.pointerEvents = 'none';
        _chipGhost.style.zIndex = '99999';
        _chipGhost.style.transition = 'none';
        _chipGhost.style.boxShadow = '0 10px 22px rgba(0,0,0,.55),0 2px 5px rgba(0,0,0,.45)';
        p.el._ghostBase = { left: r0.left, top: r0.top };
        _chipGhost.style.transform = 'translate(0px,0px) scale(1.04)';
        document.body.appendChild(_chipGhost);
      }
      if (e.cancelable) e.preventDefault();     // 别顺手选到文字
      if (_chipGhost) {
        _chipGhost.style.transform = 'translate(' + (e.clientX - p.x) + 'px,' + (e.clientY - p.y) + 'px) scale(1.04)';
      }
      moveChip(e.clientX, e.clientY);
    }, { passive: false });

    /* 收尾：先让那颗拖影自己滑到落点、缩回原大、投影变浅，再把它收掉。
       直接 remove 会"啪"一下消失，看着像归位太快。 */
    function settleGhost(el, onDone) {
      var g = _chipGhost;
      var base = (el && el._ghostBase) || null;
      var finished = false;
      function finish() {
        if (finished) return;
        finished = true;
        if (g && g.parentNode) g.parentNode.removeChild(g);
        if (_chipGhost === g) _chipGhost = null;
        if (onDone) onDone();
      }
      if (!g || !base || !el) { finish(); return; }
      var slot = el.getBoundingClientRect();
      g.style.transition = "transform .44s cubic-bezier(.22,.72,.28,1), box-shadow .44s ease";
      g.style.transform = "translate(" + (slot.left - base.left) + "px," + (slot.top - base.top) + "px) scale(1)";
      g.style.boxShadow = "0 2px 6px rgba(0,0,0,.35)";
      g.addEventListener("transitionend", finish, { once: true });
      setTimeout(finish, 480);
    }

    function endChipDrag(e) {
      var p = _chipPtr;
      if (!p) return;
      _chipPtr = null;
      document.body.classList.remove("chip-dragging");
      try { p.el.releasePointerCapture(p.id); } catch (e0) { diag("L2370", e0); }
      stopChipAutoScroll();
      if (!p.on) {                       // 只是点了一下，交给 click 去切筛选
        if (_chipGhost) { try { _chipGhost.parentNode.removeChild(_chipGhost); } catch (e0) { diag("L2373", e0); } _chipGhost = null; }
        return;
      }
      _chipNoClick = Date.now();         // 吞掉松手后紧跟的那一次 click
      if (e && e.cancelable) e.preventDefault();
      var el = p.el;
      settleGhost(el, function () {
        el.classList.remove("dragging");
        commitChipOrder();
      });
    }

    /* 拖动中被打断（Esc / 窗口失焦 / 页面重画）：回到按下时的位置，不写盘 */
    function cancelChipDrag() {
      var p = _chipPtr;
      _chipPtr = null;
      stopChipAutoScroll();
      document.body.classList.remove("chip-dragging");
      if (!p || !p.on) { return; }
      var el = p.el;
      _chipNoClick = Date.now();
      flipChips(function () {
        if (p.homeNext && p.homeNext.parentNode === stripEl) stripEl.insertBefore(el, p.homeNext);
        else stripEl.appendChild(el);
      });
      settleGhost(el, function () {
        el.classList.remove("dragging");
        renderStrip();               // 顺序没变，按现有标签重画一遍即可
      });
    }

    document.addEventListener("keydown", function (e) {
      if (e.key !== "Escape") return;
      if (!_chipPtr || !_chipPtr.on) return;
      e.preventDefault();
      e.stopPropagation();
      cancelChipDrag();
    }, true);
    window.addEventListener("blur", function () {
      if (_chipPtr && _chipPtr.on) cancelChipDrag();
    });
    document.addEventListener("visibilitychange", function () {
      if (document.hidden && _chipPtr && _chipPtr.on) cancelChipDrag();
    });
    document.addEventListener("pointerup", endChipDrag);
    document.addEventListener("pointercancel", endChipDrag);
  }

  /* 把被拖的 chip 插到光标所在那颗的前面/后面，其余 chip 用 FLIP 让位 */
  function moveChip(x, y) {
    var el = _chipDrag;
    if (!el) return;
    _chipLastX = x;
    /* 拖到筛选条左右边缘就自动横向滚：不然超出可视区的 chip 永远够不着 */
    var sr = stripEl.getBoundingClientRect();
    var edge = 34;
    _chipAutoDir = (x < sr.left + edge) ? -1 : ((x > sr.right - edge) ? 1 : 0);
    startChipAutoScroll();
    var under = document.elementFromPoint(x, y);
    under = under && under.closest ? under.closest(".chip") : null;
    if (!under || under === el || !under.getAttribute("data-idx")) return;
    var r = under.getBoundingClientRect();
    var ref = (x > r.left + r.width / 2) ? under.nextSibling : under;
    if (ref === el || el.nextSibling === ref) return;     // 已经在这一格，别再动（否则会抖）
    flipChips(function () { stripEl.insertBefore(el, ref); });
  }


  /* 拖 chip 时贴边自动滚：每帧挪一点，并重新算一次"现在光标压在哪颗上面" */
  function startChipAutoScroll() {
    if (_chipAutoRaf) return;
    _chipAutoRaf = requestAnimationFrame(chipAutoTick);
  }
  function stopChipAutoScroll() {
    if (_chipAutoRaf) { cancelAnimationFrame(_chipAutoRaf); _chipAutoRaf = 0; }
    _chipAutoDir = 0;
  }
  function chipAutoTick() {
    _chipAutoRaf = 0;
    if (!_chipDrag) { _chipAutoDir = 0; return; }
    if (_chipAutoDir) {
      var before = stripEl.scrollLeft;
      stripEl.scrollLeft = before + _chipAutoDir * 8;
      if (stripEl.scrollLeft !== before) moveChip(_chipLastX, stripEl.getBoundingClientRect().top + 11);
    }
    _chipAutoRaf = requestAnimationFrame(chipAutoTick);
  }
  /* 松手：从 DOM 读回顺序，把「有名字的那些槽位」按新先后填回去，没名字的位置原样不动 */
  function commitChipOrder() {
    var el = _chipDrag;
    _chipDrag = null;
    if (el) el.classList.remove("dragging");
    var shown = [], nodes = stripEl.querySelectorAll(".chip[data-idx]"), i;
    for (i = 0; i < nodes.length; i++) shown.push(parseInt(nodes[i].getAttribute("data-idx"), 10));
    var namedOld = [];
    for (i = 0; i < labelOrder.length; i++) if ((labels[labelOrder[i]] || "").trim()) namedOld.push(labelOrder[i]);
    if (shown.length !== namedOld.length) return;         // 数量对不上（中途有名字被清空）：不写盘，等下次
    var changed = false;
    for (i = 0; i < shown.length; i++) if (shown[i] !== namedOld[i]) { changed = true; break; }
    if (!changed) return;
    var it = 0, out = [];
    for (i = 0; i < labelOrder.length; i++) {
      var v = labelOrder[i];
      out.push((labels[v] || "").trim() ? shown[it++] : v);
    }
    labelOrder = takeOrder(out);
    saveOrder();
    renderStrip();
  }

  /* 切筛选 = 换视图：已勾选的卡片立刻作废（否则会批量操作到看不见的卡片） */
  function setFilter(k) {
    k = k || null;
    if (k === fkey) return;
    fkey = k;
    batchSel = {};
    /* 筛选视图里不能拖排序。Sortable 的 disabled 是初始化时设的，不会自己跟着 fkey 变，
       所以每次切筛选都得重新下发一遍 —— 否则「按住卡片还能拖」，跟批量模式的行为不统一 */
    sortables.forEach(function (x) { try { x.option("disabled", !!fkey || batchMode); } catch (e0) { diag("L2491", e0); } });
    try { if (wrapEl) wrapEl.scrollTop = 0; } catch (e0) { diag("L2492", e0); }
    render();
    fadeInList();
    updateBatchCnt();
  }

  /* 换视图时整列淡入淡出（不再弹 toast）：动画慢一点，让人看清内容换了，而不是"闪一下" */
  var _fadeTimer = 0;
  function fadeInList() {
    if (!listEl) return;
    listEl.classList.remove("switching");
    void listEl.offsetWidth;            // 强制重排，让同一段动画能重放
    listEl.classList.add("switching");
    clearTimeout(_fadeTimer);
    _fadeTimer = setTimeout(function () { listEl.classList.remove("switching"); }, 700);
  }

  function visibleNotes() {
    var arr = notes;
    if (query) {
      var terms = searchTerms(query);
      arr = arr.filter(function (n) { return noteMatches(n, terms); });
    }
    if (fkey) arr = arr.filter(matchFilter);
    return arr;
  }

  /* ---------- 正文 / 链接解析块 --------------
     数据层：text 永远只放用户正文，link 只放解析结果。
     老数据（没有 link）仍然回退到 display，保证升级当次不乱。 */
  // 一条待办的全部链接卡（2860）：links 数组优先；旧数据只有 link 时当一张。
  function linksOf(n) {
    var outp = [], seen = {};
    if (!n) return outp;
    var push = function (l) {
      if (!l) return;
      var u = String(l.url || "").trim();
      if (!u) return;
      var k = u.toLowerCase();
      if (seen[k]) return;
      seen[k] = 1;
      outp.push(l);
    };
    if (n.links && n.links.length) for (var i = 0; i < n.links.length; i++) push(n.links[i]);
    if (!outp.length && n.link) push(n.link);
    return outp;
  }
  function linkOf(n) { var a = linksOf(n); return a.length ? a[0] : null; }
  function trimAuthor(v) {
    var s = String(v || "").trim().replace(/^[@＠]+/, "");
    if (!s) return "";
    var chars = Array.from(s);
    return chars.length > 26 ? chars.slice(0, 25).join("") + "…" : s;
  }
  // 标题位上是 URL 时等于没解析出标题：卡片只保留下面那行链接，避免同一条链接画两遍。
  function isUrlText(v) {
    return /^(https?:\/\/|www\.)/i.test(String(v || "").trim());
  }
  function isSocialHost(url) {
    try {
      var h = new URL(String(url || "")).host.toLowerCase();
      var hosts = ["x.com", "twitter.com", "t.co", "b23.tv", "bilibili.com", "bili2233.cn",
        "v.douyin.com", "douyin.com", "iesdouyin.com", "xhslink.com", "xiaohongshu.com",
        "weibo.com", "weibo.cn", "youtube.com", "youtu.be", "kuaishou.com", "v.kuaishou.com",
        "mp.weixin.qq.com", "weixin.qq.com"];
      for (var i = 0; i < hosts.length; i++) {
        var x = hosts[i];
        if (h === x || h.slice(-(x.length + 1)) === "." + x) return true;
      }
      return false;
    } catch (e) { return false; }
  }
  function bodyOf(n) {
    if (!n) return "";
    var bLs = linksOf(n);
    if (bLs.length) {
      var t = String(n.text || "");
      for (var bi = 0; bi < bLs.length; bi++) {
        var u = String(bLs[bi].url || "");
        if (u) t = t.split(u).join("");
      }
      t = t.replace(/\u00a0/g, " ").trim();
      // 早期微信导入会在正文前留「[链接]」，那不是用户正文，去掉后再判重。
      t = t.replace(/^\[(链接|Link)\]\s*/i, "").trim();
      // 老数据里 Text 可能还留着已经进 Link.Title 的那段原文：只显示一次，
      // 正文没有自己的字就不占位。新数据 Text 本来就只有用户正文。
      var lt = isUrlText(bLs[0].title) ? "" : String(bLs[0].title || "").replace(/\s+/g, " ").trim();
      if (lt && t.replace(/\s+/g, " ").trim() === lt) return "";
      // 老分享卡片：平台把「6.10 复制打开抖音…」整段写进了正文，解析标题又是同一段。
      // 只要正文是平台导购文案、或开头就是标题的前 16 个字，就按平台文案处理，不当用户正文。
      if (lt && isSocialHost(String(bLs[0].url || ""))) {
        var tn = t.replace(/\s+/g, " ").trim();
        if (/复制打开(抖音|快手|小红书)/.test(tn)) return "";
        var probe = tn.slice(0, Math.min(16, tn.length));
        if (probe.length >= 8 && lt.indexOf(probe) >= 0) return "";
      }
      return t;
    }
    // text 才是正文真源；display 只给没有 text 的老数据兜底。
    // 以前 display 优先，Android 0.9.153 之前新建的长笔记 display=前 200 字 + 「…」，
    // 桌面卡片和编辑页都会只读/只存这 201 字。
    return String(n.text || n.display || "");
  }
  function linkCardHtml(lk, query) {
    if (!lk) return "";
    var url = String(lk.url || "");
    var author = trimAuthor(lk.author);
    var title = isUrlText(lk.title) ? "" : String(lk.title || "").trim();
    var tHtml = query ? hlText(title, query) : esc(title);
    var aHtml = query ? hlText(author, query) : esc(author);
    var head = (title || author)
      ? '<div class="lk-title">' +
          (author ? '<span class="lk-author">【' + aHtml + '】</span>' : '') +
          tHtml +
        '</div>'
      : '';
    return '<div class="linkcard" data-act="openlink" data-href="' + esc(url) + '" title="' + esc(url) + '">' +
             head +
             '<div class="lk-url">' + esc(url) + '</div>' +
           '</div>';
  }
  function linkCardsHtml(n, query) {
    var ls = linksOf(n), h = "";
    for (var i = 0; i < ls.length; i++) h += linkCardHtml(ls[i], query);
    return h;
  }
  function noteFullText(n) {
    var b = bodyOf(n);
    var ls = linksOf(n);
    if (!ls.length) return b;
    var parts = [b];
    ls.forEach(function (lk) {
      var title = isUrlText(lk.title) ? "" : String(lk.title || "").trim();
      parts.push(lk.author || "", title, lk.url || "");
    });
    return parts.filter(Boolean).join("\n");
  }

  function render(animate) {
    var arr = visibleNotes();

    if (animate) {
      _flipPrev = {};
      listEl.querySelectorAll(".note").forEach(function (c) {
        // 先把还在跑的 FLIP 动画停掉再量位置。
        // getBoundingClientRect 会把 transform 算进去：动画没跑完时量到的是「视觉位置」，
        // 下一轮 FLIP 就按这个错误基准算位移，连续快速切换时会一直把卡片按在原地。
        try { c.getAnimations().forEach(function (a) { a.cancel(); }); } catch (eA) { diag("L2605", eA); }
        var ab = c.querySelector(".atts");
        _flipPrev[c.getAttribute("data-id")] = {
          top: c.getBoundingClientRect().top,
          h: c.offsetHeight,
          n: ab ? ab.querySelectorAll(".att").length : 0,
          ah: ab ? ab.offsetHeight : 0
        };
      });
    } else _flipPrev = null;

    // 未完成 / 已完成拆成两个独立容器：两个 SortableJS 实例 group 互不相通，
    // 拖动时根本过不去（单列表 + onMove 在 forceFallback 下拦不住，实测仍会插入）。
    var cardHtml = function (n) {
      try {
      var done = n.status === 1;
      var cc = normColor(n.color);
      var tname = cc ? labelOf(cc) : "";
      var atts = (n.atts && n.atts.length)
        ? '<div class="atts">' + n.atts.map(attHtml).join("") + '</div>' : "";
      // v2835：只渲染前 TEXT_LIMIT 个字符，整篇走「预览（N 字）」进大文本查看器
      var fullText = bodyOf(n);
      var clipped = fullText.length > TEXT_LIMIT;
      var shownText = clipped ? clipText(fullText, TEXT_LIMIT) : fullText;
      var textHtml = query ? hlText(shownText, query) : mdHtml(shownText);
      var linkHtml = linkCardsHtml(n, query);
      var justToggled = n.id === _toggleAnimId && n.status === _toggleAnimStatus;

      return '<div class="note' + (done?" done":"") + (n.id===selectedId?" selected":"") +
             '" data-id="' + esc(n.id) + '" data-done="' + (done?"1":"0") + '">' +
               (tname
                 ? '<span class="ntag" style="background:' + esc(cc) + '">' + esc(tname) + '</span>'
                 : "") +
               '<div class="' + (cc ? "bar has" : "bar") + '" data-act="color" ' +
               (cc ? 'style="background:' + esc(cc) + '"' : '') + '></div>' +
               '<div class="ring' + (done?" on":"") + (justToggled?" just":"") + '" data-act="toggle"></div>' +
               '<div class="chk' + (batchSel[n.id]?" on":"") + '" data-act="check">' + (batchSel[n.id]?"✓":"") + '</div>' +
               (done ? "" :
                 '<div class="pin' + (n.pinned ? " on" : "") + '" data-act="pin" title="' +
                 (n.pinned ? "取消置顶" : "置顶") + '">' +
                   '<svg viewBox="0 0 16 16"><path d="M8 2l4 4H9.6v4H6.4V6H4z"/>' +
                   '<path d="M3.2 12.2h9.6v1.4H3.2z"/></svg>' +
                 '</div>') +
               '<div class="body">' +
                 '<div class="text' + (query ? "" : " md") + '" data-act="text"' +
                   (fullText ? ' data-has="1"' : '') + '>' + textHtml + '</div>' +
                 linkHtml + atts +
                 '<div class="foot">' +
                   '<span class="upd">' + fmtStamp(n.updated) + '</span>' +
                   '<div class="acts"><span class="made">建 ' + fmtStamp(n.created) + '</span>' +
                   '<span class="exp" data-act="expand" style="display:none">预览</span>' +
                   '<span data-act="edit">编辑</span>' +
                   '<span class="del" data-act="delete">删除</span></div>' +
                 '</div>' +
               '</div>' +
             '</div>';
      } catch (eC) {
        // 一条坏数据不能拖垮整张列表：以前这里一抛，render() 在写 innerHTML 之前就断了，
        // 页面停在旧状态（本地已置灰的卡不下移），只能重启恢复。
        logJsError("cardHtml " + (n && n.id), eC);
        var safeId = esc(n && n.id);
        var safeTxt = esc(String((n && (n.display || n.text)) || "").slice(0, 500));
        return '<div class="note" data-id="' + safeId + '" data-done="0">' +
               '<div class="bar" data-act="color"></div>' +
               '<div class="ring" data-act="toggle"></div>' +
               '<div class="chk" data-act="check"></div>' +
               '<div class="body"><div class="text" data-act="text">' + safeTxt + '</div>' +
               '<div class="foot"><span class="upd"></span><div class="acts">' +
               '<span class="made"></span>' +
               '<span class="exp" data-act="expand" style="display:none">预览</span>' +
               '<span data-act="edit">编辑</span>' +
               '<span class="del" data-act="delete">删除</span></div></div></div></div>';
      }
    };

    // 三个独立容器：置顶 / 待办 / 已完成。每个 zone 一个 Sortable 实例、group 名字不同，
    // 所以「非置顶拖不进置顶区」是 group 隔离天然保证的，不需要额外拦截。
    var pinArr  = arr.filter(function (n) { return n.status !== 1 && n.pinned; });
    var todoArr = arr.filter(function (n) { return n.status !== 1 && !n.pinned; });
    var doneArr = arr.filter(function (n) { return n.status === 1; });

    var _h = (pinArr.length
        ? '<div class="zone zone-pin" data-zone="pin">' + pinArr.map(cardHtml).join("") + '</div>'
        : '') +
      '<div class="zone" data-zone="todo">' + todoArr.map(cardHtml).join("") + '</div>' +
      (doneArr.length
        ? '<div class="zone zone-done" data-zone="done">' + doneArr.map(cardHtml).join("") + '</div>'
        : '');
    listEl.innerHTML = _h;

    var old = document.querySelector(".empty");
    if (old) old.remove();
    if (!arr.length) {
      var e = document.createElement("div");
      e.className = "empty";
      if (fkey) {
        // 筛选下的空态：要说清楚「是筛选过出来的空」，并给一个立刻能按的出口
        e.className = "empty filtered";
        var sp = document.createElement("span");
        sp.textContent = "这个筛选下没有待办「" + filterName(fkey) + "」";
        var b = document.createElement("button");
        b.type = "button";
        b.textContent = "看全部";
        b.onmousedown = function (ev) { ev.preventDefault(); };
        b.onclick = function (ev) { ev.stopPropagation(); setFilter(null); };
        e.appendChild(sp);
        e.appendChild(b);
      } else {
        e.textContent = query ? ('没有匹配「' + query + '」的笔记') : "还没有笔记。上面输入框打点字，按 Enter 就有了。";
      }
      wrapEl.appendChild(e);
    }

    renderStrip();

    bind();
    initSortable();
    reportAllAtts(true);
    try { askMissingThumbs(); } catch (eT) { diag("L2724", eT); }
    updateTopButton();

    if (query) {
      searchBar.classList.add("on");
      searchBar.textContent = "匹配 " + arr.length + " 条 · Enter 新建 · Esc 退出搜索";
    } else searchBar.classList.remove("on");

    // 0 ↔ N：卡片长/缩都不要跳。
    //  · 0 → N：附件区从 0 高度涨起来；
    //  · N → 0：先把卡片钉回旧高度，再过渡到新的矮高度 —— 两次赋值都发生在
    //    同一帧里，浏览器只会画一次，用户看到的第一帧仍然是旧高度，所以不跳。
    // 这段动画靠「布局逐帧变化」带动下面的卡片，所以这一帧不能再叠加 FLIP。
    var boxAnim = false;
    var animMs = 0;          // 这一轮最长的一段动画：报矩形要等它跑完再报（见 render 末尾）
    if (_flipPrev) {
      listEl.querySelectorAll(".note").forEach(function (c) {
        var p = _flipPrev[c.getAttribute("data-id")];
        if (!p) return;
        var ab = c.querySelector(".atts");
        var n = ab ? ab.querySelectorAll(".att").length : 0;
        if (p.n === 0 && n > 0) {
          attBoxGrow(ab);
          boxAnim = true;
        } else if (p.n > 0 && n === 0) {
          var nh = c.offsetHeight;
          if (p.h && Math.abs(p.h - nh) > 2) {
            c.style.overflow = "hidden";
            c.style.height = p.h + "px";
            void c.offsetHeight;
            c.style.transition = "height " + ATT_BOX_MS + "ms " + ATT_BOX_EASE;
            c.style.height = nh + "px";
            (function (card) {
              setTimeout(function () {
                card.style.transition = "";
                card.style.height = "";
                card.style.overflow = "";
              }, ATT_BOX_MS + 40);
            })(c);
            boxAnim = true;
          }
        }
      });
      if (boxAnim) animMs = Math.max(animMs, ATT_BOX_MS);
    }

    if (_flipPrev && !boxAnim) {
      // 两遍走：先只读所有新位置，再统一建动画。
      // 以前是「读 rect → animate() → 读 rect → animate()…」，
      // animate 会让布局失效，下一次读又强制整篇重排，130 张卡就是 130 次全量重排，
      // 实测这一段独占 570ms（新建一条待办时下面所有卡都要位移，所以特别明显）。
      var moves = [];
      var _wr = wrapEl ? wrapEl.getBoundingClientRect() : null;
      listEl.querySelectorAll(".note").forEach(function (c) {
        var oldTop = _flipPrev[c.getAttribute("data-id")];
        if (!oldTop) return;
        var r = c.getBoundingClientRect();                    // 只读
        var d = oldTop.top - r.top;
        if (Math.abs(d) < 1) return;
        // 屏幕外的卡片动画看不见，白建 100 多个 animation（新建一条时下面全都要位移）。
        // 只给可视区上下各留一屏的卡片建动画。
        // 例外：刚点完成/取消完成的那一张必须动画。完成区在列表最底部时，它的新位置
        // 通常超过 400px，若也被过滤掉，用户看到的就是卡片瞬间消失、没有下移动画。
        var isToggleTarget = _toggleAnimId && c.getAttribute("data-id") === _toggleAnimId;
        if (!isToggleTarget && _wr && (r.bottom < _wr.top - 400 || r.top > _wr.bottom + 400)) return;
        moves.push({ el: c, d: d });
      });
      for (var mi = 0; mi < moves.length; mi++) {             // 再统一写
        var m = moves[mi];
        var dist = Math.abs(m.d);
        var dur = Math.round(Math.max(420, Math.min(1200, 300 + dist * 0.55)));
        if (dur > animMs) animMs = dur;
        try {
          m.el.animate([{ transform: "translateY(" + m.d + "px)" }, { transform: "none" }],
            { duration: dur, easing: "cubic-bezier(.45,0,.25,1)" });
        } catch (e) { diag("L2799", e); }
      }
    }
    // 这一轮已经消费掉「刚切换」标记：后续普通重绘不再给这张卡补对勾动画。
    _toggleAnimId = null;
    _toggleAnimStatus = -1;
    if (_toggleAnimTimer) { clearTimeout(_toggleAnimTimer); _toggleAnimTimer = 0; }
    _flipPrev = null;
    syncScrollbarGutter();
    syncAllExpand();
    /* 上面这一段（FLIP 位移用的是 transform、附件区是 height 过渡）会让
       getBoundingClientRect 在动画中途就变样。开头那次 reportAllAtts 是 rAF 里量的，
       正好落在动画刚开始的几帧上 —— 量到的全是「动画中途位置」，而热区是原生小窗，
       它会照着这个错位摆一整个下午（用户 2026-12-01 实测：点第一条待办打开了另一条的附件）。
       动画真正停下来之后再强制全量重报一次，把缓存覆盖成最终位置。 */
    scheduleAttResync(animMs + 120);
  }

  /* 滚动条宽度补偿：窗口宽度固定时，滚动条一出现就会把卡片挤窄 6px。
     有滚动条 → padding-right 4（4+6=10）；没有 → padding-right 10（10+0=10）。
     两种状态下卡片可用宽度一致，滚动条也不会压住卡片右缘。 */
  function syncScrollbarGutter() {
    var lw = wrapEl || document.querySelector(".list-wrap");
    if (!lw) return;
    var barW = lw.offsetWidth - lw.clientWidth;
    var want = (barW > 0 ? 8 : 14) + "px";   // 4/10 → 8/14：卡片右边缘再左移 4px
    if (lw.style.paddingRight !== want) lw.style.paddingRight = want;
  }
  // 窗口缩放会改变换行高度 → 滚动条可能出现/消失，下一帧补一次
  window.addEventListener("resize", function () { requestAnimationFrame(syncScrollbarGutter); });

  /* 滚动条出现/消失不一定伴随 render（搜索过滤、卡片展开、窗口缩放都会），
     所以再挂一个 ResizeObserver：内容或容器尺寸一变就重算 padding。
     函数内部有「值没变就不写」的判断，不会自己触发自己。 */
  (function initScrollbarGutterWatch() {
    if (!wrapEl || !listEl || !window.ResizeObserver) return;
    try {
      var ro = new ResizeObserver(function () { syncScrollbarGutter(); });
      ro.observe(listEl);
      ro.observe(wrapEl);
    } catch (e) { diag("L2839", e); }
  })();

  /* ---------- 完成/取消完成：先打勾，紧接着立刻下移（但不改滑动速度） ----------
     以前是点一下立刻 send("toggle")，卡片「嗖」地掉到已完成区时，圈上的对勾还没画出来。
     中间试过固定等 320ms，结果变成「打上勾 → 停一下 → 才下滑」，用户说停顿很明显。
     现在改成：本地把圈点亮 → 强制一次样式刷新（保证对勾这一帧就画出来）→ 下一帧立刻提交，
     只隔一个动画帧（约 16ms），既不会「没打勾就掉下去」，也不会「打完勾干等」。 */
  var _togglePending = {};
  // 记住「这一张是刚切换的」：render(true) 里普通卡片离视口超过 400px 会跳过 FLIP，
  // 完成区在 100+ 条列表底部时，刚点完成的卡就正好被跳过 → 看起来是瞬移、没有动画。
  // 这个 id 让目标卡豁免过滤，并且让重绘后的对勾补一次「画出来」的动画。
  var _toggleAnimId = null;
  var _toggleAnimStatus = -1;
  var _toggleAnimTimer = 0;
  function toggleWithAnim(id) {
    // 带时间戳：万一 rAF 回调没跑到（窗口被遮挡时浏览器会冻结 rAF），
    // 这张卡也不会被永久锁住点不动。
    if (_togglePending[id] && Date.now() - _togglePending[id] < 1500) return;
    var card = listEl.querySelector('.note[data-id="' + id + '"]');
    var n = find(id);
    if (!card || !n) { send("toggle|" + id); return; }

    var goingDone = n.status !== 1;
    _togglePending[id] = Date.now();
    var ring = card.querySelector(".ring");
    if (ring) ring.classList.toggle("on", goingDone);
    card.classList.toggle("done", goingDone);

    // 强制同步布局/样式计算：把「已点亮」这个状态落到当前帧。
    void card.offsetWidth;

    // 双 rAF：第一个 rAF 结束时浏览器已经把这一帧画出来了（对勾可见），
    // 第二个 rAF 再提交重排。总延迟约 16-32ms，人眼看就是「打勾的同时往下走」。
    // 注意：这里只负责「别等」，位移的速度曲线交给 render 里那条统一曲线，不要在这里改。
    requestAnimationFrame(function () {
      requestAnimationFrame(function () {
        delete _togglePending[id];
        _toggleAnimId = id;
        _toggleAnimStatus = goingDone ? 1 : 0;
        if (_toggleAnimTimer) clearTimeout(_toggleAnimTimer);
        _toggleAnimTimer = setTimeout(function () {
          if (_toggleAnimId === id) { _toggleAnimId = null; _toggleAnimStatus = -1; }
        }, 3000);
        send("toggle|" + id);
      });
    });
  }

  /* ---------- 右键 = 左键点待办圈（按下压感 / 移出取消 / 松手生效） ---------- */
  var _rpress = null;

  function rpHit(st, x, y) {
    function inside(el, pad) {
      if (!el) return false;
      var r = el.getBoundingClientRect();
      return x >= r.left - pad && x <= r.right + pad && y >= r.top - pad && y <= r.bottom + pad;
    }
    // 圈贴在卡片左侧外沿，算同一次交互的命中区
    return inside(st.card, 0) || inside(st.ring, 4);
  }
  function rpPaint(on) {
    if (!_rpress) return;
    _rpress.card.classList.toggle("pressing", on);
    if (_rpress.ring) _rpress.ring.classList.toggle("pressing", on);
  }
  function startRightPress(card, id) {
    cancelRightPress();
    _rpress = { card: card, ring: card.querySelector(".ring"), id: id, live: true };
    rpPaint(true);
  }
  function cancelRightPress() {
    if (!_rpress) return;
    var st = _rpress;
    _rpress = null;
    st.card.classList.remove("pressing");
    if (st.ring) st.ring.classList.remove("pressing");
  }
  document.addEventListener("mousemove", function (e) {
    if (!_rpress) return;
    // 右键已经在窗口外松开：直接作废
    if (!(e.buttons & 2)) { cancelRightPress(); return; }
    if (!_rpress.live) { return; }
    if (!rpHit(_rpress, e.clientX, e.clientY)) {
      // 移出卡片/圈 = 这次右键作废（松手也不生效），压感立刻收回
      _rpress.live = false;
      rpPaint(false);
    }
  }, true);
  document.addEventListener("mouseup", function (e) {
    if (e.button !== 2 || !_rpress) return;
    var st = _rpress;
    var ok = st.live && rpHit(st, e.clientX, e.clientY);
    cancelRightPress();
    if (ok) toggleWithAnim(st.id);
  }, true);
  window.addEventListener("blur", function () { cancelRightPress(); });

  function bind() {
    listEl.querySelectorAll(".note").forEach(function (card) {
      var id = card.getAttribute("data-id");

      // 批量模式下：卡片上任何位置（正文、缩略图、删除角标、待办圈、勾选框）
      // 都只做一件事 —— 选中/取消这一条。用捕获阶段，先于附件/角标自己的点击处理。
      card.addEventListener("click", function (e) {
        if (!batchMode) return;
        e.preventDefault();
        e.stopPropagation();
        toggleBatchSel(id);
      }, true);

      card.addEventListener("mousedown", function (e) {
        if (e.button !== 0 || batchMode || editingId === id) return;
        // 抓取点必须在这里记：SortableJS 的 onStart 里拿不到鼠标位置（originalEvent 不稳定），
        // 记成 0 的话活动区上界会退化成列表上沿，卡片会压到输入框上。
        try {
          var cr0 = card.getBoundingClientRect();
          _grabY = Math.max(0, Math.min(cr0.height, e.clientY - cr0.top));
          _cardH = cr0.height;
        } catch (e9) { diag("L2958", e9); }
        selectedId = id;
        listEl.querySelectorAll(".note").forEach(function (c) {
          c.classList.toggle("selected", c.getAttribute("data-id") === id);
        });
      });

      // 右键 = 和「左键点待办圈」完全同一套交互，不是一按就切换：
      //   按下 → 整卡下压 + 圈进入按下态（缩一下 + 强调色描边）
      //   松手时指针仍在卡/圈范围内 → 生效（走 toggle 通道，重排和完成态动画与点圈一致）
      //   中途移出卡+圈 → 立刻取消，松手也不生效（和按住圈移出去一样）
      // 设置里可以关掉。
      card.addEventListener("mousedown", function (e) {
        if (e.button !== 2) return;
        if (!settings.rightDone || batchMode || editingId === id) return;
        if (e.target.closest(".att")) return;                       // 附件有自己的右键菜单
        if (e.target.closest("[contenteditable='true']")) return;   // 正在编辑文字
        e.preventDefault();
        e.stopPropagation();
        startRightPress(card, id);
      });
      // 系统右键菜单必须拦掉；真正的切换在 mouseup 里做
      card.addEventListener("contextmenu", function (e) {
        if (!settings.rightDone || batchMode || editingId === id) return;
        if (e.target.closest(".att")) return;
        if (e.target.closest("[contenteditable='true']")) return;
        e.preventDefault();
        e.stopPropagation();
      });

      card.addEventListener("mouseenter", function () { cardHoverOn(card); });
      card.addEventListener("mouseleave", function () { cardHoverOff(card); });

      card.addEventListener("dblclick", function (e) {
        // 只排除附件和真正的操作按钮，卡片其余任何位置（文字、空白、色条、
        // 底部「建 11-18 16:45」那行创建时间）双击都复制。
        // 以前整块 .acts 都被排除，导致「建 xxx」成了死区：它不是按钮，双击却不复制。
        if (e.target.closest(".att")) return;
        if (e.target.closest(".acts [data-act]")) return;   // 预览 / 编辑 / 删除
        if (e.target.closest(".ring")) return;     // 待办圈
        if (e.target.closest(".chk")) return;      // 批量勾选框
        if (e.target.closest("[contenteditable='true']")) return;   // 正在编辑
        if (editingId === id) return;
        var n = find(id);
        if (!n) return;
        var txt = n.text || "";
        if (txt.trim().length) { send("copy|" + txt); return; }        // 有文字 → 复制文字
        if (n.atts && n.atts.length) { send("copyatts|" + id); return; } // 没文字但有附件 → 复制全部附件
        showHint("这条没有可复制的内容");                                 // 两样都没有（正常会被自动删除）
      });

      // 待办圈：按住它绝不能触发卡片拖动。
      // filter 选择器在某些路径下不够（SortableJS 有时仍会先接管 pointer），
      // 这里在圈上直接把事件源头拦掉 —— 冒泡都到不了列表容器。
      var ringEl = card.querySelector(".ring");
      if (ringEl) {
        ["mousedown", "pointerdown", "touchstart"].forEach(function (evName) {
          ringEl.addEventListener(evName, function (e) {
            // 右键要冒泡到卡片上走「右键 = 点圈」那套交互，不能在这里被拦掉
            if (e.button === 2) return;
            e.stopPropagation();
          }, true);
        });
        // 拖动手势本身也要挡（防止 WebView2 里 pointer 已经进入拖动状态）
        ringEl.addEventListener("dragstart", function (e) {
          e.preventDefault();
          e.stopPropagation();
        }, true);
      }

      /* 置顶角标：和待办圈一样的四层拦截 —— 它是个按钮，按住它绝不能拖动整条笔记。
         只加 filter/onStart 不够（实测还能拖到窗口外），必须在捕获阶段把按下事件拦下来，
         让 Sortable 的容器监听根本收不到。 */
      var pinEl = card.querySelector(".pin");
      if (pinEl) {
        ["mousedown", "pointerdown", "touchstart"].forEach(function (evName) {
          pinEl.addEventListener(evName, function (e) {
            if (e.button === 2) return;
            e.stopPropagation();
          }, true);
        });
        pinEl.addEventListener("dragstart", function (e) {
          e.preventDefault();
          e.stopPropagation();
        }, true);
      }

      // Markdown 链接：点开用系统默认浏览器，绝不能让 WebView2 自己导航
      //（那会把整个笔记界面导航走，等于白屏）。
      card.querySelectorAll(".md-a").forEach(function (a) {
        a.addEventListener("click", function (e) {
          e.preventDefault();
          e.stopPropagation();
          var h = a.getAttribute("data-href") || "";
          if (h) send("openurl|" + encodeURIComponent(h));
        }, true);
      });

      card.querySelectorAll("[data-act]").forEach(function (el) {
        el.addEventListener("click", function (e) {
          e.stopPropagation();
          var act = el.getAttribute("data-act");
          if (act === "toggle") { if (!batchMode) toggleWithAnim(id); }
          else if (act === "delete") {
            if (!batchMode) {
              var dn = find(id);
              var pv = clipText(dn ? (dn.text || "") : "", 60);
              askConfirm({
                title: "移入回收站？",
                quote: pv || "（这条没有正文）",
                tip: "不会彻底删掉，可以在「设置 → 回收站」里恢复。",
                ok: "移入回收站"
              }).then(function (yes) {
                if (!yes) return;
                send("delete|" + id);
                showHint("已移入回收站");
              });
            }
          }
          else if (act === "edit") { if (!batchMode) startEdit(id); }
          else if (act === "openlink") {
            if (!batchMode) {
              var h = el.getAttribute("data-href") || "";
              if (h) send("openurl|" + encodeURIComponent(h));
            }
          }
          else if (act === "check") { toggleBatchSel(id); }
          else if (act === "color") { openColorPop(e, id); }
          else if (act === "pin") { if (!batchMode) send("pin|" + id); }
          else if (act === "expand") { toggleExpand(card, id); }
        });
      });

      card.querySelectorAll(".att").forEach(function (el) {
        var attId = el.getAttribute("data-att");
        var badge = el.querySelector(".x");
        if (badge) {
          ["mousedown", "pointerdown", "touchstart"].forEach(function (evName) {
            badge.addEventListener(evName, function (e) { e.stopPropagation(); }, true);
          });
        }
        ["mousedown", "pointerdown"].forEach(function (evName) {
          el.addEventListener(evName, function (e) { e.stopPropagation(); }, true);
        });
        el.addEventListener("mouseenter", function () { reportOneAtt(el); });
        el.addEventListener("click", function (e) {
          e.stopPropagation();
          if (e.target.getAttribute("data-act") === "delatt") { send("delatt|" + attId); showHint("已移入附件回收站"); return; }
          send("open|" + attId);
        });
        el.addEventListener("contextmenu", function (e) {
          e.preventDefault(); e.stopPropagation();
          if (e.ctrlKey) { send("reveal|" + attId); showHint("已在资源管理器中定位"); }
          else { send("copyfile|" + attId); }
        });
      });
    });
  }

  /* 筛选视图里 Sortable 是 disabled，拖了毫无反应 —— 用户会以为坏了，所以真「开始拖」
     （位移超过 6px）时给一句提醒。只提醒一次，松手重置。 */
  document.addEventListener("pointerdown", function (e) {
    if (!fkey || batchMode || e.button !== 0) return;
    var t = e.target;
    if (!t || !t.closest || !t.closest(".note")) return;
    if (t.closest(".ring") || t.closest(".pin") || t.closest(".chk") ||
        t.closest(".att") || t.closest(".acts") || t.closest("[contenteditable='true']")) return;
    _fDragPt = { x: e.clientX, y: e.clientY, shown: false };
  }, true);
  document.addEventListener("pointermove", function (e) {
    if (!_fDragPt || _fDragPt.shown || !fkey) return;
    if (Math.abs(e.clientX - _fDragPt.x) + Math.abs(e.clientY - _fDragPt.y) < 6) return;
    _fDragPt.shown = true;
    showHint("筛选视图里不能拖动 · 先点「全部」再排序");
  }, true);
  document.addEventListener("pointerup", function () { _fDragPt = null; }, true);
  document.addEventListener("pointercancel", function () { _fDragPt = null; }, true);

  /* Esc 逐层退：输入框自己处理（清字/退批量）→ 设置面板自己有 X → 这里只负责退出筛选 */
  document.addEventListener("keydown", function (e) {
    if (e.key !== "Escape") return;
    if (editingId) return;
    if (document.activeElement === inputEl) return;
    if (document.querySelector(".panel.on")) return;
    if (!fkey) return;
    e.preventDefault();
    setFilter(null);
  });

  function initSortable() {
    if (sortable) { try { sortable.destroy(); } catch (e) { diag("L3148", e); } sortable = null; }
    sortables.forEach(function (x) { try { x.destroy(); } catch (e) { diag("L3149", e); } });
    sortables = [];

    var zones = listEl.querySelectorAll(".zone");
    Array.prototype.forEach.call(zones, function (zone) {
      var inst = new Sortable(zone, {
        // 让位动画：普通卡片干脆利落（560ms / easeOutQuad）。
        // 超高卡片（>320px）每次让位要挪很远，相同时间里视觉上就是「飞」，
        // 所以在 onStart 里把这次拖动的 animation 调到 760。
        animation: 560,
        easing: "cubic-bezier(0.25, 0.46, 0.45, 0.94)",
        axis: "y",
        ghostClass: "ghost", chosenClass: "chosen", dragClass: "dragging",
        // 幽灵必须挂到 body：挂在滚动容器里时它是 absolute，top 是「内容坐标」，
        // 和列表的可视上下沿（视口坐标）不是一套数；列表一滚，卡片还会被内容带跑。
        // 挂 body 后 Sortable 用 position:fixed，top/transform 都是视口坐标，
        // 钳制、边缘滚动、松手滑回才能算得准。
        forceFallback: true, fallbackOnBody: true, fallbackTolerance: 3,
        filter: function (evt, target) {
          if (!target) return false;
          if (target.closest && target.closest(".ring")) return true;
          if (target.closest && target.closest(".chk")) return true;
          if (target.closest && target.closest(".pin")) return true;   // 置顶角标是按钮，不是拖拽把手
          // 附件区块（含右上角删除角标）有自己的拖动/点击语义，绝不能顺带把整条笔记拖走
          if (target.closest && target.closest(".att")) return true;
          if (target.closest && target.closest("[contenteditable='true']")) return true;
          return false;
        },
        preventOnFilter: false,
        // 筛选视图里不许改顺序：拖拽是唯一被禁的操作（完成/置顶/改色/编辑/删除都照常）
        disabled: batchMode || !!fkey,
        scroll: false,
        group: "zone-" + zone.getAttribute("data-zone"),   // 互不相通：拖不过另一个区
        onStart: function (evt) {
          try {
            var tg = evt && evt.originalEvent && evt.originalEvent.target;
            if (tg && tg.closest && tg.closest(".att")) {
              _sortDragging = false; document.body.classList.remove("sorting");
              try { inst.cancel(); } catch (e0) { diag("L3187", e0); }
              return;
            }
            if (tg && tg.closest && tg.closest(".pin")) {
              _sortDragging = false; document.body.classList.remove("sorting");
              try { inst.cancel(); } catch (e0) { diag("L3192", e0); }
              return;
            }
            if (tg && tg.closest && tg.closest(".ring")) {
              _sortDragging = false; document.body.classList.remove("sorting");
              try { inst.cancel(); } catch (e0) { diag("L3197", e0); }
              return;
            }
          } catch (e1) { diag("L3200", e1); }

          try {
            var oe0 = evt && evt.originalEvent;
            var item0 = evt && evt.item;
            if (oe0 && item0 && typeof oe0.clientY === "number") {
              var r0 = item0.getBoundingClientRect();
              _grabY = Math.max(0, Math.min(r0.height, oe0.clientY - r0.top));
              _cardH = r0.height;
              // 超高卡片这次拖动用更长的让位动画；普通卡片保持 560 的干脆感
              try { inst.options.animation = (r0.height > 320) ? 760 : 560; } catch (eA) { diag("L3210", eA); }
            }
          } catch (e2) { diag("L3212", e2); }

          _sortDragging = true; document.body.classList.add("sorting");
          clearAllHover();                 // 拖起来立刻清掉残留 hover，拖动过程中也不再点亮别的卡片
          _limitDbgDone = false;
          _boundsDumped = false;
          _dragStartedAt = Date.now();
          _dragMvN = 0; _dragMvLast = 0; _dragMvMaxGap = 0;
          updateTopButton();
          _virtualY = null;
          _lastClientY = null;
          _lastClientX = null;
          _dragInst = inst;
          _dragZoneEl = zone;
          _dragItem = evt && evt.item ? evt.item : null;
          _dragHomeParent = evt && evt.item ? evt.item.parentNode : null;
          _dragHomeNext = evt && evt.item ? evt.item.nextSibling : null;
          _dragHomeOrder = (_dragHomeParent && _dragHomeParent.querySelectorAll)
            ? Array.prototype.map.call(_dragHomeParent.querySelectorAll(".note"), function (c) {
                return c.getAttribute("data-id");
              })
            : null;
          _lastFbTop = null;
          _dragStartFbTop = null;
          _pressY = null;
          // 附件热区是 Topmost 独立窗口，会盖在页面上面。拖卡片时若从缩略图上滑过，
          // 指针会被热区吃掉 → 页面收不到 mousemove → 拖动卡住/抽搐。
          // 拖动期间先让 C# 把所有热区收起来，onEnd 的 reportAllAtts() 再叫回来。
          send("attrects|");
          try {
            var it0 = evt && evt.item;
            _dragDoneState = !!(it0 && it0.classList && it0.classList.contains("done"));
            if (it0) {
              var ir0 = it0.getBoundingClientRect();
              _dragStartFbTop = ir0.top;
              // 基准也必须是「手」：卡片中心会被边缘钳制，手不会
              _dragStartCenterY = (_grabY > 0 && _grabY < ir0.height)
                ? (ir0.top + _grabY) : (ir0.top + ir0.height / 2);
            } else _dragStartCenterY = null;
          } catch (e5) { _dragDoneState = false; _dragStartCenterY = null; }

          var hh = _cardH || 80, lt = 0, lb = window.innerHeight;
          var bd0 = dragBounds();
          // 直接用列表可视区域做光标活动范围，不再用 grabY/卡片高去收缩 ——
          // 收缩后按下点可能落在范围外，系统每 8ms 把光标拽回边界，卡片就抽搐/拖不动。
          lt = bd0.top;
          lb = bd0.bottom;
          if (lb - lt < 80) lb = lt + 80;
          _dragListTop = bd0.top;
          _dragListBottom = bd0.bottom;
          _dragListH = Math.max(1, bd0.bottom - bd0.top);
          send("draggrip|" + Math.round(_grabY) + "|" + Math.round(hh) + "|" + lt + "|" + lb);

          // 诊断：活动区/窗口/滚动容器尺寸（一次拖动只记一次）。
          // 「拖出显示区」如果伴随 wrapBot > innerH，就是容器底边超出窗口，钳制线失效。
          try {
            var wr0 = wrapEl.getBoundingClientRect();
            send("dbg|bounds top=" + Math.round(bd0.top) + " bot=" + Math.round(bd0.bottom) +
              " innerH=" + window.innerHeight + " wrapTop=" + Math.round(wr0.top) +
              " wrapBot=" + Math.round(wr0.bottom) + " wrapH=" + Math.round(wr0.height) +
              " cardH=" + Math.round(hh) + " scrollTop=" + Math.round(wrapEl.scrollTop));
            _boundsDumped = true;
          } catch (e9) { diag("L3274", e9); }

          send("attrects|");
          send("dragbegin");
          startEdgeScroll();
          startClampLoop();
        },
        onDrag: function () {
          try {
            var fb1 = document.querySelector(".sortable-fallback");
            if (fb1) {
              var rbd = forceFallbackPos(fb1);
              _lastFbTop = (rbd ? rbd.top : fb1.getBoundingClientRect().top);
            }
          } catch (e) { diag("L3288", e); }
          updateOutZoneHint();
          updateDropLine();
        },
        onEnd: function (evt) {
          // 整个收尾都必须容错：这里一旦抛异常，Sortable 的 _nulling() 就执行不到，
          // 它内部的 _dragEl 永远非空 —— 下一次 mousedown 会被直接忽略，
          // 用户看到的就是「一个都拖不动了」。
          try {
          var item = (evt && evt.item) || _dragItem || null;
          // 指针松在另一个区里 = 这次拖放不成立，卡片要回到原来的位置。
          // 必须在清 _dragZoneEl 之前判断。
          var outZone = pointerOutOfZone(_dragZoneEl);
          // 跨区落点方向：目标区在本区上方 → 落到本区开头；在下方 → 落到本区末尾。
          // 拖动过程中占位预览就停在「本区里贴着目标区的那一端」，落点必须跟它一致。
          var outToTop = false;
          if (outZone && _dragZoneEl) {
            try { outToTop = pointerY() < _dragZoneEl.getBoundingClientRect().top; } catch (e0) { diag("L3305", e0); }
          }
          // 松手前最后钉一次：快甩时最后一帧可能没赶上 rAF，落点必须跟手一致
          if (!outZone) { try { pinDragItemByPointer(); } catch (ePin) { diag("L3308", ePin); } }
          _sortDragging = false; document.body.classList.remove("sorting");
          _dragInst = null;
          updateTopButton();
          _virtualY = null;
          _dragZoneEl = null;
          _dragStartCenterY = null;
          _dragStartFbTop = null;
          try {
            var fbx = document.querySelector(".sortable-fallback");
            if (fbx) { fbx.classList.remove("out-zone"); fbx.style.clipPath = ""; }
          } catch (e6) { diag("L3319", e6); }
          stopEdgeScroll();
          clearLimitHint();
          hideDropLine();
          send("dragend");
          reportAllAtts(true);

          // 按 DOM 里两个区的顺序重建 notes —— DOM 本身就是分组后的结果
          var ids = [];
          listEl.querySelectorAll(".zone").forEach(function (z) {
            z.querySelectorAll(".note").forEach(function (c) {
              ids.push(c.getAttribute("data-id"));
            });
          });
          var map = {};
          notes.forEach(function (n) { map[n.id] = n; });

          var fromTop = _lastFbTop;
          _lastFbTop = null;
          // 诊断用：一次拖动里页面收到多少帧移动、最大断档多久。
          // 「拖不动」如果伴随 maxgap 很大，就是指针被别的原生窗吃掉了；
          // 如果帧数正常但卡片不动，就是位置被钳住了。只有一行成本。
          send("dbg|dragmv ms=" + (Date.now() - _dragStartedAt) +
            " n=" + _dragMvN + " maxgap=" + _dragMvMaxGap +
            " grab=" + Math.round(_grabY) + " h=" + Math.round(_cardH));
          send("dbg|noteend out=" + (outZone ? 1 : 0) +
            " from=" + (fromTop == null ? "null" : Math.round(fromTop)) +
            " item=" + (item && item.isConnected ? "in" : "out"));

          // 跨区松手：把 DOM 顺序还原成按下时的样子，再慢慢滑回原位。
          // 以前这里是交给自己那个 Sortable 实例算落点（会先跑到本区最后一个），
          // 看起来就是「一闪就回去了 / 根本没动画」。
          if (outZone) {
            // 跨区拖不动时**不要回原位**，而是落到「本区里与目标区相邻的那一端」——
            // 也就是拖动过程中占位预览 / 指示线所在的位置（用户 2026-11-10 定案）。
            //   目标区在本区下方（置顶→未完成、未完成→已完成）→ 本区末尾
            //   目标区在本区上方（已完成→未完成、未完成→置顶）→ 本区开头
            try {
              if (_dragHomeParent && item) {
                if (outToTop && _dragHomeParent.firstChild) {
                  _dragHomeParent.insertBefore(item, _dragHomeParent.firstChild);
                } else {
                  _dragHomeParent.appendChild(item);
                }
              }
            } catch (e7) { diag("L3364", e7); }
            _dragHomeParent = null;
            _dragHomeNext = null;
            _dragHomeOrder = null;
            // DOM 顺序变了，数据必须跟着重建，否则下次渲染又跳回原位置
            try {
              var idsX = [];
              listEl.querySelectorAll(".zone").forEach(function (z) {
                z.querySelectorAll(".note").forEach(function (c) {
                  idsX.push(c.getAttribute("data-id"));
                });
              });
              var rebuiltX = [];
              idsX.forEach(function (id) { if (map[id]) rebuiltX.push(map[id]); });
              if (rebuiltX.length === notes.length) {
                var changedX = rebuiltX.map(function (n) { return n.id; }).join(",") !==
                               notes.map(function (n) { return n.id; }).join(",");
                if (changedX) {
                  lastOrderSnap = notes.map(function (n) { return n.id; });
                  notes = rebuiltX;
                  send("reorder|" + notes.map(function (n) { return n.id; }).join(","));
                }
              }
            } catch (e8) { send("dbg|outzone-reorder-err " + (e8 && e8.message ? e8.message : e8)); }
            slideToSlot(item, fromTop, true);
            return;
          }
          _dragHomeParent = null;
          _dragHomeNext = null;
          _dragHomeOrder = null;

          // 筛选态（顶部输入框有字 = 搜索）：DOM 里只有匹配项，
          // 不能整表重建，否则没匹配到的笔记会丢。
          if (query) {
            var merged2 = mergeVisibleOrder(ids, map);
            if (!merged2) { slideToSlot(item, fromTop); return; }   // 数据对不上就放弃
            var changed2 = merged2.map(function (n) { return n.id; }).join(",") !==
                           notes.map(function (n) { return n.id; }).join(",");
            if (!changed2) { slideToSlot(item, fromTop); return; }
            lastOrderSnap = notes.map(function (n) { return n.id; });
            notes = merged2;
            send("reorder|" + notes.map(function (n) { return n.id; }).join(","));
            slideToSlot(item, fromTop);
            return;
          }

          var rebuilt = [];
          ids.forEach(function (id) { if (map[id]) rebuilt.push(map[id]); });
          if (rebuilt.length !== notes.length) return;   // 数据不一致就放弃，别把笔记弄丢

          var changed = rebuilt.map(function (n) { return n.id; }).join(",") !==
                        notes.map(function (n) { return n.id; }).join(",");

          if (!changed) {
            // 跨区拖出去了但放不下（group 隔离），DOM 没动 → 滑回原位
            slideToSlot(item, fromTop);
            return;
          }

          lastOrderSnap = notes.map(function (n) { return n.id; });
          notes = rebuilt;
          send("reorder|" + notes.map(function (n) { return n.id; }).join(","));
          slideToSlot(item, fromTop);   // 从松手位置平滑滑到落点
          } catch (err) {
            _sortDragging = false; document.body.classList.remove("sorting");
            _dragInst = null;
            try { stopEdgeScroll(); } catch (e1) { diag("L3430", e1); }
            try { clearLimitHint(); } catch (e2) { diag("L3431", e2); }
            try { send("dragend"); } catch (e3) { diag("L3432", e3); }
            send("dbg|onend-err " + (err && err.message ? err.message : err));
          }
        }
      });
      sortables.push(inst);
    });
  }



  /* ---------- 预览 / 收起：正文超过 15 行时给一个折叠开关 ----------
     展开状态存在 _expanded 里，卡片重渲染（改颜色、切完成、拖拽排序）后不会自己收回去。 */
  var _expanded = {};

  function textOverflows(el) {
    if (!el) return false;
    return el.scrollHeight > el.clientHeight + 1;
  }

  function syncExpand(card) {
    if (!card) return;
    var id = card.getAttribute("data-id");
    var textEl = card.querySelector("[data-act='text']");
    var btn = card.querySelector("[data-act='expand']");
    if (!textEl || !btn) return;
    // v2835：被截断的笔记不在这张卡里展开（展开就是把整篇塞回 DOM，正是卡顿来源）。
    // 还是原来那颗「预览」，只在后面把字数标出来；点它进大文本查看器。
    if (isClipped(find(id))) {
      textEl.classList.remove("open");
      btn.style.display = "";
      var cn = find(id) || {};
      btn.textContent = "预览（" + fmtChars(String(noteFullText(cn)).length) + " 字）";
      return;
    }
    var open = !!_expanded[id];
    textEl.classList.toggle("open", open);
    var over = open ? true : textOverflows(textEl);
    btn.style.display = over ? "" : "none";
    var n0 = find(id);
    var cnt = n0 ? String(noteFullText(n0)).length : 0;
    btn.textContent = open ? "收起" : (over && cnt ? "预览（" + fmtChars(cnt) + " 字）" : "预览");
  }

  function toggleExpand(card, id) {
    if (!card) return;
    if (isClipped(find(id))) { openRaw(id); return; }
    if (_expanded[id]) delete _expanded[id]; else _expanded[id] = 1;
    syncExpand(card);
  }

  /* 全量同步「预览/收起」按钮。
     注意：textOverflows 读 scrollHeight 会强制整篇重新布局，
     以前是「逐张 写 class → 读 scrollHeight → 写 style」，
     读写交替 = 每张卡都把 100 多条卡重排一遍，O(n²)，
     实测 133 条时这一段独占 800ms。现在拆成两遍：先读完，再统一写。 */
  function syncAllExpand() {
    if (!listEl) return;
    var cards = listEl.querySelectorAll(".note");
    var plan = [], i, j;
    for (i = 0; i < cards.length; i++) {
      var card = cards[i];
      var id = card.getAttribute("data-id");
      var textEl = card.querySelector("[data-act='text']");
      var btn = card.querySelector("[data-act='expand']");
      if (!textEl || !btn) continue;
      var clipped = isClipped(find(id));
      var open = !!_expanded[id];
      plan.push({
        textEl: textEl, btn: btn, clipped: clipped, open: open,
        over: (clipped || open) ? true : textOverflows(textEl),
        chars: (function () {
          var n0 = find(id);
          return n0 ? String(noteFullText(n0)).length : 0;
        })()
      });
    }
    for (j = 0; j < plan.length; j++) {
      var p = plan[j];
      if (p.clipped) {
        p.textEl.classList.remove("open");
        p.btn.style.display = "";
        p.btn.textContent = "预览（" + fmtChars(p.chars) + " 字）";
        continue;
      }
      p.textEl.classList.toggle("open", p.open);
      p.btn.style.display = p.over ? "" : "none";
      p.btn.textContent = p.open ? "收起"
        : (p.over && p.chars ? "预览（" + fmtChars(p.chars) + " 字）" : "预览");
    }
  }

  /* ---------- 大文本查看器（v2835） ----------
     卡片只渲染前 TEXT_LIMIT 个字符，整篇在这里分页看。
     每页 RAW_PAGE 字符用 textContent 赋值：不跑 HTML 解析、也不跑 mdHtml 的全文正则，
     所以 158 万字符的笔记翻页也是毫秒级。 */
  var RAW_PAGE = 12000;
  var _raw = { id: null, page: 0, editing: false, pages: null, pageLen: 0, pid: null };
  var rawPanel = document.getElementById("rawpanel");
  var rawBody = document.getElementById("rawBody");
  var rawMd = document.getElementById("rawMd");
  var rawTa = document.getElementById("rawEdit2");
  var rawTitleEl = document.getElementById("rawTitle");
  var rawMetaEl = document.getElementById("rawMeta");
  var rawPageEl = document.getElementById("rawPage");
  var rawPrevBtn = document.getElementById("rawPrev");
  var rawNextBtn = document.getElementById("rawNext");
  var rawEditBtn = document.getElementById("rawEdit");
  var rawSaveBtn = document.getElementById("rawSave");

  function rawNote() { return _raw.id ? find(_raw.id) : null; }

  /* 把全文切成若干页：断行处切，且不切在未闭合的 ``` 围栏里，
     否则一页会从半个代码块开始，阅读态就废了。 */
  function buildPages(t) {
    var out = [], i = 0, len = t.length;
    while (i < len) {
      var end = Math.min(len, i + RAW_PAGE);
      if (end < len) {
        var nl = t.lastIndexOf("\n", end);
        if (nl > i + Math.floor(RAW_PAGE * 0.55)) end = nl + 1;
        var seg = t.slice(i, end);
        if (((seg.match(/```/g) || []).length) % 2) {      // 停在围栏里 → 补到收尾
          var close = t.indexOf("```", end);
          if (close < 0) end = len;
          else {
            var nl2 = t.indexOf("\n", close);
            end = nl2 < 0 ? len : nl2 + 1;
          }
        }
      }
      out.push(t.slice(i, end));
      i = end;
    }
    if (!out.length) out.push("");
    return out;
  }

  function rawPages(n) {
    var t = bodyOf(n);
    if (_raw.pages && _raw.pageLen === t.length && _raw.pid === n.id) return _raw.pages;
    _raw.pages = buildPages(t);
    _raw.pageLen = t.length;
    _raw.pid = n.id;
    return _raw.pages;
  }

  function rawPaint() {
    var n = rawNote();
    if (!n) return;
    var pages = rawPages(n);
    var page = Math.min(Math.max(0, _raw.page | 0), pages.length - 1);
    _raw.page = page;
    rawMd.innerHTML = mdHtml(pages[page]);        // 只渲染这一页（约 1.2 万字）
    rawBody.scrollTop = 0;
    rawPageEl.textContent = (page + 1) + " / " + pages.length;
    rawPrevBtn.disabled = page <= 0;
    rawNextBtn.disabled = page >= pages.length - 1;
    rawMetaEl.textContent = fmtChars(bodyOf(n).length) + " 字 · 第 " + (page + 1) + " / " + pages.length + " 页";
    rawTitleEl.textContent = "全文";
  }

  function rawMode(edit) {
    var n = rawNote();
    if (!n) return;
    _raw.editing = !!edit;
    rawBody.style.display = _raw.editing ? "none" : "";
    rawTa.style.display = _raw.editing ? "" : "none";
    rawPrevBtn.style.display = _raw.editing ? "none" : "";
    rawNextBtn.style.display = _raw.editing ? "none" : "";
    rawPageEl.style.display = _raw.editing ? "none" : "";
    rawEditBtn.style.display = _raw.editing ? "none" : "";
    rawSaveBtn.style.display = _raw.editing ? "" : "none";
    if (_raw.editing) {
      rawTa.value = n.text || "";
      rawTitleEl.textContent = "编辑全文";
      rawTa.scrollTop = 0;
    } else rawPaint();
    syncHotzones();
  }

  function openRaw(id, edit) {
    if (!find(id)) return;
    _raw.id = id;
    _raw.page = 0;
    _raw.pages = null;
    rawPanel.classList.add("on");
    rawMode(!!edit);
  }

  function closeRaw() {
    if (!rawPanel.classList.contains("on")) return;
    rawPanel.classList.remove("on");
    rawBody.style.display = "";
    rawTa.style.display = "none";
    rawEditBtn.style.display = "";
    rawSaveBtn.style.display = "none";
    rawPrevBtn.style.display = "";
    rawNextBtn.style.display = "";
    rawPageEl.style.display = "";
    _raw.id = null;
    _raw.editing = false;
    syncHotzones();
  }

  function rawCommit() {
    var n = rawNote();
    if (!n) return;
    var nt = rawTa.value.replace(/\r\n/g, "\n");
    if (nt === (n.text || "")) { showHint("没有改动"); rawMode(false); return; }
    n.text = nt;
    send("update|" + n.id + "|" + encodeURIComponent(nt));
    showHint("已保存");
    rawMode(false);
  }

  on("rawClose", closeRaw);
  on("rawPrev", function () { _raw.page = Math.max(0, (_raw.page | 0) - 1); rawPaint(); });
  on("rawNext", function () { _raw.page = (_raw.page | 0) + 1; rawPaint(); });
  on("rawEdit", function () { rawMode(true); });
  on("rawSave", rawCommit);
  document.addEventListener("keydown", function (e) {
    if (e.key !== "Escape") return;
    if (!rawPanel || !rawPanel.classList.contains("on")) return;
    e.preventDefault();
    e.stopPropagation();
    if (_raw.editing) rawMode(false); else closeRaw();
  }, true);

  /* ---------- 编辑 ---------- */
  function startEdit(id) {
    var card = listEl.querySelector('.note[data-id="' + id + '"]');
    if (!card) return;
    // v2835：超长笔记不在卡片里编辑（158 万字符挂到 contenteditable 上会冻住界面），
    // 直接进查看器的编辑模式，用 textarea 改。
    if (isClipped(find(id))) { openRaw(id, true); return; }
    var textEl = card.querySelector("[data-act='text']");
    if (!textEl) return;
    var n = find(id);
    if (!n) return;

    editingId = id;
    // 编辑态用 .linkedit 接管链接块，原来的只读块先藏起来，避免同一份标题/作者出现两次。
    var oldLinkCards = card.querySelectorAll(".linkcard");
    for (var oc = 0; oc < oldLinkCards.length; oc++) oldLinkCards[oc].style.display = "none";
    // 编辑态显示 **原始 Markdown 源**（不是渲染后的 HTML）：
    // 直接把 contenteditable 挂在渲染结果上，保存时 innerText 会丢掉 # * ` 这些标记。
    textEl.classList.remove("md");
    textEl.style.display = "block";
    textEl.textContent = bodyOf(n);
    textEl.setAttribute("contenteditable", "true");
    textEl.focus();
    var r = document.createRange();
    r.selectNodeContents(textEl); r.collapse(false);
    var sel = window.getSelection(); sel.removeAllRanges(); sel.addRange(r);

    // 链接块（2860）：一条待办可挂多张链接卡。每行 = 已解析标题/作者（只读）+ URL 输入框 + ×；
    // 底部「＋ 链接」加一行。结束编辑时整份走 setlinks 提交（顺序/增删/改地址都在这）。
    var oldLinks = linksOf(n);
    var oldUrls = oldLinks.map(function (l) { return String(l.url || ""); });
    var linkRows = oldLinks.map(function (l) { return { title: l.title || "", author: l.author || "", url: String(l.url || "") }; });
    var linkBox = document.createElement("div");
    linkBox.className = "linkedit";
    textEl.parentNode.insertBefore(linkBox, textEl.nextSibling);
    // 冒泡阶段才拦（must be false）：捕获阶段 stopPropagation 会把事件在到达「＋ 链接」/「×」按钮之前掐断，
    // 按钮自己的 click 监听永远收不到（上一版单链接编辑块留下的写法，真机鼠标点击实测踩到）。
    ["mousedown", "pointerdown", "click"].forEach(function (ev) {
      linkBox.addEventListener(ev, function (e) { e.stopPropagation(); }, false);
    });
    // 鼠标点「＋ 链接」/「×」/标题区时别让正文先失焦：一失焦 blur 处理器就把整个编辑页关掉，
    // 结果是「点了＋ 链接没反应、直接退出编辑」。输入框本身照常聚焦。
    linkBox.addEventListener("mousedown", function (e) {
      var tg = e.target;
      if (tg && tg.classList && tg.classList.contains("linkurl")) return;
      e.preventDefault();
    }, true);
    var linkRowHtml = function (r, i) {
      var rTitle = (!isUrlText(r.title) && r.title) ? String(r.title) : "";
      var rAuthor = r.author ? trimAuthor(r.author) : "";
      var roHtml = (rTitle || rAuthor)
        ? '<div class="lk-title">' +
            (rAuthor ? '<span class="lk-author">【' + esc(rAuthor) + '】</span>' : '') +
            (rTitle ? esc(rTitle) : '') +
          '</div>'
        : "";
      return '<div class="lk-row" data-i="' + i + '">' +
               (roHtml ? '<div class="lk-ro">' + roHtml + '</div>' : '') +
               '<div class="lk-line">' +
                 '<input class="linkurl" type="text" spellcheck="false" placeholder="粘贴或输入链接" value="' + esc(r.url) + '" />' +
                 '<span class="lk-remove" data-i="' + i + '" title="移除这张卡">×</span>' +
               '</div>' +
             '</div>';
    };
    var linkSync = function () {
      var ins = linkBox.querySelectorAll(".linkurl");
      for (var i = 0; i < ins.length && i < linkRows.length; i++) linkRows[i].url = ins[i].value;
    };
    var linkPaint = function () {
      var h = "";
      for (var i = 0; i < linkRows.length; i++) h += linkRowHtml(linkRows[i], i);
      h += '<div class="lk-add">＋ 链接</div>';
      linkBox.innerHTML = h;
      var ins = linkBox.querySelectorAll(".linkurl");
      for (var j = 0; j < ins.length; j++) {
        ins[j].addEventListener("keydown", function (e) {
          if (e.key === "Enter") { e.preventDefault(); finish(true); }
          if (e.key === "Escape") { e.preventDefault(); finish(false); }
          e.stopPropagation();
        });
        ins[j].addEventListener("blur", function () {
          setTimeout(function () {
            if (!editingId || editingId !== id) return;
            var a = document.activeElement;
            if (a && (a === textEl || textEl.contains(a) || linkBox.contains(a))) return;
            finish(true);
          }, 0);
        });
      }
      var addBtn = linkBox.querySelector(".lk-add");
      if (addBtn) addBtn.addEventListener("click", function () {
        linkSync();
        linkRows.push({ title: "", author: "", url: "" });
        linkPaint();
        var ins2 = linkBox.querySelectorAll(".linkurl");
        if (ins2.length) ins2[ins2.length - 1].focus();
      });
      var rms = linkBox.querySelectorAll(".lk-remove");
      for (var k = 0; k < rms.length; k++) {
        rms[k].addEventListener("click", function (e) {
          e.stopPropagation();
          linkSync();
          var idx = parseInt(this.getAttribute("data-i"), 10);
          if (idx >= 0 && idx < linkRows.length) linkRows.splice(idx, 1);
          linkPaint();
          // 被删的输入框如果正拿着焦点，重画后焦点会掉到 body 触发 blur 收掉编辑页；留在编辑区里。
          var leftIns = linkBox.querySelectorAll(".linkurl");
          if (leftIns.length && leftIns[Math.min(idx, leftIns.length - 1)]) leftIns[Math.min(idx, leftIns.length - 1)].focus();
          else { try { textEl.focus(); } catch (eF) {} }
        });
      }
    };
    linkPaint();

    var finishing = false;
    var finish = function (commit) {
      if (editingId !== id || finishing) return;
      finishing = true;
      var nt = textEl.innerText.replace(/\u00a0/g, " ").replace(/\r\n/g, "\n").trim();
      linkSync();
      var urlsNow = [];
      for (var i = 0; i < linkRows.length; i++) {
        var u = String(linkRows[i].url || "").trim();
        if (u) urlsNow.push(u);
      }
      editingId = null;
      textEl.removeAttribute("contenteditable");
      textEl.classList.add("md");
      textEl.innerHTML = mdHtml(commit ? nt : bodyOf(n));
      textEl.style.display = (commit ? nt : bodyOf(n)) ? "" : "none";
      if (linkBox && linkBox.parentNode) linkBox.parentNode.removeChild(linkBox);
      for (var oc2 = 0; oc2 < oldLinkCards.length; oc2++) oldLinkCards[oc2].style.display = "";

      if (commit) {
        // 正文和链接分开提交：正文走 update，链接整份走 setlinks，互不覆盖。
        if (nt !== (n.text || "")) {
          send("update|" + id + "|" + encodeURIComponent(nt));
        }
        var changed = urlsNow.length !== oldUrls.length;
        for (var ci = 0; ci < urlsNow.length && !changed; ci++) if (urlsNow[ci] !== oldUrls[ci]) changed = true;
        if (changed) {
          send("setlinks|" + id + "|" + encodeURIComponent(JSON.stringify(urlsNow.map(function (u) { return { url: u }; }))));
        }
      }
    };

    // 点进链接输入框时正文会先 blur；等一拍再看 activeElement，
    // 焦点还在链接块里就不结束编辑，否则用户根本改不了 URL。
    textEl.addEventListener("blur", function () {
      setTimeout(function () {
        if (!editingId || editingId !== id) return;
        var a = document.activeElement;
        if (a && (a === textEl || textEl.contains(a) || linkBox.contains(a))) return;
        finish(true);
      }, 0);
    });
    textEl.addEventListener("keydown", function (e) {
      if (e.key === "Escape") { e.preventDefault(); finish(false); textEl.blur(); e.stopPropagation(); return; }
      // Enter = 结束编辑，Shift+Enter = 换行 —— 与新建输入框同一套手感。
      // 输入法组词时按下 Enter 是「上屏」，不能当成提交（isComposing / 229）。
      if (e.key === "Enter" && !e.shiftKey) {
        if (e.isComposing || e.keyCode === 229) { e.stopPropagation(); return; }
        e.preventDefault();
        finish(true);
        textEl.blur();
      }
      e.stopPropagation();
    });
  }

  /* ---------- 颜色 ---------- */
  var colorTargetId = null;
  function openColorPop(e, id) {
    colorTargetId = id;
    var r = e.currentTarget.getBoundingClientRect();
    /* 方案 A：两列清单，圆点 + 优先级名字。10 个一屏放完，没起名字的显示「—」，
       名字右上角的颜色也是这么来的 —— 面板跟卡片上的书签说的是同一件事。 */
    var html = '<div class="cp-g">';
    for (var i = 0; i < NOTE_COLORS.length; i++) {
      var c = NOTE_COLORS[i], nm = (labels[i] || "").trim();
      html += '<div class="cp-it" data-c="' + c + '">' +
              '<b style="background:' + c + '"></b>' +
              (nm ? '<span>' + esc(nm) + '</span>' : '<span class="e">—</span>') +
              '</div>';
    }
    html += '</div><div class="cp-clr" data-c="">清除这条的优先级</div>';
    colorPop.innerHTML = html;
    colorPop.classList.add("on");
    // 先显示出来量到真实尺寸，再夹进窗口，免得窄卡片旁边的面板被下边缘切掉
    var pw = colorPop.offsetWidth, ph = colorPop.offsetHeight;
    colorPop.style.left = Math.max(8, Math.min(window.innerWidth - pw - 10, r.left + 8)) + "px";
    colorPop.style.top = Math.max(8, Math.min(window.innerHeight - ph - 10, r.top)) + "px";
    // 色板是 HTML 弹层，压不住原生置顶的附件热区 —— 不撤掉的话点色块会点到后面的缩略图/卡片
    syncHotzones();
    colorPop.querySelectorAll("[data-c]").forEach(function (el) {
      el.onclick = function () {
        var nc = el.getAttribute("data-c") || "";
        if (colorTargetId) {
          send("color|" + colorTargetId + "|" + nc);
          // 改到筛选之外的颜色 → 卡片会立刻从视图里消失，说清楚原因，别让人以为记录丢了
          if (fkey === "__none__" && nc) {
            showHint("这条有了优先级（" + (labelOf(nc) || nc) + "），移出了当前筛选");
          } else if (fkey && fkey !== "__none__" && nc && nc.toUpperCase() !== fkey.toUpperCase()) {
            showHint("已改成「" + (labelOf(nc) || nc) + "」，移出了当前筛选");
          }
        }
        colorPop.classList.remove("on");
        colorTargetId = null;
        syncHotzones();
      };
    });
  }
  document.addEventListener("mousedown", function (e) {
    if (!colorPop.classList.contains("on")) return;
    if (e.target.closest(".colorpop")) return;
    colorPop.classList.remove("on");
    syncHotzones();
  });

  /* ---------- 批量设优先级（v2846） ---------- */
  function closePriPop() {
    if (!priPop) return;
    priPop.classList.remove("on");
    syncHotzones();
  }
  function openPriPop(btn) {
    if (!Object.keys(batchSel).length) { showHint("先选几条"); return; }
    var html = '<div class="cp-g">';
    for (var i = 0; i < NOTE_COLORS.length; i++) {
      var c = NOTE_COLORS[i], nm = (labels[i] || "").trim();
      html += '<div class="cp-it" data-c="' + c + '">' +
              '<b style="background:' + c + '"></b>' +
              (nm ? '<span>' + esc(nm) + '</span>' : '<span class="e">—</span>') +
              '</div>';
    }
    html += '</div><div class="cp-clr" data-c="">清除选中项的优先级</div>';
    priPop.innerHTML = html;
    priPop.classList.add("on");
    // 先显示再量尺寸，跟单条色板同一套夹边逻辑（别让菜单被窗口下沿切掉）
    var pw = priPop.offsetWidth, ph = priPop.offsetHeight;
    var r = btn.getBoundingClientRect();
    priPop.style.left = Math.max(8, Math.min(window.innerWidth - pw - 10, r.left)) + "px";
    priPop.style.top = Math.max(8, Math.min(window.innerHeight - ph - 10, r.bottom + 8)) + "px";
    priPop.querySelectorAll("[data-c]").forEach(function (el) {
      el.onclick = function () {
        var nc = el.getAttribute("data-c") || "";
        var ids = Object.keys(batchSel);
        if (!ids.length) { showHint("先选几条"); return; }
        // 本地先改：点完立刻看到颜色，C# 随后还会推一次全量校准
        for (var k = 0; k < ids.length; k++) { var n = find(ids[k]); if (n) n.color = nc; }
        send("batch|pri|" + nc + "|" + ids.join(","));
        closePriPop();
        var lname = labelOf(nc);
        showHint(nc ? ("已设为" + (lname ? "「" + lname + "」" : "优先级")) : "已清除优先级");
        enterBatch(false);
        batchSel = {}; render();
      };
    });
    syncHotzones();
  }
  document.addEventListener("mousedown", function (e) {
    if (!priPop || !priPop.classList.contains("on")) return;
    if (e.target.closest(".colorpop")) return;   // 菜单自己的点击
    if (e.target.closest("#batchPri")) return;   // 按钮自己 toggle，别在这里先关
    closePriPop();
  });
  document.addEventListener("keydown", function (e) {
    if (e.key === "Escape" && priPop && priPop.classList.contains("on")) closePriPop();
  }, true);

  /* ---------- 批量 ---------- */
  function toggleBatchSel(id) {
    if (batchSel[id]) delete batchSel[id]; else batchSel[id] = 1;
    var chk = listEl.querySelector('.note[data-id="' + id + '"] .chk');
    if (chk) { chk.classList.toggle("on", !!batchSel[id]); chk.textContent = batchSel[id] ? "✓" : ""; }
    updateBatchCnt();
  }
  function updateBatchCnt() {
    // 批量条不再显示文字提示（勾选框本身就是状态），保留函数给旧调用点用
  }
  function enterBatch(flag) {
    batchMode = flag;
    document.body.classList.toggle("batch", flag);
    batchBar.classList.toggle("on", flag);
    if (priPop) priPop.classList.remove("on");   // 进出批量都收起优先级菜单
    if (!flag) batchSel = {};
    // 批量模式下把附件热区整体撤掉：热区是原生窗，会把点击吃掉（变成打开文件），
    // 撤掉以后整卡任意位置（缩略图、删除角标、正文）都只做「选中」。
    send("batchmode|" + (flag ? "1" : "0"));
    syncHotzones();
    updateTopButton();
    updateBatchCnt();
    sortables.forEach(function (x) { try { x.option("disabled", flag || !!fkey); } catch (e) { diag("L3897", e); } });
  }
  function doBatch(op) {
    var ids = Object.keys(batchSel);
    if (!ids.length) { showHint("先选几条"); return; }
    if (op === "delete") {
      askConfirm({
        title: "移入回收站？",
        text: "选中的 " + ids.length + " 条会一起移进回收站。",
        tip: "不会彻底删掉，可以在「设置 → 回收站」里恢复。",
        ok: "移入回收站"
      }).then(function (yes) { if (yes) doBatchApply(op, ids); });
      return;
    }
    doBatchApply(op, ids);
  }
  function doBatchApply(op, ids) {
    send("batch|" + op + "|" + ids.join(","));
    showHint(op === "delete" ? "已移入回收站" : (op === "done" ? "已设为已办" : "已设为待办"));
    // 批量操作点一次就结束，不必再手动退出
    enterBatch(false);
    batchSel = {}; render();
  }

  /* ---------- 面板 ---------- */
  /* 页内确认弹窗：替代系统 confirm()。WebView2 里 confirm 会飘到页面顶部、
     还是浅色系统样式，跟整页的深色面板完全不搭，所以自己做一个同款面板。 */
  function askConfirm(o) {
    o = o || {};
    return new Promise(function (resolve) {
      var dlg = document.getElementById("askdlg");
      var tEl = document.getElementById("askText");
      var ok = document.getElementById("askOk");
      var cancel = document.getElementById("askCancel");
      document.getElementById("askTitle").textContent = o.title || "确认";
      tEl.innerHTML = "";
      if (o.text) { var p = document.createElement("div"); p.textContent = o.text; tEl.appendChild(p); }
      if (o.quote) { var q = document.createElement("div"); q.className = "quote"; q.textContent = o.quote; tEl.appendChild(q); }
      if (o.tip) { var tp = document.createElement("div"); tp.className = "tip"; tp.textContent = o.tip; tEl.appendChild(tp); }
      ok.textContent = o.ok || "确定";
      ok.className = o.danger ? "danger" : "primary";
      cancel.textContent = o.cancel || "取消";
      function done(v) {
        dlg.classList.remove("on");
        document.removeEventListener("keydown", onKey, true);
        dlg.onclick = null; ok.onclick = null; cancel.onclick = null;
        syncHotzones();
        resolve(v);
      }
      function onKey(e) {
        if (e.key === "Escape") { e.preventDefault(); e.stopPropagation(); done(false); }
        else if (e.key === "Enter") { e.preventDefault(); e.stopPropagation(); done(true); }
      }
      dlg.onclick = function (e) { if (e.target === dlg) done(false); };
      ok.onclick = function () { done(true); };
      cancel.onclick = function () { done(false); };
      document.addEventListener("keydown", onKey, true);
      dlg.classList.add("on");
      syncHotzones();
      setTimeout(function () { try { cancel.focus(); } catch (e) { diag("L3956", e); } }, 30);
    });
  }

  /* 任一 HTML 弹窗（设置/回收站）打开时，必须把附件热区整批撤掉：
     热区是原生 Topmost 小窗，会浮在弹窗上面 —— 点面板就会点中看不见的缩略图，
     轻则没反应，重则把 .bat/.exe 附件当“打开文件”执行掉（实测踩过）。 */
  function syncHotzones() {
    var ad = document.getElementById("askdlg");
    var off = !!batchMode ||
      (settingsPanel && settingsPanel.classList.contains("on")) ||
      (trashPanel && trashPanel.classList.contains("on")) ||
      (ad && ad.classList.contains("on")) ||
      (colorPop && colorPop.classList.contains("on")) ||
      (priPop && priPop.classList.contains("on")) ||
      (ctxEl && ctxEl.classList.contains("on"));
    try { send("hotzones|" + (off ? 1 : 0)); } catch (e) { diag("L3971", e); }
  }

  function openSettings(flag) {
    settingsPanel.classList.toggle("on", flag);
    if (flag) { renderPalettes(); renderEdgeColors(); renderEdgePulses(); renderLabelGrid(); try { send("state"); } catch (e) { diag("L3976", e); } }
    syncHotzones();
  }
  var _trashFromSettings = false;   // 是不是从「设置 → 回收站」进来的
  function openTrash(flag) {
    trashPanel.classList.toggle("on", flag);
    if (flag) send("trash");
    syncHotzones();
  }

  /* ---------- 截图识别模式（输入框右侧的按钮） ----------
     只有输入框空着的时候按钮才出现；一打字就淡出（用户明确要求）。
     选了它以后，往输入框里粘贴的图片不再当成附件，而是走 OCR 拆成多条待办；
     没选时保持原行为：整张图作为一条待办的附件。 */
  var _ocrMode = false;
  var composerOcrBtn = document.getElementById("composerOcr");

  function setOcrMode(on) {
    // 选了在线引擎但还没填 Key：直接告诉用户去设置里填，别让他粘贴完发现没反应
    if (on) {
      var eng = settings.ocrEngine || "baidu";
      // 密钥不再回显到页面（C# 只回 ocrKeySet 标记），所以判断「有没有配」要看标记，
      // 不能只看输入框里有没有值，否则配好了也会被这里拦住。
      var hasKey = !!settings.ocrKey || !!settings.ocrKeySet;
      var hasSecret = !!settings.ocrSecret || !!settings.ocrSecretSet;
      if (eng === "baidu" && (!hasKey || !hasSecret)) {
        showHint("先在设置里填百度 OCR 的 API Key / Secret Key", 4200);
        return;
      }
    }
    _ocrMode = !!on;
    if (composerWrap) composerWrap.classList.toggle("ocr", _ocrMode);
    if (inputEl) inputEl.placeholder = _ocrMode ? "粘贴待办截图，自动拆成多条…" : "记点什么…";
  }

  if (composerOcrBtn) {
    composerOcrBtn.addEventListener("mousedown", function (e) { e.preventDefault(); });
    composerOcrBtn.addEventListener("click", function (e) {
      e.preventDefault(); e.stopPropagation();
      setOcrMode(!_ocrMode);
      if (inputEl) { try { inputEl.focus(); } catch (e1) { diag("L4016", e1); } }
    });
  }

  /* ---------- 输入框草稿：文字 + 占位附件（关掉程序也不丢） ----------
     拖文件到输入框不再「松手就生成一条待办」，而是先在框里摆一格占位；
     按 Enter / 点「＋ 新建这条」才真正落库。文字同样处理：打字防抖落盘，
     下次启动原样回来。草稿存本机 AppData（不进数据目录）——
     它是未提交状态，跟着 OneDrive 跑既费流量、两台机器还会互相覆盖。 */
  var draftAttsEl = document.getElementById("composerAtts");
  var draft = { text: "", atts: [] };
  var _draftTextTimer = 0;
  var _draftTextSent = "";
  var _draftSig = "";
  var _draftCommitting = false;

  /* 只重建正式格，上传中的进度格原地保留（它们由 startUpload 管） */
  function renderDraftAtts(force) {
    if (!draftAttsEl) return;
    var sig = draft.atts.map(function (a) { return a.id; }).join(",");
    if (!force && sig === _draftSig) return;
    _draftSig = sig;
    Array.prototype.forEach.call(draftAttsEl.querySelectorAll(".att:not(.uping)"), function (el) {
      if (el.parentNode) el.parentNode.removeChild(el);
    });
    var anchor = draftAttsEl.querySelector(".att.uping");
    draft.atts.forEach(function (a) {
      var holder = document.createElement("div");
      holder.innerHTML = attHtml(a);
      var el = holder.firstElementChild;
      if (!el) return;
      el.classList.add("catt");
      el.setAttribute("data-cid", a.id);
      draftAttsEl.insertBefore(el, anchor || null);
    });
    draftAttsEl.classList.toggle("on", draftAttsEl.children.length > 0);
  }

  function draftUpTile(name) {
    var t = upTile(name);
    t.classList.add("catt", "uping");
    if (draftAttsEl) {
      draftAttsEl.appendChild(t);
      draftAttsEl.classList.add("on");
    }
    return t;
  }

  /* 拖进来的文件 → 草稿。走和卡片附件同一条分片管线，只是目标标记成 __draft__。 */
  function draftAddFiles(files) {
    if (!files || !files.length) return;
    _upCount = (_upCount || 0) + files.length;
    _upChatZip = false; _upCanceled = false; _upDraft = true;
    for (var i = 0; i < files.length; i++) {
      var f = files[i];
      var tile = draftUpTile(f.name);
      startUpload(f, "__draft__", tile);
    }
  }

  /* 拖进来的文字/链接 → 追加到输入框（和打字一个效果，不新建卡片） */
  function draftAppendText(text) {
    if (!text || !inputEl) return;
    var cur = inputEl.value;
    inputEl.value = cur ? (cur.replace(/\s+$/, "") + "\n" + text) : text;
    inputEl.style.height = "auto";
    inputEl.style.height = Math.min(220, Math.max(46, inputEl.scrollHeight)) + "px";
    if (typeof syncComposerClear === "function") syncComposerClear();
    markTyping();
    draftSaveTextSoon();
    showHint("已放进输入框，按 Enter 新建");
  }

  function draftSaveTextSoon() {
    if (!inputEl) return;
    if (_draftTextTimer) clearTimeout(_draftTextTimer);
    _draftTextTimer = setTimeout(flushDraftText, 300);
  }

  /* 立刻落盘（失焦 / 切走 / 关闭窗口前）：防抖窗口里直接关程序也不会丢最后几个字 */
  function flushDraftText() {
    if (!inputEl) return;
    if (_draftTextTimer) { clearTimeout(_draftTextTimer); _draftTextTimer = 0; }
    var v = inputEl.value;
    if (v === _draftTextSent) return;
    _draftTextSent = v;
    send("drafttext|" + encodeURIComponent(v));
  }

  /* 本机先清（乐观），C# 成功会推空草稿、失败会把占位推回来 */
  function draftClearLocal() {
    draft.text = "";
    draft.atts = [];
    _draftSig = "";
    _draftTextSent = "";
    renderDraftAtts(true);
  }

  function draftClearAll() {
    if (_draftTextTimer) { clearTimeout(_draftTextTimer); _draftTextTimer = 0; }
    draftClearLocal();
    send("draftclear");
  }

  /* Enter：草稿 → 一条待办。文字和附件走同一条命令，空文字带附件也允许建。 */
  function draftCommitNow() {
    if (_draftCommitting) return false;
    var v = inputEl ? inputEl.value.trim() : "";
    var hasAtts = draft.atts.length > 0;
    var uping = draftAttsEl ? draftAttsEl.querySelectorAll(".att.uping").length : 0;
    if (!v && !hasAtts && !uping) return false;
    if (uping) { showHint("还有文件在复制，等这一格转完再新建", 3200); return false; }
    var cbox = document.querySelector(".composer-box") || inputEl;
    var cr = cbox ? cbox.getBoundingClientRect() : null;
    _addPending = cr ? { top: cr.top, left: cr.left, w: cr.width } : true;
    _draftCommitting = true;
    if (draftAttsEl) draftAttsEl.classList.add("committing");
    // 乐观：先在本地插一张临时卡，按 Enter 立刻就能看到；C# 落库后 setNotes 会把它换成真卡片。
    // 以前是等「写盘 + PushAll + 全表重渲染」回来才出现，实测要一秒左右。
    try {
      var tmpId = "tmp-" + Date.now();
      var tmpNote = {
        id: tmpId, text: v, display: "", color: (fkey && fkey !== "__none__" ? fkey : ""),
        status: 0, created: Date.now(), updated: Date.now(), sort: Date.now(),
        pinned: false, atts: []
      };
      var at = 0;
      for (; at < notes.length; at++) if (notes[at] && notes[at].status !== 0) break;
      notes.splice(at, 0, tmpNote);
    } catch (eTmp) { diag("L0", eTmp); }
    send("adddraft|" + (fkey && fkey !== "__none__" ? fkey : "") + "|" + encodeURIComponent(v));
    if (inputEl) { inputEl.value = ""; inputEl.style.height = "auto"; }
    query = "";
    draftClearLocal();
    if (typeof syncComposerClear === "function") syncComposerClear();
    render();
    setTimeout(function () {
      _draftCommitting = false;
      if (draftAttsEl) draftAttsEl.classList.remove("committing");
    }, 1400);
    return true;
  }

  /* ---------- 草稿占位附件：删除 + 拖动排序 ---------- */
  if (draftAttsEl) {
    draftAttsEl.addEventListener("click", function (e) {
      var x = e.target && e.target.closest ? e.target.closest(".x") : null;
      if (!x) return;
      e.preventDefault();
      e.stopPropagation();
      var el = x.closest(".att");
      if (!el) return;
      var id = el.getAttribute("data-cid");
      if (!id) return;
      // 先播退场动画再报给 C#；setDraft 回来时结构已一致，不会把动画打断
      el.classList.add("leaving");
      draft.atts = draft.atts.filter(function (a) { return a.id !== id; });
      _draftSig = draft.atts.map(function (a) { return a.id; }).join(",");
      setTimeout(function () { send("draftdel|" + id); }, 170);
    });

    var _cd = null;
    function cdGhost() {
      var el = _cd.el;
      var r = el.getBoundingClientRect();
      var g = el.cloneNode(true);
      g.classList.remove("leaving");
      g.classList.add("catt-ghost");
      g.style.left = r.left + "px";
      g.style.top = r.top + "px";
      g.style.width = r.width + "px";
      document.body.appendChild(g);
      _cd.ghost = g;
      _cd.offX = _cd.x0 - r.left;
      _cd.offY = _cd.y0 - r.top;
      el.classList.add("dragging-att");
    }
    function cdOthers() {
      return Array.prototype.slice.call(draftAttsEl.querySelectorAll(".att:not(.uping)"))
        .filter(function (k) { return k !== _cd.el; });
    }
    function cdMoveGhost(x, y) {
      var g = _cd.ghost;
      if (!g) return;
      g.style.transform = "translate(" + (x - _cd.offX - parseFloat(g.style.left)) + "px," +
        (y - _cd.offY - parseFloat(g.style.top)) + "px)";
    }
    /* 拖到哪一格：按「阅读顺序」决定插在前面还是后面（同一行看 x 中线，跨行看 y） */
    function cdReorderAt(x, y) {
      var others = cdOthers();
      if (!others.length) return;
      var best = -1, bestD = Infinity, bestBefore = true;
      for (var i = 0; i < others.length; i++) {
        var r = others[i].getBoundingClientRect();
        var cx = r.left + r.width / 2, cy = r.top + r.height / 2;
        var d = Math.abs(x - cx) + Math.abs(y - cy) * 1.7;
        if (d < bestD) {
          bestD = d; best = i;
          bestBefore = (y < r.top + r.height * 0.5) || (y <= r.bottom && x < cx);
        }
      }
      if (best < 0) return;
      var idx = bestBefore ? best : best + 1;
      var ref = others[idx] || null;
      if (_cd.el.nextElementSibling === ref && _cd.el.parentNode === draftAttsEl) return;
      if (!ref && draftAttsEl.lastElementChild === _cd.el) return;
      var before = others.map(function (k) { return k.getBoundingClientRect(); });
      draftAttsEl.insertBefore(_cd.el, ref);
      others.forEach(function (k, i) {
        var r = k.getBoundingClientRect();
        var dx = before[i].left - r.left, dy = before[i].top - r.top;
        if (!dx && !dy) return;
        try {
          k.animate([{ transform: "translate(" + dx + "px," + dy + "px)" }, { transform: "none" }],
            { duration: 220, easing: "cubic-bezier(.22,1,.36,1)" });
        } catch (e) { diag("L0", e); }
      });
    }
    draftAttsEl.addEventListener("pointerdown", function (e) {
      if (e.button !== 0 || _draftCommitting) return;
      var el = e.target && e.target.closest ? e.target.closest(".att") : null;
      if (!el || el.parentNode !== draftAttsEl) return;
      if (el.classList.contains("uping")) return;
      if (e.target.closest(".x")) return;
      var id = el.getAttribute("data-cid");
      if (!id) return;
      _cd = { el: el, id: id, x0: e.clientX, y0: e.clientY, dragging: false, ghost: null, offX: 0, offY: 0 };
      try { el.setPointerCapture(e.pointerId); } catch (e1) { diag("L0", e1); }
      e.preventDefault();
    });
    draftAttsEl.addEventListener("pointermove", function (e) {
      if (!_cd) return;
      if (!_cd.dragging) {
        if (Math.abs(e.clientX - _cd.x0) + Math.abs(e.clientY - _cd.y0) < 5) return;
        _cd.dragging = true;
        cdGhost();
      }
      cdMoveGhost(e.clientX, e.clientY);
      cdReorderAt(e.clientX, e.clientY);
      e.preventDefault();
    });
    function cdEnd(commit) {
      if (!_cd) return;
      var st = _cd;
      _cd = null;
      if (!st.dragging) return;
      var el = st.el;
      var g = st.ghost;
      try {
        if (g) {
          var r = el.getBoundingClientRect();
          var gl = parseFloat(g.style.left), gt = parseFloat(g.style.top);
          var a = g.animate(
            [{ transform: g.style.transform || "none" },
             { transform: "translate(" + (r.left - gl) + "px," + (r.top - gt) + "px) scale(.92)", opacity: 0.15 }],
            { duration: 200, easing: "cubic-bezier(.22,1,.36,1)" });
          a.onfinish = function () { try { if (g.parentNode) g.parentNode.removeChild(g); } catch (e) { } };
          setTimeout(function () { try { if (g.parentNode) g.parentNode.removeChild(g); } catch (e) { } }, 320);
        }
      } catch (e2) { diag("L0", e2); }
      el.classList.remove("dragging-att");
      if (!commit) { renderDraftAtts(true); return; }
      // 本地顺序 = DOM 顺序；立刻落盘，C# 回推同序时不会重建（sig 相同）
      var ids = [];
      Array.prototype.forEach.call(draftAttsEl.querySelectorAll(".att:not(.uping)"), function (k) {
        var id = k.getAttribute("data-cid");
        if (id) ids.push(id);
      });
      draft.atts.sort(function (a, b) { return ids.indexOf(a.id) - ids.indexOf(b.id); });
      _draftSig = draft.atts.map(function (a) { return a.id; }).join(",");
      if (ids.length) send("draftorder|" + ids.join(","));
    }
    draftAttsEl.addEventListener("pointerup", function (e) { cdEnd(true); try { if (e.target.releasePointerCapture) e.target.releasePointerCapture(e.pointerId); } catch (er) { } });
    draftAttsEl.addEventListener("pointercancel", function () { cdEnd(false); });
  }

  /* ---------- 输入框 ---------- */
  if (inputEl) {
    var syncComposerClear = function () {
      var hasText = inputEl.value.length > 0;
      if (composerWrap) composerWrap.classList.toggle("hastext", hasText);
      if (composerHint) composerHint.classList.toggle("on", inputEl.value.trim().length > 0);
      // 一开始打字就自动退出截图识别模式（按钮同时也被 CSS 淡出）
      if (hasText && _ocrMode) setOcrMode(false);
    };

    var clearComposer = function () {
      if (_qTimer) { clearTimeout(_qTimer); _qTimer = null; }
      inputEl.value = "";
      query = "";
      inputEl.style.height = "auto";
      draftClearAll();                    // 文字 + 占位附件一起清（用户点「清除」就是不要了）
      syncComposerClear();
      render();
      inputEl.focus();
    };

    inputEl.addEventListener("input", function () {
      inputEl.style.height = "auto";
      inputEl.style.height = Math.min(220, Math.max(46, inputEl.scrollHeight)) + "px";
      syncComposerClear();
      draftSaveTextSoon();                 // 打字即落盘（300ms 防抖），关程序不丢
      var v = inputEl.value.trim();
      if (v === query) return;
      // 防抖：连续输入时只渲染最后一次，避免每个字符都重建整表（慢且闪）
      if (_qTimer) clearTimeout(_qTimer);
      _qTimer = setTimeout(function () {
        _qTimer = null;
        query = v;
        render();
      }, v ? 110 : 0);
    });
    inputEl.addEventListener("blur", function () {
      if (composerHint) composerHint.classList.remove("on");
      flushDraftText();
    });
    document.addEventListener("visibilitychange", function () {
      if (document.hidden) flushDraftText();
    });
    window.addEventListener("beforeunload", function () { flushDraftText(); });
    inputEl.addEventListener("keydown", function (e) {
      if (e.key === "Escape") {
        if (inputEl.value || query) {
          // 只清文字和筛选，占位附件保留 —— 误按一下 Esc 不该把拖进来的文件弄丢
          if (_qTimer) { clearTimeout(_qTimer); _qTimer = null; }
          inputEl.value = "";
          query = "";
          inputEl.style.height = "auto";
          syncComposerClear();
          draftSaveTextSoon();
          render();
        }
        else if (batchMode) enterBatch(false);
        return;
      }
      if (e.key === "Enter" && !e.shiftKey) {
        e.preventDefault();
        draftCommitNow();
      }
    });

    if (composerClear) {
      composerClear.addEventListener("mousedown", function (e) {
        e.preventDefault();
      });
      composerClear.addEventListener("click", function (e) {
        e.preventDefault();
        e.stopPropagation();
        clearComposer();
      });
    }
    syncComposerClear();
  }

  /* ---------- 按钮 ---------- */
  on("batchPri", function () {
    if (priPop && priPop.classList.contains("on")) { closePriPop(); return; }
    openPriPop(this);
  });
  on("batchTodo", function () { doBatch("todo"); });
  on("batchDone", function () { doBatch("done"); });
  on("batchDel", function () { doBatch("delete"); });
  /* 清理：不需要勾选，直接把「已完成」里的全部移进回收站（回收站里还能单条恢复）
     必须先二次确认 —— 这一下动的是几十条，误点代价太大。 */
  function cleanDoneConfirmed() {
    var n = 0;
    for (var i = 0; i < notes.length; i++) if (notes[i] && notes[i].status === 1) n++;
    if (!n) { showHint("「已完成」里没有待清理的"); return; }
    askConfirm({
      title: "清理已完成？",
      text: "「已完成」里的 " + n + " 条会一起移进回收站。",
      tip: "不会彻底删掉，可以在「设置 → 回收站」里恢复或整体清空。",
      ok: "移入回收站"
    }).then(function (yes) {
      if (!yes) return;
      send("batch|clean|");
      enterBatch(false);
      batchSel = {}; render();
      showHint("已把 " + n + " 条移入回收站");
    });
  }
  on("batchClean", function () { cleanDoneConfirmed(); });
  on("batchAll", function () {
    var all = visibleNotes();
    var allOn = Object.keys(batchSel).length < all.length;
    batchSel = {};
    if (allOn) all.forEach(function (n) { batchSel[n.id] = 1; });
    render(); updateBatchCnt();
  });
  on("batchExit", function () { enterBatch(false); });
  /* ---------- 卡片 hover 状态（带宽限）----------
     附件上面盖的是原生置顶小窗：指针从正文移到缩略图时，页面的 mouseleave 先到、
     C# 的 attHover(true) 后到，中间那一两帧就是「底部信息闪一下」。
     所以离开不立刻摘类，留 140ms 宽限；hover / attHover 再进来就取消。 */
  var _hoverTimers = new WeakMap();
  var _lastScrollAt = 0;          // 最近一次列表滚动时刻
  var _hoverPt = { x: -1, y: -1 };  // 指针位置（滚动停下后补 hover 用）
  function cardHoverOn(card) {
    if (!card) return;
    // 拖动期间一律不进入 hover 态：幽灵跟手滑过别的卡片时，那些卡片会收到
    // mouseenter，导致底部的「建 … / 编辑 / 删除」在拖动中乱闪（用户明确否掉的行为）。
    if (_sortDragging || _attDrag) return;
    // 滚动期间也不点亮：快速滚动时卡片一张张从指针下掠过，会连续触发 mouseenter，
    // 加上 140ms 宽限就变成「好几张卡的创建时间同时亮着」。滚动停下 240ms 后再补一次。
    if (Date.now() - _lastScrollAt < 160) return;
    var t = _hoverTimers.get(card);
    if (t) { clearTimeout(t); _hoverTimers["delete"](card); }
    card.classList.add("hovering");
  }
  function cardHoverOff(card) {
    if (!card) return;
    var t = _hoverTimers.get(card);
    if (t) clearTimeout(t);
    _hoverTimers.set(card, setTimeout(function () {
      _hoverTimers["delete"](card);
      card.classList.remove("hovering");
    }, 140));
  }
  /// 拖动一开始就把所有残留 hover 清干净（否则拖动前悬停的那张会一直亮着）
  function clearAllHover() {
    var cards = document.querySelectorAll(".note.hovering");
    for (var i = 0; i < cards.length; i++) cards[i].classList.remove("hovering");
  }

  /* 滚动 → 立刻清掉已亮的卡片；滚动停下 240ms 后，把指针下那张补回 hover 态
     （滚动过程中 mouseenter 被抑制了，不补的话停下后要动鼠标才有反应）。 */
  document.addEventListener("mousemove", function (e) {
    _hoverPt.x = e.clientX; _hoverPt.y = e.clientY;
    if (!_hoverFixPending) {
      _hoverFixPending = true;
      requestAnimationFrame(function () { _hoverFixPending = false; fixStaleHover(); });
    }
  }, true);
  var _hoverFixPending = false;
  /* 快速滚动时 mouseleave 有时不派发 → .hovering 会挂在已经滚走的卡片上，
     越滚越多（实测一次快速滚动后同时挂着 5 张）。指针一动就把非指针下的全清掉。 */
  function fixStaleHover() {
    var cards = document.querySelectorAll(".note.hovering");
    if (cards.length === 0) return;
    var el = document.elementFromPoint(_hoverPt.x, _hoverPt.y);
    var under = el && el.closest ? el.closest(".note") : null;
    for (var i = 0; i < cards.length; i++) if (cards[i] !== under) cards[i].classList.remove("hovering");
  }
  var _scrollHoverGuardAt = 0, _scrollEndTimer = 0;
  if (wrapEl) wrapEl.addEventListener("scroll", function () {
    var now = Date.now();
    _lastScrollAt = now;
    // body.scrolling 是 CSS 那一层的开关：`:hover` 由浏览器自己维护，JS 拦不住，
    // 只能让它整段失效。快速滚动时卡片连续掠过指针就不会再一张张点亮。
    document.body.classList.add("scrolling");
    clearAllHover();                                        // 每帧都清：滚动时本来就不该有 hover
    _scrollHoverGuardAt = now;
    clearTimeout(_scrollEndTimer);
    _scrollEndTimer = setTimeout(function () {
      document.body.classList.remove("scrolling");
      if (_sortDragging || _attDrag || batchMode) return;
      try {
        var el = document.elementFromPoint(_hoverPt.x, _hoverPt.y);
        var card = el && el.closest ? el.closest(".note") : null;
        if (card) cardHoverOn(card);
      } catch (e) { diag("L4198", e); }
    }, 240);
  }, { passive: true });

  /* ---------- 待办条：按住那一刻的压下反馈 ---------- */
  function clearNotePress() {
    var a = document.querySelectorAll(".note.pressing");
    for (var i = 0; i < a.length; i++) a[i].classList.remove("pressing");
  }
  document.addEventListener("mousedown", function (e) {
    var t = e.target;
    if (!t || !t.closest) return;
    // 置顶角标也是按钮：按它绝不能整卡下压 —— 那看起来像「这条开始被拖了」（用户 2026-11-10 反馈）
    // .acts 只排除真正的操作按钮：底部那行「建 xxx」是文字，按住它应该和按卡片其他地方一样有压下反馈。
    if (t.closest(".att") || t.closest(".ring") || t.closest(".acts [data-act]") ||
        t.closest(".chk") || t.closest(".pin") || t.closest("[contenteditable='true']")) return;
    var n = t.closest(".note");
    if (n) n.classList.add("pressing");
  }, true);
  document.addEventListener("mouseup", clearNotePress, true);
  document.addEventListener("dragend", clearNotePress, true);
  window.addEventListener("blur", clearNotePress);

  on("setClose", function () { openSettings(false); });
  on("trashClose", function () {
    openTrash(false);
    // 从设置里点进来的（设置已经被收起），关掉回收站就退回设置，而不是把两个都关了
    if (_trashFromSettings) { _trashFromSettings = false; openSettings(true); }
  });
  on("trashEmpty", function () {
    askConfirm({
      title: "清空回收站？",
      text: "回收站里的全部待办和它们的附件都会被删掉。",
      tip: "此操作不可恢复。",
      ok: "清空回收站", danger: true
    }).then(function (yes) { if (yes) send("empttrash"); });
  });
  // 窗口置顶设置已移到标题栏图钉按钮（C# 侧处理），设置面板不再有开关
  on("swAuto", function () {
    settings.autoStart = !settings.autoStart;
    document.getElementById("swAuto").classList.toggle("on", settings.autoStart);
    send("autostart|" + (settings.autoStart ? 1 : 0));
  });
  on("swClose", function () {
    settings.closeToTray = !settings.closeToTray;
    document.getElementById("swClose").classList.toggle("on", settings.closeToTray);
    send("closetotray|" + (settings.closeToTray ? 1 : 0));
  });
  on("btnDataRoot", function () { send("pickdataroot"); });
  on("rowTrash", function () {
    openSettings(false);          // 先收起设置（openSettings 会清掉这个标记，所以放在前面）
    _trashFromSettings = true;
    openTrash(true);
  });
  on("rowOrphan", function () { send("orphanscan"); });
  on("swRight", function () {
    settings.rightDone = !settings.rightDone;
    document.getElementById("swRight").classList.toggle("on", settings.rightDone);
    send("rightdone|" + (settings.rightDone ? 1 : 0));
  });
  /* ---------- 截图识别（OCR）设置 ---------- */
  function syncOcrBoxes() {
    var sel = document.getElementById("ocrEngine");
    var eng = sel ? sel.value : "space";
    var sb = document.getElementById("ocrSpaceBox");
    var bb = document.getElementById("ocrBaiduBox");
    if (sb) sb.style.display = (eng === "space") ? "" : "none";
    if (bb) bb.style.display = (eng === "baidu") ? "" : "none";
  }
  function pushOcrSettings() {
    var sel = document.getElementById("ocrEngine");
    var k = document.getElementById("ocrKey");
    var s = document.getElementById("ocrSecret");
    var sk = document.getElementById("ocrSpaceKey");
    settings.ocrEngine = sel ? sel.value : "space";
    settings.ocrKey = k ? k.value.trim() : "";
    settings.ocrSecret = s ? s.value.trim() : "";
    settings.ocrSpaceKey = sk ? sk.value.trim() : "";
    send("setocr|" + settings.ocrEngine +
      "|" + encodeURIComponent(settings.ocrKey) +
      "|" + encodeURIComponent(settings.ocrSecret) +
      "|" + encodeURIComponent(settings.ocrSpaceKey));
  }
  var ocrEngineSel = document.getElementById("ocrEngine");
  if (ocrEngineSel) ocrEngineSel.addEventListener("change", function () { syncOcrBoxes(); pushOcrSettings(); });
  on("btnOcrSave", function () { pushOcrSettings(); showHint("已保存"); });
  on("btnOcrTest", function () { pushOcrSettings(); send("ocrtest"); });

  /* ---------- C# 入口 ---------- */
  window.api = {
    setNotes: function (arr) {
      // 拖动中重建列表 = 被拖的节点从 DOM 里消失，Sortable 的落点立刻算废
      // （拖到最顶却落在第 2、3 位就是这个）。C# 侧 dragbegin 已置 busy 挡住绝大多数，
      // 这里是兜底：只挡「同一批笔记、只是顺序/内容变了」的推送；
      // 增删类（id 集合变了）照常放行 —— 宁可打断这次拖动，也不能把笔记弄丢。
      if (_sortDragging && arr && arr.length === notes.length) {
        var _sa = {}, _sb = {}, _sameSet = true;
        for (var _ia = 0; _ia < arr.length; _ia++) _sa[arr[_ia].id] = 1;
        for (var _ib = 0; _ib < notes.length; _ib++) _sb[notes[_ib].id] = 1;
        for (var _ka in _sa) { if (!_sb[_ka]) { _sameSet = false; break; } }
        if (_sameSet) return;
      }
      var keep = wrapEl ? wrapEl.scrollTop : 0;
      notes = arr || [];
      notes.sort(function (a, b) {
        if (a.status !== b.status) return a.status - b.status;
        var sa = (a.sort || a.created || 0), sb = (b.sort || b.created || 0);
        if (sa !== sb) return sb - sa;
        return (b.created || 0) - (a.created || 0);
      });

      var fresh = [];
      for (var i = 0; i < notes.length; i++) {
        if (!_prevNoteIds[notes[i].id]) fresh.push(notes[i]);
      }

      try { render(true); } catch (eR) { logJsError("setNotes/render", eR); }
      if (wrapEl) wrapEl.scrollTop = keep;
      try { warmHaystacks(notes); } catch (e0) { diag("L4316", e0); }

      // 按 Enter 新建：新卡片从「输入框那一格」滑下来落到自己的位置
      // （置顶区在上面时，就能看到它一路滑过置顶区，而不是凭空出现）
      if (_addPending) {
        var origin = _addPending === true ? null : _addPending;
        _addPending = false;
        try { if (wrapEl) wrapEl.scrollTop = 0; } catch (e0) { diag("L4323", e0); }   // 先保证落点可见
        if (fresh.length && origin) {
          try {
            var nl = listEl.querySelector('.note[data-id="' + fresh[0].id + '"]');
            if (nl) {
              var r = nl.getBoundingClientRect();
              var dy = origin.top - r.top;
              var dx = origin.left - r.left;
              var sc = Math.max(0.6, Math.min(1, origin.w / (r.width || 1)));
              try {
                nl.animate(
                  [
                    { transform: "translate(" + Math.round(dx) + "px," + Math.round(dy) + "px) scale(" + sc.toFixed(2) + ")", opacity: 0.55 },
                    { transform: "none", opacity: 1 }
                  ],
                  { duration: 620, easing: "cubic-bezier(.16,1,.3,1)", fill: "none" }
                );
                scheduleAttResync(760);   // 新卡这条 620ms 动画跑完再重报一次矩形
              } catch (e1) { diag("L4341", e1); }
            }
          } catch (e2) { diag("L4343", e2); }
        }
      }

      // 拖文件新建：回到顶部 + 新卡片闪一下，让用户知道多了一条
      if (_dropNewPending) {
        _dropNewPending = false;
        animateScrollTo(0, null);
        if (fresh.length) flashNote(fresh[0].id);
        progHide(500);              // 新卡片已经落位，进度条收掉
      } else if (_dropFlashId) {
        var fid = _dropFlashId;
        _dropFlashId = null;
        flashNote(fid);
      }

      _prevNoteIds = {};
      for (var j = 0; j < notes.length; j++) _prevNoteIds[notes[j].id] = 1;
      updateDoneButton();
    },
    // 无主附件扫描结果：先让人看见数量与体积，确认后才永久删除
    orphanInfo: function (n, bytes) {
      var t = bytes >= 1048576 ? (bytes / 1048576).toFixed(1) + " MB"
            : bytes >= 1024 ? Math.round(bytes / 1024) + " KB" : bytes + " B";
      askConfirm({
        title: "删除无主附件？",
        text: "有 " + n + " 个无主文件（" + t + "），不属于任何待办。",
        tip: "此操作不可恢复。",
        ok: "永久删除", danger: true
      }).then(function (yes) { if (yes) send("orphanpurge"); });
    },
    setTrash: function (arr, atts, meta) {
      var mt = document.getElementById("trashMeta");
      if (mt) mt.textContent = meta || "";
      trash = arr || [];
      trashAtts = atts || [];
      var attHtml = "";
      if (trashAtts.length) {
        attHtml = '<div class="trashsec">附件 · ' + trashAtts.length + ' 个</div>' + trashAtts.map(function (a) {
          var from = a.noteText ? "来自「" + esc(a.noteText) + "」" : "来自一条空待办";
          return '<div class="trashitem att" data-note="' + esc(a.noteId) + '" data-att="' + esc(a.id) + '">' +
            '<div class="t">📎 ' + esc(a.name || "附件") + '</div>' +
            '<div class="tatt">' + from + (a.size ? " · " + fmtMB(Number(a.size) || 0) : "") + '</div>' +
            '<div class="a"><span data-act="restoreatt">恢复</span>' +
            '<span class="del" data-act="purgeatt">彻底删除</span>' +
            '<span style="margin-left:auto;color:var(--faint)">' +
            (a.removed ? fmtDay(a.removed) + " " + fmtTime(a.removed) : "") + '</span></div></div>';
        }).join("");
      }
      if (!trash.length && !trashAtts.length) {
        trashList.innerHTML = '<div style="color:var(--faint);font-size:12px;text-align:center;padding:26px 0">回收站是空的<br><span style="opacity:.7;font-size:11.5px">删掉的待办和附件会先放这里，随时能恢复</span></div>';
        return;
      }
      var noteHtml = "";
      if (trash.length) {
        noteHtml = '<div class="trashsec">待办 · ' + trash.length + ' 条</div>' + trash.map(function (n) {
        // v2835：回收站里以前把整篇正文塞进一行（158 万字 = 2.5 万行），一进去就冻住。
        // 这里只取一段预览，字数单独标出来。
        var raw = String(bodyOf(n)).trim();
        var len = String(n.text || "").length;
        var size = len > TRASH_PREVIEW ? '<span class="ln">' + fmtChars(len) + ' 字</span>' : "";
        // 只有附件、没有正文的卡片（拖进来的文件/图片）以前在回收站里就一行「（无正文）」，
        // 看着像「内容为空」。这里把附件数、总体积、前两个文件名摆出来。
        var atts = n.atts || [];
        var imgN = 0, fileN = 0, bytes = 0;
        atts.forEach(function (a) {
          if (!a) return;
          if (a.kind === "image" || a.kind === "video") imgN++; else fileN++;
          bytes += (Number(a.size) || 0);
        });
        var attLine = "";
        if (atts.length) {
          var names = atts.slice(0, 2).map(function (a) { return a && a.orig; })
                          .filter(Boolean).join("、");
          var parts = [];
          if (imgN) parts.push(imgN + " 张图");
          if (fileN) parts.push(fileN + " 个文件");
          if (bytes) parts.push(fmtMB(bytes));
          if (names) parts.push(names + (atts.length > 2 ? " 等" : ""));
          attLine = '<div class="tatt">📎 ' + esc(parts.join(" · ")) + '</div>';
        }
        var main = raw ? esc(trashPreview(noteFullText(n)))
          : '<span class="tfaint">' + (atts.length ? "（只有附件）" : "（空笔记）") + '</span>';
        return '<div class="trashitem" data-id="' + esc(n.id) + '">' +
          '<div class="t">' + main + '</div>' + attLine +
          '<div class="a"><span data-act="restore">恢复</span>' +
          '<span class="del" data-act="purge">彻底删除</span>' +
          '<span style="margin-left:auto;color:var(--faint)">' + size +
          (fmtDay(n.updated)?fmtDay(n.updated)+" ":"") + fmtTime(n.updated) + '</span></div></div>';
        }).join("");
      }
      trashList.innerHTML = noteHtml + attHtml;
      trashList.querySelectorAll("[data-act]").forEach(function (el) {
        el.onclick = function () {
          var item = el.closest(".trashitem");
          var act = el.getAttribute("data-act");
          if (act === "restore" || act === "purge") {
            var id = item.getAttribute("data-id");
            if (act === "restore") send("restore|" + id);
            else {
              askConfirm({
                title: "彻底删除这条？",
                text: "这条会从回收站里直接删掉，它的附件也一起清掉。",
                tip: "此操作不可恢复。",
                ok: "彻底删除", danger: true
              }).then(function (yes) { if (yes) send("purge|" + id); });
            }
            return;
          }
          // 附件：宿主还在就挂回去；彻底删除才真的动磁盘
          var noteId = item.getAttribute("data-note");
          var attId = item.getAttribute("data-att");
          if (act === "restoreatt") send("restoreatt|" + noteId + "|" + attId);
          else {
            askConfirm({
              title: "彻底删除这个附件？",
              text: "文件会从库里删掉（进系统回收站），待办正文不受影响。",
              tip: "此操作不可恢复。",
              ok: "彻底删除", danger: true
            }).then(function (yes) { if (yes) send("purgeatt|" + noteId + "|" + attId); });
          }
        };
      });
    },
    setState: function (st) {
      settings = Object.assign(settings, st || {});
      var a = document.getElementById("swTop"); if (a) a.classList.toggle("on", !!settings.topmost);
      var b = document.getElementById("swAuto"); if (b) b.classList.toggle("on", !!settings.autoStart);
    var c2 = document.getElementById("swRight"); if (c2) c2.classList.toggle("on", !!settings.rightDone);
      var c3 = document.getElementById("swClose"); if (c3) c3.classList.toggle("on", !!settings.closeToTray);
      var c4 = document.getElementById("ocrEngine");
      if (c4 && document.activeElement !== c4) { c4.value = settings.ocrEngine || "space"; syncOcrBoxes(); }
      var ok = document.getElementById("ocrKey");
      if (ok && document.activeElement !== ok) ok.value = settings.ocrKey || "";
      var os = document.getElementById("ocrSecret");
      if (os && document.activeElement !== os) os.value = settings.ocrSecret || "";
      var osp = document.getElementById("ocrSpaceKey");
      if (osp && document.activeElement !== osp) osp.value = settings.ocrSpaceKey || "";
      var dr = document.getElementById("dataRootPath"); if (dr && settings.dataRoot) dr.textContent = settings.dataRoot;
      var dz = document.getElementById("dataSize"); if (dz && settings.dataSize) dz.textContent = "已占用 " + settings.dataSize;
      // 优先级名称：另一台机器改名后 C# 会推下来，这里只在不一致时才重画（否则会打断正在输入的设置框）
      if (st && st.labels) {
        var nl = takeLabels(st.labels);
        if (nl.join("\u0001") !== labels.join("\u0001")) {
          labels = nl;
          // v2829：正在这个格子里打字时绝不能重画（重建 DOM 会把输入法候选打断，
          // 表现就是「还没上屏，字就没了」）。等失焦之后下一次回推再刷。
          var typing = document.activeElement && document.activeElement.classList &&
                       document.activeElement.classList.contains("lgin");
          if (settingsPanel && settingsPanel.classList.contains("on") && !typing) renderLabelGrid();
          render();
        }
      }
      // chip 的先后顺序同理：另一台机器拖过以后立刻跟过去
      if (st && st.order) {
        var no = takeOrder(st.order);
        if (no.join(",") !== labelOrder.join(",")) { labelOrder = no; renderStrip(); }
      }
      applyPalette(settings.palette || 9);
    },
    setPalette: function (i) { settings.palette = i; applyPalette(i); },
    toggleBatch: function () { enterBatch(!batchMode); },
    /* 附件悬停 / 按下反馈：附件被 C# 的透明热区盖着，页面收不到鼠标事件，
       由热区转发（AttDragHost 的 MouseEnter/MouseLeave/MouseDown/Up）。 */
    attHover: function (id, on) {
      var el = document.querySelector('.att[data-att="' + id + '"]');
      if (!el) return;
      el.classList.toggle("hot", !!on);
      /* 附件上面盖的是原生置顶小窗：指针移上去后页面收不到 hover，
         .note:hover 失效 → 底部「建 xxx / 编辑 / 删除」会闪一下没了。
         这里给卡片补一个 .hovering，让这些信息在整张卡片范围内一直可见。 */
      var card = el.closest ? el.closest(".note") : null;
      if (card) { if (on) cardHoverOn(card); else cardHoverOff(card); }
    },
    attPress: function (id, on) {
      var el = document.querySelector('.att[data-att="' + id + '"]');
      if (el) el.classList.toggle("press", !!on);
    },
    /* 按在删除角标上：角标本身要有反馈（变红 + 缩一下），不然像没点到 */
    attBadge: function (id, on) {
      var el = document.querySelector('.att[data-att="' + id + '"]');
      if (el) el.classList.toggle("badgepress", !!on);
    },
    attDragBegin: function (id, x, y) { return attDragBegin(id, x, y); },
    attDragMove: function (id, x, y) { return attDragMove(id, x, y); },
    attDragEnd: function (id, x, y) { return attDragEnd(id, x, y); },
    nativeDropTarget: function (x, y) {
      try {
        var el = document.elementFromPoint(x, y);
        var card = el && el.closest ? el.closest(".note") : null;
        return card ? (card.getAttribute("data-id") || "") : "";
      } catch (e) { return ""; }
    },
    openTrash: function () { openTrash(true); },
    openSettings: function () { openSettings(true); },
    setMaximized: function () {},
    reportAttRects: function () { reportAllAtts(true); },
    /* 只更新一张卡的展示文本（后台链接解析用）。
       刻意不走 render()：整页重渲染会重建 DOM 并跑 FLIP，所有卡片一起动，
       用户看到的就是「待办条不断切换排序」。这里只改这一个节点。 */
    setNoteDisplay: function (id, display) {
      try {
        var n = find(id);
        if (!n) return false;
        if (editingId === id) return false;          // 正在编辑这条，别打断
        n.display = display || "";
        var card = listEl.querySelector('.note[data-id="' + id + '"]');
        if (!card) return false;
        var textEl = card.querySelector("[data-act='text']");
        if (!textEl) return false;
        var full = n.display || n.text || "";
        var shown = full.length > TEXT_LIMIT ? clipText(full, TEXT_LIMIT) : full;
        textEl.innerHTML = query ? hlText(shown, query) : mdHtml(shown);
        textEl.style.display = shown ? "" : "none";
        try { syncExpand(card); } catch (e1) { diag("L4557", e1); }
        try { reportAllAtts(true); } catch (e2) { diag("L4558", e2); }
        return true;
      } catch (e) { return false; }
    },
    /* 后台链接解析完成：只替换这张卡的链接块，不整页重排。 */
    setNoteLink: function (id, link) {
      try {
        var n = find(id);
        if (!n) return false;
        if (editingId === id) return false;
        n.links = link ? [link] : null;
        n.link = link || null;
        var card = listEl.querySelector('.note[data-id="' + id + '"]');
        if (!card) return false;
        var host = card.querySelector(".body");
        if (!host) return false;
        var olds = host.querySelectorAll(".linkcard");
        for (var oi = 0; oi < olds.length; oi++) if (olds[oi].parentNode) olds[oi].parentNode.removeChild(olds[oi]);
        var html = linkCardsHtml(n, query);
        if (html) {
          var textEl = host.querySelector("[data-act='text']");
          if (textEl) textEl.insertAdjacentHTML("afterend", html);
          else host.insertAdjacentHTML("afterbegin", html);
        }
        try { syncExpand(card); } catch (e1) { diag("L4581", e1); }
        try { reportAllAtts(true); } catch (e2) { diag("L4582", e2); }
        return true;
      } catch (e) { return false; }
    },
    /* 整份链接列表（多卡）：编辑页 setlinks 之后 / 后台补标题回推，都只重画这张卡的链接块。 */
    setNoteLinks: function (id, links) {
      try {
        var n = find(id);
        if (!n) return false;
        if (editingId === id) return false;
        n.links = (links && links.length) ? links : null;
        n.link = n.links ? n.links[0] : null;
        var card = listEl.querySelector('.note[data-id="' + id + '"]');
        if (!card) return false;
        var host = card.querySelector(".body");
        if (!host) return false;
        var olds = host.querySelectorAll(".linkcard");
        for (var oi = 0; oi < olds.length; oi++) if (olds[oi].parentNode) olds[oi].parentNode.removeChild(olds[oi]);
        var html = linkCardsHtml(n, query);
        if (html) {
          var textEl = host.querySelector("[data-act='text']");
          if (textEl) textEl.insertAdjacentHTML("afterend", html);
          else host.insertAdjacentHTML("afterbegin", html);
        }
        try { syncExpand(card); } catch (e1) { diag("L4581", e1); }
        try { reportAllAtts(true); } catch (e2) { diag("L4582", e2); }
        return true;
      } catch (e) { return false; }
    },
    /* 缩略图在后台生成完成后只替换这一个附件，不整页重渲染。 */
    /* 拖入分阶段进度：C# 解压 / 建待办时逐条回报，页面据此显示真实阶段 */
    progStage: function (stage, cur, total, text) {
      try {
        if (stage === 1) {
          progShow("① 正在接收文件", text || "系统正在把文件交给随记，大聊天记录可能要 1～2 分钟", null);
        } else if (stage === 2) {
          progShow("② 正在传输", text || "", (total ? (cur / total * 100) : null));
        } else if (stage === 3) {
          progShow("③ 正在解压并建立待办",
            text || ("第 " + cur + " / " + total + " 条"),
            (total ? (cur / total * 100) : null));
        } else if (stage === 0) {
          progHide(200);
        }
      } catch (e) { diag("L4601", e); }
    },
    setAttThumb: function (id, url) {
      try {
        var el = document.querySelector('.att[data-att="' + id + '"]');
        if (!el || !url) return false;
        var box = el.querySelector(".thumbbox");
        if (!box) return false;
        box.innerHTML = '<img class="thumb" draggable="false" src="' + url + '" alt="" ' +
          'onerror="try{window.__needThumb&&window.__needThumb(this)}catch(e){}">';
        // 缩略图是后台异步生成的：视频的播放标要在缩略图真的出来之后补上
        if (el.getAttribute("data-kind") === "video") {
          var pb = document.createElement("span");
          pb.className = "play";
          pb.innerHTML = SVG_PLAY;
          el.appendChild(pb);
        }
        el.classList.add("has-thumb");
        reportAllAtts(true);
        return true;
      } catch (e) { return false; }
    },
    /* 文件类附件补系统图标：只换这一格的图，不动列表其它节点 */
    setAttIcon: function (id, url) {
      try {
        var el = document.querySelector('.att[data-att="' + id + '"]');
        if (!el || !url) return false;
        var box = el.querySelector(".thumbbox");
        if (!box) return false;
        // 已经是扩展名角标的（apk/exe/zip…）不要被系统白纸图标覆盖
        if (box.querySelector(".extbadge")) return false;
        box.innerHTML = '<img class="sysico" draggable="false" src="' + url + '" alt="" ' +
          'onerror="try{window.__needIcon&&window.__needIcon(this)}catch(e){}">';
        el.removeAttribute("data-needicon");
        el.classList.add("has-thumb");
        delete _iconAsked[id];
        reportAllAtts(true);
        return true;
      } catch (e) { return false; }
    },
    /* C# 那边实体还没到 / 取图标失败：清标记，等下次窗口聚焦再问 */
    iconFail: function (id) {
      try { delete _iconAsked[id]; } catch (e) { diag("L4641", e); }
    },
    /* 分片上传的终态（C# 回调） */
    upDone: function (token, attId) {
      var st = _uploads[token];
      upFinish(token, true, "");
      // 草稿的进度格（.uping）由 setDraft 换成正式占位，这里先撤掉；
      // 卡片附件的进度格保持原样，等 PushAll 整表重建时一起换。
      if (st && st.tile && st.tile.parentNode &&
          (attId || st.tile.classList.contains("uping"))) {
        try { st.tile.parentNode.removeChild(st.tile); } catch (e) { diag("L0", e); }
      }
    },
    upFail: function (token, why) { upFinish(token, false, why); },
    /* 草稿（输入框里还没提交的文字 + 占位附件）由 C# 推下来。
       启动时的恢复也走这里：文字只在输入框空着时填，且不立刻筛选。 */
    setDraft: function (d) {
      try {
        d = d || {};
        var next = { text: String(d.text == null ? "" : d.text), atts: [] };
        if (d.atts && d.atts.length) {
          for (var i = 0; i < d.atts.length; i++) {
            var a = d.atts[i];
            if (a && a.id) next.atts.push(a);
          }
        }
        var textChanged = next.text !== draft.text;
        draft = next;
        if (textChanged && next.text && inputEl && !inputEl.value) {
          inputEl.value = next.text;
          _draftTextSent = next.text;
          inputEl.style.height = "auto";
          inputEl.style.height = Math.min(220, Math.max(46, inputEl.scrollHeight)) + "px";
          if (typeof syncComposerClear === "function") syncComposerClear();
        }
        renderDraftAtts(false);
        // 草稿格子缺缩略图时补问一次：C# 那边可能在本轮渲染之前就生成完、
        // setAttThumb 找不到 DOM 就打空了，这里补一条（每格每次运行只问一次）
        setTimeout(function () {
          try {
            var ids = [];
            for (var i = 0; i < draft.atts.length; i++) {
              var a = draft.atts[i];
              if (!a.thumb && (a.kind === "image" || a.kind === "video")) ids.push(a.id);
            }
            if (ids.length) askThumb(ids);
          } catch (e2) { diag("L0", e2); }
        }, 600);
        return true;
      } catch (e) { diag("L0", e); return false; }
    },
    /* 提交完成：新卡片的入场动画由 _addPending 负责，这里只补一次高亮 */
    draftCommitted: function (noteId) {
      try {
        if (noteId) setTimeout(function () { try { flashNote(noteId); } catch (e) { } }, 320);
      } catch (e) { diag("L0", e); }
    },
    /* 滚轮落在 C# 的透明热区上时由 C# 转发过来。
       C# 已经先收起发送滚轮的那个热区，后面的滚轮直接由页面原生处理。

       以前这里用 scrollBy({behavior:"smooth"})：连续几格滚轮会各自起一条平滑动画，
       后一条打断前一条、从当前中间位置重新起步 —— 手感上是「黏、跟不上手」。
       改成「累计一个目标值 + 每帧指数逼近」：连续滚轮的位移自然叠加，
       松手后自己收尾，和系统滚轮一样跟手。 */
    hotWheel: function (delta) {
      try {
        if (!wrapEl) return;
        var d = -(parseFloat(delta) || 0) * 0.9;
        if (!d) return;
        // 按钮的回顶/到已完成动画可能还在跑：先取消，否则两条 rAF 同时写 scrollTop。
        cancelTopScroll();
        beginScrollBurst();
        _lastScrollAt = Date.now();
        _wheelAt = Date.now();
        var max = Math.max(0, wrapEl.scrollHeight - wrapEl.clientHeight);
        if (!_wheelAnim) { _wheelTarget = wrapEl.scrollTop; _wheelAnim = true; }
        _wheelTarget = Math.max(0, Math.min(max, _wheelTarget + d));
        if (!_wheelRaf) _wheelRaf = requestAnimationFrame(wheelStep);
        scheduleAttRestore();
      } catch (e) { diag("L4666", e); }
    },
    hint: function (t) { showHint(t); }
  };

  /* ---------- 附件拖动（重排 / 跨笔记移动） ----------
     WebView2 里附件被 C# 的透明窗口盖着（为了能把文件拖到微信），鼠标事件到不了页面。
     所以拖动过程由 C# 转发坐标（CSS 像素、相对 WebView 客户区），这里只画幽灵和判落点。 */
  var _attDrag = null;

  function attBoxOf(noteEl, create) {
    if (!noteEl) return null;
    var b = noteEl.querySelector(".atts");
    if (!b && create) {
      // 目标笔记原本没有附件：临时造一个容器，位置和 render() 生成的完全一致
      // （.body 里、.text 之后、.foot 之前）。取消拖动时 render() 会重建。
      b = document.createElement("div");
      b.className = "atts";
      var body = noteEl.querySelector(".body");
      var foot = noteEl.querySelector(".foot");
      if (body) {
        if (foot && foot.parentNode === body) body.insertBefore(b, foot);
        else body.appendChild(b);
      } else noteEl.appendChild(b);
    }
    return b;
  }

  /* 元素的「布局位置」：从 rect 里扣掉正在跑的 FLIP 位移。
     直接读 rect 会读到动画中间态 —— 下一个 mousemove 拿它当基准，
     就会把旁边本来不该动的卡片也带出去（用户看到「第二个、第三个一起让位」）。 */
  function layoutRect(el) {
    var r = el.getBoundingClientRect();
    var out = { left: r.left, top: r.top, right: r.right, bottom: r.bottom,
                width: r.width, height: r.height };
    // getComputedStyle 是最贵的一步（会触发样式解析）。只有真的在跑 FLIP 的元素
    // 才需要扣掉动画位移；其它元素直接读布局矩形就够了。
    // 外部拖入时这个函数每帧要对一排附件各跑一次，省下来就是拖动跟手度。
    if (!el.__flip) return out;
    try {
      var tf = getComputedStyle(el).transform;
      if (tf && tf !== "none") {
        var m = /matrix\(([^)]+)\)/.exec(tf);
        if (m) {
          var v = m[1].split(",").map(parseFloat);
          if (v.length >= 6) {
            out.left -= v[4]; out.right -= v[4];
            out.top -= v[5]; out.bottom -= v[5];
          }
        }
      }
    } catch (e) { diag("L4717", e); }
    return out;
  }

  /* ---------- 「这条待办有没有附件区」的高度动画 ----------
     0 个附件 ↔ 1 个附件时卡片会突然长高/塌下去（拖附件跨笔记、外部拖入、
     删掉最后一张都会遇到）。用 .atts 容器的高度过渡来表达：容器一帧一帧地
     长/缩，下面的卡片跟着布局平滑移动，和别的动画是同一条曲线。
     注意：这段动画期间不能再对下面的卡片做 FLIP（布局本身在动，会双倍位移）。 */
  // 附件换位/附件区高度变化：和待办条让位（560ms）同一节奏。
  // 之前 320ms，跨待办拖动时「其他文件滑开」一闪就过去了，看着很急。
  var ATT_BOX_MS = 520;
  var ATT_BOX_EASE = "cubic-bezier(.16,1,.3,1)";
  var ATT_BOX_TOP = 10;                 // 与 .atts{margin-top:10px} 一致

  function resetAttBox(box) {
    if (!box) return;
    if (box.__attAnim) { clearTimeout(box.__attAnim); box.__attAnim = 0; }
    box.style.transition = "";
    box.style.height = "";
    box.style.overflow = "";
    box.style.marginTop = "";
    box.style.display = "";
  }

  /* 空 → 有：从 0 高度涨到真实高度 */
  function attBoxGrow(box) {
    if (!box) return;
    var h = box.offsetHeight;
    if (!h) return;
    box.style.overflow = "hidden";
    box.style.height = "0px";
    box.style.marginTop = "0px";
    void box.offsetHeight;              // 让起始值先落地，否则不会有过渡
    box.style.transition = "height " + ATT_BOX_MS + "ms " + ATT_BOX_EASE +
                           ",margin-top " + ATT_BOX_MS + "ms " + ATT_BOX_EASE;
    box.style.height = h + "px";
    box.style.marginTop = ATT_BOX_TOP + "px";
    box.__attAnim = setTimeout(function () {
      box.__attAnim = 0;
      box.style.transition = "";
      box.style.height = "";
      box.style.overflow = "";
      box.style.marginTop = "";
    }, ATT_BOX_MS + 40);
  }

  /* 有 → 空：从旧高度缩到 0（内容跟着被裁掉，像手风琴收起来） */
  function attBoxShrink(box, fromH, removeAfter) {
    if (!box || !fromH) return;
    box.style.display = "flex";         // 抵消 .atts:empty{display:none}
    box.style.overflow = "hidden";
    box.style.height = fromH + "px";
    box.style.marginTop = ATT_BOX_TOP + "px";
    void box.offsetHeight;
    box.style.transition = "height " + ATT_BOX_MS + "ms " + ATT_BOX_EASE +
                           ",margin-top " + ATT_BOX_MS + "ms " + ATT_BOX_EASE;
    box.style.height = "0px";
    box.style.marginTop = "0px";
    box.__attAnim = setTimeout(function () {
      box.__attAnim = 0;
      box.style.transition = "";
      box.style.height = "";
      box.style.overflow = "";
      box.style.marginTop = "";
      box.style.display = "";
      // 动画这 40ms 里可能已经有新附件插进来（上传完成/拖回）：还有格子就绝不能删容器，
      // 否则整片附件区会凭空消失，看起来像「前面的附件都没了」。
      if (removeAfter && box.parentNode && !box.querySelector(".att")) box.parentNode.removeChild(box);
    }, ATT_BOX_MS + 40);
  }

  /* 插入点：返回目标笔记 + 目标容器 + 插到哪个兄弟节点前面（null = 末尾）。
     落点判定分两步：先算指针落在「附件排的第几行」，再在这一行里按 x 定格子。 */

  /* 落点判定用的「自然布局」缓存。
     附件是 flex-wrap 的一排：把占位槽插进去会让这一行换行、其余附件整体重排。
     如果每帧都读实时 rect，就会变成：
       插进去 → 位置变了 → 判成不该插这儿 → 撤掉 → 位置又变回来 → 又判成该插这儿 …
     用户看到的就是「满行最右侧稍微一动就不断让位 / 恢复」。
     所以一律沿用「插入之前」量到的那组 rect，并且存成相对附件容器左上角的坐标：
     列表滚动、上面的卡片变高，都只需要加当前容器坐标，不用重新量
     （重新量到的是「插了占位之后」的布局，正是噪声来源）。 */
  var _hitLayout = { note: null, sig: "", rows: null };

  function hitResetLayout() { _hitLayout = { note: null, sig: "", rows: null }; }

  function hitLayout(noteEl, box, excludeEl) {
    var kids = Array.prototype.slice.call(box.querySelectorAll(".att")).filter(function (k) {
      return k !== excludeEl && !k.classList.contains("att-slot");
    });
    // 只有「这一排附件本身」变了（增删）或容器宽度变了才重算。
    // 占位槽插进来导致的高度变化不算 —— 那正是要把判定锁住的噪声。
    var sig = Math.round(box.getBoundingClientRect().width) + "|" +
      kids.map(function (k) { return k.getAttribute("data-att") || ""; }).join(",");
    if (_hitLayout.note === noteEl && _hitLayout.sig === sig && _hitLayout.rows) {
      return { kids: kids, rows: _hitLayout.rows };
    }
    var br = box.getBoundingClientRect();
    var rows = kids.map(function (k) {
      var r = layoutRect(k);
      return {
        l: Math.round(r.left - br.left), t: Math.round(r.top - br.top),
        r: Math.round(r.right - br.left), b: Math.round(r.bottom - br.top)
      };
    });
    _hitLayout = { note: noteEl, sig: sig, rows: rows };
    return { kids: kids, rows: rows };
  }

  /* 死区：想改判，指针必须从上一次真正生效的位置挪开 8px。
     满行最右边那一格的中线，正好压在「插到最后一格前」和「追加到下一行」的分界上，
     手抖 1~2px 就会来回翻；只按边界距离留余量不够（x、y 两个方向都会触发）。 */
  var PICK_DEAD = 8;
  var _pick = { key: "", x: 0, y: 0 };
  function hitResetPick() { _pick = { key: "", x: 0, y: 0 }; }
  function hitGate(key, cur, prop, x, y) {
    if (prop === cur) return cur;
    if (_pick.key === key &&
        Math.abs(x - _pick.x) < PICK_DEAD && Math.abs(y - _pick.y) < PICK_DEAD) return cur;
    _pick.key = key; _pick.x = x; _pick.y = y;
    return prop;
  }

  /* 把一排附件按视觉行分组（DOM 顺序即阅读顺序，相邻且 top 相近的算一行） */
  function hitRowsByLine(rows) {
    var out = [];
    for (var i = 0; i < rows.length; i++) {
      var g = out[out.length - 1];
      if (g && Math.abs(rows[g[0]].t - rows[i].t) <= 4) g.push(i);
      else out.push([i]);
    }
    return out;
  }

  /* 指针所在的那一行（不在任何一行里 → null） */
  function hitLineAt(rows, box, y) {
    var lines = hitRowsByLine(rows), br = box.getBoundingClientRect();
    for (var i = 0; i < lines.length; i++) {
      var g = lines[i];
      var top = rows[g[0]].t + br.top;
      var bot = rows[g[g.length - 1]].b + br.top;
      if (y >= top - 4 && y <= bot + 4) return g;
    }
    return null;
  }

  /* 该插到 kids 的第几个：落在附件那一排里 → 占位放在指针所在的那一格；否则追加到末尾。
     分界放在两格之间的空隙中间，不是格子的中线 ——
     指针还压在这一格上（哪怕已经过了中线）时，占位就留在这一格，
     不会「一过中线，下一格就开始让位」。
     sameNote（同一张卡内重排）时 kids 里没有自己，要把「自己原来那一格」补回格子序列，
     否则一抓起来就会被算成下一格。 */
  function hitPickIndex(box, kids, rows, x, y, sameNote, cur, key, homeRect, homeIdx) {
    var br = box.getBoundingClientRect();
    var line = hitLineAt(rows, box, y);
    if (!line) {
      if (sameNote) return cur < 0 ? kids.length : cur;
      return hitGate(key, cur, kids.length, x, y);
    }
    var gap = line.length > 1 ? (rows[line[1]].l - rows[line[0]].r) : 11;
    var firstRowT = rows[line[0]].t;

    // 自己原来那一格：同一张卡里、且就在这一行 → 补回格子序列
    var merged = !!(sameNote && homeRect && homeIdx >= 0 &&
      Math.abs(homeRect.t - firstRowT) <= 4 && homeIdx <= line[line.length - 1] + 1);
    // 自己原来那一格在更上面一行 → 这一行的格子整体往后挪一位
    var base = line[0] + (sameNote && homeRect && !merged && homeRect.t < firstRowT - 4 ? 1 : 0);

    var before = 0, placed = false;
    for (var i = 0; i < line.length; i++) {
      if (merged && !placed && homeIdx === line[i]) {
        if (x < homeRect.r + br.left + gap / 2) break;
        before++;
        placed = true;
      }
      if (x < rows[line[i]].r + br.left + gap / 2) break;
      before++;
    }
    if (merged && !placed && homeIdx === line[line.length - 1] + 1) {
      if (x >= homeRect.r + br.left + gap / 2) before++;
    }

    var prop = base + before;
    // 这一行已经满了：再插一格就会换行。指针还在这一行上（格子后面那点空隙）时，
    // 不要把占位甩到下一行第一个去。
    if (!sameNote && prop === line[line.length - 1] + 1 &&
        x <= br.left + (box.clientWidth || 0) && hitLineFull(box, rows, line)) {
      prop = line[line.length - 1];
    }
    var out = hitGate(key, cur, prop, x, y);
    if (out < 0) out = kids.length;
    if (out > kids.length) out = kids.length;
    return out;
  }

  /* 这一行再塞一格会不会换行（按容器宽度算，和 flex-wrap 一致） */
  function hitLineFull(box, rows, line) {
    var z = rows[line[line.length - 1]];
    var w = z.r - z.l;
    var gap = line.length > 1 ? (rows[line[1]].l - rows[line[0]].r) : 11;
    var cw = box.clientWidth;
    if (!cw) return false;
    return z.r + gap + w > cw + 1;
  }

  /* 元素当前插在 kids 里的第几个（不在这个容器里 → -1） */
  function hitIndexIn(box, el, kids) {
    if (!el || el.parentNode !== box) return -1;
    var n = 0;
    for (var c = box.firstElementChild; c && c !== el; c = c.nextElementSibling) {
      if (kids.indexOf(c) >= 0) n++;
    }
    return n;
  }

  function attInsertPointAt(x, y) {
    var el = document.elementFromPoint(x, y);
    var noteEl = el && el.closest ? el.closest(".note") : null;

    // 指针落在卡片之间的空隙时优先留在当前这条笔记，避免被 ±26px 兜底判到邻卡
    if (!noteEl && _attDrag && _attDrag.el) {
      var curNote = _attDrag.el.closest(".note");
      if (curNote) {
        var cr = curNote.getBoundingClientRect();
        if (y >= cr.top - 40 && y <= cr.bottom + 40) noteEl = curNote;
      }
    }
    if (!noteEl) {
      var best = null, bd = 1e9;
      document.querySelectorAll(".note").forEach(function (n) {
        var r = n.getBoundingClientRect();
        if (y < r.top - 26 || y > r.bottom + 26) return;
        var d = Math.abs(y - (r.top + r.height / 2));
        if (d < bd) { bd = d; best = n; }
      });
      noteEl = best;
    }
    if (!noteEl) return null;
    var box = attBoxOf(noteEl, true);
    if (!box) return null;
    var dragEl = _attDrag ? _attDrag.el : null;
    var lay = hitLayout(noteEl, box, dragEl);
    var kids = lay.kids;
    // 「同一张卡」按拖动开始时它在哪个容器算，不能按当前 parentNode 算：
    // 跨待办拖进来后元素立刻被搬进目标容器，按 parentNode 会误判成重排。
    var sameNote = !!(_attDrag && _attDrag.homeBox === box);
    var idx = hitPickIndex(box, kids, lay.rows, x, y, sameNote,
      hitIndexIn(box, dragEl, kids),
      (noteEl.getAttribute("data-id") || "") + "|a",
      _attDrag ? _attDrag.homeRect : null,
      _attDrag ? _attDrag.origIndex : -1);
    return { noteEl: noteEl, box: box, ref: kids[idx] || null, idx: idx };
  }

  /* 搬 DOM + FLIP：先记「看得见的位置」，取消旧动画，搬完再用布局位置补差值。
     看起来是「其他文件往旁边滑开」，且每次只会动真正换位的那几个。 */
  function attMoveWithFlip(box, el, ref) {
    if (!box) return false;
    if (ref === el) return false;
    var oldParent = el.parentNode;
    if (!ref && oldParent === box && !el.nextElementSibling) return false;
    if (ref && ref.previousElementSibling === el) return false;

    // 两个容器「有没有附件」的状态：0 ↔ N 时卡片高度会突变，搬完要补一段高度动画。
    // 先把可能还在跑的高度动画清掉，否则量到的是中间值。
    var boxStates = [];
    [oldParent, box].forEach(function (p) {
      if (!p) return;
      for (var q = 0; q < boxStates.length; q++) if (boxStates[q].el === p) return;
      resetAttBox(p);
      boxStates.push({
        el: p,
        had: p.querySelectorAll(".att").length,
        h: p.getBoundingClientRect().height
      });
    });

    // FLIP 要连「旧容器」一起量：跨笔记移动时，来源那边也要合拢
    var recs = [];
    var seen = [];
    [oldParent, box].forEach(function (p) {
      if (!p || seen.indexOf(p) >= 0) return;
      seen.push(p);
      Array.prototype.forEach.call(p.children, function (k) {
        if (k === el) return;
        var r = k.getBoundingClientRect();     // 视觉位置（含正在进行的动画）
        recs.push([k, r.left, r.top]);
      });
    });

    // 取消旧动画：否则新旧两层 transform 叠加，或者从动画中值起算，会抖/飞错位置
    recs.forEach(function (rec) {
      var k = rec[0];
      if (k.__flip) { try { k.__flip.cancel(); } catch (e) { diag("L5009", e); } }
      k.__flip = null;
    });

    if (ref) box.insertBefore(el, ref); else box.appendChild(el);

    // 0 ↔ N 的高度变化补动画（拖附件跨笔记时卡片才不会瞬间长高/塌下去）
    boxStates.forEach(function (s) {
      var now = s.el.querySelectorAll(".att").length;
      if (s.had === 0 && now > 0) attBoxGrow(s.el);
      else if (s.had > 0 && now === 0) attBoxShrink(s.el, s.h, false);
    });

    recs.forEach(function (rec) {
      var k = rec[0];
      if (!k.parentNode) return;
      var r = layoutRect(k);                   // 新槽位的布局位置（已无动画）
      var dx = Math.round(rec[1] - r.left), dy = Math.round(rec[2] - r.top);
      if (!dx && !dy) return;
      try {
        var a = k.animate(
          [{ transform: "translate(" + dx + "px," + dy + "px)" }, { transform: "none" }],
          { duration: 620, easing: "cubic-bezier(.16,1,.3,1)" });
        k.__flip = a;
        a.onfinish = function () { if (k.__flip === a) k.__flip = null; };
        a.oncancel = function () { if (k.__flip === a) k.__flip = null; };
      } catch (e) { diag("L5035", e); }
    });
    return true;
  }

  function clearAttOver() {
    document.querySelectorAll(".note.att-over").forEach(function (n) { n.classList.remove("att-over"); });
    document.querySelectorAll(".att.drop-before,.att.drop-after").forEach(function (a) {
      a.classList.remove("drop-before", "drop-after");
    });
  }

  function attDragBegin(id, x, y) {
    if (_attDrag) attDragEnd(null, null, null);
    hitResetLayout();
    hitResetPick();
    var el = document.querySelector('.att[data-att="' + id + '"]');
    if (!el) return false;
    var r = el.getBoundingClientRect();
    var g = el.cloneNode(true);
    g.removeAttribute("data-att");
    g.className = "att att-ghost";
    var gx = Math.round(x - r.width / 2), gy = Math.round(y - r.height / 2);
    // 起始位置直接写进 transform：以前是先 translate(0,0) 再过渡到光标，
    // 旧 .att 的 transition:transform 会让它「从程序最上面慢慢跑下来」。
    g.style.cssText = "position:fixed;left:0;top:0;margin:0;z-index:9000;" +
      "width:" + r.width + "px;height:" + r.height + "px;opacity:.92;pointer-events:none;" +
      "transition:none;will-change:transform;transform:translate3d(" + gx + "px," + gy + "px,0) scale(1.06)";
    document.body.appendChild(g);
    el.classList.add("dragging-att");
    el.classList.remove("hot", "press", "badgepress");
    var box = attBoxOf(el.closest(".note"));
    // 自己原来那一格的坐标（相对附件容器）：判定落点时要把这一格补回格子序列，
    // 否则刚抓起来那一刻指针就在「下一格」的判定里，一动手就整排让位。
    var homeRect = null;
    if (box) {
      var bbr = box.getBoundingClientRect();
      homeRect = {
        l: Math.round(r.left - bbr.left), t: Math.round(r.top - bbr.top),
        r: Math.round(r.right - bbr.left), b: Math.round(r.bottom - bbr.top)
      };
    }
    _attDrag = {
      id: id, el: el, ghost: g, w: r.width, h: r.height, homeBox: box, homeRect: homeRect,
      noteId: el.closest(".note").getAttribute("data-id"),
      origParent: el.parentNode, origNext: el.nextSibling,
      origIndex: box ? Array.prototype.indexOf.call(box.querySelectorAll(".att"), el) : -1
    };
    _attDrag.lx = x; _attDrag.ly = y;
    clearAllHover();                     // 拖附件时也别把沿途卡片点亮
    // 起步位置先记进死区：手抖 8px 内不换位
    _pick = { key: _attDrag.noteId + "|a", x: x, y: y };
    // 拖到列表上下沿要能自己滚：想放的目标常常不在当前这一屏
    edgeDragStart(attDragRefresh, x, y);
    attDragMove(id, x, y);
    return true;
  }

  function attDragRefresh() {
    if (!_attDrag) return;
    attDragMove(_attDrag.id, _attDrag.lx, _attDrag.ly);
  }

  /* 拖到卡片下部时，附件槽常常落在视口外：先把列表滚到槽可见，再让松手动画量位置。
     以前不滚，幽灵会朝屏幕外的旧坐标飞，看起来就是「往上/往右上角飞走」。 */
  var _attRevealRaf = 0;
  function revealAttSlot(el) {
    if (!el || !wrapEl) return false;
    var wr = wrapEl.getBoundingClientRect();
    var r = el.getBoundingClientRect();
    var pad = 12, dy = 0;
    if (r.bottom > wr.bottom - pad) dy = Math.min(r.bottom - (wr.bottom - pad), 160);
    else if (r.top < wr.top + pad) dy = -Math.min((wr.top + pad) - r.top, 160);
    if (!dy) return false;
    wrapEl.scrollTop += dy;
    return true;
  }

  function attDragMove(id, x, y) {
    if (!_attDrag || _attDrag.id !== id) return;
    _attDrag.lx = x; _attDrag.ly = y;
    edgeDragStart(attDragRefresh, x, y);
    // 幽灵同样不许离开列表可视区：指针顶到输入框/列表底时，它就停在边界上
    var bd = dragBounds();
    var gx = Math.round(x - _attDrag.w / 2);
    var gy = Math.round(y - _attDrag.h / 2);
    gx = Math.max(0, Math.min(window.innerWidth - _attDrag.w, gx));
    gy = Math.max(bd.top, Math.min(bd.bottom - _attDrag.h, gy));
    _attDrag.ghost.style.transform = "translate3d(" + gx + "px," + gy + "px,0) scale(1.06)";

    // 落点判定用「指针」而不是被钳制后的幽灵中心：
    // 拖到列表边缘时幽灵会停在边界，但手还在继续走，用幽灵中心会把落点判回上一行。
    clearAttOver();
    var hx = Math.max(6, Math.min(window.innerWidth - 6, x));
    var hy = Math.max(bd.top + 6, Math.min(bd.bottom - 6, y));
    var hit = attInsertPointAt(hx, hy);
    if (hit && hit.noteEl) {
      hit.noteEl.classList.add("att-over");
      attMoveWithFlip(hit.box, _attDrag.el, hit.ref);
      // 即使这一帧没有换位，也要确认槽在视口里（列表滚动/卡片靠下时会已经移好但在屏幕外）。
      if (revealAttSlot(_attDrag.el) && !_attRevealRaf) {
        _attRevealRaf = requestAnimationFrame(function () {
          _attRevealRaf = 0;
          attDragRefresh();
        });
      }
    }
  }

  function attDragEnd(id, x, y) {
    // 哪怕这次不是同一个附件（事件乱序），也必须把边缘滚动停掉，
    // 否则它会拿着旧指针位置一直写 scrollTop。
    edgeDragStop();
    hitResetLayout();
    hitResetPick();
    if (!_attDrag) return;
    if (id != null && id !== _attDrag.id) return;
    var d = _attDrag;
    _attDrag = null;
    clearAttOver();

    if (x == null || y == null) {                 // 取消：也走同一段回槽动画，不要瞬间跳回
      try { d.origParent.insertBefore(d.el, d.origNext); } catch (e3) { diag("L5135", e3); }
      try {
        var gc = d.ghost;
        if (gc && gc.parentNode) {
          var to2 = d.el.getBoundingClientRect();
          gc.style.setProperty("transition",
            "transform .56s cubic-bezier(.22,1,.36,1), opacity .56s ease", "important");
          gc.getBoundingClientRect();
          gc.style.transform = "translate3d(" + Math.round(to2.left) + "px," +
                               Math.round(to2.top) + "px,0) scale(1)";
          setTimeout(function () {
            try { if (gc.parentNode) gc.parentNode.removeChild(gc); } catch (e4) { diag("L5146", e4); }
            try { d.el.classList.remove("dragging-att", "hot", "press", "badgepress"); } catch (e5) { diag("L5147", e5); }
          }, 600);
        } else {
          d.el.classList.remove("dragging-att", "hot", "press", "badgepress");
        }
      } catch (e2) {
        try { if (d.ghost && d.ghost.parentNode) d.ghost.parentNode.removeChild(d.ghost); } catch (e6) { diag("L5153", e6); }
        d.el.classList.remove("dragging-att", "hot", "press", "badgepress");
      }
      return;
    }

    // 落点命令先算好，等回槽动画结束再发送。
    // 以前一松手就 send(attmove)，C# 收到立刻 PushAll() 重渲染，
    // 元素当场出现在槽位 —— 幽灵的 560ms 动画被这次重渲染完全抢掉，
    // 用户看到的就是「一松手瞬间归位」。
    var box = d.el.parentNode;
    var noteEl = box && box.closest ? box.closest(".note") : null;
    var moveCmd = "";
    if (noteEl) {
      var noteId = noteEl.getAttribute("data-id");
      var kids = Array.prototype.slice.call(box.querySelectorAll(".att"));
      var k = kids.indexOf(d.el);
      // MoveAttachment 是「先 RemoveAt(old) 再 Insert(newIndex)」，
      // newIndex = 当前 DOM 里的下标即可（旧代码往后挪 +1，会插过头一位）。
      if (k >= 0) moveCmd = "attmove|" + d.id + "|" + noteId + "|" + k;
    }

    function finishAttDrop() {
      try { d.el.classList.remove("dragging-att", "hot", "press", "badgepress"); } catch (e) { diag("L5176", e); }
      if (moveCmd) send(moveCmd);
    }

    // 松手：幽灵从光标位置滑到它真正的槽位，落地后再撤掉、再提交状态
    try {
      var to = d.el.getBoundingClientRect();
      // 槽还在视口外（拖到卡片很靠下、滚不完）：先把列表滚一格再量，别往屏幕外飞。
      if (to.top < 0 || to.bottom > window.innerHeight) {
        revealAttSlot(d.el);
        to = d.el.getBoundingClientRect();
      }
      var g = d.ghost;
      if (g && g.parentNode && to.width > 0) {
        g.style.width = to.width + "px";
        g.style.height = to.height + "px";
        // 松手后滑到槽位：560ms，和移动端同一条曲线/时长。
        g.style.setProperty("transition",
          "transform .56s cubic-bezier(.22,1,.36,1), opacity .56s ease", "important");
        g.getBoundingClientRect();          // 先把 transition 落下去，再改 transform，确保真的走动画
        var tx = Math.max(0, Math.min(window.innerWidth - to.width, to.left));
        var ty = Math.max(0, Math.min(window.innerHeight - to.height, to.top));
        g.style.transform = "translate3d(" + Math.round(tx) + "px," +
                            Math.round(ty) + "px,0) scale(1)";
        setTimeout(function () {
          try { if (g.parentNode) g.parentNode.removeChild(g); } catch (e) { diag("L5196", e); }
          finishAttDrop();
        }, 600);
        return;
      }
    } catch (e) { diag("L5201", e); }

    if (d.ghost && d.ghost.parentNode) { try { d.ghost.parentNode.removeChild(d.ghost); } catch (e7) { diag("L5203", e7); } }
    finishAttDrop();
  }

  /* 幽灵只该活在「C# 正在转发拖动」的那段时间里。
     鼠标在窗口外松开、热区被收起、页面重渲染……这些情况下 C# 收不到 MouseUp，
     页面就永远等不到 attDragEnd，幽灵会一直浮在列表上（列表能滚它却不动）。
     兜底：窗口失焦、或者页面上出现新的一次按下，说明任何幽灵都已经是死的。 */
  function killOrphanAttGhost() {
    if (!_attDrag) return;
    var d = _attDrag;
    _attDrag = null;
    try { clearAttOver(); } catch (e0) { diag("L5215", e0); }
    try { if (d.ghost && d.ghost.parentNode) d.ghost.parentNode.removeChild(d.ghost); } catch (e1) { diag("L5216", e1); }
    try {
      if (d.origParent && d.el && d.el.parentNode !== d.origParent)
        d.origParent.insertBefore(d.el, d.origNext);
    } catch (e2) { diag("L5220", e2); }
    try { if (d.el) d.el.classList.remove("dragging-att", "hot", "press", "badgepress"); } catch (e3) { diag("L5221", e3); }
  }
  window.addEventListener("blur", killOrphanAttGhost);
  document.addEventListener("pointerdown", function (e) {
    // 真拖动时鼠标被热区 HWND 捕获，页面收不到 pointerdown，所以这里命中就一定是残留
    if (_attDrag) killOrphanAttGhost();
  }, true);

  /* 按在待办条正文上（可能是要拖这条）→ 立刻把原生附件热区收起来。
     热区是盖在缩略图上的 Topmost 独立窗，收起要走消息通道，有十几毫秒延迟。
     等 Sortable 的 onStart 再收就晚了：指针已经从缩略图上滑过去，
     那几帧 mousemove 被热区吃掉，表现就是「按住下半部分往下拖，拖不动/一卡一卡」。 */
  document.addEventListener("pointerdown", function (e) {
    if (e.button !== 0 || _sortDragging || batchMode) return;
    var t = e.target;
    if (!t || !t.closest) return;
    if (!t.closest(".note")) return;
    if (t.closest(".att") || t.closest(".ring") || t.closest(".chk") ||
        t.closest("[contenteditable='true']")) return;
    beginScrollBurst();
    scheduleAttRestore();
  }, true);

  /* ---------- 启动 ---------- */
  window.addEventListener("DOMContentLoaded", function () {
    applyPalette(9);
    render();
    sendRetry("dbg|appjs " + APPJS_VER);
    sendRetry("ready");
    sendRetry("getstate");
  });

  // 如果脚本加载时 DOM 已就绪（DOMContentLoaded 已过），直接启动
  if (document.readyState === "complete" || document.readyState === "interactive") {
    setTimeout(function () {
      applyPalette(9);
      render();
      sendRetry("dbg|appjs " + APPJS_VER);
      sendRetry("ready");
      sendRetry("getstate");
    }, 0);
  }

  /* 滚动回调：每帧最多跑一次。
     以前每个 scroll 事件都跑「按钮状态 + 收起热区 + 重置计时」三遍，
     而按钮状态翻转还会触发全量 querySelectorAll('.att') 扫描 + 重报热区。 */
  if (wrapEl) wrapEl.addEventListener("scroll", function () {
    _lastScrollAt = Date.now();
    beginScrollBurst();
    scheduleAttRestore();
    if (_scrollRaf) return;
    _scrollRaf = requestAnimationFrame(function () {
      _scrollRaf = 0;
      updateTopButton();
      updateDoneButton();
    });
  }, { passive: true });
  if (topBtn) topBtn.addEventListener("click", scrollToTop);
  if (doneBtn) doneBtn.addEventListener("click", scrollToDone);
  if (wrapEl) {
    wrapEl.addEventListener("wheel", function () {
      // 滚轮已经落到页面上了，说明用户在用原生滚动 —— 立刻放弃我们的补间，
      // 否则两条 scrollTop 写入会互相打架（表现就是滚一小段卡住）。
      if (_wheelRaf) { cancelAnimationFrame(_wheelRaf); _wheelRaf = 0; }
      _wheelAnim = false;
      cancelTopScroll();
    }, { passive: true });
    wrapEl.addEventListener("touchstart", cancelTopScroll, { passive: true });
    wrapEl.addEventListener("mousedown", cancelTopScroll, { passive: true });
  }
  /* 拖动期间的边缘滚动：不依赖 SortableJS 的 onMove（forceFallback 下不可靠），
     用捕获阶段的全局 mousemove 直接驱动。 */
  document.addEventListener("mousemove", function (e) {
    _lastClientY = e.clientY;
    _lastClientX = e.clientX;
    if (_sortDragging) {
      _dragMvN++;
      var tn = Date.now();
      if (_dragMvLast && tn - _dragMvLast > _dragMvMaxGap) _dragMvMaxGap = tn - _dragMvLast;
      _dragMvLast = tn;
    }
    // 拖着卡片时收到「没有按键」的 mousemove = 那一下松手被原生层吞了
    // （热区抢焦点、窗口失焦、光标被 ClipCursor 顶在边界）。补一个 pointerup
    // 让 Sortable 正常收尾；否则列表会一直滚、底边红框一直闪。
    if (_sortDragging && e.buttons === 0 && Date.now() - _dragStartedAt > 200) {
      forceFinishSortDrag();
    }
    // 滚停后不再靠「鼠标一动就提前恢复热区」：热区本来就没在滚动时被收起来，
    // hover 一直是即时的；提前恢复只会多打一次全量 SetWindowPos，纯浪费。
    // 外部拖入时如果松手在窗口外，浏览器不会再派发 drop/dragend，
    // 蓝色「松开·加到这条」和落点预览会永久卡住。鼠标回到无按键状态就清掉。
    // 拖拽期间 dragover 是连续的；超过 200ms 没有 dragover 才认为是「已经松手了」，
    // 否则某些环境下拖拽中的 mousemove(buttons=0) 会把预览一闪一闪地清掉。
    if (e.buttons === 0 && (_dropTargetEl || _dropPreviewEl ||
        (composerWrap && composerWrap.classList.contains("dropping"))) &&
        (Date.now() - _lastDragOverAt > 200)) cleanupDropUi();
  }, true);

  document.addEventListener("dragover", function (e) { e.preventDefault(); });

  /* ---------- 外部文件拖入：占位预览 ----------
     落到某条笔记上 → 在那条的附件行里插入一个虚线空槽（和站内拖附件同一个位置算法、
     同一套 FLIP / 0↔N 高度动画）；落到空白或输入框 → 列表顶部一张虚线占位卡。
     全程不放文字提示。 */
  function dragHasFiles(dt) {
    try { return !!(dt && dt.types && Array.prototype.indexOf.call(dt.types, "Files") >= 0); } catch (e) { return false; }
  }
  /* 外部拖进来的文字 / 链接（微信链接卡片、浏览器地址栏、选中的一段话……）
     这类拖拽没有 Files，只有 text/plain、text/html、text/uri-list 里的一个或几个。 */
  var DROP_TEXT_TYPES = ["text/plain", "text/html", "text/uri-list"];
  function dragHasText(dt) {
    try {
      if (!dt || !dt.types) return false;
      for (var i = 0; i < DROP_TEXT_TYPES.length; i++) {
        if (Array.prototype.indexOf.call(dt.types, DROP_TEXT_TYPES[i]) >= 0) return true;
      }
      return false;
    } catch (e) { return false; }
  }
  function dragIsSupported(dt) { return dragHasFiles(dt) || dragHasText(dt); }
  /* 从本页自己选中的文字又拖回来：别再插一遍 */
  function dragIsTextInternal() {
    try {
      if (window.__ourDragActive && (Date.now() - (window.__ourDragAt || 0)) < 8000) return true;
      return !!(window.__internalTextDragAt && (Date.now() - window.__internalTextDragAt) < 2500);
    } catch (e) { return false; }
  }

  /* 把拖进来的内容还原成一段可读文本：
     - 有 URL（uri-list，或纯文本里带的链接）→ Markdown 链接 [标题](url)，
       标题优先取 html 里 <a> 的文字（微信卡片就是这个形状）
     - 只有 html → 转纯文本（网页富文本、卡片正文）
     - 最后退回 text/plain */
  function firstUrlIn(s) {
    if (!s) return "";
    var lines = String(s).split(/\r?\n/);
    for (var i = 0; i < lines.length; i++) {
      var l = lines[i].trim();
      if (!l || l.indexOf("#") === 0) continue;   // uri-list 的注释行
      if (/^https?:\/\//i.test(l)) return l;
    }
    return "";
  }
  function htmlLinkOf(html) {
    try {
      var d = document.createElement("div");
      d.innerHTML = html || "";
      var a = d.querySelector("a[href]");
      if (!a) return null;
      var href = a.getAttribute("href") || "";
      if (!/^https?:\/\//i.test(href)) return null;
      var title = (a.textContent || "").replace(/\s+/g, " ").trim();
      return { url: href, title: (title && title !== href) ? title : "" };
    } catch (e) { return null; }
  }
  function htmlToPlain(html) {
    try {
      var d = document.createElement("div");
      d.innerHTML = html || "";
      return (d.innerText || d.textContent || "").replace(/\u00a0/g, " ").replace(/[ \t]+\n/g, "\n").trim();
    } catch (e) { return ""; }
  }
  function extractDropText(dt) {
    var html = "", plain = "", uri = "";
    try { html = dt.getData("text/html") || ""; } catch (e1) { diag("L5385", e1); }
    try { plain = dt.getData("text/plain") || dt.getData("Text") || ""; } catch (e2) { diag("L5386", e2); }
    try { uri = dt.getData("text/uri-list") || ""; } catch (e3) { diag("L5387", e3); }
    // 少数来源（微信/浏览器）只挂老式格式名，逐个再试
    if (!uri) { try { uri = dt.getData("URL") || dt.getData("text/x-moz-url") || dt.getData("DownloadURL") || ""; } catch (e4) { diag("L5389", e4); } }
    var link = htmlLinkOf(html);
    var url = firstUrlIn(uri) || firstUrlIn(plain) || (link ? link.url : "");
    if (url && isSocialHost(url)) {
      // 分享文案（抖音/小红书/B站…）原样返回：整段交 C# CoreLinks 转链接卡，别包成 md 链接
      return (plain || "").trim() || url;
    }
    if (url) {
      var title = (link && link.title) || "";
      if (!title) {
        // 纯文本里「标题 + 链接」两行是常见形状，取第一个不是 URL 的行当标题
        var ls = plain.split(/\r?\n/);
        for (var i = 0; i < ls.length; i++) {
          var t = ls[i].trim();
          if (t && !/^https?:\/\//i.test(t)) { title = t.length > 120 ? t.slice(0, 120) + "…" : t; break; }
        }
      }
      return title ? "[" + title + "](" + url + ")" : url;
    }
    var txt = html ? htmlToPlain(html) : "";
    if (!txt) txt = plain.replace(/\u00a0/g, " ").trim();
    if (txt.length > 8000) txt = txt.slice(0, 8000) + "…";
    return txt;
  }
  function dragIsInternal() {
    try {
      // C# 发起系统拖拽期间（__sysDrag=1）：整段拖拽都算「自己的」。
      // 只靠时间戳挡不住「拖出去转一圈再拖回来」，那条路会走页面的导入逻辑、复制出一份。
      if (window.__sysDrag) return true;
      if (window.__ourDragActive && (Date.now() - (window.__ourDragAt || 0)) < 8000) return true;
      return !!(window.__internalDragAt && (Date.now() - window.__internalDragAt) < 2500);
    } catch (e) { return false; }
  }
  // 有些来源（微信链接卡片）压根不给拖拽数据，退一步支持「复制 → 粘贴」：
  // 整段粘贴就是一条链接时，自动落成 Markdown 链接，而不是一串裸文本。
  function pasteLinkAsMarkdown(e) {
    var t = e.target;
    if (!t || t.tagName !== "TEXTAREA") return;
    var dt = e.clipboardData;
    if (!dt) return;
    var html = "", plain = "";
    try { html = dt.getData("text/html") || ""; } catch (e1) { diag("L5426", e1); }
    try { plain = dt.getData("text/plain") || ""; } catch (e2) { diag("L5427", e2); }
    var link = htmlLinkOf(html);
    var url = (link && link.url) || firstUrlIn(plain) || "";
    if (!url) return;
    // 抖音/小红书/B站等分享文案：原样粘贴，保存时由 CoreLinks 拆成链接卡片（别包成 md 链接）
    if (isSocialHost(url)) return;
    if (plain.length > 600) return;
    var rest = plain.split(url).join(" ").replace(/\s+/g, " ").trim();
    if (rest.length > 120) return;
    var title = (link && link.title) || (rest && rest !== url ? rest : "");
    if (!title) return;
    var md = "[" + title + "](" + url + ")";
    e.preventDefault();
    var s = t.selectionStart, en = t.selectionEnd, v = t.value || "";
    t.value = v.slice(0, s) + md + v.slice(en);
    t.selectionStart = t.selectionEnd = s + md.length;
    try { t.dispatchEvent(new Event("input", { bubbles: true })); } catch (e3) { diag("L5441", e3); }
  }
  document.addEventListener("paste", pasteLinkAsMarkdown, true);

  /* ---------- 粘贴图片：默认整图落成一条待办；截图识别模式下走 OCR ----------
     以前往输入框里粘贴截图没有任何反应（只有链接粘贴做了处理）。
     现在两种行为：
       · 普通模式 → 整张图片作为一条新待办的附件；
       · 截图识别模式 → 送去做 OCR，识别出的每一行都变成一条待办。 */
  function pasteImages(e) {
    var dt = e.clipboardData;
    if (!dt) return;
    var files = [];
    try {
      var items = dt.items || [];
      for (var i = 0; i < items.length; i++) {
        var it = items[i];
        if (it.kind === "file" && /^image\//i.test(it.type || "")) {
          var f = it.getAsFile();
          if (f) files.push(f);
        }
      }
    } catch (e1) { diag("L5463", e1); }
    if (!files.length) return;

    // 卡片正文正在编辑时别抢粘贴
    var t = e.target;
    if (t && t.closest && t.closest("[contenteditable='true']")) return;

    e.preventDefault();
    var ocr = _ocrMode;
    var stamp = new Date();
    var base = "截图_" + stamp.getFullYear() +
      ("0" + (stamp.getMonth() + 1)).slice(-2) + ("0" + stamp.getDate()).slice(-2) + "_" +
      ("0" + stamp.getHours()).slice(-2) + ("0" + stamp.getMinutes()).slice(-2) + ("0" + stamp.getSeconds()).slice(-2);

    var tiles = files.map(function (f, idx) {
      var nm = (files.length > 1 ? base + "_" + (idx + 1) : base) + ".png";
      try {
        Object.defineProperty(f, "name", { value: nm, configurable: true });
      } catch (e2) { diag("L5481", e2); }
      return upTile(nm);
    });
    if (ocr) {
      // 截图识别：不是附件，直接进「拆成多条待办」那条路
      shelfAdd(tiles);
      try { send("upbatch|" + files.length); } catch (e3) { diag("L5485", e3); }
      for (var j = 0; j < files.length; j++) startUpload(files[j], "__ocr__", tiles[j]);
      showHint("正在识别截图…", 5000);
      return;
    }
    // 普通粘贴的截图：先进输入框占位，按 Enter 才建（和拖文件同一套）
    _upCount = (_upCount || 0) + files.length;
    _upChatZip = false; _upCanceled = false; _upDraft = true;
    for (var k = 0; k < tiles.length; k++) {
      tiles[k].classList.add("catt", "uping");
      if (draftAttsEl) { draftAttsEl.appendChild(tiles[k]); draftAttsEl.classList.add("on"); }
    }
    for (var m = 0; m < files.length; m++) startUpload(files[m], "__draft__", tiles[m]);
  }
  document.addEventListener("paste", pasteImages, true);

  /* ---------- 输入框右键菜单（v2852） ----------
     桌面端把 WebView2 原生菜单整个关了（MainWindow.xaml.cs:1338），所以输入框右键
     以前什么都不弹，连粘贴/撤销都没有。这里只给 #composer 补一套自绘菜单：
       · 卡片右键=勾选完成、附件右键=复制文件，两套既有交互一行不动；
       · 粘贴不在页面里自己读剪贴板（浏览器禁止脚本读，且拿不到 HTML 标题），
         统一发 paste 给 C#，由它读完整格式再回传到 composerPaste —— 这样右键粘贴
         和 Ctrl+V 是同一套判定（裸链接转 Markdown、图片走附件/OCR）。
     图片暂不做右键粘贴：整张图 base64 走一次 Eval 是几 MB 的脚本调用，容易卡桥，
     所以只提示用 Ctrl+V（那条路本来就是通的）。 */
  var ctxEl = document.getElementById("ctxmenu");
  var _ctxOpen = false;

  function closeCtx() {
    if (!_ctxOpen) return;
    _ctxOpen = false;
    if (ctxEl) { ctxEl.classList.remove("on"); ctxEl.innerHTML = ""; }
    syncHotzones();
  }

  function fireInput(el) {
    try { el.dispatchEvent(new Event("input", { bubbles: true })); } catch (e) { diag("L5499", e); }
  }

  function openComposerCtx(x, y) {
    if (!ctxEl || !inputEl) return;
    var v = inputEl.value || "";
    var hasSel = (inputEl.selectionEnd || 0) !== (inputEl.selectionStart || 0);
    var rows = [
      { k: "undo", t: "撤销", acc: "Ctrl+Z" },
      { sep: 1 },
      { k: "cut", t: "剪切", acc: "Ctrl+X", dis: !hasSel },
      { k: "copy", t: "复制", acc: "Ctrl+C", dis: !hasSel },
      { k: "paste", t: "粘贴", acc: "Ctrl+V" },
      { sep: 1 },
      { k: "all", t: "全选", acc: "Ctrl+A", dis: !v.length }
    ];
    ctxEl.innerHTML = "";
    rows.forEach(function (it) {
      if (it.sep) {
        var sp = document.createElement("div");
        sp.className = "ctx-sep";
        ctxEl.appendChild(sp);
        return;
      }
      var row = document.createElement("div");
      row.className = "ctx-it" + (it.dis ? " dis" : "");
      var lab = document.createElement("span");
      lab.textContent = it.t;
      var acc = document.createElement("em");
      acc.textContent = it.acc;
      row.appendChild(lab);
      row.appendChild(acc);
      if (!it.dis) row.addEventListener("click", function () { ctxRun(it.k); });
      ctxEl.appendChild(row);
    });
    // 先贴到鼠标位置量真实尺寸，再夹进窗口（和色板同一套夹边口径，别被下沿切掉）
    ctxEl.style.left = "0px";
    ctxEl.style.top = "0px";
    ctxEl.classList.add("on");
    var w = ctxEl.offsetWidth, h = ctxEl.offsetHeight;
    ctxEl.style.left = Math.max(8, Math.min(x, window.innerWidth - w - 8)) + "px";
    ctxEl.style.top = Math.max(8, Math.min(y, window.innerHeight - h - 8)) + "px";
    _ctxOpen = true;
    // 附件热区是原生 Topmost 小窗，会浮在菜单上面 —— 打开菜单时整批撤掉
    syncHotzones();
  }

  function ctxRun(k) {
    var c = inputEl;
    if (!c) return;
    closeCtx();
    try { c.focus(); } catch (e0) { diag("L5548", e0); }
    if (k === "paste") { send("paste"); return; }
    if (k === "all") { try { c.select(); } catch (e1) { diag("L5551", e1); } return; }
    if (k === "undo") {
      var okU = false;
      try { okU = document.execCommand("undo"); } catch (e2) { okU = false; }
      if (!okU) showHint("没有可撤销的操作");
      return;
    }
    // 剪切/复制优先交给浏览器（自带的光标与撤销栈行为最正），失败再走 C# 剪贴板
    var ok = false;
    try { ok = document.execCommand(k); } catch (e3) { ok = false; }
    if (ok) return;
    var s = c.selectionStart, en = c.selectionEnd, vv = c.value || "";
    var sel = vv.slice(s, en);
    if (!sel) return;
    send("copy|" + sel);
    if (k === "cut") {
      c.value = vv.slice(0, s) + vv.slice(en);
      c.selectionStart = c.selectionEnd = s;
      fireInput(c);
    }
  }

  // 和 Ctrl+V 同一条「整段就是一条链接」判定，只是数据源换成宿主读到的 text/html
  function bareLinkMarkdown(plain, html) {
    plain = plain || "";
    var link = html ? htmlLinkOf(html) : null;
    var url = (link && link.url) || firstUrlIn(plain) || "";
    if (!url) return "";
    if (isSocialHost(url)) return "";   // 分享文案原样进输入框，保存时转链接卡
    if (plain.length > 600) return "";
    var rest = plain.split(url).join(" ").replace(/\s+/g, " ").trim();
    if (rest.length > 120) return "";
    var title = (link && link.title) || (rest && rest !== url ? rest : "");
    if (!title) return "";
    return "[" + title + "](" + url + ")";
  }

  // 插到光标处：execCommand 会自己触发 input（输入框的自动长高、草稿落盘都靠它），
  // 失败才退回手工拼接 + 手动补一个 input。
  function insertAtCaret(el, str) {
    var ok = false;
    try { ok = document.execCommand("insertText", false, str); } catch (e) { ok = false; }
    if (ok) return;
    var v = el.value || "", s = el.selectionStart, e2 = el.selectionEnd;
    el.value = v.slice(0, s) + str + v.slice(e2);
    el.selectionStart = el.selectionEnd = s + str.length;
    fireInput(el);
  }

  // C# 读完剪贴板回传（text / CF_HTML 片段 / 有没有图片）
  window.api.composerPaste = function (text, html, hasImage) {
    text = text || "";
    html = html || "";
    closeCtx();
    if (!text) {
      if (hasImage) showHint("剪贴板里是图片：按 Ctrl+V 粘贴（会落成附件；截图识别模式下会去识别）");
      else showHint("剪贴板里没有可粘贴的文字");
      return;
    }
    var md = "";
    try { md = bareLinkMarkdown(text, html); } catch (e) { md = ""; }
    try { inputEl.focus(); } catch (e0) { diag("L5601", e0); }
    insertAtCaret(inputEl, md || text);
    if (md) showHint("已粘贴为链接");
  };

  if (inputEl) {
    inputEl.addEventListener("contextmenu", function (e) {
      e.preventDefault();
      e.stopPropagation();
      openComposerCtx(e.clientX, e.clientY);
    });
    // 打字、滚动、点走都收起，别让菜单悬在列表上
    inputEl.addEventListener("input", closeCtx);
    inputEl.addEventListener("keydown", closeCtx);
  }
  if (ctxEl) {
    // 关键：按菜单不能把输入框的焦点抢走，否则光标和选区都没了，粘贴插到哪儿就说不准
    ctxEl.addEventListener("mousedown", function (e) { e.preventDefault(); });
    ctxEl.addEventListener("contextmenu", function (e) { e.preventDefault(); });
  }
  document.addEventListener("mousedown", function (e) {
    if (!_ctxOpen) return;
    if (e.target && e.target.closest && e.target.closest("#ctxmenu")) return;
    closeCtx();
  }, true);
  document.addEventListener("keydown", function (e) {
    if (!_ctxOpen || e.key !== "Escape") return;
    e.preventDefault();
    e.stopPropagation();   // 否则输入框自己的 Esc 会把刚打的字清掉
    closeCtx();
  }, true);
  document.addEventListener("scroll", closeCtx, true);
  window.addEventListener("blur", closeCtx);
  window.addEventListener("resize", closeCtx);

  function clearDropTargetCard() {
    if (_dropTargetEl) { try { _dropTargetEl.classList.remove("drop-target"); } catch (e) { diag("L5495", e); } _dropTargetEl = null; }
  }
  function hideDropPreview() {
    if (_dropPreviewEl && _dropPreviewEl.parentNode) _dropPreviewEl.parentNode.removeChild(_dropPreviewEl);
    _dropPreviewEl = null;
  }

  /* ---------- 拖到输入框：框内长出虚线占位 ---------- */
  var composerDropEl = document.getElementById("composerDrop");
  var composerAreaEl = document.querySelector(".composer-area");
  var _cdropCount = 0;
  var _cdropText = false;

  function hideComposerDrop(instant) {
    if (!composerWrap || !composerWrap.classList.contains("dropping")) return;
    if (instant) {
      composerWrap.classList.add("cdrop-instant");
      composerWrap.classList.remove("dropping");
      void composerWrap.offsetHeight;         // 先把无过渡状态落下去
      setTimeout(function () { composerWrap.classList.remove("cdrop-instant"); }, 60);
    } else {
      composerWrap.classList.remove("dropping");
    }
    if (composerDropEl) composerDropEl.innerHTML = "";
    _cdropCount = 0;
    _cdropText = false;
  }

  function showComposerDrop(n, mode) {
    if (!composerWrap || !composerDropEl) return;
    var isText = mode === "text";
    var cnt = Math.max(1, Math.min(4, n || 1));
    if (!composerWrap.classList.contains("dropping") || cnt !== _cdropCount || isText !== _cdropText) {
      var html = "";
      if (isText) {
        // 文字/链接：不摆附件格子（那是"要传文件"的意思），用一块虚线提示
        html = '<span class="chint">松开 · 加入输入框</span>';
      } else {
        for (var i = 0; i < cnt; i++) html += '<i class="slot"></i>';
        if (n > cnt) html += '<span class="cdrop-more">+' + (n - cnt) + '</span>';
      }
      composerDropEl.innerHTML = html;
      _cdropCount = cnt;
      _cdropText = isText;
    }
    composerWrap.classList.add("dropping");
  }

  var _extOn = false;
  var _extSlot = null;      // 目标笔记里的虚线空槽（始终指向第一格，落点插入以它为锚）
  var _extSlots = [];       // 整组占位槽：一格 = 一个文件（最多 4 格）
  var _extNote = null;      // 空槽所在的卡片（落点就是它）
  var _extNoteId = "";      // 记 id：拖动过程中卡片万一被重渲染替换，落点也不会丢

  /* 第一次进来自动让 C# 把附件热区全部收起来：
     热区是 Topmost 的独立窗，会把 OLE 的命中抢走 —— 页面收不到连续的 dragover，
     预览就卡着不动，拖动本身也发涩。 */
  function extBegin() {
    if (_extOn) return;
    _extOn = true;
    hitResetLayout();
    hitResetPick();
    try { send("extdrag|1"); } catch (e) { diag("L5557", e); }
  }
  function extEnd(instant) {
    edgeDragStop();
    var cdropOn = !!(composerWrap && composerWrap.classList.contains("dropping"));
    if (!_extOn && !_extSlot && !_dropPreviewEl && !_dropTargetEl && !cdropOn) return;
    _extOn = false;
    hitResetPick();
    removeExtSlot(!instant);
    hideDropPreview();
    clearDropTargetCard();
    hideComposerDrop(true);
    _extNote = null;
    _extNoteId = "";
    _dropApplied = false; _dropAX = -9999; _dropAY = -9999;
    try { send("extdrag|0"); } catch (e) { diag("L5572", e); }
  }

  function ensureExtSlots(n) {
    var want = Math.max(1, Math.min(4, n || 1));
    while (_extSlots.length < want) {
      var s = document.createElement("div");
      s.className = "att att-slot";
      // 文件名那行留个空位（高度与真实附件一致），预览不会比落地后矮一截
      s.innerHTML = '<div class="thumbbox"></div><div class="nm"></div>';
      _extSlots.push(s);
    }
    while (_extSlots.length > want) {
      var z = _extSlots.pop();
      try { if (z.parentNode) z.parentNode.removeChild(z); } catch (eZ) { diag("L5586", eZ); }
    }
    _extSlot = _extSlots[0] || null;
    return _extSlots;
  }

  function removeExtSlot(animate) {
    if (!_extSlots.length) return;
    var slots = _extSlots;
    _extSlots = [];
    _extSlot = null;
    var box = slots[0].parentNode;
    for (var i = 0; i < slots.length; i++) {
      try { if (slots[i].parentNode) slots[i].parentNode.removeChild(slots[i]); } catch (e) { diag("L5599", e); }
    }
    if (animate && box && box.parentNode && !box.querySelector(".att")) {
      attBoxShrink(box, box.getBoundingClientRect().height, true);
    }
  }

  /* 把整组占位槽摆到 ref 前面。
     原来的 attMoveWithFlip 只搬一个元素，槽变多之后必须整组搬：
     除槽以外的格子照旧走 FLIP 让位，槽自己是锚、不参与补间。 */
  function extPlaceSlots(box, ref, n) {
    var slots = ensureExtSlots(n);
    if (!box || !slots.length) return;
    // 已经就位（第一个槽的下一兄弟正好是 ref，其余槽依次相邻）
    var ok = true;
    for (var i = 0; i < slots.length; i++) {
      var want = (i === slots.length - 1) ? ref : slots[i + 1];
      if (slots[i].parentNode !== box || slots[i].nextElementSibling !== (want || null)) { ok = false; break; }
    }
    if (ok) return;
    // 真实附件（不含槽）：0 → 有 时卡片高度是突变，补一段高度动画
    var realAtts = 0;
    var all = box.querySelectorAll(".att");
    for (var q = 0; q < all.length; q++) if (slots.indexOf(all[q]) < 0) realAtts++;
    var recs = [];
    Array.prototype.forEach.call(box.children, function (k) {
      if (slots.indexOf(k) >= 0) return;
      var r = k.getBoundingClientRect();     // 视觉位置（含正在进行的动画）
      recs.push([k, r.left, r.top]);
    });
    recs.forEach(function (rec) {
      var k = rec[0];
      if (k.__flip) { try { k.__flip.cancel(); } catch (e2) { diag("L5631", e2); } }
      k.__flip = null;
    });
    for (var j = 0; j < slots.length; j++) box.insertBefore(slots[j], ref || null);
    if (realAtts === 0 && box.querySelectorAll(".att").length) attBoxGrow(box);
    recs.forEach(function (rec) {
      var k = rec[0];
      if (!k.parentNode) return;
      var r = layoutRect(k);                   // 新位置的布局坐标（已无动画）
      var dx = Math.round(rec[1] - r.left), dy = Math.round(rec[2] - r.top);
      if (!dx && !dy) return;
      try {
        var a = k.animate(
          [{ transform: "translate(" + dx + "px," + dy + "px)" }, { transform: "none" }],
          { duration: 620, easing: "cubic-bezier(.25,.46,.45,.94)" });
        k.__flip = a;
        a.onfinish = function () { if (k.__flip === a) k.__flip = null; };
        a.oncancel = function () { if (k.__flip === a) k.__flip = null; };
      } catch (e3) { diag("L5649", e3); }
    });
  }

  /* 和 attInsertPointAt 同一套「阅读顺序」判定，只是没有正在拖的元素 */
  function extInsertPointAt(x, y) {
    var el = null;
    try { el = document.elementFromPoint(x, y); } catch (e) { diag("L5656", e); }
    var noteEl = el && el.closest ? el.closest(".note") : null;
    if (!noteEl) return null;
    var box = attBoxOf(noteEl, true);
    if (!box) return null;
    var lay = hitLayout(noteEl, box, null);
    var kids = lay.kids;
    // 只有指针真的压在附件那一排上，才按格子插；落在标题/正文/卡片空白处一律追加到末尾。
    var idx = hitPickIndex(box, kids, lay.rows, x, y, false,
      hitIndexIn(box, _extSlot, kids),
      (noteEl.getAttribute("data-id") || "") + "|e");
    return { noteEl: noteEl, box: box, ref: kids[idx] || null, idx: idx };
  }

  function showDropPreview() {
    if (_dropPreviewEl || !wrapEl) return;
    var d = document.createElement("div");
    d.id = "droppreview";
    d.innerHTML = '<div class="npthumb"></div><div class="nplines"><i></i><i></i></div>';
    document.body.appendChild(d);
    var wr = wrapEl.getBoundingClientRect();
    d.style.left = (wr.left + 31) + "px";
    d.style.top = (wr.top + 6) + "px";
    d.style.width = Math.max(140, wr.width - 31 - 16) + "px";
    _dropPreviewEl = d;
  }

  function updateDropUi(x, y) {
    // 指针在输入框上：框里长出占位（松手 = 新建一条待办）
    if (composerAreaEl) {
      var cr = composerAreaEl.getBoundingClientRect();
      if (x >= cr.left && x <= cr.right && y >= cr.top && y <= cr.bottom) {
        removeExtSlot(true);
        hideDropPreview();
        clearDropTargetCard();
        _extNote = null;
        _extNoteId = "";
        showComposerDrop(_dragFileCount, _dragKind);
        return;
      }
    }
    hideComposerDrop(false);

    /* 文字/链接：只在卡片上打高亮，不往附件行里插虚线格
       （虚线格是"传文件"的语义，插了反而误导，还会在卡片里留下空附件区） */
    if (_dragKind === "text") {
      var tel = null;
      try { tel = document.elementFromPoint(x, y); } catch (e5) { diag("L5703", e5); }
      var tcard = tel && tel.closest ? tel.closest(".note") : null;
      removeExtSlot(true);
      _extNote = null;
      _extNoteId = "";
      if (tcard) {
        hideDropPreview();
        _extNote = tcard;
        _extNoteId = tcard.getAttribute("data-id") || "";
        if (_dropTargetEl !== tcard) {
          clearDropTargetCard();
          _dropTargetEl = tcard;
          tcard.classList.add("drop-target");
        }
        return;
      }
      clearDropTargetCard();
      if (!wrapEl) return;
      var twr = wrapEl.getBoundingClientRect();
      if (x >= twr.left && x <= twr.right && y >= twr.top - 46 && y <= twr.bottom) showDropPreview();
      else hideDropPreview();
      return;
    }

    var hit = extInsertPointAt(x, y);
    if (hit) {
      hideDropPreview();
      _extNote = hit.noteEl;
      _extNoteId = hit.noteEl.getAttribute("data-id") || "";
      if (_dropTargetEl !== hit.noteEl) {
        clearDropTargetCard();
        _dropTargetEl = hit.noteEl;
        hit.noteEl.classList.add("drop-target");
      }
      extPlaceSlots(hit.box, hit.ref, _dragFileCount);
      // 外部文件拖到靠下的卡片：同样把最后一格占位滚进视口，松手落点才可见。
      if (_extSlots.length && revealAttSlot(_extSlots[_extSlots.length - 1]) && !_attRevealRaf) {
        _attRevealRaf = requestAnimationFrame(function () {
          _attRevealRaf = 0;
          dropRefresh();
        });
      }
      return;
    }
    // 空白 / 输入框：这次松手会新建一条
    removeExtSlot(true);
    clearDropTargetCard();
    _extNote = null;
    _extNoteId = "";
    if (!wrapEl) return;
    var wr = wrapEl.getBoundingClientRect();
    // 列表区 + 输入框（列表上方 46px）都算「新建」
    if (x >= wr.left && x <= wr.right && y >= wr.top - 46 && y <= wr.bottom) showDropPreview();
    else hideDropPreview();
  }

  var _dropWatchTimer = 0;
  function clearDropWatch() {
    if (_dropWatchTimer) { clearTimeout(_dropWatchTimer); _dropWatchTimer = 0; }
  }
  function armDropWatch() {
    clearDropWatch();
    _dropWatchTimer = setTimeout(function () {
      _dropWatchTimer = 0;
      cleanupDropUi();
    }, 3500);
  }
  function cleanupDropUi() { _dragHintShown = false; clearDropWatch(); extEnd(true); }

  // 拖拽时 dragover 是 60~120Hz，重活（elementFromPoint + FLIP）必须每帧最多一次
  var _dragPt = null, _dragRaf = 0;
  var _dropApplied = false, _dropAX = -9999, _dropAY = -9999;
  var _dropDoneAt = 0, _lastTypesLogged = "";
  /* 边缘自动滚了一帧之后：内容动了、指针没动，落点必须重算 */
  function dropRefresh() {
    if (!_dragPt) return;
    updateDropUi(_dragPt.x, _dragPt.y);
    _dropAX = _dragPt.x; _dropAY = _dragPt.y; _dropApplied = true;
  }
  document.addEventListener("dragover", function (e) {
    // 刚松手后的几百毫秒里原生层还会补发 dragover，别让预览又长回来
    if (_dropDoneAt && Date.now() - _dropDoneAt < 1500) return;
    if (dragIsInternal() || dragIsTextInternal()) return;
    if (!dragIsSupported(e.dataTransfer)) {
      // 诊断：把陌生拖拽的 types 记进 bridge.log，用来查微信卡片这类拖不进来的来源
      try {
        var ty = (e.dataTransfer && e.dataTransfer.types)
          ? Array.prototype.slice.call(e.dataTransfer.types).join(",") : "none";
        if (ty !== _lastTypesLogged) { _lastTypesLogged = ty; send("droptypes|" + ty); }
      } catch (eT) { diag("L5785", eT); }
      return;
    }
    e.preventDefault();
    // 明确要副本：不写这一句，某些来源（Word/微信文字）会按 move 处理，原文就被拿走了
    try { e.dataTransfer.dropEffect = "copy"; } catch (eD) { diag("L5790", eD); }
    _lastDragOverAt = Date.now();
    _dragKind = dragHasFiles(e.dataTransfer) ? "file" : "text";
    try {
      var its = e.dataTransfer.items;
      if (_dragKind === "file" && its && its.length) {
        // 文件数只能数 kind === "file" 的项：微信 / 浏览器在文件之外还会挂
        // text/plain、text/uri-list 之类的 string 项（实测拖 1 个 MD 变 3 项、
        // 拖 2 张图变 4 项），拿 items.length 当文件数会让预览块凭空多出来。
        var nfile = 0;
        for (var ii = 0; ii < its.length; ii++) {
          try { if (its[ii] && its[ii].kind === "file") nfile++; } catch (eK) { diag("L5801", eK); }
        }
        if (nfile > 0) _dragFileCount = nfile;
        else if (e.dataTransfer.files && e.dataTransfer.files.length) _dragFileCount = e.dataTransfer.files.length;
        else _dragFileCount = its.length;   // kind 取不到时保持旧行为
      } else if (_dragKind === "file" && e.dataTransfer.files && e.dataTransfer.files.length) {
        _dragFileCount = e.dataTransfer.files.length;
      } else {
        _dragFileCount = 1;
      }
    } catch (e12) { diag("L5811", e12); }
    // 拖进来的如果是文件，先在拖动阶段就说一句：大聊天记录（几百 MB）松手后
    // 系统要等微信把数据吐完，中间界面会静默几十秒到几分钟，不说一句像死机。
    try {
      if (_dragKind === "file" && !_dragHintShown) {
        _dragHintShown = true;
        progShow("① 正在接收文件", "松开鼠标后开始导入", null);
      }
    } catch (eH2) { diag("L5819", eH2); }
    extBegin();
    _dragPt = { x: e.clientX, y: e.clientY };
    // 拖到列表上下沿就自己滚（不然这一屏以外的待办根本放不进去）
    edgeDragStart(dropRefresh, e.clientX, e.clientY);
    if (_dragRaf) return;
    _dragRaf = requestAnimationFrame(function () {
      _dragRaf = 0;
      if (!_dragPt) return;
      // 刚松手：这一帧是 drop 之前排进来的，别再摆一遍预览（否则清洗完的占位槽又长回来）
      if (_dropDoneAt && Date.now() - _dropDoneAt < 1500) return;
      // 已经摆好预览、指针又几乎没动：没必要每帧再跑一遍 elementFromPoint + 一排 rect。
      var mdx = _dragPt.x - _dropAX, mdy = _dragPt.y - _dropAY;
      if (_dropApplied && mdx * mdx + mdy * mdy < 6) { armDropWatch(); return; }
      updateDropUi(_dragPt.x, _dragPt.y);
      _dropAX = _dragPt.x; _dropAY = _dragPt.y; _dropApplied = true;
      armDropWatch();
    });
  }, true);

  document.addEventListener("dragleave", function (e) {
    if (!dragIsSupported(e.dataTransfer)) return;
    if (!e.relatedTarget) cleanupDropUi();
  }, true);

  document.addEventListener("dragend", function () { window.__ourDragActive = false; cleanupDropUi(); }, true);
  window.addEventListener("blur", cleanupDropUi);

  // 双保险：即使 C# 热区因为系统层级问题没盖住，也不允许缩略图变成浏览器原生图片拖拽。
  // 否则 Chrome 会把 img 的缓存文件当成“新拖入文件”，名字会变成 ico_xxx.png。
  document.addEventListener("dragstart", function (e) {
    window.__ourDragActive = true;
    window.__ourDragAt = Date.now();
    var t = e.target;
    if (t && t.closest && (t.closest(".att") || t.closest(".atts"))) {
      e.preventDefault();
      e.stopPropagation();
      return;
    }
    // 本页里选中的文字被拖出去：打上时间戳，2.5 秒内拖回本页不当作"外部拖入"
    try {
      var sel = document.getSelection();
      if (sel && String(sel).trim().length) window.__internalTextDragAt = Date.now();
    } catch (e13) { diag("L5862", e13); }
  }, true);

  /* ---------- 拖入的文件：分片上传（没有单文件上限） ----------
     浏览器不给本地路径，大文件也不能整块 base64。这里按 2MB 切片顺序送到 C#，
     C# 收到哪片写哪片，收完再搬进 blobs 建附件。
     上传卡就长在刚才那个虚线占位槽的位置：进度环 → 完成 → 失败，全在原地表达。 */
  var UP_CHUNK = 8 * 1024 * 1024;   // 8MB：微信聊天记录动辄几百 MB，2MB 一片要几百次往返
  /* 源文件读不出来时的判据（微信还在下载 / 文件被别的程序占着）：
     · 连续 UP_STALL_MS 没有一片读成功 → 进度卡换成横扫条 + 「等待源文件」；
     · 连续 UP_CANCEL_MS → 卡片可点，点一下取消这一批；
     · 空片/读错误分别重试 UP_EMPTY_RETRY / UP_READ_RETRY 次（各约 1~2 分钟）。 */
  var UP_STALL_MS = 3000;
  var UP_CANCEL_MS = 30000;
  var UP_EMPTY_RETRY = 240;
  var UP_READ_RETRY = 20;
  var RING_R = 15;
  var RING_C = 2 * Math.PI * RING_R;
  var _uploads = {};          // token → { tile, name, size, done }
  var _shelf = null;          // 新建笔记时用的悬浮架（还没有卡片可挂）

  function upTile(name) {
    var t = document.createElement("div");
    t.className = "att att-up";
    t.innerHTML =
      '<div class="thumbbox">' +
        '<svg class="upring" viewBox="0 0 36 36">' +
          '<circle class="bg" cx="18" cy="18" r="' + RING_R + '"></circle>' +
          '<circle class="fg" cx="18" cy="18" r="' + RING_R + '" ' +
            'stroke-dasharray="' + RING_C.toFixed(2) + '" stroke-dashoffset="' + RING_C.toFixed(2) + '"></circle>' +
        '</svg>' +
        '<span class="pc">0%</span>' +
      '</div>' +
      '<div class="nm"><span class="bn">' + esc(name) + '</span></div>';
    return t;
  }

  function upProgress(token, p) {
    var st = _uploads[token];
    if (!st || st.done) return;
    st.prog = p;
    var fg = st.tile.querySelector(".fg");
    var pc = st.tile.querySelector(".pc");
    if (fg) fg.setAttribute("stroke-dashoffset", (RING_C * (1 - p)).toFixed(2));
    if (pc) pc.textContent = Math.min(99, Math.round(p * 100)) + "%";
    try { progUpdateUploads(); } catch (e) { diag("L5907", e); }
  }

  /* 汇总所有分片的真实字节数 → 进度条上的百分比 */
  function progUpdateUploads() {
    var total = 0, done = 0, cur = "", idleMax = 0;
    var now = Date.now();
    for (var k in _uploads) {
      var u = _uploads[k];
      if (!u) continue;
      total += u.size || 0;
      done += (u.size || 0) * (u.done ? 1 : (u.prog || 0));
      if (!u.done) {
        cur = u.name || cur;
        var idle = now - (u.lastAt || now);
        if (idle > idleMax) idleMax = idle;
      }
    }
    if (!total) return;
    /* 真实字节迟迟不动 = 源文件读不出来（微信还在下载 / 被其它程序占着）。
       以前这里一直显示「0 MB / 128 MB」+ 一条 0% 的死条，看上去就是卡死。
       现在换成横扫条 + 说明 + 已等秒数，30 秒后卡片可点取消。 */
    if (idleMax >= UP_STALL_MS) {
      if (_progEl) _progEl.__cancelable = idleMax >= UP_CANCEL_MS;
      progShow("等待源文件…",
        fmtMB(done) + " / " + fmtMB(total) + (cur ? ("   " + cur) : "") +
        "   已等 " + Math.round(idleMax / 1000) + " 秒" +
        (idleMax >= UP_CANCEL_MS ? "（点这里取消）" : "（可能还在下载）"), null);
      return;
    }
    if (_progEl) _progEl.__cancelable = false;
    var pct = done / total * 100;
    progShow("② 正在传输",
      fmtMB(done) + " / " + fmtMB(total) + (cur ? ("   " + cur) : ""), pct);
  }

  /* 只要还有没传完的，就每秒刷一次进度卡：卡住的也能自己变成「等待源文件」。 */
  var _upWatchTimer = 0;
  function ensureUpWatch() {
    if (_upWatchTimer) return;
    _upWatchTimer = setInterval(function () {
      var any = false;
      for (var k in _uploads) { if (_uploads[k] && !_uploads[k].done) { any = true; break; } }
      if (!any) { clearInterval(_upWatchTimer); _upWatchTimer = 0; return; }
      try { progUpdateUploads(); } catch (e) { diag("L5951", e); }
    }, 1000);
  }

  /* 取消这一批还没传完的：告诉 C# 删临时文件，占位块标失败、卡片收起。 */
  function cancelUploads(why) {
    var any = false;
    for (var k in _uploads) { if (_uploads[k] && !_uploads[k].done) { any = true; break; } }
    if (!any) return;
    _upCanceled = true;             // 先立旗：upFinish 收尾时才不会报「已保存」
    for (var k2 in _uploads) {
      var u = _uploads[k2];
      if (!u || u.done) continue;
      try { send("upcancel|" + k2); } catch (e) { diag("L5964", e); }
      upFinish(k2, false, why || "已取消上传");
    }
    try { progHide(200); } catch (e2) { diag("L5967", e2); }
  }

  function shelfAdd(tiles) {
    if (!_shelf) {
      _shelf = document.createElement("div");
      _shelf.id = "upshelf";
      document.body.appendChild(_shelf);
      var wr = wrapEl ? wrapEl.getBoundingClientRect() : null;
      if (wr) {
        _shelf.style.left = (wr.left + 31) + "px";
        _shelf.style.top = (wr.top + 6) + "px";
        _shelf.style.width = Math.max(140, wr.width - 31 - 16) + "px";
      }
    }
    tiles.forEach(function (t) { _shelf.appendChild(t); });
  }

  function shelfIdle() {
    if (!_shelf) return;
    for (var k in _uploads) { if (!_uploads[k].done) return; }
    try { if (_shelf.parentNode) _shelf.parentNode.removeChild(_shelf); } catch (e) { diag("L5988", e); }
    _shelf = null;
  }

  function upFinish(token, ok, why) {
    var st = _uploads[token];
    if (!st || st.done) return;
    st.done = true;
    st.tile.classList.add(ok ? "ok" : "bad");
    var pc = st.tile.querySelector(".pc");
    if (pc) pc.textContent = ok ? "✓" : "!";
    if (!ok) {
      st.tile.title = why || "复制失败";
      // 「已取消上传」不算失败：不弹那声「复制失败：…」，否则取消一下像出错了
      if (!(why && why.indexOf("已取消") === 0)) showHint("复制失败：" + (why || st.name), 3600);
      // 失败的块点一下就撤掉，不留在列表里碍眼
      st.tile.addEventListener("click", function () {
        try { if (st.tile.parentNode) st.tile.parentNode.removeChild(st.tile); } catch (e) { diag("L6005", e); }
        delete _uploads[token];
        shelfIdle();
      });
    }
    shelfIdle();
    _upFinished++;
    if (_upCount > 0 && _upFinished >= _upCount) {
      var batchN = _upCount, isChat = _upChatZip, canceled = _upCanceled, wasDraft = _upDraft;
      _upCount = 0; _upFinished = 0; _upChatZip = false; _upCanceled = false; _upDraft = false;
      if (canceled) {
        // 整批被用户取消：别再报「已保存」，直接收卡片
        progHide(120);
        return;
      }
      if (isChat) {
        // 微信聊天记录包：C# 拿到文件后开始解压拆条，会在这条提示上按真实条数回报，
        // 拆完自己发 progStage(0) 收掉（见 Bridge.UpBatchStep）。这里只管先把话说明白。
        progShow("③ 正在解压并建立待办", "正在解析聊天记录…", null);
      } else if (wasDraft) {
        // 加进输入框的这批：文件已在草稿目录，Enter 才会建待办
        progShow("已加入输入框", batchN > 1 ? ("共 " + batchN + " 个附件 · Enter 新建") : "附件已占位 · Enter 新建", 100);
        progHide(700);
      } else {
        // 普通文件：传完这一步就已经落盘、挂成附件了，没有解压环节。
        // 以前这里挂「③ 正在解压并建立待办 共 N 个文件」之后就再没人收，
        // 提示会一直赖在底部（2026-11-19 用户反馈）。
        progShow("已保存", batchN > 1 ? ("共 " + batchN + " 个附件") : "附件已加入", 100);
        progHide(800);
      }
    }
  }

  function startUpload(file, targetId, tile) {
    var token = "u" + Date.now().toString(36) + Math.random().toString(36).slice(2, 8);
    // 微信「多选消息 → 拖出」生成的是 聊天记录_20261119_110916.zip（C# 的 WeChatRecord.NameRx 同一套规则）。
    // 只有这类包才需要「正在解压并建立待办」那句话，别的文件传完就结束了。
    try { if (/^聊天记录[_-]?\d{8}[_-]\d{6}\.zip$/i.test(String(file.name || ""))) _upChatZip = true; } catch (e0) { diag("L6038", e0); }
    _uploads[token] = { tile: tile, name: file.name, size: file.size, done: false, lastAt: Date.now() };
    var name = String(file.name || "file").replace(/[|\r\n]/g, "_");
    send("upbegin|" + token + "|" + targetId + "|" + name + "|" + file.size);

    var off = 0, emptyTry = 0, errTry = 0;
    function step() {
      var st = _uploads[token];
      if (!st || st.done) return;
      if (off >= file.size) {                 // 空文件也要走一趟，否则永远不落盘
        send("upend|" + token);
        upProgress(token, 1);
        var pc = st.tile.querySelector(".pc");
        if (pc) pc.textContent = "…";
        return;
      }
      var end = Math.min(off + UP_CHUNK, file.size);
      var fr = new FileReader();
      fr.onload = function () {
        var s = String(fr.result || "");
        var k = s.indexOf(",");
        var payload = k >= 0 ? s.slice(k + 1) : "";
        /* 源文件还没写完时读回来是空串。绝不能推进 off —— 否则缺字节的文件会被
           当成完整附件落盘（C# 的总字节校验也会对不上）。原地等，等微信写完再读。 */
        if (!payload && end > off) {
          if (emptyTry++ < UP_EMPTY_RETRY) { setTimeout(step, 500); return; }
          try { send("upcancel|" + token); } catch (e2) { diag("L6064", e2); }
          upFinish(token, false, "源文件读不出内容（可能还在下载）");
          return;
        }
        emptyTry = 0;
        errTry = 0;
        send("upchunk|" + token + "|" + payload);
        off = end;
        st.lastAt = Date.now();
        upProgress(token, off / Math.max(1, file.size));
        setTimeout(step, 0);
      };
      fr.onerror = function () {
        /* 微信/网盘还在写文件时单片读取会直接报错：先重试一段时间，
           别一秒就把「还在下载」判成「复制失败」。 */
        if (errTry++ < UP_READ_RETRY) { setTimeout(step, 600); return; }
        try { send("upcancel|" + token); } catch (e2) { diag("L6080", e2); }
        upFinish(token, false, "文件读取失败（可能还在下载/被占用）");
      };
      try { fr.readAsDataURL(file.slice(off, end)); }
      catch (err) {
        if (errTry++ < UP_READ_RETRY) { setTimeout(step, 600); return; }
        try { send("upcancel|" + token); } catch (e3) { diag("L6086", e3); }
        upFinish(token, false, "文件读取失败（可能还在下载/被占用）");
      }
    }
    step();
    ensureUpWatch();
  }

  document.addEventListener("drop", function (e) {
    e.preventDefault();
    // 告诉来源这是「复制」，源端就不会把原文删掉
    try { e.dataTransfer.dropEffect = "copy"; } catch (eC) { diag("L6097", eC); }
    window.__ourDragActive = false;
    _dropDoneAt = Date.now();
    var dt = e.dataTransfer;
    if (!dt) return;
    // C# 的系统拖拽还没结束（__sysDrag=1）：落回页面的就是自己的附件，一律不收。
    // 旧做法只靠 __internalDragAt 的 2.5 秒窗口，拖出去停一会儿再拖回来就挡不住了。
    try { if (window.__sysDrag) return; } catch (eS) { diag("L6104", eS); }
    // 自己拖出去的附件又被拖回来：忽略，否则会复制出一份新笔记
    try {
      if (dt.types && Array.prototype.indexOf.call(dt.types, "TempNotesInternal") >= 0) return;
    } catch (e9) { diag("L6108", e9); }
    // Chromium 经常不透出自定义格式，用发起拖拽前打的时间戳兜底
    try {
      if (window.__internalDragAt && (Date.now() - window.__internalDragAt) < 2500) return;
    } catch (e10) { diag("L6112", e10); }
    if (dragIsTextInternal()) return;

    // 落点决定去哪：卡片上 → 加到那条笔记；输入框/空白 → 新建一条。
    // 以预览空槽所在的卡片为准（松手瞬间指针可能正好压在占位块上）。
    var target = "";
    try {
      if (_extNoteId) target = _extNoteId;
      else {
        var el = document.elementFromPoint(e.clientX, e.clientY);
        var card = el && el.closest ? el.closest(".note") : null;
        if (card) target = card.getAttribute("data-id") || "";
      }
    } catch (err) { diag("L6125", err); }

    // 落在输入框里：不建待办，先摆成占位（文件、文字都等 Enter 才提交）
    var dropInComposer = false;
    try {
      if (composerAreaEl) {
        var _caR = composerAreaEl.getBoundingClientRect();
        dropInComposer = e.clientX >= _caR.left && e.clientX <= _caR.right &&
                         e.clientY >= _caR.top && e.clientY <= _caR.bottom;
      }
    } catch (eCA) { diag("L0", eCA); }

    var files = [];
    // 微信聊天记录这类「虚拟文件」在取 dt.files 时，系统要等来源程序把几百 MB 吐完，
    // 这一步会把主线程卡住几十秒到几分钟，期间界面毫无反应。
    // 先把提示画出来，让用户知道松手已经被接收了。
    try {
      if (dt.types && Array.prototype.indexOf.call(dt.types, "Files") >= 0) {
        progShow("① 正在接收文件", "系统正在把文件交给随记…", null);
      }
    } catch (eH) { diag("L6135", eH); }
    try { files = Array.prototype.slice.call(dt.files || []); } catch (e14) { diag("L6136", e14); }

    /* ---------- 拖进来的是文字 / 链接（没有文件） ---------- */
    if (!files.length) {
      progHide(0);                       // 不是文件：进度条立刻收掉，走原来的文字/链接逻辑
      var text = extractDropText(dt);
      cleanupDropUi();
      if (!text) {
        try { send("dropempty|" + (dt.types ? Array.prototype.slice.call(dt.types).join(",") : "none")); } catch (e15) { diag("L6144", e15); }
        return;
      }
      // 落在输入框：追加到草稿文字（和打字一样），不新建卡片
      if (dropInComposer && !target) { draftAppendText(text); return; }
      if (target) {
        // 落在某条待办上：追加到那条的正文后面（换行分隔）
        var tn = find(target);
        if (tn) {
          var nt = (tn.text ? tn.text.replace(/\s+$/, "") + "\n" : "") + text;
          tn.text = nt;
          _dropFlashId = target;
          send("update|" + target + "|" + encodeURIComponent(nt));
          render();                       // 先本地落一遍，C# 回推再校正
        }
      } else {
        // 落在输入框 / 空白：新建一条待办，走和按 Enter 同一套动画
        var cbox = document.querySelector(".composer-box");
        var cr = cbox ? cbox.getBoundingClientRect() : null;
        _addPending = cr ? { top: cr.top, left: cr.left, w: cr.width } : true;
        _dropNewPending = true;           // 新卡回来时滚到顶部 + 闪一下
        send("add|" + encodeURIComponent(text));
      }
      return;
    }
    // 落在输入框：文件进草稿占位，等 Enter 一起建
    if (dropInComposer && !target) {
      cleanupDropUi();
      draftAddFiles(files);
      return;
    }
    var box = _extSlot && _extSlot.parentNode ? _extSlot.parentNode : null;
    if (!box && _extNote) box = attBoxOf(_extNote, true);
    var wasEmpty = box ? !box.querySelector(".att") : false;

    // 输入框里松手：先把框内占位收掉（瞬时），悬浮进度卡的位置才不会偏 66px
    hideComposerDrop(true);

    var tiles = files.map(function (f) { return upTile(f.name); });
    if (box) {
      var ref = _extSlot;
      for (var i = 0; i < tiles.length; i++) box.insertBefore(tiles[i], ref);
      if (wasEmpty) attBoxGrow(box);          // 空附件区从 0 高度长出来
    } else {
      shelfAdd(tiles);                        // 新建：先挂在列表顶部的悬浮架上
    }

    // 虚线占位撤掉（上传卡已经占住了这个位置，容器不会塌）
    cleanupDropUi();

    if (!target) _dropNewPending = true;      // 新卡片 → 回到顶部 + 高亮
    else _dropFlashId = target;

    // 先说这一批有几个：C# 收齐之前不重渲染，否则同批没传完的卡片会被冲掉
    var _bt = 0;
    for (var bi = 0; bi < files.length; bi++) _bt += (files[bi].size || 0);
    _upCount = files.length; _upFinished = 0; _upChatZip = false;
    progShow("② 正在传输", "0 MB / " + fmtMB(_bt), 0);
    try { send("upbatch|" + files.length); } catch (e11) { diag("L6194", e11); }
    for (var j = 0; j < files.length; j++) startUpload(files[j], target, tiles[j]);
  });
})();


