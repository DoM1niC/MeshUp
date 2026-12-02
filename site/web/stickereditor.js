/*! MeshUp im Browser 0.1.0+3dc83e35 – nachgeladen */

// ---- src/renderer/stickereditor.js ----
"use strict";
const MeshStickerEditor = (() => {
  const M = MeshStickerMask;
  Object.assign(ICONS, {
    wand: "M7.5 5.6 10 7 8.6 4.5 10 2 7.5 3.4 5 2l1.4 2.5L5 7zm12 9.8L17 14l1.4 2.5L17 19l2.5-1.4L22 19l-1.4-2.5L22 14zM22 2l-2.5 1.4L17 2l1.4 2.5L17 7l2.5-1.4L22 7l-1.4-2.5zm-7.63 5.29a.996.996 0 0 0-1.41 0L1.29 18.96a.996.996 0 0 0 0 1.41l2.34 2.34c.39.39 1.02.39 1.41 0L16.7 11.05a.996.996 0 0 0 0-1.41l-2.33-2.35zm-1.03 5.49-2.12-2.12 2.44-2.44 2.12 2.12-2.44 2.44z",
    eraser: "M16.24 3.56l4.95 4.94c.78.79.78 2.05 0 2.84L12 20.53a4.008 4.008 0 0 1-5.66 0L2.81 17c-.78-.79-.78-2.05 0-2.84l10.6-10.6c.79-.78 2.05-.78 2.83 0zM4.22 15.58l3.54 3.53c.78.79 2.04.79 2.83 0l3.53-3.53-4.95-4.95-4.95 4.95z",
    brush: "M7 14c-1.66 0-3 1.34-3 3 0 1.31-1.16 2-2 2 .92 1.22 2.49 2 4 2 2.21 0 4-1.79 4-4 0-1.66-1.34-3-3-3zm13.71-9.37-1.34-1.34a.996.996 0 0 0-1.41 0L9 12.25 11.75 15l8.96-8.96a.996.996 0 0 0 0-1.41z",
    undo: "M12.5 8c-2.65 0-5.05.99-6.9 2.6L2 7v9h9l-3.62-3.62c1.39-1.16 3.16-1.88 5.12-1.88 3.54 0 6.55 2.31 7.6 5.5l2.37-.78C21.08 11.03 17.15 8 12.5 8z",
    outline: "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm0-14a6 6 0 1 0 0 12 6 6 0 0 0 0-12z"
  });
  const QUICK_EMOJIS = ["😀", "😂", "😍", "🥰", "😎", "😮", "😢", "😡", "👍", "👏", "🙏", "❤️", "🔥", "🎉", "💯", "😴"];
  const BRUSH_MIN = 6;
  const BRUSH_MAX = 90;
  const UNDO_MAX = 12;
  const UPLOAD_PART = 512 * 1024;
  const CUT = { runtime: null, sessions: /* @__PURE__ */ new Map() };
  async function assetBytes(name, onProgress) {
    if (api.assetBytes) return api.assetBytes(name);
    const r = await fetch(name);
    if (!r.ok) throw new Error(`${name}: ${r.status}`);
    if (!r.body) return new Uint8Array(await r.arrayBuffer());
    const reader = r.body.getReader();
    const parts = [];
    let n = 0;
    for (; ; ) {
      const { done, value } = await reader.read();
      if (done) break;
      parts.push(value);
      n += value.length;
      onProgress?.(n);
    }
    const out = new Uint8Array(n);
    let at = 0;
    for (const p of parts) {
      out.set(p, at);
      at += p.length;
    }
    return out;
  }
  const LOADED = /* @__PURE__ */ new Map();
  let onLoaded = null;
  const progress = (name) => (n) => {
    LOADED.set(name, n);
    onLoaded?.([...LOADED.values()].reduce((a, b) => a + b, 0));
  };
  function runtime() {
    CUT.runtime ??= (async () => {
      if (typeof ort === "undefined") await MeshLazy.file("vendor/ort/ort.wasm.min.js");
      ort.env.wasm.numThreads = 1;
      ort.env.wasm.proxy = false;
      ort.env.logLevel = "error";
      ort.env.wasm.wasmPaths = { mjs: new URL("vendor/ort/ort-wasm-simd-threaded.mjs", location.href).href };
      const wasm = "vendor/ort/ort-wasm-simd-threaded.wasm";
      ort.env.wasm.wasmBinary = await assetBytes(wasm, progress(wasm));
    })();
    CUT.runtime.catch(() => {
      CUT.runtime = null;
    });
    return CUT.runtime;
  }
  function session(name) {
    if (!CUT.sessions.has(name)) {
      const file = M.MODELS[name].file;
      const p = Promise.all([runtime(), assetBytes(file, progress(file))]).then(
        ([, model]) => ort.InferenceSession.create(model, { executionProviders: ["wasm"], graphOptimizationLevel: "all", logSeverityLevel: 3 })
      );
      p.catch(() => CUT.sessions.delete(name));
      CUT.sessions.set(name, p);
    }
    return CUT.sessions.get(name);
  }
  async function runModel(name, rgba, tap = null) {
    const model = M.MODELS[name];
    const s = await session(name);
    const out = await s.run({ [s.inputNames[0]]: new ort.Tensor("float32", M.inputTensor(rgba, model, tap), [1, model.prior ? 4 : 3, model.size, model.size]) });
    const tensor = out[s.outputNames[model.output]];
    return M.maskOf(tensor.data);
  }
  const canvasOf = (w, hgt) => Object.assign(document.createElement("canvas"), { width: w, height: hgt });
  const nextFrame = () => new Promise((resolve) => {
    let done = false;
    const go = () => {
      if (done) return;
      done = true;
      setTimeout(resolve, 0);
    };
    requestAnimationFrame(go);
    setTimeout(go, 100);
  });
  const toBlob = (c, type, q) => new Promise((resolve) => c.toBlob(resolve, type, q));
  const ctrlKey = () => /Mac/.test(navigator.platform) ? "⌘" : t("key_ctrl");
  const megabytes = (n) => `${(n / 1048576).toLocaleString(void 0, { minimumFractionDigits: 1, maximumFractionDigits: 1 })} MB`;
  function scaleDown(source, sx, sy, sw, sh, dw, dh, background = null) {
    let from = { img: source, x: sx, y: sy, w: sw, h: sh };
    let out = null;
    const draw = (w, hgt) => {
      out = canvasOf(w, hgt);
      const g = out.getContext("2d", { willReadFrequently: true });
      if (background && from.img === source) {
        g.fillStyle = background;
        g.fillRect(0, 0, w, hgt);
      }
      g.imageSmoothingQuality = "high";
      g.drawImage(from.img, from.x, from.y, from.w, from.h, 0, 0, w, hgt);
      from = { img: out, x: 0, y: 0, w, h: hgt };
    };
    while (from.w >= 2 * dw && from.h >= 2 * dh) draw(Math.floor(from.w / 2), Math.floor(from.h / 2));
    draw(dw, dh);
    return out;
  }
  async function decode(bytes, mime) {
    const bitmap = await createImageBitmap(new Blob([bytes], mime ? { type: mime } : {}), { imageOrientation: "from-image" });
    try {
      const scale = Math.min(1, M.WORK_SIDE / Math.max(bitmap.width, bitmap.height));
      const w = Math.max(1, Math.round(bitmap.width * scale));
      const hgt = Math.max(1, Math.round(bitmap.height * scale));
      const src = scaleDown(bitmap, 0, 0, bitmap.width, bitmap.height, w, hgt);
      return { w, h: hgt, src, data: src.getContext("2d", { willReadFrequently: true }).getImageData(0, 0, w, hgt) };
    } finally {
      bitmap.close();
    }
  }
  async function createSticker(blob, name, args) {
    const bytes = new Uint8Array(await blob.arrayBuffer());
    const upload = [...crypto.getRandomValues(new Uint8Array(16))].map((b) => b.toString(16).padStart(2, "0")).join("");
    let offset = 0;
    do {
      const part = bytes.subarray(offset, offset + UPLOAD_PART);
      let bin = "";
      for (let i = 0; i < part.length; i += 32768) bin += String.fromCharCode(...part.subarray(i, i + 32768));
      await api.rpc("upload", { upload, name, offset, data: btoa(bin) });
      offset += part.length;
    } while (offset < bytes.length);
    return api.rpc("stickerCreate", M.createParams({ ...args, upload, size: bytes.length, name }));
  }
  async function encode(c) {
    let last = null;
    for (const q of M.WEBP_QUALITIES) {
      const blob = await toBlob(c, "image/webp", q);
      if (!blob || blob.type !== "image/webp") break;
      last = blob;
      if (blob.size <= M.MAX_BYTES) break;
    }
    if (last) return { blob: last, mime: "image/webp", name: "sticker.webp" };
    const png = await toBlob(c, "image/png");
    if (!png) throw new Error(t("sticker_image_failed"));
    return { blob: png, mime: "image/png", name: "sticker.png" };
  }
  let current = null;
  function photoBytes(m) {
    if (m.kind === KIND.IMAGE) return mediaBytesOf(m.id, { message: m.id });
    return api.mediaBytes({ message: m.id }, m.file?.name || "image").catch(() => mediaBytesOf(`${m.id}#thumb`, { message: m.id, thumb: true }));
  }
  function open(source = {}) {
    current?.close();
    closeFloating();
    current = editor();
    const bytes = source.photo ? () => photoBytes(source.photo) : source.bytes;
    if (bytes) current.loadFrom(bytes, { cutout: !!source.cutout });
    return current;
  }
  function editor() {
    let W = null;
    let version = 0;
    let step = "edit";
    let tool = null;
    let brushSize = 28;
    let busy = false;
    let crop = null;
    let result = null;
    let resultUrl = null;
    let emoji = null;
    let outlineCache = null;
    let stroking = null;
    let frame = 0;
    let status = null;
    const inputs = /* @__PURE__ */ new Map();
    const title = h("h3", {}, t("sticker_create_title"));
    const closeBtn = h("button", { class: "icon-btn", title: t("close"), "aria-label": t("close"), onclick: () => close() }, icon("close"));
    const stage = h("div", { class: "se-stage se-checker" });
    const tools = h("div", { class: "se-tools" });
    const foot = h("div", { class: "se-foot" });
    const dialogEl = h("div", { class: "dialog se-dialog", role: "dialog", "aria-label": t("sticker_create_title") }, h("div", { class: "pick-head" }, title, closeBtn), stage, tools, foot);
    const overlay = h("div", { class: "overlay se-overlay" }, dialogEl);
    const fileInput = h("input", { type: "file", accept: "image/*", hidden: true });
    fileInput.addEventListener("change", () => {
      const file = fileInput.files?.[0];
      fileInput.value = "";
      if (file) loadFile(file);
    });
    dialogEl.append(fileInput);
    async function loadFrom(bytes, { cutout = false } = {}) {
      setStatus(t("loading"));
      try {
        const data = await bytes();
        if (!await load(data)) return;
        if (cutout) await doCutout();
      } catch (e) {
        setStatus(null);
        toast(errorText(e));
      }
    }
    function loadFile(file) {
      if (file.type && !/^image\//.test(file.type)) {
        toast(t("sticker_image_failed"));
        return;
      }
      file.arrayBuffer().then((buf) => load(new Uint8Array(buf), file.type), () => toast(t("sticker_image_failed")));
    }
    async function load(bytes, mime) {
      let img;
      try {
        img = await decode(bytes, mime);
      } catch {
        setStatus(null);
        toast(t("sticker_image_failed"));
        return false;
      }
      if (!overlay.isConnected) return false;
      const base = new Uint8ClampedArray(img.w * img.h);
      for (let i = 0; i < base.length; i++) base[i] = img.data.data[i * 4 + 3];
      const work = canvasOf(img.w, img.h);
      W = { ...img, base, alpha: base.slice(), work, crop: { x: 0, y: 0, w: 1, h: 1 }, ratioKey: "free", outline: false, fresh: true, undo: [] };
      work.getContext("2d").putImageData(W.data, 0, 0);
      version++;
      inputs.clear();
      outlineCache = null;
      result = null;
      tool = null;
      setStatus(null);
      showEdit();
      return true;
    }
    function cropPx() {
      const x = Math.round(W.crop.x * W.w);
      const y = Math.round(W.crop.y * W.h);
      return { x, y, w: Math.max(1, Math.min(W.w - x, Math.round(W.crop.w * W.w))), h: Math.max(1, Math.min(W.h - y, Math.round(W.crop.h * W.h))) };
    }
    function squareInput(r, size) {
      const key = `${version}|${r.x},${r.y},${r.w},${r.h}|${size}`;
      if (!inputs.has(key)) inputs.set(key, scaleDown(W.src, r.x, r.y, r.w, r.h, size, size, "#fff").getContext("2d", { willReadFrequently: true }).getImageData(0, 0, size, size).data);
      return inputs.get(key);
    }
    function syncAlpha(r = { x: 0, y: 0, w: W.w, h: W.h }) {
      const d = W.data.data;
      for (let y = r.y; y < r.y + r.h; y++) for (let x = r.x; x < r.x + r.w; x++) d[(y * W.w + x) * 4 + 3] = W.alpha[y * W.w + x];
      W.work.getContext("2d").putImageData(W.data, 0, 0, r.x, r.y, r.w, r.h);
      outlineCache = null;
    }
    function pushUndo() {
      W.undo.push({ alpha: W.alpha.slice(), fresh: W.fresh });
      if (W.undo.length > UNDO_MAX) W.undo.shift();
    }
    function setAlpha(next2) {
      pushUndo();
      W.alpha = next2;
      syncAlpha();
      paint();
      renderTools();
    }
    function undo() {
      if (!W?.undo.length || busy) return;
      const prev = W.undo.pop();
      W.alpha = prev.alpha;
      W.fresh = prev.fresh;
      syncAlpha();
      paint();
      renderTools();
    }
    function applyMask(mask, size, r, replace) {
      const alpha = M.alphaOf(M.resizeMask(mask, size, size, r.w, r.h));
      const next2 = replace ? new Uint8ClampedArray(W.w * W.h) : W.alpha.slice();
      for (let y = 0; y < r.h; y++) {
        for (let x = 0; x < r.w; x++) {
          const i = (r.y + y) * W.w + r.x + x;
          const v = Math.min(alpha[y * r.w + x], W.base[i]);
          next2[i] = replace ? v : Math.max(next2[i], v);
        }
      }
      return next2;
    }
    function outlineLayer(r) {
      const sig = `${r.x},${r.y},${r.w},${r.h}`;
      if (outlineCache?.sig === sig) return outlineCache.layer;
      const sub = new Uint8ClampedArray(r.w * r.h);
      for (let y = 0; y < r.h; y++) sub.set(W.alpha.subarray((r.y + y) * W.w + r.x, (r.y + y) * W.w + r.x + r.w), y * r.w);
      const b = M.bounds(sub, r.w, r.h);
      let layer = null;
      if (b) {
        const p = M.place(b, M.SIDE, M.MARGIN + M.OUTLINE);
        const ring = M.outline(sub, r.w, r.h, M.OUTLINE / p.scale);
        const img = new ImageData(r.w, r.h);
        for (let i = 0; i < ring.length; i++) img.data.set([255, 255, 255, ring[i]], i * 4);
        layer = canvasOf(r.w, r.h);
        layer.getContext("2d").putImageData(img, 0, 0);
      }
      outlineCache = { sig, layer };
      return layer;
    }
    const view = { canvas: null, cursor: null, hint: null };
    function paint() {
      const c = view.canvas;
      if (!W || !c || step !== "edit") return;
      const r = cropPx();
      if (c.width !== r.w || c.height !== r.h) {
        c.width = r.w;
        c.height = r.h;
      }
      const g = c.getContext("2d");
      g.clearRect(0, 0, r.w, r.h);
      if (W.outline && !stroking) {
        const layer = outlineLayer(r);
        if (layer) g.drawImage(layer, 0, 0);
      }
      g.drawImage(W.work, r.x, r.y, r.w, r.h, 0, 0, r.w, r.h);
      fitCanvas();
      view.hint.textContent = W.fresh ? t("sticker_tap_hint") : t("sticker_tap_more");
      view.hint.hidden = !!tool || busy;
      c.classList.toggle("tap", !tool);
    }
    function fitCanvas() {
      const c = view.canvas;
      const maxW = Math.max(60, stage.clientWidth - 24);
      const maxH = Math.max(60, stage.clientHeight - 24);
      const scale = Math.min(maxW / c.width, maxH / c.height, 4);
      c.style.width = `${Math.round(c.width * scale)}px`;
      c.style.height = `${Math.round(c.height * scale)}px`;
    }
    function setStatus(text) {
      status = text;
      const el = stage.querySelector(".se-status");
      if (el) {
        el.textContent = text || "";
        el.hidden = !text;
      }
    }
    function loadingStatus() {
      setStatus(t("sticker_cutout_loading", { size: "" }).trim());
      onLoaded = (n) => setStatus(t("sticker_cutout_loading", { size: megabytes(n) }));
    }
    function emptyStage() {
      const pick = h("button", { class: "se-pick", onclick: () => fileInput.click() }, icon("image"), h("span", {}, t("sticker_pick_image")));
      stage.replaceChildren(h("div", { class: "se-drop" }, h("div", { class: "se-drop-icon" }, icon("sticker")), h("p", {}, t("sticker_drop_hint", { key: ctrlKey() })), pick), h("div", { class: "se-status", hidden: !status }, status || ""));
    }
    function showEdit() {
      step = "edit";
      crop?.dispose();
      crop = null;
      stage.classList.remove("cropping", "finish");
      stage.classList.add("se-checker");
      if (!W) {
        emptyStage();
      } else {
        view.canvas = h("canvas", { class: "se-canvas" });
        view.cursor = h("div", { class: "se-cursor", hidden: true });
        view.hint = h("div", { class: "se-hint", hidden: true });
        const wrap = h("div", { class: "se-canvas-wrap" }, view.canvas, view.cursor);
        stage.replaceChildren(wrap, view.hint, h("div", { class: "se-status", hidden: !status }, status || ""));
        wireCanvas(wrap);
        paint();
      }
      renderTools();
      renderFoot();
    }
    function toolButton(name, label, iconName, onclick, { pressed = null, disabled = false, big = false } = {}) {
      return h(
        "button",
        { class: big ? "se-big" : "se-tool", title: label, "aria-label": label, "aria-pressed": pressed == null ? null : String(pressed), disabled: disabled || busy, "data-tool": name, onclick },
        icon(iconName),
        big ? h("span", {}, label) : null
      );
    }
    function renderTools() {
      if (step === "crop") {
        const ratio = (key, value, label) => h("button", { class: crop?.ratioKey === key ? "on" : "", role: "radio", "aria-checked": String(crop?.ratioKey === key), onclick: () => crop.setRatio(key, value) }, label);
        tools.replaceChildren(
          h("div", { class: "se-ratios", role: "radiogroup" }, ratio("free", null, t("crop_free")), ratio("1:1", 1, t("sticker_crop_square"))),
          h("button", { class: "se-tool", title: t("crop_reset"), "aria-label": t("crop_reset"), onclick: () => crop.reset() }, icon("replay"))
        );
        return;
      }
      if (step !== "edit") {
        tools.replaceChildren();
        return;
      }
      const none = !W;
      const main = h(
        "div",
        { class: "se-main-tools" },
        toolButton("cutout", t("sticker_cutout"), "wand", () => doCutout(), { disabled: none, big: true }),
        toolButton("crop", t("sticker_crop"), "crop", () => startCrop(), { disabled: none, big: true })
      );
      const size = h("input", { class: "se-size", type: "range", min: String(BRUSH_MIN), max: String(BRUSH_MAX), value: String(brushSize), title: t("sticker_brush_size"), "aria-label": t("sticker_brush_size"), hidden: !tool });
      size.addEventListener("input", () => {
        brushSize = Number(size.value);
        if (view.cursor) {
          view.cursor.style.width = `${brushSize}px`;
          view.cursor.style.height = `${brushSize}px`;
        }
      });
      const pick = (name) => () => {
        tool = tool === name ? null : name;
        renderTools();
        paint();
      };
      const row = h(
        "div",
        { class: "se-row" },
        toolButton("erase", t("sticker_erase"), "eraser", pick("erase"), { pressed: tool === "erase", disabled: none }),
        toolButton("restore", t("sticker_restore"), "brush", pick("restore"), { pressed: tool === "restore", disabled: none }),
        size,
        h("span", { class: "se-gap" }),
        toolButton("outline", t("sticker_outline"), "outline", () => {
          W.outline = !W.outline;
          renderTools();
          paint();
        }, { pressed: !!W?.outline, disabled: none }),
        toolButton("undo", `${t("sticker_undo")} (${ctrlKey()}+Z)`, "undo", () => undo(), { disabled: !W?.undo.length }),
        toolButton("image", t("sticker_pick_image"), "image", () => fileInput.click())
      );
      tools.replaceChildren(main, row);
    }
    function renderFoot() {
      if (step === "crop") {
        foot.replaceChildren(h("div", { class: "buttons" }, h("button", { onclick: () => endCrop(false) }, t("cancel")), h("button", { class: "primary", onclick: () => endCrop(true) }, t("crop_apply"))));
        return;
      }
      if (step === "finish") return;
      foot.replaceChildren(h("button", { class: "se-next primary", disabled: !W || busy, onclick: () => next() }, t("next")));
    }
    function wireCanvas(wrap) {
      const c = view.canvas;
      const toWork = (e) => {
        const rect = c.getBoundingClientRect();
        const r = cropPx();
        return { x: r.x + (e.clientX - rect.left) * r.w / rect.width, y: r.y + (e.clientY - rect.top) * r.h / rect.height, k: r.w / rect.width };
      };
      const moveCursor = (e) => {
        if (!tool) {
          view.cursor.hidden = true;
          return;
        }
        const rect = wrap.getBoundingClientRect();
        Object.assign(view.cursor.style, { left: `${e.clientX - rect.left}px`, top: `${e.clientY - rect.top}px`, width: `${brushSize}px`, height: `${brushSize}px` });
        view.cursor.hidden = false;
      };
      let tap = null;
      c.addEventListener("pointerdown", (e) => {
        if (busy || e.button !== 0) return;
        e.preventDefault();
        c.setPointerCapture(e.pointerId);
        const p = toWork(e);
        if (!tool) {
          tap = { x: e.clientX, y: e.clientY, p };
          return;
        }
        pushUndo();
        stroking = { x: p.x, y: p.y };
        const radius = brushSize / 2 * p.k;
        M.brush(W.alpha, W.base, W.w, W.h, p.x, p.y, radius, tool === "erase");
        dirty(p.x, p.y, p.x, p.y, radius);
      });
      c.addEventListener("pointermove", (e) => {
        moveCursor(e);
        if (!stroking) return;
        const p = toWork(e);
        const radius = brushSize / 2 * p.k;
        M.stroke(W.alpha, W.base, W.w, W.h, stroking.x, stroking.y, p.x, p.y, radius, tool === "erase");
        dirty(stroking.x, stroking.y, p.x, p.y, radius);
        stroking = { x: p.x, y: p.y };
      });
      const end = (e) => {
        if (tap && e.type === "pointerup" && Math.hypot(e.clientX - tap.x, e.clientY - tap.y) < 6) tapMotif(tap.p);
        tap = null;
        if (!stroking) return;
        stroking = null;
        outlineCache = null;
        renderTools();
        paint();
      };
      c.addEventListener("pointerup", end);
      c.addEventListener("pointercancel", end);
      c.addEventListener("pointerleave", () => {
        view.cursor.hidden = true;
      });
    }
    let pending = null;
    function dirty(ax, ay, bx, by, r) {
      const x0 = Math.max(0, Math.floor(Math.min(ax, bx) - r - 2));
      const y0 = Math.max(0, Math.floor(Math.min(ay, by) - r - 2));
      const x1 = Math.min(W.w, Math.ceil(Math.max(ax, bx) + r + 2));
      const y1 = Math.min(W.h, Math.ceil(Math.max(ay, by) + r + 2));
      pending = pending ? { x0: Math.min(pending.x0, x0), y0: Math.min(pending.y0, y0), x1: Math.max(pending.x1, x1), y1: Math.max(pending.y1, y1) } : { x0, y0, x1, y1 };
      if (frame) return;
      frame = requestAnimationFrame(() => {
        frame = 0;
        const p = pending;
        pending = null;
        if (!p || !W) return;
        syncAlpha({ x: p.x0, y: p.y0, w: Math.max(1, p.x1 - p.x0), h: Math.max(1, p.y1 - p.y0) });
        paint();
      });
    }
    async function working(fn) {
      if (!W || busy) return;
      busy = true;
      renderTools();
      renderFoot();
      paint();
      try {
        await fn();
      } finally {
        busy = false;
        onLoaded = null;
        setStatus(null);
        if (overlay.isConnected) {
          renderTools();
          renderFoot();
          paint();
        }
      }
    }
    function tapMotif(p) {
      return working(async () => {
        try {
          if (!CUT.sessions.has("touch")) loadingStatus();
          await session("touch");
          setStatus(t("sticker_tap_running"));
          await nextFrame();
          const r = cropPx();
          const size = M.MODELS.touch.size;
          const mask = await runModel("touch", squareInput(r, size), { x: (p.x - r.x) / r.w, y: (p.y - r.y) / r.h });
          const next2 = applyMask(mask, size, r, W.fresh);
          if (!M.bounds(next2, W.w, W.h, M.SOLID)) {
            toast(t("sticker_cutout_none"));
            return;
          }
          setAlpha(next2);
          W.fresh = false;
          if (!W.outline) W.outline = true;
        } catch (e) {
          console.warn("Motiv antippen:", e);
          toast(t("sticker_cutout_failed", { error: errorText(e) }));
        }
      });
    }
    function doCutout() {
      return working(async () => {
        try {
          if (!CUT.sessions.has("saliency") || !CUT.sessions.has("touch")) loadingStatus();
          const [, touchReady] = await Promise.all([session("saliency"), session("touch").then(() => true, (e) => console.warn("MagicTouch nicht geladen:", e))]);
          onLoaded = null;
          setStatus(t("sticker_cutout_running"));
          await nextFrame();
          const r = cropPx();
          const p = await runModel("saliency", squareInput(r, M.MODELS.saliency.size));
          const touchInput = touchReady ? squareInput(r, M.MODELS.touch.size) : null;
          const auto = await M.autoMask(p, touchReady ? (seed) => runModel("touch", touchInput, seed) : null);
          const next2 = applyMask(auto.mask, auto.size, r, true);
          if (!M.bounds(next2, W.w, W.h, M.SOLID)) {
            toast(t("sticker_cutout_none"));
            return;
          }
          tool = null;
          setAlpha(next2);
          W.fresh = true;
          W.outline = true;
        } catch (e) {
          console.warn("Freistellen:", e);
          toast(t("sticker_cutout_failed", { error: errorText(e) }));
        }
      });
    }
    function startCrop() {
      if (!W || busy) return;
      step = "crop";
      tool = null;
      const host = h("div", { class: "se-crop-host" });
      stage.replaceChildren(host);
      stage.classList.add("cropping");
      crop = cropEditor(host, W.work, { rot: 0, crop: { ...W.crop }, ratioKey: W.ratioKey }, () => renderTools());
      renderTools();
      renderFoot();
    }
    function endCrop(apply) {
      if (!crop) return;
      if (apply) {
        const st = crop.state();
        W.crop = st.crop;
        W.ratioKey = st.ratioKey;
        outlineCache = null;
      }
      showEdit();
    }
    async function render512() {
      const r = cropPx();
      const b = M.bounds(W.alpha, W.w, W.h, 8, r);
      if (!b) throw new Error(t("sticker_empty"));
      const p = M.place(b, M.SIDE, W.outline ? M.MARGIN + M.OUTLINE : M.MARGIN);
      const subject = canvasOf(M.SIDE, M.SIDE);
      const g = subject.getContext("2d", { willReadFrequently: true });
      g.imageSmoothingQuality = "high";
      g.drawImage(W.work, b.x, b.y, b.w, b.h, p.x, p.y, p.w, p.h);
      if (!W.outline) return subject;
      const pixels = g.getImageData(0, 0, M.SIDE, M.SIDE).data;
      const alpha = new Uint8ClampedArray(M.SIDE * M.SIDE);
      for (let i = 0; i < alpha.length; i++) alpha[i] = pixels[i * 4 + 3];
      const ring = M.outline(alpha, M.SIDE, M.SIDE, M.OUTLINE);
      const white = new ImageData(M.SIDE, M.SIDE);
      for (let i = 0; i < ring.length; i++) white.data.set([255, 255, 255, ring[i]], i * 4);
      const out = canvasOf(M.SIDE, M.SIDE);
      const og = out.getContext("2d");
      og.putImageData(white, 0, 0);
      og.drawImage(subject, 0, 0);
      return out;
    }
    async function next() {
      if (!W || busy) return;
      busy = true;
      renderFoot();
      try {
        result = await encode(await render512());
        if (resultUrl) URL.revokeObjectURL(resultUrl);
        resultUrl = URL.createObjectURL(result.blob);
        showFinish();
      } catch (e) {
        toast(errorText(e));
      } finally {
        busy = false;
        if (step === "edit") renderFoot();
      }
    }
    function showFinish() {
      step = "finish";
      tool = null;
      stage.classList.remove("cropping", "se-checker");
      stage.classList.add("finish");
      const preview = h("div", { class: "se-preview se-checker" }, h("img", { src: resultUrl, alt: t("sticker"), draggable: "false" }));
      const emojiRow = h("div", { class: "se-emojis", role: "radiogroup", "aria-label": t("sticker_emoji") });
      const more = h("button", { class: "se-emoji more", title: t("sticker_emoji_more"), "aria-label": t("sticker_emoji_more") }, icon("add"));
      const paintEmojis = () => {
        const list = emoji && !QUICK_EMOJIS.includes(emoji) ? [emoji, ...QUICK_EMOJIS] : QUICK_EMOJIS;
        emojiRow.replaceChildren(
          ...list.map(
            (e) => h("button", { class: `se-emoji${e === emoji ? " on" : ""}`, role: "radio", "aria-checked": String(e === emoji), onclick: () => {
              emoji = emoji === e ? null : e;
              paintEmojis();
            } }, e)
          ),
          more
        );
      };
      more.onclick = (e) => {
        e.stopPropagation();
        MeshLazy.load("emoji").then(() => {
          const panel = openEmojiPanel({ anchor: more, onPick: (x) => {
            emoji = x;
            paintEmojis();
          } });
          panel?.classList.add("above-overlay");
        }).catch(() => {
        });
      };
      paintEmojis();
      const targetOptions = (packs = []) => [
        { value: "fav", label: t("sticker_favorites") },
        ...packs.map((p) => ({ value: `pack:${p.id}`, label: p.name || t("stickers") })),
        { value: "new", label: t("sticker_pack_new") }
      ];
      const target = meshSelect({ options: targetOptions(), value: "fav", ariaLabel: t("sticker_target"), className: "se-target", field: false });
      const packName = h("input", { class: "se-pack-name", type: "text", maxlength: "64", placeholder: t("sticker_pack_name"), "aria-label": t("sticker_pack_name"), hidden: true });
      target.onchange = () => {
        packName.hidden = target.value !== "new";
        if (!packName.hidden) packName.focus();
      };
      MeshLazy.load("stickers").then(() => MeshStickerPanel.sets()).then((sets) => {
        target.setOptions(targetOptions(sets.packs));
      }).catch(() => {
      });
      stage.replaceChildren(
        h(
          "div",
          { class: "se-finish" },
          preview,
          h("div", { class: "se-fields" }, h("div", { class: "se-label" }, t("sticker_emoji")), emojiRow, h("div", { class: "se-label" }, t("sticker_target")), target, packName)
        )
      );
      tools.replaceChildren();
      const chat = currentChat();
      const sendBtn = h("button", { class: "primary", disabled: !chat || !S.app?.connected, title: chat ? t("sticker_send_to", { chat: chat.title || "" }) : null }, t("send"));
      const saveBtn = h("button", {}, t("save"));
      const submit = async (send) => {
        let args;
        if (target.value === "new") {
          const name = packName.value.trim();
          if (!name) {
            toast(t("sticker_pack_name_missing"));
            packName.focus();
            return;
          }
          args = { newPack: name };
        } else if (target.value.startsWith("pack:")) {
          args = { pack: target.value.slice(5) };
        } else {
          args = { fav: true };
        }
        const chatId = send ? S.open : null;
        const replyTo = send ? S.replyTo?.id || null : null;
        const thread = send ? threadRootNow() : null;
        sendBtn.disabled = saveBtn.disabled = true;
        try {
          await createSticker(result.blob, result.name, { ...args, emoji, ...chatId ? { send: chatId, replyTo, thread } : {} });
          if (replyTo && S.replyTo?.id === replyTo) {
            S.replyTo = null;
            renderComposer();
          }
          toast(send ? t("sticker_sent") : t("sticker_saved"));
          close();
        } catch (e) {
          toast(t("sticker_create_failed", { error: errorText(e) }));
          sendBtn.disabled = !chat;
          saveBtn.disabled = false;
        }
      };
      sendBtn.onclick = () => submit(true);
      saveBtn.onclick = () => submit(false);
      foot.replaceChildren(h("div", { class: "buttons" }, h("button", { onclick: () => showEdit() }, t("back")), saveBtn, sendBtn));
      (chat ? sendBtn : saveBtn).focus();
    }
    async function onPaste(e) {
      if (step !== "edit" || busy || e.target?.closest?.("input, textarea")) return;
      const item = [...e.clipboardData?.items || []].find((x) => x.kind === "file" && /^image\//.test(x.type));
      const file = item?.getAsFile();
      e.preventDefault();
      if (file) {
        loadFile(file);
        return;
      }
      const r = await api.clipboardFiles?.().catch(() => null);
      if (r?.image) load(r.image);
      else if (r?.files?.[0]?.token && /^image\//.test(r.files[0].mime || "") && api.localBytes) load(await api.localBytes(r.files[0].token), r.files[0].mime);
    }
    function onKey(e) {
      if (e.target?.closest?.(".emoji-panel")) return;
      if (e.key === "Escape") {
        e.preventDefault();
        e.stopPropagation();
        if (step === "crop") endCrop(false);
        else close();
      } else if ((e.ctrlKey || e.metaKey) && !e.shiftKey && e.key?.toLowerCase() === "z" && step === "edit" && !e.target?.closest?.("input, textarea")) {
        e.preventDefault();
        undo();
      }
    }
    overlay.addEventListener("dragover", (e) => {
      if (step !== "edit") return;
      e.preventDefault();
      stage.classList.add("dragging");
    });
    overlay.addEventListener("dragleave", (e) => {
      if (!overlay.contains(e.relatedTarget)) stage.classList.remove("dragging");
    });
    overlay.addEventListener("drop", (e) => {
      e.preventDefault();
      stage.classList.remove("dragging");
      const file = [...e.dataTransfer?.files || []].find((f) => /^image\//.test(f.type));
      if (step === "edit" && file) loadFile(file);
    });
    overlay.addEventListener("pointerdown", (e) => {
      if (!e.target.closest?.(".emoji-panel")) document.querySelector(".emoji-panel.above-overlay")?.remove();
    });
    const onResize = () => {
      if (step === "edit" && W && view.canvas) fitCanvas();
    };
    function close() {
      overlay.remove();
      document.querySelector(".emoji-panel.above-overlay")?.remove();
      document.removeEventListener("paste", onPaste, true);
      document.removeEventListener("keydown", onKey, true);
      window.removeEventListener("resize", onResize);
      crop?.dispose();
      if (resultUrl) URL.revokeObjectURL(resultUrl);
      cancelAnimationFrame(frame);
      onLoaded = null;
      if (current === self) current = null;
    }
    document.addEventListener("paste", onPaste, true);
    document.addEventListener("keydown", onKey, true);
    window.addEventListener("resize", onResize);
    overlayRoot().append(overlay);
    showEdit();
    const self = {
      close,
      loadFrom,
      cutout: doCutout,
      tap: (x, y) => W && tapMotif({ x: x * W.w, y: y * W.h }),
      state: () => ({ step, busy, image: W ? { w: W.w, h: W.h } : null, fresh: !!W?.fresh, outline: !!W?.outline, crop: W ? { ...W.crop } : null, result: result ? { mime: result.mime, size: result.blob.size } : null })
    };
    return self;
  }
  return Object.freeze({ open, session, current: () => current });
})();

