(function () {
  "use strict";

  if (globalThis.__votubeGmBridgeReady) {
    return;
  }
  globalThis.__votubeGmBridgeReady = true;

  var nativeBridge = globalThis.VotNative;
  if (!nativeBridge) {
    return;
  }

  var CHUNK_SIZE = 512 * 1024;
  var pendingXhr = new Map();
  var nextReqId = 1;
  var valueListeners = new Map();
  var nextListenerId = 1;

  function parseStoredValue(rawJson, defaultValue) {
    if (rawJson === null || rawJson === undefined || rawJson === "") {
      return defaultValue;
    }
    try {
      var parsed = JSON.parse(rawJson);
      if (parsed && typeof parsed === "object" && Object.prototype.hasOwnProperty.call(parsed, "v")) {
        return parsed.v === undefined ? defaultValue : parsed.v;
      }
      return parsed;
    } catch (_e) {
      return defaultValue;
    }
  }

  function serializeStoredValue(value) {
    return JSON.stringify({ v: value === undefined ? null : value });
  }

  function notifyValueListeners(key, oldVal, newVal, remote) {
    valueListeners.forEach(function (entry) {
      if (entry.key === key) {
        try {
          entry.cb(key, oldVal, newVal, Boolean(remote));
        } catch (err) {
          console.error("[VOTube] GM value listener error:", err);
        }
      }
    });
  }

  function uint8ToBase64(bytes) {
    var parts = [];
    var step = 0x8000;
    for (var i = 0; i < bytes.length; i += step) {
      var slice = bytes.subarray(i, Math.min(i + step, bytes.length));
      parts.push(String.fromCharCode.apply(null, slice));
    }
    return btoa(parts.join(""));
  }

  function base64ToUint8(b64) {
    if (!b64) return new Uint8Array(0);
    var bin = atob(b64);
    var len = bin.length;
    var out = new Uint8Array(len);
    for (var i = 0; i < len; i++) {
      out[i] = bin.charCodeAt(i);
    }
    return out;
  }

  function normalizeHeaders(input) {
    var result = {};
    if (!input) return result;
    if (typeof Headers !== "undefined" && input instanceof Headers) {
      input.forEach(function (v, k) {
        result[k] = String(v);
      });
      return result;
    }
    if (Array.isArray(input)) {
      for (var i = 0; i < input.length; i++) {
        var pair = input[i];
        if (pair && pair.length >= 2) {
          result[String(pair[0])] = String(pair[1]);
        }
      }
      return result;
    }
    if (typeof input === "object") {
      Object.keys(input).forEach(function (k) {
        var v = input[k];
        if (v !== undefined && v !== null) {
          result[k] = String(v);
        }
      });
    }
    return result;
  }

  function readNativeResponseBytes(responseId, totalBytes) {
    if (!responseId || !totalBytes || totalBytes <= 0) {
      if (responseId) {
        try { nativeBridge.releaseResponse(responseId); } catch (_e) {}
      }
      return new Uint8Array(0);
    }
    try {
      var out = new Uint8Array(totalBytes);
      var offset = 0;
      while (offset < totalBytes) {
        var b64 = nativeBridge.readResponseChunk(responseId, offset, CHUNK_SIZE);
        if (!b64) break;
        var chunk = base64ToUint8(b64);
        if (chunk.length === 0) break;
        out.set(chunk, offset);
        offset += chunk.length;
      }
      return offset === totalBytes ? out : out.subarray(0, offset);
    } finally {
      try { nativeBridge.releaseResponse(responseId); } catch (_e) {}
    }
  }

  function extractContentType(rawHeaders) {
    if (!rawHeaders) return "";
    var lines = rawHeaders.split(/\r?\n/);
    for (var i = 0; i < lines.length; i++) {
      var idx = lines[i].indexOf(":");
      if (idx > 0) {
        var key = lines[i].slice(0, idx).trim().toLowerCase();
        if (key === "content-type") {
          return lines[i].slice(idx + 1).trim();
        }
      }
    }
    return "";
  }

  async function encodeRequestBody(data) {
    if (data === null || data === undefined) {
      return { bodyType: "none", bodyData: "" };
    }
    if (typeof data === "string") {
      return { bodyType: "text", bodyData: data };
    }
    if (typeof URLSearchParams !== "undefined" && data instanceof URLSearchParams) {
      return { bodyType: "text", bodyData: data.toString() };
    }
    if (data instanceof ArrayBuffer) {
      return { bodyType: "base64", bodyData: uint8ToBase64(new Uint8Array(data)) };
    }
    if (ArrayBuffer.isView(data)) {
      var viewBytes = new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
      return { bodyType: "base64", bodyData: uint8ToBase64(viewBytes) };
    }
    if (typeof Blob !== "undefined" && data instanceof Blob) {
      var ab = await data.arrayBuffer();
      return { bodyType: "base64", bodyData: uint8ToBase64(new Uint8Array(ab)) };
    }
    return { bodyType: "text", bodyData: String(data) };
  }

  function gmXmlHttpRequestImpl(details, resolvePromise, rejectPromise) {
    var reqId = "req_" + (nextReqId++);
    var aborted = false;

    var entry = {
      details: details || {},
      resolve: resolvePromise,
      reject: rejectPromise,
      aborted: false
    };
    pendingXhr.set(reqId, entry);

    var handle = {
      abort: function () {
        if (aborted) return;
        aborted = true;
        entry.aborted = true;
        try {
          nativeBridge.xhrAbort(reqId);
        } catch (_e) {}
      }
    };

    Promise.resolve()
      .then(function () {
        return encodeRequestBody(details.data);
      })
      .then(function (encoded) {
        if (aborted || !pendingXhr.has(reqId)) return;
        var payload = {
          id: reqId,
          url: String(details.url || ""),
          method: String(details.method || "GET").toUpperCase(),
          headers: normalizeHeaders(details.headers),
          bodyType: encoded.bodyType,
          bodyData: encoded.bodyData,
          timeout: typeof details.timeout === "number" ? details.timeout : 30000,
          redirect: details.redirect || "follow",
          anonymous: Boolean(details.anonymous)
        };
        nativeBridge.xhrRequest(JSON.stringify(payload));
      })
      .catch(function (err) {
        if (!pendingXhr.has(reqId)) return;
        pendingXhr.delete(reqId);
        var errObj = { error: String(err && err.message ? err.message : err) };
        if (typeof details.onerror === "function") {
          try { details.onerror(errObj); } catch (_e) {}
        }
        if (rejectPromise) rejectPromise(new Error(errObj.error));
      });

    return handle;
  }

  globalThis.__votNativeXhrCallback = function (meta) {
    if (!meta || !meta.id) return;
    var entry = pendingXhr.get(meta.id);
    if (!entry) {
      if (meta.responseId) {
        try { nativeBridge.releaseResponse(meta.responseId); } catch (_e) {}
      }
      return;
    }
    pendingXhr.delete(meta.id);
    var details = entry.details;

    if (meta.outcome === "abort" || entry.aborted) {
      if (meta.responseId) {
        try { nativeBridge.releaseResponse(meta.responseId); } catch (_e) {}
      }
      if (typeof details.onabort === "function") {
        try { details.onabort({}); } catch (_e) {}
      }
      if (entry.reject) entry.reject(new DOMException("Aborted", "AbortError"));
      return;
    }

    if (meta.outcome === "timeout") {
      if (meta.responseId) {
        try { nativeBridge.releaseResponse(meta.responseId); } catch (_e) {}
      }
      if (typeof details.ontimeout === "function") {
        try { details.ontimeout({ error: "Timeout" }); } catch (_e) {}
      }
      if (entry.reject) entry.reject(new Error("Timeout"));
      return;
    }

    if (meta.outcome === "error") {
      if (meta.responseId) {
        try { nativeBridge.releaseResponse(meta.responseId); } catch (_e) {}
      }
      var errPayload = {
        error: meta.error || "Network error",
        status: meta.status || 0,
        statusText: meta.statusText || ""
      };
      if (typeof details.onerror === "function") {
        try { details.onerror(errPayload); } catch (_e) {}
      }
      if (entry.reject) entry.reject(new Error(errPayload.error));
      return;
    }

    try {
      var bytes = readNativeResponseBytes(meta.responseId, meta.bodyLength || 0);
      var responseHeaders = meta.responseHeaders || "";
      var contentType = extractContentType(responseHeaders);
      var responseType = String(details.responseType || "").toLowerCase();

      var responseValue;
      var responseText = "";

      if (responseType === "blob") {
        responseValue = new Blob([bytes], { type: contentType || "application/octet-stream" });
      } else if (responseType === "arraybuffer") {
        responseValue = bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
      } else {
        responseText = new TextDecoder("utf-8").decode(bytes);
        if (responseType === "json") {
          try {
            responseValue = JSON.parse(responseText);
          } catch (_e) {
            responseValue = null;
          }
        } else {
          responseValue = responseText;
        }
      }

      var responseObj = {
        readyState: 4,
        status: meta.status || 0,
        statusText: meta.statusText || "",
        responseHeaders: responseHeaders,
        finalUrl: meta.finalUrl || details.url,
        response: responseValue,
        responseText: responseText,
        context: details.context
      };

      if (typeof details.onload === "function") {
        details.onload(responseObj);
      }
      if (typeof details.onloadend === "function") {
        details.onloadend(responseObj);
      }
      if (entry.resolve) {
        entry.resolve(responseObj);
      }
    } catch (buildErr) {
      var msg = String(buildErr && buildErr.message ? buildErr.message : buildErr);
      if (typeof details.onerror === "function") {
        try { details.onerror({ error: msg }); } catch (_e) {}
      }
      if (entry.reject) {
        entry.reject(new Error(msg));
      }
    }
  };

  globalThis.__votNativeStorageChanged = function (key, oldRawJson, newRawJson) {
    var oldVal = parseStoredValue(oldRawJson, undefined);
    var newVal = parseStoredValue(newRawJson, undefined);
    notifyValueListeners(key, oldVal, newVal, true);
  };

  function GM_getValue(name, defaultValue) {
    try {
      var raw = nativeBridge.storageGet(String(name));
      return parseStoredValue(raw, defaultValue);
    } catch (_e) {
      return defaultValue;
    }
  }

  function GM_setValue(name, value) {
    var key = String(name);
    var oldVal = GM_getValue(key, undefined);
    try {
      nativeBridge.storageSet(key, serializeStoredValue(value));
    } catch (err) {
      console.error("[VOTube] storageSet error:", err);
    }
    notifyValueListeners(key, oldVal, value, false);
  }

  function GM_deleteValue(name) {
    var key = String(name);
    var oldVal = GM_getValue(key, undefined);
    try {
      nativeBridge.storageDelete(key);
    } catch (_e) {}
    notifyValueListeners(key, oldVal, undefined, false);
  }

  function GM_listValues() {
    try {
      var raw = nativeBridge.storageList();
      var arr = JSON.parse(raw);
      return Array.isArray(arr) ? arr : [];
    } catch (_e) {
      return [];
    }
  }

  function GM_addValueChangeListener(name, callback) {
    var id = nextListenerId++;
    valueListeners.set(id, { key: String(name), cb: callback });
    return id;
  }

  function GM_removeValueChangeListener(listenerId) {
    valueListeners.delete(listenerId);
  }

  function GM_addStyle(css) {
    try {
      var style = document.createElement("style");
      style.setAttribute("data-votube-gm-style", "1");
      style.textContent = String(css || "");
      var target = document.head || document.documentElement;
      if (target) {
        target.appendChild(style);
      } else {
        document.addEventListener("DOMContentLoaded", function () {
          (document.head || document.documentElement).appendChild(style);
        }, { once: true });
      }
      return style;
    } catch (err) {
      console.error("[VOTube] GM_addStyle error:", err);
      return null;
    }
  }

  function GM_notification(textOrDetails, title, _image, onclick) {
    var text = "";
    var notifTitle = "VOTube";
    if (typeof textOrDetails === "object" && textOrDetails !== null) {
      text = String(textOrDetails.text || "");
      notifTitle = String(textOrDetails.title || "VOTube");
      onclick = textOrDetails.onclick;
    } else {
      text = String(textOrDetails || "");
      if (title) notifTitle = String(title);
    }
    try {
      nativeBridge.notify(notifTitle, text);
    } catch (_e) {}
    return {
      remove: function () {}
    };
  }

  function GM_xmlhttpRequest(details) {
    return gmXmlHttpRequestImpl(details, null, null);
  }

  function GM_xmlHttpRequestPromise(details) {
    var handleRef = null;
    var p = new Promise(function (resolve, reject) {
      handleRef = gmXmlHttpRequestImpl(details, resolve, reject);
    });
    p.abort = function () {
      if (handleRef) handleRef.abort();
    };
    return p;
  }

  var scriptVersion = "1.12.10";
  try {
    var v = nativeBridge.getScriptVersion();
    if (v) scriptVersion = String(v);
  } catch (_e) {}

  var GM_info = {
    scriptHandler: "Tampermonkey",
    version: "5.3.3",
    platform: {
      os: "android",
      arch: "arm64",
      browserName: "Chrome",
      browserVersion: "131"
    },
    script: {
      name: "[VOT] - Voice Over Translation",
      namespace: "vot",
      version: scriptVersion,
      description: "Voice Over Translation inside VOTube Android"
    }
  };

  var GM = {
    info: GM_info,
    getValue: function (name, defaultValue) {
      return Promise.resolve(GM_getValue(name, defaultValue));
    },
    getValues: function (keysOrDefaults) {
      var out = {};
      if (Array.isArray(keysOrDefaults)) {
        for (var i = 0; i < keysOrDefaults.length; i++) {
          var k = keysOrDefaults[i];
          var val = GM_getValue(k, undefined);
          if (val !== undefined) out[k] = val;
        }
      } else if (keysOrDefaults && typeof keysOrDefaults === "object") {
        Object.keys(keysOrDefaults).forEach(function (k) {
          out[k] = GM_getValue(k, keysOrDefaults[k]);
        });
      }
      return Promise.resolve(out);
    },
    setValue: function (name, value) {
      GM_setValue(name, value);
      return Promise.resolve();
    },
    deleteValue: function (name) {
      GM_deleteValue(name);
      return Promise.resolve();
    },
    listValues: function () {
      return Promise.resolve(GM_listValues());
    },
    addStyle: function (css) {
      return Promise.resolve(GM_addStyle(css));
    },
    notification: function (details) {
      GM_notification(details);
      return Promise.resolve();
    },
    xmlHttpRequest: GM_xmlHttpRequestPromise,
    xmlhttpRequest: GM_xmlHttpRequestPromise
  };

  globalThis.unsafeWindow = globalThis;
  globalThis.GM_info = GM_info;
  globalThis.GM_getValue = GM_getValue;
  globalThis.GM_setValue = GM_setValue;
  globalThis.GM_deleteValue = GM_deleteValue;
  globalThis.GM_listValues = GM_listValues;
  globalThis.GM_addValueChangeListener = GM_addValueChangeListener;
  globalThis.GM_removeValueChangeListener = GM_removeValueChangeListener;
  globalThis.GM_addStyle = GM_addStyle;
  globalThis.GM_notification = GM_notification;
  globalThis.GM_xmlhttpRequest = GM_xmlhttpRequest;
  globalThis.GM = GM;

  // =========================================================================
  // 1. Cross-origin www.youtube.com fetch bridge for m.youtube.com
  //    Fixes VOT AudioDownloader (WEB_ABR / WEB_SABR) CORS failures when
  //    fetching www.youtube.com/tv, /youtubei/v1/player, /s/player/... from
  //    m.youtube.com so uncached & freshly uploaded videos translate reliably.
  // =========================================================================
  (function installYouTubeAudioFetchBridge() {
    if (globalThis.location && globalThis.location.hostname !== "m.youtube.com") return;
    if (typeof globalThis.fetch !== "function") return;

    var origFetch = globalThis.fetch.bind(globalThis);
    var WWW_YT_BRIDGE_RE = /^https:\/\/www\.youtube\.com\/(tv(?:$|[/?])|youtubei\/|s\/player\/|embed\/)/i;

    function parseRawHeaders(raw) {
      var headers = new Headers();
      if (!raw) return headers;
      var lines = raw.split(/\r?\n/);
      for (var i = 0; i < lines.length; i++) {
        var idx = lines[i].indexOf(":");
        if (idx > 0) {
          var k = lines[i].slice(0, idx).trim();
          var v = lines[i].slice(idx + 1).trim();
          try { headers.append(k, v); } catch (_e) {}
        }
      }
      return headers;
    }

    async function fetchViaGmXhr(urlStr, init, inputRequest) {
      var method = (init && init.method) || (inputRequest && inputRequest.method) || "GET";
      var mergedHeaders = normalizeHeaders(inputRequest && inputRequest.headers);
      var initHeaders = normalizeHeaders(init && init.headers);
      Object.keys(initHeaders).forEach(function (k) { mergedHeaders[k] = initHeaders[k]; });

      var hasOrigin = Object.keys(mergedHeaders).some(function (k) { return k.toLowerCase() === "origin"; });
      var hasReferer = Object.keys(mergedHeaders).some(function (k) { return k.toLowerCase() === "referer"; });
      if (!hasOrigin && /^https:\/\/www\.youtube\.com\//i.test(urlStr)) {
        mergedHeaders["Origin"] = "https://www.youtube.com";
      }
      if (!hasReferer && /^https:\/\/www\.youtube\.com\//i.test(urlStr)) {
        mergedHeaders["Referer"] = "https://www.youtube.com/";
      }

      var body = init && init.body !== undefined ? init.body : undefined;
      if (body === undefined && inputRequest && method !== "GET" && method !== "HEAD") {
        try { body = await inputRequest.clone().arrayBuffer(); } catch (_e) {}
      }

      var credentials = (init && init.credentials) || (inputRequest && inputRequest.credentials) || "same-origin";
      var signal = (init && init.signal) || (inputRequest && inputRequest.signal);

      return await new Promise(function (resolve, reject) {
        if (signal && signal.aborted) {
          reject(new DOMException("The operation was aborted.", "AbortError"));
          return;
        }
        var handle = null;
        var onAbort = function () {
          if (handle && handle.abort) handle.abort();
          reject(new DOMException("The operation was aborted.", "AbortError"));
        };
        if (signal) signal.addEventListener("abort", onAbort, { once: true });

        var cleanup = function () {
          if (signal) signal.removeEventListener("abort", onAbort);
        };

        handle = GM_xmlhttpRequest({
          method: method,
          url: urlStr,
          headers: mergedHeaders,
          data: body,
          responseType: "arraybuffer",
          anonymous: credentials === "omit",
          timeout: 30000,
          onload: function (resp) {
            cleanup();
            try {
              var resHeaders = parseRawHeaders(resp.responseHeaders);
              var response = new Response(resp.response || new ArrayBuffer(0), {
                status: resp.status || 200,
                statusText: resp.statusText || "",
                headers: resHeaders
              });
              try {
                Object.defineProperty(response, "url", { value: resp.finalUrl || urlStr });
              } catch (_e) {}
              resolve(response);
            } catch (e) {
              reject(e);
            }
          },
          onerror: function (err) {
            cleanup();
            reject(new TypeError((err && err.error) || "GM bridge fetch failed"));
          },
          ontimeout: function () {
            cleanup();
            reject(new TypeError("GM bridge fetch timed out"));
          },
          onabort: function () {
            cleanup();
            reject(new DOMException("The operation was aborted.", "AbortError"));
          }
        });
      });
    }

    globalThis.fetch = function (input, init) {
      var inputRequest = (typeof Request !== "undefined" && input instanceof Request) ? input : null;
      var urlStr = inputRequest ? inputRequest.url : (input instanceof URL ? input.href : String(input || ""));
      if (WWW_YT_BRIDGE_RE.test(urlStr)) {
        return fetchViaGmXhr(urlStr, init, inputRequest);
      }
      return origFetch(input, init);
    };
  })();

  // =========================================================================
  // 2. Portrait-mode VOT menu & dialog UX fix (injected directly into VOT's
  //    ShadowRoot so the 3-dots menu isn't squashed into the 230px player box)
  // =========================================================================
  var PORTRAIT_SHADOW_CSS = [
    "@media (orientation: portrait) {",
    "  .vot-overlay.vot-overlay__segmented-button-menu:not([aria-hidden='true']) {",
    "    position: fixed !important;",
    "    top: auto !important;",
    "    bottom: max(16px, env(safe-area-inset-bottom, 16px)) !important;",
    "    left: 12px !important;",
    "    right: 12px !important;",
    "    transform: none !important;",
    "    width: calc(100vw - 24px) !important;",
    "    max-width: 480px !important;",
    "    margin: 0 auto !important;",
    "    z-index: 2147483647 !important;",
    "  }",
    "  .vot-overlay.vot-overlay__segmented-button-menu .vot-menu {",
    "    width: 100% !important;",
    "    max-width: 100% !important;",
    "    min-width: 0 !important;",
    "    max-height: 68vh !important;",
    "    border-radius: 18px !important;",
    "    box-shadow: 0 12px 44px rgba(0, 0, 0, 0.82) !important;",
    "    border: 1px solid rgba(255, 255, 255, 0.14) !important;",
    "  }",
    "  .vot-overlay.vot-overlay__segmented-button-menu .vot-menu__body {",
    "    max-height: calc(68vh - 64px) !important;",
    "    min-height: 180px !important;",
    "    overflow-y: auto !important;",
    "    -webkit-overflow-scrolling: touch !important;",
    "    overscroll-behavior: contain !important;",
    "    touch-action: pan-y !important;",
    "    padding-bottom: 56px !important;",
    "    gap: 12px !important;",
    "  }",
    "  .vot-overlay.vot-overlay__segmented-button-menu .vot-slider-label,",
    "  .vot-overlay.vot-overlay__segmented-button-menu .vot-checkbox-label {",
    "    font-size: 14px !important;",
    "    line-height: 1.35 !important;",
    "  }",
    "  .vot-overlay.vot-overlay__segmented-button-menu input[type='range'] {",
    "    min-height: 32px !important;",
    "    touch-action: pan-x !important;",
    "  }",
    "  .vot-dialog-container {",
    "    position: fixed !important;",
    "    inset: 0 !important;",
    "    z-index: 2147483647 !important;",
    "  }",
    "  .vot-dialog {",
    "    width: calc(100vw - 24px) !important;",
    "    max-width: 480px !important;",
    "    max-height: 82vh !important;",
    "    border-radius: 18px !important;",
    "  }",
    "  .vot-dialog-content-wrapper {",
    "    max-height: calc(82vh - 56px) !important;",
    "    overflow-y: auto !important;",
    "    -webkit-overflow-scrolling: touch !important;",
    "    touch-action: pan-y !important;",
    "  }",
    "}"
  ].join("\n");

  function injectPortraitCssIntoShadowRoot(sr) {
    if (!sr || sr.querySelector("style[data-votube-portrait-fix]")) return;
    try {
      var st = document.createElement("style");
      st.setAttribute("data-votube-portrait-fix", "1");
      st.textContent = PORTRAIT_SHADOW_CSS;
      sr.appendChild(st);
    } catch (_e) {}
  }

  (function hookShadowRootForPortraitUx() {
    var origAttachShadow = Element.prototype.attachShadow;
    if (typeof origAttachShadow === "function" && !Element.prototype.__votubeShadowHooked) {
      Element.prototype.__votubeShadowHooked = true;
      Element.prototype.attachShadow = function (init) {
        var sr = origAttachShadow.call(this, init);
        if (this && this.tagName && String(this.tagName).toUpperCase().indexOf("VOT-") === 0) {
          setTimeout(function () { injectPortraitCssIntoShadowRoot(sr); }, 0);
        }
        return sr;
      };
    }

    // Fallback scan for any VOT shadow host mounted before hook
    function scanExistingHosts() {
      try {
        var hosts = document.querySelectorAll("vot-shadow-host");
        for (var i = 0; i < hosts.length; i++) {
          if (hosts[i].shadowRoot) injectPortraitCssIntoShadowRoot(hosts[i].shadowRoot);
        }
      } catch (_e) {}
    }

    if (document.readyState === "loading") {
      document.addEventListener("DOMContentLoaded", scanExistingHosts, { once: true });
    } else {
      scanExistingHosts();
    }
  })();

  // Ensure #movie_player doesn't clip fixed/floating VOT menu in portrait
  GM_addStyle([
    "@media (orientation: portrait) {",
    "  #movie_player, #player-container-id, .html5-video-player { contain: none !important; }",
    "}",
    ".vot-dialog-container { max-width: calc(100vw - 24px) !important; max-height: calc(100vh - 48px) !important; }"
  ].join("\n"));

  // =========================================================================
  // 3. Background audio playback keep-alive & lockscreen media controls
  // =========================================================================
  (function installBackgroundPlaybackSupport() {
    function isBgEnabled() {
      try { return Boolean(nativeBridge.isBackgroundAudioEnabled()); } catch (_e) { return true; }
    }

    try {
      var origHiddenDesc = Object.getOwnPropertyDescriptor(Document.prototype, "hidden");
      var origVisDesc = Object.getOwnPropertyDescriptor(Document.prototype, "visibilityState");
      Object.defineProperty(document, "hidden", {
        configurable: true,
        get: function () {
          if (isBgEnabled()) return false;
          return origHiddenDesc && origHiddenDesc.get ? origHiddenDesc.get.call(document) : false;
        }
      });
      Object.defineProperty(document, "visibilityState", {
        configurable: true,
        get: function () {
          if (isBgEnabled()) return "visible";
          return origVisDesc && origVisDesc.get ? origVisDesc.get.call(document) : "visible";
        }
      });
      Object.defineProperty(document, "webkitHidden", {
        configurable: true,
        get: function () { return document.hidden; }
      });
      Object.defineProperty(document, "webkitVisibilityState", {
        configurable: true,
        get: function () { return document.visibilityState; }
      });
    } catch (_e) {}

    var stopVisibilityEvent = function (ev) {
      if (isBgEnabled()) {
        ev.stopImmediatePropagation();
      }
    };
    document.addEventListener("visibilitychange", stopVisibilityEvent, true);
    document.addEventListener("webkitvisibilitychange", stopVisibilityEvent, true);
    window.addEventListener("visibilitychange", stopVisibilityEvent, true);

    var lastReportedPlaying = null;
    var lastReportedTitle = "";

    function getActiveVideo() {
      return document.querySelector("#movie_player video") || document.querySelector("video");
    }

    function getCleanVideoTitle() {
      var raw = String(document.title || "VOTube").replace(/\s*-\s*YouTube\s*$/i, "").trim();
      return raw || "VOTube";
    }

    function reportState() {
      var video = getActiveVideo();
      var playing = Boolean(video && !video.paused && !video.ended && video.readyState >= 2);
      var title = getCleanVideoTitle();
      if (playing !== lastReportedPlaying || (playing && title !== lastReportedTitle)) {
        lastReportedPlaying = playing;
        lastReportedTitle = title;
        try {
          nativeBridge.onPlaybackStateChanged(playing, title);
        } catch (_e) {}
      }
    }

    document.addEventListener("play", reportState, true);
    document.addEventListener("playing", reportState, true);
    document.addEventListener("pause", reportState, true);
    document.addEventListener("ended", reportState, true);
    setInterval(reportState, 2500);

    globalThis.__votubeMediaAction = function (action) {
      var video = getActiveVideo();
      if (!video) return;
      if (action === "play") {
        video.play().catch(function () {});
      } else if (action === "pause") {
        video.pause();
      } else if (action === "toggle") {
        if (video.paused) video.play().catch(function () {});
        else video.pause();
      }
      setTimeout(reportState, 150);
    };
  })();

  try {
    nativeBridge.reportBridgeReady(globalThis.location.href || "");
  } catch (_e) {}
})();
