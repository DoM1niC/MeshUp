import MeshUpCore
import Observation
import SwiftUI
import WebKit

/// Die Anmeldeseite eines Netzes (ui/networks/NetCookieLogin.kt, CookieWeb): eine eigene, leere Sitzung mit nicht dauerhaftem
/// Datenspeicher. Fragt jede Sekunde den Stand der Seite ab – Cookies samt HttpOnly über den Cookie-Speicher, localStorage,
/// extractJs der Bridge und mitgeschnittene Anfragen über JavaScript (Kern: NetCookieScripts.swift).
@MainActor
@Observable
final class NetCookieWeb: NSObject {
    let step: NetLoginStep
    /// Werte je Feld-ID, soweit gefunden.
    private(set) var values = [String: String]()
    /// Alles da und die Seite am Ziel der Bridge: von selbst absenden.
    private(set) var ready = false
    /// Der Prozess der Seite ist weg (abgestürzt oder vom System beendet).
    private(set) var crashed = false
    private(set) var progress = 0.0
    private(set) var host = ""

    @ObservationIgnored private(set) var view: WKWebView!
    @ObservationIgnored private let store = WKWebsiteDataStore.nonPersistent()
    @ObservationIgnored private var page = NetCookieLogin.PageState()
    /// extractJs ist als Ausdruck gescheitert: auf der nächsten Seite gleich über eval.
    @ObservationIgnored private var viaEval = false
    @ObservationIgnored private var observers = [NSKeyValueObservation]()
    @ObservationIgnored private let pollJs: String

    init(step: NetLoginStep) {
        self.step = step
        let sources = step.fields.flatMap(\.sources)
        pollJs = NetCookieLogin.pollScript(sources.filter { $0.type == NetCookieLogin.localStorage }.map(\.name))
        super.init()
        // Mit Proxy auch die Anmeldeseite darüber, ohne Ausweichen auf direkt (Transport/Proxy.swift).
        store.proxyConfigurations = NetProxy.proxyConfigurations()
        let config = WKWebViewConfiguration()
        config.websiteDataStore = store
        config.preferences.javaScriptCanOpenWindowsAutomatically = true
        // Schon vor dem ersten Skript der Seite, damit auch frühe Anfragen zählen.
        if let hook = NetCookieLogin.hookScript(sources) {
            config.userContentController.addUserScript(WKUserScript(source: hook, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        }
        let agent = step.userAgent ?? ""
        // Manche Netze wollen einen Desktop-Browser – die Bridge nennt dann dessen Kennung; dann auch die breite Seite.
        if !agent.isEmpty, !agent.contains("Mobile") { config.defaultWebpagePreferences.preferredContentMode = .desktop }
        view = WKWebView(frame: .zero, configuration: config)
        if !agent.isEmpty { view.customUserAgent = agent }
        view.allowsBackForwardNavigationGestures = true
        view.navigationDelegate = self
        view.uiDelegate = self
        observers = [
            view.observe(\.estimatedProgress) { [weak self] v, _ in
                MainActor.assumeIsolated { self?.progress = v.isLoading ? v.estimatedProgress : 1 }
            },
            view.observe(\.url) { [weak self] v, _ in
                MainActor.assumeIsolated { self?.host = v.url?.host ?? "" }
            },
        ]
        if let s = step.url, NetCookieLogin.loadable(s), let url = URL(string: s.trimmingCharacters(in: .whitespacesAndNewlines)) {
            host = url.host ?? ""
            view.load(URLRequest(url: url))
        }
    }

    /// Abfragen, solange die Seite offen ist.
    func poll() async {
        while !Task.isCancelled, !crashed, !ready {
            try? await Task.sleep(for: .seconds(1))
            if Task.isCancelled { return }
            if let state = NetCookieLogin.parsePoll(try? await view.evaluateJavaScript(pollJs) as? String) {
                page = state
                // Kein Ausdruck (mehrere Anweisungen): noch einmal über eval.
                if state.extractFailed, !viaEval { await extractAgain() }
            }
            await refresh()
        }
    }

    private func refresh() async {
        let cookies = await store.httpCookieStore.allCookies()
        let current = view.url
        // Ohne Domain der Quelle: die gerade geladene Seite, sonst die Anmeldeseite.
        let hosts = [current?.host, step.url.flatMap { URL(string: $0)?.host }].compactMap { $0?.lowercased() }
        values = NetCookieLogin.collect(step.fields, extracted: page.extracted ?? [:], cookie: { name, domain in
            let wanted = domain.map { [$0.lowercased()] } ?? hosts
            for w in wanted {
                let host = w.trimmingCharacters(in: CharacterSet(charactersIn: "."))
                if let c = cookies.first(where: { c in
                    let d = c.domain.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
                    return c.name == name && (d == host || d.hasSuffix("." + host) || host.hasSuffix("." + d))
                }) { return c.value }
            }
            return nil
        }, localStorage: { self.page.localStorage[$0] }, captured: page.captured)
        ready = NetCookieLogin.autoSubmit(step.fields, values, waitForUrl: step.waitForUrl, url: current?.absoluteString)
    }

    private func extract() async {
        guard let code = step.extractJs, !code.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        let started = try? await view.evaluateJavaScript(NetCookieLogin.extractScript(code, viaEval: viaEval)) as? String
        // Als Ausdruck nicht lesbar (Syntaxfehler): über eval.
        if started == nil, !viaEval { await extractAgain() }
    }

    private func extractAgain() async {
        guard let code = step.extractJs, !code.isEmpty else { return }
        viaEval = true
        _ = try? await view.evaluateJavaScript(NetCookieLogin.forgetExtract)
        _ = try? await view.evaluateJavaScript(NetCookieLogin.extractScript(code, viaEval: true))
    }

    /// Fertig, abgebrochen oder zurück: Seite anhalten, Cookies und Daten der Sitzung löschen.
    func wipe() {
        view.stopLoading()
        view.navigationDelegate = nil
        view.uiDelegate = nil
        observers = []
        store.removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast) {}
    }
}

extension NetCookieWeb: WKNavigationDelegate, WKUIDelegate {
    /// Nur Webseiten – keine anderen Apps und keine Dateien (Rahmen der Seite wie about:blank bleiben erlaubt).
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy {
        guard action.targetFrame?.isMainFrame ?? true else { return .allow }
        let url = action.request.url?.absoluteString
        return NetCookieLogin.loadable(url) || url == "about:blank" ? .allow : .cancel
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        Task {
            await extract()
            await refresh()
        }
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { crashed = true }

    /// Neue Fenster (window.open, target=_blank) öffnen in derselben Ansicht.
    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for action: WKNavigationAction,
                 windowFeatures: WKWindowFeatures) -> WKWebView? {
        if NetCookieLogin.loadable(action.request.url?.absoluteString) { webView.load(action.request) }
        return nil
    }
}

struct NetCookieWebView: UIViewRepresentable {
    let web: NetCookieWeb

    func makeUIView(context: Context) -> WKWebView { web.view }

    func updateUIView(_ view: WKWebView, context: Context) {}
}
