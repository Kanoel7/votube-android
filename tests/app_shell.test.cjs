const test = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { runInNewContext } = require('node:vm');

const source = readFileSync('app/src/main/assets/app_shell.js', 'utf8');

// Exercise capture-phase routing before the document and player finish loading.
function page(role, origin = 'https://m.youtube.com', frame = false) {
  const clicks = [], calls = [];
  class HTMLAnchorElement {
    constructor(href) { this.href = href; this.localName = 'a'; }
  }
  const window = {};
  window.top = frame ? {} : window;
  const context = {
    window, URL, HTMLAnchorElement, location: new URL(origin), document: {},
    MutationObserver: class { observe() {} },
    matchMedia: () => ({ matches: false }),
    addEventListener(type, fn) { if (type === 'click') clicks.push(fn); },
    YttShell: {
      openVideo: (...args) => calls.push(['openVideo', ...args]),
      browse: (...args) => calls.push(['browse', ...args])
    }
  };
  const script = source.replace('__YTT_ROLE__', role).replace('__VOTUBE_BRIDGE_TOKEN__', 'test-token');
  runInNewContext(script, context);
  return {
    calls,
    click(href) {
      let prevented = false, stopped = false;
      const target = new HTMLAnchorElement(href);
      for (const handler of clicks) {
        handler({ target, button: 0, composedPath: () => [target],
          preventDefault() { prevented = true; }, stopImmediatePropagation() { stopped = true; } });
        if (stopped) break;
      }
      return prevented;
    }
  };
}

test('the feed sends watch links to the player and leaves Shorts and channels in place', () => {
  const feed = page('browse');
  const watch = 'https://m.youtube.com/watch?v=abc&t=30';
  assert.equal(feed.click(watch), true);
  assert.equal(feed.click('https://m.youtube.com/shorts/abc'), false);
  assert.equal(feed.click('https://m.youtube.com/@channel'), false);
  assert.equal(feed.click('https://example.com/watch?v=abc'), false);
  assert.deepEqual(feed.calls, [['openVideo', 'test-token', watch]]);
});

test('the player keeps related videos in place and sends channel links to the feed', () => {
  const player = page('player');
  const channel = 'https://m.youtube.com/@channel';
  assert.equal(player.click('https://m.youtube.com/watch?v=next'), false);
  assert.equal(player.click(channel), true);
  assert.deepEqual(player.calls, [['browse', 'test-token', channel]]);
});

test('do not redirect watch links in frames, on other origins or on YouTube Music', () => {
  for (const feed of [page('browse', undefined, true), page('browse', 'https://example.com'),
    page('browse', 'https://music.youtube.com')]) {
    assert.equal(feed.click('https://m.youtube.com/watch?v=abc'), false);
    assert.deepEqual(feed.calls, []);
  }
});
