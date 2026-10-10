'use strict';

/**
 * Nachgeladener Teil von MeshUp im Browser (tools/build-web.js → qrcode.js): die QR-Code-Bibliothek, gebraucht nur zum
 * Koppeln. api.js holt sie beim ersten QR-Code (qrLibrary).
 */
globalThis.MeshQrCode = require('qrcode');
