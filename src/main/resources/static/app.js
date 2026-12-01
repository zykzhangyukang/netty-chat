(function () {
  'use strict';

  var $ = function (id) { return document.getElementById(id); };
  var S = {
    token: sessionStorage.getItem('token'), me: null, ws: null, retry: 0, pingTimer: null, closing: false,
    convs: {}, cur: null, msgs: {}, reads: {}, hasMore: {}, users: [], tab: 'convs',
    pending: {}, reply: null, loaded: {}, reported: {}, readMembers: {}, ready: false
    , members: {}
  };
  var RECALL_MS = 2 * 60 * 1000;
  var preInitEvents = [];

  // ---------- 小工具 ----------
  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) { e.className = cls; }
    if (text != null) { e.textContent = text; }
    return e;
  }
  function toast(text) {
    var t = $('toast');
    t.textContent = text; t.classList.remove('hidden');
    clearTimeout(toast.timer);
    toast.timer = setTimeout(function () { t.classList.add('hidden'); }, 3000);
  }
  function fmtTime(ts) {
    var d = new Date(ts), n = new Date();
    var hm = ('0' + d.getHours()).slice(-2) + ':' + ('0' + d.getMinutes()).slice(-2);
    if (d.toDateString() === n.toDateString()) { return hm; }
    return (d.getMonth() + 1) + '/' + d.getDate() + ' ' + hm;
  }
  function colorOf(s) {
    var h = 0;
    for (var i = 0; i < s.length; i++) { h = (h * 31 + s.charCodeAt(i)) % 360; }
    return 'hsl(' + h + ',45%,38%)';
  }
  function avatar(name, cls) {
    var a = el('div', 'avatar' + (cls ? ' ' + cls : ''), (name || '?').charAt(0).toUpperCase());
    a.style.background = colorOf(name || '?');
    return a;
  }
  function uuid() {
    var b = new Uint8Array(16);
    (window.crypto || window.msCrypto).getRandomValues(b);
    return Array.prototype.map.call(b, function (x) { return ('0' + x.toString(16)).slice(-2); }).join('');
  }
  function fileUrl(id) { return '/api/files/' + id + '?token=' + encodeURIComponent(S.token); }

  // ---------- 登录 ----------
  function show(view) {
    $('login').classList.toggle('hidden', view !== 'login');
    $('app').classList.toggle('hidden', view !== 'app');
  }
  $('loginForm').addEventListener('submit', function (e) {
    e.preventDefault();
    $('loginError').textContent = '';
    fetch('/api/login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: $('username').value.trim(), password: $('password').value })
    }).then(function (r) { return r.json().then(function (j) { return { ok: r.ok, j: j }; }); })
      .then(function (res) {
        if (!res.ok) { $('loginError').textContent = res.j.error || '登录失败'; return; }
        S.token = res.j.token; sessionStorage.setItem('token', S.token);
        $('password').value = '';
        start();
      }).catch(function () { $('loginError').textContent = '无法连接服务器'; });
  });
  $('logoutBtn').addEventListener('click', function () {
    fetch('/api/logout', { method: 'POST', headers: { Authorization: 'Bearer ' + S.token } });
    logout();
  });
  function logout() {
    S.closing = true;
    S.ready = false;
    if (S.ws) { S.ws.close(); }
    clearInterval(S.pingTimer);
    clearTimeout(searchTimer);
    clearReadTimers();
    Object.keys(S.pending).forEach(function (key) { clearTimeout(S.pending[key].timer); });
    clearSyncing();
    clearRetryTimers();
    sessionStorage.removeItem('token');
    sessionStorage.removeItem('curConv');
    S.token = null; S.me = null; S.cur = null; S.pending = {}; S.reply = null;
    S.convs = {}; S.msgs = {}; S.reads = {}; S.readMembers = {}; S.loaded = {}; S.hasMore = {}; S.vh = {};
    S.reported = {}; S.members = {}; syncing = {};
    preInitEvents = [];
    document.title = 'Netty Chat';
    S.card = null; S.q = ''; S.rawQ = ''; $('search').value = '';
    S.sr = { kw: '', msgs: [], hasMore: false, loading: false, more: false };
    S.jump = null;
    $('app').classList.remove('in-chat'); $('app').classList.remove('in-card');
    $('composer').classList.add('hidden');
    show('login');
  }

  // ---------- 连接 ----------
  function start() {
    S.closing = false; S.retry = 0;
    show('app');
    connect();
  }
  function setState(on) {
    var s = $('connState');
    s.textContent = on ? '在线' : '连接断开,重连中...';
    s.className = 'state ' + (on ? 'on' : 'off');
  }
  function connect() {
    S.ready = false;
    preInitEvents = [];
    var proto = location.protocol === 'https:' ? 'wss://' : 'ws://';
    var ws = new WebSocket(proto + location.host + '/ws?token=' + encodeURIComponent(S.token));
    S.ws = ws;
    ws.onopen = function () {
      S.retry = 0; setState(true);
      clearInterval(S.pingTimer);
      S.pingTimer = setInterval(function () { send({ type: 'ping' }); }, 25000);
    };
    ws.onmessage = function (e) {
      if (S.ws !== ws) { return; }
      var m;
      try { m = JSON.parse(e.data); } catch (x) { return; }
      handle(m);
    };
    ws.onclose = function () {
      if (S.ws !== ws) { return; }
      setState(false); clearInterval(S.pingTimer);
      if (S.closing || !S.token) { return; }
      var delay = Math.min(15000, 1000 * Math.pow(2, S.retry++));
      setTimeout(function () {
        if (S.closing || !S.token) { return; }
        // 握手被 401 拒绝时浏览器读不到状态码,先探测 token 是否仍有效
        fetch('/api/files/0?token=' + encodeURIComponent(S.token)).then(function (r) {
          if (r.status === 401) { toast('登录已失效,请重新登录'); logout(); } else { connect(); }
        }).catch(function () { connect(); });
      }, delay);
    };
  }
  function send(obj) {
    if (S.ws && S.ws.readyState === 1) { S.ws.send(JSON.stringify(obj)); return true; }
    return false;
  }

  // ---------- 协议分发 ----------
  function handle(m) {
    if (!S.ready && m.type !== 'init' && (m.type === 'msg' || m.type === 'conv'
        || m.type === 'conv_removed' || m.type === 'msg_op' || m.type === 'receipt')) {
      preInitEvents.push(m);
      return;
    }
    switch (m.type) {
      case 'init': onInit(m); break;
      case 'msg': onMsg(m.msg); break;
      case 'msg_op': onMsgOp(m); break;
      case 'ack': onAck(m); break;
      case 'receipt': onReceipt(m); break;
      case 'history': onHistory(m, false); break;
      case 'sync': onHistory(m, true); break;
      case 'conv':
        if (m.preInit && S.convs[m.conv.id] && m.conv.maxSeq <= S.convs[m.conv.id].maxSeq) {
          var current = S.convs[m.conv.id];
          if ((m.conv.settingsVersion || 0) <= (current.settingsVersion || 0)) { break; }
          current.muted = m.conv.muted;
          current.pinned = m.conv.pinned;
          current.settingsVersion = m.conv.settingsVersion;
          renderList(); updateTitle();
          break;
        }
        upsertConv(m.conv);
        if (m.reads) { replaceReads(m.conv.id, m.reads); }
        renderList(); onConvChanged(m.conv.id);
        if (S.cur === m.conv.id && m.reads) { renderMsgs(false); }
        break;
      case 'conv_removed': onConvRemoved(m.convId); break;
      case 'notice_history': showNoticeHistory(m); break;
      case 'group_members': S.members[m.convId] = m.members; if (S.cur === m.convId) { renderGroupPanel(); } break;
      case 'opened': if (S.convs[m.convId]) { openConv(m.convId); } break;
      case 'users': S.users = m.users; renderList(); renderPick(); renderInvite(); break;
      case 'typing': onTyping(m); break;
      case 'search': onSearch(m); break;
      case 'error': onError(m); break;
      default: break;
    }
  }
  function onError(m) {
    if (m.ref === 'auth') { toast(m.message); logout(); return; }
    if (m.code === 'rate_limited' && m.convId && m.ref === 'read') {
      var rejectedSeq = Number(m.seq);
      if (!S.convs[m.convId] || !rejectedSeq) { return; }
      if (S.reads[m.convId] && (S.reads[m.convId][S.me.id] || 0) >= rejectedSeq) { return; }
      S.reported[m.convId] = Math.min(S.reported[m.convId] || 0, rejectedSeq - 1);
      if (!readRetries[m.convId]) {
        readRetries[m.convId] = setTimeout(function () {
          delete readRetries[m.convId];
          var c = S.convs[m.convId];
          if (c) {
            var seq = Math.max(rejectedSeq, c.lastReadSeq);
            if (send({ type: 'read', convId: c.id, seq: seq })) {
              S.reported[m.convId] = Math.max(S.reported[m.convId] || 0, seq);
            }
          }
        }, 5500 + Math.random() * 1000);
      }
      return;
    }
    if (m.code === 'rate_limited' && m.convId && m.ref === 'history' && S.cur === m.convId) {
      var beforeSeq = Number(m.beforeSeq) || 0;
      if (S.jump && S.jump.convId === m.convId && S.jump.asked === beforeSeq) {
        S.jump.asked = 0;
      }
      var retryKey = m.convId + ':' + beforeSeq;
      if (!historyRetries[retryKey]) {
        historyRetries[retryKey] = setTimeout(function () {
          delete historyRetries[retryKey];
          var list = S.msgs[m.convId] || [];
          var first = list.filter(function (item) { return item.seq; })[0];
          if (S.cur === m.convId && (beforeSeq === 0
              ? !S.loaded[m.convId] : S.hasMore[m.convId] && first && first.seq === beforeSeq)) {
            send({ type: 'history', convId: m.convId, beforeSeq: beforeSeq });
          }
        }, 5500 + Math.random() * 1000);
      }
      return;
    }
    if (m.ref === 'search' && S.sr.request && m.requestId === S.sr.request.id) {
      S.sr.loading = false;
      S.sr.request = null;
      renderList();
    }
    if (m.ref === 'sync' && m.convId) {
      var state = syncing[m.convId];
      if (state) {
        if (m.code === 'rate_limited') {
          if (!state.timer) {
            state.timer = setTimeout(function () {
              delete syncing[m.convId];
              if (S.convs[m.convId]) { syncFrom(m.convId, syncCursor(m.convId)); }
            }, 5500 + Math.random() * 1000);
          }
          return;
        }
        clearTimeout(state.timer);
        delete syncing[m.convId];
      }
    }
    if (m.ref === 'send' && m.clientMsgId && S.pending[m.clientMsgId]) {
      S.pending[m.clientMsgId].failed = true; renderMsgs(false);
    }
    toast(m.message || '操作失败');
  }
  function onInit(m) {
    S.me = m.me;
    S.ready = true;
    loadDrafts();
    var a = $('meAvatar');
    a.textContent = m.me.name.charAt(0).toUpperCase(); a.style.background = colorOf(m.me.name);
    var convs = {};
    m.convs.forEach(function (c) { convs[c.id] = c; });
    var previousReported = S.reported;
    S.convs = convs; S.reported = {}; S.readMembers = {}; S.members = {};
    m.convs.forEach(function (c) { S.reported[c.id] = c.lastReadSeq; });
    Object.keys(S.pending).forEach(function (key) {
      if (!S.convs[S.pending[key].convId]) { clearTimeout(S.pending[key].timer); delete S.pending[key]; }
    });
    if (S.cur && !S.convs[S.cur]) {
      var removed = S.cur;
      clearReadTimers();
      S.cur = null; S.reply = null;
      exitSelect();
      delete S.msgs[removed]; delete S.loaded[removed]; delete S.hasMore[removed];
      delete S.vh[removed]; delete S.reads[removed];
      sessionStorage.removeItem('curConv');
      $('composer').classList.add('hidden');
      $('chatTitle').textContent = ''; $('chatSub').textContent = ''; $('msgs').textContent = '';
      $('infoBtn').classList.add('hidden');
      closeGroupPanel(); syncPane();
    }
    send({ type: 'users' });
    clearRetryTimers();
    clearSyncing();
    m.convs.forEach(function (c) {
      var seq = Math.min(previousReported[c.id] || 0, c.maxSeq, readableSeq(c.id));
      if (seq > c.lastReadSeq && send({ type: 'read', convId: c.id, seq: seq })) {
        S.reported[c.id] = seq;
        c.lastReadSeq = seq;
        c.unread = Math.max(0, c.maxSeq - seq);
      }
    });
    var queued = preInitEvents;
    preInitEvents = [];
    queued.forEach(function (event) {
      if (event.type === 'conv') { event.preInit = true; }
      handle(event);
    });
    if (S.jump) { S.jump.asked = 0; }
    renderList(); updateTitle();
    // 重连后补齐所有已加载会话在断线期间错过的消息(当前会话在下方单独处理)
    Object.keys(S.convs).forEach(function (k) {
      var cid = S.convs[k].id, l = S.msgs[cid];
      if (cid !== S.cur && S.loaded[cid] && l && l.length) {
        var cursor = syncCursor(cid);
        if (cursor < S.convs[k].maxSeq) { syncFrom(cid, cursor); }
      }
    });
    // 刷新后回到刷新前打开的会话
    if (!S.cur) {
      var saved = parseInt(sessionStorage.getItem('curConv'), 10);
      if (saved && S.convs[saved]) {
        openConv(saved);
        resumeSearch();
        resendPending();
        return;
      }
      if (saved) { sessionStorage.removeItem('curConv'); }
    }
    if (S.cur && S.convs[S.cur]) {
      // 重连后补齐断线期间的消息
      var list = S.msgs[S.cur];
      if (!S.loaded[S.cur]) { send({ type: 'history', convId: S.cur, beforeSeq: 0 }); }
      else if (list && list.length) { syncFrom(S.cur, syncCursor(S.cur)); }
      else { send({ type: 'history', convId: S.cur, beforeSeq: 0 }); }
      markRead(S.cur);
    }
    resumeSearch();
    if (S.jump) { tryJump(); }
    resendPending();
  }
  // ACK 不是消息确认;只从已收到的连续消息末尾补发,避免断线时跳过缺口。
  function syncCursor(convId) {
    var list = S.msgs[convId] || [], seen = {}, first = 0, earliestPending = 0;
    list.forEach(function (m) {
      if (!m.seq) { return; }
      if (S.pending[m.clientMsgId]) {
        if (!earliestPending || m.seq < earliestPending) { earliestPending = m.seq; }
        return;
      }
      seen[m.seq] = true;
      if (!first || m.seq < first) { first = m.seq; }
    });
    if (!first) { return 0; }
    if (earliestPending && earliestPending <= first) { first = earliestPending - 1; }
    while (seen[first + 1]) { first++; }
    return first;
  }
  function readableSeq(convId) {
    return S.loaded[convId] ? syncCursor(convId) : 0;
  }
  // 按序号补发某会话 afterSeq 之后的消息;同一会话同时只发一个请求
  var syncing = {};
  var readRetries = {}, historyRetries = {};
  function clearRetryTimers() {
    Object.keys(readRetries).forEach(function (id) { clearTimeout(readRetries[id]); });
    Object.keys(historyRetries).forEach(function (id) { clearTimeout(historyRetries[id]); });
    readRetries = {}; historyRetries = {};
  }
  function clearSyncing() {
    Object.keys(syncing).forEach(function (id) { clearTimeout(syncing[id].timer); });
    syncing = {};
  }
  function syncFrom(convId, afterSeq) {
    if (syncing[convId]) { return; }
    if (send({ type: 'sync', convId: convId, afterSeq: afterSeq })) { syncing[convId] = { timer: null }; }
  }
  function upsertConv(c) {
    var old = S.convs[c.id];
    if (old && (old.settingsVersion || 0) > (c.settingsVersion || 0)) {
      c.muted = old.muted; c.pinned = old.pinned; c.settingsVersion = old.settingsVersion;
    }
    // 本地游标可能比服务端推送的更新(刚上报还没回执),取较大值
    if (old && old.lastReadSeq > c.lastReadSeq) { c.lastReadSeq = old.lastReadSeq; }
    c.unread = Math.max(0, c.maxSeq - c.lastReadSeq);
    S.convs[c.id] = c;
  }

  // ---------- 消息合并 ----------
  function merge(convId, list) {
    var arr = S.msgs[convId] || (S.msgs[convId] = []);
    list.forEach(function (m) {
      var i;
      for (i = 0; i < arr.length; i++) {
        if (arr[i].seq === m.seq || (arr[i].clientMsgId === m.clientMsgId && arr[i].senderId === m.senderId)) { break; }
      }
      if (i < arr.length) { arr[i] = m; } else { arr.push(m); }
      delete S.pending[m.clientMsgId];
    });
    arr.sort(function (a, b) {
      if (!a.seq && !b.seq) { return a.createdAt - b.createdAt; }
      if (!a.seq) { return 1; }
      if (!b.seq) { return -1; }
      return a.seq - b.seq;
    });
  }
  function onMsg(m) {
    var c = S.convs[m.convId];
    if (!c) { return; }
    var atBottom = S.cur === m.convId && (vs.convId !== m.convId
      || $('msgs').scrollHeight - $('msgs').scrollTop - $('msgs').clientHeight < 80);
    var anchor = !atBottom && S.cur === m.convId && vs.top
      ? captureAnchor(c, S.msgs[m.convId] || []) : null;
    // 序号出现空洞(例如漏推)时先补齐,再追加
    var prev = S.loaded[m.convId] ? syncCursor(m.convId) : 0;
    if (S.loaded[m.convId] && m.seq > prev + 1) { syncFrom(m.convId, prev); }
    merge(m.convId, [m]);
    if (m.seq >= c.maxSeq) {
      c.last = m; c.lastMsgAt = m.createdAt;
    }
    c.maxSeq = Math.max(c.maxSeq, m.seq);
    var mine = m.senderId === S.me.id;
    if (mine) { c.lastReadSeq = Math.max(c.lastReadSeq, m.seq); }
    else if (m.msgType === 900 && c.lastReadSeq === m.seq - 1) { c.lastReadSeq = m.seq; }
    c.unread = Math.max(0, c.maxSeq - c.lastReadSeq);
    // 文本消息的 payload 带有 at / atAll,服务端记录与此一致
    if (!mine && c.convType === 2 && m.msgType === 1 && m.payload
        && (m.payload.atAll || (m.payload.at && m.payload.at.indexOf(S.me.id) >= 0))) {
      c.lastAtSeq = Math.max(c.lastAtSeq || 0, m.seq);
    }
    if (!mine && m.msgType !== 900) { notifyMsg(m, c); }
    if (S.typing[m.convId]) { clearTimeout(S.typing[m.convId].timer); delete S.typing[m.convId]; showTyping(); }
    if (S.cur === m.convId) { renderMsgs(atBottom, { anchor: anchor }); if (!document.hidden) { markRead(m.convId); } }
    renderList(); updateTitle();
  }
  function onAck(m) {
    var p = S.pending[m.clientMsgId];
    if (p) {
      p.seq = m.seq; p.createdAt = m.createdAt; p.acked = true; clearTimeout(p.timer);
      if (S.cur === m.convId) { renderMsgs(false); }
    }
  }
  function onMsgOp(m) {
    var msg = m.msg, arr = S.msgs[msg.convId];
    if (arr) {
      for (var i = 0; i < arr.length; i++) { if (arr[i].seq === msg.seq) { arr[i] = msg; } }
    }
    var c = S.convs[msg.convId];
    if (c && c.last && c.last.seq === msg.seq) { c.last = msg; }
    if (S.cur === msg.convId) { renderMsgs(false); }
    renderList();
  }
  function onReceipt(m) {
    if (S.readMembers[m.convId] && !S.readMembers[m.convId][m.userId]) { return; }
    var r = S.reads[m.convId] || (S.reads[m.convId] = {});
    r[m.userId] = Math.max(r[m.userId] || 0, m.seq);
    var c = S.convs[m.convId];
    if (m.userId === S.me.id && c) {
      // 自己的另一台设备已读:同步清除红点
      c.lastReadSeq = Math.max(c.lastReadSeq, m.seq);
      S.reported[m.convId] = Math.max(S.reported[m.convId] || 0, m.seq);
      if (readRetries[m.convId] && m.seq >= c.lastReadSeq) {
        clearTimeout(readRetries[m.convId]); delete readRetries[m.convId];
      }
      c.unread = Math.max(0, c.maxSeq - c.lastReadSeq);
      renderList(); updateTitle();
    }
    if (S.cur === m.convId) { renderMsgs(false); }
  }
  function replaceReads(convId, reads) {
    var prev = S.reads[convId] || {}, next = {}, members = {};
    Object.keys(reads).forEach(function (id) {
      members[id] = true;
      next[id] = Math.max(prev[id] || 0, reads[id]);
    });
    S.reads[convId] = next;
    S.readMembers[convId] = members;
  }
  function onHistory(m, isSync) {
    var retryKey = m.convId + ':' + (Number(m.beforeSeq) || 0);
    if (!isSync && historyRetries[retryKey]) {
      clearTimeout(historyRetries[retryKey]); delete historyRetries[retryKey];
    }
    var members = S.readMembers[m.convId], reads = m.reads;
    if (members) {
      var filtered = {};
      Object.keys(members).forEach(function (id) {
        filtered[id] = Math.max((S.reads[m.convId] || {})[id] || 0, reads[id] || 0);
      });
      reads = filtered;
    }
    replaceReads(m.convId, reads);
    var first = !S.loaded[m.convId];
    olderAt = 0;
    var box = $('msgs'), prevH = box.scrollHeight;
    // 合并前先记录视口锚点,前插更早消息后据此保持位置
    var pre = null, pc = S.convs[m.convId];
    if (S.cur === m.convId && pc && vs.convId === m.convId && vs.top) { pre = captureAnchor(pc, S.msgs[m.convId] || []); }
    var atBottom = S.cur === m.convId && (vs.convId !== m.convId
      || box.scrollHeight - box.scrollTop - box.clientHeight < 80);
    var oldList = S.msgs[m.convId] || [];
    var oldFirst = oldList.filter(function (item) { return item.seq; })[0];
    merge(m.convId, m.msgs);
    if (!isSync) {
      var newList = S.msgs[m.convId] || [];
      var newFirst = newList.filter(function (item) { return item.seq; })[0];
      var pageFirst = m.msgs.filter(function (item) { return item.seq; })[0];
      if ((pageFirst && newFirst && pageFirst.seq === newFirst.seq)
          || (!pageFirst && (Number(m.beforeSeq) || 0) > 0 && oldFirst
              && oldFirst.seq === Number(m.beforeSeq))) {
        S.hasMore[m.convId] = m.hasMore;
      }
    }
    S.loaded[m.convId] = true;
    if (isSync && m.hasMore && m.msgs.length) {
      if (syncing[m.convId]) { clearTimeout(syncing[m.convId].timer); }
      delete syncing[m.convId];
      syncFrom(m.convId, m.msgs[m.msgs.length - 1].seq);
    } else if (isSync) {
      if (syncing[m.convId]) { clearTimeout(syncing[m.convId].timer); }
      delete syncing[m.convId];
    }
    if (S.cur !== m.convId) { return; }
    renderMsgs(first || atBottom, { anchor: pre });
    if (!isSync && pc && syncCursor(m.convId) < pc.maxSeq) {
      syncFrom(m.convId, syncCursor(m.convId));
    }
    markRead(m.convId);
    tryJump();
  }

  // ---------- 已读上报(防抖) ----------
  var readTimers = {};
  function clearReadTimers() {
    Object.keys(readTimers).forEach(function (id) { clearTimeout(readTimers[id]); });
    readTimers = {};
  }
  function cancelReadTimer(convId) {
    if (readTimers[convId]) { clearTimeout(readTimers[convId]); delete readTimers[convId]; }
  }
  function markRead(convId) {
    var c = S.convs[convId];
    if (!c || document.hidden || readableSeq(convId) <= (S.reported[convId] || 0)) { return; }
    cancelReadTimer(convId);
    readTimers[convId] = setTimeout(function () {
      delete readTimers[convId];
      if (S.cur !== convId || document.hidden) { return; }
      var cc = S.convs[convId];
      var seq = readableSeq(convId);
      if (!cc || seq <= (S.reported[convId] || 0)) { return; }
      if (send({ type: 'read', convId: convId, seq: seq })) {
        S.reported[convId] = seq; cc.lastReadSeq = Math.max(cc.lastReadSeq, seq);
        cc.unread = Math.max(0, cc.maxSeq - cc.lastReadSeq);
        renderList(); updateTitle();
      }
    }, 300);
  }
  document.addEventListener('visibilitychange', function () { if (!document.hidden && S.cur) { markRead(S.cur); } });
  window.addEventListener('focus', function () { if (S.cur) { markRead(S.cur); } });
  var blinkTimer = null, blinkOn = false;
  function totalUnread() {
    var n = 0;
    Object.keys(S.convs).forEach(function (k) { if (!S.convs[k].muted) { n += S.convs[k].unread || 0; } });
    return n;
  }
  function stopBlink() {
    if (blinkTimer) { clearInterval(blinkTimer); blinkTimer = null; }
    blinkOn = false;
  }
  // 页面在后台且有未读时,标题在「新消息」提示和原标题之间交替
  function startBlink() {
    if (blinkTimer) { return; }
    blinkTimer = setInterval(function () {
      var n = totalUnread();
      if (!document.hidden || !n || !S.token) { stopBlink(); updateTitle(); return; }
      blinkOn = !blinkOn;
      document.title = blinkOn ? '\u3010\u65b0\u6d88\u606f(' + n + ')\u3011' : 'Netty Chat';
    }, 800);
  }
  document.addEventListener('visibilitychange', function () { if (!document.hidden) { stopBlink(); updateTitle(); } });
  function updateTitle() {
    var n = totalUnread();
    if (n && document.hidden && S.token) { startBlink(); }
    document.title = (n ? '(' + n + ') ' : '') + 'Netty Chat';
    var rb = $('railBadge');
    rb.textContent = n > 99 ? '99+' : String(n);
    rb.classList.toggle('hidden', !n);
  }

  // ---------- 列表渲染 ----------
  S.q = ''; S.card = null;
  function pad2(n) { return ('0' + n).slice(-2); }
  function sameDay(a, b) { return a.toDateString() === b.toDateString(); }
  function hm(d) { return pad2(d.getHours()) + ':' + pad2(d.getMinutes()); }
  function fmtList(ts) {
    var d = new Date(ts), n = new Date(), y = new Date(n.getTime() - 86400000);
    if (sameDay(d, n)) { return hm(d); }
    if (sameDay(d, y)) { return '昨天'; }
    if (d.getFullYear() === n.getFullYear()) { return (d.getMonth() + 1) + '/' + d.getDate(); }
    return d.getFullYear() + '/' + (d.getMonth() + 1) + '/' + d.getDate();
  }
  function fmtSep(ts) {
    var d = new Date(ts), n = new Date(), y = new Date(n.getTime() - 86400000);
    if (sameDay(d, n)) { return hm(d); }
    if (sameDay(d, y)) { return '昨天 ' + hm(d); }
    var md = (d.getMonth() + 1) + '月' + d.getDate() + '日 ' + hm(d);
    return d.getFullYear() === n.getFullYear() ? md : d.getFullYear() + '年' + md;
  }
  function convName(c) { return c.name || '会话'; }
  function previewOf(c) {
    if (!c.last) { return ''; }
    var s = c.last.summary || '';
    if (c.convType === 2 && c.last.msgType !== 900 && c.last.status !== 1) { s = c.last.senderName + ': ' + s; }
    return s;
  }
  function matchQ(name) { return !S.q || (name || '').toLowerCase().indexOf(S.q) >= 0; }
  function syncPane() {
    var a = $('app');
    a.classList.toggle('in-chat', S.tab === 'convs' && !!S.cur);
    a.classList.toggle('in-card', S.tab === 'users' && !!S.card);
  }
  function renderList() {
    var ul = $('list');
    ul.textContent = '';
    if (S.tab === 'users') { renderUsers(ul); return; }
    var ids = Object.keys(S.convs).filter(function (id) { return matchQ(convName(S.convs[id])); });
    ids.sort(function (a, b) {
      var pa = S.convs[a].pinned ? 1 : 0, pb = S.convs[b].pinned ? 1 : 0;
      if (pa !== pb) { return pb - pa; }
      return (S.convs[b].lastMsgAt || 0) - (S.convs[a].lastMsgAt || 0);
    });
    var hits = hitList();
    if (!ids.length && !hits.length && !S.sr.loading) {
      ul.appendChild(el('li', 'empty', S.q ? '无搜索结果' : '暂无会话,去通讯录找人聊天吧'));
    }
    if (ids.length && hits.length) { ul.appendChild(el('li', 'group-title', '会话')); }
    ids.forEach(function (id) {
      var c = S.convs[id];
      var li = el('li', 'item' + (S.cur === c.id ? ' active' : '') + (c.pinned ? ' pinned' : ''));
      var av = el('div', 'av');
      av.appendChild(avatar(convName(c)));
      if (c.unread > 0) {
        if (c.muted) { av.appendChild(el('span', 'badge mute', '')); }
        else { av.appendChild(el('span', 'badge', c.unread > 99 ? '99+' : String(c.unread))); }
      }
      li.appendChild(av);
      var body = el('div', 'body');
      var row = el('div', 'row');
      row.appendChild(el('span', 'name', convName(c)));
      row.appendChild(el('span', 'time', c.lastMsgAt ? fmtList(c.lastMsgAt) : ''));
      body.appendChild(row);
      var row2 = el('div', 'row');
      var pv = el('span', 'preview');
      if (c.lastAtSeq > c.lastReadSeq) { pv.appendChild(el('span', 'at', '[有人@我] ')); }
      if (S.cur !== c.id && S.drafts && S.drafts[c.id]) {
        pv.appendChild(el('span', 'at', '[草稿] '));
        pv.appendChild(document.createTextNode(S.drafts[c.id].slice(0, 40)));
      } else {
        pv.appendChild(document.createTextNode(previewOf(c)));
      }
      row2.appendChild(pv);
      if (c.muted) { row2.appendChild(el('span', 'mute-ico', '\u514d\u6253\u6270')); }
      body.appendChild(row2);
      li.appendChild(body);
      li.addEventListener('click', function () { openConv(c.id); });
      li.addEventListener('contextmenu', function (e) { e.preventDefault(); showCtx(e.clientX, e.clientY, c); });
      ul.appendChild(li);
    });
    renderHits(ul, hits);
  }

  // ---------- 聊天记录搜索 ----------
  S.rawQ = '';
  S.sr = { kw: '', msgs: [], hasMore: false, loading: false, more: false };
  S.jump = null;
  var searchTimer = null;
  var searchId = 0;
  function resumeSearch() {
    if (S.tab === 'convs' && S.rawQ && (S.sr.loading || S.sr.kw !== S.rawQ)) {
      clearTimeout(searchTimer);
      runSearch(!!S.sr.more);
    }
  }
  function hitList() {
    return S.q && S.sr.kw === S.rawQ ? S.sr.msgs.filter(function (m) { return S.convs[m.convId]; }) : [];
  }
  function runSearch(more) {
    var kw = S.rawQ;
    if (!kw) { S.sr = { kw: '', msgs: [], hasMore: false, loading: false, more: false }; return; }
    var last = S.sr.msgs[S.sr.msgs.length - 1];
    S.sr.more = !!more;
    var id = ++searchId;
    S.sr.request = { id: id, keyword: kw };
    S.sr.loading = send({ type: 'search', keyword: kw, convId: 0,
      beforeId: more && last ? last.id : 0, requestId: id });
    if (!S.sr.loading) { S.sr.request = null; renderList(); }
  }
  function onSearch(m) {
    if (m.keyword !== S.rawQ || !S.sr.request || m.requestId !== S.sr.request.id) { return; }
    S.sr.msgs = S.sr.more ? S.sr.msgs.concat(m.msgs) : m.msgs;
    S.sr.kw = m.keyword; S.sr.hasMore = m.hasMore; S.sr.loading = false; S.sr.more = false;
    S.sr.request = null;
    renderList();
  }
  // 取关键字附近的片段,并高亮命中部分
  function snippet(text, kw) {
    var t = (text || '').replace(/\s+/g, ' ');
    var i = t.toLowerCase().indexOf(kw.toLowerCase());
    var box = el('span');
    if (i < 0) { box.textContent = t; return box; }
    var from = Math.max(0, i - 12);
    if (from > 0) { box.appendChild(document.createTextNode('...')); }
    box.appendChild(document.createTextNode(t.slice(from, i)));
    box.appendChild(el('span', 'hl', t.slice(i, i + kw.length)));
    box.appendChild(document.createTextNode(t.slice(i + kw.length)));
    return box;
  }
  function hitText(m) {
    return m.msgType === 3 && m.payload ? m.payload.name : (m.payload && m.payload.text) || m.summary;
  }
  function renderHits(ul, hits) {
    if (!hits.length) { return; }
    ul.appendChild(el('li', 'group-title', '聊天记录'));
    hits.forEach(function (m) {
      var c = S.convs[m.convId];
      var li = el('li', 'item small');
      var av = el('div', 'av');
      av.appendChild(avatar(convName(c)));
      li.appendChild(av);
      var body = el('div', 'body');
      var row = el('div', 'row');
      row.appendChild(el('span', 'name', convName(c)));
      row.appendChild(el('span', 'time', fmtList(m.createdAt)));
      body.appendChild(row);
      var pv = el('div', 'preview');
      if (c.convType === 2) { pv.appendChild(document.createTextNode(m.senderName + ': ')); }
      pv.appendChild(snippet(hitText(m), S.rawQ));
      body.appendChild(pv);
      li.appendChild(body);
      li.addEventListener('click', function () { jumpTo(m.convId, m.seq); });
      ul.appendChild(li);
    });
    if (S.sr.hasMore) {
      var more = el('li', 'empty more', '查看更多聊天记录');
      more.addEventListener('click', function () { runSearch(true); });
      ul.appendChild(more);
    }
  }
  // 打开会话并定位到某条消息;本地没有时逐页向前加载
  function jumpTo(convId, seq) {
    S.jump = { convId: convId, seq: seq, asked: 0 };
    openConv(convId);
    tryJump();
  }
  function tryJump() {
    var j = S.jump;
    if (!j || S.cur !== j.convId || !S.loaded[j.convId]) { return; }
    var list = S.msgs[j.convId] || [];
    var found = list.some(function (m) { return m.seq === j.seq; });
    if (!found) {
      var first = 0;
      for (var i = 0; i < list.length; i++) { if (list[i].seq) { first = list[i].seq; break; } }
      if (S.hasMore[j.convId] && first && j.asked !== first) {
        if (send({ type: 'history', convId: j.convId, beforeSeq: first })) {
          j.asked = first;
        }
      } else if (!S.hasMore[j.convId] || !first) { S.jump = null; }
      return;
    }
    S.jump = null;
    renderMsgs(false, { jump: j.seq });
  }
  function renderUsers(ul) {
    var list = S.users.filter(function (u) { return (!S.me || u.id !== S.me.id) && matchQ(u.name); });
    if (!list.length) { ul.appendChild(el('li', 'empty', S.q ? '无搜索结果' : '暂无其他用户')); return; }
    list.sort(function (a, b) { return (b.online ? 1 : 0) - (a.online ? 1 : 0); });
    ul.appendChild(el('li', 'group-title', '联系人'));
    list.forEach(function (u) {
      var li = el('li', 'item small' + (S.card && S.card.id === u.id ? ' active' : ''));
      var av = el('div', 'av');
      av.appendChild(avatar(u.name));
      li.appendChild(av);
      var body = el('div', 'body');
      var row = el('div', 'row');
      row.appendChild(el('span', 'name', u.name));
      if (u.online) { row.appendChild(el('span', 'online', '在线')); }
      body.appendChild(row);
      li.appendChild(body);
      li.addEventListener('click', function () { showCard(u); });
      ul.appendChild(li);
    });
  }
  function showCard(u) {
    S.card = u;
    $('cardName').textContent = u.name;
    $('cardState').textContent = u.online ? '在线' : '离线';
    var a = $('cardAvatar');
    a.textContent = (u.name || '?').charAt(0).toUpperCase(); a.style.background = colorOf(u.name || '?');
    syncPane(); renderList();
  }
  $('cardBtn').addEventListener('click', function () {
    if (S.card) { send({ type: 'open_single', userId: S.card.id }); }
  });
  $('cardBack').addEventListener('click', function () { S.card = null; syncPane(); renderList(); });
  $('search').addEventListener('input', function () {
    S.rawQ = this.value.trim();
    S.q = S.rawQ.toLowerCase();
    S.sr.request = null;
    clearTimeout(searchTimer);
    if (S.rawQ && S.tab === 'convs') {
      S.sr.loading = true;
      searchTimer = setTimeout(function () { runSearch(false); }, 300);
    } else {
      S.sr = { kw: '', msgs: [], hasMore: false, loading: false, more: false };
    }
    renderList();
  });
  Array.prototype.forEach.call(document.querySelectorAll('.tab'), function (b) {
    b.addEventListener('click', function () {
      S.tab = b.getAttribute('data-tab');
      if (window.innerWidth <= 760) { clearReadTimers(); S.cur = null; S.card = null; }
      if (window.innerWidth <= 760) { sessionStorage.removeItem('curConv'); }
      Array.prototype.forEach.call(document.querySelectorAll('.tab'), function (x) { x.classList.toggle('active', x === b); });
      if (S.tab === 'users') { send({ type: 'users' }); }
      syncPane(); renderList();
    });
  });

  // ---------- 打开会话 ----------
  function openConv(id) {
    var c = S.convs[id];
    if (!c) { return; }
    if (S.cur !== c.id) { clearReadTimers(); }
    saveDraft();
    id = c.id; S.cur = id; S.reply = null;
    sessionStorage.setItem('curConv', String(id));
    exitSelect();
    S.tab = 'convs';
    Array.prototype.forEach.call(document.querySelectorAll('.tab'), function (x) {
      x.classList.toggle('active', x.getAttribute('data-tab') === 'convs');
    });
    $('chatTitle').textContent = convName(c);
    $('chatSub').textContent = '';
    closeGroupPanel();
    $('infoBtn').classList.toggle('hidden', c.convType !== 2);
    $('composer').classList.remove('hidden');
    $('emojiPanel').classList.add('hidden');
    hideAt();
    if (!S.drafts) { loadDrafts(); }
    $('input').value = S.drafts[id] || '';
    showTyping();
    if (c.convType === 2 && !S.members[id]) { send({ type: 'group_members', convId: id }); }
    syncPane();
    renderReply();
    if (!S.loaded[id]) { send({ type: 'history', convId: id, beforeSeq: 0 }); }
    renderMsgs(true); renderList(); markRead(id);
    if (window.innerWidth > 760) { $('input').focus(); }
  }
  $('backBtn').addEventListener('click', function () {
    saveDraft();
    clearReadTimers();
    S.cur = null;
    sessionStorage.removeItem('curConv');
    syncPane(); renderList();
  });

  // ---------- 表情 ----------
  var EMOJIS = ['😀','😁','😂','🤣','😊','😍','😘','😎','🤔','😅','😉','😌','😴','😭','😡','😱',
    '🙄','😏','😇','🥰','🤗','🤩','😋','😜','👍','👎','👌','✌️','🙏','👏','💪','🤝',
    '❤️','💔','🔥','🎉','🌹','☕','🍺','🎂','🌙','☀️','⭐','💯','✅','❌','👀','🙈'];
  (function initEmoji() {
    var panel = $('emojiPanel');
    EMOJIS.forEach(function (e) {
      var b = el('button', 'emo', e);
      b.type = 'button';
      b.addEventListener('click', function () {
        var t = $('input'), s = t.selectionStart, en = t.selectionEnd;
        if (t.value.length + e.length > 4000) { return; }
        t.value = t.value.slice(0, s) + e + t.value.slice(en);
        t.selectionStart = t.selectionEnd = s + e.length;
        t.focus();
      });
      panel.appendChild(b);
    });
    $('emojiBtn').addEventListener('click', function (ev) {
      ev.stopPropagation();
      panel.classList.toggle('hidden');
    });
    document.addEventListener('click', function (ev) {
      if (!panel.contains(ev.target)) { panel.classList.add('hidden'); }
    });
  })();

  // ---------- 消息渲染 ----------
  function findBySeq(convId, seq) {
    var arr = S.msgs[convId] || [];
    for (var i = 0; i < arr.length; i++) { if (arr[i].seq === seq) { return arr[i]; } }
    return null;
  }
  function readText(m, c) {
    var r = S.reads[c.id] || {};
    if (c.convType === 1) {
      return (r[c.peerId] || 0) >= m.seq ? '已读' : '未读';
    }
    var total = 0, n = 0;
    Object.keys(r).forEach(function (k) {
      if (k === String(S.me.id)) { return; }
      total++;
      if (r[k] >= m.seq) { n++; }
    });
    if (!total) { return ''; }
    return n >= total ? '全部已读' : n + '/' + total + '人已读';
  }
  function fmtSize(n) {
    if (n < 1024) { return n + ' B'; }
    if (n < 1048576) { return (n / 1024).toFixed(1) + ' KB'; }
    return (n / 1048576).toFixed(1) + ' MB';
  }
  var FILE_COLORS = {
    pdf: '#e5483f', doc: '#2b6fd6', docx: '#2b6fd6', xls: '#1f9d55', xlsx: '#1f9d55', csv: '#1f9d55',
    ppt: '#e8742a', pptx: '#e8742a', zip: '#e8a82a', rar: '#e8a82a', '7z': '#e8a82a', txt: '#7f8a99'
  };
  function fileIcon(name) {
    var i = (name || '').lastIndexOf('.');
    var ext = i >= 0 ? name.slice(i + 1).toLowerCase() : '';
    var d = el('div', 'fi', (ext || 'FILE').slice(0, 4).toUpperCase());
    d.style.background = FILE_COLORS[ext] || '#8a97ab';
    return d;
  }
  function nameOfUser(id, c) {
    var i, list = (c && S.members[c.id]) || [];
    for (i = 0; i < list.length; i++) { if (list[i].userId === id) { return list[i].name; } }
    for (i = 0; i < S.users.length; i++) { if (S.users[i].id === id) { return S.users[i].name; } }
    return S.me && S.me.id === id ? S.me.name : null;
  }
  // 文本气泡:把 @名字 / @所有人 包成高亮节点,只使用 textContent
  function renderText(b, m, c, p) {
    var text = p.text || '', names = [];
    (p.at || m.mentions || []).forEach(function (id) { var n = nameOfUser(id, c); if (n) { names.push(n); } });
    if (p.atAll || m.atAll) { names.push('所有人'); }
    if (!names.length) { b.appendChild(document.createTextNode(text)); return; }
    names.sort(function (x, y) { return y.length - x.length; });
    var re = new RegExp('@(' + names.map(function (n) { return n.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'); }).join('|') + ')', 'g');
    var last = 0, r;
    while ((r = re.exec(text)) !== null) {
      if (r.index > last) { b.appendChild(document.createTextNode(text.slice(last, r.index))); }
      b.appendChild(el('span', 'at-tag', r[0]));
      last = r.index + r[0].length;
    }
    if (last < text.length) { b.appendChild(document.createTextNode(text.slice(last))); }
  }
  var voiceAudio = null, voicePlaying = null;
  function playedSet() {
    try { return JSON.parse(localStorage.getItem('played_voice') || '{}'); } catch (e) { return {}; }
  }
  function stopVoice() {
    if (voiceAudio) { voiceAudio.pause(); voiceAudio = null; }
    if (voicePlaying) { voicePlaying.classList.remove('playing'); voicePlaying = null; }
  }
  function renderVoice(b, m, p) {
    var dur = Math.max(1, p.duration || 1);
    b.className = 'bubble voice';
    b.style.width = Math.min(200, 70 + dur * 3) + 'px';
    b.appendChild(el('span', 'v-icon'));
    b.appendChild(el('span', 'v-dur', dur + '"'));
    var mine = m.senderId === S.me.id;
    if (!mine && !playedSet()[p.fileId]) { b.appendChild(el('i', 'v-dot')); }
    b.addEventListener('click', function () {
      if (voicePlaying === b) { stopVoice(); return; }
      stopVoice();
      var a = new Audio(fileUrl(p.fileId));
      voiceAudio = a; voicePlaying = b; b.classList.add('playing');
      var dot = b.querySelector('.v-dot'); if (dot) { dot.remove(); }
      var ps = playedSet(); ps[p.fileId] = 1;
      try { localStorage.setItem('played_voice', JSON.stringify(ps)); } catch (e) { /* 忽略 */ }
      a.addEventListener('ended', function () { if (voiceAudio === a) { stopVoice(); } });
      a.addEventListener('error', function () { if (voiceAudio === a) { stopVoice(); } toast('语音播放失败'); });
      a.play().catch(function () { if (voiceAudio === a) { stopVoice(); } });
    });
  }
  function renderLocation(b, p) {
    b.className = 'bubble loccard';
    var card = el('div', 'lcard');
    var info = el('div', 'linfo');
    info.appendChild(el('div', 'ltitle', p.title || '位置'));
    info.appendChild(el('div', 'laddr', p.address || (p.lat + ', ' + p.lng)));
    card.appendChild(info);
    card.appendChild(el('div', 'lpin'));
    var a = el('a', 'lmap');
    var lat = Number(p.lat), lng = Number(p.lng);
    a.href = 'https://www.openstreetmap.org/?mlat=' + lat + '&mlon=' + lng + '#map=16/' + lat + '/' + lng;
    a.target = '_blank'; a.rel = 'noopener';
    a.appendChild(card);
    b.appendChild(a);
  }
  function renderBubble(m, c) {
    var p = m.payload || {};
    var b = el('div', 'bubble');
    if (m.msgType === 1) {
      renderText(b, m, c, p);
    } else if (m.msgType === 2) {
      b.className = 'bubble img';
      var img = document.createElement('img');
      img.src = fileUrl(p.fileId); img.alt = p.name || '图片';
      if (p.width && p.height) {
        var w = Math.min(p.width, 240), h = Math.round(p.height * w / p.width);
        if (h > 320) { h = 320; w = Math.round(p.width * h / p.height); }
        img.style.width = w + 'px'; img.style.height = h + 'px';
      }
      img.addEventListener('click', function () { openLightbox(fileUrl(p.fileId)); });
      if (!(p.width && p.height)) {
        img.addEventListener('load', function () {
          var mb = $('msgs');
          if (mb.scrollHeight - mb.scrollTop - mb.clientHeight < img.height + 80) { mb.scrollTop = mb.scrollHeight; }
        });
      }
      b.appendChild(img);
    } else if (m.msgType === 3) {
      b.className = 'bubble filecard';
      var a = el('a', 'file');
      a.href = fileUrl(p.fileId); a.target = '_blank'; a.rel = 'noopener';
      var info = el('div', 'finfo');
      info.appendChild(el('div', 'fname', p.name || '文件'));
      info.appendChild(el('div', 'fsize', fmtSize(p.size || 0)));
      a.appendChild(info);
      a.appendChild(fileIcon(p.name));
      b.appendChild(a);
    } else if (m.msgType === 4) {
      b.className = 'bubble filecard mergedcard';
      var mc = el('div', 'mcard');
      mc.appendChild(el('div', 'mtitle', p.title || '聊天记录'));
      (p.items || []).slice(0, 4).forEach(function (it) {
        mc.appendChild(el('div', 'mline', (it.senderName || '') + ': ' + mergedItemText(it)));
      });
      mc.appendChild(el('div', 'mfoot', '聊天记录 (' + (p.items || []).length + ')'));
      mc.addEventListener('click', function () { openMerged(p); });
      b.appendChild(mc);
    } else if (m.msgType === 5) {
      renderVoice(b, m, p);
    } else if (m.msgType === 6) {
      renderLocation(b, p);
    } else {
      b.appendChild(document.createTextNode(m.summary || '[不支持的消息类型,请升级]'));
    }
    return b;
  }
  function quoteOf(m, c) {
    if (!m.replyToSeq) { return null; }
    var q = findBySeq(c.id, m.replyToSeq);
    var qt = q ? q.senderName + ': ' + (q.status === 1 ? '消息已撤回' : q.summary) : '引用的消息';
    return el('div', 'quote', qt);
  }
  // 构造单条消息的 DOM(含可能的时间分隔),外层 .vi 用于虚拟滚动测量高度
  function buildItem(m, c, sep, now) {
    var box = el('div', 'vi');
    {
      if (sep) { box.appendChild(el('div', 'time-sep', fmtSep(m.createdAt))); }
      if (m.msgType === 900) { box.appendChild(el('div', 'tip', m.summary || (m.payload && m.payload.text) || '')); return box; }
      var mine = m.senderId === S.me.id;
      if (m.status === 1) {
        box.appendChild(el('div', 'tip', (mine ? '你' : '"' + m.senderName + '"') + '撤回了一条消息'));
        return box;
      }
      var row = el('div', 'msg' + (mine ? ' mine' : ''));
      row.setAttribute('data-seq', m.seq || '');
      if (S.selecting && m.seq && m.msgType >= 1 && m.msgType <= 3) {
        row.classList.add('selectable');
        row.appendChild(el('span', 'chk' + (S.sel[m.seq] ? ' on' : '')));
        row.addEventListener('click', function () { toggleSel(m.seq); });
      }
      row.appendChild(avatar(m.senderName));
      var main = el('div', 'main-col');
      if (!mine && c.convType === 2) { main.appendChild(el('div', 'who', m.senderName)); }
      var line = el('div', 'line');
      var bubble = renderBubble(m, c);
      var status = null;
      var pend = S.pending[m.clientMsgId];
      if (mine && !m.seq && pend) {
        if (pend.failed) {
          status = el('button', 'fail', '!');
          status.title = '发送失败,点击重发';
          status.addEventListener('click', function () { pend.failed = false; transmit(pend); renderMsgs(false); });
        } else { status = el('span', 'rd', '发送中'); }
      } else if (mine) {
        var rt = readText(m, c);
        if (rt) { status = el('span', 'rd' + (rt === '未读' ? ' unread' : ''), rt); }
      }
      var acts = null;
      if (m.seq && !S.selecting) {
        acts = el('span', 'acts');
        var rp = el('button', null, '回复');
        rp.addEventListener('click', function () { S.reply = m; renderReply(); $('input').focus(); });
        acts.appendChild(rp);
        if (m.msgType >= 1 && m.msgType <= 3) {
          var fw = el('button', null, '转发');
          fw.addEventListener('click', function () { openForward([m]); });
          acts.appendChild(fw);
          var ms = el('button', null, '多选');
          ms.addEventListener('click', function () { enterSelect(m.seq); });
          acts.appendChild(ms);
        }
        if (mine && now - m.createdAt < RECALL_MS) {
          var rc = el('button', null, '撤回');
          rc.addEventListener('click', function () { send({ type: 'recall', convId: c.id, seq: m.seq }); });
          acts.appendChild(rc);
        }
      }
      if (mine) {
        if (acts) { line.appendChild(acts); }
        if (status) { line.appendChild(status); }
        line.appendChild(bubble);
      } else {
        line.appendChild(bubble);
        if (acts) { line.appendChild(acts); }
      }
      main.appendChild(line);
      var q = quoteOf(m, c);
      if (q) { main.appendChild(q); }
      row.appendChild(main);
      box.appendChild(row);
    }
    return box;
  }

  // ---------- 虚拟滚动:只渲染视口附近的消息,其余用上下占位撑高 ----------
  var EST = 72, OVER = 600;
  var vs = { box: null, convId: null, more: null, top: null, bot: null, nodes: {}, s: 0, e: 0, stick: true };
  S.vh = {};
  function itemKey(m) { return m.seq ? 's' + m.seq : 'c' + m.clientMsgId; }
  function layout(id, all) {
    var hs = S.vh[id] || (S.vh[id] = {}), off = new Array(all.length + 1), y = 0;
    for (var i = 0; i < all.length; i++) { off[i] = y; y += hs[itemKey(all[i])] || EST; }
    off[all.length] = y;
    return off;
  }
  // 第一个满足 off[i + 1] > y 的下标
  function findIdx(off, y) {
    var lo = 0, hi = off.length - 2;
    if (hi < 0) { return 0; }
    while (lo < hi) { var mid = (lo + hi) >> 1; if (off[mid + 1] > y) { hi = mid; } else { lo = mid + 1; } }
    return lo;
  }
  function skeleton(box) {
    box.textContent = '';
    vs.box = box; vs.nodes = {}; vs.s = vs.e = 0;
    vs.more = el('button', 'more', '查看更多消息');
    vs.more.addEventListener('click', function () { loadOlder(true); });
    vs.top = el('div', 'vs-pad'); vs.bot = el('div', 'vs-pad');
    box.appendChild(vs.more); box.appendChild(vs.top); box.appendChild(vs.bot);
  }
  function captureAnchor(c, all) {
    if (!all.length) { return null; }
    var off = layout(c.id, all), vt = Math.max(0, vs.box.scrollTop - vs.top.offsetTop), a = findIdx(off, vt);
    return { key: itemKey(all[a]), delta: vt - off[a], vt: vt };
  }
  function indexByKey(all, key) {
    for (var i = 0; i < all.length; i++) { if (itemKey(all[i]) === key) { return i; } }
    return -1;
  }
  // 渲染 [s,e) 范围并测量真实高度,返回高度缓存是否变化
  function paint(c, all, off, vt, reuse) {
    var box = vs.box, ch = box.clientHeight, n = all.length, i, k, nd;
    var s = 0, e = 0;
    if (n) { s = findIdx(off, vt - OVER); e = Math.min(n, findIdx(off, vt + ch + OVER) + 1); }
    var keep = {}, now = Date.now();
    for (i = s; i < e; i++) { keep[itemKey(all[i])] = true; }
    Object.keys(vs.nodes).forEach(function (key) {
      if (reuse && keep[key]) { return; }
      var old = vs.nodes[key];
      if (old.parentNode) { old.parentNode.removeChild(old); }
      delete vs.nodes[key];
    });
    vs.top.style.height = off[s] + 'px';
    vs.bot.style.height = (off[n] - off[e]) + 'px';
    var ref = vs.bot;
    for (i = e - 1; i >= s; i--) {
      k = itemKey(all[i]);
      nd = vs.nodes[k];
      if (!nd) {
        nd = buildItem(all[i], c, i === 0 || all[i].createdAt - all[i - 1].createdAt > 300000, now);
        vs.nodes[k] = nd;
      }
      if (nd.nextSibling !== ref) { box.insertBefore(nd, ref); }
      ref = nd;
    }
    vs.s = s; vs.e = e;
    var hs = S.vh[c.id], changed = false;
    for (i = s; i < e; i++) {
      k = itemKey(all[i]);
      var h = vs.nodes[k].offsetHeight;
      if (hs[k] !== h) { hs[k] = h; changed = true; }
    }
    return changed;
  }
  // opts.jump: 定位到指定 seq;opts.reuse: 复用已渲染节点(滚动或仅测量时)
  function renderMsgs(scrollBottom, opts) {
    var box = $('msgs'), c = S.convs[S.cur];
    opts = opts || {};
    if (!c) { box.textContent = ''; vs.box = null; vs.convId = null; return; }
    var all = S.msgs[c.id] || [];
    var fresh = vs.box !== box || vs.convId !== c.id || !vs.top || vs.top.parentNode !== box;
    if (fresh) { skeleton(box); vs.convId = c.id; if (opts.jump == null) { scrollBottom = true; } }
    vs.more.classList.toggle('hidden', !S.hasMore[c.id]);
    var anchor = opts.anchor || ((!scrollBottom && opts.jump == null) ? captureAnchor(c, all) : null);
    var jumpIdx = -1, i;
    if (opts.jump != null) { for (i = 0; i < all.length; i++) { if (all[i].seq === opts.jump) { jumpIdx = i; break; } } }
    function targetVt(off) {
      var ch = box.clientHeight;
      if (scrollBottom) { return Math.max(0, off[all.length] - ch); }
      if (jumpIdx >= 0) { return Math.max(0, (off[jumpIdx] + off[jumpIdx + 1]) / 2 - ch / 2); }
      if (anchor) {
        var ai = indexByKey(all, anchor.key);
        return ai >= 0 ? off[ai] + anchor.delta : anchor.vt;
      }
      return 0;
    }
    var changed = true, pass, off;
    for (pass = 0; pass < 5 && changed; pass++) {
      off = layout(c.id, all);
      changed = paint(c, all, off, targetVt(off), pass > 0 || !!opts.reuse);
      off = layout(c.id, all);
      var st = scrollBottom ? box.scrollHeight : vs.top.offsetTop + targetVt(off);
      if (Math.abs(box.scrollTop - st) >= 1) { box.scrollTop = st; }
    }
    vs.stick = scrollBottom || box.scrollHeight - box.scrollTop - box.clientHeight < 80;
    if (jumpIdx >= 0) {
      var tg = box.querySelector('[data-seq="' + opts.jump + '"]');
      if (tg) { tg.classList.add('flash'); }
    }
  }
  var vsRaf = 0, vsImgRaf = 0, vsResize = 0, olderAt = 0;
  $('msgs').addEventListener('scroll', function () {
    if (vsRaf) { return; }
    vsRaf = requestAnimationFrame(function () {
      vsRaf = 0;
      var c = S.convs[S.cur];
      if (!c || vs.convId !== c.id || !vs.top || !S.loaded[c.id]) { return; }
      var box = vs.box, all = S.msgs[c.id] || [], off = layout(c.id, all);
      var vt = box.scrollTop - vs.top.offsetTop, ch = box.clientHeight;
      vs.stick = box.scrollHeight - box.scrollTop - ch < 80;
      var needTop = vs.s > 0 && off[vs.s] > vt - 200;
      var needBot = vs.e < all.length && off[vs.e] < vt + ch + 200;
      if (needTop || needBot) { renderMsgs(false, { reuse: true }); }
      if (vt < 200) { loadOlder(false); }
    });
  });
  // 图片等异步加载完成后高度会变化,重新测量并保持视口稳定
  $('msgs').addEventListener('load', function () {
    if (vsImgRaf) { return; }
    vsImgRaf = requestAnimationFrame(function () { vsImgRaf = 0; if (S.cur) { renderMsgs(vs.stick, { reuse: true }); } });
  }, true);
  window.addEventListener('resize', function () {
    clearTimeout(vsResize);
    vsResize = setTimeout(function () { S.vh = {}; if (S.cur) { renderMsgs(vs.stick); } }, 150);
  });
  function loadOlder(force) {
    var c = S.convs[S.cur], list = c ? (S.msgs[c.id] || []) : [];
    if (!c || !S.hasMore[c.id] || (!force && Date.now() - olderAt < 3000)) { return; }
    var first = 0;
    for (var i = 0; i < list.length; i++) { if (list[i].seq) { first = list[i].seq; break; } }
    olderAt = Date.now();
    send({ type: 'history', convId: c.id, beforeSeq: first });
  }
  function renderReply() {
    var bar = $('replyBar');
    bar.textContent = '';
    if (!S.reply) { bar.classList.add('hidden'); return; }
    bar.classList.remove('hidden');
    bar.appendChild(el('span', null, '回复 ' + S.reply.senderName + ': ' + (S.reply.summary || '')));
    var x = el('button', 'ghost', '×');
    x.addEventListener('click', function () { S.reply = null; renderReply(); });
    bar.appendChild(x);
  }

  // ---------- 发送 ----------
  function transmit(p) {
    p.failed = false;
    clearTimeout(p.timer);
    var body = { type: 'send', convId: p.convId, clientMsgId: p.clientMsgId, msgType: p.msgType, payload: p.payload };
    if (p.replyToSeq) { body.replyToSeq = p.replyToSeq; }
    if (p.mentions && p.mentions.length) { body.mentions = p.mentions; }
    if (p.atAll) { body.atAll = true; }
    var sent = send(body);
    p.timer = setTimeout(function () {
      if (S.pending[p.clientMsgId] && !p.acked) { p.failed = true; if (S.cur === p.convId) { renderMsgs(false); } }
    }, sent ? 10000 : 0);
  }
  function resendPending() {
    Object.keys(S.pending).forEach(function (k) { var p = S.pending[k]; if (!p.acked) { transmit(p); } });
  }
  function queue(convId, msgType, payload, summary, extra) {
    var p = {
      convId: convId, clientMsgId: uuid(), msgType: msgType, payload: payload, summary: summary,
      senderId: S.me.id, senderName: S.me.name, status: 0, createdAt: Date.now(), seq: 0
    };
    if (extra) { Object.keys(extra).forEach(function (k) { p[k] = extra[k]; }); }
    S.pending[p.clientMsgId] = p;
    (S.msgs[convId] || (S.msgs[convId] = [])).push(p);
    transmit(p);
    renderMsgs(true);
  }
  function mentionsOf(text, c) {
    var ids = [];
    if (c.convType !== 2) { return ids; }
    S.users.forEach(function (u) {
      if (u.id !== S.me.id && text.indexOf('@' + u.name) >= 0) { ids.push(u.id); }
    });
    return ids;
  }
  function sendText() {
    var c = S.convs[S.cur], ta = $('input'), text = ta.value.trim();
    if (!c || !text) { return; }
    var extra = { mentions: mentionsOf(text, c) };
    if (c.convType === 2 && isOwner(c) && text.indexOf('@所有人') >= 0) { extra.atAll = true; }
    if (S.reply) { extra.replyToSeq = S.reply.seq; }
    queue(c.id, 1, { text: text }, text.length > 60 ? text.substring(0, 60) : text, extra);
    ta.value = ''; S.reply = null; renderReply();
    saveDraft(); hideAt();
  }
  $('sendBtn').addEventListener('click', sendText);
  $('input').addEventListener('keydown', function (e) {
    if (atKey(e)) { return; }
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) { e.preventDefault(); sendText(); }
  });

  // ---------- 语音 ----------
  var rec = null;
  function recMime() {
    var cands = ['audio/webm;codecs=opus', 'audio/webm', 'audio/ogg;codecs=opus', 'audio/mp4'];
    for (var i = 0; i < cands.length; i++) {
      if (window.MediaRecorder && MediaRecorder.isTypeSupported(cands[i])) { return cands[i]; }
    }
    return '';
  }
  function recCleanup() {
    if (!rec) { return; }
    clearInterval(rec.timer);
    rec.stream.getTracks().forEach(function (t) { t.stop(); });
    $('recBar').classList.add('hidden');
    rec = null;
  }
  function recFinish(send) {
    if (!rec) { return; }
    var r = rec; r.send = send;
    if (r.mr.state !== 'inactive') { r.mr.stop(); } else { recCleanup(); }
  }
  function recUpload(r, blob) {
    var dur = Math.round((Date.now() - r.start) / 1000);
    if (dur < 1) { toast('说话时间太短'); return; }
    dur = Math.min(60, dur);
    toast('发送中...');
    var ext = /ogg/.test(blob.type) ? 'ogg' : /mp4/.test(blob.type) ? 'm4a' : 'webm';
    fetch('/api/files?name=' + encodeURIComponent('voice.' + ext), {
      method: 'POST',
      headers: { Authorization: 'Bearer ' + S.token, 'Content-Type': blob.type.split(';')[0] },
      body: blob
    }).then(function (res) { return res.json().then(function (j) { return { ok: res.ok, j: j }; }); })
      .then(function (res) {
        if (!res.ok) { toast(res.j.error || '语音上传失败'); return; }
        $('toast').classList.add('hidden');
        queue(r.convId, 5, { fileId: res.j.fileId, duration: dur, size: res.j.size }, '[语音] ' + dur + '"');
      }).catch(function () { toast('语音上传失败'); });
  }
  function recStart() {
    var c = S.convs[S.cur];
    if (!c || rec) { return; }
    if (!navigator.mediaDevices || !window.MediaRecorder) { toast('浏览器不支持录音(需 https 或 localhost)'); return; }
    navigator.mediaDevices.getUserMedia({ audio: true }).then(function (stream) {
      var mime = recMime(), mr;
      try { mr = mime ? new MediaRecorder(stream, { mimeType: mime }) : new MediaRecorder(stream); }
      catch (e) { stream.getTracks().forEach(function (t) { t.stop(); }); toast('无法开始录音'); return; }
      var r = rec = { mr: mr, stream: stream, chunks: [], start: Date.now(), convId: c.id, send: false, timer: 0 };
      mr.addEventListener('dataavailable', function (e) { if (e.data && e.data.size) { r.chunks.push(e.data); } });
      mr.addEventListener('stop', function () {
        var blob = new Blob(r.chunks, { type: mr.mimeType || mime || 'audio/webm' });
        var go = r.send;
        if (rec === r) { recCleanup(); }
        if (go) { recUpload(r, blob); }
      });
      mr.start();
      $('recBar').classList.remove('hidden');
      $('recTime').textContent = '0:00';
      r.timer = setInterval(function () {
        var s = Math.floor((Date.now() - r.start) / 1000);
        $('recTime').textContent = Math.floor(s / 60) + ':' + ('0' + (s % 60)).slice(-2);
        if (s >= 60) { recFinish(true); }
      }, 250);
    }).catch(function () { toast('无法使用麦克风,请检查权限'); });
  }
  $('micBtn').addEventListener('click', function () { if (rec) { recFinish(true); } else { recStart(); } });
  $('recCancel').addEventListener('click', function () { recFinish(false); });
  $('recSend').addEventListener('click', function () { recFinish(true); });

  // ---------- 位置 ----------
  function closeLoc() { $('locModal').classList.add('hidden'); }
  $('locBtn').addEventListener('click', function () {
    if (!S.convs[S.cur]) { return; }
    $('locError').textContent = '';
    $('locModal').classList.remove('hidden');
  });
  $('locCancel').addEventListener('click', closeLoc);
  $('locGet').addEventListener('click', function () {
    if (!navigator.geolocation) { $('locError').textContent = '浏览器不支持定位'; return; }
    $('locError').textContent = '定位中...';
    navigator.geolocation.getCurrentPosition(function (pos) {
      $('locLat').value = pos.coords.latitude.toFixed(6);
      $('locLng').value = pos.coords.longitude.toFixed(6);
      $('locError').textContent = '';
    }, function (err) {
      $('locError').textContent = '定位失败:' + (err && err.message ? err.message : '请手动输入经纬度');
    }, { enableHighAccuracy: false, timeout: 10000 });
  });
  $('locOk').addEventListener('click', function () {
    var c = S.convs[S.cur];
    var lat = parseFloat($('locLat').value), lng = parseFloat($('locLng').value);
    if (!c) { return; }
    if (isNaN(lat) || isNaN(lng) || Math.abs(lat) > 90 || Math.abs(lng) > 180) {
      $('locError').textContent = '请填写有效的经纬度'; return;
    }
    var title = $('locTitle').value.trim() || '位置';
    queue(c.id, 6, { lat: lat, lng: lng, title: title, address: $('locAddr').value.trim() }, '[位置] ' + title);
    closeLoc();
  });

  // ---------- 会话菜单:置顶、免打扰 ----------
  function hideCtx() { $('ctxMenu').classList.add('hidden'); }
  function showCtx(x, y, c) {
    var m = $('ctxMenu');
    m.textContent = '';
    [[c.pinned ? '取消置顶' : '置顶', { pinned: !c.pinned }],
     [c.muted ? '关闭免打扰' : '消息免打扰', { muted: !c.muted }]].forEach(function (it) {
      var li = el('li', null, it[0]);
      li.addEventListener('click', function () {
        var o = it[1]; o.type = 'conv_setting'; o.convId = c.id; send(o); hideCtx();
      });
      m.appendChild(li);
    });
    m.classList.remove('hidden');
    m.style.left = Math.max(0, Math.min(x, window.innerWidth - 140)) + 'px';
    m.style.top = Math.max(0, Math.min(y, window.innerHeight - 90)) + 'px';
  }
  document.addEventListener('click', hideCtx);

  // ---------- 新消息提醒:桌面通知和提示音 ----------
  var audioCtx = null;
  function beep() {
    try {
      audioCtx = audioCtx || new (window.AudioContext || window.webkitAudioContext)();
      var o = audioCtx.createOscillator(), g = audioCtx.createGain();
      o.type = 'sine'; o.frequency.value = 880; g.gain.value = 0.05;
      o.connect(g); g.connect(audioCtx.destination);
      o.start(); o.stop(audioCtx.currentTime + 0.12);
    } catch (e) { /* 浏览器不允许时忽略 */ }
  }
  function notifyMsg(m, c) {
    if (c.muted) { return; }
    var watching = S.cur === c.id && !document.hidden;
    if (watching) { return; }
    beep();
    if (document.hidden && window.Notification && Notification.permission === 'granted') {
      try {
        var n = new Notification(convName(c), {
          body: (c.convType === 2 ? m.senderName + ': ' : '') + (m.summary || ''), tag: 'conv' + c.id
        });
        n.onclick = function () { window.focus(); openConv(c.id); n.close(); };
      } catch (e) { /* 忽略 */ }
    }
  }
  document.addEventListener('click', function () {
    if (S.token && window.Notification && Notification.permission === 'default') { Notification.requestPermission(); }
  });

  // ---------- 输入中提示 ----------
  S.typing = {};
  var lastTypingSent = 0;
  function showTyping() {
    var s = $('chatSub'), t = S.cur && S.typing[S.cur];
    s.textContent = t ? (S.convs[S.cur].convType === 2 ? t.name + ' ' : '') + '正在输入...' : '';
    s.classList.toggle('typing', !!t);
  }
  function onTyping(m) {
    var old = S.typing[m.convId];
    if (old) { clearTimeout(old.timer); }
    S.typing[m.convId] = { name: m.name, timer: setTimeout(function () { delete S.typing[m.convId]; showTyping(); }, 4000) };
    showTyping();
  }

  // ---------- 草稿 ----------
  function draftKey() { return 'draft:' + (S.me ? S.me.id : 0); }
  function loadDrafts() {
    try { S.drafts = JSON.parse(localStorage.getItem(draftKey()) || '{}') || {}; } catch (e) { S.drafts = {}; }
  }
  function saveDraft() {
    if (!S.cur || !S.me) { return; }
    if (!S.drafts) { loadDrafts(); }
    var v = $('input').value;
    if (v) { S.drafts[S.cur] = v; } else { delete S.drafts[S.cur]; }
    try { localStorage.setItem(draftKey(), JSON.stringify(S.drafts)); } catch (e) { /* 忽略 */ }
  }

  // ---------- @成员选择 ----------
  var atState = { items: [], sel: 0, start: -1 };
  function hideAt() { $('atPanel').classList.add('hidden'); atState = { items: [], sel: 0, start: -1 }; }
  function atCandidates(c) {
    var src = S.members[c.id] ? S.members[c.id].map(function (u) { return { id: u.userId, name: u.name }; }) : S.users;
    return src;
  }
  function renderAt() {
    var ul = $('atPanel');
    ul.textContent = '';
    atState.items.forEach(function (u, i) {
      var li = el('li', i === atState.sel ? 'sel' : null, u.name);
      li.addEventListener('mousedown', function (e) { e.preventDefault(); pickAt(i); });
      ul.appendChild(li);
    });
    ul.classList.remove('hidden');
  }
  function pickAt(i) {
    var u = atState.items[i], t = $('input');
    if (!u) { return; }
    var pos = t.selectionStart, ins = '@' + u.name + ' ';
    t.value = t.value.slice(0, atState.start) + ins + t.value.slice(pos);
    t.selectionStart = t.selectionEnd = atState.start + ins.length;
    hideAt(); t.focus(); saveDraft();
  }
  function atCheck() {
    var c = S.convs[S.cur];
    if (!c || c.convType !== 2) { hideAt(); return; }
    var t = $('input'), pos = t.selectionStart;
    var m = /@([^\s@]*)$/.exec(t.value.slice(0, pos));
    if (!m) { hideAt(); return; }
    var kw = m[1].toLowerCase();
    var list = atCandidates(c).filter(function (u) {
      return u.id !== S.me.id && u.name.toLowerCase().indexOf(kw) >= 0;
    }).slice(0, 8);
    if (isOwner(c) && !c.lobby && '所有人'.indexOf(kw) >= 0) { list.unshift({ id: -1, name: '所有人', all: true }); }
    if (!list.length) { hideAt(); return; }
    atState = { items: list, sel: 0, start: pos - m[0].length };
    renderAt();
  }
  function atKey(e) {
    if ($('atPanel').classList.contains('hidden') || !atState.items.length || e.isComposing) { return false; }
    var n = atState.items.length;
    if (e.key === 'ArrowDown') { atState.sel = (atState.sel + 1) % n; renderAt(); }
    else if (e.key === 'ArrowUp') { atState.sel = (atState.sel + n - 1) % n; renderAt(); }
    else if (e.key === 'Enter' || e.key === 'Tab') { pickAt(atState.sel); }
    else if (e.key === 'Escape') { hideAt(); }
    else { return false; }
    e.preventDefault();
    return true;
  }
  $('input').addEventListener('input', function () {
    var now = Date.now();
    if (S.cur && $('input').value && now - lastTypingSent > 3000) { lastTypingSent = now; send({ type: 'typing', convId: S.cur }); }
    saveDraft(); atCheck();
  });
  $('input').addEventListener('blur', function () { setTimeout(hideAt, 150); });

  // ---------- 多选和转发 ----------
  var MAX_SEL = 30, MAX_FWD_TARGETS = 5, fwdMsgs = [], fwdMerge = false;
  S.selecting = false; S.sel = {};
  function selCount() { return Object.keys(S.sel).length; }
  function updateSelBar() {
    $('selCount').textContent = '已选择 ' + selCount() + ' 条';
    $('selFwd').disabled = !selCount();
    $('selMerge').disabled = !selCount();
  }
  function enterSelect(seq) {
    S.selecting = true; S.sel = {};
    if (seq) { S.sel[seq] = true; }
    $('composer').classList.add('selecting');
    updateSelBar(); renderMsgs(false);
  }
  function exitSelect() {
    if (!S.selecting) { return; }
    S.selecting = false; S.sel = {};
    $('composer').classList.remove('selecting');
    if (S.cur) { renderMsgs(false); }
  }
  function toggleSel(seq) {
    if (S.sel[seq]) { delete S.sel[seq]; }
    else if (selCount() >= MAX_SEL) { toast('一次最多选择 ' + MAX_SEL + ' 条'); return; }
    else { S.sel[seq] = true; }
    updateSelBar(); renderMsgs(false);
  }
  $('selCancel').addEventListener('click', exitSelect);
  $('selFwd').addEventListener('click', function () {
    var list = (S.msgs[S.cur] || []).filter(function (m) { return S.sel[m.seq]; });
    if (list.length) { openForward(list, false); }
  });
  $('selMerge').addEventListener('click', function () {
    var list = (S.msgs[S.cur] || []).filter(function (m) { return S.sel[m.seq]; });
    if (list.length) { openForward(list, true); }
  });
  function openForward(list, merge) {
    fwdMerge = !!merge;
    fwdMsgs = list.filter(function (m) { return m.seq && m.status !== 1; });
    if (!fwdMsgs.length) { return; }
    $('fwdTitle').textContent = (fwdMerge ? '合并转发 ' : '转发 ') + fwdMsgs.length + ' 条消息';
    $('fwdError').textContent = '';
    var ul = $('fwdPick');
    ul.textContent = '';
    Object.keys(S.convs).map(function (k) { return S.convs[k]; })
      .sort(function (a, b) { return (b.lastMsgAt || 0) - (a.lastMsgAt || 0); })
      .forEach(function (c) {
        var li = el('li'), lb = el('label'), cb = document.createElement('input');
        cb.type = 'checkbox'; cb.value = c.id;
        lb.appendChild(cb); lb.appendChild(document.createTextNode(convName(c)));
        li.appendChild(lb); ul.appendChild(li);
      });
    $('fwdModal').classList.remove('hidden');
  }
  function closeForward() { $('fwdModal').classList.add('hidden'); }
  $('fwdCancel').addEventListener('click', closeForward);
  function forwardSummary(m) {
    var p = m.payload || {};
    if (m.msgType === 1) { return (p.text || '').substring(0, 60); }
    if (m.msgType === 2) { return '[图片]'; }
    return '[文件] ' + (p.name || '');
  }
  function mergedItemText(it) {
    if (it.msgType === 2) { return '[图片]'; }
    if (it.msgType === 3) { return '[文件] ' + (it.name || ''); }
    return (it.text || '').replace(/\n/g, ' ').substring(0, 40);
  }
  function mergedPayload(list) {
    var c = S.convs[S.cur];
    var names = {};
    list.forEach(function (m) { names[m.senderName] = true; });
    var ns = Object.keys(names);
    var title = c && c.convType === 2 ? '群聊的聊天记录' : (ns.length > 1 ? ns[0] + '和' + ns[1] + '的聊天记录' : ns[0] + '的聊天记录');
    return {
      title: title,
      items: list.map(function (m) {
        return { convId: m.convId, seq: m.seq };
      })
    };
  }
  function openMerged(p) {
    $('mergedTitle').textContent = p.title || '聊天记录';
    var box = $('mergedList');
    box.textContent = '';
    (p.items || []).forEach(function (it) {
      var row = el('div', 'mrow');
      var head = el('div', 'mhead');
      head.appendChild(el('span', 'mname', it.senderName || ''));
      head.appendChild(el('span', 'mtime', it.time ? fmtSep(it.time) : ''));
      row.appendChild(head);
      if (it.msgType === 2) {
        var img = document.createElement('img');
        img.src = fileUrl(it.fileId); img.alt = it.name || '图片';
        img.addEventListener('click', function () { openLightbox(fileUrl(it.fileId)); });
        row.appendChild(img);
      } else if (it.msgType === 3) {
        var a = el('a', 'mfile', '[文件] ' + (it.name || '') + ' (' + fmtSize(it.size || 0) + ')');
        a.href = fileUrl(it.fileId); a.target = '_blank'; a.rel = 'noopener';
        row.appendChild(a);
      } else {
        row.appendChild(el('div', 'mtext', it.text || ''));
      }
      box.appendChild(row);
    });
    $('mergedModal').classList.remove('hidden');
  }
  $('mergedClose').addEventListener('click', function () { $('mergedModal').classList.add('hidden'); });
  $('fwdOk').addEventListener('click', function () {
    var ids = Array.prototype.map.call($('fwdPick').querySelectorAll('input:checked'), function (i) { return Number(i.value); });
    if (!ids.length) { $('fwdError').textContent = '请选择转发的会话'; return; }
    if (ids.length > MAX_FWD_TARGETS) { $('fwdError').textContent = '一次最多转发给 ' + MAX_FWD_TARGETS + ' 个会话'; return; }
    var n = 0;
    if (fwdMerge) {
      var bad = fwdMsgs.some(function (m) { return m.msgType < 1 || m.msgType > 3; });
      if (bad) { $('fwdError').textContent = '所选消息包含不支持合并的类型'; return; }
      var mp = mergedPayload(fwdMsgs);
      ids.forEach(function (cid) {
        setTimeout(function () {
          queue(cid, 4, JSON.parse(JSON.stringify(mp)), '[聊天记录] ' + mp.title);
        }, 200 * n++);
      });
      toast('已转发');
      closeForward(); exitSelect();
      return;
    }
    ids.forEach(function (cid) {
      fwdMsgs.forEach(function (m) {
        setTimeout(function () {
          queue(cid, m.msgType, JSON.parse(JSON.stringify(m.payload || {})), forwardSummary(m));
        }, 200 * n++);
      });
    });
    toast('已转发');
    closeForward(); exitSelect();
  });
  document.addEventListener('keydown', function (e) {
    if (e.key !== 'Escape') { return; }
    closeForward(); exitSelect();
    $('mergedModal').classList.add('hidden');
    $('noticeModal').classList.add('hidden');
    closeLoc();
    if (rec) { recFinish(false); }
  });

  // ---------- 粘贴和拖拽上传 ----------
  $('input').addEventListener('paste', function (e) {
    var items = (e.clipboardData && e.clipboardData.items) || [];
    for (var i = 0; i < items.length; i++) {
      if (items[i].kind === 'file' && items[i].type.indexOf('image/') === 0) {
        var f = items[i].getAsFile();
        if (f) { e.preventDefault(); upload(f, true); return; }
      }
    }
  });
  function hasFiles(e) { return e.dataTransfer && Array.prototype.indexOf.call(e.dataTransfer.types || [], 'Files') >= 0; }
  $('chat').addEventListener('dragover', function (e) { if (hasFiles(e)) { e.preventDefault(); } });
  $('chat').addEventListener('drop', function (e) {
    if (!hasFiles(e)) { return; }
    e.preventDefault();
    var f = e.dataTransfer.files && e.dataTransfer.files[0];
    if (f && S.cur) { upload(f, /^image\/(png|jpeg|gif|webp)$/.test(f.type)); }
  });

  // ---------- 上传 ----------
  var MAX_UPLOAD = 10 * 1024 * 1024;
  function openLightbox(src) {
    var lb = $('lightbox');
    lb.querySelector('img').src = src;
    lb.classList.remove('hidden');
  }
  function closeLightbox() { $('lightbox').classList.add('hidden'); $('lightbox').querySelector('img').src = ''; }
  $('lightbox').addEventListener('click', closeLightbox);
  document.addEventListener('keydown', function (e) { if (e.key === 'Escape') { closeLightbox(); } });
  function readSize(file, cb) {
    var url = URL.createObjectURL(file), im = new Image();
    im.onload = function () { var r = { width: im.naturalWidth, height: im.naturalHeight }; URL.revokeObjectURL(url); cb(r); };
    im.onerror = function () { URL.revokeObjectURL(url); cb({}); };
    im.src = url;
  }
  function upload(file, isImage) {
    if (isImage && file) { readSize(file, function (sz) { doUpload(file, isImage, sz); }); } else { doUpload(file, isImage, {}); }
  }
  function doUpload(file, isImage, sz) {
    var c = S.convs[S.cur];
    if (!c || !file) { return; }
    if (file.size > MAX_UPLOAD) { toast('文件不能超过 10MB'); return; }
    var convId = c.id;
    toast('上传中...');
    fetch('/api/files?name=' + encodeURIComponent(file.name), {
      method: 'POST',
      headers: { Authorization: 'Bearer ' + S.token, 'Content-Type': file.type || 'application/octet-stream' },
      body: file
    }).then(function (r) { return r.json().then(function (j) { return { ok: r.ok, j: j }; }); })
      .then(function (res) {
        if (!res.ok) { toast(res.j.error || '上传失败'); return; }
        $('toast').classList.add('hidden');
        var p = { fileId: res.j.fileId, name: res.j.name, size: res.j.size };
        if (sz.width && sz.height) { p.width = sz.width; p.height = sz.height; }
        queue(convId, isImage ? 2 : 3, p, isImage ? '[图片]' : '[文件] ' + res.j.name);
      }).catch(function () { toast('上传失败'); });
  }
  function bindPick(btn, input, isImage) {
    btn.addEventListener('click', function () { input.click(); });
    input.addEventListener('change', function () {
      var f = input.files && input.files[0];
      input.value = '';
      upload(f, isImage);
    });
  }
  bindPick($('imgBtn'), $('imgInput'), true);
  bindPick($('fileBtn'), $('fileInput'), false);

  // ---------- 新建群聊 ----------
  function renderPick() {
    var ul = $('pickList');
    if (!ul) { return; }
    var checked = {};
    Array.prototype.forEach.call(ul.querySelectorAll('input:checked'), function (i) { checked[i.value] = true; });
    ul.textContent = '';
    S.users.forEach(function (u) {
      if (S.me && u.id === S.me.id) { return; }
      var li = el('li'), lb = el('label');
      var cb = document.createElement('input');
      cb.type = 'checkbox'; cb.value = u.id; cb.checked = !!checked[u.id];
      lb.appendChild(cb); lb.appendChild(document.createTextNode(u.name));
      li.appendChild(lb); ul.appendChild(li);
    });
  }
  $('newGroupBtn').addEventListener('click', function () {
    $('groupName').value = ''; $('groupError').textContent = '';
    send({ type: 'users' }); renderPick();
    $('modal').classList.remove('hidden');
  });
  $('groupCancel').addEventListener('click', function () { $('modal').classList.add('hidden'); });
  $('groupOk').addEventListener('click', function () {
    var name = $('groupName').value.trim(), ids = [];
    Array.prototype.forEach.call($('pickList').querySelectorAll('input:checked'), function (i) { ids.push(Number(i.value)); });
    if (!name) { $('groupError').textContent = '请输入群名称'; return; }
    if (!ids.length) { $('groupError').textContent = '至少选择一位成员'; return; }
    send({ type: 'create_group', name: name, userIds: ids });
    $('modal').classList.add('hidden');
  });

  // ---------- 群管理 ----------
  function isOwner(c) { return !!(S.me && c && c.ownerId === S.me.id); }
  function groupOp(obj) { obj.convId = S.cur; send(obj); }
  function closeGroupPanel() { $('groupPanel').classList.add('hidden'); }
  function onConvChanged(id) {
    if (S.convs[id].convType === 2) { delete S.members[id]; }
    if (S.cur !== id) { return; }
    $('chatTitle').textContent = convName(S.convs[id]);
    if (S.convs[id].convType === 2) { send({ type: 'group_members', convId: id }); }
    if (!$('groupPanel').classList.contains('hidden')) {
      renderGroupPanel();
    }
  }
  function onConvRemoved(id) {
    var name = S.convs[id] ? convName(S.convs[id]) : '该群聊';
    Object.keys(S.pending).forEach(function (key) {
      if (S.pending[key].convId === id) { clearTimeout(S.pending[key].timer); delete S.pending[key]; }
    });
    delete S.convs[id]; delete S.msgs[id]; delete S.loaded[id]; delete S.members[id];
    delete S.reads[id]; delete S.readMembers[id]; delete S.hasMore[id]; delete S.vh[id];
    delete S.reported[id];
    cancelReadTimer(id);
    if (readRetries[id]) { clearTimeout(readRetries[id]); delete readRetries[id]; }
    Object.keys(historyRetries).forEach(function (key) {
      if (key.indexOf(id + ':') === 0) { clearTimeout(historyRetries[key]); delete historyRetries[key]; }
    });
    if (syncing[id]) { clearTimeout(syncing[id].timer); delete syncing[id]; }
    if (sessionStorage.getItem('curConv') === String(id)) { sessionStorage.removeItem('curConv'); }
    if (S.cur === id) {
      S.cur = null; closeGroupPanel();
      $('composer').classList.add('hidden');
      $('chatTitle').textContent = ''; $('infoBtn').classList.add('hidden');
      $('msgs').textContent = '';
      syncPane();
    }
    renderList();
    toast('你已不在「' + name + '」中');
  }
  $('infoBtn').addEventListener('click', function () {
    var p = $('groupPanel');
    if (!p.classList.contains('hidden')) { closeGroupPanel(); return; }
    p.classList.remove('hidden');
    send({ type: 'group_members', convId: S.cur });
    renderGroupPanel();
  });
  function panelRow(label, node) {
    var r = el('div', 'gp-row');
    r.appendChild(el('span', 'gp-label', label));
    r.appendChild(node);
    return r;
  }
  function renderGroupPanel() {
    var p = $('groupPanel'), c = S.convs[S.cur];
    if (!c || p.classList.contains('hidden')) { return; }
    var owner = isOwner(c), list = S.members[c.id] || [];
    p.textContent = '';
    var head = el('div', 'gp-head');
    head.appendChild(el('b', null, '群聊信息(' + list.length + ')'));
    var x = el('button', 'gp-x', '\u00d7'); x.addEventListener('click', closeGroupPanel);
    head.appendChild(x); p.appendChild(head);

    var grid = el('ul', 'gp-members');
    list.forEach(function (u) {
      var li = el('li', 'gp-member');
      li.appendChild(avatar(u.name));
      li.appendChild(el('span', 'gp-name', u.name));
      if (u.role === 2) { li.appendChild(el('em', 'gp-tag', '群主')); }
      if (owner && S.me && u.userId !== S.me.id && !c.lobby) {
        var t = el('button', 'gp-act', '转让');
        t.addEventListener('click', function () {
          if (confirm('确定将群主转让给 ' + u.name + ' 吗?')) { groupOp({ type: 'group_transfer', userId: u.userId }); }
        });
        var k = el('button', 'gp-act danger', '移出');
        k.addEventListener('click', function () {
          if (confirm('确定将 ' + u.name + ' 移出群聊吗?')) { groupOp({ type: 'group_kick', userId: u.userId }); }
        });
        li.appendChild(t); li.appendChild(k);
      }
      grid.appendChild(li);
    });
    p.appendChild(grid);
    if (!c.lobby) {
      var inv = el('button', 'gp-invite', '+ 邀请成员');
      inv.addEventListener('click', openInvite);
      p.appendChild(inv);
    }

    var nameBox = el('div', 'gp-edit');
    if (owner && !c.lobby) {
      var ni = el('input'); ni.type = 'text'; ni.maxLength = 30; ni.value = c.name || '';
      var nb = el('button', 'gp-save', '保存');
      nb.addEventListener('click', function () {
        var v = ni.value.trim();
        if (v && v !== c.name) { groupOp({ type: 'group_rename', name: v }); }
      });
      nameBox.appendChild(ni); nameBox.appendChild(nb);
    } else {
      nameBox.appendChild(el('span', 'gp-text', c.name || ''));
    }
    p.appendChild(panelRow('群聊名称', nameBox));

    if (!c.lobby) {
      var nt = el('div', 'gp-edit col');
      if (owner) {
        var ta = el('textarea'); ta.maxLength = 500; ta.value = c.notice || ''; ta.placeholder = '未设置群公告';
        var sb = el('button', 'gp-save', '发布');
        sb.addEventListener('click', function () { groupOp({ type: 'group_notice', text: ta.value }); });
        nt.appendChild(ta); nt.appendChild(sb);
      } else {
        nt.appendChild(el('span', 'gp-text', c.notice || '暂无群公告'));
      }
      p.appendChild(panelRow('群公告', nt));
      var nh = el('button', 'gp-invite', '历史公告');
      nh.addEventListener('click', function () { send({ type: 'notice_history', convId: c.id }); });
      p.appendChild(nh);
      var q = el('button', 'gp-quit', '退出群聊');
      q.addEventListener('click', function () {
        if (owner) { toast('群主需先转让群主身份才能退出'); return; }
        if (confirm('确定退出该群聊吗?')) { groupOp({ type: 'group_quit' }); }
      });
      p.appendChild(q);
    }
  }
  function showNoticeHistory(m) {
    var ul = $('noticeList');
    ul.textContent = '';
    var list = m.notices || [];
    if (!list.length) { ul.appendChild(el('li', 'mrow', '暂无历史公告')); }
    list.forEach(function (n) {
      var li = el('li', 'mrow');
      li.appendChild(el('div', 'mhead', (n.author || '') + '  ' + fmtTime(n.createdAt)));
      li.appendChild(el('div', 'mtext', n.content || ''));
      ul.appendChild(li);
    });
    $('noticeModal').classList.remove('hidden');
  }
  $('noticeClose').addEventListener('click', function () { $('noticeModal').classList.add('hidden'); });
  function renderInvite() {
    var ul = $('invitePick');
    if ($('inviteModal').classList.contains('hidden')) { return; }
    var checked = {}, inGroup = {};
    Array.prototype.forEach.call(ul.querySelectorAll('input:checked'), function (i) { checked[i.value] = true; });
    (S.members[S.cur] || []).forEach(function (u) { inGroup[u.userId] = true; });
    ul.textContent = '';
    S.users.forEach(function (u) {
      if (inGroup[u.id]) { return; }
      var li = el('li'), lb = el('label');
      var cb = document.createElement('input');
      cb.type = 'checkbox'; cb.value = u.id; cb.checked = !!checked[u.id];
      lb.appendChild(cb); lb.appendChild(document.createTextNode(u.name));
      li.appendChild(lb); ul.appendChild(li);
    });
    $('inviteError').textContent = ul.children.length ? '' : '没有可邀请的用户';
  }
  function openInvite() {
    $('inviteModal').classList.remove('hidden');
    send({ type: 'users' });
    renderInvite();
  }
  $('inviteCancel').addEventListener('click', function () { $('inviteModal').classList.add('hidden'); });
  $('inviteOk').addEventListener('click', function () {
    var ids = [];
    Array.prototype.forEach.call($('invitePick').querySelectorAll('input:checked'), function (i) { ids.push(Number(i.value)); });
    if (!ids.length) { $('inviteError').textContent = '请选择要邀请的成员'; return; }
    groupOp({ type: 'group_add', userIds: ids });
    $('inviteModal').classList.add('hidden');
  });

  // ---------- 启动 ----------
  if (S.token) { start(); } else { show('login'); }


})();
