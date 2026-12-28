'use strict';

/**
 * Dateien von der Platte in die Oberfläche geben wie beim Ablegen – für die Oberflächentests. api.registerPaths nimmt nur Pfade
 * von Dateien, die der Nutzer wirklich hereingegeben hat (preload.js, pathOf); hier steckt sie ein Dateifeld über das
 * DevTools-Protokoll hinein. Danach stehen die Einträge (wie von fromFileList) in window.TEST_FILES.
 * page: Seite des Tests mit send(Methode, Parameter) und eval(Ausdruck).
 */
async function giveFiles(page, paths) {
  await page.eval("(() => { const i = document.createElement('input'); i.type = 'file'; i.multiple = true; i.hidden = true; i.id = 'test-files'; document.body.append(i); return true; })()");
  const { root } = await page.send('DOM.getDocument');
  const { nodeId } = await page.send('DOM.querySelector', { nodeId: root.nodeId, selector: '#test-files' });
  await page.send('DOM.setFileInputFiles', { nodeId, files: paths });
  const n = await page.eval("(async () => { const i = document.getElementById('test-files'); window.TEST_FILES = await fromFileList(i.files); i.remove(); return window.TEST_FILES.length; })()");
  if (n !== paths.length) throw new Error(`Nur ${n} von ${paths.length} Dateien angenommen`);
}

/** Ab jetzt mitzählen, welche Dateien die Seite über blob:-Adressen festhält (abgelegte, eingefügte, ausgewählte). */
function watchFiles(page) {
  return page.eval(`(() => {
    const open = (window.__openFiles = new Map());
    const make = URL.createObjectURL.bind(URL);
    const revoke = URL.revokeObjectURL.bind(URL);
    URL.createObjectURL = (o) => { const url = make(o); if (o instanceof File) open.set(url, o.name); return url; };
    URL.revokeObjectURL = (url) => { open.delete(url); revoke(url); };
    return true;
  })()`);
}

/** Namen der Dateien, die seit watchFiles dazukamen und noch festgehalten werden. */
function openFiles(page) {
  return page.eval('[...window.__openFiles.values()]');
}

module.exports = { giveFiles, watchFiles, openFiles };
