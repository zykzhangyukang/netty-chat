// Smoke test: node scripts/smoke.js [baseUrl]. Needs Node 22+ (global WebSocket/fetch).
const base = process.argv[2] || 'http://localhost:8080';
const assert = (c, m) => { if (!c) { console.error('FAIL: ' + m); process.exit(1); } console.log('ok  ' + m); };
const sleep = (ms) => new Promise(r => setTimeout(r, ms));
const tag = Date.now().toString(36);

async function login(u) {
  const r = await fetch(base + '/api/login', { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: u, password: 'pw123456' }) });
  const j = await r.json(); assert(r.ok && j.token, 'login ' + u); return j.token;
}
function client(token) {
  const ws = new WebSocket(base.replace('http', 'ws') + '/ws?token=' + token);
  const c = { ws, got: [], waiters: [] };
  ws.onmessage = e => {
    const m = JSON.parse(e.data); c.got.push(m);
    c.waiters = c.waiters.filter(w => !(w.p(m) && (w.r(m), true)));
  };
  c.send = o => ws.send(JSON.stringify(o));
  c.wait = (p, ms = 3000) => new Promise((res, rej) => {
    const hit = c.got.find(p); if (hit) { return res(hit); }
    c.waiters.push({ p, r: res }); setTimeout(() => rej(new Error('timeout waiting')), ms);
  });
  return new Promise(res => { ws.onopen = () => res(c); });
}

(async () => {
  const a = 'alice' + tag, b = 'bob' + tag;
  const ta = await login(a), tb = await login(b);
  const ca = await client(ta), cb = await client(tb);
  const ia = await ca.wait(m => m.type === 'init'); const ib = await cb.wait(m => m.type === 'init');
  assert(ia.me.name === a, 'init me');
  ca.send({ type: 'open_single', userId: ib.me.id });
  const opened = await ca.wait(m => m.type === 'opened'); const conv = opened.convId;
  assert(conv, 'open single conv');
  ca.send({ type: 'send', convId: conv, clientMsgId: 'c1', msgType: 1, payload: { text: 'hello' } });
  const ack = await ca.wait(m => m.type === 'ack'); assert(ack.seq === 1, 'ack seq=1');
  ca.send({ type: 'history', convId: conv, beforeSeq: 1 });
  const page = await ca.wait(m => m.type === 'history' && m.convId === conv);
  assert(page.beforeSeq === 1, 'history response includes requested page cursor');
  const recv = await cb.wait(m => m.type === 'msg' && m.msg.clientMsgId === 'c1');
  assert(recv.msg.payload.text === 'hello', 'bob receives text');
  ca.send({ type: 'send', convId: conv, clientMsgId: 'c1', msgType: 1, payload: { text: 'hello' } });
  await sleep(300);
  assert(ca.got.filter(m => m.type === 'ack' && m.clientMsgId === 'c1').every(m => m.seq === 1), 'dedup same seq');
  assert(cb.got.filter(m => m.type === 'msg' && m.msg.clientMsgId === 'c1').length === 1, 'dedup no double delivery');
  cb.send({ type: 'read', convId: conv, seq: 1 });
  const rc = await ca.wait(m => m.type === 'receipt' && m.convId === conv);
  assert(rc.seq === 1 && rc.userId === ib.me.id, 'alice gets read receipt');
  const up = await fetch(base + '/api/files?name=a.txt', { method: 'POST', headers: { Authorization: 'Bearer ' + ta, 'Content-Type': 'text/plain' }, body: 'file-body' });
  const uj = await up.json(); assert(up.ok && uj.fileId, 'upload');
  ca.send({ type: 'send', convId: conv, clientMsgId: 'c2', msgType: 3, payload: { fileId: uj.fileId, name: 'a.txt', size: 9 } });
  await cb.wait(m => m.type === 'msg' && m.msg.clientMsgId === 'c2');
  const dl = await fetch(base + '/api/files/' + uj.fileId + '?token=' + tb); const body = await dl.text();
  assert(dl.ok && body === 'file-body', 'bob downloads file');
  assert(dl.headers.get('cache-control') === 'no-store', 'authenticated downloads are not cached');
  ca.send({ type: 'recall', convId: conv, seq: 1 });
  const op = await cb.wait(m => m.type === 'msg_op'); assert(op.msg.status === 1, 'recall delivered');
  cb.send({ type: 'recall', convId: conv, seq: 2 });
  await ca.wait(m => m.type === 'error' || true); 
  cb.send({ type: 'create_group', name: 'g' + tag, userIds: [ia.me.id] });
  const g = await cb.wait(m => m.type === 'opened' && m.convId !== conv); 
  cb.send({ type: 'send', convId: g.convId, clientMsgId: 'g1', msgType: 1, payload: { text: 'hi @' + a }, mentions: [ia.me.id] });
  const gm = await ca.wait(m => m.type === 'msg' && m.msg.clientMsgId === 'g1'); assert(gm.msg.convId === g.convId, 'group msg delivered');
  const ca2 = await client(ta); const init2 = await ca2.wait(m => m.type === 'init');
  const gc = init2.convs.find(c => c.id === g.convId); assert(gc && gc.lastAtSeq === gm.msg.seq && gc.unread >= 1, 'mention tracked, unread counted');
  // ---- search ----
  let searchId = 0;
  const sr = async (c, kw, extra) => { c.got.length = 0;
    const requestId = ++searchId;
    c.send(Object.assign({ type: 'search', keyword: kw, requestId }, extra));
    const result = await c.wait(m => m.type === 'search');
    assert(result.requestId === requestId, 'search response identifies request');
    return result; };
  cb.send({ type: 'send', convId: g.convId, clientMsgId: 's1', msgType: 1, payload: { text: '今天开会讨论项目进度' + tag } });
  cb.send({ type: 'send', convId: g.convId, clientMsgId: 's2', msgType: 1, payload: { text: '100% done_ok' } });
  await ca.wait(m => m.type === 'msg' && m.msg.clientMsgId === 's2');
  assert((await sr(ca, '项目进度' + tag)).msgs.length === 1, 'search trigram (>=3 chars)');
  assert((await sr(ca, '开会')).msgs.some(m => m.clientMsgId === 's1'), 'search short keyword (LIKE)');
  assert((await sr(ca, '开会', { convId: g.convId })).msgs.length === 1, 'search within conv');
  assert((await sr(ca, '0% d')).msgs.length === 1, 'search escapes %');
  assert((await sr(ca, '%')).msgs.length === 1, 'search single % is literal');
  assert((await sr(ca, '"x" OR y*')).msgs.length === 0, 'search fts syntax is quoted');
  assert((await sr(ca, 'hello')).msgs.length === 0, 'recalled message not searchable');
  assert((await sr(ca, 'a.txt')).msgs.length === 1, 'search file name');
  const tc = await login('carol' + tag); const cc = await client(tc); const ic = await cc.wait(m => m.type === 'init');
  assert((await sr(cc, '项目进度' + tag)).msgs.length === 0, 'non-member cannot search others');
  cc.got.length = 0; cc.send({ type: 'search', keyword: '开会', convId: g.convId });
  assert((await cc.wait(m => m.type === 'error')).type === 'error', 'search foreign conv rejected');
  // ---- group management ----
  const op2 = async (c, o) => { await sleep(200); c.got.length = 0; c.send(o); };
  const expectErr = async (c, o, label) => { await op2(c, o); const e = await c.wait(m => m.type === 'error'); assert(e.ref === o.type, label + ' (' + e.message + ')'); };
  const G = g.convId;
  await expectErr(cc, { type: 'group_members', convId: G }, 'non-member cannot list members');
  await expectErr(ca, { type: 'group_kick', convId: G, userId: ib.me.id }, 'non-owner cannot kick');
  await expectErr(ca, { type: 'group_rename', convId: G, name: 'x' }, 'non-owner cannot rename');
  await expectErr(ca, { type: 'group_notice', convId: G, text: 'x' }, 'non-owner cannot set notice');
  await op2(cb, { type: 'group_add', convId: G, userIds: [ic.me.id] });
  const added = await cc.wait(m => m.type === 'conv' && m.conv.id === G); assert(added.conv.ownerId === ib.me.id, 'invited user gets conv with owner');
  assert(Object.keys(added.reads).length === 3, 'added member included in read counters');
  await cc.wait(m => m.type === 'msg' && m.msg.convId === G && m.msg.msgType === 900);
  assert((await ca.wait(m => m.type === 'msg' && m.msg.msgType === 900 && /加入/.test(m.msg.payload.text))).msg, 'members see join system msg');
  await expectErr(cb, { type: 'group_add', convId: G, userIds: [ic.me.id] }, 'adding existing member rejected');
  await op2(ca, { type: 'group_members', convId: G });
  assert((await ca.wait(m => m.type === 'group_members')).members.length === 3, 'member list has 3');
  await op2(cb, { type: 'group_kick', convId: G, userId: ic.me.id });
  await cc.wait(m => m.type === 'conv_removed' && m.convId === G); assert(true, 'kicked user gets conv_removed');
  const afterKick = ca.got.filter(m => m.type === 'conv' && m.conv.id === G).slice(-1)[0];
  assert(afterKick && Object.keys(afterKick.reads).length === 2 && !afterKick.reads[ic.me.id],
    'kicked member removed from read counters');
  await expectErr(cc, { type: 'send', convId: G, clientMsgId: 'k1', msgType: 1, payload: { text: 'hi' } }, 'kicked user cannot send');
  assert((await sr(cc, '项目进度' + tag)).msgs.length === 0, 'kicked user cannot search group history');
  await expectErr(cb, { type: 'group_quit', convId: G }, 'owner must transfer before quit');
  await op2(cb, { type: 'group_rename', convId: G, name: 'renamed' + tag });
  assert((await ca.wait(m => m.type === 'conv' && m.conv.name === 'renamed' + tag)).conv, 'rename pushed');
  await op2(cb, { type: 'group_notice', convId: G, text: 'notice-' + tag });
  assert((await ca.wait(m => m.type === 'conv' && m.conv.notice === 'notice-' + tag)).conv, 'notice pushed');
  await op2(cb, { type: 'group_transfer', convId: G, userId: ia.me.id });
  assert((await ca.wait(m => m.type === 'conv' && m.conv.ownerId === ia.me.id)).conv, 'ownership transferred');
  await op2(cb, { type: 'group_quit', convId: G });
  await cb.wait(m => m.type === 'conv_removed' && m.convId === G); assert(true, 'member quit gets conv_removed');
  const lobby = ia.convs.find(c => c.lobby);
  assert(lobby, 'lobby flagged in conv list');
  await expectErr(ca, { type: 'group_quit', convId: lobby.id }, 'cannot quit lobby');
  await expectErr(ca, { type: 'group_rename', convId: lobby.id, name: 'x' }, 'cannot rename lobby');
  await expectErr(ca, { type: 'group_add', convId: lobby.id, userIds: [ic.me.id] }, 'cannot add to lobby');
  await expectErr(ca, { type: 'group_quit', convId: conv }, 'cannot quit single chat');
  const bad = new WebSocket(base.replace('http', 'ws') + '/ws?token=bad');
  await new Promise(r => { bad.onerror = r; bad.onclose = r; }); assert(true, 'bad token rejected');
  const freshToken = await login(a);
  const freshClient = await client(freshToken);
  await freshClient.wait(m => m.type === 'init');
  const closedA = new Promise(r => ca.ws.addEventListener('close', r, { once: true }));
  const closedA2 = new Promise(r => ca2.ws.addEventListener('close', r, { once: true }));
  const logoutResponse = await fetch(base + '/api/logout',
    { method: 'POST', headers: { Authorization: 'Bearer ' + ta } });
  assert(logoutResponse.ok, 'logout succeeds');
  await Promise.race([Promise.all([closedA, closedA2]), sleep(3000).then(() => { throw Error('logout did not close sockets'); })]);
  assert(true, 'logout closes all sockets using the revoked token');
  freshClient.send({ type: 'ping' });
  await freshClient.wait(m => m.type === 'pong');
  assert(true, 'logout preserves other login for the same user');
  for (let i = 0; i < 40; i++) { freshClient.send({ type: 'ping' }); }
  freshClient.send({ type: 'sync', convId: conv, afterSeq: 0 });
  const limited = await freshClient.wait(m => m.type === 'error' && m.ref === 'sync');
  assert(limited.code === 'rate_limited' && limited.convId === conv,
    'rate-limited sync identifies the conversation for retry');
  freshClient.send({ type: 'read', convId: conv, seq: 2 });
  const limitedRead = await freshClient.wait(m => m.type === 'error' && m.ref === 'read');
  assert(limitedRead.code === 'rate_limited' && limitedRead.convId === conv && limitedRead.seq === 2,
    'rate-limited read identifies its conversation and cursor');
  freshClient.send({ type: 'history', convId: conv, beforeSeq: 2 });
  const limitedHistory = await freshClient.wait(m => m.type === 'error' && m.ref === 'history');
  assert(limitedHistory.code === 'rate_limited' && limitedHistory.convId === conv && limitedHistory.beforeSeq === 2,
    'rate-limited history identifies the conversation and page cursor for retry');
  freshClient.send({ type: 'search', keyword: 'hello', requestId: 713 });
  const limitedSearch = await freshClient.wait(m => m.type === 'error' && m.ref === 'search');
  assert(limitedSearch.code === 'rate_limited' && limitedSearch.requestId === 713,
    'rate-limited search identifies its request');
  console.log('ALL PASSED'); process.exit(0);
})().catch(e => { console.error('ERROR', e); process.exit(1); });
