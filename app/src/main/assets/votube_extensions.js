(function () {
  "use strict";

  if (!globalThis.__votubeGmBridgeReady || globalThis.__votubeExtensionsLoaded) {
    return;
  }
  globalThis.__votubeExtensionsLoaded = true;

  var STORAGE_KEYS = {
    sbEnabled: "votube_sb_enabled",
    sbSponsor: "votube_sb_cat_sponsor",
    sbSelfPromo: "votube_sb_cat_selfpromo",
    sbInteraction: "votube_sb_cat_interaction",
    sbIntro: "votube_sb_cat_intro",
    sbOutro: "votube_sb_cat_outro",
    autoSkip: "votube_sb_auto_skip",
    highlightSkip: "votube_highlight_skip"
  };

  var CATEGORY_META = {
    sponsor: { label: "Спонсор", color: "#00D400" },
    selfpromo: { label: "Самопромо", color: "#FFD600" },
    interaction: { label: "Подписка / Лайк", color: "#CC33FF" },
    intro: { label: "Интро", color: "#00D8FF" },
    outro: { label: "Аутро", color: "#3B82F6" },
    music_offtopic: { label: "Немузыкальная вставка", color: "#FF9900" }
  };

  function getBoolSetting(key, fallback) {
    try {
      if (typeof GM_getValue === "function") {
        var v = GM_getValue(key, fallback);
        return v === undefined || v === null ? fallback : Boolean(v);
      }
    } catch (_e) {}
    return fallback;
  }

  function getActiveCategories() {
    var cats = [];
    if (getBoolSetting(STORAGE_KEYS.sbSponsor, true)) cats.push("sponsor");
    if (getBoolSetting(STORAGE_KEYS.sbSelfPromo, true)) cats.push("selfpromo");
    if (getBoolSetting(STORAGE_KEYS.sbInteraction, true)) cats.push("interaction");
    if (getBoolSetting(STORAGE_KEYS.sbIntro, true)) cats.push("intro");
    if (getBoolSetting(STORAGE_KEYS.sbOutro, true)) cats.push("outro");
    return cats;
  }

  function extractVideoId() {
    try {
      var u = new URL(location.href);
      if (u.pathname.indexOf("/watch") === 0) {
        return u.searchParams.get("v") || null;
      }
      var m = /^\/(?:shorts|live|embed)\/([A-Za-z0-9_-]{6,})/.exec(u.pathname);
      if (m) return m[1];
    } catch (_e) {}
    return null;
  }

  async function sha256HexPrefix(text, length) {
    try {
      if (globalThis.crypto && crypto.subtle) {
        var data = new TextEncoder().encode(text);
        var hashBuf = await crypto.subtle.digest("SHA-256", data);
        var bytes = new Uint8Array(hashBuf);
        var hex = "";
        for (var i = 0; i < bytes.length; i++) {
          hex += bytes[i].toString(16).padStart(2, "0");
        }
        return hex.slice(0, length || 4);
      }
    } catch (_e) {}
    return null;
  }

  // =========================================================================
  // 1. SponsorBlock Engine (sponsor.ajay.app privacy-hashed API)
  // =========================================================================
  var sbState = {
    currentVideoId: null,
    segments: [],
    dismissedIds: new Set(),
    skippedIds: new Set(),
    generation: 0,
    toastTimer: null
  };

  function injectExtensionBaseStyles() {
    if (document.getElementById("votube-ext-base-style")) return;
    var st = document.createElement("style");
    st.id = "votube-ext-base-style";
    st.textContent = [
      ".votube-sb-bar {",
      "  position: absolute !important;",
      "  inset: 0 !important;",
      "  pointer-events: none !important;",
      "  z-index: 38 !important;",
      "  overflow: hidden !important;",
      "}",
      ".votube-sb-seg {",
      "  position: absolute !important;",
      "  top: 0 !important;",
      "  bottom: 0 !important;",
      "  opacity: 0.92 !important;",
      "  pointer-events: none !important;",
      "  border-radius: 1px !important;",
      "}",
      "#votube-sb-toast {",
      "  position: fixed !important;",
      "  left: 50% !important;",
      "  bottom: 76px !important;",
      "  transform: translateX(-50%) !important;",
      "  z-index: 2147483645 !important;",
      "  display: flex !important;",
      "  align-items: center !important;",
      "  gap: 10px !important;",
      "  background: rgba(20, 20, 24, 0.94) !important;",
      "  color: #F5F5F7 !important;",
      "  border: 1px solid rgba(255, 255, 255, 0.16) !important;",
      "  border-radius: 999px !important;",
      "  padding: 8px 14px !important;",
      "  font-family: -apple-system, BlinkMacSystemFont, Roboto, sans-serif !important;",
      "  font-size: 13px !important;",
      "  font-weight: 500 !important;",
      "  box-shadow: 0 8px 28px rgba(0, 0, 0, 0.65) !important;",
      "  backdrop-filter: blur(8px) !important;",
      "  max-width: calc(100vw - 32px) !important;",
      "}",
      "#votube-sb-toast .votube-sb-dot {",
      "  width: 9px !important;",
      "  height: 9px !important;",
      "  border-radius: 50% !important;",
      "  flex-shrink: 0 !important;",
      "}",
      "#votube-sb-toast .votube-sb-undo {",
      "  background: rgba(255, 255, 255, 0.14) !important;",
      "  color: #FFFFFF !important;",
      "  border: none !important;",
      "  border-radius: 999px !important;",
      "  padding: 10px 12px !important;",
      "  font-size: 12px !important;",
      "  font-weight: 600 !important;",
      "  cursor: pointer !important;",
      "}"
    ].join("\n");
    (document.head || document.documentElement).appendChild(st);
  }

  function removeSbToast() {
    if (sbState.toastTimer) {
      clearTimeout(sbState.toastTimer);
      sbState.toastTimer = null;
    }
    var existing = document.getElementById("votube-sb-toast");
    if (existing) existing.remove();
  }

  function showSkipToast(seg, video) {
    removeSbToast();
    injectExtensionBaseStyles();

    var meta = CATEGORY_META[seg.category] || { label: seg.category, color: "#00D400" };
    var toast = document.createElement("div");
    toast.id = "votube-sb-toast";

    var dot = document.createElement("span");
    dot.className = "votube-sb-dot";
    dot.style.backgroundColor = meta.color;

    var label = document.createElement("span");
    label.textContent = "Пропущено: " + meta.label;

    var undoBtn = document.createElement("button");
    undoBtn.className = "votube-sb-undo";
    undoBtn.type = "button";
    undoBtn.textContent = "Отменить";
    undoBtn.addEventListener("click", function (ev) {
      ev.stopPropagation();
      if (extractVideoId() !== sbState.currentVideoId || isAdPlaying()) return;
      sbState.dismissedIds.add(seg.UUID);
      if (video && isFinite(seg.segment[0])) {
        video.currentTime = Math.max(0, seg.segment[0]);
      }
      removeSbToast();
    });

    toast.appendChild(dot);
    toast.appendChild(label);
    toast.appendChild(undoBtn);
    (document.fullscreenElement || document.body || document.documentElement).appendChild(toast);

    sbState.toastTimer = setTimeout(removeSbToast, 4500);
  }

  function clearSegmentMarkers() {
    var bars = document.querySelectorAll(".votube-sb-bar");
    for (var i = 0; i < bars.length; i++) {
      bars[i].remove();
    }
  }

  function renderSegmentMarkers(video) {
    clearSegmentMarkers();
    if (!getBoolSetting(STORAGE_KEYS.sbEnabled, false)) return;
    if (!video || !isFinite(video.duration) || video.duration <= 0) return;
    if (!sbState.segments.length) return;

    injectExtensionBaseStyles();

    var targets = document.querySelectorAll(
      ".ytp-progress-list, .ytChapteredProgressBarHost, .ytProgressBarLineHost, .progress-bar-line, .ytm-progress-bar-line"
    );
    if (!targets.length) return;

    var duration = video.duration;
    for (var t = 0; t < targets.length; t++) {
      var barHost = targets[t];
      var cs = getComputedStyle(barHost);
      if (cs.position === "static") {
        barHost.style.position = "relative";
      }
      var container = document.createElement("div");
      container.className = "votube-sb-bar";

      for (var i = 0; i < sbState.segments.length; i++) {
        var seg = sbState.segments[i];
        var start = Math.max(0, Math.min(duration, Number(seg.segment[0]) || 0));
        var end = Math.max(start, Math.min(duration, Number(seg.segment[1]) || 0));
        var widthPct = ((end - start) / duration) * 100;
        if (widthPct <= 0) continue;

        var segEl = document.createElement("div");
        segEl.className = "votube-sb-seg";
        segEl.setAttribute("data-category", seg.category);
        segEl.style.left = ((start / duration) * 100).toFixed(3) + "%";
        segEl.style.width = Math.max(0.4, widthPct).toFixed(3) + "%";
        segEl.style.backgroundColor = (CATEGORY_META[seg.category] && CATEGORY_META[seg.category].color) || "#00D400";
        container.appendChild(segEl);
      }
      barHost.appendChild(container);
    }
  }

  function isAdPlaying() {
    return !!document.querySelector(".ad-showing, .ad-interrupting, .ad-created.ad-playing");
  }

  async function loadSegments(id, generation, categories, retry = true) {
    const prefix = await sha256HexPrefix(id, 4);
    if (!prefix || generation !== sbState.generation) return;
    function retryLater() {
      if (retry) setTimeout(() => {
        if (generation === sbState.generation) loadSegments(id, generation, categories, false);
      }, 5000);
    }
    GM_xmlhttpRequest({
      method: "GET", anonymous: true, timeout: 12000,
      url: "https://sponsor.ajay.app/api/skipSegments/" + prefix +
        "?categories=" + encodeURIComponent(JSON.stringify(categories)),
      onerror: retryLater, ontimeout: retryLater,
      onload(resp) {
        if (generation !== sbState.generation || id !== extractVideoId()) return;
        if (resp.status >= 500) return retryLater();
        if (resp.status !== 200) return;
        try {
          const bucket = JSON.parse(resp.responseText).find(item => item.videoID === id);
          if (!Array.isArray(bucket?.segments)) return;
          sbState.segments = bucket.segments.filter(s =>
            categories.includes(s?.category) && s.actionType === "skip" &&
            typeof s.UUID === "string" && Array.isArray(s.segment) &&
            s.segment.length === 2 && s.segment.every(Number.isFinite) &&
            s.segment[0] >= 0 && s.segment[1] > s.segment[0]);
          tick();
        } catch (_) { /* Invalid responses leave the timeline untouched. */ }
      }
    });
  }

  function refresh(id) {
    sbState.generation++;
    sbState.currentVideoId = id;
    sbState.segments = [];
    sbState.dismissedIds.clear();
    sbState.skippedIds.clear();
    removeSbToast();
    clearSegmentMarkers();
    if (!id || !/^[\w-]{11}$/.test(id) || !getBoolSetting(STORAGE_KEYS.sbEnabled, false)) return;
    const categories = getActiveCategories();
    if (categories.length) loadSegments(id, sbState.generation, categories);
  }

  function tick() {
    const id = extractVideoId();
    if (id !== sbState.currentVideoId) refresh(id);
    if (!sbState.segments.length) return;
    if (isAdPlaying()) {
      clearSegmentMarkers();
      removeSbToast();
      return;
    }
    const player = document.querySelector("#movie_player");
    const activeId = player?.getVideoData?.()?.video_id;
    if (activeId && activeId !== id) return;
    const video = document.querySelector("#movie_player video") || document.querySelector("video");
    if (!video || !Number.isFinite(video.duration) || video.duration <= 0) return;
    if (!document.querySelector(".votube-sb-bar")) renderSegmentMarkers(video);
    if (video.paused || video.seeking || !getBoolSetting(STORAGE_KEYS.autoSkip, false)) return;
    for (const seg of sbState.segments) {
      const [start, end] = seg.segment;
      if (seg.videoDuration && Math.abs(seg.videoDuration - video.duration) > 3) continue;
      if (sbState.dismissedIds.has(seg.UUID) || sbState.skippedIds.has(seg.UUID)) continue;
      if (video.currentTime >= start && video.currentTime < end - 0.25 && end <= video.duration + 1) {
        video.currentTime = Math.min(end, video.duration);
        sbState.skippedIds.add(seg.UUID);
        showSkipToast(seg, video);
        break;
      }
    }
  }

  // Only draw an outline. YouTube controls availability and the viewer taps the button.
  function highlightSkip() {
    document.getElementById("votube-skip-highlight")?.remove();
    if (!getBoolSetting(STORAGE_KEYS.highlightSkip, false)) return;
    const style = document.createElement("style");
    style.id = "votube-skip-highlight";
    style.textContent = [
      ".ytp-skip-ad-button", ".ytp-ad-skip-button", ".ytp-ad-skip-button-modern",
      ".ytp-ad-skip-button-slot button", "button[id^='skip-button']"
    ].map(s => s + ":not(:disabled):not([aria-disabled=true])").join(",") +
      "{outline:3px solid #53edbd!important;outline-offset:2px!important}";
    (document.head || document.documentElement).appendChild(style);
  }

  for (const key of Object.values(STORAGE_KEYS)) {
    GM_addValueChangeListener(key, () => {
      if (key === STORAGE_KEYS.highlightSkip) highlightSkip();
      else if (key !== STORAGE_KEYS.autoSkip) refresh(extractVideoId());
    });
  }
  function start() {
    highlightSkip();
    tick();
    setInterval(tick, 700);
    document.addEventListener("timeupdate", tick, true);
    document.addEventListener("yt-navigate-finish", tick);
  }
  if (document.documentElement) start();
  else document.addEventListener("DOMContentLoaded", start, {once: true});
})();
