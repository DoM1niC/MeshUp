'use strict';

/**
 * Links in Chattexten wie in der App (net/Links.kt): mit Schema, mit „www.“ oder als nackte
 * Domain mit bekannter Endung („3dns.eu“). Satzzeichen am Ende gehören nicht dazu.
 */
(() => {
  const SCHEME = /(?<![\p{L}\p{N}+.-])([a-z][a-z0-9+.-]*):\/\/[^\s\p{Z}\p{Cc}\p{Cf}\p{So}<>"]+/giu;
  const BARE = /(?<![\p{L}\p{N}@._/-])((?:[\p{L}\p{N}](?:[\p{L}\p{N}-]{0,61}[\p{L}\p{N}])?\.)+(\p{L}{2,24}))(?![\p{L}\p{N}@-])(?::\d{1,5})?(?:[/?#][^\s\p{Z}\p{Cc}\p{Cf}\p{So}<>"]*)?/gu;
  const CLICKABLE = new Set(['http', 'https']);
  const TRAILING = '.,!?:;\'"»«“”„‘’‚‹›…';
  const GENERIC = new Set(
    ('uk eu su com net org info biz edu gov int mil name pro mobi aero asia cat coop jobs museum travel app dev page xyz ' +
      'online site website web shop store tech cloud blog news wiki live digital email media social games design agency ' +
      'studio services solutions network systems software support center company group club today world life family art ' +
      'photo photography music video events academy school berlin hamburg koeln cologne bayern nrw ruhr saarland wien tirol ' +
      'swiss gmbh top vip one ltd inc llc eco bio green space zone link click chat love fun team work works run host hosting ' +
      'server domains codes computer technology consulting energy health care law legal bank finance money insurance immo ' +
      'haus auto car bike taxi hotel restaurant bar pizza cafe beer wine kitchen garden tours camp land city town earth ' +
      'global international foundation charity ngo church onion').split(' '),
  );
  const regions = new Intl.DisplayNames(['en'], { type: 'region', fallback: 'none' });

  function knownTld(tld) {
    const t = tld.toLowerCase();
    if (GENERIC.has(t)) return true;
    if (t.length !== 2 || !/^[a-z]{2}$/.test(t)) return false;
    try {
      return !!regions.of(t.toUpperCase());
    } catch {
      return false;
    }
  }

  function trimTrailing(candidate) {
    const count = (c) => [...candidate].filter((x) => x === c).length;
    let parens = count(')') - count('(');
    let brackets = count(']') - count('[');
    let end = candidate.length;
    while (end > 0) {
      const c = candidate[end - 1];
      if (TRAILING.includes(c)) {
        end -= 1;
      } else if (c === ')' && parens > 0) {
        parens -= 1;
        end -= 1;
      } else if (c === ']' && brackets > 0) {
        brackets -= 1;
        end -= 1;
      } else {
        break;
      }
    }
    return candidate.slice(0, end);
  }

  function findLinks(text) {
    const links = [];
    const schemeRanges = [];
    for (const m of text.matchAll(SCHEME)) {
      schemeRanges.push([m.index, m.index + m[0].length]);
      const scheme = m[1].toLowerCase();
      if (!CLICKABLE.has(scheme)) continue;
      const raw = trimTrailing(m[0]);
      try {
        const url = new URL(scheme + raw.slice(scheme.length));
        if (!/[\p{L}\p{N}]/u.test(url.hostname)) continue;
        links.push({ start: m.index, end: m.index + raw.length, url: url.toString() });
      } catch {
        // keine gültige Adresse
      }
    }
    for (const m of text.matchAll(BARE)) {
      if (schemeRanges.some(([a, b]) => m.index >= a && m.index < b)) continue;
      if (!knownTld(m[2])) continue;
      const raw = trimTrailing(m[0]);
      links.push({ start: m.index, end: m.index + raw.length, url: `https://${raw}` });
    }
    return links.sort((a, b) => a.start - b.start);
  }

  window.MeshLinks = { findLinks };
})();
