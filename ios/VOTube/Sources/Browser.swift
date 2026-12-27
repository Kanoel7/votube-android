import SwiftUI
import WebKit

@MainActor final class Browser: NSObject, ObservableObject, WKNavigationDelegate, WKUIDelegate {
    static let home = URL(string: "https://www.youtube.com/")!
    static let source = "https://github.com/Kanoel7/votube-android/releases/latest/download/source.json"
    @Published var banner: String?
    @Published var update: String?
    @Published var values = UserDefaults.standard.dictionary(forKey: "gm") as? [String:String] ?? [:]
    let web: WKWebView
    private let bridge = Bridge()
    private var scripts: [WKUserScript] = []
    private var resetBanner: Task<Void, Never>?

    override init() {
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.allowsPictureInPictureMediaPlayback = true
        config.defaultWebpagePreferences.preferredContentMode = .desktop
        // WKWebView omits these tokens, so sites treat it as an unknown browser.
        config.applicationNameForUserAgent = "Version/17.6 Safari/605.1.15"
        web = WKWebView(frame: .zero, configuration: config)
        super.init()
        web.navigationDelegate = self
        web.uiDelegate = self
        web.allowsBackForwardNavigationGestures = true
        web.isOpaque = false
        web.backgroundColor = .black
        bridge.browser = self
        config.userContentController.addScriptMessageHandler(bridge, contentWorld: .page, name: "votNative")
        for (key, value) in ["responseLanguage": "ru", "defaultVolume": 100, "autoVolume": 15,
                            "enabledAutoVolume": true, "enabledSmartDucking": true, "showVideoSlider": true,
                            "sendErrorReports": false, "useAudioDownload": false] as [String:Any] {
            if values[key] == nil { values[key] = Self.json(["v": value]) }
        }
        do {
            for name in ["vot_ios_bridge", "votube_extensions", "vot-min.user"] {
                guard let url = Bundle.main.url(forResource: name, withExtension: "js") else {
                    throw CocoaError(.fileNoSuchFile)
                }
                var code = try String(contentsOf: url, encoding: .utf8)
                #if targetEnvironment(simulator)
                if name == "vot-min.user" {
                    code += "\nwindow.__smokeVOT = typeof vot.bootstrapContentScript === 'function';"
                }
                #endif
                scripts.append(WKUserScript(source: Self.wrap(code),
                    injectionTime: name == "vot_ios_bridge" ? .atDocumentStart : .atDocumentEnd,
                    forMainFrameOnly: true))
            }
            installScripts()
        } catch {
            banner = "Не удалось загрузить VOT. Переустановите приложение."
        }
        #if targetEnvironment(simulator)
        if ProcessInfo.processInfo.arguments.contains("--smoke") {
            web.loadHTMLString("<html><body><h1>VOTube</h1></body></html>", baseURL: Self.home)
            return
        }
        #endif
        home()
        Task { await checkUpdate() }
    }

    /// SideStore / AltStore installs updates. This only tells the user that one exists.
    private func checkUpdate() async {
        struct Source: Decodable {
            struct App: Decodable { struct Version: Decodable { let version: String }; let versions: [Version] }
            let apps: [App]
        }
        guard let url = URL(string: Self.source),
              let (data, _) = try? await URLSession.shared.data(from: url),
              let latest = try? JSONDecoder().decode(Source.self, from: data).apps.first?.versions.first?.version,
              let current = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String,
              latest.compare(current, options: .numeric) == .orderedDescending else { return }
        update = latest
        announce("Доступна VOTube \(latest). Обновите её в SideStore или AltStore.")
    }

    private static func wrap(_ source: String) -> String {
        """
        (function() {
          if (!['https://youtube.com','https://www.youtube.com','https://m.youtube.com',
                'https://music.youtube.com'].includes(location.origin)) return;
          \(source)
        })();
        """
    }

    private static func json(_ value: Any) -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: value) else { return "{}" }
        return String(decoding: data, as: UTF8.self)
    }

    private func installScripts() {
        let controller = web.configuration.userContentController
        controller.removeAllUserScripts()
        let setup = "globalThis.__votubeIosInitialStorage = \(Self.json(values));"
        controller.addUserScript(WKUserScript(source: Self.wrap(setup),
                                               injectionTime: .atDocumentStart, forMainFrameOnly: true))
        for script in scripts { controller.addUserScript(script) }
    }

    func store(_ key: String, _ raw: String?) {
        guard key.utf8.count <= 200, (raw?.utf8.count ?? 0) <= 262144,
              values[key] != raw, values[key] != nil || values.count < 512 else { return }
        values[key] = raw
        UserDefaults.standard.set(values, forKey: "gm")
        installScripts()
    }

    func setting<T>(_ key: String, _ fallback: T) -> Binding<T> {
        Binding(get: {
            guard let raw = self.values[key],
                  let obj = try? JSONSerialization.jsonObject(with: Data(raw.utf8)) as? [String:Any]
            else { return fallback }
            return obj["v"] as? T ?? fallback
        }, set: { value in
            let old = self.values[key] ?? ""
            let raw = Self.json(["v": value])
            self.store(key, raw)
            self.web.callAsyncJavaScript("window.__votNativeStorageChanged?.(key,old,raw)",
                arguments: ["key": key, "old": old, "raw": raw], in: nil, in: .page, completionHandler: nil)
        })
    }

    func home() { web.load(URLRequest(url: Self.home)) }

    func announce(_ text: String) {
        banner = text
        resetBanner?.cancel()
        resetBanner = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            if !Task.isCancelled { self?.banner = nil }
        }
    }

    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        if action.targetFrame?.isMainFrame == false { return decisionHandler(.allow) }
        guard let url = action.request.url, let host = url.host, url.scheme == "https"
        else { return decisionHandler(.cancel) }
        if host == "youtube.com" || host.hasSuffix(".youtube.com") || host == "youtu.be" ||
            host == "google.com" || host.hasSuffix(".google.com") {
            if action.targetFrame == nil {
                decisionHandler(.cancel)
                webView.load(action.request)
            } else { decisionHandler(.allow) }
        } else {
            decisionHandler(.cancel)
            if action.navigationType == .linkActivated { UIApplication.shared.open(url) }
        }
    }

    #if targetEnvironment(simulator)
    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard ProcessInfo.processInfo.arguments.contains("--smoke") else { return }
        webView.callAsyncJavaScript("""
            if (!window.__smokeVOT || !window.__votubeExtensionsLoaded || !window.__votubeGmBridgeReady ||
                typeof GM.xmlHttpRequest !== 'function' || GM_getValue('responseLanguage') !== 'ru') return false;
            GM_setValue('votube_sb_enabled', true);
            GM_setValue('votube_highlight_skip', true);
            let blocked = false;
            try { await GM.xmlHttpRequest({url:'https://example.invalid/blocked'}); }
            catch (_) { blocked = true; }
            let result = await webkit.messageHandlers.votNative.postMessage({type:'storageSet',key:'test',rawJson:'{}'});
            return blocked && result === true && !!document.querySelector('#votube-skip-highlight');
        """, arguments: [:], in: nil, in: .page) { result in
            if (try? result.get() as? Bool) == true {
                let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
                try? Data("ok".utf8).write(to: url.appendingPathComponent("smoke"))
            }
        }
    }
    #endif

    func webView(_ webView: WKWebView, didCommit navigation: WKNavigation!) {
        bridge.cancelAll()
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!,
                 withError error: Error) {
        if (error as NSError).code != NSURLErrorCancelled { announce("Не удалось открыть страницу. Проверьте сеть и обновите.") }
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { webView.reload() }
}

@MainActor private final class Bridge: NSObject, WKScriptMessageHandlerWithReply {
    weak var browser: Browser?
    private let transport = Transport()
    private var tasks: [String: Task<[String:Any], Never>] = [:]

    func cancelAll() {
        for task in tasks.values { task.cancel() }
        tasks.removeAll()
    }

    func userContentController(_ userContentController: WKUserContentController,
                               didReceive message: WKScriptMessage) async -> (Any?, String?) {
        let origin = message.frameInfo.securityOrigin
        guard message.frameInfo.isMainFrame, origin.protocol == "https",
              [0,443].contains(origin.port),
              ["www.youtube.com", "youtube.com", "m.youtube.com", "music.youtube.com"].contains(origin.host),
              let browser, let data = message.body as? [String:Any] else { return (nil, "Invalid origin or message") }
        let id = data["id"] as? String ?? ""
        switch data["type"] as? String {
        case "storageSet", "storageDelete":
            if let key = data["key"] as? String { browser.store(key, data["rawJson"] as? String) }
        case "xhrAbort": tasks[id]?.cancel()
        case "xhrRequest":
            guard !id.isEmpty, tasks[id] == nil, tasks.count < 20 else { return (nil, "Invalid or busy request") }
            let task = Task { [transport] in await transport.send(data, id: id) }
            tasks[id] = task
            defer { tasks[id] = nil }
            return (await task.value, nil)
        case "notify":
            if let text = data["text"] as? String { browser.announce(String(text.prefix(220))) }
        default: break
        }
        return (true, nil)
    }
}
