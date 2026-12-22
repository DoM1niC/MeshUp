import CoreGraphics
import Foundation
import ImageIO

/// Liest Lottie-JSON (bodymovin) in [LottieAnimation]. Die Datei kommt von fremden Geräten: Alles ist begrenzt (LottieLimits),
/// Verweise im Kreis werden gekappt, und was iOS nicht zeichnen kann oder nicht versteht, fällt einzeln weg statt alles scheitern
/// zu lassen.
struct LottieParser {
    private let assets: [String: LottieJSON]
    private let frameRate: Double
    private var compositions: [String: LottieComposition] = [:]
    /// Kompositionen, die gerade gelesen werden (Kreis).
    private var open: Set<String> = []
    private var images: [String: CGImage] = [:]
    private var imageCount = 0
    private var layerCount = 0
    private var shapeCount = 0
    private var incomplete = false

    /// Grobe Prüfung wie StickerPacks.looksLikeLottie, ohne zu lesen: ein JSON-Objekt mit „v“ und „layers“.
    static func looksLikeLottie(_ data: Data) -> Bool {
        guard data.count > 2, data.count <= LottieLimits.maxBytes else { return false }
        let head = String(decoding: data.prefix(4096), as: UTF8.self)
        guard head.drop(while: { $0.isWhitespace || $0 == "\u{FEFF}" }).first == "{" else { return false }
        return head.contains("\"v\"") && (head.contains("\"layers\"") || data.count > 4096)
    }

    static func parse(_ json: Data) throws -> LottieAnimation {
        guard json.count <= LottieLimits.maxBytes else { throw LottieError.tooLarge }
        // JSONSerialization begrenzt die Tiefe selbst (512).
        guard let object = try? JSONSerialization.jsonObject(with: json) else { throw LottieError.notLottie }
        let root = LottieJSON(object)
        guard root.isObject, root["layers"].array != nil, let w = root["w"].number, let h = root["h"].number,
              w >= 1, h >= 1, w <= LottieLimits.maxSide, h <= LottieLimits.maxSide,
              let rate = root["fr"].number, rate > 0, let end = root["op"].number else { throw LottieError.notLottie }
        let start = root["ip"].number ?? 0
        let frameRate = min(LottieLimits.maxFrameRate, max(1, rate))
        guard end > start else { throw LottieError.notLottie }
        var reader = LottieParser(assets: root["assets"].items, frameRate: frameRate)
        let comp = reader.composition(root["layers"], level: 0)
        guard comp.layers.contains(where: { if case .none = $0.content { return false } else { return !$0.hidden && !$0.isMatte } }) else {
            throw LottieError.empty
        }
        return LottieAnimation(size: CGSize(width: w, height: h), frameRate: frameRate, start: start,
                               end: min(end, start + LottieLimits.maxSeconds * frameRate), root: comp, incomplete: reader.incomplete)
    }

    private init(assets items: [LottieJSON], frameRate: Double) {
        var assets = [String: LottieJSON]()
        for a in items {
            guard let id = Self.id(a["id"]), assets[id] == nil else { continue }
            assets[id] = a
        }
        self.assets = assets
        self.frameRate = frameRate
    }

    /// Kennungen sind Text, in manchen Dateien Zahlen.
    private static func id(_ json: LottieJSON) -> String? { json.string ?? json.int.map(String.init) }

    // ---------------------------------------------------------------- Ebenen

    private mutating func composition(_ json: LottieJSON, level: Int) -> LottieComposition {
        var layers = [LottieLayer]()
        var parents = [Int?]()
        var sources = [Int?]()
        var marked = [Bool]()
        for item in json.items where item.isObject {
            guard layerCount < LottieLimits.maxLayers else {
                incomplete = true
                break
            }
            layerCount += 1
            layers.append(layer(item, level: level))
            parents.append(item["parent"].int)
            sources.append(item["tp"].int)
            marked.append(item["td"].int == 1 || item["td"].flag)
        }
        var places = [Int: Int]()
        for (i, l) in layers.enumerated() {
            if let index = l.index, places[index] == nil { places[index] = i }
        }
        for i in layers.indices {
            if let p = parents[i], let at = places[p], at != i { layers[i].parent = at }
            if layers[i].matte != nil {
                // Quelle der Matte: ausdrücklich genannt, sonst die Ebene darüber.
                let at = sources[i].flatMap { places[$0] } ?? (i > 0 ? i - 1 : nil)
                if let at, at != i {
                    layers[i].matteSource = at
                    layers[at].isMatte = true
                } else {
                    layers[i].matte = nil
                }
            }
            if marked[i] { layers[i].isMatte = true }
        }
        // Eltern im Kreis oder zu tief: kappen.
        for i in layers.indices {
            var at = layers[i].parent, steps = 0
            while let p = at {
                steps += 1
                if p == i || steps > LottieLimits.maxParents {
                    layers[i].parent = nil
                    break
                }
                at = layers[p].parent
            }
        }
        // Geschachtelte Kompositionen vervielfachen sich: zusammen begrenzt.
        var expanded = layers.count
        var depth = 1
        for i in layers.indices {
            guard case .composition(let c, _, _) = layers[i].content else { continue }
            if expanded + c.expanded > LottieLimits.maxExpandedLayers || c.depth >= LottieLimits.maxDepth {
                layers[i].content = .none
                incomplete = true
            } else {
                expanded += c.expanded
                depth = max(depth, c.depth + 1)
            }
        }
        return LottieComposition(layers: layers, expanded: expanded, depth: depth)
    }

    private mutating func layer(_ json: LottieJSON, level: Int) -> LottieLayer {
        let stretch = json["sr"].number ?? 1
        var l = LottieLayer(index: json["ind"].int, content: .none, transform: transform(json["ks"]), from: json["ip"].number ?? 0,
                            to: json["op"].number ?? .greatestFiniteMagnitude, start: json["st"].number ?? 0,
                            stretch: abs(stretch) < 0.001 ? 1 : stretch)
        l.transform.autoOrient = json["ao"].int == 1
        l.hidden = json["hd"].flag
        l.matte = json["tt"].int.flatMap(LottieMatte.init)
        l.blend = Self.blend(json["bm"].int ?? 0)
        switch json["ty"].int {
        case 0: l.content = composition(of: json, level: level)
        case 1:
            let size = CGSize(width: Self.side(json["sw"]), height: Self.side(json["sh"]))
            if size.width > 0, size.height > 0, let color = json["sc"].string.flatMap(Self.hex) { l.content = .solid(size, color) }
        case 2: l.content = image(json["refId"])
        case 4:
            let g = group(json["shapes"].items, level: 0)
            if g.paints > 0 { l.content = .shapes(g) }
        case 3, 6, 13: break
        default: incomplete = true
        }
        for m in json["masksProperties"].items where m.isObject {
            guard l.masks.count < 32, let mask = mask(m) else { continue }
            l.masks.append(mask)
        }
        return l
    }

    private static func side(_ json: LottieJSON) -> Double { min(LottieLimits.maxSide, max(0, json.number ?? 0)) }

    private mutating func composition(of json: LottieJSON, level: Int) -> LottieContent {
        guard let id = Self.id(json["refId"]), let asset = assets[id], asset["layers"].array != nil else { return .none }
        let comp: LottieComposition
        if let known = compositions[id] {
            comp = known
        } else {
            guard level + 1 < LottieLimits.maxDepth, !open.contains(id) else {
                incomplete = true
                return .none
            }
            open.insert(id)
            comp = composition(asset["layers"], level: level + 1)
            open.remove(id)
            compositions[id] = comp
        }
        guard !comp.layers.isEmpty else { return .none }
        let w = Self.side(json["w"]), h = Self.side(json["h"])
        // Zeit in Bildern der Datei (Zahlen darin sind Sekunden).
        let remap = json["tm"].exists ? scalar(json["tm"], 0) : nil
        return .composition(comp, CGSize(width: w > 0 ? w : LottieLimits.maxSide, height: h > 0 ? h : LottieLimits.maxSide), remap: remap)
    }

    /// Eingebettetes Bild (data:-URI); Verweise nach draußen werden nie geladen.
    private mutating func image(_ ref: LottieJSON) -> LottieContent {
        guard let id = Self.id(ref), let asset = assets[id] else { return .none }
        let size = CGSize(width: Self.side(asset["w"]), height: Self.side(asset["h"]))
        guard size.width > 0, size.height > 0 else { return .none }
        if let known = images[id] { return .image(size, known) }
        guard imageCount < LottieLimits.maxImages, let uri = asset["p"].string, uri.hasPrefix("data:image/"), let comma = uri.firstIndex(of: ","),
              uri[..<comma].hasSuffix(";base64"), let data = Data(base64Encoded: String(uri[uri.index(after: comma)...]), options: .ignoreUnknownCharacters),
              let image = StillImage.decode(data, maxPixel: LottieLimits.maxImageSide) else {
            incomplete = true
            return .none
        }
        imageCount += 1
        images[id] = image
        return .image(size, image)
    }

    private func mask(_ json: LottieJSON) -> LottieMask? {
        let mode: LottieMask.Mode
        switch json["mode"].string ?? "a" {
        case "a", "l": mode = .add
        case "s": mode = .subtract
        case "i", "d": mode = .intersect
        case "f": mode = .difference
        default: return nil
        }
        guard let path = path(json["pt"]) else { return nil }
        return LottieMask(mode: mode, inverted: json["inv"].flag, path: path, opacity: scalar(json["o"], 100))
    }

    private static func blend(_ n: Int) -> CGBlendMode {
        let modes: [CGBlendMode] = [.normal, .multiply, .screen, .overlay, .darken, .lighten, .colorDodge, .colorBurn, .hardLight, .softLight,
                                    .difference, .exclusion, .hue, .saturation, .color, .luminosity, .plusLighter]
        return modes.indices.contains(n) ? modes[n] : .normal
    }

    // ---------------------------------------------------------------- Formen

    private mutating func group(_ items: [LottieJSON], level: Int) -> LottieGroup {
        var shapes = [LottieShape]()
        var own = LottieTransform()
        for item in items where item.isObject {
            guard shapeCount < LottieLimits.maxShapes else {
                incomplete = true
                break
            }
            shapeCount += 1
            guard !item["hd"].flag else { continue }
            switch item["ty"].string {
            case "gr":
                guard level < LottieLimits.maxGroupDepth else {
                    incomplete = true
                    continue
                }
                shapes.append(.group(group(item["it"].items, level: level + 1)))
            case "tr": own = transform(item)
            case "sh":
                guard let p = path(item["ks"]) else { continue }
                shapes.append(.path(p, fixed: p.isStatic ? p.initial.cgPath() : nil))
            case "rc":
                shapes.append(.rect(position: point(item["p"], .zero), size: point(item["s"], .zero), radius: scalar(item["r"], 0),
                                    reversed: item["d"].int == 3))
            case "el": shapes.append(.ellipse(position: point(item["p"], .zero), size: point(item["s"], .zero), reversed: item["d"].int == 3))
            case "sr":
                let polygon = item["sy"].int == 2
                shapes.append(.star(LottieStar(position: point(item["p"], .zero), points: scalar(item["pt"], 5), rotation: scalar(item["r"], 0),
                                               outer: scalar(item["or"], 0), outerRound: scalar(item["os"], 0),
                                               inner: polygon ? nil : scalar(item["ir"], 0), innerRound: polygon ? nil : scalar(item["is"], 0),
                                               reversed: item["d"].int == 3)))
            case "fl": shapes.append(.fill(.color(color(item["c"])), opacity: scalar(item["o"], 100), evenOdd: item["r"].int == 2))
            case "gf":
                guard let g = gradient(item) else { continue }
                shapes.append(.fill(.gradient(g), opacity: scalar(item["o"], 100), evenOdd: item["r"].int == 2))
            case "st": shapes.append(.stroke(.color(color(item["c"])), opacity: scalar(item["o"], 100), stroke(item)))
            case "gs":
                guard let g = gradient(item) else { continue }
                shapes.append(.stroke(.gradient(g), opacity: scalar(item["o"], 100), stroke(item)))
            case "tm":
                shapes.append(.trim(start: scalar(item["s"], 0), end: scalar(item["e"], 100), offset: scalar(item["o"], 0), together: item["m"].int == 2))
            case "rd": shapes.append(.round(scalar(item["r"], 0)))
            case "rp": shapes.append(.repeater(copies: scalar(item["c"], 1), offset: scalar(item["o"], 0), transform(item["tr"])))
            case "mm": shapes.append(.merge(item["mm"].int ?? 1))
            default: incomplete = true
            }
        }
        return LottieGroup(items: shapes, transform: own)
    }

    private func stroke(_ json: LottieJSON) -> LottieStroke {
        var s = LottieStroke(width: scalar(json["w"], 1), cap: .round, join: .round, miter: 4, dashes: [], dashOffset: nil)
        switch json["lc"].int {
        case 1: s.cap = .butt
        case 3: s.cap = .square
        default: break
        }
        switch json["lj"].int {
        case 1: s.join = .miter
        case 3: s.join = .bevel
        default: break
        }
        s.miter = min(1000, max(1, json["ml"].number ?? 4))
        for d in json["d"].items.prefix(16) {
            if d["n"].string == "o" { s.dashOffset = scalar(d["v"], 0) } else { s.dashes.append(scalar(d["v"], 0)) }
        }
        return s
    }

    private func gradient(_ json: LottieJSON) -> LottieGradient? {
        let values = property(json["g"]["k"], LottieNumbers(values: [])) { v in v.numbers.map { LottieNumbers(values: Array($0.prefix(6 * LottieLimits.maxGradientStops))) } }
        let first = values.initial.values.count
        guard first >= 4 else { return nil }
        let stops = min(LottieLimits.maxGradientStops, max(1, min(first / 4, json["g"]["p"].int ?? first / 4)))
        var g = LottieGradient(radial: json["t"].int == 2, stops: stops, values: values, start: point(json["s"], .zero), end: point(json["e"], .zero),
                               highlight: scalar(json["h"], 0), highlightAngle: scalar(json["a"], 0))
        if values.isStatic { g.fixed = LottieGradient.build(values.initial.values, stops: stops) }
        return g
    }

    // ---------------------------------------------------------------- Eigenschaften

    private func transform(_ json: LottieJSON) -> LottieTransform {
        var t = LottieTransform()
        t.anchor = point(json["a"], .zero)
        let p = json["p"]
        if p["s"].flag {
            t.splitX = scalar(p["x"], 0)
            t.splitY = scalar(p["y"], 0)
        } else {
            t.position = point(p, .zero)
        }
        t.scale = point(json["s"], LottiePoint(100, 100))
        t.rotation = scalar(json["r"].exists ? json["r"] : json["rz"], 0)
        t.skew = scalar(json["sk"], 0)
        t.skewAxis = scalar(json["sa"], 0)
        t.opacity = scalar(json["o"], 100)
        t.startOpacity = scalar(json["so"], 100)
        t.endOpacity = scalar(json["eo"], 100)
        return t
    }

    private func scalar(_ json: LottieJSON, _ fallback: Double) -> LottieProperty<Double> { property(json, fallback) { $0.number } }
    private func point(_ json: LottieJSON, _ fallback: LottiePoint) -> LottieProperty<LottiePoint> { property(json, fallback) { $0.point } }

    private func color(_ json: LottieJSON) -> LottieProperty<LottieColor> {
        property(json, LottieColor(0, 0, 0, 1)) { v in
            guard let n = v.numbers, n.count >= 3 else { return nil }
            // Alte Dateien haben 0…255.
            let scale = max(n[0], n[1], n[2]) > 1 ? 1.0 / 255 : 1
            func part(_ v: Double) -> Double { min(1, max(0, v * scale)) }
            return LottieColor(part(n[0]), part(n[1]), part(n[2]), 1)
        }
    }

    static func channel(_ v: Double) -> Double { min(1, max(0, v > 1 ? v / 255 : v)) }

    private static func hex(_ text: String) -> CGColor? {
        let s = text.hasPrefix("#") ? text.dropFirst() : text[...]
        guard s.count == 6, let v = UInt32(s, radix: 16) else { return nil }
        return CGColor(srgbRed: Double(v >> 16 & 0xff) / 255, green: Double(v >> 8 & 0xff) / 255, blue: Double(v & 0xff) / 255, alpha: 1)
    }

    private func path(_ json: LottieJSON) -> LottieProperty<LottiePath>? {
        let p = property(json, LottiePath()) { v -> LottiePath? in
            // In Keyframes steckt die Form in einer Liste.
            let o = v.isObject ? v : v.items.first ?? v
            guard let points = o["v"].array, points.count > 0 else { return nil }
            let ins = o["i"].array, outs = o["o"].array
            func at(_ list: NSArray?, _ i: Int) -> LottiePoint { list.flatMap { i < $0.count ? LottieJSON($0[i]).point : nil } ?? .zero }
            var c = LottiePath.Contour()
            c.closed = o["c"].flag
            for i in 0..<points.count {
                let q = at(points, i)
                c.add(q, before: q + at(ins, i), after: q + at(outs, i))
            }
            var path = LottiePath()
            path.contours = [c]
            return path
        }
        return p.isStatic && p.initial.contours.isEmpty ? nil : p
    }

    private struct Key<V> {
        var time: Double
        var start: V?
        var end: V?
        var json: LottieJSON
    }

    /// Fester Wert oder Keyframes (Schlüssel „k“). Zwei Schreibweisen: neu mit „s“ je Keyframe, alt mit „s“ und „e“ (der letzte nur
    /// Zeit). Ausdrücke („x“) werden nicht ausgewertet – es gelten die Keyframes darunter.
    private func property<V: LottieValue>(_ json: LottieJSON, _ fallback: V, read: (LottieJSON) -> V?) -> LottieProperty<V> {
        let k = json.isObject && json["k"].exists ? json["k"] : json
        guard let list = k.array, list.count > 0, LottieJSON(list[0])["t"].exists else { return LottieProperty(read(k) ?? fallback) }
        var keys = [Key<V>]()
        for item in list {
            let j = LottieJSON(item)
            // Zeiten laufen vorwärts; was dagegen verstößt, fällt weg.
            guard let t = j["t"].number, t >= (keys.last?.time ?? -.infinity) else { continue }
            keys.append(Key(time: t, start: j["s"].exists ? read(j["s"]) : nil, end: j["e"].exists ? read(j["e"]) : nil, json: j))
        }
        guard let first = keys.first else { return LottieProperty(fallback) }
        var segments = [LottieSegment<V>]()
        segments.reserveCapacity(keys.count)
        var last = first.start ?? fallback
        for i in keys.indices.dropLast() {
            let key = keys[i], next = keys[i + 1]
            let start = key.start ?? last
            let end = key.end ?? next.start ?? start
            last = end
            guard next.time > key.time else { continue }
            var s = LottieSegment(from: key.time, to: next.time, start: start, end: end)
            s.hold = key.json["h"].int == 1 || key.json["h"].flag
            if s.hold { last = next.start ?? start }
            let o = key.json["o"], i = key.json["i"]
            if let ox = o["x"].numbers, let oy = o["y"].numbers, let ix = i["x"].numbers, let iy = i["y"].numbers,
               let x1 = ox.first, let y1 = oy.first, let x2 = ix.first, let y2 = iy.first {
                s.curve = LottieCurve(x1, y1, x2, y2)
                if ox.count > 1 || oy.count > 1 || ix.count > 1 || iy.count > 1 {
                    let other = LottieCurve(ox.count > 1 ? ox[1] : x1, oy.count > 1 ? oy[1] : y1, ix.count > 1 ? ix[1] : x2, iy.count > 1 ? iy[1] : y2)
                    if other != s.curve { s.second = other }
                }
            }
            if V.self == LottiePoint.self, let to = key.json["to"].point, let ti = key.json["ti"].point, to != .zero || ti != .zero {
                s.tangents = (to, ti)
            }
            segments.append(s)
        }
        let final = keys[keys.count - 1].start ?? last
        guard !segments.isEmpty else { return LottieProperty(final) }
        return LottieProperty(initial: segments[0].start, segments: segments, final: final)
    }
}
