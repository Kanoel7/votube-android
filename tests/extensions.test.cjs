const test = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { runInNewContext } = require('node:vm');
const { webcrypto, createHash } = require('node:crypto');

const id = '094y1Z2wpJg';
const segments = [{UUID:'a', category:'sponsor', actionType:'skip', segment:[2,12], videoDuration:100}];
const reply = (request, items = segments) => request.onload({status:200, responseText:
  JSON.stringify([{videoID:'notTheVideo',segments:[]}, {videoID:id,segments:items}])});

function player() {
  const values = new Map(), listeners = new Map(), requests = [], nodes = new Set();
  class Element {
    constructor() { this.style = {}; this.children = []; }
    appendChild(child) { nodes.add(child); this.children.push(child); }
    remove() { nodes.delete(this); this.children.forEach(c => c.remove()); }
    addEventListener(name, fn) { this[name] = fn; }
    setAttribute() {}
  }
  const body = new Element(), bar = new Element();
  const video = {currentTime:3, duration:100};
  const find = id => [...nodes].find(n => n.id === id);
  const byClass = name => [...nodes].filter(n => n.className === name.slice(1));
  const document = {
    body, head:body, documentElement:body, getElementById:find, createElement:()=>new Element(),
    querySelector(s) {
      if (s.startsWith('.ad-showing')) return this.ad;
      if (s.endsWith('video')) return video;
      return byClass(s)[0];
    },
    querySelectorAll: s => s.startsWith('.ytp-progress') ? [bar] : byClass(s),
    addEventListener(name, listener) { this[name] = listener; }
  };
  const ctx = {URL, crypto:webcrypto, TextEncoder, location:{href:'https://m.youtube.com/watch?v='+id},
    __votubeGmBridgeReady:true, document, getComputedStyle:()=>({position:'relative'}),
    GM_addValueChangeListener:(key, fn)=>listeners.set(key,fn),
    GM_getValue:(key, fallback)=>values.get(key) ?? fallback,
    GM_xmlhttpRequest:r=>requests.push(r), setInterval(){}, setTimeout(){}, clearTimeout(){}};
  runInNewContext(readFileSync('app/src/main/assets/votube_extensions.js','utf8'),ctx);
  async function set(name, value) {
    const key = 'votube_'+name;
    values.set(key,value);
    listeners.get(key)();
    await new Promise(resolve => setTimeout(resolve,15));
  }
  return {document,video,find,byClass,set,requests,ctx};
}

test('opt-in prefix lookup, markers, optional skip, undo and navigation', async () => {
  const p = player();
  assert.equal(p.requests.length,0);
  await p.set('sb_enabled',true);
  const request = p.requests[0];
  assert.ok(request.anonymous);
  assert.ok(!request.url.includes(id));
  assert.equal(new URL(request.url).pathname, '/api/skipSegments/'+createHash('sha256').update(id).digest('hex').slice(0,4));
  reply(request);
  assert.equal(p.byClass('.votube-sb-seg')[0].style.left,'2.000%');
  assert.equal(p.video.currentTime,3);
  await p.set('sb_auto_skip',true);
  p.document.ad = true;
  p.document.timeupdate();
  assert.equal(p.video.currentTime,3);
  p.document.ad = false;
  p.document.timeupdate();
  assert.equal(p.video.currentTime,12);
  p.byClass('.votube-sb-undo')[0].click({stopPropagation(){}});
  p.document.timeupdate();
  assert.equal(p.video.currentTime,2);
  p.ctx.location.href = 'https://www.youtube.com/';
  p.document.timeupdate();
  assert.equal(p.byClass('.votube-sb-bar').length,0);
});

test('obsolete responses and disabled categories cannot trigger a skip', async () => {
  const p = player();
  await p.set('sb_enabled',true);
  await p.set('sb_auto_skip',true);
  await p.set('sb_cat_sponsor',false);
  reply(p.requests[0]);
  reply(p.requests[1]);
  assert.equal(p.video.currentTime,3);
  await p.set('sb_enabled',false);
  reply(p.requests[0]);
  assert.equal(p.byClass('.votube-sb-bar').length,0);
  await p.set('highlight_skip',true);
  assert.match(p.find('votube-skip-highlight').textContent,/outline/);
  await p.set('highlight_skip',false);
  assert.equal(p.find('votube-skip-highlight'),undefined);
  assert.equal(p.video.currentTime,3);
});
