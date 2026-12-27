(function () {
  "use strict";

  if (globalThis.__votubeGmBridgeReady) {
    return;
  }
  globalThis.__votubeGmBridgeReady = true;

  function postNative(payload) {
    try {
      if (globalThis.webkit && globalThis.webkit.messageHandlers && globalThis.webkit.messageHandlers.votNative) {
        return globalThis.webkit.messageHandlers.votNative.postMessage(payload);
      }
    } catch (err) {
      console.error("[VOTube-iOS] postMessage error:", err);
    }
  }

  // Synchronously hydrated at document-start from iOS UserDefaults
  var storageCache = Object.assign({}, globalThis.__votubeIosInitialStorage || {});
  var valueListeners = new Map();
  var nextListenerId = 1;
  var pendingXhr = new Map();
  var pageId = crypto.randomUUID();
  var nextReqId = 1;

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
          console.error("[VOTube-iOS] GM value listener error:", err);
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

  function concatChunks(chunks) {
    var total = 0;
    for (var i = 0; i < chunks.length; i++) total += chunks[i].length;
    var out = new Uint8Array(total);
    var offset = 0;
    for (var j = 0; j < chunks.length; j++) {
      out.set(chunks[j], offset);
      offset += chunks[j].length;
    }
    return out;
  }

  function normalizeHeaders(input) {
    var result = {};
    if (!input) return result;
    if (typeof Headers !== "undefined" && input instanceof Headers) {
      input.forEach(function (v, k) { result[k] = String(v); });
      return result;
    }
    if (Array.isArray(input)) {
      for (var i = 0; i < input.length; i++) {
        var pair = input[i];
        if (pair && pair.length >= 2) result[String(pair[0])] = String(pair[1]);
      }
      return result;
    }
    if (typeof input === "object") {
      Object.keys(input).forEach(function (k) {
        var v = input[k];
        if (v !== undefined && v !== null) result[k] = String(v);
      });
    }
    return result;
  }

  function extractContentType(rawHeaders) {
    if (!rawHeaders) return "";
    var lines = rawHeaders.split(/\r?\n/);
    for (var i = 0; i < lines.length; i++) {
      var idx = lines[i].indexOf(":");
      if (idx > 0 && lines[i].slice(0, idx).trim().toLowerCase() === "content-type") {
        return lines[i].slice(idx + 1).trim();
      }
    }
    return "";
  }

  async function encodeRequestBody(data) {
    if (data === null || data === undefined) return { bodyType: "none", bodyData: "" };
    if (typeof data === "string") return { bodyType: "text", bodyData: data };
    if (typeof URLSearchParams !== "undefined" && data instanceof URLSearchParams) {
      return { bodyType: "text", bodyData: data.toString() };
    }
    if (data instanceof ArrayBuffer) {
      return { bodyType: "base64", bodyData: uint8ToBase64(new Uint8Array(data)) };
    }
    if (ArrayBuffer.isView(data)) {
      return { bodyType: "base64", bodyData: uint8ToBase64(new Uint8Array(data.buffer, data.byteOffset, data.byteLength)) };
    }
    if (typeof Blob !== "undefined" && data instanceof Blob) {
      var ab = await data.arrayBuffer();
      return { bodyType: "base64", bodyData: uint8ToBase64(new Uint8Array(ab)) };
    }
    return { bodyType: "text", bodyData: String(data) };
  }

  function gmXmlHttpRequestImpl(details, resolvePromise, rejectPromise) {
    var reqId = pageId + "_" + (nextReqId++);
    var aborted = false;

    var entry = {
      details: details || {},
      resolve: resolvePromise,
      reject: rejectPromise,
      aborted: false,
      meta: null,
      chunks: []
    };
    pendingXhr.set(reqId, entry);

    var handle = {
      abort: function () {
        if (aborted) return;
        aborted = true;
        entry.aborted = true;
        postNative({ type: "xhrAbort", id: reqId });
        globalThis.__votNativeXhrEnd(reqId);
      }
    };

    Promise.resolve()
      .then(function () { return encodeRequestBody(details.data); })
      .then(function (encoded) {
        if (aborted || !pendingXhr.has(reqId)) return;
        return postNative({
          type: "xhrRequest",
          id: reqId,
          url: String(details.url || ""),
          method: String(details.method || "GET").toUpperCase(),
          headers: normalizeHeaders(details.headers),
          bodyType: encoded.bodyType,
          bodyData: encoded.bodyData,
          timeout: typeof details.timeout === "number" ? details.timeout : 30000,
          redirect: details.redirect || "follow",
          anonymous: Boolean(details.anonymous)
        }).then(function (response) {
          if (!pendingXhr.has(reqId)) return;
          globalThis.__votNativeXhrStart(response);
          for (const chunk of response.chunks || []) globalThis.__votNativeXhrChunk(reqId, chunk);
          globalThis.__votNativeXhrEnd(reqId);
        });
      })
      .catch(function (err) {
        if (!pendingXhr.has(reqId)) return;
        pendingXhr.delete(reqId);
        var msg = String(err && err.message ? err.message : err);
        if (typeof details.onerror === "function") {
          try { details.onerror({ error: msg }); } catch (_e) {}
        }
        if (rejectPromise) rejectPromise(new Error(msg));
      });

    return handle;
  }

  globalThis.__votNativeXhrStart = function (meta) {
    if (!meta || !meta.id) return;
    var entry = pendingXhr.get(meta.id);
    if (!entry) return;
    entry.meta = meta;
    entry.chunks = [];
  };

  globalThis.__votNativeXhrChunk = function (id, base64Chunk) {
    var entry = pendingXhr.get(id);
    if (!entry || !base64Chunk) return;
    entry.chunks.push(base64ToUint8(base64Chunk));
  };

  globalThis.__votNativeXhrEnd = function (id) {
    var entry = pendingXhr.get(id);
    if (!entry) return;
    pendingXhr.delete(id);

    var meta = entry.meta || { outcome: "error", error: "Missing response metadata" };
    var details = entry.details;

    if (meta.outcome === "abort" || entry.aborted) {
      if (typeof details.onabort === "function") {
        try { details.onabort({}); } catch (_e) {}
      }
      if (entry.reject) entry.reject(new DOMException("Aborted", "AbortError"));
      return;
    }

    if (meta.outcome === "timeout") {
      if (typeof details.ontimeout === "function") {
        try { details.ontimeout({ error: "Timeout" }); } catch (_e) {}
      }
      if (entry.reject) entry.reject(new Error("Timeout"));
      return;
    }

    if (meta.outcome === "error") {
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
      var bytes = concatChunks(entry.chunks);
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
          try { responseValue = JSON.parse(responseText); } catch (_e) { responseValue = null; }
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

      if (typeof details.onload === "function") details.onload(responseObj);
      if (typeof details.onloadend === "function") details.onloadend(responseObj);
      if (entry.resolve) entry.resolve(responseObj);
    } catch (buildErr) {
      var msg = String(buildErr && buildErr.message ? buildErr.message : buildErr);
      if (typeof details.onerror === "function") {
        try { details.onerror({ error: msg }); } catch (_e) {}
      }
      if (entry.reject) entry.reject(new Error(msg));
    }
  };

  globalThis.__votNativeStorageChanged = function (key, oldRawJson, newRawJson) {
    storageCache[key] = newRawJson;
    notifyValueListeners(key, parseStoredValue(oldRawJson, undefined), parseStoredValue(newRawJson, undefined), true);
  };


  function GM_getValue(name, defaultValue) {
    var key = String(name);
    if (!Object.prototype.hasOwnProperty.call(storageCache, key)) {
      return defaultValue;
    }
    return parseStoredValue(storageCache[key], defaultValue);
  }

  function GM_setValue(name, value) {
    var key = String(name);
    var oldVal = GM_getValue(key, undefined);
    var rawJson = serializeStoredValue(value);
    storageCache[key] = rawJson;
    postNative({ type: "storageSet", key: key, rawJson: rawJson });
    notifyValueListeners(key, oldVal, value, false);
  }

  function GM_deleteValue(name) {
    var key = String(name);
    var oldVal = GM_getValue(key, undefined);
    delete storageCache[key];
    postNative({ type: "storageDelete", key: key });
    notifyValueListeners(key, oldVal, undefined, false);
  }

  function GM_listValues() {
    return Object.keys(storageCache).sort();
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
      if (target) target.appendChild(style);
      else document.addEventListener("DOMContentLoaded", function () {
        (document.head || document.documentElement).appendChild(style);
      }, { once: true });
      return style;
    } catch (_e) {
      return null;
    }
  }

  function GM_notification(textOrDetails, title) {
    var text = typeof textOrDetails === "object" && textOrDetails ? String(textOrDetails.text || "") : String(textOrDetails || "");
    var notifTitle = typeof textOrDetails === "object" && textOrDetails ? String(textOrDetails.title || "VOTube") : String(title || "VOTube");
    postNative({ type: "notify", title: notifTitle, text: text });
    return { remove: function () {} };
  }

  function GM_xmlhttpRequest(details) {
    return gmXmlHttpRequestImpl(details, null, null);
  }

  function GM_xmlHttpRequestPromise(details) {
    var handleRef = null;
    var p = new Promise(function (resolve, reject) {
      handleRef = gmXmlHttpRequestImpl(details, resolve, reject);
    });
    p.abort = function () { if (handleRef) handleRef.abort(); };
    return p;
  }

  var GM_info = {
    scriptHandler: "Tampermonkey",
    version: "5.3.3",
    platform: {
      os: "ios",
      arch: "arm64",
      browserName: "Chrome",
      browserVersion: "131"
    },
    script: {
      name: "[VOT] - Voice Over Translation",
      namespace: "vot",
      version: String(globalThis.__votubeIosScriptVersion || "1.12.10"),
      description: "Voice Over Translation inside VOTube iPadOS/iOS"
    }
  };

  var GM = {
    info: GM_info,
    getValue: function (name, def) { return Promise.resolve(GM_getValue(name, def)); },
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
    setValue: function (name, value) { GM_setValue(name, value); return Promise.resolve(); },
    deleteValue: function (name) { GM_deleteValue(name); return Promise.resolve(); },
    listValues: function () { return Promise.resolve(GM_listValues()); },
    addStyle: function (css) { return Promise.resolve(GM_addStyle(css)); },
    notification: function (details) { GM_notification(details); return Promise.resolve(); },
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

  // Responsive Shadow DOM menu fix for compact portrait windows (iPhone / iPad Split View)
  var COMPACT_SHADOW_CSS = [
    "@media (max-width: 680px) and (orientation: portrait) {",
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
    "    max-height: 68vh !important;",
    "    border-radius: 18px !important;",
    "  }",
    "  .vot-overlay.vot-overlay__segmented-button-menu .vot-menu__body {",
    "    max-height: calc(68vh - 64px) !important;",
    "    overflow-y: auto !important;",
    "    -webkit-overflow-scrolling: touch !important;",
    "    padding-bottom: 56px !important;",
    "  }",
    "}"
  ].join("\n");

  (function hookShadowRoot() {
    var origAttach = Element.prototype.attachShadow;
    if (typeof origAttach === "function" && !Element.prototype.__votubeShadowHooked) {
      Element.prototype.__votubeShadowHooked = true;
      Element.prototype.attachShadow = function (init) {
        var sr = origAttach.call(this, init);
        if (this && this.tagName && String(this.tagName).toUpperCase().indexOf("VOT-") === 0) {
          setTimeout(function () {
            if (!sr.querySelector("style[data-votube-ios-fix]")) {
              var st = document.createElement("style");
              st.setAttribute("data-votube-ios-fix", "1");
              st.textContent = COMPACT_SHADOW_CSS;
              sr.appendChild(st);
            }
          }, 0);
        }
        return sr;
      };
    }
  })();

})();
