import Foundation

// JavaScript für die Anmeldeseite (CookieLogin.kt der App): extractJs der Bridge ausführen, Kopfzeilen und Inhalte der Anfragen
// mitschneiden, die eine Quelle verlangt, und den Stand der Seite abholen. Die Skripte sind dieselben wie auf Android.

extension NetCookieLogin {
    /// Name des Zustands auf der Seite (window.…) – Ergebnis von extractJs und mitgeschnittene Anfragen.
    private static let state = "__meshupLogin"

    /// Von selbst absenden: Werte vollständig und die Seite am Ziel (ohne waitForUrl genügen die Werte).
    public static func autoSubmit(_ fields: [NetLoginField], _ values: [String: String], waitForUrl: String?, url: String?) -> Bool {
        complete(fields, values) && urlMatches(waitForUrl, url)
    }

    /// Schlüssel eines mitgeschnittenen Werts wie im Hook ([hookScript]).
    public static func capturedKey(_ type: String, _ name: String, _ urlRegex: String?) -> String { "\(type)|\(name)|\(urlRegex ?? "")" }

    /// Startet extractJs als Ausdruck ([viaEval] false) bzw. über eval (für Code aus mehreren Anweisungen; scheitert, wenn die Seite
    /// eval per CSP verbietet). Das Promise legt sein Ergebnis in window.__meshupLogin ab; [pollScript] holt es. Läuft je Seite einmal.
    public static func extractScript(_ code: String, viaEval: Bool) -> String {
        let run = viaEval ? "eval(\(jsString(code)))" : "(function(){return (\n\(code)\n);})()"
        return """
        (function(){
          var s = window.\(state) = window.\(state) || {};
          if (s.x) return 'running';
          s.x = {state: 'running'};
          var fail = function(e){ s.x = {state: 'error', error: String(e)}; };
          try {
            Promise.resolve(\(run)).then(function(r){
              var o = {};
              if (r && typeof r === 'object') Object.keys(r).forEach(function(k){ var v = r[k]; if (v !== null && v !== undefined) o[k] = typeof v === 'string' ? v : JSON.stringify(v); });
              s.x = {state: 'done', result: o};
            }, fail);
          } catch (e) { fail(e); }
          return 'started';
        })()
        """
    }

    /// Vor einem zweiten Versuch über eval den gescheiterten Zustand vergessen.
    public static let forgetExtract = "delete (window.\(state) || {}).x"

    /// Schneidet Kopfzeilen und Inhalte von fetch- und XHR-Anfragen mit, die eine Quelle verlangt ([requestHeader] bzw.
    /// [requestBody]); nil = keine verlangt. Auf iOS schon vor dem Laden der Seite eingesetzt – auch frühe Anfragen zählen.
    public static func hookScript(_ sources: [NetLoginFieldSource]) -> String? {
        var seen = Set<String>()
        let rules = sources.filter { $0.type == requestHeader || $0.type == requestBody }
            .filter { seen.insert(capturedKey($0.type, $0.name, $0.requestUrlRegex)).inserted }
        guard !rules.isEmpty else { return nil }
        let list = rules.map { "{t:\(jsString($0.type)),n:\(jsString($0.name)),r:\(jsString($0.requestUrlRegex ?? ""))}" }.joined(separator: ",")
        return """
        (function(){
          var s = window.\(state) = window.\(state) || {};
          if (s.hooked) return;
          s.hooked = true;
          s.c = s.c || {};
          var rules = [\(list)];
          var pick = function(body, name){
            try {
              if (body === null || body === undefined) return null;
              if (typeof FormData !== 'undefined' && body instanceof FormData) return body.get(name);
              if (typeof URLSearchParams !== 'undefined' && body instanceof URLSearchParams) return body.get(name);
              if (typeof body === 'string') {
                try { var o = JSON.parse(body); var v = name.split('.').reduce(function(a, k){ return a == null ? null : a[k]; }, o); if (v !== null && v !== undefined) return typeof v === 'string' ? v : JSON.stringify(v); } catch (e) {}
                return new URLSearchParams(body).get(name);
              }
            } catch (e) {}
            return null;
          };
          var check = function(url, headers, body){
            rules.forEach(function(x){
              try {
                if (x.r && !new RegExp(x.r).test(url)) return;
                var v = x.t === 'request_header' ? headers[x.n.toLowerCase()] : pick(body, x.n);
                if (v !== null && v !== undefined && v !== '') s.c[x.t + '|' + x.n + '|' + x.r] = String(v);
              } catch (e) {}
            });
          };
          var lower = function(h){
            var o = {};
            try {
              if (!h) return o;
              if (typeof h.forEach === 'function') h.forEach(function(v, k){ o[String(k).toLowerCase()] = v; });
              else Object.keys(h).forEach(function(k){ o[k.toLowerCase()] = h[k]; });
            } catch (e) {}
            return o;
          };
          if (window.fetch) {
            var f = window.fetch;
            window.fetch = function(input, init){
              try {
                var url = typeof input === 'string' ? input : (input && input.url) || '';
                var h = lower(init && init.headers ? init.headers : input && input.headers);
                check(String(url), h, init && init.body);
              } catch (e) {}
              return f.apply(this, arguments);
            };
          }
          var X = window.XMLHttpRequest && window.XMLHttpRequest.prototype;
          if (X) {
            var open = X.open, set = X.setRequestHeader, send = X.send;
            X.open = function(m, url){ this.__mu = {url: String(url), h: {}}; return open.apply(this, arguments); };
            X.setRequestHeader = function(k, v){ try { if (this.__mu) this.__mu.h[String(k).toLowerCase()] = v; } catch (e) {} return set.apply(this, arguments); };
            X.send = function(body){ try { if (this.__mu) check(this.__mu.url, this.__mu.h, body); } catch (e) {} return send.apply(this, arguments); };
          }
        })()
        """
    }

    /// Liest den Stand der Seite: Ergebnis von extractJs, mitgeschnittene Anfragen und die gefragten localStorage-Werte.
    public static func pollScript(_ localStorageKeys: [String]) -> String {
        let keys = Set(localStorageKeys).sorted().map(jsString).joined(separator: ",")
        return """
        (function(){
          var s = window.\(state) || {};
          var l = {};
          try { [\(keys)].forEach(function(k){ var v = window.localStorage.getItem(k); if (v !== null) l[k] = v; }); } catch (e) {}
          return JSON.stringify({x: s.x || null, c: s.c || {}, l: l});
        })()
        """
    }

    /// Stand der Seite laut [pollScript].
    public struct PageState: Equatable, Sendable {
        /// extractJs: nil = läuft noch bzw. nicht gestartet; sonst sein Ergebnis (auch leer).
        public var extracted: [String: String]?
        /// extractJs ist gescheitert (etwa SyntaxError als Ausdruck oder eval per CSP verboten).
        public var extractFailed = false
        /// Mitgeschnittene Anfragen: [capturedKey] → Wert.
        public var captured: [String: String] = [:]
        public var localStorage: [String: String] = [:]

        public init() {}
    }

    /// Antwort auf [pollScript] lesen (WKWebView liefert den Text selbst); Unlesbares → nil.
    public static func parsePoll(_ raw: String?) -> PageState? {
        guard let raw, let o = (try? JSONSerialization.jsonObject(with: Data(raw.utf8))) as? [String: Any] else { return nil }
        func strings(_ any: Any?) -> [String: String] {
            (any as? [String: Any] ?? [:]).compactMapValues { v in v is NSNull ? nil : v as? String ?? (v as? NSNumber)?.stringValue }
        }
        let x = o["x"] as? [String: Any]
        var out = PageState()
        out.extracted = x?["state"] as? String == "done" ? strings(x?["result"]) : nil
        out.extractFailed = x?["state"] as? String == "error"
        out.captured = strings(o["c"])
        out.localStorage = strings(o["l"])
        return out
    }

    /// Text als JavaScript-Zeichenkette (mit Anführungszeichen, alles Nötige maskiert – auch </script> und Zeilentrenner).
    public static func jsString(_ s: String) -> String {
        var b = "\""
        for c in s.unicodeScalars {
            switch c {
            case "\\": b += "\\\\"
            case "\"": b += "\\\""
            case "\n": b += "\\n"
            case "\r": b += "\\r"
            case "\t": b += "\\t"
            case "<": b += "\\u003c"
            case "\u{2028}": b += "\\u2028"
            case "\u{2029}": b += "\\u2029"
            default: if c.value < 0x20 { b += String(format: "\\u%04x", c.value) } else { b.unicodeScalars.append(c) }
            }
        }
        return b + "\""
    }

    /// Darf die App diese Adresse laden? Nur Webseiten (https, http).
    public static func loadable(_ url: String?) -> Bool {
        guard let u = url?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() else { return false }
        return u.hasPrefix("https://") || u.hasPrefix("http://")
    }
}
