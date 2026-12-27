import Foundation

// Keep the translation transport separate from WebKit's signed-in session.
final class Transport: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private static let domains = [
        "yandex.ru", "yandex.net", "yandex.com", "youtube.com", "googlevideo.com",
        "ytimg.com", "raw.githubusercontent.com", "github.com", "toil.cc",
        "vtrans.eu.cc", "fonts.googleapis.com", "fonts.gstatic.com", "sponsor.ajay.app"
    ]

    static func allowed(_ url: URL) -> Bool {
        guard url.scheme == "https", let host = url.host?.lowercased(),
              url.user == nil, url.password == nil, (url.port ?? 443) == 443 else { return false }
        return domains.contains { host == $0 || host.hasSuffix("." + $0) }
    }

    private let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.urlCache = nil
        return URLSession(configuration: config)
    }()

    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        guard let url = request.url, Self.allowed(url),
              url.host == response.url?.host else { return completionHandler(nil) }
        completionHandler(request)
    }

    func send(_ message: [String: Any], id: String) async -> [String: Any] {
        do {
            guard let raw = message["url"] as? String, let url = URL(string: raw), Self.allowed(url),
                  let method = message["method"] as? String, ["GET", "POST", "HEAD", "PUT"].contains(method)
            else { throw URLError(.unsupportedURL) }
            var request = URLRequest(url: url)
            request.httpMethod = method
            request.timeoutInterval = min(180, max(1, (message["timeout"] as? Double ?? 30000) / 1000))
            for (name, value) in message["headers"] as? [String: String] ?? [:] {
                if ["host", "cookie", "connection", "content-length", "accept-encoding",
                    "proxy-authorization"].contains(name.lowercased()) { continue }
                guard !name.contains(where: \.isNewline), !value.contains(where: \.isNewline) else { continue }
                request.setValue(value, forHTTPHeaderField: name)
            }
            if ["POST", "PUT"].contains(method), let body = message["bodyData"] as? String {
                request.httpBody = message["bodyType"] as? String == "base64" ?
                    Data(base64Encoded: body) : Data(body.utf8)
            }
            let delegate: URLSessionTaskDelegate = message["redirect"] as? String == "manual" ? NoRedirect() : self
            let (file, response) = try await session.download(for: request, delegate: delegate)
            defer { try? FileManager.default.removeItem(at: file) }
            guard let http = response as? HTTPURLResponse,
                  let size = try file.resourceValues(forKeys: [.fileSizeKey]).fileSize,
                  size <= 64 * 1024 * 1024 else { throw URLError(.dataLengthExceedsMaximum) }
            let bytes = try Data(contentsOf: file, options: .mappedIfSafe)
            let step = 384 * 1024
            var chunks = [String]()
            for start in stride(from: 0, to: bytes.count, by: step) {
                try Task.checkCancellation()
                chunks.append(bytes[start..<min(start + step, bytes.count)].base64EncodedString())
            }
            let headers = http.allHeaderFields.compactMap { key, value -> String? in
                guard let name = key as? String, name.lowercased() != "set-cookie" else { return nil }
                return "\(name): \(value)"
            }.joined(separator: "\r\n")
            return ["id": id, "outcome": "load", "status": http.statusCode,
                    "finalUrl": http.url?.absoluteString ?? raw, "responseHeaders": headers, "chunks": chunks]
        } catch {
            return ["id": id, "outcome": (error as? URLError)?.code == .timedOut ? "timeout" : "error",
                    "error": error.localizedDescription]
        }
    }
}

private final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
