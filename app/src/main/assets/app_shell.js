/*
 * Glue between the YouTube pages and the native shell.
 *
 * The app runs two WebViews: "browse" (feed, search, channels, Shorts) and "player" (/watch only).
 * This script routes links between them, reports the video geometry used by the mini player,
 * and gives YouTube's sheets the open/close motion the mobile site does not have.
 */
(function () {
  "use strict";

  if (window !== window.top || !["https://www.youtube.com", "https://m.youtube.com",
      "https://youtube.com", "https://music.youtube.com"].includes(location.origin)) return;
  if (globalThis.__yttShell) return;
  const native = globalThis.YttShell;
  if (!native) return;

  const token = "__VOTUBE_BRIDGE_TOKEN__";
  const isPlayer = "__YTT_ROLE__" === "player";
  const EASE_OUT = "cubic-bezier(.05,.7,.1,1)";
  const EASE_IN = "cubic-bezier(.3,0,.8,.15)";
  const calm = matchMedia("(prefers-reduced-motion: reduce)");

  function send(method, ...args) {
    try { native[method](token, ...args); } catch (_e) { /* The app may already be closing. */ }
  }

  // ---------------------------------------------------------------- styles

  const MOTION_CSS = `
    @media (prefers-reduced-motion: no-preference) {
      @keyframes ytt-sheet-in { from { transform: translateY(110%); } }
      @keyframes ytt-fade-in { from { opacity: 0; } }
      @keyframes ytt-pop-in { from { opacity: 0; transform: translateY(14px); } }
      @keyframes ytt-dialog-in { from { opacity: 0; transform: scale(.92); } }
      .ytSpecBottomSheetLayoutHost { animation: ytt-sheet-in 280ms ${EASE_OUT}; will-change: transform; }
      ytm-engagement-panel { animation: ytt-sheet-in 300ms ${EASE_OUT}; }
      ytw-scrim { animation: ytt-fade-in 200ms ease-out; }
      .ytSnackbarContainerHost > * { animation: ytt-pop-in 200ms ${EASE_OUT}; }
      dialog.dialog { animation: ytt-dialog-in 220ms ${EASE_OUT}; }
      .dialog-container { animation: ytt-fade-in 180ms ease-out; }
      ytm-browse, ytm-search { animation: ytt-fade-in 180ms ease-out; }
    }`;

  // The player page has no header or tab bar of its own: the video sits at the very top, as in the app.
  const PLAYER_CSS = `
    /* YouTube can render a dark ambient layer behind black text on a light page. */
    html.ytt-light ytm-cinematic-container-renderer.ambient-topbar { display: none !important; }
    @media (orientation: portrait) {
      #player-control-overlay .watch-page-progress-bar.ytPlayerProgressBarHostLowerPlayer {
        left: 0 !important; right: 0 !important; width: 100% !important; bottom: -17px !important;
      }
      #player-control-overlay .player-controls-bottom { bottom: 6px !important; }
      #player-control-overlay .player-controls-bottom-left { left: -8px !important; }
      #player-control-overlay .player-controls-bottom-right { right: 4px !important; }
      #player-control-overlay .player-controls-top { right: 4px !important; }
      #player-control-overlay .ytProgressBarLineProgressBarLine,
      #player-control-overlay .ytChapteredProgressBarHost { transform: scaleY(.72); }
      #player-control-overlay .ytwPlayerTimeDisplayPill {
        background: rgba(0,0,0,.42) !important; border-radius: 16px;
      }
      #player-container-id:has(#player-control-overlay.fadein) .ytp-caption-window-bottom {
        translate: 0 -28px;
      }
      #player-container-id:has(#player-control-overlay.fadein) {
        --ytt-toolbar-opacity: 1; --ytt-toolbar-visibility: visible;
      }
      @media (max-width: 350px) {
        #player-control-overlay .player-controls-top > * { width: 40px !important; }
      }
    }
    .ghost-header, ytm-header, ytm-mobile-topbar-renderer, .mobile-topbar-header-background, ytm-pivot-bar-renderer { display: none !important; }
    ytm-app { padding-top: 0 !important; }
    #player-container-id { top: 0 !important; }
    ytm-engagement-panel { top: var(--ytt-video-bottom, 56.25vw) !important; }
    html.ytt-mini #player-control-container, html.ytt-mini vot-shadow-host {
      opacity: 0 !important; pointer-events: none !important;
    }
    .ytt-down {
      position: absolute; left: 2px; top: 2px; width: 46px; height: 46px; padding: 11px; z-index: 5;
      border: 0; background: none; color: #fff; filter: drop-shadow(0 0 2px rgba(0,0,0,.6));
    }
    .ytt-down:active { opacity: .6; }
    .ytt-resume {
      position: absolute; inset: 0; margin: auto; width: 56px; height: 56px; border-radius: 50%;
      border: 0; background: rgba(0,0,0,.55); color: white; z-index: 4;
    }
    .ytt-resume::after {
      content: ""; display: block; margin: auto; transform: translateX(2px);
      width: 0; height: 0; border: 11px solid transparent; border-left: 18px solid; border-right: 0;
    }
    html.ytt-mini .ytt-resume { display: none; }
    /* On its side the phone is lower than a full-width video: fit the picture to the height instead.
       The width check keeps an open keyboard from looking like landscape. */
    @media (orientation: landscape) and (min-width: 560px) {
      .player-size { height: 100vh !important; padding-bottom: 0 !important; }
      ytm-engagement-panel { top: 0 !important; }
    }`;

  function addStyles() {
    const style = document.createElement("style");
    style.id = "ytt-shell-style";
    style.textContent = MOTION_CSS + (isPlayer ? PLAYER_CSS : "");
    (document.head || document.documentElement).appendChild(style);
  }

  // ---------------------------------------------------------------- links

  function isWatch(url) {
    return url.hostname === "youtu.be" || (url.pathname === "/watch" && url.searchParams.has("v"));
  }

  function onClick(event) {
    if (event.button) return;
    const link = event.composedPath().find(n => n instanceof HTMLAnchorElement && n.href);
    if (!link) return;
    let url;
    try { url = new URL(link.href); } catch (_e) { return; }
    if (url.hostname !== "youtu.be" && !/(^|\.)youtube\.com$/.test(url.hostname)) return;

    let action = null;
    if (url.pathname === "/redirect" && url.searchParams.get("q")) {
      action = () => send("openExternal", url.searchParams.get("q"));
    } else if (!isPlayer && isWatch(url) && location.hostname !== "music.youtube.com") {
      action = () => send("openVideo", url.href);
    } else if (isPlayer && !isWatch(url)) {
      action = () => send("browse", url.href);
    }
    if (!action) return;
    event.preventDefault();
    event.stopImmediatePropagation();
    action();
  }

  /**
   * The channel bar under the video is not a link: YouTube opens the channel from script and tears the
   * video down. Its address is taken from the component's own data, so the channel opens in the feed and
   * the video keeps playing. Anything else that leaves the video is handled by the app (onUrlUpdated).
   */
  function onChannelClick(event) {
    const path = event.composedPath();
    const bar = path.findIndex(n => n.localName === "yt-compact-channel-bar-view-model");
    if (event.button || bar < 0) return;
    // Subscribe and the bell live in the same bar and must keep working.
    if (path.slice(0, bar).some(n => n.localName === "button" || n.localName === "a")) return;
    const address = path[bar].data?.channelBarHeader?.channelBarHeaderViewModel?.onTap
      ?.innertubeCommand?.commandMetadata?.webCommandMetadata?.url;
    if (typeof address !== "string" || !/^\/(@|channel\/|c\/|user\/)/.test(address)) return;
    event.preventDefault();
    event.stopImmediatePropagation();
    send("browse", new URL(address, location.origin).href);
  }

  // ---------------------------------------------------------------- sheets

  // The page can hold several containers; only the one in use has content.
  function isSheetOpen() { return Boolean(document.querySelector("bottom-sheet-container > *")); }

  function isShown(box) {
    return Boolean(box && box.isConnected && box.offsetHeight > 0 && getComputedStyle(box).visibility !== "hidden");
  }

  function openPanel() {
    return [...document.querySelectorAll("ytm-engagement-panel")].reverse()
      .find(panel => isShown(panel.querySelector(".engagement-panel-container"))) || null;
  }

  // YouTube drops a closed sheet from the page at once. An inert look-alike plays the exit instead.
  // Custom tags become <div> so that none of YouTube's components start up inside the copy.
  function inertCopy(node) {
    if (node.nodeType === Node.TEXT_NODE) return document.createTextNode(node.data);
    if (node.nodeType !== Node.ELEMENT_NODE || /^(SCRIPT|STYLE|IFRAME|VIDEO)$/.test(node.tagName)) return null;
    let copy;
    if (node.namespaceURI !== "http://www.w3.org/1999/xhtml") copy = node.cloneNode(false);
    else {
      copy = document.createElement(node.localName.includes("-") ? "div" : node.localName);
      for (const attr of node.attributes) if (attr.name !== "id" && !attr.name.startsWith("on")) copy.setAttribute(attr.name, attr.value);
      if (node.id) copy.setAttribute("data-ytt-id", node.id);
    }
    for (const child of node.childNodes) { const c = inertCopy(child); if (c) copy.appendChild(c); }
    return copy;
  }

  function playSheetExit(removed) {
    if (calm.matches) return;
    const layer = document.createElement("div");
    layer.setAttribute("aria-hidden", "true");
    layer.style.cssText = "position:fixed;inset:0;z-index:2147483000;pointer-events:none;overflow:hidden";
    const jobs = [];
    for (const node of removed) {
      if (node.nodeType !== Node.ELEMENT_NODE) continue;
      if (node.localName === "ytw-scrim" && !isSheetOpen()) {
        const scrim = document.createElement("div");
        scrim.style.cssText = "position:absolute;inset:0;background:rgba(0,0,0,.6)";
        layer.appendChild(scrim);
        jobs.push(() => scrim.animate({opacity: [1, 0]}, {duration: 190, easing: "ease-in", fill: "forwards"}));
      }
      const sheet = node.querySelector(".ytSpecBottomSheetLayoutHost");
      if (sheet) {
        const copy = inertCopy(sheet);
        copy.style.animation = "none";
        layer.appendChild(copy);
        jobs.push(() => copy.animate({transform: ["translateY(0)", "translateY(110%)"]},
          {duration: 190, easing: EASE_IN, fill: "forwards"}));
      }
    }
    if (!jobs.length) return;
    document.body.appendChild(layer);
    const done = Promise.all(jobs.map(start => start().finished));
    done.catch(() => {}).then(() => layer.remove());
    setTimeout(() => layer.remove(), 600);
  }

  function watchSheets() {
    const watched = new WeakSet();
    let wasOpen = false;
    const observer = new MutationObserver(records => {
      const removed = records.flatMap(r => [...r.removedNodes]);
      if (removed.length) try { playSheetExit(removed); } catch (_e) { /* Cosmetic only. */ }
      const open = isSheetOpen();
      if (open !== wasOpen) { wasOpen = open; send("onOverlayChanged", open); }
    });
    return function attach() {
      for (const host of document.querySelectorAll("bottom-sheet-container")) {
        if (watched.has(host)) continue;
        watched.add(host);
        observer.observe(host, {childList: true});
      }
    };
  }

  function slideOut(box, after) {
    if (calm.matches) return after();
    const motion = box.animate({transform: ["translateY(0)", "translateY(105%)"]},
      {duration: 190, easing: EASE_IN, fill: "forwards"});
    let ran = false;
    const finish = () => {
      if (ran) return;
      ran = true;
      after();
      // Stay off screen until YouTube has really taken the panel away, or it would flash back.
      const until = performance.now() + 700;
      (function release() {
        if (isShown(box) && performance.now() < until) requestAnimationFrame(release);
        else motion.cancel();
      })();
    };
    motion.finished.then(finish, finish);
    setTimeout(finish, 300);
  }

  // The close button sits in the top right corner of every panel, whatever the interface language.
  function panelCloseButton(panel) {
    const box = panel.querySelector(".engagement-panel-container");
    if (!box) return null;
    const area = box.getBoundingClientRect();
    return [...box.querySelectorAll("button")].find(button => {
      const r = button.getBoundingClientRect();
      return r.width > 20 && r.width < 80 && r.right > area.right - 40 && r.top < area.top + 60 && r.bottom > area.top;
    }) || null;
  }

  // The translation menu lives in VOT's shadow root and closes on any click outside of it.
  function closeTranslationMenu() {
    const open = [...document.querySelectorAll("vot-shadow-host")].some(host => host.shadowRoot &&
      [...host.shadowRoot.querySelectorAll(".vot-overlay__segmented-button-menu, .vot-dialog-container")]
        .some(menu => menu.getAttribute("aria-hidden") !== "true" && menu.offsetHeight > 0));
    if (!open) return false;
    for (const type of ["pointerdown", "pointerup", "click"]) {
      document.body.dispatchEvent(new PointerEvent(type, {bubbles: true, composed: true}));
    }
    return true;
  }

  let closingPanel = false;
  function onPanelCloseClick(event) {
    if (closingPanel) return;
    const panel = event.target.closest && event.target.closest("ytm-engagement-panel");
    const button = panel && panelCloseButton(panel);
    if (!button || !button.contains(event.target)) return;
    event.preventDefault();
    event.stopImmediatePropagation();
    closePanel(panel, button);
  }

  function closePanel(panel, button) {
    slideOut(panel.querySelector(".engagement-panel-container"), () => {
      closingPanel = true;
      try { button.click(); } finally { closingPanel = false; }
    });
  }

  // ---------------------------------------------------------------- player

  let lastRect = "";
  function reportRect() {
    if (document.fullscreenElement) return;
    const box = document.querySelector("#player-container-id") || document.querySelector("#movie_player");
    const video = document.querySelector("#movie_player video");
    const width = innerWidth;
    if (!box || !width) return;
    const r = box.getBoundingClientRect();
    if (r.width < 40 || r.height < 40) return;
    const aspect = video && video.videoWidth ? video.videoWidth / video.videoHeight : 0;
    // Leave out the black bars beside the picture when the player is wider than the video.
    const shown = Math.min(r.width, r.height * Math.max(16 / 9, aspect));
    const values = [r.left + (r.width - shown) / 2, r.top, shown, r.height].map(v => +(v / width).toFixed(4)).concat(+aspect.toFixed(3));
    const key = values.join();
    if (key === lastRect) return;
    lastRect = key;
    document.documentElement.style.setProperty("--ytt-video-bottom", r.bottom + "px");
    send("onVideoRect", ...values);
  }

  // Autoplay after a full page load starts muted, although the app allows sound without a gesture.
  let soundRestored = false;
  function restoreSound(video) {
    if (soundRestored || !video.closest("#movie_player")) return;
    if (video.muted) {
      const player = document.querySelector("#movie_player");
      if (typeof player.unMute === "function") player.unMute();
      video.muted = false;
      if (video.paused) video.play().catch(() => {});
    }
    soundRestored = !video.muted;
  }

  function reportProgress(video) {
    if (Number.isFinite(video.duration) && video.duration > 0) {
      send("onProgress", video.currentTime, video.duration);
    }
  }

  // Style the existing VOT controls in place so their touch handlers and accessible labels survive.
  const TOOLBAR_CSS = `
    @media (orientation: portrait) {
      .vot-overlay__segmented-button[data-position="default"] {
        top: 6px !important; left: 48px !important; right: auto !important;
        transform: none !important; border-radius: 20px !important;
      }
      @supports selector(:has(*)) {
        .vot-overlay__segmented-button[data-position="default"]:not([aria-hidden="true"]) {
          opacity: var(--ytt-toolbar-opacity, 0) !important;
          visibility: var(--ytt-toolbar-visibility, hidden) !important;
        }
      }
      .vot-overlay__segmented-button .vot-segmented-button {
        background: rgba(10,10,12,.62) !important; border-radius: 20px !important;
        border: 1px solid rgba(255,255,255,.16) !important; color: white !important;
      }
      .vot-overlay__segmented-button .vot-segmented-button:not([data-status="error"]) .vot-segment-label {
        position: absolute !important; width: 1px !important; height: 1px !important;
        clip-path: inset(50%) !important;
      }
      .vot-segmented-button[data-status="error"] .vot-segment-label {
        position: fixed !important; top: 48px; left: 12px; max-width: calc(100vw - 24px) !important;
        box-sizing: border-box; padding: 5px 10px; border-radius: 12px; pointer-events: none;
        background: rgba(18,18,18,.92); color: white; font-size: 12px; white-space: normal !important;
      }
      .vot-overlay__segmented-button .vot-translate-button {
        gap: 0 !important; padding: 0 0 0 10px !important; min-width: 0 !important;
      }
      .vot-overlay__segmented-button .vot-dropdown-arrow { margin: 0 !important; }
      .vot-segmented-button[data-loading="true"] .vot-translate-button { color: #90caf9 !important; }
      @media (max-width: 350px) {
        .vot-overlay__segmented-button .vot-segment-only-icon { width: 30px !important; min-width: 30px !important; }
      }
    }
  `;

  // If paused before YouTube mounts its controls, the page can wait for playback to resume
  // before creating the play button. Only offer a manual resume while its controls are empty.
  function ensureResumeButton() {
    const box = document.querySelector("#player-container-id");
    if (!box) return;
    const previous = box.querySelector(".ytt-resume");
    const video = box.querySelector("#movie_player video");
    if (!video?.paused || video.ended || video.error || !video.currentTime ||
        !box.querySelector("#player-control-container ytm-watch-player-controls:empty")) {
      previous?.remove();
      return;
    }
    if (previous) return;
    const button = document.createElement("button");
    button.className = "ytt-resume";
    button.setAttribute("aria-label", "Продолжить воспроизведение");
    button.addEventListener("click", event => {
      event.stopPropagation();
      const current = box.querySelector("#movie_player video");
      if (current?.paused) current.play().catch(() => {});
      button.remove();
    });
    box.appendChild(button);
  }

  function ensureToolbar() {
    // The mobile site's theme can change after sign-in and need not match the OS theme.
    const page = document.documentElement;
    const text = getComputedStyle(page).color.match(/^rgb\((\d+),\s*(\d+),\s*(\d+)/);
    if (text) page.classList.toggle("ytt-light", Number(text[2]) < 128);
    const root = document.querySelector("#player-container-id vot-shadow-host")?.shadowRoot;
    if (root && !root.getElementById("ytt-toolbar")) {
      const style = document.createElement("style");
      style.id = "ytt-toolbar";
      style.textContent = TOOLBAR_CSS;
      root.appendChild(style);
    }
    const host = document.querySelector("#player-control-overlay .player-controls-content");
    if (!host || host.querySelector(".ytt-down")) return;
    const svgNs = "http://www.w3.org/2000/svg";
    const button = document.createElement("button");
    button.className = "ytt-down";
    button.setAttribute("aria-label", "Свернуть");
    const svg = document.createElementNS(svgNs, "svg");
    svg.setAttribute("viewBox", "0 0 24 24");
    const path = document.createElementNS(svgNs, "path");
    for (const [k, v] of Object.entries({d: "M5 9l7 7 7-7", fill: "none", stroke: "currentColor",
      "stroke-width": "2", "stroke-linecap": "round", "stroke-linejoin": "round"})) path.setAttribute(k, v);
    svg.appendChild(path);
    button.appendChild(svg);
    button.addEventListener("click", event => {
      event.preventDefault();
      event.stopPropagation();
      send("minimize");
    });
    host.appendChild(button);
  }

  function installPlayer() {
    let lastProgress = 0;
    document.addEventListener("playing", e => { restoreSound(e.target); reportRect(); reportProgress(e.target); }, true);
    document.addEventListener("loadedmetadata", reportRect, true);
    document.addEventListener("timeupdate", e => {
      const now = performance.now();
      if (now - lastProgress < 900 || !e.target.closest("#movie_player")) return;
      lastProgress = now;
      reportProgress(e.target);
    }, true);
    addEventListener("resize", reportRect);
    setInterval(() => { reportRect(); ensureResumeButton(); ensureToolbar(); }, 600);
  }

  // ---------------------------------------------------------------- entry points for the app

  globalThis.__yttShell = {
    /** Handles Back inside the page. Returns true when something on the page was closed. */
    back() {
      if (isSheetOpen()) { history.back(); return true; }
      if (closeTranslationMenu()) return true;
      const panel = openPanel();
      const button = panel && panelCloseButton(panel);
      if (button) { closePanel(panel, button); return true; }
      return false;
    },
    setMini(mini) { document.documentElement.classList.toggle("ytt-mini", Boolean(mini)); },
    pauseAll() { document.querySelectorAll("video").forEach(v => v.pause()); }
  };

  addEventListener("click", onClick, true);
  if (isPlayer) addEventListener("click", onChannelClick, true);
  addEventListener("click", onPanelCloseClick, true);

  function start() {
    addStyles();
    const attach = watchSheets();
    attach();
    setInterval(attach, 1000);
    if (isPlayer) installPlayer();
  }
  if (document.documentElement) start();
  else {
    const waiter = new MutationObserver(() => {
      if (!document.documentElement) return;
      waiter.disconnect();
      start();
    });
    waiter.observe(document, {childList: true});
  }
})();
