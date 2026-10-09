'use strict';

/**
 * electron-builder für macOS (Workflow .gitea/workflows/desktop-mac.yml): package.json → build, dazu was vom Zertifikat
 * abhängt.
 *
 *   MESHUP_MAC_SIGN=1   ein „Developer ID Application“-Zertifikat liegt im Schlüsselbund (CSC_KEYCHAIN) – signiert mit
 *                       Hardened Runtime (mac/entitlements.plist), Updates über Squirrel.Mac. Sonst ad hoc signiert
 *                       („-“): Apple Silicon startet gar nicht signierten Code nicht, und ohne Team-ID verweigerte die
 *                       Hardened Runtime das Electron Framework. Updates dann über main/macupdate.js.
 *   MAC_NOTARIZE=true   den signierten Build notarisieren (APPLE_ID, APPLE_APP_SPECIFIC_PASSWORD, APPLE_TEAM_ID).
 *
 *   npx electron-builder --mac --config electron-builder.mac.cjs --publish never
 */
const { build } = require('./package.json');

const signed = process.env.MESHUP_MAC_SIGN === '1';

module.exports = {
  ...build,
  mac: {
    ...build.mac,
    identity: signed ? undefined : '-',
    hardenedRuntime: signed,
    notarize: signed && !!process.env.APPLE_TEAM_ID && process.env.MAC_NOTARIZE === 'true',
  },
};
