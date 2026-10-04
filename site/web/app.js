/*! MeshUp im Browser 0.1.0+2cbea26 – Quelltext: https://git.3dns.eu/dom1nic/meshup (desktop/src/web, desktop/src/shared, desktop/src/renderer) */
// ---- src/web (esbuild) ----
"use strict";
(() => {
  var __defProp = Object.defineProperty;
  var __getOwnPropDesc = Object.getOwnPropertyDescriptor;
  var __getOwnPropNames = Object.getOwnPropertyNames;
  var __hasOwnProp = Object.prototype.hasOwnProperty;
  var __esm = (fn, res, err) => function __init() {
    if (err) throw err[0];
    try {
      return fn && (res = (0, fn[__getOwnPropNames(fn)[0]])(fn = 0)), res;
    } catch (e) {
      throw err = [e], e;
    }
  };
  var __commonJS = (cb, mod2) => function __require() {
    try {
      return mod2 || (0, cb[__getOwnPropNames(cb)[0]])((mod2 = { exports: {} }).exports, mod2), mod2.exports;
    } catch (e) {
      throw mod2 = 0, e;
    }
  };
  var __export = (target, all) => {
    for (var name in all)
      __defProp(target, name, { get: all[name], enumerable: true });
  };
  var __copyProps = (to, from, except, desc) => {
    if (from && typeof from === "object" || typeof from === "function") {
      for (let key of __getOwnPropNames(from))
        if (!__hasOwnProp.call(to, key) && key !== except)
          __defProp(to, key, { get: () => from[key], enumerable: !(desc = __getOwnPropDesc(from, key)) || desc.enumerable });
    }
    return to;
  };
  var __toCommonJS = (mod2) => __copyProps(__defProp({}, "__esModule", { value: true }), mod2);

  // node_modules/qrcode/lib/can-promise.js
  var require_can_promise = __commonJS({
    "node_modules/qrcode/lib/can-promise.js"(exports, module) {
      module.exports = function() {
        return typeof Promise === "function" && Promise.prototype && Promise.prototype.then;
      };
    }
  });

  // node_modules/qrcode/lib/core/utils.js
  var require_utils = __commonJS({
    "node_modules/qrcode/lib/core/utils.js"(exports) {
      var toSJISFunction;
      var CODEWORDS_COUNT = [
        0,
        // Not used
        26,
        44,
        70,
        100,
        134,
        172,
        196,
        242,
        292,
        346,
        404,
        466,
        532,
        581,
        655,
        733,
        815,
        901,
        991,
        1085,
        1156,
        1258,
        1364,
        1474,
        1588,
        1706,
        1828,
        1921,
        2051,
        2185,
        2323,
        2465,
        2611,
        2761,
        2876,
        3034,
        3196,
        3362,
        3532,
        3706
      ];
      exports.getSymbolSize = function getSymbolSize(version) {
        if (!version) throw new Error('"version" cannot be null or undefined');
        if (version < 1 || version > 40) throw new Error('"version" should be in range from 1 to 40');
        return version * 4 + 17;
      };
      exports.getSymbolTotalCodewords = function getSymbolTotalCodewords(version) {
        return CODEWORDS_COUNT[version];
      };
      exports.getBCHDigit = function(data) {
        let digit = 0;
        while (data !== 0) {
          digit++;
          data >>>= 1;
        }
        return digit;
      };
      exports.setToSJISFunction = function setToSJISFunction(f) {
        if (typeof f !== "function") {
          throw new Error('"toSJISFunc" is not a valid function.');
        }
        toSJISFunction = f;
      };
      exports.isKanjiModeEnabled = function() {
        return typeof toSJISFunction !== "undefined";
      };
      exports.toSJIS = function toSJIS(kanji) {
        return toSJISFunction(kanji);
      };
    }
  });

  // node_modules/qrcode/lib/core/error-correction-level.js
  var require_error_correction_level = __commonJS({
    "node_modules/qrcode/lib/core/error-correction-level.js"(exports) {
      exports.L = { bit: 1 };
      exports.M = { bit: 0 };
      exports.Q = { bit: 3 };
      exports.H = { bit: 2 };
      function fromString(string) {
        if (typeof string !== "string") {
          throw new Error("Param is not a string");
        }
        const lcStr = string.toLowerCase();
        switch (lcStr) {
          case "l":
          case "low":
            return exports.L;
          case "m":
          case "medium":
            return exports.M;
          case "q":
          case "quartile":
            return exports.Q;
          case "h":
          case "high":
            return exports.H;
          default:
            throw new Error("Unknown EC Level: " + string);
        }
      }
      exports.isValid = function isValid(level) {
        return level && typeof level.bit !== "undefined" && level.bit >= 0 && level.bit < 4;
      };
      exports.from = function from(value, defaultValue) {
        if (exports.isValid(value)) {
          return value;
        }
        try {
          return fromString(value);
        } catch (e) {
          return defaultValue;
        }
      };
    }
  });

  // node_modules/qrcode/lib/core/bit-buffer.js
  var require_bit_buffer = __commonJS({
    "node_modules/qrcode/lib/core/bit-buffer.js"(exports, module) {
      function BitBuffer() {
        this.buffer = [];
        this.length = 0;
      }
      BitBuffer.prototype = {
        get: function(index) {
          const bufIndex = Math.floor(index / 8);
          return (this.buffer[bufIndex] >>> 7 - index % 8 & 1) === 1;
        },
        put: function(num, length) {
          for (let i = 0; i < length; i++) {
            this.putBit((num >>> length - i - 1 & 1) === 1);
          }
        },
        getLengthInBits: function() {
          return this.length;
        },
        putBit: function(bit) {
          const bufIndex = Math.floor(this.length / 8);
          if (this.buffer.length <= bufIndex) {
            this.buffer.push(0);
          }
          if (bit) {
            this.buffer[bufIndex] |= 128 >>> this.length % 8;
          }
          this.length++;
        }
      };
      module.exports = BitBuffer;
    }
  });

  // node_modules/qrcode/lib/core/bit-matrix.js
  var require_bit_matrix = __commonJS({
    "node_modules/qrcode/lib/core/bit-matrix.js"(exports, module) {
      function BitMatrix(size) {
        if (!size || size < 1) {
          throw new Error("BitMatrix size must be defined and greater than 0");
        }
        this.size = size;
        this.data = new Uint8Array(size * size);
        this.reservedBit = new Uint8Array(size * size);
      }
      BitMatrix.prototype.set = function(row, col, value, reserved) {
        const index = row * this.size + col;
        this.data[index] = value;
        if (reserved) this.reservedBit[index] = true;
      };
      BitMatrix.prototype.get = function(row, col) {
        return this.data[row * this.size + col];
      };
      BitMatrix.prototype.xor = function(row, col, value) {
        this.data[row * this.size + col] ^= value;
      };
      BitMatrix.prototype.isReserved = function(row, col) {
        return this.reservedBit[row * this.size + col];
      };
      module.exports = BitMatrix;
    }
  });

  // node_modules/qrcode/lib/core/alignment-pattern.js
  var require_alignment_pattern = __commonJS({
    "node_modules/qrcode/lib/core/alignment-pattern.js"(exports) {
      var getSymbolSize = require_utils().getSymbolSize;
      exports.getRowColCoords = function getRowColCoords(version) {
        if (version === 1) return [];
        const posCount = Math.floor(version / 7) + 2;
        const size = getSymbolSize(version);
        const intervals = size === 145 ? 26 : Math.ceil((size - 13) / (2 * posCount - 2)) * 2;
        const positions = [size - 7];
        for (let i = 1; i < posCount - 1; i++) {
          positions[i] = positions[i - 1] - intervals;
        }
        positions.push(6);
        return positions.reverse();
      };
      exports.getPositions = function getPositions(version) {
        const coords = [];
        const pos = exports.getRowColCoords(version);
        const posLength = pos.length;
        for (let i = 0; i < posLength; i++) {
          for (let j = 0; j < posLength; j++) {
            if (i === 0 && j === 0 || // top-left
            i === 0 && j === posLength - 1 || // bottom-left
            i === posLength - 1 && j === 0) {
              continue;
            }
            coords.push([pos[i], pos[j]]);
          }
        }
        return coords;
      };
    }
  });

  // node_modules/qrcode/lib/core/finder-pattern.js
  var require_finder_pattern = __commonJS({
    "node_modules/qrcode/lib/core/finder-pattern.js"(exports) {
      var getSymbolSize = require_utils().getSymbolSize;
      var FINDER_PATTERN_SIZE = 7;
      exports.getPositions = function getPositions(version) {
        const size = getSymbolSize(version);
        return [
          // top-left
          [0, 0],
          // top-right
          [size - FINDER_PATTERN_SIZE, 0],
          // bottom-left
          [0, size - FINDER_PATTERN_SIZE]
        ];
      };
    }
  });

  // node_modules/qrcode/lib/core/mask-pattern.js
  var require_mask_pattern = __commonJS({
    "node_modules/qrcode/lib/core/mask-pattern.js"(exports) {
      exports.Patterns = {
        PATTERN000: 0,
        PATTERN001: 1,
        PATTERN010: 2,
        PATTERN011: 3,
        PATTERN100: 4,
        PATTERN101: 5,
        PATTERN110: 6,
        PATTERN111: 7
      };
      var PenaltyScores = {
        N1: 3,
        N2: 3,
        N3: 40,
        N4: 10
      };
      exports.isValid = function isValid(mask) {
        return mask != null && mask !== "" && !isNaN(mask) && mask >= 0 && mask <= 7;
      };
      exports.from = function from(value) {
        return exports.isValid(value) ? parseInt(value, 10) : void 0;
      };
      exports.getPenaltyN1 = function getPenaltyN1(data) {
        const size = data.size;
        let points = 0;
        let sameCountCol = 0;
        let sameCountRow = 0;
        let lastCol = null;
        let lastRow = null;
        for (let row = 0; row < size; row++) {
          sameCountCol = sameCountRow = 0;
          lastCol = lastRow = null;
          for (let col = 0; col < size; col++) {
            let module2 = data.get(row, col);
            if (module2 === lastCol) {
              sameCountCol++;
            } else {
              if (sameCountCol >= 5) points += PenaltyScores.N1 + (sameCountCol - 5);
              lastCol = module2;
              sameCountCol = 1;
            }
            module2 = data.get(col, row);
            if (module2 === lastRow) {
              sameCountRow++;
            } else {
              if (sameCountRow >= 5) points += PenaltyScores.N1 + (sameCountRow - 5);
              lastRow = module2;
              sameCountRow = 1;
            }
          }
          if (sameCountCol >= 5) points += PenaltyScores.N1 + (sameCountCol - 5);
          if (sameCountRow >= 5) points += PenaltyScores.N1 + (sameCountRow - 5);
        }
        return points;
      };
      exports.getPenaltyN2 = function getPenaltyN2(data) {
        const size = data.size;
        let points = 0;
        for (let row = 0; row < size - 1; row++) {
          for (let col = 0; col < size - 1; col++) {
            const last = data.get(row, col) + data.get(row, col + 1) + data.get(row + 1, col) + data.get(row + 1, col + 1);
            if (last === 4 || last === 0) points++;
          }
        }
        return points * PenaltyScores.N2;
      };
      exports.getPenaltyN3 = function getPenaltyN3(data) {
        const size = data.size;
        let points = 0;
        let bitsCol = 0;
        let bitsRow = 0;
        for (let row = 0; row < size; row++) {
          bitsCol = bitsRow = 0;
          for (let col = 0; col < size; col++) {
            bitsCol = bitsCol << 1 & 2047 | data.get(row, col);
            if (col >= 10 && (bitsCol === 1488 || bitsCol === 93)) points++;
            bitsRow = bitsRow << 1 & 2047 | data.get(col, row);
            if (col >= 10 && (bitsRow === 1488 || bitsRow === 93)) points++;
          }
        }
        return points * PenaltyScores.N3;
      };
      exports.getPenaltyN4 = function getPenaltyN4(data) {
        let darkCount = 0;
        const modulesCount = data.data.length;
        for (let i = 0; i < modulesCount; i++) darkCount += data.data[i];
        const k = Math.abs(Math.ceil(darkCount * 100 / modulesCount / 5) - 10);
        return k * PenaltyScores.N4;
      };
      function getMaskAt(maskPattern, i, j) {
        switch (maskPattern) {
          case exports.Patterns.PATTERN000:
            return (i + j) % 2 === 0;
          case exports.Patterns.PATTERN001:
            return i % 2 === 0;
          case exports.Patterns.PATTERN010:
            return j % 3 === 0;
          case exports.Patterns.PATTERN011:
            return (i + j) % 3 === 0;
          case exports.Patterns.PATTERN100:
            return (Math.floor(i / 2) + Math.floor(j / 3)) % 2 === 0;
          case exports.Patterns.PATTERN101:
            return i * j % 2 + i * j % 3 === 0;
          case exports.Patterns.PATTERN110:
            return (i * j % 2 + i * j % 3) % 2 === 0;
          case exports.Patterns.PATTERN111:
            return (i * j % 3 + (i + j) % 2) % 2 === 0;
          default:
            throw new Error("bad maskPattern:" + maskPattern);
        }
      }
      exports.applyMask = function applyMask(pattern, data) {
        const size = data.size;
        for (let col = 0; col < size; col++) {
          for (let row = 0; row < size; row++) {
            if (data.isReserved(row, col)) continue;
            data.xor(row, col, getMaskAt(pattern, row, col));
          }
        }
      };
      exports.getBestMask = function getBestMask(data, setupFormatFunc) {
        const numPatterns = Object.keys(exports.Patterns).length;
        let bestPattern = 0;
        let lowerPenalty = Infinity;
        for (let p = 0; p < numPatterns; p++) {
          setupFormatFunc(p);
          exports.applyMask(p, data);
          const penalty = exports.getPenaltyN1(data) + exports.getPenaltyN2(data) + exports.getPenaltyN3(data) + exports.getPenaltyN4(data);
          exports.applyMask(p, data);
          if (penalty < lowerPenalty) {
            lowerPenalty = penalty;
            bestPattern = p;
          }
        }
        return bestPattern;
      };
    }
  });

  // node_modules/qrcode/lib/core/error-correction-code.js
  var require_error_correction_code = __commonJS({
    "node_modules/qrcode/lib/core/error-correction-code.js"(exports) {
      var ECLevel = require_error_correction_level();
      var EC_BLOCKS_TABLE = [
        // L  M  Q  H
        1,
        1,
        1,
        1,
        1,
        1,
        1,
        1,
        1,
        1,
        2,
        2,
        1,
        2,
        2,
        4,
        1,
        2,
        4,
        4,
        2,
        4,
        4,
        4,
        2,
        4,
        6,
        5,
        2,
        4,
        6,
        6,
        2,
        5,
        8,
        8,
        4,
        5,
        8,
        8,
        4,
        5,
        8,
        11,
        4,
        8,
        10,
        11,
        4,
        9,
        12,
        16,
        4,
        9,
        16,
        16,
        6,
        10,
        12,
        18,
        6,
        10,
        17,
        16,
        6,
        11,
        16,
        19,
        6,
        13,
        18,
        21,
        7,
        14,
        21,
        25,
        8,
        16,
        20,
        25,
        8,
        17,
        23,
        25,
        9,
        17,
        23,
        34,
        9,
        18,
        25,
        30,
        10,
        20,
        27,
        32,
        12,
        21,
        29,
        35,
        12,
        23,
        34,
        37,
        12,
        25,
        34,
        40,
        13,
        26,
        35,
        42,
        14,
        28,
        38,
        45,
        15,
        29,
        40,
        48,
        16,
        31,
        43,
        51,
        17,
        33,
        45,
        54,
        18,
        35,
        48,
        57,
        19,
        37,
        51,
        60,
        19,
        38,
        53,
        63,
        20,
        40,
        56,
        66,
        21,
        43,
        59,
        70,
        22,
        45,
        62,
        74,
        24,
        47,
        65,
        77,
        25,
        49,
        68,
        81
      ];
      var EC_CODEWORDS_TABLE = [
        // L  M  Q  H
        7,
        10,
        13,
        17,
        10,
        16,
        22,
        28,
        15,
        26,
        36,
        44,
        20,
        36,
        52,
        64,
        26,
        48,
        72,
        88,
        36,
        64,
        96,
        112,
        40,
        72,
        108,
        130,
        48,
        88,
        132,
        156,
        60,
        110,
        160,
        192,
        72,
        130,
        192,
        224,
        80,
        150,
        224,
        264,
        96,
        176,
        260,
        308,
        104,
        198,
        288,
        352,
        120,
        216,
        320,
        384,
        132,
        240,
        360,
        432,
        144,
        280,
        408,
        480,
        168,
        308,
        448,
        532,
        180,
        338,
        504,
        588,
        196,
        364,
        546,
        650,
        224,
        416,
        600,
        700,
        224,
        442,
        644,
        750,
        252,
        476,
        690,
        816,
        270,
        504,
        750,
        900,
        300,
        560,
        810,
        960,
        312,
        588,
        870,
        1050,
        336,
        644,
        952,
        1110,
        360,
        700,
        1020,
        1200,
        390,
        728,
        1050,
        1260,
        420,
        784,
        1140,
        1350,
        450,
        812,
        1200,
        1440,
        480,
        868,
        1290,
        1530,
        510,
        924,
        1350,
        1620,
        540,
        980,
        1440,
        1710,
        570,
        1036,
        1530,
        1800,
        570,
        1064,
        1590,
        1890,
        600,
        1120,
        1680,
        1980,
        630,
        1204,
        1770,
        2100,
        660,
        1260,
        1860,
        2220,
        720,
        1316,
        1950,
        2310,
        750,
        1372,
        2040,
        2430
      ];
      exports.getBlocksCount = function getBlocksCount(version, errorCorrectionLevel) {
        switch (errorCorrectionLevel) {
          case ECLevel.L:
            return EC_BLOCKS_TABLE[(version - 1) * 4 + 0];
          case ECLevel.M:
            return EC_BLOCKS_TABLE[(version - 1) * 4 + 1];
          case ECLevel.Q:
            return EC_BLOCKS_TABLE[(version - 1) * 4 + 2];
          case ECLevel.H:
            return EC_BLOCKS_TABLE[(version - 1) * 4 + 3];
          default:
            return void 0;
        }
      };
      exports.getTotalCodewordsCount = function getTotalCodewordsCount(version, errorCorrectionLevel) {
        switch (errorCorrectionLevel) {
          case ECLevel.L:
            return EC_CODEWORDS_TABLE[(version - 1) * 4 + 0];
          case ECLevel.M:
            return EC_CODEWORDS_TABLE[(version - 1) * 4 + 1];
          case ECLevel.Q:
            return EC_CODEWORDS_TABLE[(version - 1) * 4 + 2];
          case ECLevel.H:
            return EC_CODEWORDS_TABLE[(version - 1) * 4 + 3];
          default:
            return void 0;
        }
      };
    }
  });

  // node_modules/qrcode/lib/core/galois-field.js
  var require_galois_field = __commonJS({
    "node_modules/qrcode/lib/core/galois-field.js"(exports) {
      var EXP_TABLE = new Uint8Array(512);
      var LOG_TABLE = new Uint8Array(256);
      (function initTables() {
        let x = 1;
        for (let i = 0; i < 255; i++) {
          EXP_TABLE[i] = x;
          LOG_TABLE[x] = i;
          x <<= 1;
          if (x & 256) {
            x ^= 285;
          }
        }
        for (let i = 255; i < 512; i++) {
          EXP_TABLE[i] = EXP_TABLE[i - 255];
        }
      })();
      exports.log = function log(n) {
        if (n < 1) throw new Error("log(" + n + ")");
        return LOG_TABLE[n];
      };
      exports.exp = function exp(n) {
        return EXP_TABLE[n];
      };
      exports.mul = function mul(x, y) {
        if (x === 0 || y === 0) return 0;
        return EXP_TABLE[LOG_TABLE[x] + LOG_TABLE[y]];
      };
    }
  });

  // node_modules/qrcode/lib/core/polynomial.js
  var require_polynomial = __commonJS({
    "node_modules/qrcode/lib/core/polynomial.js"(exports) {
      var GF = require_galois_field();
      exports.mul = function mul(p1, p2) {
        const coeff = new Uint8Array(p1.length + p2.length - 1);
        for (let i = 0; i < p1.length; i++) {
          for (let j = 0; j < p2.length; j++) {
            coeff[i + j] ^= GF.mul(p1[i], p2[j]);
          }
        }
        return coeff;
      };
      exports.mod = function mod2(divident, divisor) {
        let result = new Uint8Array(divident);
        while (result.length - divisor.length >= 0) {
          const coeff = result[0];
          for (let i = 0; i < divisor.length; i++) {
            result[i] ^= GF.mul(divisor[i], coeff);
          }
          let offset = 0;
          while (offset < result.length && result[offset] === 0) offset++;
          result = result.slice(offset);
        }
        return result;
      };
      exports.generateECPolynomial = function generateECPolynomial(degree) {
        let poly2 = new Uint8Array([1]);
        for (let i = 0; i < degree; i++) {
          poly2 = exports.mul(poly2, new Uint8Array([1, GF.exp(i)]));
        }
        return poly2;
      };
    }
  });

  // node_modules/qrcode/lib/core/reed-solomon-encoder.js
  var require_reed_solomon_encoder = __commonJS({
    "node_modules/qrcode/lib/core/reed-solomon-encoder.js"(exports, module) {
      var Polynomial = require_polynomial();
      function ReedSolomonEncoder(degree) {
        this.genPoly = void 0;
        this.degree = degree;
        if (this.degree) this.initialize(this.degree);
      }
      ReedSolomonEncoder.prototype.initialize = function initialize(degree) {
        this.degree = degree;
        this.genPoly = Polynomial.generateECPolynomial(this.degree);
      };
      ReedSolomonEncoder.prototype.encode = function encode(data) {
        if (!this.genPoly) {
          throw new Error("Encoder not initialized");
        }
        const paddedData = new Uint8Array(data.length + this.degree);
        paddedData.set(data);
        const remainder = Polynomial.mod(paddedData, this.genPoly);
        const start = this.degree - remainder.length;
        if (start > 0) {
          const buff = new Uint8Array(this.degree);
          buff.set(remainder, start);
          return buff;
        }
        return remainder;
      };
      module.exports = ReedSolomonEncoder;
    }
  });

  // node_modules/qrcode/lib/core/version-check.js
  var require_version_check = __commonJS({
    "node_modules/qrcode/lib/core/version-check.js"(exports) {
      exports.isValid = function isValid(version) {
        return !isNaN(version) && version >= 1 && version <= 40;
      };
    }
  });

  // node_modules/qrcode/lib/core/regex.js
  var require_regex = __commonJS({
    "node_modules/qrcode/lib/core/regex.js"(exports) {
      var numeric = "[0-9]+";
      var alphanumeric = "[A-Z $%*+\\-./:]+";
      var kanji = "(?:[u3000-u303F]|[u3040-u309F]|[u30A0-u30FF]|[uFF00-uFFEF]|[u4E00-u9FAF]|[u2605-u2606]|[u2190-u2195]|u203B|[u2010u2015u2018u2019u2025u2026u201Cu201Du2225u2260]|[u0391-u0451]|[u00A7u00A8u00B1u00B4u00D7u00F7])+";
      kanji = kanji.replace(/u/g, "\\u");
      var byte = "(?:(?![A-Z0-9 $%*+\\-./:]|" + kanji + ")(?:.|[\r\n]))+";
      exports.KANJI = new RegExp(kanji, "g");
      exports.BYTE_KANJI = new RegExp("[^A-Z0-9 $%*+\\-./:]+", "g");
      exports.BYTE = new RegExp(byte, "g");
      exports.NUMERIC = new RegExp(numeric, "g");
      exports.ALPHANUMERIC = new RegExp(alphanumeric, "g");
      var TEST_KANJI = new RegExp("^" + kanji + "$");
      var TEST_NUMERIC = new RegExp("^" + numeric + "$");
      var TEST_ALPHANUMERIC = new RegExp("^[A-Z0-9 $%*+\\-./:]+$");
      exports.testKanji = function testKanji(str) {
        return TEST_KANJI.test(str);
      };
      exports.testNumeric = function testNumeric(str) {
        return TEST_NUMERIC.test(str);
      };
      exports.testAlphanumeric = function testAlphanumeric(str) {
        return TEST_ALPHANUMERIC.test(str);
      };
    }
  });

  // node_modules/qrcode/lib/core/mode.js
  var require_mode = __commonJS({
    "node_modules/qrcode/lib/core/mode.js"(exports) {
      var VersionCheck = require_version_check();
      var Regex = require_regex();
      exports.NUMERIC = {
        id: "Numeric",
        bit: 1 << 0,
        ccBits: [10, 12, 14]
      };
      exports.ALPHANUMERIC = {
        id: "Alphanumeric",
        bit: 1 << 1,
        ccBits: [9, 11, 13]
      };
      exports.BYTE = {
        id: "Byte",
        bit: 1 << 2,
        ccBits: [8, 16, 16]
      };
      exports.KANJI = {
        id: "Kanji",
        bit: 1 << 3,
        ccBits: [8, 10, 12]
      };
      exports.MIXED = {
        bit: -1
      };
      exports.getCharCountIndicator = function getCharCountIndicator(mode, version) {
        if (!mode.ccBits) throw new Error("Invalid mode: " + mode);
        if (!VersionCheck.isValid(version)) {
          throw new Error("Invalid version: " + version);
        }
        if (version >= 1 && version < 10) return mode.ccBits[0];
        else if (version < 27) return mode.ccBits[1];
        return mode.ccBits[2];
      };
      exports.getBestModeForData = function getBestModeForData(dataStr) {
        if (Regex.testNumeric(dataStr)) return exports.NUMERIC;
        else if (Regex.testAlphanumeric(dataStr)) return exports.ALPHANUMERIC;
        else if (Regex.testKanji(dataStr)) return exports.KANJI;
        else return exports.BYTE;
      };
      exports.toString = function toString(mode) {
        if (mode && mode.id) return mode.id;
        throw new Error("Invalid mode");
      };
      exports.isValid = function isValid(mode) {
        return mode && mode.bit && mode.ccBits;
      };
      function fromString(string) {
        if (typeof string !== "string") {
          throw new Error("Param is not a string");
        }
        const lcStr = string.toLowerCase();
        switch (lcStr) {
          case "numeric":
            return exports.NUMERIC;
          case "alphanumeric":
            return exports.ALPHANUMERIC;
          case "kanji":
            return exports.KANJI;
          case "byte":
            return exports.BYTE;
          default:
            throw new Error("Unknown mode: " + string);
        }
      }
      exports.from = function from(value, defaultValue) {
        if (exports.isValid(value)) {
          return value;
        }
        try {
          return fromString(value);
        } catch (e) {
          return defaultValue;
        }
      };
    }
  });

  // node_modules/qrcode/lib/core/version.js
  var require_version = __commonJS({
    "node_modules/qrcode/lib/core/version.js"(exports) {
      var Utils = require_utils();
      var ECCode = require_error_correction_code();
      var ECLevel = require_error_correction_level();
      var Mode = require_mode();
      var VersionCheck = require_version_check();
      var G18 = 1 << 12 | 1 << 11 | 1 << 10 | 1 << 9 | 1 << 8 | 1 << 5 | 1 << 2 | 1 << 0;
      var G18_BCH = Utils.getBCHDigit(G18);
      function getBestVersionForDataLength(mode, length, errorCorrectionLevel) {
        for (let currentVersion = 1; currentVersion <= 40; currentVersion++) {
          if (length <= exports.getCapacity(currentVersion, errorCorrectionLevel, mode)) {
            return currentVersion;
          }
        }
        return void 0;
      }
      function getReservedBitsCount(mode, version) {
        return Mode.getCharCountIndicator(mode, version) + 4;
      }
      function getTotalBitsFromDataArray(segments, version) {
        let totalBits = 0;
        segments.forEach(function(data) {
          const reservedBits = getReservedBitsCount(data.mode, version);
          totalBits += reservedBits + data.getBitsLength();
        });
        return totalBits;
      }
      function getBestVersionForMixedData(segments, errorCorrectionLevel) {
        for (let currentVersion = 1; currentVersion <= 40; currentVersion++) {
          const length = getTotalBitsFromDataArray(segments, currentVersion);
          if (length <= exports.getCapacity(currentVersion, errorCorrectionLevel, Mode.MIXED)) {
            return currentVersion;
          }
        }
        return void 0;
      }
      exports.from = function from(value, defaultValue) {
        if (VersionCheck.isValid(value)) {
          return parseInt(value, 10);
        }
        return defaultValue;
      };
      exports.getCapacity = function getCapacity(version, errorCorrectionLevel, mode) {
        if (!VersionCheck.isValid(version)) {
          throw new Error("Invalid QR Code version");
        }
        if (typeof mode === "undefined") mode = Mode.BYTE;
        const totalCodewords = Utils.getSymbolTotalCodewords(version);
        const ecTotalCodewords = ECCode.getTotalCodewordsCount(version, errorCorrectionLevel);
        const dataTotalCodewordsBits = (totalCodewords - ecTotalCodewords) * 8;
        if (mode === Mode.MIXED) return dataTotalCodewordsBits;
        const usableBits = dataTotalCodewordsBits - getReservedBitsCount(mode, version);
        switch (mode) {
          case Mode.NUMERIC:
            return Math.floor(usableBits / 10 * 3);
          case Mode.ALPHANUMERIC:
            return Math.floor(usableBits / 11 * 2);
          case Mode.KANJI:
            return Math.floor(usableBits / 13);
          case Mode.BYTE:
          default:
            return Math.floor(usableBits / 8);
        }
      };
      exports.getBestVersionForData = function getBestVersionForData(data, errorCorrectionLevel) {
        let seg;
        const ecl = ECLevel.from(errorCorrectionLevel, ECLevel.M);
        if (Array.isArray(data)) {
          if (data.length > 1) {
            return getBestVersionForMixedData(data, ecl);
          }
          if (data.length === 0) {
            return 1;
          }
          seg = data[0];
        } else {
          seg = data;
        }
        return getBestVersionForDataLength(seg.mode, seg.getLength(), ecl);
      };
      exports.getEncodedBits = function getEncodedBits(version) {
        if (!VersionCheck.isValid(version) || version < 7) {
          throw new Error("Invalid QR Code version");
        }
        let d = version << 12;
        while (Utils.getBCHDigit(d) - G18_BCH >= 0) {
          d ^= G18 << Utils.getBCHDigit(d) - G18_BCH;
        }
        return version << 12 | d;
      };
    }
  });

  // node_modules/qrcode/lib/core/format-info.js
  var require_format_info = __commonJS({
    "node_modules/qrcode/lib/core/format-info.js"(exports) {
      var Utils = require_utils();
      var G15 = 1 << 10 | 1 << 8 | 1 << 5 | 1 << 4 | 1 << 2 | 1 << 1 | 1 << 0;
      var G15_MASK = 1 << 14 | 1 << 12 | 1 << 10 | 1 << 4 | 1 << 1;
      var G15_BCH = Utils.getBCHDigit(G15);
      exports.getEncodedBits = function getEncodedBits(errorCorrectionLevel, mask) {
        const data = errorCorrectionLevel.bit << 3 | mask;
        let d = data << 10;
        while (Utils.getBCHDigit(d) - G15_BCH >= 0) {
          d ^= G15 << Utils.getBCHDigit(d) - G15_BCH;
        }
        return (data << 10 | d) ^ G15_MASK;
      };
    }
  });

  // node_modules/qrcode/lib/core/numeric-data.js
  var require_numeric_data = __commonJS({
    "node_modules/qrcode/lib/core/numeric-data.js"(exports, module) {
      var Mode = require_mode();
      function NumericData(data) {
        this.mode = Mode.NUMERIC;
        this.data = data.toString();
      }
      NumericData.getBitsLength = function getBitsLength(length) {
        return 10 * Math.floor(length / 3) + (length % 3 ? length % 3 * 3 + 1 : 0);
      };
      NumericData.prototype.getLength = function getLength() {
        return this.data.length;
      };
      NumericData.prototype.getBitsLength = function getBitsLength() {
        return NumericData.getBitsLength(this.data.length);
      };
      NumericData.prototype.write = function write(bitBuffer) {
        let i, group, value;
        for (i = 0; i + 3 <= this.data.length; i += 3) {
          group = this.data.substr(i, 3);
          value = parseInt(group, 10);
          bitBuffer.put(value, 10);
        }
        const remainingNum = this.data.length - i;
        if (remainingNum > 0) {
          group = this.data.substr(i);
          value = parseInt(group, 10);
          bitBuffer.put(value, remainingNum * 3 + 1);
        }
      };
      module.exports = NumericData;
    }
  });

  // node_modules/qrcode/lib/core/alphanumeric-data.js
  var require_alphanumeric_data = __commonJS({
    "node_modules/qrcode/lib/core/alphanumeric-data.js"(exports, module) {
      var Mode = require_mode();
      var ALPHA_NUM_CHARS = [
        "0",
        "1",
        "2",
        "3",
        "4",
        "5",
        "6",
        "7",
        "8",
        "9",
        "A",
        "B",
        "C",
        "D",
        "E",
        "F",
        "G",
        "H",
        "I",
        "J",
        "K",
        "L",
        "M",
        "N",
        "O",
        "P",
        "Q",
        "R",
        "S",
        "T",
        "U",
        "V",
        "W",
        "X",
        "Y",
        "Z",
        " ",
        "$",
        "%",
        "*",
        "+",
        "-",
        ".",
        "/",
        ":"
      ];
      function AlphanumericData(data) {
        this.mode = Mode.ALPHANUMERIC;
        this.data = data;
      }
      AlphanumericData.getBitsLength = function getBitsLength(length) {
        return 11 * Math.floor(length / 2) + 6 * (length % 2);
      };
      AlphanumericData.prototype.getLength = function getLength() {
        return this.data.length;
      };
      AlphanumericData.prototype.getBitsLength = function getBitsLength() {
        return AlphanumericData.getBitsLength(this.data.length);
      };
      AlphanumericData.prototype.write = function write(bitBuffer) {
        let i;
        for (i = 0; i + 2 <= this.data.length; i += 2) {
          let value = ALPHA_NUM_CHARS.indexOf(this.data[i]) * 45;
          value += ALPHA_NUM_CHARS.indexOf(this.data[i + 1]);
          bitBuffer.put(value, 11);
        }
        if (this.data.length % 2) {
          bitBuffer.put(ALPHA_NUM_CHARS.indexOf(this.data[i]), 6);
        }
      };
      module.exports = AlphanumericData;
    }
  });

  // node_modules/qrcode/lib/core/byte-data.js
  var require_byte_data = __commonJS({
    "node_modules/qrcode/lib/core/byte-data.js"(exports, module) {
      var Mode = require_mode();
      function ByteData(data) {
        this.mode = Mode.BYTE;
        if (typeof data === "string") {
          this.data = new TextEncoder().encode(data);
        } else {
          this.data = new Uint8Array(data);
        }
      }
      ByteData.getBitsLength = function getBitsLength(length) {
        return length * 8;
      };
      ByteData.prototype.getLength = function getLength() {
        return this.data.length;
      };
      ByteData.prototype.getBitsLength = function getBitsLength() {
        return ByteData.getBitsLength(this.data.length);
      };
      ByteData.prototype.write = function(bitBuffer) {
        for (let i = 0, l = this.data.length; i < l; i++) {
          bitBuffer.put(this.data[i], 8);
        }
      };
      module.exports = ByteData;
    }
  });

  // node_modules/qrcode/lib/core/kanji-data.js
  var require_kanji_data = __commonJS({
    "node_modules/qrcode/lib/core/kanji-data.js"(exports, module) {
      var Mode = require_mode();
      var Utils = require_utils();
      function KanjiData(data) {
        this.mode = Mode.KANJI;
        this.data = data;
      }
      KanjiData.getBitsLength = function getBitsLength(length) {
        return length * 13;
      };
      KanjiData.prototype.getLength = function getLength() {
        return this.data.length;
      };
      KanjiData.prototype.getBitsLength = function getBitsLength() {
        return KanjiData.getBitsLength(this.data.length);
      };
      KanjiData.prototype.write = function(bitBuffer) {
        let i;
        for (i = 0; i < this.data.length; i++) {
          let value = Utils.toSJIS(this.data[i]);
          if (value >= 33088 && value <= 40956) {
            value -= 33088;
          } else if (value >= 57408 && value <= 60351) {
            value -= 49472;
          } else {
            throw new Error(
              "Invalid SJIS character: " + this.data[i] + "\nMake sure your charset is UTF-8"
            );
          }
          value = (value >>> 8 & 255) * 192 + (value & 255);
          bitBuffer.put(value, 13);
        }
      };
      module.exports = KanjiData;
    }
  });

  // node_modules/dijkstrajs/dijkstra.js
  var require_dijkstra = __commonJS({
    "node_modules/dijkstrajs/dijkstra.js"(exports, module) {
      "use strict";
      var dijkstra = {
        single_source_shortest_paths: function(graph, s, d) {
          var predecessors = {};
          var costs = {};
          costs[s] = 0;
          var open = dijkstra.PriorityQueue.make();
          open.push(s, 0);
          var closest, u, v, cost_of_s_to_u, adjacent_nodes, cost_of_e, cost_of_s_to_u_plus_cost_of_e, cost_of_s_to_v, first_visit;
          while (!open.empty()) {
            closest = open.pop();
            u = closest.value;
            cost_of_s_to_u = closest.cost;
            adjacent_nodes = graph[u] || {};
            for (v in adjacent_nodes) {
              if (adjacent_nodes.hasOwnProperty(v)) {
                cost_of_e = adjacent_nodes[v];
                cost_of_s_to_u_plus_cost_of_e = cost_of_s_to_u + cost_of_e;
                cost_of_s_to_v = costs[v];
                first_visit = typeof costs[v] === "undefined";
                if (first_visit || cost_of_s_to_v > cost_of_s_to_u_plus_cost_of_e) {
                  costs[v] = cost_of_s_to_u_plus_cost_of_e;
                  open.push(v, cost_of_s_to_u_plus_cost_of_e);
                  predecessors[v] = u;
                }
              }
            }
          }
          if (typeof d !== "undefined" && typeof costs[d] === "undefined") {
            var msg = ["Could not find a path from ", s, " to ", d, "."].join("");
            throw new Error(msg);
          }
          return predecessors;
        },
        extract_shortest_path_from_predecessor_list: function(predecessors, d) {
          var nodes = [];
          var u = d;
          var predecessor;
          while (u) {
            nodes.push(u);
            predecessor = predecessors[u];
            u = predecessors[u];
          }
          nodes.reverse();
          return nodes;
        },
        find_path: function(graph, s, d) {
          var predecessors = dijkstra.single_source_shortest_paths(graph, s, d);
          return dijkstra.extract_shortest_path_from_predecessor_list(
            predecessors,
            d
          );
        },
        /**
         * A very naive priority queue implementation.
         */
        PriorityQueue: {
          make: function(opts) {
            var T = dijkstra.PriorityQueue, t2 = {}, key;
            opts = opts || {};
            for (key in T) {
              if (T.hasOwnProperty(key)) {
                t2[key] = T[key];
              }
            }
            t2.queue = [];
            t2.sorter = opts.sorter || T.default_sorter;
            return t2;
          },
          default_sorter: function(a, b) {
            return a.cost - b.cost;
          },
          /**
           * Add a new item to the queue and ensure the highest priority element
           * is at the front of the queue.
           */
          push: function(value, cost) {
            var item = { value, cost };
            this.queue.push(item);
            this.queue.sort(this.sorter);
          },
          /**
           * Return the highest priority element in the queue.
           */
          pop: function() {
            return this.queue.shift();
          },
          empty: function() {
            return this.queue.length === 0;
          }
        }
      };
      if (typeof module !== "undefined") {
        module.exports = dijkstra;
      }
    }
  });

  // node_modules/qrcode/lib/core/segments.js
  var require_segments = __commonJS({
    "node_modules/qrcode/lib/core/segments.js"(exports) {
      var Mode = require_mode();
      var NumericData = require_numeric_data();
      var AlphanumericData = require_alphanumeric_data();
      var ByteData = require_byte_data();
      var KanjiData = require_kanji_data();
      var Regex = require_regex();
      var Utils = require_utils();
      var dijkstra = require_dijkstra();
      function getStringByteLength(str) {
        return unescape(encodeURIComponent(str)).length;
      }
      function getSegments(regex, mode, str) {
        const segments = [];
        let result;
        while ((result = regex.exec(str)) !== null) {
          segments.push({
            data: result[0],
            index: result.index,
            mode,
            length: result[0].length
          });
        }
        return segments;
      }
      function getSegmentsFromString(dataStr) {
        const numSegs = getSegments(Regex.NUMERIC, Mode.NUMERIC, dataStr);
        const alphaNumSegs = getSegments(Regex.ALPHANUMERIC, Mode.ALPHANUMERIC, dataStr);
        let byteSegs;
        let kanjiSegs;
        if (Utils.isKanjiModeEnabled()) {
          byteSegs = getSegments(Regex.BYTE, Mode.BYTE, dataStr);
          kanjiSegs = getSegments(Regex.KANJI, Mode.KANJI, dataStr);
        } else {
          byteSegs = getSegments(Regex.BYTE_KANJI, Mode.BYTE, dataStr);
          kanjiSegs = [];
        }
        const segs = numSegs.concat(alphaNumSegs, byteSegs, kanjiSegs);
        return segs.sort(function(s1, s2) {
          return s1.index - s2.index;
        }).map(function(obj) {
          return {
            data: obj.data,
            mode: obj.mode,
            length: obj.length
          };
        });
      }
      function getSegmentBitsLength(length, mode) {
        switch (mode) {
          case Mode.NUMERIC:
            return NumericData.getBitsLength(length);
          case Mode.ALPHANUMERIC:
            return AlphanumericData.getBitsLength(length);
          case Mode.KANJI:
            return KanjiData.getBitsLength(length);
          case Mode.BYTE:
            return ByteData.getBitsLength(length);
        }
      }
      function mergeSegments(segs) {
        return segs.reduce(function(acc, curr) {
          const prevSeg = acc.length - 1 >= 0 ? acc[acc.length - 1] : null;
          if (prevSeg && prevSeg.mode === curr.mode) {
            acc[acc.length - 1].data += curr.data;
            return acc;
          }
          acc.push(curr);
          return acc;
        }, []);
      }
      function buildNodes(segs) {
        const nodes = [];
        for (let i = 0; i < segs.length; i++) {
          const seg = segs[i];
          switch (seg.mode) {
            case Mode.NUMERIC:
              nodes.push([
                seg,
                { data: seg.data, mode: Mode.ALPHANUMERIC, length: seg.length },
                { data: seg.data, mode: Mode.BYTE, length: seg.length }
              ]);
              break;
            case Mode.ALPHANUMERIC:
              nodes.push([
                seg,
                { data: seg.data, mode: Mode.BYTE, length: seg.length }
              ]);
              break;
            case Mode.KANJI:
              nodes.push([
                seg,
                { data: seg.data, mode: Mode.BYTE, length: getStringByteLength(seg.data) }
              ]);
              break;
            case Mode.BYTE:
              nodes.push([
                { data: seg.data, mode: Mode.BYTE, length: getStringByteLength(seg.data) }
              ]);
          }
        }
        return nodes;
      }
      function buildGraph(nodes, version) {
        const table = {};
        const graph = { start: {} };
        let prevNodeIds = ["start"];
        for (let i = 0; i < nodes.length; i++) {
          const nodeGroup = nodes[i];
          const currentNodeIds = [];
          for (let j = 0; j < nodeGroup.length; j++) {
            const node = nodeGroup[j];
            const key = "" + i + j;
            currentNodeIds.push(key);
            table[key] = { node, lastCount: 0 };
            graph[key] = {};
            for (let n = 0; n < prevNodeIds.length; n++) {
              const prevNodeId = prevNodeIds[n];
              if (table[prevNodeId] && table[prevNodeId].node.mode === node.mode) {
                graph[prevNodeId][key] = getSegmentBitsLength(table[prevNodeId].lastCount + node.length, node.mode) - getSegmentBitsLength(table[prevNodeId].lastCount, node.mode);
                table[prevNodeId].lastCount += node.length;
              } else {
                if (table[prevNodeId]) table[prevNodeId].lastCount = node.length;
                graph[prevNodeId][key] = getSegmentBitsLength(node.length, node.mode) + 4 + Mode.getCharCountIndicator(node.mode, version);
              }
            }
          }
          prevNodeIds = currentNodeIds;
        }
        for (let n = 0; n < prevNodeIds.length; n++) {
          graph[prevNodeIds[n]].end = 0;
        }
        return { map: graph, table };
      }
      function buildSingleSegment(data, modesHint) {
        let mode;
        const bestMode = Mode.getBestModeForData(data);
        mode = Mode.from(modesHint, bestMode);
        if (mode !== Mode.BYTE && mode.bit < bestMode.bit) {
          throw new Error('"' + data + '" cannot be encoded with mode ' + Mode.toString(mode) + ".\n Suggested mode is: " + Mode.toString(bestMode));
        }
        if (mode === Mode.KANJI && !Utils.isKanjiModeEnabled()) {
          mode = Mode.BYTE;
        }
        switch (mode) {
          case Mode.NUMERIC:
            return new NumericData(data);
          case Mode.ALPHANUMERIC:
            return new AlphanumericData(data);
          case Mode.KANJI:
            return new KanjiData(data);
          case Mode.BYTE:
            return new ByteData(data);
        }
      }
      exports.fromArray = function fromArray(array) {
        return array.reduce(function(acc, seg) {
          if (typeof seg === "string") {
            acc.push(buildSingleSegment(seg, null));
          } else if (seg.data) {
            acc.push(buildSingleSegment(seg.data, seg.mode));
          }
          return acc;
        }, []);
      };
      exports.fromString = function fromString(data, version) {
        const segs = getSegmentsFromString(data, Utils.isKanjiModeEnabled());
        const nodes = buildNodes(segs);
        const graph = buildGraph(nodes, version);
        const path = dijkstra.find_path(graph.map, "start", "end");
        const optimizedSegs = [];
        for (let i = 1; i < path.length - 1; i++) {
          optimizedSegs.push(graph.table[path[i]].node);
        }
        return exports.fromArray(mergeSegments(optimizedSegs));
      };
      exports.rawSplit = function rawSplit(data) {
        return exports.fromArray(
          getSegmentsFromString(data, Utils.isKanjiModeEnabled())
        );
      };
    }
  });

  // node_modules/qrcode/lib/core/qrcode.js
  var require_qrcode = __commonJS({
    "node_modules/qrcode/lib/core/qrcode.js"(exports) {
      var Utils = require_utils();
      var ECLevel = require_error_correction_level();
      var BitBuffer = require_bit_buffer();
      var BitMatrix = require_bit_matrix();
      var AlignmentPattern = require_alignment_pattern();
      var FinderPattern = require_finder_pattern();
      var MaskPattern = require_mask_pattern();
      var ECCode = require_error_correction_code();
      var ReedSolomonEncoder = require_reed_solomon_encoder();
      var Version = require_version();
      var FormatInfo = require_format_info();
      var Mode = require_mode();
      var Segments = require_segments();
      function setupFinderPattern(matrix, version) {
        const size = matrix.size;
        const pos = FinderPattern.getPositions(version);
        for (let i = 0; i < pos.length; i++) {
          const row = pos[i][0];
          const col = pos[i][1];
          for (let r = -1; r <= 7; r++) {
            if (row + r <= -1 || size <= row + r) continue;
            for (let c = -1; c <= 7; c++) {
              if (col + c <= -1 || size <= col + c) continue;
              if (r >= 0 && r <= 6 && (c === 0 || c === 6) || c >= 0 && c <= 6 && (r === 0 || r === 6) || r >= 2 && r <= 4 && c >= 2 && c <= 4) {
                matrix.set(row + r, col + c, true, true);
              } else {
                matrix.set(row + r, col + c, false, true);
              }
            }
          }
        }
      }
      function setupTimingPattern(matrix) {
        const size = matrix.size;
        for (let r = 8; r < size - 8; r++) {
          const value = r % 2 === 0;
          matrix.set(r, 6, value, true);
          matrix.set(6, r, value, true);
        }
      }
      function setupAlignmentPattern(matrix, version) {
        const pos = AlignmentPattern.getPositions(version);
        for (let i = 0; i < pos.length; i++) {
          const row = pos[i][0];
          const col = pos[i][1];
          for (let r = -2; r <= 2; r++) {
            for (let c = -2; c <= 2; c++) {
              if (r === -2 || r === 2 || c === -2 || c === 2 || r === 0 && c === 0) {
                matrix.set(row + r, col + c, true, true);
              } else {
                matrix.set(row + r, col + c, false, true);
              }
            }
          }
        }
      }
      function setupVersionInfo(matrix, version) {
        const size = matrix.size;
        const bits = Version.getEncodedBits(version);
        let row, col, mod2;
        for (let i = 0; i < 18; i++) {
          row = Math.floor(i / 3);
          col = i % 3 + size - 8 - 3;
          mod2 = (bits >> i & 1) === 1;
          matrix.set(row, col, mod2, true);
          matrix.set(col, row, mod2, true);
        }
      }
      function setupFormatInfo(matrix, errorCorrectionLevel, maskPattern) {
        const size = matrix.size;
        const bits = FormatInfo.getEncodedBits(errorCorrectionLevel, maskPattern);
        let i, mod2;
        for (i = 0; i < 15; i++) {
          mod2 = (bits >> i & 1) === 1;
          if (i < 6) {
            matrix.set(i, 8, mod2, true);
          } else if (i < 8) {
            matrix.set(i + 1, 8, mod2, true);
          } else {
            matrix.set(size - 15 + i, 8, mod2, true);
          }
          if (i < 8) {
            matrix.set(8, size - i - 1, mod2, true);
          } else if (i < 9) {
            matrix.set(8, 15 - i - 1 + 1, mod2, true);
          } else {
            matrix.set(8, 15 - i - 1, mod2, true);
          }
        }
        matrix.set(size - 8, 8, 1, true);
      }
      function setupData(matrix, data) {
        const size = matrix.size;
        let inc = -1;
        let row = size - 1;
        let bitIndex = 7;
        let byteIndex = 0;
        for (let col = size - 1; col > 0; col -= 2) {
          if (col === 6) col--;
          while (true) {
            for (let c = 0; c < 2; c++) {
              if (!matrix.isReserved(row, col - c)) {
                let dark = false;
                if (byteIndex < data.length) {
                  dark = (data[byteIndex] >>> bitIndex & 1) === 1;
                }
                matrix.set(row, col - c, dark);
                bitIndex--;
                if (bitIndex === -1) {
                  byteIndex++;
                  bitIndex = 7;
                }
              }
            }
            row += inc;
            if (row < 0 || size <= row) {
              row -= inc;
              inc = -inc;
              break;
            }
          }
        }
      }
      function createData(version, errorCorrectionLevel, segments) {
        const buffer = new BitBuffer();
        segments.forEach(function(data) {
          buffer.put(data.mode.bit, 4);
          buffer.put(data.getLength(), Mode.getCharCountIndicator(data.mode, version));
          data.write(buffer);
        });
        const totalCodewords = Utils.getSymbolTotalCodewords(version);
        const ecTotalCodewords = ECCode.getTotalCodewordsCount(version, errorCorrectionLevel);
        const dataTotalCodewordsBits = (totalCodewords - ecTotalCodewords) * 8;
        if (buffer.getLengthInBits() + 4 <= dataTotalCodewordsBits) {
          buffer.put(0, 4);
        }
        while (buffer.getLengthInBits() % 8 !== 0) {
          buffer.putBit(0);
        }
        const remainingByte = (dataTotalCodewordsBits - buffer.getLengthInBits()) / 8;
        for (let i = 0; i < remainingByte; i++) {
          buffer.put(i % 2 ? 17 : 236, 8);
        }
        return createCodewords(buffer, version, errorCorrectionLevel);
      }
      function createCodewords(bitBuffer, version, errorCorrectionLevel) {
        const totalCodewords = Utils.getSymbolTotalCodewords(version);
        const ecTotalCodewords = ECCode.getTotalCodewordsCount(version, errorCorrectionLevel);
        const dataTotalCodewords = totalCodewords - ecTotalCodewords;
        const ecTotalBlocks = ECCode.getBlocksCount(version, errorCorrectionLevel);
        const blocksInGroup2 = totalCodewords % ecTotalBlocks;
        const blocksInGroup1 = ecTotalBlocks - blocksInGroup2;
        const totalCodewordsInGroup1 = Math.floor(totalCodewords / ecTotalBlocks);
        const dataCodewordsInGroup1 = Math.floor(dataTotalCodewords / ecTotalBlocks);
        const dataCodewordsInGroup2 = dataCodewordsInGroup1 + 1;
        const ecCount = totalCodewordsInGroup1 - dataCodewordsInGroup1;
        const rs = new ReedSolomonEncoder(ecCount);
        let offset = 0;
        const dcData = new Array(ecTotalBlocks);
        const ecData = new Array(ecTotalBlocks);
        let maxDataSize = 0;
        const buffer = new Uint8Array(bitBuffer.buffer);
        for (let b = 0; b < ecTotalBlocks; b++) {
          const dataSize = b < blocksInGroup1 ? dataCodewordsInGroup1 : dataCodewordsInGroup2;
          dcData[b] = buffer.slice(offset, offset + dataSize);
          ecData[b] = rs.encode(dcData[b]);
          offset += dataSize;
          maxDataSize = Math.max(maxDataSize, dataSize);
        }
        const data = new Uint8Array(totalCodewords);
        let index = 0;
        let i, r;
        for (i = 0; i < maxDataSize; i++) {
          for (r = 0; r < ecTotalBlocks; r++) {
            if (i < dcData[r].length) {
              data[index++] = dcData[r][i];
            }
          }
        }
        for (i = 0; i < ecCount; i++) {
          for (r = 0; r < ecTotalBlocks; r++) {
            data[index++] = ecData[r][i];
          }
        }
        return data;
      }
      function createSymbol(data, version, errorCorrectionLevel, maskPattern) {
        let segments;
        if (Array.isArray(data)) {
          segments = Segments.fromArray(data);
        } else if (typeof data === "string") {
          let estimatedVersion = version;
          if (!estimatedVersion) {
            const rawSegments = Segments.rawSplit(data);
            estimatedVersion = Version.getBestVersionForData(rawSegments, errorCorrectionLevel);
          }
          segments = Segments.fromString(data, estimatedVersion || 40);
        } else {
          throw new Error("Invalid data");
        }
        const bestVersion = Version.getBestVersionForData(segments, errorCorrectionLevel);
        if (!bestVersion) {
          throw new Error("The amount of data is too big to be stored in a QR Code");
        }
        if (!version) {
          version = bestVersion;
        } else if (version < bestVersion) {
          throw new Error(
            "\nThe chosen QR Code version cannot contain this amount of data.\nMinimum version required to store current data is: " + bestVersion + ".\n"
          );
        }
        const dataBits = createData(version, errorCorrectionLevel, segments);
        const moduleCount = Utils.getSymbolSize(version);
        const modules = new BitMatrix(moduleCount);
        setupFinderPattern(modules, version);
        setupTimingPattern(modules);
        setupAlignmentPattern(modules, version);
        setupFormatInfo(modules, errorCorrectionLevel, 0);
        if (version >= 7) {
          setupVersionInfo(modules, version);
        }
        setupData(modules, dataBits);
        if (isNaN(maskPattern)) {
          maskPattern = MaskPattern.getBestMask(
            modules,
            setupFormatInfo.bind(null, modules, errorCorrectionLevel)
          );
        }
        MaskPattern.applyMask(maskPattern, modules);
        setupFormatInfo(modules, errorCorrectionLevel, maskPattern);
        return {
          modules,
          version,
          errorCorrectionLevel,
          maskPattern,
          segments
        };
      }
      exports.create = function create(data, options) {
        if (typeof data === "undefined" || data === "") {
          throw new Error("No input text");
        }
        let errorCorrectionLevel = ECLevel.M;
        let version;
        let mask;
        if (typeof options !== "undefined") {
          errorCorrectionLevel = ECLevel.from(options.errorCorrectionLevel, ECLevel.M);
          version = Version.from(options.version);
          mask = MaskPattern.from(options.maskPattern);
          if (options.toSJISFunc) {
            Utils.setToSJISFunction(options.toSJISFunc);
          }
        }
        return createSymbol(data, version, errorCorrectionLevel, mask);
      };
    }
  });

  // node_modules/qrcode/lib/renderer/utils.js
  var require_utils2 = __commonJS({
    "node_modules/qrcode/lib/renderer/utils.js"(exports) {
      function hex2rgba(hex) {
        if (typeof hex === "number") {
          hex = hex.toString();
        }
        if (typeof hex !== "string") {
          throw new Error("Color should be defined as hex string");
        }
        let hexCode = hex.slice().replace("#", "").split("");
        if (hexCode.length < 3 || hexCode.length === 5 || hexCode.length > 8) {
          throw new Error("Invalid hex color: " + hex);
        }
        if (hexCode.length === 3 || hexCode.length === 4) {
          hexCode = Array.prototype.concat.apply([], hexCode.map(function(c) {
            return [c, c];
          }));
        }
        if (hexCode.length === 6) hexCode.push("F", "F");
        const hexValue = parseInt(hexCode.join(""), 16);
        return {
          r: hexValue >> 24 & 255,
          g: hexValue >> 16 & 255,
          b: hexValue >> 8 & 255,
          a: hexValue & 255,
          hex: "#" + hexCode.slice(0, 6).join("")
        };
      }
      exports.getOptions = function getOptions(options) {
        if (!options) options = {};
        if (!options.color) options.color = {};
        const margin = typeof options.margin === "undefined" || options.margin === null || options.margin < 0 ? 4 : options.margin;
        const width = options.width && options.width >= 21 ? options.width : void 0;
        const scale = options.scale || 4;
        return {
          width,
          scale: width ? 4 : scale,
          margin,
          color: {
            dark: hex2rgba(options.color.dark || "#000000ff"),
            light: hex2rgba(options.color.light || "#ffffffff")
          },
          type: options.type,
          rendererOpts: options.rendererOpts || {}
        };
      };
      exports.getScale = function getScale(qrSize, opts) {
        return opts.width && opts.width >= qrSize + opts.margin * 2 ? opts.width / (qrSize + opts.margin * 2) : opts.scale;
      };
      exports.getImageWidth = function getImageWidth(qrSize, opts) {
        const scale = exports.getScale(qrSize, opts);
        return Math.floor((qrSize + opts.margin * 2) * scale);
      };
      exports.qrToImageData = function qrToImageData(imgData, qr, opts) {
        const size = qr.modules.size;
        const data = qr.modules.data;
        const scale = exports.getScale(size, opts);
        const symbolSize = Math.floor((size + opts.margin * 2) * scale);
        const scaledMargin = opts.margin * scale;
        const palette = [opts.color.light, opts.color.dark];
        for (let i = 0; i < symbolSize; i++) {
          for (let j = 0; j < symbolSize; j++) {
            let posDst = (i * symbolSize + j) * 4;
            let pxColor = opts.color.light;
            if (i >= scaledMargin && j >= scaledMargin && i < symbolSize - scaledMargin && j < symbolSize - scaledMargin) {
              const iSrc = Math.floor((i - scaledMargin) / scale);
              const jSrc = Math.floor((j - scaledMargin) / scale);
              pxColor = palette[data[iSrc * size + jSrc] ? 1 : 0];
            }
            imgData[posDst++] = pxColor.r;
            imgData[posDst++] = pxColor.g;
            imgData[posDst++] = pxColor.b;
            imgData[posDst] = pxColor.a;
          }
        }
      };
    }
  });

  // node_modules/qrcode/lib/renderer/canvas.js
  var require_canvas = __commonJS({
    "node_modules/qrcode/lib/renderer/canvas.js"(exports) {
      var Utils = require_utils2();
      function clearCanvas(ctx, canvas, size) {
        ctx.clearRect(0, 0, canvas.width, canvas.height);
        if (!canvas.style) canvas.style = {};
        canvas.height = size;
        canvas.width = size;
        canvas.style.height = size + "px";
        canvas.style.width = size + "px";
      }
      function getCanvasElement() {
        try {
          return document.createElement("canvas");
        } catch (e) {
          throw new Error("You need to specify a canvas element");
        }
      }
      exports.render = function render(qrData, canvas, options) {
        let opts = options;
        let canvasEl = canvas;
        if (typeof opts === "undefined" && (!canvas || !canvas.getContext)) {
          opts = canvas;
          canvas = void 0;
        }
        if (!canvas) {
          canvasEl = getCanvasElement();
        }
        opts = Utils.getOptions(opts);
        const size = Utils.getImageWidth(qrData.modules.size, opts);
        const ctx = canvasEl.getContext("2d");
        const image = ctx.createImageData(size, size);
        Utils.qrToImageData(image.data, qrData, opts);
        clearCanvas(ctx, canvasEl, size);
        ctx.putImageData(image, 0, 0);
        return canvasEl;
      };
      exports.renderToDataURL = function renderToDataURL(qrData, canvas, options) {
        let opts = options;
        if (typeof opts === "undefined" && (!canvas || !canvas.getContext)) {
          opts = canvas;
          canvas = void 0;
        }
        if (!opts) opts = {};
        const canvasEl = exports.render(qrData, canvas, opts);
        const type = opts.type || "image/png";
        const rendererOpts = opts.rendererOpts || {};
        return canvasEl.toDataURL(type, rendererOpts.quality);
      };
    }
  });

  // node_modules/qrcode/lib/renderer/svg-tag.js
  var require_svg_tag = __commonJS({
    "node_modules/qrcode/lib/renderer/svg-tag.js"(exports) {
      var Utils = require_utils2();
      function getColorAttrib(color, attrib) {
        const alpha = color.a / 255;
        const str = attrib + '="' + color.hex + '"';
        return alpha < 1 ? str + " " + attrib + '-opacity="' + alpha.toFixed(2).slice(1) + '"' : str;
      }
      function svgCmd(cmd, x, y) {
        let str = cmd + x;
        if (typeof y !== "undefined") str += " " + y;
        return str;
      }
      function qrToPath(data, size, margin) {
        let path = "";
        let moveBy = 0;
        let newRow = false;
        let lineLength = 0;
        for (let i = 0; i < data.length; i++) {
          const col = Math.floor(i % size);
          const row = Math.floor(i / size);
          if (!col && !newRow) newRow = true;
          if (data[i]) {
            lineLength++;
            if (!(i > 0 && col > 0 && data[i - 1])) {
              path += newRow ? svgCmd("M", col + margin, 0.5 + row + margin) : svgCmd("m", moveBy, 0);
              moveBy = 0;
              newRow = false;
            }
            if (!(col + 1 < size && data[i + 1])) {
              path += svgCmd("h", lineLength);
              lineLength = 0;
            }
          } else {
            moveBy++;
          }
        }
        return path;
      }
      exports.render = function render(qrData, options, cb) {
        const opts = Utils.getOptions(options);
        const size = qrData.modules.size;
        const data = qrData.modules.data;
        const qrcodesize = size + opts.margin * 2;
        const bg = !opts.color.light.a ? "" : "<path " + getColorAttrib(opts.color.light, "fill") + ' d="M0 0h' + qrcodesize + "v" + qrcodesize + 'H0z"/>';
        const path = "<path " + getColorAttrib(opts.color.dark, "stroke") + ' d="' + qrToPath(data, size, opts.margin) + '"/>';
        const viewBox = 'viewBox="0 0 ' + qrcodesize + " " + qrcodesize + '"';
        const width = !opts.width ? "" : 'width="' + opts.width + '" height="' + opts.width + '" ';
        const svgTag = '<svg xmlns="http://www.w3.org/2000/svg" ' + width + viewBox + ' shape-rendering="crispEdges">' + bg + path + "</svg>\n";
        if (typeof cb === "function") {
          cb(null, svgTag);
        }
        return svgTag;
      };
    }
  });

  // node_modules/qrcode/lib/browser.js
  var require_browser = __commonJS({
    "node_modules/qrcode/lib/browser.js"(exports) {
      var canPromise = require_can_promise();
      var QRCode = require_qrcode();
      var CanvasRenderer = require_canvas();
      var SvgRenderer = require_svg_tag();
      function renderCanvas(renderFunc, canvas, text, opts, cb) {
        const args = [].slice.call(arguments, 1);
        const argsNum = args.length;
        const isLastArgCb = typeof args[argsNum - 1] === "function";
        if (!isLastArgCb && !canPromise()) {
          throw new Error("Callback required as last argument");
        }
        if (isLastArgCb) {
          if (argsNum < 2) {
            throw new Error("Too few arguments provided");
          }
          if (argsNum === 2) {
            cb = text;
            text = canvas;
            canvas = opts = void 0;
          } else if (argsNum === 3) {
            if (canvas.getContext && typeof cb === "undefined") {
              cb = opts;
              opts = void 0;
            } else {
              cb = opts;
              opts = text;
              text = canvas;
              canvas = void 0;
            }
          }
        } else {
          if (argsNum < 1) {
            throw new Error("Too few arguments provided");
          }
          if (argsNum === 1) {
            text = canvas;
            canvas = opts = void 0;
          } else if (argsNum === 2 && !canvas.getContext) {
            opts = text;
            text = canvas;
            canvas = void 0;
          }
          return new Promise(function(resolve, reject) {
            try {
              const data = QRCode.create(text, opts);
              resolve(renderFunc(data, canvas, opts));
            } catch (e) {
              reject(e);
            }
          });
        }
        try {
          const data = QRCode.create(text, opts);
          cb(null, renderFunc(data, canvas, opts));
        } catch (e) {
          cb(e);
        }
      }
      exports.create = QRCode.create;
      exports.toCanvas = renderCanvas.bind(null, CanvasRenderer.render);
      exports.toDataURL = renderCanvas.bind(null, CanvasRenderer.renderToDataURL);
      exports.toString = renderCanvas.bind(null, function(data, _, opts) {
        return SvgRenderer.render(data, opts);
      });
    }
  });

  // src/shared/bytes.js
  var require_bytes = __commonJS({
    "src/shared/bytes.js"(exports, module) {
      "use strict";
      var NodeBuffer = typeof Buffer === "function" ? Buffer : null;
      var encoder = new TextEncoder();
      var decoder = new TextDecoder();
      function wrap(u8) {
        if (!NodeBuffer || NodeBuffer.isBuffer(u8)) return u8;
        return NodeBuffer.from(u8.buffer, u8.byteOffset, u8.byteLength);
      }
      function alloc(n) {
        return wrap(new Uint8Array(n));
      }
      function copy(bytes) {
        return wrap(new Uint8Array(bytes));
      }
      function concat(list) {
        let n = 0;
        for (const b of list) n += b.length;
        const out = new Uint8Array(n);
        let offset = 0;
        for (const b of list) {
          out.set(b, offset);
          offset += b.length;
        }
        return wrap(out);
      }
      function utf8(text2) {
        return wrap(encoder.encode(String(text2)));
      }
      function text(bytes) {
        return decoder.decode(bytes);
      }
      function hex(bytes) {
        let s = "";
        for (const b of bytes) s += b.toString(16).padStart(2, "0");
        return s;
      }
      function fromHex(s) {
        const str = String(s);
        if (str.length % 2 || /[^0-9a-f]/i.test(str)) throw new Error("Ungültiges Hex");
        const out = new Uint8Array(str.length / 2);
        for (let i = 0; i < out.length; i++) out[i] = parseInt(str.slice(i * 2, i * 2 + 2), 16);
        return wrap(out);
      }
      var B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
      var B64_INDEX = new Int16Array(128).fill(-1);
      for (let i = 0; i < B64.length; i++) B64_INDEX[B64.charCodeAt(i)] = i;
      function base64(data) {
        if (NodeBuffer) return wrap(data).toString("base64");
        let binary = "";
        for (let i = 0; i < data.length; i += 32768) binary += String.fromCharCode.apply(null, data.subarray(i, i + 32768));
        return btoa(binary);
      }
      function fromBase64(s) {
        const clean3 = String(s).replace(/-/g, "+").replace(/_/g, "/").replace(/=+$/, "");
        if (/[^A-Za-z0-9+/]/.test(clean3) || clean3.length % 4 === 1) throw new Error("Ungültiges Base64");
        if (NodeBuffer) return NodeBuffer.from(clean3, "base64");
        const out = new Uint8Array(Math.floor(clean3.length * 3 / 4));
        let bits = 0;
        let value = 0;
        let j = 0;
        for (let i = 0; i < clean3.length; i++) {
          value = (value << 6 | B64_INDEX[clean3.charCodeAt(i)]) & 16777215;
          bits += 6;
          if (bits >= 8) {
            bits -= 8;
            out[j++] = value >> bits & 255;
          }
        }
        return out;
      }
      function base64url(bytes) {
        return base64(bytes).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
      }
      function equal(a, b) {
        if (!a || !b || a.length !== b.length) return false;
        let diff = 0;
        for (let i = 0; i < a.length; i++) diff |= a[i] ^ b[i];
        return diff === 0;
      }
      function random(n) {
        const out = new Uint8Array(n);
        globalThis.crypto.getRandomValues(out);
        return wrap(out);
      }
      function readU16(bytes, offset = 0) {
        return bytes[offset] << 8 | bytes[offset + 1];
      }
      module.exports = { wrap, alloc, copy, concat, utf8, text, hex, fromHex, base64, fromBase64, base64url, equal, random, readU16 };
    }
  });

  // src/shared/emitter.js
  var require_emitter = __commonJS({
    "src/shared/emitter.js"(exports, module) {
      "use strict";
      var Emitter = class {
        constructor() {
          this.listeners_ = /* @__PURE__ */ new Map();
        }
        on(event, fn) {
          if (!this.listeners_.has(event)) this.listeners_.set(event, []);
          this.listeners_.get(event).push(fn);
          return this;
        }
        addListener(event, fn) {
          return this.on(event, fn);
        }
        once(event, fn) {
          const wrapper = (...args) => {
            this.off(event, wrapper);
            fn.apply(this, args);
          };
          wrapper.original = fn;
          return this.on(event, wrapper);
        }
        off(event, fn) {
          const list = this.listeners_.get(event);
          if (!list) return this;
          const i = list.findIndex((l) => l === fn || l.original === fn);
          if (i >= 0) list.splice(i, 1);
          if (!list.length) this.listeners_.delete(event);
          return this;
        }
        removeListener(event, fn) {
          return this.off(event, fn);
        }
        removeAllListeners(event) {
          if (event === void 0) this.listeners_.clear();
          else this.listeners_.delete(event);
          return this;
        }
        listenerCount(event) {
          return this.listeners_.get(event)?.length || 0;
        }
        emit(event, ...args) {
          const list = this.listeners_.get(event);
          if (!list) return false;
          for (const fn of [...list]) fn.apply(this, args);
          return true;
        }
      };
      module.exports = { Emitter };
    }
  });

  // node_modules/@noble/hashes/_u64.js
  function fromBig(n, le = false) {
    if (le)
      return { h: Number(n & U32_MASK64), l: Number(n >> _32n & U32_MASK64) };
    return { h: Number(n >> _32n & U32_MASK64) | 0, l: Number(n & U32_MASK64) | 0 };
  }
  function split(lst, le = false) {
    const len = lst.length;
    let Ah = new Uint32Array(len);
    let Al = new Uint32Array(len);
    for (let i = 0; i < len; i++) {
      const { h, l } = fromBig(lst[i], le);
      [Ah[i], Al[i]] = [h, l];
    }
    return [Ah, Al];
  }
  function setU64FromNum(view, byteOffset, n, isLE2) {
    const h = fromNumH(n);
    const l = fromNumL(n);
    view.setUint32(byteOffset, isLE2 ? l : h, isLE2);
    view.setUint32(byteOffset + 4, isLE2 ? h : l, isLE2);
  }
  function add(Ah, Al, Bh, Bl) {
    const l = (Al >>> 0) + (Bl >>> 0);
    return { h: Ah + Bh + (l / 2 ** 32 | 0) | 0, l: l | 0 };
  }
  var U32_MASK64, _32n, fromNumH, fromNumL, shrSH, shrSL, rotrSH, rotrSL, rotrBH, rotrBL, add3L, add3H, add4L, add4H, add5L, add5H;
  var init_u64 = __esm({
    "node_modules/@noble/hashes/_u64.js"() {
      U32_MASK64 = /* @__PURE__ */ (() => BigInt(2 ** 32 - 1))();
      _32n = /* @__PURE__ */ BigInt(32);
      fromNumH = (n) => n / 2 ** 32 | 0;
      fromNumL = (n) => n >>> 0;
      shrSH = (h, _l, s) => h >>> s;
      shrSL = (h, l, s) => h << 32 - s | l >>> s;
      rotrSH = (h, l, s) => h >>> s | l << 32 - s;
      rotrSL = (h, l, s) => h << 32 - s | l >>> s;
      rotrBH = (h, l, s) => h << 64 - s | l >>> s - 32;
      rotrBL = (h, l, s) => h >>> s - 32 | l << 64 - s;
      add3L = (Al, Bl, Cl) => (Al >>> 0) + (Bl >>> 0) + (Cl >>> 0);
      add3H = (low, Ah, Bh, Ch) => Ah + Bh + Ch + (low / 2 ** 32 | 0) | 0;
      add4L = (Al, Bl, Cl, Dl) => (Al >>> 0) + (Bl >>> 0) + (Cl >>> 0) + (Dl >>> 0);
      add4H = (low, Ah, Bh, Ch, Dh) => Ah + Bh + Ch + Dh + (low / 2 ** 32 | 0) | 0;
      add5L = (Al, Bl, Cl, Dl, El) => (Al >>> 0) + (Bl >>> 0) + (Cl >>> 0) + (Dl >>> 0) + (El >>> 0);
      add5H = (low, Ah, Bh, Ch, Dh, Eh) => Ah + Bh + Ch + Dh + Eh + (low / 2 ** 32 | 0) | 0;
    }
  });

  // node_modules/@noble/hashes/utils.js
  function isBytes(a) {
    return a instanceof Uint8Array || ArrayBuffer.isView(a) && a.constructor.name === "Uint8Array" && "BYTES_PER_ELEMENT" in a && a.BYTES_PER_ELEMENT === 1;
  }
  function anumber(n, title = "") {
    if (typeof n !== "number")
      throw new TypeError(atitle(title) + "expected number, got " + typeof n);
    if (!Number.isSafeInteger(n) || n < 0)
      throw new RangeError(atitle(title) + "expected integer >= 0, got " + n);
    return n;
  }
  function abytes(value, length, title = "") {
    if (isBytes(value) && (length === void 0 || value.length === length))
      return value;
    if (length !== void 0)
      anumber(length, "length");
    const bytes = isBytes(value);
    const ofLen = length !== void 0 ? ` of length ${length}` : "";
    const got = bytes ? `length=${value.length}` : `type=${typeof value}`;
    const message = atitle(title) + "expected Uint8Array" + ofLen + ", got " + got;
    if (!bytes)
      throw new TypeError(message);
    throw new RangeError(message);
  }
  function ahash(h) {
    if (typeof h !== "function" || typeof h.create !== "function")
      throw new TypeError("expected hash wrapped by utils.createHasher");
    anumber(h.outputLen);
    anumber(h.blockLen);
    if (h.outputLen < 1 || h.blockLen < 1)
      throw new Error("hash blockLen / outputLen must be >= 1");
  }
  function aexists(instance, checkFinished = true) {
    if (instance.destroyed)
      throw new Error("hash was destroyed");
    if (checkFinished && instance.finished)
      throw new Error("digest() was already called");
  }
  function aoutput(out, instance) {
    abytes(out, void 0, "output");
    const min = instance.outputLen;
    if (!(out.length >= min)) {
      throw new RangeError('"output" expected length >= ' + min);
    }
  }
  function clean(...arrays) {
    for (let i = 0; i < arrays.length; i++) {
      arrays[i].fill(0);
    }
  }
  function createView(arr) {
    return new DataView(arr.buffer, arr.byteOffset, arr.byteLength);
  }
  function rotr(word, shift) {
    return word << 32 - shift | word >>> shift;
  }
  function bytesToHex(bytes) {
    abytes(bytes);
    if (hasHexBuiltin)
      return bytes.toHex();
    let hex = "";
    for (let i = 0; i < bytes.length; i++) {
      hex += hexes[bytes[i]];
    }
    return hex;
  }
  function asciiToBase16(ch) {
    return ch >= 48 && ch <= 57 ? ch - 48 : ch >= 65 && ch <= 70 ? ch - (65 - 10) : ch >= 97 && ch <= 102 ? ch - (97 - 10) : void 0;
  }
  function hexToBytes(hex) {
    if (typeof hex !== "string")
      throw new TypeError("hex string expected, got " + typeof hex);
    if (hasHexBuiltin) {
      try {
        return Uint8Array.fromHex(hex);
      } catch (error) {
        if (error instanceof SyntaxError)
          throw new RangeError(error.message);
        throw error;
      }
    }
    const hl = hex.length;
    const al = hl / 2;
    if (hl % 2)
      throw new RangeError("hex string expected, got unpadded hex of length " + hl);
    const array = new Uint8Array(al);
    for (let ai = 0, hi = 0; ai < al; ai++, hi += 2) {
      const n1 = asciiToBase16(hex.charCodeAt(hi));
      const n2 = asciiToBase16(hex.charCodeAt(hi + 1));
      if (n1 === void 0 || n2 === void 0) {
        const char = hex[hi] + hex[hi + 1];
        throw new RangeError('hex string expected, got non-hex character "' + char + '" at index ' + hi);
      }
      array[ai] = n1 * 16 + n2;
    }
    return array;
  }
  function utf8ToBytes(str) {
    if (typeof str !== "string")
      throw new TypeError("string expected");
    const encoded = new TextEncoder().encode(str);
    try {
      return new Uint8Array(encoded);
    } finally {
      clean(encoded);
    }
  }
  function concatBytes(...arrays) {
    let sum = 0;
    for (let i = 0; i < arrays.length; i++) {
      const a = arrays[i];
      abytes(a);
      sum += a.length;
    }
    const res = new Uint8Array(sum);
    for (let i = 0, pad = 0; i < arrays.length; i++) {
      const a = arrays[i];
      res.set(a, pad);
      pad += a.length;
    }
    return res;
  }
  function checkOpts(defaults, opts, title = "opts") {
    aopts(defaults, "defaults");
    if (opts !== void 0)
      aopts(opts, title);
    const merged = Object.assign(/* @__PURE__ */ Object.create(null), defaults, opts);
    return merged;
  }
  function createHasher(hashCons, info = {}) {
    if (typeof hashCons !== "function")
      throw new TypeError('"hashCons" expected function, got type=' + typeof hashCons);
    info = checkOpts({}, info, "info");
    const hashC = (msg, opts) => hashCons(opts).update(msg).digest();
    const tmp = hashCons(void 0);
    hashC.outputLen = tmp.outputLen;
    hashC.blockLen = tmp.blockLen;
    hashC.canXOF = tmp.canXOF;
    hashC.create = (opts) => hashCons(opts);
    Object.assign(hashC, info);
    return Object.freeze(hashC);
  }
  function randomBytes(bytesLength = 32) {
    anumber(bytesLength, "bytesLength");
    const cr = typeof globalThis === "object" ? globalThis.crypto : null;
    if (typeof cr?.getRandomValues !== "function")
      throw new Error("crypto.getRandomValues must be defined");
    if (bytesLength > 65536)
      throw new RangeError(`"bytesLength" expected <= 65536, got ${bytesLength}`);
    return cr.getRandomValues(new Uint8Array(bytesLength));
  }
  var atitle, aobject, aopts, hasHexBuiltin, hexes, oidNist;
  var init_utils = __esm({
    "node_modules/@noble/hashes/utils.js"() {
      atitle = (title) => title ? `"${title}" ` : "";
      aobject = (value, label) => {
        if (value === null || typeof value !== "object" || Array.isArray(value))
          throw new TypeError((label === "object" ? "" : `"${label}" `) + "expected object, got type=" + typeof value);
      };
      aopts = (value, label) => {
        aobject(value, label);
        const proto = Object.getPrototypeOf(value);
        if (proto !== Object.prototype && proto !== null)
          throw new TypeError(`"${label}" expected plain object`);
        if (Object.hasOwn(value, "__proto__"))
          throw new TypeError(`"${label}.__proto__" is not allowed`);
      };
      hasHexBuiltin = /* @__PURE__ */ (() => (
        // @ts-ignore
        typeof Uint8Array.from([]).toHex === "function" && typeof Uint8Array.fromHex === "function"
      ))();
      hexes = /* @__PURE__ */ Array.from({ length: 256 }, (_, i) => i.toString(16).padStart(2, "0"));
      oidNist = (suffix) => ({
        // Current NIST hashAlgs suffixes used here fit in one DER subidentifier octet.
        // Larger suffix values would need base-128 OID encoding and a different length byte.
        oid: Uint8Array.from([6, 9, 96, 134, 72, 1, 101, 3, 4, 2, suffix])
      });
    }
  });

  // node_modules/@noble/hashes/_md.js
  function Chi(a, b, c) {
    return a & b ^ ~a & c;
  }
  function Maj(a, b, c) {
    return a & b ^ a & c ^ b & c;
  }
  var HashMD, SHA256_IV, SHA224_IV, SHA384_IV, SHA512_IV;
  var init_md = __esm({
    "node_modules/@noble/hashes/_md.js"() {
      init_u64();
      init_utils();
      HashMD = class {
        blockLen;
        outputLen;
        canXOF = false;
        padOffset;
        isLE;
        // For partial updates less than block size
        buffer;
        view;
        finished = false;
        length = 0;
        pos = 0;
        destroyed = false;
        constructor(blockLen, outputLen, padOffset, isLE2) {
          this.blockLen = blockLen;
          this.outputLen = outputLen;
          this.padOffset = padOffset;
          this.isLE = isLE2;
          this.buffer = new Uint8Array(blockLen);
          this.view = createView(this.buffer);
        }
        update(data) {
          aexists(this);
          abytes(data);
          const { view, buffer, blockLen } = this;
          const len = data.length;
          let processed = false;
          for (let pos = 0; pos < len; ) {
            const take = Math.min(blockLen - this.pos, len - pos);
            if (take === blockLen) {
              const dataView = createView(data);
              for (; blockLen <= len - pos; pos += blockLen)
                this.process(dataView, pos);
              processed = true;
              continue;
            }
            buffer.set(pos === 0 && take === len ? data : data.subarray(pos, pos + take), this.pos);
            this.pos += take;
            pos += take;
            if (this.pos === blockLen) {
              this.process(view, 0);
              this.pos = 0;
              processed = true;
            }
          }
          this.length += data.length;
          if (processed)
            this.roundClean();
          return this;
        }
        digestInto(out) {
          aexists(this);
          aoutput(out, this);
          this.finished = true;
          const { buffer, view, blockLen, isLE: isLE2 } = this;
          let { pos } = this;
          buffer[pos++] = 128;
          buffer.fill(0, pos);
          if (this.padOffset > blockLen - pos) {
            this.process(view, 0);
            buffer.fill(0);
          }
          setU64FromNum(view, blockLen - 8, this.length * 8, isLE2);
          this.process(view, 0);
          this.roundClean();
          const oview = out === buffer ? view : createView(out);
          const len = this.outputLen;
          const outLen = len / 4;
          const state = this.get();
          if (len % 4 || outLen > state.length)
            throw new Error("invalid outputLen");
          for (let i = 0; i < outLen; i++)
            oview.setUint32(4 * i, state[i], isLE2);
        }
        digest() {
          const { buffer, outputLen } = this;
          this.digestInto(buffer);
          const res = buffer.slice(0, outputLen);
          this.destroy();
          return res;
        }
        _cloneIntoMeta(to) {
          const { buffer, length, finished, destroyed, pos } = this;
          to.destroyed = destroyed;
          to.finished = finished;
          to.length = length;
          to.pos = pos;
          if (pos)
            to.buffer.set(buffer);
          return to;
        }
        clone() {
          return this._cloneInto();
        }
      };
      SHA256_IV = /* @__PURE__ */ Uint32Array.from([
        1779033703,
        3144134277,
        1013904242,
        2773480762,
        1359893119,
        2600822924,
        528734635,
        1541459225
      ]);
      SHA224_IV = /* @__PURE__ */ Uint32Array.from([
        3238371032,
        914150663,
        812702999,
        4144912697,
        4290775857,
        1750603025,
        1694076839,
        3204075428
      ]);
      SHA384_IV = /* @__PURE__ */ Uint32Array.from([
        3418070365,
        3238371032,
        1654270250,
        914150663,
        2438529370,
        812702999,
        355462360,
        4144912697,
        1731405415,
        4290775857,
        2394180231,
        1750603025,
        3675008525,
        1694076839,
        1203062813,
        3204075428
      ]);
      SHA512_IV = /* @__PURE__ */ Uint32Array.from([
        1779033703,
        4089235720,
        3144134277,
        2227873595,
        1013904242,
        4271175723,
        2773480762,
        1595750129,
        1359893119,
        2917565137,
        2600822924,
        725511199,
        528734635,
        4215389547,
        1541459225,
        327033209
      ]);
    }
  });

  // node_modules/@noble/hashes/sha2.js
  var sha2_exports = {};
  __export(sha2_exports, {
    _SHA224: () => _SHA224,
    _SHA256: () => _SHA256,
    _SHA384: () => _SHA384,
    _SHA512: () => _SHA512,
    _SHA512_224: () => _SHA512_224,
    _SHA512_256: () => _SHA512_256,
    sha224: () => sha224,
    sha256: () => sha256,
    sha384: () => sha384,
    sha512: () => sha512,
    sha512_224: () => sha512_224,
    sha512_256: () => sha512_256
  });
  var SHA256_K, SHA256_W, SHA2_32B, _SHA256, _SHA224, K512, SHA512_Kh, SHA512_Kl, SHA512_W_H, SHA512_W_L, SHA2_64B, _SHA512, _SHA384, T224_IV, T256_IV, _SHA512_224, _SHA512_256, sha256, sha224, sha512, sha384, sha512_256, sha512_224;
  var init_sha2 = __esm({
    "node_modules/@noble/hashes/sha2.js"() {
      init_md();
      init_u64();
      init_utils();
      SHA256_K = /* @__PURE__ */ Uint32Array.from([
        1116352408,
        1899447441,
        3049323471,
        3921009573,
        961987163,
        1508970993,
        2453635748,
        2870763221,
        3624381080,
        310598401,
        607225278,
        1426881987,
        1925078388,
        2162078206,
        2614888103,
        3248222580,
        3835390401,
        4022224774,
        264347078,
        604807628,
        770255983,
        1249150122,
        1555081692,
        1996064986,
        2554220882,
        2821834349,
        2952996808,
        3210313671,
        3336571891,
        3584528711,
        113926993,
        338241895,
        666307205,
        773529912,
        1294757372,
        1396182291,
        1695183700,
        1986661051,
        2177026350,
        2456956037,
        2730485921,
        2820302411,
        3259730800,
        3345764771,
        3516065817,
        3600352804,
        4094571909,
        275423344,
        430227734,
        506948616,
        659060556,
        883997877,
        958139571,
        1322822218,
        1537002063,
        1747873779,
        1955562222,
        2024104815,
        2227730452,
        2361852424,
        2428436474,
        2756734187,
        3204031479,
        3329325298
      ]);
      SHA256_W = /* @__PURE__ */ new Uint32Array(64);
      SHA2_32B = class extends HashMD {
        // We cannot use array here since array allows indexing by variable
        // which means optimizer/compiler cannot use registers.
        // Numeric initializers matter: starting the fields as `undefined` changes
        // V8's field representation and makes sha256 3x slower (measured).
        A = 0;
        B = 0;
        C = 0;
        D = 0;
        E = 0;
        F = 0;
        G = 0;
        H = 0;
        constructor(outputLen, IV) {
          super(64, outputLen, 8, false);
          this.A = IV[0] | 0;
          this.B = IV[1] | 0;
          this.C = IV[2] | 0;
          this.D = IV[3] | 0;
          this.E = IV[4] | 0;
          this.F = IV[5] | 0;
          this.G = IV[6] | 0;
          this.H = IV[7] | 0;
        }
        get() {
          const { A, B, C, D, E, F, G, H } = this;
          return [A, B, C, D, E, F, G, H];
        }
        // prettier-ignore
        set(A, B, C, D, E, F, G, H) {
          this.A = A | 0;
          this.B = B | 0;
          this.C = C | 0;
          this.D = D | 0;
          this.E = E | 0;
          this.F = F | 0;
          this.G = G | 0;
          this.H = H | 0;
        }
        _cloneInto(to) {
          (to ||= new this.constructor()).set(...this.get());
          return this._cloneIntoMeta(to);
        }
        process(view, offset) {
          for (let i = 0; i < 16; i++, offset += 4)
            SHA256_W[i] = view.getUint32(offset, false);
          for (let i = 16; i < 64; i++) {
            const W15 = SHA256_W[i - 15];
            const W2 = SHA256_W[i - 2];
            const s0 = rotr(W15, 7) ^ rotr(W15, 18) ^ W15 >>> 3;
            const s1 = rotr(W2, 17) ^ rotr(W2, 19) ^ W2 >>> 10;
            SHA256_W[i] = s1 + SHA256_W[i - 7] + s0 + SHA256_W[i - 16] | 0;
          }
          let { A, B, C, D, E, F, G, H } = this;
          for (let i = 0; i < 64; i++) {
            const sigma1 = rotr(E, 6) ^ rotr(E, 11) ^ rotr(E, 25);
            const T1 = H + sigma1 + Chi(E, F, G) + SHA256_K[i] + SHA256_W[i] | 0;
            const sigma0 = rotr(A, 2) ^ rotr(A, 13) ^ rotr(A, 22);
            const T2 = sigma0 + Maj(A, B, C) | 0;
            H = G;
            G = F;
            F = E;
            E = D + T1 | 0;
            D = C;
            C = B;
            B = A;
            A = T1 + T2 | 0;
          }
          A = A + this.A | 0;
          B = B + this.B | 0;
          C = C + this.C | 0;
          D = D + this.D | 0;
          E = E + this.E | 0;
          F = F + this.F | 0;
          G = G + this.G | 0;
          H = H + this.H | 0;
          this.set(A, B, C, D, E, F, G, H);
        }
        roundClean() {
          clean(SHA256_W);
        }
        destroy() {
          this.destroyed = true;
          this.set(0, 0, 0, 0, 0, 0, 0, 0);
          clean(this.buffer);
        }
      };
      _SHA256 = class extends SHA2_32B {
        constructor() {
          super(32, SHA256_IV);
        }
      };
      _SHA224 = class extends SHA2_32B {
        constructor() {
          super(28, SHA224_IV);
        }
      };
      K512 = /* @__PURE__ */ (() => split([
        "0x428a2f98d728ae22",
        "0x7137449123ef65cd",
        "0xb5c0fbcfec4d3b2f",
        "0xe9b5dba58189dbbc",
        "0x3956c25bf348b538",
        "0x59f111f1b605d019",
        "0x923f82a4af194f9b",
        "0xab1c5ed5da6d8118",
        "0xd807aa98a3030242",
        "0x12835b0145706fbe",
        "0x243185be4ee4b28c",
        "0x550c7dc3d5ffb4e2",
        "0x72be5d74f27b896f",
        "0x80deb1fe3b1696b1",
        "0x9bdc06a725c71235",
        "0xc19bf174cf692694",
        "0xe49b69c19ef14ad2",
        "0xefbe4786384f25e3",
        "0x0fc19dc68b8cd5b5",
        "0x240ca1cc77ac9c65",
        "0x2de92c6f592b0275",
        "0x4a7484aa6ea6e483",
        "0x5cb0a9dcbd41fbd4",
        "0x76f988da831153b5",
        "0x983e5152ee66dfab",
        "0xa831c66d2db43210",
        "0xb00327c898fb213f",
        "0xbf597fc7beef0ee4",
        "0xc6e00bf33da88fc2",
        "0xd5a79147930aa725",
        "0x06ca6351e003826f",
        "0x142929670a0e6e70",
        "0x27b70a8546d22ffc",
        "0x2e1b21385c26c926",
        "0x4d2c6dfc5ac42aed",
        "0x53380d139d95b3df",
        "0x650a73548baf63de",
        "0x766a0abb3c77b2a8",
        "0x81c2c92e47edaee6",
        "0x92722c851482353b",
        "0xa2bfe8a14cf10364",
        "0xa81a664bbc423001",
        "0xc24b8b70d0f89791",
        "0xc76c51a30654be30",
        "0xd192e819d6ef5218",
        "0xd69906245565a910",
        "0xf40e35855771202a",
        "0x106aa07032bbd1b8",
        "0x19a4c116b8d2d0c8",
        "0x1e376c085141ab53",
        "0x2748774cdf8eeb99",
        "0x34b0bcb5e19b48a8",
        "0x391c0cb3c5c95a63",
        "0x4ed8aa4ae3418acb",
        "0x5b9cca4f7763e373",
        "0x682e6ff3d6b2b8a3",
        "0x748f82ee5defb2fc",
        "0x78a5636f43172f60",
        "0x84c87814a1f0ab72",
        "0x8cc702081a6439ec",
        "0x90befffa23631e28",
        "0xa4506cebde82bde9",
        "0xbef9a3f7b2c67915",
        "0xc67178f2e372532b",
        "0xca273eceea26619c",
        "0xd186b8c721c0c207",
        "0xeada7dd6cde0eb1e",
        "0xf57d4f7fee6ed178",
        "0x06f067aa72176fba",
        "0x0a637dc5a2c898a6",
        "0x113f9804bef90dae",
        "0x1b710b35131c471b",
        "0x28db77f523047d84",
        "0x32caab7b40c72493",
        "0x3c9ebe0a15c9bebc",
        "0x431d67c49c100d4c",
        "0x4cc5d4becb3e42b6",
        "0x597f299cfc657e2a",
        "0x5fcb6fab3ad6faec",
        "0x6c44198c4a475817"
      ].map((n) => BigInt(n))))();
      SHA512_Kh = /* @__PURE__ */ (() => K512[0])();
      SHA512_Kl = /* @__PURE__ */ (() => K512[1])();
      SHA512_W_H = /* @__PURE__ */ new Uint32Array(80);
      SHA512_W_L = /* @__PURE__ */ new Uint32Array(80);
      SHA2_64B = class extends HashMD {
        // We cannot use array here since array allows indexing by variable
        // which means optimizer/compiler cannot use registers.
        // h -- high 32 bits, l -- low 32 bits
        // Numeric initializers matter: starting the fields as `undefined` changes
        // V8's field representation and slows hashing down (measured on sha256).
        Ah = 0;
        Al = 0;
        Bh = 0;
        Bl = 0;
        Ch = 0;
        Cl = 0;
        Dh = 0;
        Dl = 0;
        Eh = 0;
        El = 0;
        Fh = 0;
        Fl = 0;
        Gh = 0;
        Gl = 0;
        Hh = 0;
        Hl = 0;
        constructor(outputLen, IV) {
          super(128, outputLen, 16, false);
          this.Ah = IV[0] | 0;
          this.Al = IV[1] | 0;
          this.Bh = IV[2] | 0;
          this.Bl = IV[3] | 0;
          this.Ch = IV[4] | 0;
          this.Cl = IV[5] | 0;
          this.Dh = IV[6] | 0;
          this.Dl = IV[7] | 0;
          this.Eh = IV[8] | 0;
          this.El = IV[9] | 0;
          this.Fh = IV[10] | 0;
          this.Fl = IV[11] | 0;
          this.Gh = IV[12] | 0;
          this.Gl = IV[13] | 0;
          this.Hh = IV[14] | 0;
          this.Hl = IV[15] | 0;
        }
        // prettier-ignore
        get() {
          const { Ah, Al, Bh, Bl, Ch, Cl, Dh, Dl, Eh, El, Fh, Fl, Gh, Gl, Hh, Hl } = this;
          return [Ah, Al, Bh, Bl, Ch, Cl, Dh, Dl, Eh, El, Fh, Fl, Gh, Gl, Hh, Hl];
        }
        // prettier-ignore
        set(Ah, Al, Bh, Bl, Ch, Cl, Dh, Dl, Eh, El, Fh, Fl, Gh, Gl, Hh, Hl) {
          this.Ah = Ah | 0;
          this.Al = Al | 0;
          this.Bh = Bh | 0;
          this.Bl = Bl | 0;
          this.Ch = Ch | 0;
          this.Cl = Cl | 0;
          this.Dh = Dh | 0;
          this.Dl = Dl | 0;
          this.Eh = Eh | 0;
          this.El = El | 0;
          this.Fh = Fh | 0;
          this.Fl = Fl | 0;
          this.Gh = Gh | 0;
          this.Gl = Gl | 0;
          this.Hh = Hh | 0;
          this.Hl = Hl | 0;
        }
        _cloneInto(to) {
          (to ||= new this.constructor()).set(...this.get());
          return this._cloneIntoMeta(to);
        }
        process(view, offset) {
          for (let i = 0; i < 16; i++, offset += 4) {
            SHA512_W_H[i] = view.getUint32(offset);
            SHA512_W_L[i] = view.getUint32(offset += 4);
          }
          for (let i = 16; i < 80; i++) {
            const W15h = SHA512_W_H[i - 15] | 0;
            const W15l = SHA512_W_L[i - 15] | 0;
            const s0h = rotrSH(W15h, W15l, 1) ^ rotrSH(W15h, W15l, 8) ^ shrSH(W15h, W15l, 7);
            const s0l = rotrSL(W15h, W15l, 1) ^ rotrSL(W15h, W15l, 8) ^ shrSL(W15h, W15l, 7);
            const W2h = SHA512_W_H[i - 2] | 0;
            const W2l = SHA512_W_L[i - 2] | 0;
            const s1h = rotrSH(W2h, W2l, 19) ^ rotrBH(W2h, W2l, 61) ^ shrSH(W2h, W2l, 6);
            const s1l = rotrSL(W2h, W2l, 19) ^ rotrBL(W2h, W2l, 61) ^ shrSL(W2h, W2l, 6);
            const SUMl = add4L(s0l, s1l, SHA512_W_L[i - 7], SHA512_W_L[i - 16]);
            const SUMh = add4H(SUMl, s0h, s1h, SHA512_W_H[i - 7], SHA512_W_H[i - 16]);
            SHA512_W_H[i] = SUMh | 0;
            SHA512_W_L[i] = SUMl | 0;
          }
          let { Ah, Al, Bh, Bl, Ch, Cl, Dh, Dl, Eh, El, Fh, Fl, Gh, Gl, Hh, Hl } = this;
          for (let i = 0; i < 80; i++) {
            const sigma1h = rotrSH(Eh, El, 14) ^ rotrSH(Eh, El, 18) ^ rotrBH(Eh, El, 41);
            const sigma1l = rotrSL(Eh, El, 14) ^ rotrSL(Eh, El, 18) ^ rotrBL(Eh, El, 41);
            const CHIh = Eh & Fh ^ ~Eh & Gh;
            const CHIl = El & Fl ^ ~El & Gl;
            const T1ll = add5L(Hl, sigma1l, CHIl, SHA512_Kl[i], SHA512_W_L[i]);
            const T1h = add5H(T1ll, Hh, sigma1h, CHIh, SHA512_Kh[i], SHA512_W_H[i]);
            const T1l = T1ll | 0;
            const sigma0h = rotrSH(Ah, Al, 28) ^ rotrBH(Ah, Al, 34) ^ rotrBH(Ah, Al, 39);
            const sigma0l = rotrSL(Ah, Al, 28) ^ rotrBL(Ah, Al, 34) ^ rotrBL(Ah, Al, 39);
            const MAJh = Ah & Bh ^ Ah & Ch ^ Bh & Ch;
            const MAJl = Al & Bl ^ Al & Cl ^ Bl & Cl;
            Hh = Gh | 0;
            Hl = Gl | 0;
            Gh = Fh | 0;
            Gl = Fl | 0;
            Fh = Eh | 0;
            Fl = El | 0;
            ({ h: Eh, l: El } = add(Dh | 0, Dl | 0, T1h | 0, T1l | 0));
            Dh = Ch | 0;
            Dl = Cl | 0;
            Ch = Bh | 0;
            Cl = Bl | 0;
            Bh = Ah | 0;
            Bl = Al | 0;
            const All = add3L(T1l, sigma0l, MAJl);
            Ah = add3H(All, T1h, sigma0h, MAJh);
            Al = All | 0;
          }
          ({ h: Ah, l: Al } = add(this.Ah | 0, this.Al | 0, Ah | 0, Al | 0));
          ({ h: Bh, l: Bl } = add(this.Bh | 0, this.Bl | 0, Bh | 0, Bl | 0));
          ({ h: Ch, l: Cl } = add(this.Ch | 0, this.Cl | 0, Ch | 0, Cl | 0));
          ({ h: Dh, l: Dl } = add(this.Dh | 0, this.Dl | 0, Dh | 0, Dl | 0));
          ({ h: Eh, l: El } = add(this.Eh | 0, this.El | 0, Eh | 0, El | 0));
          ({ h: Fh, l: Fl } = add(this.Fh | 0, this.Fl | 0, Fh | 0, Fl | 0));
          ({ h: Gh, l: Gl } = add(this.Gh | 0, this.Gl | 0, Gh | 0, Gl | 0));
          ({ h: Hh, l: Hl } = add(this.Hh | 0, this.Hl | 0, Hh | 0, Hl | 0));
          this.set(Ah, Al, Bh, Bl, Ch, Cl, Dh, Dl, Eh, El, Fh, Fl, Gh, Gl, Hh, Hl);
        }
        roundClean() {
          clean(SHA512_W_H, SHA512_W_L);
        }
        destroy() {
          this.destroyed = true;
          clean(this.buffer);
          this.set(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
      };
      _SHA512 = class extends SHA2_64B {
        constructor() {
          super(64, SHA512_IV);
        }
      };
      _SHA384 = class extends SHA2_64B {
        constructor() {
          super(48, SHA384_IV);
        }
      };
      T224_IV = /* @__PURE__ */ Uint32Array.from([
        2352822216,
        424955298,
        1944164710,
        2312950998,
        502970286,
        855612546,
        1738396948,
        1479516111,
        258812777,
        2077511080,
        2011393907,
        79989058,
        1067287976,
        1780299464,
        286451373,
        2446758561
      ]);
      T256_IV = /* @__PURE__ */ Uint32Array.from([
        573645204,
        4230739756,
        2673172387,
        3360449730,
        596883563,
        1867755857,
        2520282905,
        1497426621,
        2519219938,
        2827943907,
        3193839141,
        1401305490,
        721525244,
        746961066,
        246885852,
        2177182882
      ]);
      _SHA512_224 = class extends SHA2_64B {
        constructor() {
          super(28, T224_IV);
        }
      };
      _SHA512_256 = class extends SHA2_64B {
        constructor() {
          super(32, T256_IV);
        }
      };
      sha256 = /* @__PURE__ */ createHasher(
        () => new _SHA256(),
        /* @__PURE__ */ oidNist(1)
      );
      sha224 = /* @__PURE__ */ createHasher(
        () => new _SHA224(),
        /* @__PURE__ */ oidNist(4)
      );
      sha512 = /* @__PURE__ */ createHasher(
        () => new _SHA512(),
        /* @__PURE__ */ oidNist(3)
      );
      sha384 = /* @__PURE__ */ createHasher(
        () => new _SHA384(),
        /* @__PURE__ */ oidNist(2)
      );
      sha512_256 = /* @__PURE__ */ createHasher(
        () => new _SHA512_256(),
        /* @__PURE__ */ oidNist(6)
      );
      sha512_224 = /* @__PURE__ */ createHasher(
        () => new _SHA512_224(),
        /* @__PURE__ */ oidNist(5)
      );
    }
  });

  // node_modules/@noble/curves/utils.js
  function aarray(item, title, inner = () => {
  }) {
    if (!Array.isArray(item))
      throw new TypeError(`"${title}" expected array, got type=${typeof item}`);
    for (let i = 0; i < item.length; i++)
      inner(item[i], `${title}[${i}]`);
    return item;
  }
  function astring(value, title = "") {
    if (typeof value !== "string") {
      const prefix = title && `"${title}" `;
      throw new TypeError(prefix + "expected string, got type=" + typeof value);
    }
    return value;
  }
  function aobject2(value, title = "object") {
    if (value === null || typeof value !== "object" || Array.isArray(value))
      throw new TypeError(title === "object" ? "expected valid options object" : `"${title}" expected object, got type=${typeof value}`);
    return value;
  }
  function afunction(value, title) {
    if (typeof value !== "function")
      throw new TypeError(`"${title}" is invalid: expected function, got ${typeof value}`);
    return value;
  }
  function abool(value, title = "") {
    if (typeof value !== "boolean")
      throw new TypeError(atitle2(title) + "expected boolean, got type=" + typeof value);
    return value;
  }
  function abignumber(n) {
    if (typeof n === "bigint") {
      if (!isPosBig(n))
        throw new RangeError("positive bigint expected, got " + n);
    } else
      anumber2(n);
    return n;
  }
  function asafenumber(value, title = "") {
    if (typeof value !== "number") {
      const prefix = title && `"${title}" `;
      throw new TypeError(prefix + "expected number, got type=" + typeof value);
    }
    if (!Number.isSafeInteger(value)) {
      const prefix = title && `"${title}" `;
      throw new RangeError(prefix + "expected safe integer, got " + value);
    }
  }
  function hexToNumber(hex) {
    if (typeof hex !== "string")
      throw new TypeError("hex string expected, got " + typeof hex);
    return hex === "" ? _0n : BigInt("0x" + hex);
  }
  function bytesToNumberBE(bytes) {
    return hexToNumber(bytesToHex(bytes));
  }
  function bytesToNumberLE(bytes) {
    return hexToNumber(bytesToHex(copyBytes(abytes(bytes)).reverse()));
  }
  function numberToBytesBE(n, len) {
    anumber(len);
    if (len === 0)
      throw new Error("zero output length is invalid");
    n = abignumber(n);
    const expectedLen = len * 2;
    const hex = n.toString(16);
    if (hex.length > expectedLen)
      throw new RangeError("number is too large");
    return hexToBytes(hex.padStart(expectedLen, "0"));
  }
  function numberToBytesLE(n, len) {
    return numberToBytesBE(n, len).reverse();
  }
  function equalBytes(a, b) {
    a = abytes2(a);
    b = abytes2(b);
    if (a.length !== b.length)
      return false;
    let diff = 0;
    for (let i = 0; i < a.length; i++)
      diff |= a[i] ^ b[i];
    return diff === 0;
  }
  function copyBytes(bytes) {
    return Uint8Array.from(abytes2(bytes));
  }
  function asciiToBytes(ascii) {
    if (typeof ascii !== "string")
      throw new TypeError("ascii string expected, got " + typeof ascii);
    return Uint8Array.from(ascii, (c, i) => {
      const charCode = c.charCodeAt(0);
      if (c.length !== 1 || charCode > 127) {
        throw new RangeError(`string contains non-ASCII character "${ascii[i]}" with code ${charCode} at position ${i}`);
      }
      return charCode;
    });
  }
  function isPosBig(n) {
    return typeof n === "bigint" && _0n <= n;
  }
  function inRange(n, min, max) {
    return isPosBig(n) && isPosBig(min) && isPosBig(max) && min <= n && n < max;
  }
  function aInRange(title, n, min, max) {
    if (!inRange(n, min, max))
      throw new RangeError("expected valid " + title + ": " + min + " <= n < " + max + ", got " + n);
  }
  function bitLen(n) {
    if (n < _0n)
      throw new Error("expected non-negative bigint, got " + n);
    return n === _0n ? 0 : n.toString(2).length;
  }
  function validateObject(object, fields = {}, optFields = {}, title = "object") {
    aobject2(object, title);
    aobject2(fields, "fields");
    aobject2(optFields, "optFields");
    function checkField(fieldName, expectedType, isOpt) {
      const label = title === "object" ? `param "${String(fieldName)}"` : `"${title}.${String(fieldName)}"`;
      const val = object[fieldName];
      if (!Object.hasOwn(object, fieldName) && (isOpt ? val !== void 0 : expectedType !== "function")) {
        throw new TypeError(`${label} is invalid: expected own property`);
      }
      if (isOpt && val === void 0)
        return;
      const current = typeof val;
      if (current !== expectedType || val === null)
        throw new TypeError(`${label} is invalid: expected ${expectedType}, got ${current}`);
    }
    const iter = (f, isOpt) => Object.entries(f).forEach(([k, v]) => checkField(k, v, isOpt));
    iter(fields, false);
    iter(optFields, true);
  }
  var abytes2, anumber2, bytesToHex2, concatBytes2, hexToBytes2, isBytes2, randomBytes2, _0n, _1n, atitle2, bitMask, notImplemented;
  var init_utils2 = __esm({
    "node_modules/@noble/curves/utils.js"() {
      init_utils();
      /*! noble-curves - MIT License (c) 2022 Paul Miller (paulmillr.com) */
      abytes2 = (value, length, title) => abytes(value, length, title);
      anumber2 = anumber;
      bytesToHex2 = bytesToHex;
      concatBytes2 = (...arrays) => concatBytes(...arrays);
      hexToBytes2 = (hex) => hexToBytes(hex);
      isBytes2 = isBytes;
      randomBytes2 = (bytesLength) => randomBytes(bytesLength);
      _0n = /* @__PURE__ */ BigInt(0);
      _1n = /* @__PURE__ */ BigInt(1);
      atitle2 = (title) => title ? `"${title}" ` : "";
      bitMask = (n) => {
        asafenumber(n, "n");
        return (_1n << BigInt(n)) - _1n;
      };
      notImplemented = () => {
        throw new Error("not implemented");
      };
    }
  });

  // node_modules/@noble/curves/abstract/modular.js
  function mod(a, b) {
    if (b <= _0n2)
      throw new Error("mod: expected positive modulus, got " + b);
    const result = a % b;
    return result >= _0n2 ? result : b + result;
  }
  function pow(num, power, modulo) {
    if (modulo <= _1n2)
      throw new Error("pow: expected modulus > 1, got " + modulo);
    if (typeof power !== "bigint")
      throw new TypeError("invalid exponent: expected bigint, got " + typeof power);
    if (power < _0n2)
      throw new Error("invalid exponent, negatives unsupported");
    if (power === _0n2)
      return _1n2;
    if (power === _1n2)
      return num;
    let d = num % modulo;
    if (d < _0n2)
      d += modulo;
    if (power < POW_WINDOWED_MIN) {
      let p2 = _1n2;
      while (power > _0n2) {
        if (power & _1n2)
          p2 = p2 * d % modulo;
        d = d * d % modulo;
        power >>= _1n2;
      }
      return p2;
    }
    const digits = [];
    while (power > _0n2) {
      digits.push(Number(power & _15n));
      power >>= _4n;
    }
    const table = new Array(16);
    table[0] = _1n2;
    table[1] = d;
    for (let i = 2; i < 16; i++)
      table[i] = table[i - 1] * d % modulo;
    let p = table[digits[digits.length - 1]];
    for (let w = digits.length - 2; w >= 0; w--) {
      p = p * p % modulo;
      p = p * p % modulo;
      p = p * p % modulo;
      p = p * p % modulo;
      const digit = digits[w];
      if (digit !== 0)
        p = p * table[digit] % modulo;
    }
    return p;
  }
  function pow2(x, power, modulo) {
    if (modulo <= _1n2)
      throw new Error("pow2: expected modulus > 1, got " + modulo);
    if (power < _0n2)
      throw new Error("pow2: expected non-negative exponent, got " + power);
    let res = x;
    while (power-- > _0n2) {
      res *= res;
      res %= modulo;
    }
    return res;
  }
  function invert(number, modulo) {
    if (number === _0n2)
      throw new Error("invert: expected non-zero number");
    if (modulo <= _1n2)
      throw new Error("invert: expected modulus > 1, got " + modulo);
    let a = mod(number, modulo);
    let b = modulo;
    let x = _0n2, u = _1n2;
    while (a !== _0n2) {
      const q = b / a;
      const r = b - a * q;
      const m = x - u * q;
      b = a, a = r, x = u, u = m;
    }
    const gcd = b;
    if (gcd !== _1n2)
      throw new Error("invert: does not exist");
    return mod(x, modulo);
  }
  function invertCt(a, prime) {
    if (prime <= _1n2)
      throw new Error("invertCt: expected prime modulus > 1, got " + prime);
    const an = mod(a, prime);
    if (an === _0n2)
      throw new Error("invertCt: expected non-zero number");
    const inverse = pow(an, prime - _2n, prime);
    if (mod(an * inverse, prime) !== _1n2)
      throw new Error("invertCt: does not exist");
    return inverse;
  }
  function assertIsSquare(Fp2, root, n) {
    const F = Fp2;
    if (!F.eql(F.sqr(root), n))
      throw new Error("Cannot find square root");
  }
  function aoddModulus(order, fnName) {
    if ((order & _1n2) === _0n2)
      throw new Error(fnName + ": expected odd modulus, got " + order);
  }
  function sqrt3mod4(Fp2, n) {
    const F = Fp2;
    const p1div4 = (F.ORDER + _1n2) / _4n;
    const root = F.pow(n, p1div4);
    assertIsSquare(F, root, n);
    return root;
  }
  function sqrt5mod8(Fp2, n) {
    const F = Fp2;
    const p5div8 = (F.ORDER - _5n) / _8n;
    const n2 = F.mul(n, _2n);
    const v = F.pow(n2, p5div8);
    const nv = F.mul(n, v);
    const i = F.mul(F.mul(nv, _2n), v);
    const root = F.mul(nv, F.sub(i, F.ONE));
    assertIsSquare(F, root, n);
    return root;
  }
  function sqrt9mod16(P) {
    const Fp_ = Field(P);
    const tn = tonelliShanks(P);
    const c1 = tn(Fp_, Fp_.neg(Fp_.ONE));
    const c2 = tn(Fp_, c1);
    const c3 = tn(Fp_, Fp_.neg(c1));
    const c4 = (P + _7n) / _16n;
    return ((Fp2, n) => {
      const F = Fp2;
      let tv1 = F.pow(n, c4);
      let tv2 = F.mul(tv1, c1);
      const tv3 = F.mul(tv1, c2);
      const tv4 = F.mul(tv1, c3);
      const e1 = F.eql(F.sqr(tv2), n);
      const e2 = F.eql(F.sqr(tv3), n);
      tv1 = F.cmov(tv1, tv2, e1);
      tv2 = F.cmov(tv4, tv3, e2);
      const e3 = F.eql(F.sqr(tv2), n);
      const root = F.cmov(tv1, tv2, e3);
      assertIsSquare(F, root, n);
      return root;
    });
  }
  function tonelliShanks(P) {
    if (P < _3n)
      throw new Error("sqrt is not defined for small field");
    aoddModulus(P, "tonelliShanks");
    let Q = P - _1n2;
    let S = 0;
    while (Q % _2n === _0n2) {
      Q /= _2n;
      S++;
    }
    let Z = _2n;
    const _Fp = Field(P);
    while (FpLegendre(_Fp, Z) === 1) {
      if (Z++ > 1e3)
        throw new Error("Cannot find square root: probably non-prime P");
    }
    if (S === 1)
      return sqrt3mod4;
    let cc = _Fp.pow(Z, Q);
    const Q1div2 = (Q + _1n2) / _2n;
    return function tonelliSlow(Fp2, n) {
      const F = Fp2;
      if (F.is0(n))
        return n;
      if (FpLegendre(F, n) !== 1)
        throw new Error("Cannot find square root");
      let M = S;
      let c = F.mul(F.ONE, cc);
      let t2 = F.pow(n, Q);
      let R = F.pow(n, Q1div2);
      while (!F.eql(t2, F.ONE)) {
        if (F.is0(t2))
          throw new Error("Cannot find square root: probably non-prime P");
        let i = 1;
        let t_tmp = F.sqr(t2);
        while (!F.eql(t_tmp, F.ONE)) {
          i++;
          t_tmp = F.sqr(t_tmp);
          if (i === M)
            throw new Error("Cannot find square root");
        }
        const exponent = _1n2 << BigInt(M - i - 1);
        const b = F.pow(c, exponent);
        M = i;
        c = F.sqr(b);
        t2 = F.mul(t2, c);
        R = F.mul(R, b);
      }
      return R;
    };
  }
  function FpSqrt(P) {
    aoddModulus(P, "Fp.sqrt");
    if (P % _4n === _3n)
      return sqrt3mod4;
    if (P % _8n === _5n)
      return sqrt5mod8;
    if (P % _16n === _9n)
      return sqrt9mod16(P);
    return tonelliShanks(P);
  }
  function validateField(field) {
    aobject2(field, "field");
    if (typeof field.ORDER !== "bigint")
      throw new TypeError('param "ORDER" is invalid: expected bigint, got ' + typeof field.ORDER);
    asafenumber(field.BYTES, "BYTES");
    asafenumber(field.BITS, "BITS");
    for (const name of FIELD_FIELDS)
      afunction(field[name], "field." + name);
    if (field.BYTES < 1 || field.BITS < 1)
      throw new Error("invalid field: expected BYTES/BITS > 0");
    if (field.ORDER <= _1n2)
      throw new Error("invalid field: expected ORDER > 1, got " + field.ORDER);
    return field;
  }
  function FpInvertBatch(Fp2, nums, passZero = false) {
    validateField(Fp2);
    aarray(nums, "nums");
    abool(passZero, "passZero");
    const F = Fp2;
    const inverted = new Array(nums.length).fill(passZero ? F.ZERO : void 0);
    const multipliedAcc = nums.reduce((acc, num, i) => {
      if (F.is0(num))
        return acc;
      inverted[i] = acc;
      return F.mul(acc, num);
    }, F.ONE);
    const invertedAcc = F.inv(multipliedAcc);
    nums.reduceRight((acc, num, i) => {
      if (F.is0(num))
        return acc;
      inverted[i] = F.mul(acc, inverted[i]);
      return F.mul(acc, num);
    }, invertedAcc);
    return inverted;
  }
  function FpLegendre(Fp2, n) {
    validateField(Fp2);
    const F = Fp2;
    aoddModulus(F.ORDER, "FpLegendre");
    const p1mod2 = (F.ORDER - _1n2) / _2n;
    const powered = F.pow(n, p1mod2);
    const yes = F.eql(powered, F.ONE);
    const zero = F.eql(powered, F.ZERO);
    const no = F.eql(powered, F.neg(F.ONE));
    if (!yes && !zero && !no)
      throw new Error("invalid Legendre symbol result");
    return yes ? 1 : zero ? 0 : -1;
  }
  function nLength(n, nBitLength) {
    if (nBitLength !== void 0)
      anumber2(nBitLength);
    if (n <= _0n2)
      throw new Error("invalid n length: expected positive n, got " + n);
    if (nBitLength !== void 0 && nBitLength < 1)
      throw new Error("invalid n length: expected positive bit length, got " + nBitLength);
    const bits = bitLen(n);
    if (nBitLength !== void 0 && nBitLength < bits)
      throw new Error(`invalid n length: expected nBitLength (${nBitLength}) >= bitLen(n) (${bits})`);
    const _nBitLength = nBitLength !== void 0 ? nBitLength : bits;
    const nByteLength = Math.ceil(_nBitLength / 8);
    return { nBitLength: _nBitLength, nByteLength };
  }
  function Field(ORDER, opts = {}) {
    Object.freeze(_Field.prototype);
    return new _Field(ORDER, opts);
  }
  function FpSqrtEven(Fp2, elm) {
    validateField(Fp2);
    const F = Fp2;
    if (!F.isOdd)
      throw new Error("Field doesn't have isOdd");
    const root = F.sqrt(elm);
    return F.isOdd(root) ? F.neg(root) : root;
  }
  function getFieldBytesLength(fieldOrder) {
    if (typeof fieldOrder !== "bigint")
      throw new Error("field order must be bigint");
    if (fieldOrder <= _1n2)
      throw new Error("field order must be greater than 1");
    const bitLength = bitLen(fieldOrder - _1n2);
    return Math.ceil(bitLength / 8);
  }
  function getMinHashLength(fieldOrder) {
    const length = getFieldBytesLength(fieldOrder);
    return length + Math.ceil(length / 2);
  }
  function mapHashToField(key, fieldOrder, isLE2 = false) {
    abytes2(key);
    const len = key.length;
    const fieldLen = getFieldBytesLength(fieldOrder);
    const minLen = Math.max(getMinHashLength(fieldOrder), 16);
    if (len < minLen || len > 1024)
      throw new Error("expected " + minLen + "-1024 bytes of input, got " + len);
    const num = isLE2 ? bytesToNumberLE(key) : bytesToNumberBE(key);
    const reduced = mod(num, fieldOrder - _1n2) + _1n2;
    return isLE2 ? numberToBytesLE(reduced, fieldLen) : numberToBytesBE(reduced, fieldLen);
  }
  var _0n2, _1n2, _2n, _3n, _4n, _5n, _7n, _8n, _9n, _15n, _16n, POW_WINDOWED_MIN, isNegativeLE, FIELD_FIELDS, FIELD_SQRT, _Field;
  var init_modular = __esm({
    "node_modules/@noble/curves/abstract/modular.js"() {
      init_utils2();
      /*! noble-curves - MIT License (c) 2022 Paul Miller (paulmillr.com) */
      _0n2 = /* @__PURE__ */ BigInt(0);
      _1n2 = /* @__PURE__ */ BigInt(1);
      _2n = /* @__PURE__ */ BigInt(2);
      _3n = /* @__PURE__ */ BigInt(3);
      _4n = /* @__PURE__ */ BigInt(4);
      _5n = /* @__PURE__ */ BigInt(5);
      _7n = /* @__PURE__ */ BigInt(7);
      _8n = /* @__PURE__ */ BigInt(8);
      _9n = /* @__PURE__ */ BigInt(9);
      _15n = /* @__PURE__ */ BigInt(15);
      _16n = /* @__PURE__ */ BigInt(16);
      POW_WINDOWED_MIN = /* @__PURE__ */ BigInt("0x10000000000000000");
      isNegativeLE = (num, modulo) => (mod(num, modulo) & _1n2) === _1n2;
      FIELD_FIELDS = [
        "create",
        "isValid",
        "is0",
        "neg",
        "inv",
        "sqrt",
        "sqr",
        "eql",
        "add",
        "sub",
        "mul",
        "pow",
        "div",
        "addN",
        "subN",
        "mulN",
        "sqrN"
      ];
      FIELD_SQRT = /* @__PURE__ */ new WeakMap();
      _Field = class {
        ORDER;
        BITS;
        BYTES;
        isLE;
        ZERO = _0n2;
        ONE = _1n2;
        _lengths;
        _mod;
        constructor(ORDER, opts = {}) {
          if (ORDER <= _1n2)
            throw new Error("invalid field: expected ORDER > 1, got " + ORDER);
          let _nbitLength = void 0;
          this.isLE = false;
          if (opts != null && typeof opts === "object") {
            if (typeof opts.BITS === "number")
              _nbitLength = opts.BITS;
            if (typeof opts.sqrt === "function")
              Object.defineProperty(this, "sqrt", { value: opts.sqrt, enumerable: true });
            if (typeof opts.isLE === "boolean")
              this.isLE = opts.isLE;
            if (opts.allowedLengths)
              this._lengths = Object.freeze(opts.allowedLengths.slice());
            if (typeof opts.modFromBytes === "boolean")
              this._mod = opts.modFromBytes;
          }
          const { nBitLength, nByteLength } = nLength(ORDER, _nbitLength);
          if (nByteLength > 2048)
            throw new Error("invalid field: expected ORDER of <= 2048 bytes");
          this.ORDER = ORDER;
          this.BITS = nBitLength;
          this.BYTES = nByteLength;
          Object.freeze(this);
        }
        create(num) {
          return mod(num, this.ORDER);
        }
        isValid(num) {
          if (typeof num !== "bigint")
            throw new TypeError("invalid field element: expected bigint, got " + typeof num);
          return _0n2 <= num && num < this.ORDER;
        }
        is0(num) {
          return num === _0n2;
        }
        // is valid and invertible
        isValidNot0(num) {
          return !this.is0(num) && this.isValid(num);
        }
        isOdd(num) {
          return (num & _1n2) === _1n2;
        }
        neg(num) {
          return mod(-num, this.ORDER);
        }
        eql(lhs, rhs) {
          return lhs === rhs;
        }
        sqr(num) {
          return mod(num * num, this.ORDER);
        }
        add(lhs, rhs) {
          return mod(lhs + rhs, this.ORDER);
        }
        sub(lhs, rhs) {
          return mod(lhs - rhs, this.ORDER);
        }
        mul(lhs, rhs) {
          return mod(lhs * rhs, this.ORDER);
        }
        pow(num, power) {
          return pow(num, power, this.ORDER);
        }
        div(lhs, rhs) {
          return mod(lhs * invert(rhs, this.ORDER), this.ORDER);
        }
        // Same as above, but doesn't normalize
        sqrN(num) {
          return num * num;
        }
        addN(lhs, rhs) {
          return lhs + rhs;
        }
        subN(lhs, rhs) {
          return lhs - rhs;
        }
        mulN(lhs, rhs) {
          return lhs * rhs;
        }
        inv(num) {
          return invert(num, this.ORDER);
        }
        sqrt(num) {
          let sqrt = FIELD_SQRT.get(this);
          if (!sqrt)
            FIELD_SQRT.set(this, sqrt = FpSqrt(this.ORDER));
          return sqrt(this, num);
        }
        toBytes(num) {
          return this.isLE ? numberToBytesLE(num, this.BYTES) : numberToBytesBE(num, this.BYTES);
        }
        fromBytes(bytes, skipValidation = false) {
          abytes2(bytes);
          const { _lengths: allowedLengths, BYTES, isLE: isLE2, ORDER, _mod: modFromBytes } = this;
          if (allowedLengths) {
            if (bytes.length < 1 || !allowedLengths.includes(bytes.length) || bytes.length > BYTES) {
              throw new Error("Field.fromBytes: expected " + allowedLengths + " bytes, got " + bytes.length);
            }
            const padded = new Uint8Array(BYTES);
            padded.set(bytes, isLE2 ? 0 : padded.length - bytes.length);
            bytes = padded;
          }
          if (bytes.length !== BYTES)
            throw new Error("Field.fromBytes: expected " + BYTES + " bytes, got " + bytes.length);
          let scalar = isLE2 ? bytesToNumberLE(bytes) : bytesToNumberBE(bytes);
          if (modFromBytes)
            scalar = mod(scalar, ORDER);
          if (!skipValidation) {
            if (!this.isValid(scalar))
              throw new Error("invalid field element: outside of range 0..ORDER");
          }
          return scalar;
        }
        // TODO: we don't need it here, move out to separate fn
        invertBatch(lst) {
          return FpInvertBatch(this, lst, true);
        }
        // We can't move this out because Fp6, Fp12 implement it
        // and it's unclear what to return in there.
        cmov(a, b, condition) {
          abool(condition, "condition");
          return condition ? b : a;
        }
      };
    }
  });

  // node_modules/@noble/curves/abstract/curve.js
  function validatePointCons(Point) {
    const pc = Point;
    if (typeof pc !== "function")
      throw new TypeError('"Point" expected constructor, got type=' + typeof Point);
    afunction(pc.fromAffine, "Point.fromAffine");
    afunction(pc.fromBytes, "Point.fromBytes");
    afunction(pc.fromHex, "Point.fromHex");
    aobject2(pc.BASE, "Point.BASE");
    aobject2(pc.ZERO, "Point.ZERO");
    validateField(pc.Fp);
    validateField(pc.Fn);
  }
  function normalizeZ(c, points) {
    validatePointCons(c);
    validateMSMPoints(points, c);
    const invertedZs = FpInvertBatch(c.Fp, points.map((p) => p.Z));
    return points.map((p, i) => c.fromAffine(p.toAffine(invertedZs[i])));
  }
  function validateW(W, bits, min = 1) {
    if (!Number.isSafeInteger(W) || W < min || W > bits)
      throw new Error("invalid window size, expected [" + min + ".." + bits + "], got W=" + W);
  }
  function validateTableBytes(numPoints, fpBytes) {
    const bytes = numPoints * (4 * fpBytes + 128);
    if (bytes > TABLE_BYTES_MAX)
      throw new Error("invalid window size: table would need ~" + Math.ceil(bytes / 2 ** 20) + " MiB, max " + TABLE_BYTES_MAX / 2 ** 20 + " MiB");
  }
  function probeRandomBytes(randomBytes4, length) {
    if (randomBytes4 === void 0)
      return void 0;
    afunction(randomBytes4, "randomBytes");
    try {
      const probe = randomBytes4(length);
      if (!isBytes2(probe) || probe.length !== length)
        return void 0;
    } catch {
      return void 0;
    }
    return randomBytes4;
  }
  function validateMSMPoints(points, c) {
    aarray(points, "points");
    points.forEach((p, i) => {
      if (!(p instanceof c))
        throw new Error("invalid point at index " + i);
    });
  }
  function validateMSMScalars(scalars, field, maxScalar) {
    if (!Array.isArray(scalars))
      throw new Error("array of scalars expected");
    scalars.forEach((s, i) => {
      const ok = maxScalar === void 0 ? field.isValid(s) : isPosBig(s) && s < maxScalar;
      if (!ok)
        throw new Error("invalid scalar at index " + i);
    });
  }
  function getWindowSize(P) {
    return pointWindowSizes.get(P) || 1;
  }
  function oddMultiples(p, size) {
    const dbl = p.double();
    const t2 = [p];
    for (let j = 1; j < size; j++)
      t2.push(t2[j - 1].add(dbl));
    return t2;
  }
  function wnafDigits(n, W) {
    const size = 2 ** W;
    const half = size / 2;
    const mask = BigInt(size - 1);
    const d = [];
    while (n > _0n3) {
      let w = 0;
      if (n & _1n3) {
        w = Number(n & mask);
        if (w >= half)
          w -= size;
        n -= BigInt(w);
      }
      d.push(w);
      n >>= _1n3;
    }
    return d;
  }
  function signedWindowDigits(n, W, windows) {
    const size = 2 ** W;
    const half = size / 2;
    const mask = BigInt(size - 1);
    const shiftBy = BigInt(W);
    const d = [];
    for (let w = 0; w < windows; w++) {
      let v = Number(n & mask);
      n >>= shiftBy;
      if (v > half) {
        v -= size;
        n += _1n3;
      }
      d.push(v);
    }
    if (n !== _0n3)
      throw new Error("invalid wnaf");
    return d;
  }
  function wnafWalk(zero, tables, digits) {
    let max = 0;
    for (const d of digits)
      max = Math.max(max, d.length);
    let acc = zero;
    for (let bit = max - 1; bit >= 0; bit--) {
      if (bit !== max - 1)
        acc = acc.double();
      for (let i = 0; i < digits.length; i++) {
        const w = digits[i][bit];
        if (w) {
          const item = tables[i][Math.abs(w) - 1 >> 1];
          acc = acc.add(w < 0 ? item.negate() : item);
        }
      }
    }
    return acc;
  }
  function mulAddUnsafe(c, points, scalars, allowOversized = false) {
    validatePointCons(c);
    validateMSMPoints(points, c);
    abool(allowOversized, "allowOversized");
    validateMSMScalars(scalars, c.Fn, allowOversized ? c.Fn.ORDER ** _4n2 : void 0);
    if (points.length !== scalars.length)
      throw new Error("arrays of points and scalars must have equal length");
    const tables = points.map((p) => oddMultiples(p, 4));
    const digits = scalars.map((n) => wnafDigits(n, 4));
    return wnafWalk(c.ZERO, tables, digits);
  }
  function createField(order, field, isLE2) {
    if (field) {
      if (field.ORDER !== order)
        throw new Error("Field.ORDER must match order: Fp == p, Fn == n");
      validateField(field);
      return field;
    } else {
      return Field(order, { isLE: isLE2 });
    }
  }
  function createCurveFields(type, CURVE, curveOpts = {}, FpFnLE) {
    if (type !== "weierstrass" && type !== "edwards")
      throw new Error('expected curve type "weierstrass" or "edwards"');
    if (FpFnLE === void 0)
      FpFnLE = type === "edwards";
    if (!CURVE || typeof CURVE !== "object")
      throw new Error(`expected valid ${type} CURVE object`);
    validateObject(curveOpts);
    for (const p of ["p", "n", "h"]) {
      const val = CURVE[p];
      if (!(isPosBig(val) && val !== _0n3))
        throw new Error(`CURVE.${p} must be positive bigint`);
    }
    const Fp2 = createField(CURVE.p, curveOpts.Fp, FpFnLE);
    const Fn2 = createField(CURVE.n, curveOpts.Fn, FpFnLE);
    const _b = type === "weierstrass" ? "b" : "d";
    const params = ["Gx", "Gy", "a", _b];
    for (const p of params) {
      if (!Fp2.isValid(CURVE[p]))
        throw new Error(`CURVE.${p} must be valid field element of CURVE.Fp`);
    }
    CURVE = Object.freeze(Object.assign({}, CURVE));
    return { CURVE, Fp: Fp2, Fn: Fn2 };
  }
  function createKeygen(randomSecretKey, getPublicKey) {
    return function keygen(seed) {
      const secretKey = randomSecretKey(seed);
      return { secretKey, publicKey: getPublicKey(secretKey) };
    };
  }
  var _0n3, _1n3, _4n2, BLIND_BYTES, BLIND_BITS, FW_WINDOW, TABLE_BYTES_MAX, pointWindowSizes, ScalarMultiplier;
  var init_curve = __esm({
    "node_modules/@noble/curves/abstract/curve.js"() {
      init_utils2();
      init_modular();
      /*! noble-curves - MIT License (c) 2022 Paul Miller (paulmillr.com) */
      _0n3 = /* @__PURE__ */ BigInt(0);
      _1n3 = /* @__PURE__ */ BigInt(1);
      _4n2 = /* @__PURE__ */ BigInt(4);
      BLIND_BYTES = 16;
      BLIND_BITS = 128;
      FW_WINDOW = 5;
      TABLE_BYTES_MAX = /* @__PURE__ */ (() => 2 ** 31)();
      pointWindowSizes = /* @__PURE__ */ new WeakMap();
      ScalarMultiplier = class {
        Point;
        BASE;
        ZERO;
        randomBytes;
        wnafPrecomputes = /* @__PURE__ */ new WeakMap();
        baseCanBeBlinded;
        bits;
        // Parametrized with a given Point class (not individual point)
        constructor(Point, randomBytes4) {
          validatePointCons(Point);
          this.randomBytes = probeRandomBytes(randomBytes4, BLIND_BYTES);
          this.Point = Point;
          this.BASE = Point.BASE;
          this.ZERO = Point.ZERO;
          this.bits = Point.Fn.BITS;
        }
        /**
         * Creates a signed fixed-window wNAF precomputation table: for every window w, the
         * multiples `[1..2^(W−1)]⋅2^(w⋅W)⋅P`, flattened. All doublings are baked into the table,
         * so cached multiplication is additions-only. `windows = ceil(bits/W) + 1`: the extra
         * window absorbs the final carry of signed-digit recoding.
         * For a 256-bit curve and W=6, the table is 44⋅32 = 1408 points.
         * @param point - Point instance
         * @param W - window size
         * @param bits - scalar bitlength the table must cover
         */
        buildWnafTable(point, W, bits) {
          const windows = Math.ceil(bits / W) + 1;
          const half = 2 ** (W - 1);
          const comp = [];
          let base = point;
          for (let w = 0; w < windows; w++) {
            let acc = base;
            for (let i = 0; i < half; i++) {
              comp.push(acc);
              acc = acc.add(base);
            }
            base = comp[comp.length - 1].double();
          }
          return { W, bits, windows, comp };
        }
        /**
         * Implements ec multiplication using precomputed signed fixed-window wNAF tables.
         * Constant-time: fixed window count with one table addition per window — zero digits feed
         * the fake accumulator — and no doublings; the lookup scans the whole window slice.
         * Scalar bounds are validated by the public entry points ({@link ScalarMultiplier.mulCT},
         * {@link ScalarMultiplier.mulCTBlinded}, {@link ScalarMultiplier.mulUnsafe});
         * signedWindowDigits throws if `n` exceeds the table.
         * @returns real and fake (for const-time) points
         */
        wnafCachedCT(precomputes, n) {
          const { W, windows, comp } = precomputes;
          const half = 2 ** (W - 1);
          const digits = signedWindowDigits(n, W, windows);
          let p = this.ZERO;
          let f = this.BASE;
          for (let w = 0; w < windows; w++) {
            const digit = digits[w];
            const start = w * half;
            const idx = Math.abs(digit) - 1;
            let sel = comp[start];
            for (let i = 1; i < half; i++)
              sel = i === idx ? comp[start + i] : sel;
            const neg = sel.negate();
            if (digit === 0)
              f = f.add(comp[start]);
            else
              p = p.add(digit < 0 ? neg : sel);
          }
          return { p, f };
        }
        // Cache key is point identity plus (W, bits); at most two entries exist per point (public-width
        // `Fn.BITS` and blinded `Fn.BITS + BLIND_BITS`). Callers must not reuse the same point with
        // incompatible `transform(...)` layouts and expect a separate cache entry.
        getWnafPrecomputes(W, point, bits, transform) {
          let entries = this.wnafPrecomputes.get(point);
          let comp = entries?.find((entry) => entry.W === W && entry.bits === bits);
          if (!comp) {
            comp = this.buildWnafTable(point, W, bits);
            if (typeof transform === "function")
              comp = { ...comp, comp: transform(comp.comp) };
            if (!entries) {
              entries = [];
              this.wnafPrecomputes.set(point, entries);
            }
            entries.push(comp);
          }
          return comp;
        }
        assertPoint(point) {
          if (!(point instanceof this.Point))
            throw new TypeError('"point" expected Point instance, got type=' + typeof point);
        }
        // Shared prologue of the constant-time entry points. Rejects scalar 0: in key/signature-style
        // callers a zero scalar means broken upstream plumbing, and concrete Points already reject it.
        // Uses inRange instead of Fn.isValidNot0: validateField() only certifies the arithmetic subset.
        validateMulInput(point, scalar) {
          this.assertPoint(point);
          if (!inRange(scalar, _1n3, this.Point.Fn.ORDER))
            throw new Error("invalid scalar");
        }
        // Constant-time dispatch shared by mulCT / mulCTBlinded. Un-precomputed points (W===1, e.g.
        // ECDH peer keys) skip building a throwaway cached table in favor of a small fixed-window
        // multiply. `n` must be < 2^bits.
        runCT(point, n, bits, transform) {
          const W = getWindowSize(point);
          if (W === 1)
            return this.fixedWindowCT(point, n, bits);
          return this.wnafCachedCT(this.getWnafPrecomputes(W, point, bits, transform), n);
        }
        mulCT(point, scalar, transform) {
          this.validateMulInput(point, scalar);
          return this.runCT(point, scalar, this.bits, transform);
        }
        mulCTBlinded(point, scalar, transform) {
          this.validateMulInput(point, scalar);
          if (this.randomBytes === void 0)
            throw new Error("randomBytes is required for scalar blinding");
          const bits = this.Point.Fn.BITS + BLIND_BITS;
          const blind = this.randomBytes(BLIND_BYTES);
          if (!isBytes2(blind) || blind.length !== BLIND_BYTES)
            throw new Error("randomBytes returned invalid byte array");
          blind[0] = blind[0] & 63 | 128;
          const n = scalar + bytesToNumberBE(blind) * this.Point.Fn.ORDER;
          return this.runCT(point, n, bits, transform);
        }
        /**
         * Constant-time multiplication `n*point` for an un-precomputed point, via a small fixed window.
         * A cached wNAF table only pays off when reused; a flat 2^FW_WINDOW table (`size-1` adds) is
         * far cheaper to build for a single use. The point-operation sequence is independent of `n`:
         * build the table, then per window exactly FW_WINDOW doublings, a data-oblivious scan over
         * every table entry, and one addition (adds the identity when the window digit is 0 — never
         * skipped).
         *
         * `n` must be `< 2^bits`. Assumes complete addition (adding the identity costs the same as any
         * add), which holds for the Weierstrass/Edwards point types used here. The table is left in
         * projective form (no normalizeZ): normalizing this small a table costs more than the
         * mixed-add savings it would buy for a single multiply.
         * @returns real point `p`; `f` duplicates it only to match {@link wnafCachedCT}'s return shape
         * (this path needs no fake accumulator — its op-count is already scalar-independent).
         */
        fixedWindowCT(point, n, bits) {
          const W = FW_WINDOW;
          const size = 1 << W;
          const mask = bitMask(W);
          const table = new Array(size);
          table[0] = this.ZERO;
          for (let i = 1; i < size; i++)
            table[i] = table[i - 1].add(point);
          const windows = Math.ceil(bits / W);
          let acc = this.ZERO;
          for (let window2 = windows - 1; window2 >= 0; window2--) {
            if (window2 !== windows - 1)
              for (let d = 0; d < W; d++)
                acc = acc.double();
            const digit = Number(n >> BigInt(window2 * W) & mask);
            let sel = table[0];
            for (let i = 1; i < size; i++)
              sel = i === digit ? table[i] : sel;
            acc = acc.add(sel);
          }
          return { p: acc, f: acc };
        }
        shouldBlind(point, cofactor) {
          if (this.randomBytes === void 0)
            return false;
          if (cofactor === _1n3)
            return true;
          if (point !== this.BASE)
            return false;
          if (this.baseCanBeBlinded === void 0)
            this.baseCanBeBlinded = this.mulUnsafe(this.BASE, this.Point.Fn.ORDER).is0();
          return this.baseCanBeBlinded;
        }
        mulSecret(point, scalar, cofactor, transform) {
          return this.shouldBlind(point, cofactor) ? this.mulCTBlinded(point, scalar, transform) : this.mulCT(point, scalar, transform);
        }
        mulUnsafe(point, scalar, transform) {
          this.assertPoint(point);
          if (!isPosBig(scalar))
            throw new Error("invalid scalar");
          const W = getWindowSize(point);
          if (W === 1 || scalar >= this.Point.Fn.ORDER)
            return mulAddUnsafe(this.Point, [point], [scalar], true);
          const precomputes = this.getWnafPrecomputes(W, point, this.bits, transform);
          return this.wnafCachedCT(precomputes, scalar).p;
        }
        // Remembers the window size used for precomputed wNAF multiplication of the given point
        // and drops any previously built tables. Usually only the base point is precomputed.
        // W=1 resets the point to the un-precomputed (table-less) paths.
        // W is additionally capped so tables stay under ~2 GiB ({@link TABLE_BYTES_MAX}).
        setWindowSize(point, W) {
          this.assertPoint(point);
          validateW(W, this.bits);
          const windows = Math.ceil((this.bits + BLIND_BITS) / W) + 1;
          validateTableBytes(windows * 2 ** (W - 1), this.Point.Fp.BYTES);
          pointWindowSizes.set(point, W);
          this.wnafPrecomputes.delete(point);
        }
        // True when a window size is set: tables themselves are built lazily on first multiply.
        hasWindowSize(point) {
          return getWindowSize(point) !== 1;
        }
      };
    }
  });

  // node_modules/@noble/curves/abstract/edwards.js
  function isEdValidXY(Fp2, CURVE, x, y) {
    const x2 = Fp2.sqr(x);
    const y2 = Fp2.sqr(y);
    const left = Fp2.add(Fp2.mul(CURVE.a, x2), y2);
    const right = Fp2.add(Fp2.ONE, Fp2.mul(CURVE.d, Fp2.mul(x2, y2)));
    return Fp2.eql(left, right);
  }
  function edwards(params, extraOpts = {}) {
    validateObject(extraOpts, {}, {}, "extraOpts");
    const opts = extraOpts;
    const validated = createCurveFields("edwards", params, opts, opts.FpFnLE);
    const { Fp: Fp2, Fn: Fn2 } = validated;
    let CURVE = validated.CURVE;
    const { h: cofactor } = CURVE;
    if (FpLegendre(Fp2, CURVE.a) !== 1)
      throw new Error("edwards: CURVE.a must be a square in Fp for complete addition formulas");
    if (FpLegendre(Fp2, CURVE.d) !== -1)
      throw new Error("edwards: CURVE.d must be a non-square in Fp for complete addition formulas");
    validateObject(opts, {}, { uvRatio: "function", randomBytes: "function" });
    const randomBytes4 = opts.randomBytes === void 0 ? randomBytes2 : opts.randomBytes;
    const MASK = _2n2 << BigInt(Fp2.BYTES * 8) - _1n4;
    function isOdd(n) {
      if (!Fp2.isOdd)
        throw new Error("Field does not have .isOdd()");
      return Fp2.isOdd(n);
    }
    const uvRatio2 = opts.uvRatio === void 0 ? (u, v) => {
      try {
        return { isValid: true, value: Fp2.sqrt(Fp2.div(u, v)) };
      } catch (e) {
        return { isValid: false, value: _0n4 };
      }
    } : opts.uvRatio;
    if (!isEdValidXY(Fp2, CURVE, CURVE.Gx, CURVE.Gy))
      throw new Error("bad curve params: generator point");
    const mulA = Fp2.eql(CURVE.a, Fp2.neg(Fp2.ONE)) ? (x) => Fp2.neg(x) : Fp2.eql(CURVE.a, Fp2.ONE) ? (x) => x : (x) => Fp2.mul(CURVE.a, x);
    function acoord(title, n, banZero = false) {
      const min = banZero ? _1n4 : _0n4;
      aInRange("coordinate " + title, n, min, MASK);
      return n;
    }
    function aedpoint(other) {
      if (!(other instanceof Point))
        throw new Error("EdwardsPoint expected");
    }
    class Point {
      static BASE = new Point(CURVE.Gx, CURVE.Gy, Fp2.ONE, Fp2.mul(CURVE.Gx, CURVE.Gy));
      static ZERO = new Point(Fp2.ZERO, Fp2.ONE, Fp2.ONE, Fp2.ZERO);
      static Fp = Fp2;
      static Fn = Fn2;
      X;
      Y;
      Z;
      T;
      constructor(X, Y, Z, T) {
        this.X = acoord("x", X);
        this.Y = acoord("y", Y);
        this.Z = acoord("z", Z, true);
        this.T = acoord("t", T);
        Object.freeze(this);
      }
      static CURVE() {
        return CURVE;
      }
      /**
       * Create one extended Edwards point from affine coordinates.
       * Does NOT validate that the point is on-curve or torsion-free.
       * Use `.assertValidity()` on adversarial inputs.
       */
      static fromAffine(p) {
        if (p instanceof Point)
          throw new Error("extended point not allowed");
        const { x, y } = p || {};
        acoord("x", x);
        acoord("y", y);
        return new Point(x, y, Fp2.ONE, Fp2.mul(x, y));
      }
      // Uses algo from RFC8032 5.1.3.
      static fromBytes(bytes, zip215 = false) {
        const len = Fp2.BYTES;
        const { a, d } = CURVE;
        bytes = copyBytes(abytes2(bytes, len, "point"));
        abool(zip215, "zip215");
        const normed = copyBytes(bytes);
        const lastByte = bytes[len - 1];
        normed[len - 1] = lastByte & ~128;
        const y = bytesToNumberLE(normed);
        const max = zip215 ? MASK : Fp2.ORDER;
        aInRange("point.y", y, _0n4, max);
        const y2 = Fp2.sqr(y);
        const u = Fp2.sub(y2, Fp2.ONE);
        const v = Fp2.sub(Fp2.mulN(d, y2), a);
        let { isValid, value: x } = uvRatio2(u, v);
        if (!isValid)
          throw new Error("bad point: invalid y coordinate");
        const isXOdd = isOdd(x);
        const isLastByteOdd = (lastByte & 128) !== 0;
        if (!zip215 && Fp2.is0(x) && isLastByteOdd)
          throw new Error("bad point: x=0 and x_0=1");
        if (isLastByteOdd !== isXOdd)
          x = Fp2.neg(x);
        return Point.fromAffine({ x, y });
      }
      static fromHex(hex, zip215 = false) {
        return Point.fromBytes(hexToBytes2(hex), zip215);
      }
      get x() {
        return this.toAffine().x;
      }
      get y() {
        return this.toAffine().y;
      }
      precompute(windowSize = 6, isLazy = true) {
        wnaf.setWindowSize(this, windowSize);
        if (!isLazy)
          this.multiply(_2n2);
        return this;
      }
      // Useful in fromAffine() - not for fromBytes(), which always created valid points.
      assertValidity() {
        const p = this;
        const { a, d } = CURVE;
        if (p.is0())
          throw new Error("bad point: ZERO");
        const { X, Y, Z, T } = p;
        const X2 = Fp2.sqr(X);
        const Y2 = Fp2.sqr(Y);
        const Z2 = Fp2.sqr(Z);
        const Z4 = Fp2.sqr(Z2);
        const aX2 = Fp2.mul(X2, a);
        const left = Fp2.mul(Fp2.add(aX2, Y2), Z2);
        const right = Fp2.add(Z4, Fp2.mul(d, Fp2.mul(X2, Y2)));
        if (!Fp2.eql(left, right))
          throw new Error("bad point: equation left != right (1)");
        const XY = Fp2.mul(X, Y);
        const ZT = Fp2.mul(Z, T);
        if (!Fp2.eql(XY, ZT))
          throw new Error("bad point: equation left != right (2)");
      }
      // Compare one point to another.
      equals(other) {
        aedpoint(other);
        const { X: X1, Y: Y1, Z: Z1 } = this;
        const { X: X2, Y: Y2, Z: Z2 } = other;
        const X1Z2 = Fp2.mul(X1, Z2);
        const X2Z1 = Fp2.mul(X2, Z1);
        const Y1Z2 = Fp2.mul(Y1, Z2);
        const Y2Z1 = Fp2.mul(Y2, Z1);
        return Fp2.eql(X1Z2, X2Z1) && Fp2.eql(Y1Z2, Y2Z1);
      }
      is0() {
        return this.equals(Point.ZERO);
      }
      negate() {
        return new Point(Fp2.neg(this.X), this.Y, this.Z, Fp2.neg(this.T));
      }
      // Fast algo for doubling Extended Point.
      // https://hyperelliptic.org/EFD/g1p/auto-twisted-extended.html#doubling-dbl-2008-hwcd
      // Cost: 4M + 4S + 1*a + 6add + 1*2.
      double() {
        const { X: X1, Y: Y1, Z: Z1 } = this;
        const A = Fp2.sqr(X1);
        const B = Fp2.sqr(Y1);
        const C = Fp2.mul(Fp2.sqr(Z1), _2n2);
        const D = mulA(A);
        const x1y1 = Fp2.addN(X1, Y1);
        const E = Fp2.sub(Fp2.subN(Fp2.sqr(x1y1), A), B);
        const G = Fp2.addN(D, B);
        const F = Fp2.subN(G, C);
        const H = Fp2.subN(D, B);
        const X3 = Fp2.mul(E, F);
        const Y3 = Fp2.mul(G, H);
        const T3 = Fp2.mul(E, H);
        const Z3 = Fp2.mul(F, G);
        return new Point(X3, Y3, Z3, T3);
      }
      // Fast algo for adding 2 Extended Points.
      // https://hyperelliptic.org/EFD/g1p/auto-twisted-extended.html#addition-add-2008-hwcd
      // Cost: 9M + 1*a + 1*d + 7add.
      add(other) {
        aedpoint(other);
        const { d } = CURVE;
        const { X: X1, Y: Y1, Z: Z1, T: T1 } = this;
        const { X: X2, Y: Y2, Z: Z2, T: T2 } = other;
        const A = Fp2.mul(X1, X2);
        const B = Fp2.mul(Y1, Y2);
        const C = Fp2.mul(Fp2.mulN(T1, d), T2);
        const D = Fp2.mul(Z1, Z2);
        const E = Fp2.sub(Fp2.subN(Fp2.mulN(Fp2.addN(X1, Y1), Fp2.addN(X2, Y2)), A), B);
        const F = Fp2.subN(D, C);
        const G = Fp2.addN(D, C);
        const H = Fp2.sub(B, mulA(A));
        const X3 = Fp2.mul(E, F);
        const Y3 = Fp2.mul(G, H);
        const T3 = Fp2.mul(E, H);
        const Z3 = Fp2.mul(F, G);
        return new Point(X3, Y3, Z3, T3);
      }
      subtract(other) {
        aedpoint(other);
        return this.add(other.negate());
      }
      // Constant-time multiplication.
      multiply(scalar) {
        if (!Fn2.isValidNot0(scalar))
          throw new RangeError("invalid scalar: expected 1 <= sc < curve.n");
        const { p, f } = wnaf.mulSecret(this, scalar, cofactor, normalize);
        return normalize([p, f])[0];
      }
      // Non-constant-time multiplication. Uses double-and-add algorithm.
      // It's faster, but should only be used when you don't care about
      // an exposed private key e.g. sig verification.
      // Keeps the same subgroup-scalar contract: 0 is allowed for public-scalar callers, but
      // n and larger values are rejected instead of being reduced mod n to the identity point.
      multiplyUnsafe(scalar) {
        if (!Fn2.isValid(scalar))
          throw new RangeError("invalid scalar: expected 0 <= sc < curve.n");
        if (scalar === _0n4)
          return Point.ZERO;
        if (this.is0() || scalar === _1n4)
          return this;
        return wnaf.mulUnsafe(this, scalar, normalize);
      }
      // Checks if point is of small order.
      // If you add something to small order point, you will have "dirty"
      // point with torsion component.
      // Clears cofactor and checks if the result is 0.
      isSmallOrder() {
        return this.clearCofactor().is0();
      }
      // Multiplies point by curve order and checks if the result is 0.
      // Returns `false` is the point is dirty.
      isTorsionFree() {
        return wnaf.mulUnsafe(this, CURVE.n).is0();
      }
      // Converts Extended point to default (x, y) coordinates.
      // Can accept precomputed Z^-1 - for example, from invertBatch.
      toAffine(invertedZ) {
        const p = this;
        let iz = invertedZ;
        if (iz != null && typeof iz !== "bigint")
          throw new TypeError('"invertedZ" expected bigint, got type=' + typeof iz);
        const { X, Y, Z } = p;
        const is0 = p.is0();
        if (iz == null)
          iz = is0 ? Fp2.create(_8n2) : Fp2.inv(Z);
        const x = Fp2.mul(X, iz);
        const y = Fp2.mul(Y, iz);
        const zz = Fp2.mul(Z, iz);
        if (is0)
          return { x: Fp2.ZERO, y: Fp2.ONE };
        if (!Fp2.eql(zz, Fp2.ONE))
          throw new Error("invZ was invalid");
        return { x, y };
      }
      clearCofactor() {
        if (cofactor === _1n4)
          return this;
        if (cofactor === _2n2)
          return this.double();
        if (cofactor === _4n3)
          return this.double().double();
        if (cofactor === _8n2)
          return this.double().double().double();
        return this.multiplyUnsafe(cofactor);
      }
      toBytes() {
        const { x, y } = this.toAffine();
        const bytes = Fp2.toBytes(y);
        bytes[bytes.length - 1] |= isOdd(x) ? 128 : 0;
        return bytes;
      }
      toHex() {
        return bytesToHex2(this.toBytes());
      }
      toString() {
        return `<Point ${this.is0() ? "ZERO" : this.toHex()}>`;
      }
    }
    const normalize = (points) => normalizeZ(Point, points);
    const wnaf = new ScalarMultiplier(Point, randomBytes4);
    if (wnaf.bits >= 6)
      Point.BASE.precompute(6);
    Object.freeze(Point.prototype);
    Object.freeze(Point);
    return Point;
  }
  function eddsa(Point, cHash, eddsaOpts = {}) {
    validatePointCons(Point);
    if (typeof cHash !== "function")
      throw new Error('"hash" function param is required');
    const hash = cHash;
    const opts = eddsaOpts;
    validateObject(opts, {}, {
      adjustScalarBytes: "function",
      randomBytes: "function",
      domain: "function",
      prehash: "function",
      zip215: "boolean",
      mapToCurve: "function",
      toMontgomery: "function",
      toMontgomerySecret: "function"
    });
    const { prehash } = opts;
    const { BASE, Fp: Fp2, Fn: Fn2 } = Point;
    const outputLen = hash.outputLen;
    const expectedLen = 2 * Fp2.BYTES;
    if (outputLen !== void 0) {
      asafenumber(outputLen, "hash.outputLen");
      if (outputLen !== expectedLen)
        throw new Error(`hash.outputLen must be ${expectedLen}, got ${outputLen}`);
    }
    const randomBytes4 = opts.randomBytes === void 0 ? randomBytes2 : opts.randomBytes;
    const toMontgomery2 = opts.toMontgomery;
    const toMontgomerySecret2 = opts.toMontgomerySecret;
    const adjustScalarBytes2 = opts.adjustScalarBytes === void 0 ? (bytes) => bytes : opts.adjustScalarBytes;
    const domain = opts.domain === void 0 ? (data, ctx, phflag) => {
      abool(phflag, "phflag");
      if (ctx.length || phflag)
        throw new Error("Contexts/pre-hash are not supported");
      return data;
    } : opts.domain;
    function modN_LE(hash2) {
      return Fn2.create(bytesToNumberLE(hash2));
    }
    function getPrivateScalar(key) {
      const len = lengths.secretKey;
      abytes2(key, lengths.secretKey, "secretKey");
      const hashed = abytes2(hash(key), 2 * len, "hashedSecretKey");
      const head = adjustScalarBytes2(hashed.slice(0, len));
      const prefix = hashed.slice(len, 2 * len);
      const scalar = modN_LE(head);
      return { head, prefix, scalar };
    }
    function getExtendedPublicKey(secretKey) {
      const { head, prefix, scalar } = getPrivateScalar(secretKey);
      const point = BASE.multiply(scalar);
      const pointBytes = point.toBytes();
      return { head, prefix, scalar, point, pointBytes };
    }
    function getPublicKey(secretKey) {
      return getExtendedPublicKey(secretKey).pointBytes;
    }
    function hashDomainToScalar(context = Uint8Array.of(), ...msgs) {
      const msg = concatBytes2(...msgs);
      return modN_LE(hash(domain(msg, abytes2(context, void 0, "context"), !!prehash)));
    }
    function sign(msg, secretKey, options = {}) {
      validateObject(options, {}, {}, "options");
      msg = copyBytes(abytes2(msg, void 0, "message"));
      if (prehash)
        msg = prehash(msg);
      const { prefix, scalar, pointBytes } = getExtendedPublicKey(secretKey);
      const r = hashDomainToScalar(options.context, prefix, msg);
      const R = BASE.multiply(r).toBytes();
      const k = hashDomainToScalar(options.context, R, pointBytes, msg);
      const s = Fn2.create(r + k * scalar);
      if (!Fn2.isValid(s))
        throw new Error("sign failed: invalid s");
      const rs = concatBytes2(R, Fn2.toBytes(s));
      return abytes2(rs, lengths.signature, "result");
    }
    const verifyOpts = {
      zip215: opts.zip215
    };
    function verify(sig, msg, publicKey, options = verifyOpts) {
      validateObject(options);
      const { context } = options;
      const zip215 = options.zip215 === void 0 ? !!verifyOpts.zip215 : options.zip215;
      const len = lengths.signature;
      sig = abytes2(sig, len, "signature");
      msg = abytes2(msg, void 0, "message");
      publicKey = abytes2(publicKey, lengths.publicKey, "publicKey");
      if (zip215 !== void 0)
        abool(zip215, "zip215");
      if (prehash)
        msg = prehash(msg);
      const mid = len / 2;
      const r = sig.subarray(0, mid);
      const s = bytesToNumberLE(sig.subarray(mid, len));
      let A, R, SB;
      try {
        A = Point.fromBytes(publicKey, zip215);
        R = Point.fromBytes(r, zip215);
        SB = BASE.multiplyUnsafe(s);
      } catch (error) {
        return false;
      }
      if (!zip215 && A.isSmallOrder())
        return false;
      const k = hashDomainToScalar(context, r, publicKey, msg);
      const RkA = R.add(A.multiplyUnsafe(k));
      return RkA.subtract(SB).clearCofactor().is0();
    }
    const _size = Fp2.BYTES;
    const lengths = {
      secretKey: _size,
      publicKey: _size,
      signature: 2 * _size,
      seed: _size
    };
    function randomSecretKey(seed) {
      seed = seed === void 0 ? randomBytes4(lengths.seed) : seed;
      return abytes2(seed, lengths.seed, "seed");
    }
    function isValidSecretKey(key) {
      return isBytes2(key) && key.length === lengths.secretKey;
    }
    function isValidPublicKey(key, zip215) {
      try {
        return !!Point.fromBytes(key, zip215 === void 0 ? verifyOpts.zip215 : zip215);
      } catch (error) {
        return false;
      }
    }
    const utils = {
      getExtendedPublicKey,
      randomSecretKey,
      isValidSecretKey,
      isValidPublicKey,
      /** Converts an Edwards public key to a companion Montgomery public key. */
      toMontgomery(publicKey) {
        if (toMontgomery2 === void 0)
          throw new Error("Montgomery conversion is not supported for this curve");
        return toMontgomery2(Point.fromBytes(publicKey));
      },
      toMontgomerySecret(secretKey) {
        if (toMontgomerySecret2 === void 0)
          throw new Error("Montgomery conversion is not supported for this curve");
        return toMontgomerySecret2(secretKey);
      }
    };
    Object.freeze(lengths);
    Object.freeze(utils);
    return Object.freeze({
      keygen: createKeygen(randomSecretKey, getPublicKey),
      getPublicKey,
      sign,
      verify,
      utils,
      Point,
      lengths
    });
  }
  var _0n4, _1n4, _2n2, _4n3, _8n2, PrimeEdwardsPoint;
  var init_edwards = __esm({
    "node_modules/@noble/curves/abstract/edwards.js"() {
      init_utils2();
      init_curve();
      init_modular();
      /*! noble-curves - MIT License (c) 2022 Paul Miller (paulmillr.com) */
      _0n4 = /* @__PURE__ */ BigInt(0);
      _1n4 = /* @__PURE__ */ BigInt(1);
      _2n2 = /* @__PURE__ */ BigInt(2);
      _4n3 = /* @__PURE__ */ BigInt(4);
      _8n2 = /* @__PURE__ */ BigInt(8);
      PrimeEdwardsPoint = class {
        static BASE;
        static ZERO;
        static Fp;
        static Fn;
        ep;
        /**
         * Wrap one internal Edwards representative directly.
         * This is not a canonical encoding boundary: alternate Edwards
         * representatives may still describe the same abstract wrapper element.
         */
        constructor(ep) {
          this.ep = ep;
        }
        // Static methods that must be implemented by subclasses
        static fromBytes(_bytes) {
          notImplemented();
        }
        static fromHex(_hex) {
          notImplemented();
        }
        get x() {
          return this.toAffine().x;
        }
        get y() {
          return this.toAffine().y;
        }
        // Common implementations
        clearCofactor() {
          return this;
        }
        assertValidity() {
          this.ep.assertValidity();
        }
        /**
         * Return affine coordinates of the current internal Edwards representative.
         * This is a convenience helper, not a canonical Ristretto/Decaf encoding.
         * Equal abstract elements may expose different `x` / `y`; use
         * `toBytes()` / `fromBytes()` for canonical roundtrips.
         */
        toAffine(invertedZ) {
          return this.ep.toAffine(invertedZ);
        }
        toHex() {
          return bytesToHex2(this.toBytes());
        }
        toString() {
          return this.toHex();
        }
        isTorsionFree() {
          return true;
        }
        isSmallOrder() {
          return false;
        }
        add(other) {
          this.assertSame(other);
          return this.init(this.ep.add(other.ep));
        }
        subtract(other) {
          this.assertSame(other);
          return this.init(this.ep.subtract(other.ep));
        }
        multiply(scalar) {
          return this.init(this.ep.multiply(scalar));
        }
        multiplyUnsafe(scalar) {
          return this.init(this.ep.multiplyUnsafe(scalar));
        }
        double() {
          return this.init(this.ep.double());
        }
        negate() {
          return this.init(this.ep.negate());
        }
        precompute(windowSize, isLazy) {
          this.ep.precompute(windowSize, isLazy);
          return this;
        }
      };
    }
  });

  // node_modules/@noble/curves/abstract/fft.js
  function checkU32(n, title = "n") {
    if (typeof n !== "number")
      throw new TypeError(`wrong u32 integer "${title}": expected number, got type=${typeof n}`);
    if (!Number.isSafeInteger(n) || n < 0 || n > 4294967295)
      throw new RangeError(`wrong u32 integer "${title}": expected 0..4294967295, got ${n}`);
    return n;
  }
  function isPowerOfTwo(x) {
    checkU32(x, "x");
    return (x & x - 1) === 0 && x !== 0;
  }
  function nextPowerOfTwo(n) {
    checkU32(n);
    if (n <= 1)
      return 1;
    if (n > 2147483648)
      throw new Error("nextPowerOfTwo overflow: result does not fit u32");
    return 1 << log2(n - 1) + 1 >>> 0;
  }
  function log2(n) {
    checkU32(n);
    return 31 - Math.clz32(n);
  }
  function poly(field, roots, create, fft, length) {
    validateField(field);
    const F = field;
    const _create = create || ((len, elm) => new Array(len).fill(elm ?? F.ZERO));
    const isPoly = (x) => {
      if (Array.isArray(x))
        return true;
      if (!ArrayBuffer.isView(x))
        return false;
      const v = x;
      return typeof v.length === "number" && typeof v.slice === "function" && typeof v[Symbol.iterator] === "function";
    };
    const checkPoly = (title, value) => {
      if (!isPoly(value))
        throw new TypeError(`"${title}" expected polynomial, got type=${typeof value}`);
    };
    const checkLength = (a, b) => {
      checkPoly("a", a);
      const L = a.length;
      if (b !== void 0) {
        checkPoly("b", b);
        if (b.length !== L)
          throw new Error(`poly: mismatched lengths ${L} vs ${b.length}`);
      }
      if (length !== void 0 && L !== length)
        throw new Error(`poly: expected fixed length ${length}, got ${L}`);
      return L;
    };
    function findOmegaIndex(x, n, brp = false, weights) {
      if (!isPowerOfTwo(n))
        throw new Error("poly.lagrange: expected power of two length, got " + n);
      const omega = weights || (brp ? roots.brp(log2(n)) : roots.roots(log2(n)));
      for (let i = 0; i < n; i++)
        if (F.eql(x, omega[i]))
          return i;
      return -1;
    }
    return {
      roots,
      create: _create,
      length,
      extend: (a, len) => {
        checkLength(a);
        const out = _create(len, F.ZERO);
        for (let i = 0; i < Math.min(a.length, len); i++)
          out[i] = a[i];
        return out;
      },
      degree: (a) => {
        checkLength(a);
        for (let i = a.length - 1; i >= 0; i--)
          if (!F.is0(a[i]))
            return i;
        return -1;
      },
      add: (a, b) => {
        const len = checkLength(a, b);
        const out = _create(len);
        for (let i = 0; i < len; i++)
          out[i] = F.add(a[i], b[i]);
        return out;
      },
      sub: (a, b) => {
        const len = checkLength(a, b);
        const out = _create(len);
        for (let i = 0; i < len; i++)
          out[i] = F.sub(a[i], b[i]);
        return out;
      },
      dot: (a, b) => {
        const len = checkLength(a, b);
        const out = _create(len);
        for (let i = 0; i < len; i++)
          out[i] = F.mul(a[i], b[i]);
        return out;
      },
      mul: (a, b) => {
        if (isPoly(b)) {
          const len = checkLength(a, b);
          if (fft) {
            const A = fft.direct(a, false, true);
            const B = fft.direct(b, false, true);
            for (let i = 0; i < A.length; i++)
              A[i] = F.mul(A[i], B[i]);
            return fft.inverse(A, true, false);
          } else {
            const res = _create(len);
            for (let i = 0; i < len; i++) {
              for (let j = 0; j < len; j++) {
                const k = (i + j) % len;
                res[k] = F.add(res[k], F.mul(a[i], b[j]));
              }
            }
            return res;
          }
        } else {
          const out = _create(checkLength(a));
          for (let i = 0; i < out.length; i++)
            out[i] = F.mul(a[i], b);
          return out;
        }
      },
      convolve(a, b) {
        checkPoly("a", a);
        checkPoly("b", b);
        const len = nextPowerOfTwo(a.length + b.length - 1);
        return this.mul(this.extend(a, len), this.extend(b, len));
      },
      shift(p, factor) {
        checkPoly("p", p);
        const out = _create(p.length);
        if (length !== void 0 && p.length !== length)
          throw new Error(`poly: expected fixed length ${length}, got ${p.length}`);
        if (!p.length)
          return out;
        out[0] = p[0];
        for (let i = 1, power = F.ONE; i < p.length; i++) {
          power = F.mul(power, factor);
          out[i] = F.mul(p[i], power);
        }
        return out;
      },
      clone: (a) => {
        checkLength(a);
        const out = _create(a.length);
        for (let i = 0; i < a.length; i++)
          out[i] = a[i];
        return out;
      },
      eval: (a, basis) => {
        checkLength(a, basis);
        let acc = F.ZERO;
        for (let i = 0; i < a.length; i++)
          acc = F.add(acc, F.mul(a[i], basis[i]));
        return acc;
      },
      monomial: {
        basis: (x, n) => {
          const out = _create(n);
          let pow3 = F.ONE;
          for (let i = 0; i < n; i++) {
            out[i] = pow3;
            pow3 = F.mul(pow3, x);
          }
          return out;
        },
        eval: (a, x) => {
          checkLength(a);
          let acc = F.ZERO;
          for (let i = a.length - 1; i >= 0; i--)
            acc = F.add(F.mul(acc, x), a[i]);
          return acc;
        }
      },
      lagrange: {
        basis: (x, n, brp = false, weights) => {
          if (!isPowerOfTwo(n))
            throw new Error("poly.lagrange: expected power of two length, got " + n);
          const bits = log2(n);
          const cache = weights || (brp ? roots.brp(bits) : roots.roots(bits));
          const out = _create(n);
          const idx = findOmegaIndex(x, n, brp, weights);
          if (idx !== -1) {
            out[idx] = F.ONE;
            return out;
          }
          const tm = F.pow(x, BigInt(n));
          const c = F.mul(F.sub(tm, F.ONE), F.inv(BigInt(n)));
          const denom = _create(n);
          for (let i = 0; i < n; i++)
            denom[i] = F.sub(x, cache[i]);
          const inv = F.invertBatch(denom);
          for (let i = 0; i < n; i++)
            out[i] = F.mul(c, F.mul(cache[i], inv[i]));
          return out;
        },
        eval(a, x, brp = false) {
          checkLength(a);
          const idx = findOmegaIndex(x, a.length, brp);
          if (idx !== -1)
            return a[idx];
          const L = this.basis(x, a.length, brp);
          let acc = F.ZERO;
          for (let i = 0; i < a.length; i++)
            if (!F.is0(a[i]))
              acc = F.add(acc, F.mul(a[i], L[i]));
          return acc;
        }
      },
      vanishing(roots2) {
        checkPoly("roots", roots2);
        if (length !== void 0 && roots2.length !== length)
          throw new Error(`poly: expected fixed length ${length}, got ${roots2.length}`);
        const out = _create(roots2.length + 1, F.ZERO);
        out[0] = F.ONE;
        for (const r of roots2) {
          const neg = F.neg(r);
          for (let j = out.length - 1; j > 0; j--)
            out[j] = F.add(F.mul(out[j], neg), out[j - 1]);
          out[0] = F.mul(out[0], neg);
        }
        return out;
      }
    };
  }
  var init_fft = __esm({
    "node_modules/@noble/curves/abstract/fft.js"() {
      init_modular();
    }
  });

  // node_modules/@noble/curves/abstract/hash-to-curve.js
  function i2osp(value, length) {
    asafenumber(value);
    asafenumber(length);
    if (length < 0 || length > 4)
      throw new Error("invalid I2OSP length: " + length);
    if (value < 0 || value > 2 ** (8 * length) - 1)
      throw new Error("invalid I2OSP input: " + value);
    const res = Array.from({ length }).fill(0);
    for (let i = length - 1; i >= 0; i--) {
      res[i] = value & 255;
      value >>>= 8;
    }
    return new Uint8Array(res);
  }
  function strxor(a, b) {
    const arr = new Uint8Array(a.length);
    for (let i = 0; i < a.length; i++) {
      arr[i] = a[i] ^ b[i];
    }
    return arr;
  }
  function normDST(DST) {
    if (!isBytes2(DST) && typeof DST !== "string")
      throw new Error("DST must be Uint8Array or ascii string");
    const dst = typeof DST === "string" ? asciiToBytes(DST) : DST;
    if (dst.length === 0)
      throw new Error("DST must be non-empty");
    return dst;
  }
  function expand_message_xmd(msg, DST, lenInBytes, H) {
    abytes2(msg);
    asafenumber(lenInBytes);
    if (typeof H !== "function")
      throw new Error("expand_message_xmd: expected hash function");
    asafenumber(H.outputLen, "hash.outputLen");
    asafenumber(H.blockLen, "hash.blockLen");
    DST = normDST(DST);
    if (DST.length > 255)
      DST = H(concatBytes2(asciiToBytes("H2C-OVERSIZE-DST-"), DST));
    const { outputLen: b_in_bytes, blockLen: r_in_bytes } = H;
    const ell = Math.ceil(lenInBytes / b_in_bytes);
    if (lenInBytes > 65535 || ell > 255)
      throw new Error("expand_message_xmd: invalid lenInBytes");
    const DST_prime = concatBytes2(DST, i2osp(DST.length, 1));
    const Z_pad = new Uint8Array(r_in_bytes);
    const l_i_b_str = i2osp(lenInBytes, 2);
    const b = new Array(ell);
    const b_0 = H(concatBytes2(Z_pad, msg, l_i_b_str, i2osp(0, 1), DST_prime));
    b[0] = H(concatBytes2(b_0, i2osp(1, 1), DST_prime));
    for (let i = 1; i < ell; i++) {
      const args = [strxor(b_0, b[i - 1]), i2osp(i + 1, 1), DST_prime];
      b[i] = H(concatBytes2(...args));
    }
    const pseudo_random_bytes = concatBytes2(...b);
    return pseudo_random_bytes.slice(0, lenInBytes);
  }
  function expand_message_xof(msg, DST, lenInBytes, k, H) {
    abytes2(msg);
    asafenumber(lenInBytes);
    asafenumber(k, "k");
    if (k < 0)
      throw new Error("expand_message_xof: invalid k");
    if (typeof H !== "function")
      throw new Error("expand_message_xof: expected XOF function");
    if (typeof H.create !== "function")
      throw new Error("expand_message_xof: expected XOF create");
    DST = normDST(DST);
    if (lenInBytes < 0 || lenInBytes > 65535)
      throw new Error("expand_message_xof: invalid lenInBytes");
    if (DST.length > 255) {
      const dkLen = Math.ceil(2 * k / 8);
      DST = H.create({ dkLen }).update(asciiToBytes("H2C-OVERSIZE-DST-")).update(DST).digest();
    }
    if (DST.length > 255)
      throw new Error("expand_message_xof: invalid DST");
    return H.create({ dkLen: lenInBytes }).update(msg).update(i2osp(lenInBytes, 2)).update(DST).update(i2osp(DST.length, 1)).digest();
  }
  function hash_to_field(msg, count, options) {
    validateObject(options, {
      p: "bigint",
      m: "number",
      k: "number",
      hash: "function"
    });
    const { p, k, m, hash, expand, DST } = options;
    asafenumber(hash.outputLen, "valid hash");
    abytes2(msg);
    asafenumber(count);
    asafenumber(m, "m");
    asafenumber(k, "k");
    if (p <= BigInt(1))
      throw new Error("hash_to_field: expected valid field characteristic");
    if (count < 1)
      throw new Error("hash_to_field: expected count >= 1");
    if (m < 1)
      throw new Error("hash_to_field: expected m >= 1");
    if (k < 0)
      throw new Error("hash_to_field: invalid k");
    const log2p = p.toString(2).length;
    const L = Math.ceil((log2p + k) / 8);
    const len_in_bytes = count * m * L;
    let prb;
    if (expand === "xmd") {
      prb = expand_message_xmd(msg, DST, len_in_bytes, hash);
    } else if (expand === "xof") {
      prb = expand_message_xof(msg, DST, len_in_bytes, k, hash);
    } else if (expand === "_internal_pass") {
      prb = msg;
    } else {
      throw new Error('expand must be "xmd" or "xof"');
    }
    const u = new Array(count);
    for (let i = 0; i < count; i++) {
      const e = new Array(m);
      for (let j = 0; j < m; j++) {
        const elm_offset = L * (j + i * m);
        const tv = prb.subarray(elm_offset, elm_offset + L);
        e[j] = mod(os2ip(tv), p);
      }
      u[i] = e;
    }
    return u;
  }
  function createHasher2(Point, mapToCurve, defaults) {
    if (typeof mapToCurve !== "function")
      throw new Error("mapToCurve() must be defined");
    validateObject(defaults);
    const snapshot = (src) => Object.freeze({
      ...src,
      DST: isBytes2(src.DST) ? copyBytes(src.DST) : src.DST,
      ...src.encodeDST === void 0 ? {} : { encodeDST: isBytes2(src.encodeDST) ? copyBytes(src.encodeDST) : src.encodeDST }
    });
    const safeDefaults = snapshot(defaults);
    const dstOverride = (options) => options && options.DST !== void 0 ? { DST: options.DST } : void 0;
    function map(num) {
      return Point.fromAffine(mapToCurve(num));
    }
    function clear(initial) {
      const P = initial.clearCofactor();
      if (P.equals(Point.ZERO))
        return Point.ZERO;
      P.assertValidity();
      return P;
    }
    return Object.freeze({
      get defaults() {
        return snapshot(safeDefaults);
      },
      Point,
      hashToCurve(msg, options) {
        const opts = Object.assign({}, safeDefaults, dstOverride(options));
        const u = hash_to_field(msg, 2, opts);
        const u0 = map(u[0]);
        const u1 = map(u[1]);
        return clear(u0.add(u1));
      },
      encodeToCurve(msg, options) {
        const optsDst = safeDefaults.encodeDST === void 0 ? {} : { DST: safeDefaults.encodeDST };
        const opts = Object.assign({}, safeDefaults, optsDst, dstOverride(options));
        const u = hash_to_field(msg, 1, opts);
        const u0 = map(u[0]);
        return clear(u0);
      },
      /** See {@link H2CHasher} */
      mapToCurve(scalars) {
        if (safeDefaults.m === 1) {
          if (typeof scalars !== "bigint")
            throw new Error("expected bigint (m=1)");
          return clear(map([scalars]));
        }
        if (!Array.isArray(scalars))
          throw new Error("expected array of bigints");
        if (scalars.length !== safeDefaults.m)
          throw new Error(`expected array of ${safeDefaults.m} bigints`);
        for (const i of scalars)
          if (typeof i !== "bigint")
            throw new Error("expected array of bigints");
        return clear(map(scalars));
      },
      // hash_to_scalar can produce 0: https://www.rfc-editor.org/errata/eid8393
      // RFC 9380, draft-irtf-cfrg-bbs-signatures-08. Default scalar DST is the shared generic
      // `HashToScalar-` prefix above unless the caller overrides it per invocation.
      hashToScalar(msg, options) {
        const N = Point.Fn.ORDER;
        const opts = Object.assign({}, safeDefaults, { DST: _DST_scalar }, dstOverride(options), {
          p: N,
          m: 1
        });
        return hash_to_field(msg, 1, opts)[0][0];
      }
    });
  }
  var os2ip, _DST_scalar;
  var init_hash_to_curve = __esm({
    "node_modules/@noble/curves/abstract/hash-to-curve.js"() {
      init_utils2();
      init_modular();
      os2ip = bytesToNumberBE;
      _DST_scalar = "HashToScalar-";
    }
  });

  // node_modules/@noble/curves/abstract/frost.js
  function createFROST(opts) {
    validateObject(opts, {
      name: "string",
      hash: "function"
    }, {
      hashToScalar: "function",
      validatePoint: "function",
      parsePublicKey: "function",
      adjustScalar: "function",
      adjustPoint: "function",
      challenge: "function",
      adjustNonces: "function",
      adjustSecret: "function",
      adjustPublic: "function",
      adjustGroupCommitmentShare: "function",
      adjustTx: "object",
      adjustDKG: "function"
    });
    validatePointCons(opts.Point);
    const { Point, validatePoint, parsePublicKey, adjustScalar, adjustPoint: adjustPointHook, challenge, adjustNonces, adjustSecret, adjustPublic, adjustGroupCommitmentShare, adjustDKG } = opts;
    const Fn2 = opts.Fn === void 0 ? Point.Fn : opts.Fn;
    const adjustTx = opts.adjustTx === void 0 ? void 0 : { encode: opts.adjustTx.encode, decode: opts.adjustTx.decode };
    if (adjustTx)
      validateObject(adjustTx, { encode: "function", decode: "function" });
    const hashBytes = opts.hash;
    const hashToScalar = opts.hashToScalar === void 0 ? (msg, opts2 = { DST: new Uint8Array() }) => {
      const t2 = hashBytes(concatBytes2(opts2.DST, msg));
      return Fn2.create(Fn2.isLE ? bytesToNumberLE(t2) : bytesToNumberBE(t2));
    } : opts.hashToScalar;
    const H1Prefix = utf8ToBytes(opts.H1 !== void 0 ? opts.H1 : opts.name + "rho");
    const H2Prefix = utf8ToBytes(opts.H2 !== void 0 ? opts.H2 : opts.name + "chal");
    const H3Prefix = utf8ToBytes(opts.H3 !== void 0 ? opts.H3 : opts.name + "nonce");
    const H4Prefix = utf8ToBytes(opts.H4 !== void 0 ? opts.H4 : opts.name + "msg");
    const H5Prefix = utf8ToBytes(opts.H5 !== void 0 ? opts.H5 : opts.name + "com");
    const HDKGPrefix = utf8ToBytes(opts.HDKG !== void 0 ? opts.HDKG : opts.name + "dkg");
    const HIDPrefix = utf8ToBytes(opts.HID !== void 0 ? opts.HID : opts.name + "id");
    const H1 = (msg) => hashToScalar(msg, { DST: H1Prefix });
    const H2 = (msg) => hashToScalar(msg, { DST: H2Prefix });
    const H3 = (msg) => hashToScalar(msg, { DST: H3Prefix });
    const H4 = (msg) => hashBytes(concatBytes2(H4Prefix, msg));
    const H5 = (msg) => hashBytes(concatBytes2(H5Prefix, msg));
    const HDKG = (msg) => hashToScalar(msg, { DST: HDKGPrefix });
    const HID = (msg) => hashToScalar(msg, { DST: HIDPrefix });
    const randomScalar = (rng = randomBytes2) => {
      if (typeof rng !== "function")
        throw new TypeError('"rng" expected function, got type=' + typeof rng);
      const t2 = mapHashToField(rng(getMinHashLength(Fn2.ORDER)), Fn2.ORDER, Fn2.isLE);
      return Fn2.isLE ? bytesToNumberLE(t2) : bytesToNumberBE(t2);
    };
    const serializePoint = (p) => p.toBytes();
    const validatePublicPoint = (p) => {
      p.assertValidity();
      if (p.is0())
        throw new Error("invalid point: identity");
      if (!p.isTorsionFree())
        throw new Error("bad point: not in prime-order subgroup");
      if (validatePoint)
        validatePoint(p);
      return p;
    };
    const parsePoint = (bytes) => validatePublicPoint(Point.fromBytes(bytes));
    const nonceCommitments = (identifier, nonces) => ({
      identifier,
      hiding: serializePoint(Point.BASE.multiply(Fn2.fromBytes(nonces.hiding))),
      binding: serializePoint(Point.BASE.multiply(Fn2.fromBytes(nonces.binding)))
    });
    const adjustPoint = adjustPointHook === void 0 ? (n) => n : adjustPointHook;
    const validateIdentifier = (n) => {
      if (!Fn2.isValid(n) || Fn2.is0(n))
        throw new Error("Invalid identifier " + n);
      return n;
    };
    const serializeIdentifier = (id) => bytesToHex2(Fn2.toBytes(validateIdentifier(id)));
    const parseIdentifier = (id, title = "identifier") => {
      astring(id, title);
      const n = validateIdentifier(Fn2.fromBytes(hexToBytes2(id)));
      if (serializeIdentifier(n) !== id)
        throw new Error("expected canonical identifier hex");
      return n;
    };
    const copyRound1Package = (p) => ({
      identifier: serializeIdentifier(parseIdentifier(p.identifier)),
      commitment: p.commitment.map((c) => copyBytes(c)),
      proofOfKnowledge: copyBytes(p.proofOfKnowledge)
    });
    const canonicalRound1Packages = (packages) => {
      const snapshot = packages.map(copyRound1Package);
      snapshot.sort((a, b) => {
        const ai = parseIdentifier(a.identifier);
        const bi = parseIdentifier(b.identifier);
        return ai < bi ? -1 : ai > bi ? 1 : 0;
      });
      return snapshot;
    };
    const equalRound1Transcripts = (a, b) => {
      if (a.length !== b.length)
        return false;
      for (let i = 0; i < a.length; i++) {
        const p = a[i];
        const q = b[i];
        if (p.identifier !== q.identifier || p.commitment.length !== q.commitment.length)
          return false;
        for (let j = 0; j < p.commitment.length; j++) {
          if (!equalBytes(p.commitment[j], q.commitment[j]))
            return false;
        }
        if (!equalBytes(p.proofOfKnowledge, q.proofOfKnowledge))
          return false;
      }
      return true;
    };
    const Signature = {
      // RFC 9591 Appendix A encodes signatures canonically as
      // SerializeElement(R) || SerializeScalar(z).
      encode: (R, z) => {
        let res = concatBytes2(serializePoint(R), Fn2.toBytes(z));
        if (adjustTx)
          res = adjustTx.encode(res);
        return res;
      },
      decode: (sig) => {
        if (adjustTx)
          sig = adjustTx.decode(sig);
        const Rbytes = sig.subarray(0, -Fn2.BYTES);
        const R = parsePoint(Rbytes);
        if (serializePoint(R).length !== Rbytes.length)
          throw new Error("invalid signature encoding");
        const z = Fn2.fromBytes(sig.subarray(-Fn2.BYTES));
        return { R, z };
      }
    };
    const genPointScalarPair = (rng = randomBytes2) => {
      let n = randomScalar(rng);
      if (adjustScalar)
        n = adjustScalar(n);
      let p = Point.BASE.multiply(n);
      return { scalar: n, point: p };
    };
    const nrErr = "roots are unavailable in FROST polynomial mode";
    const noRoots = {
      info: { G: Fn2.ZERO, oddFactor: Fn2.ZERO, powerOfTwo: 0 },
      roots() {
        throw new Error(nrErr);
      },
      brp() {
        throw new Error(nrErr);
      },
      inverse() {
        throw new Error(nrErr);
      },
      omega() {
        throw new Error(nrErr);
      },
      clear() {
      }
    };
    const Poly = poly(Fn2, noRoots);
    const msm = (points, scalars) => mulAddUnsafe(Point, points, scalars);
    const polynomialEvaluate = (x, coeffs) => {
      if (!coeffs.length)
        throw new Error("empty coefficients");
      return Poly.monomial.eval(coeffs, x);
    };
    const deriveInterpolatingValue = (L, xi) => {
      const err = "invalid parameters";
      if (!L.some((x) => Fn2.eql(x, xi)))
        throw new Error(err);
      const Lset = new Set(L);
      if (Lset.size !== L.length)
        throw new Error(err);
      if (!Lset.has(xi))
        throw new Error(err);
      let num = Fn2.ONE;
      let den = Fn2.ONE;
      for (const x of L) {
        if (Fn2.eql(x, xi))
          continue;
        num = Fn2.mul(num, x);
        den = Fn2.mul(den, Fn2.sub(x, xi));
      }
      return Fn2.div(num, den);
    };
    const evalutateVSS = (identifier, commitment) => {
      const monomial = Poly.monomial.basis(identifier, commitment.length);
      return msm(commitment, monomial);
    };
    const generateSecretPolynomial = (signers, secret, coeffs, rng = randomBytes2) => {
      validateSigners(signers);
      if (secret !== void 0)
        abytes2(secret, Fn2.BYTES, "secret");
      if (coeffs !== void 0)
        aarray(coeffs, "coeffs");
      if (typeof rng !== "function")
        throw new TypeError('"rng" expected function, got type=' + typeof rng);
      const secretScalar = secret === void 0 ? randomScalar(rng) : Fn2.fromBytes(secret);
      if (!coeffs) {
        coeffs = [];
        for (let i = 0; i < signers.min - 1; i++)
          coeffs.push(randomScalar(rng));
      }
      if (coeffs.length !== signers.min - 1)
        throw new Error("wrong coefficients length");
      const coefficients = [secretScalar, ...coeffs];
      const commitment = coefficients.map((i) => Point.BASE.multiply(i));
      return { coefficients, commitment, secret: secretScalar };
    };
    const ProofOfKnowledge = {
      challenge: (id, verKey, R) => HDKG(concatBytes2(Fn2.toBytes(id), serializePoint(verKey), serializePoint(R))),
      compute(id, coefficents, commitments, rng = randomBytes2) {
        if (coefficents.length < 1)
          throw new Error("coefficients should have at least one element");
        const { point: R, scalar: k } = genPointScalarPair(rng);
        const verKey = commitments[0];
        const c = this.challenge(id, verKey, R);
        const mu = Fn2.add(k, Fn2.mul(coefficents[0], c));
        return Signature.encode(R, mu);
      },
      validate(id, commitment, proof) {
        if (commitment.length < 1)
          throw new Error("commitment should have at least one element");
        const { R, z } = Signature.decode(proof);
        const phi = parsePoint(commitment[0]);
        const c = this.challenge(id, phi, R);
        if (!R.equals(Point.BASE.multiplyUnsafe(z).subtract(phi.multiplyUnsafe(c))))
          throw new Error("invalid proof of knowledge");
      }
    };
    const Basic = {
      challenge: (R, PK, msg) => {
        if (challenge)
          return challenge(R, PK, msg);
        return H2(concatBytes2(serializePoint(R), serializePoint(PK), msg));
      },
      sign(msg, sk, rng = randomBytes2) {
        const { point: R, scalar: r } = genPointScalarPair(rng);
        const PK = Point.BASE.multiply(sk);
        const c = this.challenge(R, PK, msg);
        const z = Fn2.add(r, Fn2.mul(c, sk));
        return [R, z];
      },
      verify(msg, R, z, PK) {
        if (adjustPointHook)
          PK = adjustPointHook(PK);
        if (adjustPointHook)
          R = adjustPointHook(R);
        const c = this.challenge(R, PK, msg);
        const zB = Point.BASE.multiplyUnsafe(z);
        const cA = PK.multiplyUnsafe(c);
        let check = zB.subtract(cA).subtract(R);
        if (check.clearCofactor)
          check = check.clearCofactor();
        return Point.ZERO.equals(check);
      }
    };
    const validateSecretShare = (identifier, commitment, signingShare) => {
      if (!Point.BASE.multiply(signingShare).equals(evalutateVSS(identifier, commitment)))
        throw new Error("invalid secret share");
    };
    const Identifier = {
      fromNumber(n) {
        if (!Number.isSafeInteger(n))
          throw new Error("expected safe interger");
        return serializeIdentifier(BigInt(n));
      },
      // Not in spec, but in FROST implementation,
      // seems useful and nice, no need to sync identifiers (would require more interactions)
      derive(s) {
        astring(s, "s");
        return serializeIdentifier(HID(utf8ToBytes(s)));
      }
    };
    const generateNonce = (secret, rng = randomBytes2) => H3(concatBytes2(rng(32), Fn2.toBytes(secret)));
    const getGroupCommitment = (GPK, commitmentList, msg) => {
      const CL = commitmentList.map((i) => [
        i.identifier,
        parseIdentifier(i.identifier),
        parsePoint(i.hiding),
        parsePoint(i.binding)
      ]);
      CL.sort((a, b) => a[1] < b[1] ? -1 : a[1] > b[1] ? 1 : 0);
      const Cbytes = [];
      for (const [_, id, hC, bC] of CL)
        Cbytes.push(Fn2.toBytes(id), serializePoint(hC), serializePoint(bC));
      const encodedCommitmentHash = H5(concatBytes2(...Cbytes));
      const rhoPrefix = concatBytes2(serializePoint(GPK), H4(msg), encodedCommitmentHash);
      const bindingFactors = {};
      for (const [i, id] of CL) {
        bindingFactors[i] = H1(concatBytes2(rhoPrefix, Fn2.toBytes(id)));
      }
      let hidingSum = Point.ZERO;
      const points = [];
      const scalars = [];
      for (const [i, _, hC, bC] of CL) {
        if (Point.ZERO.equals(hC) || Point.ZERO.equals(bC))
          throw new Error("infinity commitment");
        hidingSum = hidingSum.add(hC);
        points.push(bC);
        scalars.push(bindingFactors[i]);
      }
      const groupCommitment = hidingSum.add(msm(points, scalars));
      const identifiers = CL.map((i) => i[1]);
      return { identifiers, groupCommitment, bindingFactors };
    };
    const prepareShare = (PK, commitmentList, msg, identifier) => {
      const GPK = adjustPoint(parsePoint(PK));
      const id = parseIdentifier(identifier);
      const { identifiers, groupCommitment, bindingFactors } = getGroupCommitment(GPK, commitmentList, msg);
      const bindingFactor = bindingFactors[identifier];
      const lambda = deriveInterpolatingValue(identifiers, id);
      const challenge2 = Basic.challenge(groupCommitment, GPK, msg);
      return { lambda, challenge: challenge2, bindingFactor, groupCommitment };
    };
    Object.freeze(Identifier);
    const frost = {
      Identifier,
      // DKG is Distributed Key Generation, not Trusted Dealer Key Generation.
      DKG: Object.freeze({
        // NOTE: we allow to pass secret scalar from user side,
        // this way it can be derived, instead of random generation
        round1: (id, signers, secret, rng = randomBytes2) => {
          const idNum = parseIdentifier(id, "id");
          validateSigners(signers);
          const { coefficients, commitment } = generateSecretPolynomial(signers, secret, void 0, rng);
          const proofOfKnowledge = ProofOfKnowledge.compute(idNum, coefficients, commitment, rng);
          const commitmentBytes = commitment.map(serializePoint);
          const round1Public = {
            identifier: serializeIdentifier(idNum),
            commitment: commitmentBytes,
            proofOfKnowledge
          };
          const round1Secret = {
            identifier: idNum,
            coefficients,
            commitment: commitment.map(serializePoint),
            // Copy threshold metadata instead of retaining the caller-owned object by reference.
            signers: { min: signers.min, max: signers.max },
            step: 1
          };
          return { public: round1Public, secret: round1Secret };
        },
        round2: (secret, others) => {
          validateObject(secret, { identifier: "bigint", commitment: "object", signers: "object" }, { coefficients: "object", round1Cache: "object", round2Cache: "object", step: "number" }, "secret");
          validateSigners(secret.signers, "secret.signers");
          aarray(others, "others");
          if (others.length !== secret.signers.max - 1)
            throw new Error("wrong number of round1 packages");
          if (!secret.coefficients || secret.step === 3)
            throw new Error("round3 package used in round2");
          const authenticatedRound1 = canonicalRound1Packages(others);
          if (secret.round2Cache !== void 0) {
            if (secret.round1Cache === void 0 || !equalRound1Transcripts(secret.round1Cache, authenticatedRound1))
              throw new Error("round1 packages do not match authenticated transcript");
            return secret.round2Cache;
          }
          const res = {};
          for (const p of authenticatedRound1) {
            if (p.commitment.length !== secret.signers.min)
              throw new Error("wrong number of commitments");
            const id = parseIdentifier(p.identifier);
            if (id === secret.identifier)
              throw new Error("duplicate id=" + serializeIdentifier(id));
            ProofOfKnowledge.validate(id, p.commitment, p.proofOfKnowledge);
            for (const c of p.commitment)
              parsePoint(c);
            if (res[p.identifier])
              throw new Error("Duplicate id=" + id);
            const signingShare = Fn2.toBytes(polynomialEvaluate(id, secret.coefficients));
            res[p.identifier] = {
              identifier: serializeIdentifier(secret.identifier),
              signingShare
            };
          }
          secret.round1Cache = authenticatedRound1;
          secret.round2Cache = res;
          secret.step = 2;
          return res;
        },
        round3: (secret, round1, round2) => {
          validateObject(secret, { identifier: "bigint", commitment: "object", signers: "object" }, { coefficients: "object", round1Cache: "object", round2Cache: "object", step: "number" }, "secret");
          validateSigners(secret.signers, "secret.signers");
          aarray(round1, "round1");
          aarray(round2, "round2");
          if (round1.length !== secret.signers.max - 1)
            throw new Error("wrong length of round1 packages");
          if (!secret.coefficients || secret.step !== 2 || !secret.round1Cache)
            throw new Error("round2 package used in round3");
          const suppliedRound1 = canonicalRound1Packages(round1);
          const authenticatedRound1 = secret.round1Cache;
          if (!equalRound1Transcripts(authenticatedRound1, suppliedRound1))
            throw new Error("round1 packages do not match authenticated transcript");
          if (round2.length !== authenticatedRound1.length)
            throw new Error("wrong length of round2 packages");
          const merged = {};
          for (const r1 of authenticatedRound1) {
            if (!r1.identifier || !r1.commitment)
              throw new Error("wrong round1 share");
            merged[r1.identifier] = { ...r1 };
          }
          for (const r2 of round2) {
            if (!r2.identifier || !r2.signingShare)
              throw new Error("wrong round2 share");
            if (!merged[r2.identifier])
              throw new Error("round1 share for " + r2.identifier + " is missing");
            merged[r2.identifier].signingShare = r2.signingShare;
          }
          if (Object.keys(merged).length !== authenticatedRound1.length)
            throw new Error("mismatch identifiers between rounds");
          let signingShare = Fn2.ZERO;
          if (secret.commitment.length !== secret.signers.min)
            throw new Error("wrong commitments length");
          const localCommitment = secret.commitment.map(parsePoint);
          const localShare = polynomialEvaluate(secret.identifier, secret.coefficients);
          validateSecretShare(secret.identifier, localCommitment, localShare);
          const localCommitmentBytes = localCommitment.map(serializePoint);
          const commitments = {
            [serializeIdentifier(secret.identifier)]: localCommitmentBytes
          };
          for (const k in merged) {
            const v = merged[k];
            if (!v.signingShare || !v.commitment)
              throw new Error("mismatch identifiers");
            const id = parseIdentifier(k);
            const signingSharePart = Fn2.fromBytes(v.signingShare);
            const commitment = v.commitment.map(parsePoint);
            validateSecretShare(secret.identifier, commitment, signingSharePart);
            signingShare = Fn2.add(signingShare, signingSharePart);
            const idSer = serializeIdentifier(id);
            if (commitments[idSer])
              throw new Error("duplicated id=" + idSer);
            commitments[idSer] = v.commitment;
          }
          signingShare = Fn2.add(signingShare, localShare);
          const mergedCommitment = new Array(secret.signers.min).fill(Point.ZERO);
          for (const k in commitments) {
            const v = commitments[k];
            if (v.length !== secret.signers.min)
              throw new Error("wrong commitments length");
            for (let i = 0; i < v.length; i++)
              mergedCommitment[i] = mergedCommitment[i].add(parsePoint(v[i]));
          }
          const mergedCommitmentBytes = mergedCommitment.map(serializePoint);
          const verifyingShares = {};
          for (const k in commitments)
            verifyingShares[k] = serializePoint(evalutateVSS(parseIdentifier(k), mergedCommitment));
          let res = {
            public: {
              signers: { min: secret.signers.min, max: secret.signers.max },
              commitments: mergedCommitmentBytes,
              verifyingShares: Object.fromEntries(Object.entries(verifyingShares).map(([k, v]) => [k, v.slice()]))
            },
            secret: {
              identifier: serializeIdentifier(secret.identifier),
              signingShare: Fn2.toBytes(signingShare)
            }
          };
          if (adjustDKG)
            res = adjustDKG(res);
          for (let i = 0; i < secret.coefficients.length; i++)
            secret.coefficients[i] -= secret.coefficients[i];
          delete secret.coefficients;
          delete secret.round1Cache;
          delete secret.round2Cache;
          secret.step = 3;
          return res;
        },
        clean(secret) {
          validateObject(secret, { identifier: "bigint", commitment: "object", signers: "object" }, { coefficients: "object", round1Cache: "object", round2Cache: "object", step: "number" }, "secret");
          secret.identifier -= secret.identifier;
          if (secret.coefficients) {
            for (let i = 0; i < secret.coefficients.length; i++)
              secret.coefficients[i] -= secret.coefficients[i];
          }
          delete secret.round1Cache;
          delete secret.round2Cache;
          secret.step = 3;
        }
      }),
      // Trusted dealer setup
      // Generates keys for all participants
      trustedDealer(signers, identifiers, secret, rng = randomBytes2) {
        validateSigners(signers);
        if (identifiers === void 0) {
          identifiers = [];
          for (let i = 1; i <= signers.max; i++)
            identifiers.push(Identifier.fromNumber(i));
        } else {
          aarray(identifiers, "identifiers");
          if (identifiers.length !== signers.max)
            throw new Error("identifiers should be array of " + signers.max);
        }
        const identifierNums = {};
        for (const id of identifiers) {
          const idNum = parseIdentifier(id);
          if (id in identifierNums)
            throw new Error("duplicated id=" + id);
          identifierNums[id] = idNum;
        }
        const sp = generateSecretPolynomial(signers, secret, void 0, rng);
        const commitmentBytes = sp.commitment.map(serializePoint);
        const secretShares = {};
        const verifyingShares = {};
        for (const id of identifiers) {
          const signingShare = polynomialEvaluate(identifierNums[id], sp.coefficients);
          verifyingShares[id] = serializePoint(Point.BASE.multiply(signingShare));
          secretShares[id] = {
            identifier: id,
            signingShare: Fn2.toBytes(signingShare)
          };
        }
        return {
          public: {
            signers: { min: signers.min, max: signers.max },
            commitments: commitmentBytes,
            verifyingShares
          },
          secretShares
        };
      },
      // Validate secret (from trusted dealer or DKG)
      validateSecret(secret, pub) {
        validateObject(secret, { identifier: "string", signingShare: "object" }, {}, "secret");
        abytes2(secret.signingShare, Fn2.BYTES, "secret.signingShare");
        validateObject(pub, {
          signers: "object",
          commitments: "object",
          verifyingShares: "object"
        }, {}, "pub");
        validateSigners(pub.signers, "pub.signers");
        aarray(pub.commitments, "pub.commitments");
        const id = parseIdentifier(secret.identifier);
        const commitment = pub.commitments.map(parsePoint);
        const signingShare = Fn2.fromBytes(secret.signingShare);
        validateSecretShare(id, commitment, signingShare);
      },
      // Actual signing
      // Round 1: each participant commit to nonces
      // Nonces kept private, commitments sent to coordinator (or every other participant)
      // NOTE: we don't need the message at this point, which lets a coordinator
      // keep multiple nonce commitments per participant in advance and skip
      // round1 for signing.
      // But then each participant needs to remember generated shares
      commit(secret, rng = randomBytes2) {
        validateObject(secret, { identifier: "string", signingShare: "object" }, {}, "secret");
        abytes2(secret.signingShare, Fn2.BYTES, "secret.signingShare");
        if (typeof rng !== "function")
          throw new TypeError('"rng" expected function, got type=' + typeof rng);
        const secretScalar = Fn2.fromBytes(secret.signingShare);
        const hiding = generateNonce(secretScalar, rng);
        const binding = generateNonce(secretScalar, rng);
        const nonces = { hiding: Fn2.toBytes(hiding), binding: Fn2.toBytes(binding) };
        return { nonces, commitments: nonceCommitments(secret.identifier, nonces) };
      },
      // Round2: sign. Each participant creates a signature share from the secret
      // and the selected nonce commitments.
      signShare(secret, pub, nonces, commitmentList, msg) {
        validateObject(secret, { identifier: "string", signingShare: "object" }, {}, "secret");
        abytes2(secret.signingShare, Fn2.BYTES, "secret.signingShare");
        validateObject(pub, {
          signers: "object",
          commitments: "object",
          verifyingShares: "object"
        }, {}, "pub");
        validateSigners(pub.signers, "pub.signers");
        aarray(pub.commitments, "pub.commitments");
        validateObject(nonces, { hiding: "object", binding: "object" }, {}, "nonces");
        abytes2(nonces.hiding, Fn2.BYTES, "nonces.hiding");
        abytes2(nonces.binding, Fn2.BYTES, "nonces.binding");
        aarray(commitmentList, "commitmentList");
        abytes2(msg, void 0, "msg");
        validateCommitmentsNum(pub.signers, commitmentList.length);
        const hidingNonce0 = Fn2.fromBytes(nonces.hiding);
        const bindingNonce0 = Fn2.fromBytes(nonces.binding);
        if (Fn2.is0(hidingNonce0) || Fn2.is0(bindingNonce0))
          throw new Error("signing nonces already used");
        const expectedCommitment = {
          identifier: secret.identifier,
          hiding: serializePoint(Point.BASE.multiply(hidingNonce0)),
          binding: serializePoint(Point.BASE.multiply(bindingNonce0))
        };
        const commitment = commitmentList.find((i) => i.identifier === secret.identifier);
        if (!commitment)
          throw new Error("missing signer commitment");
        if (bytesToHex2(commitment.hiding) !== bytesToHex2(expectedCommitment.hiding) || bytesToHex2(commitment.binding) !== bytesToHex2(expectedCommitment.binding))
          throw new Error("incorrect signer commitment");
        if (adjustSecret)
          secret = adjustSecret(secret, pub);
        if (adjustPublic)
          pub = adjustPublic(pub);
        const SK = Fn2.fromBytes(secret.signingShare);
        const { lambda, challenge: challenge2, bindingFactor, groupCommitment } = prepareShare(pub.commitments[0], commitmentList, msg, secret.identifier);
        const N = adjustNonces ? adjustNonces(groupCommitment, nonces) : nonces;
        const hidingNonce = adjustNonces ? Fn2.fromBytes(N.hiding) : hidingNonce0;
        const bindingNonce = adjustNonces ? Fn2.fromBytes(N.binding) : bindingNonce0;
        const t2 = Fn2.mul(Fn2.mul(lambda, SK), challenge2);
        const t22 = Fn2.mul(bindingNonce, bindingFactor);
        const r = Fn2.toBytes(Fn2.add(Fn2.add(hidingNonce, t22), t2));
        nonces.hiding.fill(0);
        nonces.binding.fill(0);
        return r;
      },
      // Each participant (or coordinator) can verify signatures from other participants
      verifyShare(pub, commitmentList, msg, identifier, sigShare) {
        validateObject(pub, {
          signers: "object",
          commitments: "object",
          verifyingShares: "object"
        }, {}, "pub");
        validateSigners(pub.signers, "pub.signers");
        aarray(pub.commitments, "pub.commitments");
        aarray(commitmentList, "commitmentList");
        abytes2(msg, void 0, "msg");
        parseIdentifier(identifier);
        abytes2(sigShare, Fn2.BYTES, "sigShare");
        if (adjustPublic)
          pub = adjustPublic(pub);
        const comm = commitmentList.find((i) => i.identifier === identifier);
        if (!comm)
          throw new Error("cannot find identifier commitment");
        const PK = parsePoint(pub.verifyingShares[identifier]);
        const hidingNonceCommitment = parsePoint(comm.hiding);
        const bindingNonceCommitment = parsePoint(comm.binding);
        const { lambda, challenge: challenge2, bindingFactor, groupCommitment } = prepareShare(pub.commitments[0], commitmentList, msg, identifier);
        let commShare = hidingNonceCommitment.add(bindingNonceCommitment.multiplyUnsafe(bindingFactor));
        if (adjustGroupCommitmentShare)
          commShare = adjustGroupCommitmentShare(groupCommitment, commShare);
        const l = Point.BASE.multiplyUnsafe(Fn2.fromBytes(sigShare));
        const r = commShare.add(PK.multiplyUnsafe(Fn2.mul(challenge2, lambda)));
        return l.equals(r);
      },
      // Aggregate multiple signature shares into groupSignature
      aggregate(pub, commitmentList, msg, sigShares) {
        validateObject(pub, {
          signers: "object",
          commitments: "object",
          verifyingShares: "object"
        }, {}, "pub");
        validateSigners(pub.signers, "pub.signers");
        aarray(pub.commitments, "pub.commitments");
        aarray(commitmentList, "commitmentList");
        abytes2(msg, void 0, "msg");
        validateObject(sigShares, {}, {}, "sigShares");
        const rawPub = pub;
        if (adjustPublic)
          pub = adjustPublic(pub);
        try {
          validateCommitmentsNum(pub.signers, commitmentList.length);
        } catch {
          throw new AggErr("aggregation failed", []);
        }
        const ids = commitmentList.map((i) => i.identifier);
        const seen = /* @__PURE__ */ new Set();
        for (const id of ids) {
          if (seen.has(id))
            throw new AggErr("aggregation failed", []);
          seen.add(id);
        }
        if (ids.length !== Object.keys(sigShares).length)
          throw new AggErr("aggregation failed", []);
        for (const id of ids) {
          if (!(id in sigShares) || !(id in pub.verifyingShares))
            throw new AggErr("aggregation failed", []);
        }
        const GPK = parsePoint(pub.commitments[0]);
        const { groupCommitment } = getGroupCommitment(GPK, commitmentList, msg);
        let z = Fn2.ZERO;
        for (const id of ids)
          z = Fn2.add(z, Fn2.fromBytes(sigShares[id]));
        if (!Basic.verify(msg, groupCommitment, z, GPK)) {
          const cheaters = [];
          for (const id of ids) {
            if (!this.verifyShare(rawPub, commitmentList, msg, id, sigShares[id]))
              cheaters.push(id);
          }
          throw new AggErr("aggregation failed", cheaters);
        }
        return Signature.encode(groupCommitment, z);
      },
      // Basic sign/verify using single key
      sign(msg, secretKey) {
        let sk = Fn2.fromBytes(secretKey);
        if (adjustScalar)
          sk = adjustScalar(sk);
        const [R, z] = Basic.sign(msg, sk);
        return Signature.encode(R, z);
      },
      verify(sig, msg, publicKey) {
        const PK = parsePublicKey ? validatePublicPoint(parsePublicKey(publicKey)) : parsePoint(publicKey);
        const { R, z } = Signature.decode(sig);
        return Basic.verify(msg, R, z, PK);
      },
      // Combine multiple secret shares to restore secret
      combineSecret(shares, signers) {
        aarray(shares, "shares");
        validateSigners(signers);
        if (shares.length < signers.min || shares.length > signers.max)
          throw new Error("wrong secret shares array");
        const points = [];
        const seen = {};
        for (const s of shares) {
          const idNum = parseIdentifier(s.identifier);
          const id = serializeIdentifier(idNum);
          if (seen[id])
            throw new Error("duplicated id=" + id);
          seen[id] = true;
          points.push([idNum, Fn2.fromBytes(s.signingShare)]);
        }
        const xCoords = points.map(([x]) => x);
        let res = Fn2.ZERO;
        for (const [x, y] of points)
          res = Fn2.add(res, Fn2.mul(y, deriveInterpolatingValue(xCoords, x)));
        return Fn2.toBytes(res);
      },
      // Utils
      utils: Object.freeze({
        Fn: Fn2,
        // NOTE: we re-export it here because it may be different from Point.Fn (ed448 is fun!)
        // Test RNG overrides still go through noble's non-zero scalar derivation; this is not a raw
        // "bytes become scalar" escape hatch.
        randomScalar: (rng = randomBytes2) => Fn2.toBytes(genPointScalarPair(rng).scalar),
        generateSecretPolynomial: (signers, secret, coeffs, rng) => {
          const res = generateSecretPolynomial(signers, secret, coeffs, rng);
          return { ...res, commitment: res.commitment.map(serializePoint) };
        }
      })
    };
    return Object.freeze(frost);
  }
  var validateSigners, validateCommitmentsNum, AggErr;
  var init_frost = __esm({
    "node_modules/@noble/curves/abstract/frost.js"() {
      init_utils();
      init_utils2();
      init_curve();
      init_fft();
      init_modular();
      validateSigners = (signers, title = "signers") => {
        validateObject(signers, { min: "number", max: "number" }, {}, title);
        asafenumber(signers.min, title + ".min");
        asafenumber(signers.max, title + ".max");
        if (signers.min < 2 || signers.max < 2 || signers.min > signers.max)
          throw new Error("Wrong signers info: min=" + signers.min + " max=" + signers.max);
      };
      validateCommitmentsNum = (signers, len) => {
        if (len < signers.min || len > signers.max)
          throw new Error("Wrong number of commitments=" + len);
      };
      AggErr = class extends Error {
        // Empty means aggregation failed before per-share verification could attribute a signer.
        cheaters;
        constructor(msg, cheaters) {
          super(msg);
          this.cheaters = cheaters;
        }
      };
    }
  });

  // node_modules/@noble/curves/abstract/montgomery.js
  function cmask(P, swap) {
    return P + swap - (swap >> _1n5 << _1n5);
  }
  function cswap(P) {
    const offset = BigInt(6) * P;
    return (mask, x_2, x_3) => {
      const sum = x_2 + x_3;
      const d = offset + x_3 - x_2;
      const a = (d * mask + x_2) % P;
      return { x_2: a, x_3: sum - a };
    };
  }
  function validateOpts(curve) {
    validateObject(curve, {
      P: "bigint",
      type: "string",
      adjustScalarBytes: "function",
      powPminus2: "function"
    }, {
      randomBytes: "function",
      scalarMultBase: "function"
    });
    return Object.freeze({ ...curve });
  }
  function montgomery(curveDef) {
    const CURVE = validateOpts(curveDef);
    const { P, type, adjustScalarBytes: adjustScalarBytes2, powPminus2, randomBytes: rand } = CURVE;
    const mulBaseHook = CURVE.scalarMultBase;
    const is25519 = type === "x25519";
    if (!is25519 && type !== "x448")
      throw new Error("invalid type");
    const randomBytes_ = rand === void 0 ? randomBytes2 : rand;
    const montgomeryBits = is25519 ? 255 : 448;
    const swap = cswap(P);
    const fieldLen = is25519 ? 32 : 56;
    const Gu = is25519 ? BigInt(9) : BigInt(5);
    const a24 = is25519 ? BigInt(121665) : BigInt(39081);
    const minScalar = is25519 ? _2n3 ** BigInt(254) : _2n3 ** BigInt(447);
    const maxAdded = is25519 ? BigInt(8) * (_2n3 ** BigInt(251) - _1n5) : BigInt(4) * (_2n3 ** BigInt(445) - _1n5);
    const maxScalar = minScalar + maxAdded + _1n5;
    const modP = (n) => mod(n, P);
    const GuBytes = encodeU(Gu);
    function encodeU(u) {
      return numberToBytesLE(modP(u), fieldLen);
    }
    function decodeU(u) {
      const _u = copyBytes(abytes2(u, fieldLen, "uCoordinate"));
      if (is25519)
        _u[31] &= 127;
      return modP(bytesToNumberLE(_u));
    }
    function decodeScalar(scalar) {
      return bytesToNumberLE(adjustScalarBytes2(copyBytes(abytes2(scalar, fieldLen, "scalar"))));
    }
    const lowOrderU = new Set(is25519 ? [
      _0n5,
      _1n5,
      P - _1n5,
      BigInt("325606250916557431795983626356110631294008115727848805560023387167927233504"),
      BigInt("39382357235489614581723060781553021112529911719440698176882885853963445705823")
    ] : [_0n5, _1n5, P - _1n5]);
    function scalarMult(scalar, u) {
      const pointU = decodeU(u);
      if (lowOrderU.has(pointU))
        throw new Error("invalid private or public key received");
      const pu = montgomeryLadder(pointU, decodeScalar(scalar));
      if (pu === _0n5)
        throw new Error("invalid private or public key received");
      return encodeU(pu);
    }
    function scalarMultBase(scalar) {
      if (mulBaseHook === void 0)
        return scalarMult(scalar, GuBytes);
      const k = decodeScalar(scalar);
      aInRange("scalar", k, minScalar, maxScalar);
      const pu = modP(mulBaseHook(k));
      if (pu === _0n5)
        throw new Error("invalid private or public key received");
      return encodeU(pu);
    }
    const getPublicKey = scalarMultBase;
    const getSharedSecret = scalarMult;
    function montgomeryLadder(u, scalar) {
      aInRange("u", u, _0n5, P);
      aInRange("scalar", scalar, minScalar, maxScalar);
      const k = scalar;
      const x_1 = u;
      let x_2 = _1n5;
      let z_2 = _0n5;
      let x_3 = u;
      let z_3 = _1n5;
      const kx = k ^ k >> _1n5;
      for (let t2 = BigInt(montgomeryBits - 1); t2 >= _0n5; t2--) {
        const mask2 = cmask(P, kx >> t2);
        ({ x_2, x_3 } = swap(mask2, x_2, x_3));
        ({ x_2: z_2, x_3: z_3 } = swap(mask2, z_2, z_3));
        const A = x_2 + z_2;
        const AA = modP(A * A);
        const B = x_2 - z_2;
        const BB = modP(B * B);
        const E = AA - BB;
        const C = x_3 + z_3;
        const D = x_3 - z_3;
        const DA = modP(D * A);
        const CB = modP(C * B);
        const dacb = DA + CB;
        const da_cb = DA - CB;
        x_3 = modP(dacb * dacb);
        z_3 = modP(x_1 * modP(da_cb * da_cb));
        x_2 = modP(AA * BB);
        z_2 = modP(E * (AA + modP(a24 * E)));
      }
      const mask = cmask(P, k);
      ({ x_2, x_3 } = swap(mask, x_2, x_3));
      ({ x_2: z_2, x_3: z_3 } = swap(mask, z_2, z_3));
      const z2 = powPminus2(z_2);
      return modP(x_2 * z2);
    }
    const lengths = {
      secretKey: fieldLen,
      publicKey: fieldLen,
      seed: fieldLen
    };
    const randomSecretKey = (seed) => {
      seed = seed === void 0 ? randomBytes_(fieldLen) : seed;
      abytes2(seed, lengths.seed, "seed");
      return seed;
    };
    const utils = { randomSecretKey };
    Object.freeze(lengths);
    Object.freeze(utils);
    return Object.freeze({
      keygen: createKeygen(randomSecretKey, getPublicKey),
      getSharedSecret,
      getPublicKey,
      scalarMult,
      scalarMultBase,
      utils,
      GuBytes: GuBytes.slice(),
      lengths
    });
  }
  var _0n5, _1n5, _2n3;
  var init_montgomery = __esm({
    "node_modules/@noble/curves/abstract/montgomery.js"() {
      init_utils2();
      init_curve();
      init_modular();
      /*! noble-curves - MIT License (c) 2022 Paul Miller (paulmillr.com) */
      _0n5 = /* @__PURE__ */ BigInt(0);
      _1n5 = /* @__PURE__ */ BigInt(1);
      _2n3 = /* @__PURE__ */ BigInt(2);
    }
  });

  // node_modules/@noble/curves/abstract/oprf.js
  function createOPRF(opts) {
    validateObject(opts, {
      name: "string",
      hash: "function",
      hashToScalar: "function",
      hashToGroup: "function"
    });
    validatePointCons(opts.Point);
    const { name, Point, hash, hashToGroup: hashToGroupHook, hashToScalar } = opts;
    const { Fn: Fn2 } = Point;
    const invertSecret = (value) => invertCt(value, Fn2.ORDER);
    const hashToGroup = (msg, ctx) => hashToGroupHook(msg, {
      DST: concatBytes2(asciiToBytes("HashToGroup-"), ctx)
    });
    const hashToScalarPrefixed = (msg, ctx) => hashToScalar(msg, { DST: concatBytes2(_DST_scalarBytes, ctx) });
    const randomScalar = (rng = randomBytes2) => {
      if (typeof rng !== "function")
        throw new TypeError('"rng" expected function, got type=' + typeof rng);
      const t2 = mapHashToField(rng(getMinHashLength(Fn2.ORDER)), Fn2.ORDER, Fn2.isLE);
      return Fn2.isLE ? bytesToNumberLE(t2) : bytesToNumberBE(t2);
    };
    const msm = (points, scalars) => mulAddUnsafe(Point, points, scalars);
    const getCtx = (mode) => concatBytes2(asciiToBytes("OPRFV1-"), new Uint8Array([mode]), asciiToBytes("-" + name));
    const ctxOPRF = getCtx(0);
    const ctxVOPRF = getCtx(1);
    const ctxPOPRF = getCtx(2);
    function encode(...args) {
      const res2 = [];
      for (const a of args) {
        if (typeof a === "number")
          res2.push(numberToBytesBE(a, 2));
        else if (typeof a === "string")
          res2.push(asciiToBytes(a));
        else {
          abytes2(a);
          res2.push(numberToBytesBE(a.length, 2), a);
        }
      }
      return concatBytes2(...res2);
    }
    const inputBytes = (title, bytes) => {
      abytes2(bytes, void 0, title);
      if (bytes.length > 65535)
        throw new Error(`"${title}" expected Uint8Array of length <= 65535, got length=${bytes.length}`);
      return bytes;
    };
    const hashInput = (...bytes) => hash(encode(...bytes, "Finalize"));
    function getTranscripts(B, C, D, ctx) {
      const Bm = B.toBytes();
      const seed = hash(encode(Bm, concatBytes2(asciiToBytes("Seed-"), ctx)));
      const res2 = [];
      for (let i = 0; i < C.length; i++) {
        const Ci = C[i].toBytes();
        const Di = D[i].toBytes();
        const di = hashToScalarPrefixed(encode(seed, i, Ci, Di, "Composite"), ctx);
        res2.push(di);
      }
      return res2;
    }
    function computeComposites(B, C, D, ctx) {
      const T = getTranscripts(B, C, D, ctx);
      const M = msm(C, T);
      const Z = msm(D, T);
      return { M, Z };
    }
    function computeCompositesFast(k, B, C, D, ctx) {
      const T = getTranscripts(B, C, D, ctx);
      const M = msm(C, T);
      const Z = M.multiply(k);
      return { M, Z };
    }
    function challengeTranscript(B, M, Z, t2, t3, ctx) {
      const [Bm, a0, a1, a2, a3] = [B, M, Z, t2, t3].map((i) => i.toBytes());
      return hashToScalarPrefixed(encode(Bm, a0, a1, a2, a3, "Challenge"), ctx);
    }
    function generateProof(ctx, k, B, C, D, rng) {
      const { M, Z } = computeCompositesFast(k, B, C, D, ctx);
      const r = randomScalar(rng);
      const t2 = Point.BASE.multiply(r);
      const t3 = M.multiply(r);
      const c = challengeTranscript(B, M, Z, t2, t3, ctx);
      const s = Fn2.sub(r, Fn2.mul(c, k));
      return concatBytes2(...[c, s].map((i) => Fn2.toBytes(i)));
    }
    function verifyProof(ctx, B, C, D, proof) {
      abytes2(proof, 2 * Fn2.BYTES);
      const { M, Z } = computeComposites(B, C, D, ctx);
      const [c, s] = [proof.subarray(0, Fn2.BYTES), proof.subarray(Fn2.BYTES)].map((f) => Fn2.fromBytes(f));
      const t2 = msm([Point.BASE, B], [s, c]);
      const t3 = msm([M, Z], [s, c]);
      const expectedC = challengeTranscript(B, M, Z, t2, t3, ctx);
      if (!Fn2.eql(c, expectedC))
        throw new Error("proof verification failed");
    }
    function generateKeyPair() {
      const skS = randomScalar();
      const pkS = Point.BASE.multiply(skS);
      return { secretKey: Fn2.toBytes(skS), publicKey: pkS.toBytes() };
    }
    function deriveKeyPair(ctx, seed, info) {
      abytes2(seed, 32, "seed");
      info = inputBytes("keyInfo", info);
      const dst = concatBytes2(asciiToBytes("DeriveKeyPair"), ctx);
      const msg = concatBytes2(seed, encode(info), Uint8Array.of(0));
      for (let counter = 0; counter <= 255; counter++) {
        msg[msg.length - 1] = counter;
        const skS = hashToScalar(msg, { DST: dst });
        if (Fn2.is0(skS))
          continue;
        return {
          secretKey: Fn2.toBytes(skS),
          publicKey: Point.BASE.multiply(skS).toBytes()
        };
      }
      throw new Error("Cannot derive key");
    }
    const wirePoint = (label, bytes) => {
      const point = Point.fromBytes(bytes);
      if (point.equals(Point.ZERO))
        throw new Error(label + " point at infinity");
      return point;
    };
    function blind(ctx, input, rng = randomBytes2) {
      input = inputBytes("input", input);
      const blind2 = randomScalar(rng);
      const inputPoint = hashToGroup(input, ctx);
      if (inputPoint.equals(Point.ZERO))
        throw new Error("Input point at infinity");
      const blinded = inputPoint.multiply(blind2);
      return { blind: Fn2.toBytes(blind2), blinded: blinded.toBytes() };
    }
    function evaluate(ctx, secretKey, input) {
      input = inputBytes("input", input);
      const skS = Fn2.fromBytes(secretKey);
      const inputPoint = hashToGroup(input, ctx);
      if (inputPoint.equals(Point.ZERO))
        throw new Error("Input point at infinity");
      const unblinded = inputPoint.multiply(skS).toBytes();
      return hashInput(input, unblinded);
    }
    const oprf = Object.freeze({
      generateKeyPair,
      deriveKeyPair: (seed, keyInfo) => deriveKeyPair(ctxOPRF, seed, keyInfo),
      blind: (input, rng = randomBytes2) => blind(ctxOPRF, input, rng),
      blindEvaluate(secretKey, blindedPoint) {
        const skS = Fn2.fromBytes(secretKey);
        const elm = wirePoint("blinded", blindedPoint);
        return elm.multiply(skS).toBytes();
      },
      finalize(input, blindBytes, evaluatedBytes) {
        input = inputBytes("input", input);
        const blind2 = Fn2.fromBytes(blindBytes);
        const evalPoint = wirePoint("evaluated", evaluatedBytes);
        const unblinded = evalPoint.multiply(Fn2.inv(blind2)).toBytes();
        return hashInput(input, unblinded);
      },
      evaluate: (secretKey, input) => evaluate(ctxOPRF, secretKey, input)
    });
    const voprf = Object.freeze({
      generateKeyPair,
      deriveKeyPair: (seed, keyInfo) => deriveKeyPair(ctxVOPRF, seed, keyInfo),
      blind: (input, rng = randomBytes2) => blind(ctxVOPRF, input, rng),
      blindEvaluateBatch(secretKey, publicKey, blinded, rng = randomBytes2) {
        if (!Array.isArray(blinded))
          throw new Error("expected array");
        const skS = Fn2.fromBytes(secretKey);
        const pkS = wirePoint("public key", publicKey);
        const blindedPoints = blinded.map((i) => wirePoint("blinded", i));
        const evaluated = blindedPoints.map((i) => i.multiply(skS));
        const proof = generateProof(ctxVOPRF, skS, pkS, blindedPoints, evaluated, rng);
        return { evaluated: evaluated.map((i) => i.toBytes()), proof };
      },
      blindEvaluate(secretKey, publicKey, blinded, rng = randomBytes2) {
        const res2 = this.blindEvaluateBatch(secretKey, publicKey, [blinded], rng);
        return { evaluated: res2.evaluated[0], proof: res2.proof };
      },
      finalizeBatch(items, publicKey, proof) {
        if (!Array.isArray(items))
          throw new Error("expected array");
        const pkS = wirePoint("public key", publicKey);
        const blindedPoints = items.map((i) => wirePoint("blinded", i.blinded));
        const evalPoints = items.map((i) => wirePoint("evaluated", i.evaluated));
        verifyProof(ctxVOPRF, pkS, blindedPoints, evalPoints, proof);
        return items.map((i, j) => {
          const input = inputBytes("input", i.input);
          const blind2 = Fn2.fromBytes(i.blind);
          const unblinded = evalPoints[j].multiply(Fn2.inv(blind2)).toBytes();
          return hashInput(input, unblinded);
        });
      },
      finalize(input, blind2, evaluated, blinded, publicKey, proof) {
        return this.finalizeBatch([{ input, blind: blind2, evaluated, blinded }], publicKey, proof)[0];
      },
      evaluate: (secretKey, input) => evaluate(ctxVOPRF, secretKey, input)
    });
    const poprf = (info) => {
      info = copyBytes(inputBytes("info", info));
      const m = hashToScalarPrefixed(encode("Info", info), ctxPOPRF);
      const T = Point.BASE.multiply(m);
      return Object.freeze({
        generateKeyPair,
        deriveKeyPair: (seed, keyInfo) => deriveKeyPair(ctxPOPRF, seed, keyInfo),
        blind(input, publicKey, rng = randomBytes2) {
          input = inputBytes("input", input);
          const pkS = wirePoint("public key", publicKey);
          const tweakedKey = T.add(pkS);
          if (tweakedKey.equals(Point.ZERO))
            throw new Error("tweakedKey point at infinity");
          const blind2 = randomScalar(rng);
          const inputPoint = hashToGroup(input, ctxPOPRF);
          if (inputPoint.equals(Point.ZERO))
            throw new Error("Input point at infinity");
          const blindedPoint = inputPoint.multiply(blind2);
          return {
            blind: Fn2.toBytes(blind2),
            blinded: blindedPoint.toBytes(),
            tweakedKey: tweakedKey.toBytes()
          };
        },
        blindEvaluateBatch(secretKey, blinded, rng = randomBytes2) {
          if (!Array.isArray(blinded))
            throw new Error("expected array");
          const skS = Fn2.fromBytes(secretKey);
          const t2 = Fn2.add(skS, m);
          const invT = invertSecret(t2);
          const blindedPoints = blinded.map((i) => wirePoint("blinded", i));
          const evalPoints = blindedPoints.map((i) => i.multiply(invT));
          const tweakedKey = Point.BASE.multiply(t2);
          const proof = generateProof(ctxPOPRF, t2, tweakedKey, evalPoints, blindedPoints, rng);
          return { evaluated: evalPoints.map((i) => i.toBytes()), proof };
        },
        blindEvaluate(secretKey, blinded, rng = randomBytes2) {
          const res2 = this.blindEvaluateBatch(secretKey, [blinded], rng);
          return { evaluated: res2.evaluated[0], proof: res2.proof };
        },
        finalizeBatch(items, proof, tweakedKey) {
          if (!Array.isArray(items))
            throw new Error("expected array");
          const inputs = items.map((i) => inputBytes("input", i.input));
          const evalPoints = items.map((i) => wirePoint("evaluated", i.evaluated));
          verifyProof(ctxPOPRF, wirePoint("tweakedKey", tweakedKey), evalPoints, items.map((i) => wirePoint("blinded", i.blinded)), proof);
          return items.map((i, j) => {
            const blind2 = Fn2.fromBytes(i.blind);
            const point = evalPoints[j].multiply(Fn2.inv(blind2)).toBytes();
            return hashInput(inputs[j], info, point);
          });
        },
        finalize(input, blind2, evaluated, blinded, proof, tweakedKey) {
          return this.finalizeBatch([{ input, blind: blind2, evaluated, blinded }], proof, tweakedKey)[0];
        },
        evaluate(secretKey, input) {
          input = inputBytes("input", input);
          const skS = Fn2.fromBytes(secretKey);
          const inputPoint = hashToGroup(input, ctxPOPRF);
          if (inputPoint.equals(Point.ZERO))
            throw new Error("Input point at infinity");
          const t2 = Fn2.add(skS, m);
          const invT = invertSecret(t2);
          const unblinded = inputPoint.multiply(invT).toBytes();
          return hashInput(input, info, unblinded);
        }
      });
    };
    const res = { name, oprf, voprf, poprf, __tests: Object.freeze({ Fn: Fn2, invertSecret }) };
    return Object.freeze(res);
  }
  var _DST_scalarBytes;
  var init_oprf = __esm({
    "node_modules/@noble/curves/abstract/oprf.js"() {
      init_utils2();
      init_curve();
      init_hash_to_curve();
      init_modular();
      /*! noble-curves - MIT License (c) 2022 Paul Miller (paulmillr.com) */
      _DST_scalarBytes = /* @__PURE__ */ asciiToBytes(_DST_scalar);
    }
  });

  // node_modules/@noble/curves/ed25519.js
  var ed25519_exports = {};
  __export(ed25519_exports, {
    ED25519_TORSION_SUBGROUP: () => ED25519_TORSION_SUBGROUP,
    _map_to_curve_elligator2_curve25519: () => _map_to_curve_elligator2_curve25519,
    ed25519: () => ed25519,
    ed25519_FROST: () => ed25519_FROST,
    ed25519_hasher: () => ed25519_hasher,
    ed25519ctx: () => ed25519ctx,
    ed25519ph: () => ed25519ph,
    ristretto255: () => ristretto255,
    ristretto255_FROST: () => ristretto255_FROST,
    ristretto255_hasher: () => ristretto255_hasher,
    ristretto255_oprf: () => ristretto255_oprf,
    x25519: () => x25519
  });
  function ed25519_pow_2_252_3(x) {
    const _10n = BigInt(10), _20n = BigInt(20), _40n = BigInt(40), _80n = BigInt(80);
    const P = ed25519_CURVE_p;
    const x2 = x * x % P;
    const b2 = x2 * x % P;
    const b4 = pow2(b2, _2n4, P) * b2 % P;
    const b5 = pow2(b4, _1n6, P) * x % P;
    const b10 = pow2(b5, _5n2, P) * b5 % P;
    const b20 = pow2(b10, _10n, P) * b10 % P;
    const b40 = pow2(b20, _20n, P) * b20 % P;
    const b80 = pow2(b40, _40n, P) * b40 % P;
    const b160 = pow2(b80, _80n, P) * b80 % P;
    const b240 = pow2(b160, _80n, P) * b80 % P;
    const b250 = pow2(b240, _10n, P) * b10 % P;
    const pow_p_5_8 = pow2(b250, _2n4, P) * x % P;
    return { pow_p_5_8, b2 };
  }
  function adjustScalarBytes(bytes) {
    bytes[0] &= 248;
    bytes[31] &= 127;
    bytes[31] |= 64;
    return bytes;
  }
  function uvRatio(u, v) {
    const P = ed25519_CURVE_p;
    const v3 = mod(v * v * v, P);
    const v7 = mod(v3 * v3 * v, P);
    const pow3 = ed25519_pow_2_252_3(u * v7).pow_p_5_8;
    let x = mod(u * v3 * pow3, P);
    const vx2 = mod(v * x * x, P);
    const root1 = x;
    const root2 = mod(x * ED25519_SQRT_M1, P);
    const useRoot1 = vx2 === u;
    const useRoot2 = vx2 === mod(-u, P);
    const noRoot = vx2 === mod(-u * ED25519_SQRT_M1, P);
    if (useRoot1)
      x = root1;
    if (useRoot2 || noRoot)
      x = root2;
    if (isNegativeLE(x, P))
      x = mod(-x, P);
    return { isValid: useRoot1 || useRoot2, value: x };
  }
  function toMontgomery(point) {
    const { y } = point;
    return Fp.toBytes(Fp.div(_1n6 + y, _1n6 - y));
  }
  function toMontgomerySecret(secretKey) {
    const size = ed25519_Point.Fp.BYTES;
    abytes(secretKey, size);
    return adjustScalarBytes(sha512(secretKey.subarray(0, size))).subarray(0, size);
  }
  function ed25519_domain(data, ctx, phflag) {
    if (ctx.length > 255)
      throw new Error("Context is too big");
    return concatBytes(asciiToBytes("SigEd25519 no Ed25519 collisions"), new Uint8Array([phflag ? 1 : 0, ctx.length]), ctx, data);
  }
  function ed(opts) {
    return eddsa(ed25519_Point, sha512, Object.assign({ adjustScalarBytes, toMontgomery, toMontgomerySecret, zip215: true }, opts));
  }
  function _map_to_curve_elligator2_curve25519(u) {
    let tv1 = Fp.sqr(u);
    tv1 = Fp.mul(tv1, _2n4);
    let xd = Fp.add(tv1, Fp.ONE);
    let x1n = Fp.neg(ELL2_J);
    let tv2 = Fp.sqr(xd);
    let gxd = Fp.mul(tv2, xd);
    let gx1 = Fp.mul(tv1, ELL2_J);
    gx1 = Fp.mul(gx1, x1n);
    gx1 = Fp.add(gx1, tv2);
    gx1 = Fp.mul(gx1, x1n);
    let tv3 = Fp.sqr(gxd);
    tv2 = Fp.sqr(tv3);
    tv3 = Fp.mul(tv3, gxd);
    tv3 = Fp.mul(tv3, gx1);
    tv2 = Fp.mul(tv2, tv3);
    let y11 = ed25519_pow_2_252_3(tv2).pow_p_5_8;
    y11 = Fp.mul(y11, tv3);
    let y12 = Fp.mul(y11, ELL2_C3);
    tv2 = Fp.sqr(y11);
    tv2 = Fp.mul(tv2, gxd);
    let e1 = Fp.eql(tv2, gx1);
    let y1 = Fp.cmov(y12, y11, e1);
    let x2n = Fp.mul(x1n, tv1);
    let y21 = Fp.mul(y11, u);
    y21 = Fp.mul(y21, ELL2_C2);
    let y22 = Fp.mul(y21, ELL2_C3);
    let gx2 = Fp.mul(gx1, tv1);
    tv2 = Fp.sqr(y21);
    tv2 = Fp.mul(tv2, gxd);
    let e2 = Fp.eql(tv2, gx2);
    let y2 = Fp.cmov(y22, y21, e2);
    tv2 = Fp.sqr(y1);
    tv2 = Fp.mul(tv2, gxd);
    let e3 = Fp.eql(tv2, gx1);
    let xn = Fp.cmov(x2n, x1n, e3);
    let y = Fp.cmov(y2, y1, e3);
    let e4 = Fp.isOdd(y);
    y = Fp.cmov(y, Fp.neg(y), e3 !== e4);
    return { xMn: xn, xMd: xd, yMn: y, yMd: _1n6 };
  }
  function map_to_curve_elligator2_edwards25519(u) {
    const { xMn, xMd, yMn, yMd } = _map_to_curve_elligator2_curve25519(u);
    let xn = Fp.mul(xMn, yMd);
    xn = Fp.mul(xn, ELL2_C1_EDWARDS);
    let xd = Fp.mul(xMd, yMn);
    let yn = Fp.sub(xMn, xMd);
    let yd = Fp.add(xMn, xMd);
    let tv1 = Fp.mul(xd, yd);
    let e = Fp.eql(tv1, Fp.ZERO);
    xn = Fp.cmov(xn, Fp.ZERO, e);
    xd = Fp.cmov(xd, Fp.ONE, e);
    yn = Fp.cmov(yn, Fp.ONE, e);
    yd = Fp.cmov(yd, Fp.ONE, e);
    const [xd_inv, yd_inv] = FpInvertBatch(Fp, [xd, yd], true);
    return { x: Fp.mul(xn, xd_inv), y: Fp.mul(yn, yd_inv) };
  }
  function calcElligatorRistrettoMap(r0) {
    const { d } = ed25519_CURVE;
    const r = Fp.mul(Fp.mulN(SQRT_M1, r0), r0);
    const Ns = Fp.mul(Fp.addN(r, _1n6), ONE_MINUS_D_SQ);
    let c = BigInt(-1);
    const D = Fp.mul(Fp.subN(c, Fp.mulN(d, r)), Fp.add(r, d));
    let { isValid: Ns_D_is_sq, value: s } = uvRatio(Ns, D);
    let s_ = Fp.mul(s, r0);
    if (!Fp.isOdd(s_))
      s_ = Fp.neg(s_);
    if (!Ns_D_is_sq)
      s = s_;
    if (!Ns_D_is_sq)
      c = r;
    const Nt = Fp.sub(Fp.mulN(Fp.mulN(c, Fp.subN(r, _1n6)), D_MINUS_ONE_SQ), D);
    const s2 = Fp.sqrN(s);
    const W0 = Fp.mul(Fp.addN(s, s), D);
    const W1 = Fp.mul(Nt, SQRT_AD_MINUS_ONE);
    const W2 = Fp.sub(_1n6, s2);
    const W3 = Fp.add(_1n6, s2);
    return new ed25519_Point(Fp.mul(W0, W3), Fp.mul(W2, W1), Fp.mul(W1, W3), Fp.mul(W0, W2));
  }
  var _0n6, _1n6, _2n4, _3n2, _5n2, _8n3, ed25519_CURVE_p, ed25519_CURVE, ED25519_SQRT_M1, ed25519_Point, Fp, Fn, ed25519, ed25519ctx, ed25519ph, ed25519_FROST, x25519, ELL2_C1, ELL2_C2, ELL2_C3, ELL2_J, ELL2_C1_EDWARDS, ed25519_hasher, SQRT_M1, SQRT_AD_MINUS_ONE, INVSQRT_A_MINUS_D, ONE_MINUS_D_SQ, D_MINUS_ONE_SQ, invertSqrt, MAX_255B, bytes255ToNumberLE, _RistrettoPoint, ristretto255, ristretto255_hasher, ristretto255_oprf, ristretto255_FROST, ED25519_TORSION_SUBGROUP;
  var init_ed25519 = __esm({
    "node_modules/@noble/curves/ed25519.js"() {
      init_sha2();
      init_utils();
      init_edwards();
      init_frost();
      init_hash_to_curve();
      init_modular();
      init_montgomery();
      init_oprf();
      init_utils2();
      /*! noble-curves - MIT License (c) 2022 Paul Miller (paulmillr.com) */
      _0n6 = /* @__PURE__ */ BigInt(0);
      _1n6 = /* @__PURE__ */ BigInt(1);
      _2n4 = /* @__PURE__ */ BigInt(2);
      _3n2 = /* @__PURE__ */ BigInt(3);
      _5n2 = /* @__PURE__ */ BigInt(5);
      _8n3 = /* @__PURE__ */ BigInt(8);
      ed25519_CURVE_p = /* @__PURE__ */ BigInt("0x7fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffed");
      ed25519_CURVE = /* @__PURE__ */ (() => ({
        p: ed25519_CURVE_p,
        n: BigInt("0x1000000000000000000000000000000014def9dea2f79cd65812631a5cf5d3ed"),
        h: _8n3,
        a: BigInt("0x7fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffec"),
        d: BigInt("0x52036cee2b6ffe738cc740797779e89800700a4d4141d8ab75eb4dca135978a3"),
        Gx: BigInt("0x216936d3cd6e53fec0a4e231fdd6dc5c692cc7609525a7b2c9562d608f25d51a"),
        Gy: BigInt("0x6666666666666666666666666666666666666666666666666666666666666658")
      }))();
      ED25519_SQRT_M1 = /* @__PURE__ */ BigInt("19681161376707505956807079304988542015446066515923890162744021073123829784752");
      ed25519_Point = /* @__PURE__ */ edwards(ed25519_CURVE, { uvRatio });
      Fp = /* @__PURE__ */ (() => ed25519_Point.Fp)();
      Fn = /* @__PURE__ */ (() => ed25519_Point.Fn)();
      ed25519 = /* @__PURE__ */ ed({});
      ed25519ctx = /* @__PURE__ */ ed({ domain: ed25519_domain });
      ed25519ph = /* @__PURE__ */ ed({ domain: ed25519_domain, prehash: sha512 });
      ed25519_FROST = /* @__PURE__ */ (() => createFROST({
        name: "FROST-ED25519-SHA512-v1",
        Point: ed25519_Point,
        validatePoint: (p) => {
          p.assertValidity();
          if (!p.isTorsionFree())
            throw new Error("bad point: not torsion-free");
        },
        hash: sha512,
        // RFC 9591 keeps H2 undecorated here for RFC 8032 compatibility. In createFROST(),
        // `H2: ''` becomes an empty DST prefix; the built-in hashToScalar fallback treats
        // that the same as omitted DST, even though custom hooks can still observe the empty bag.
        H2: ""
      }))();
      x25519 = /* @__PURE__ */ (() => {
        const P = ed25519_CURVE_p;
        const powPminus2 = (x) => {
          const { pow_p_5_8, b2 } = ed25519_pow_2_252_3(x);
          return mod(pow2(pow_p_5_8, _3n2, P) * b2, P);
        };
        return montgomery({
          P,
          type: "x25519",
          powPminus2,
          adjustScalarBytes,
          // ~3x faster fixed-base: [k]B on the birationally-equivalent Edwards curve using cached
          // base tables, mapped back via u = (1+y)/(1-y) = (Z+Y)/(Z-Y) with one Fermat inversion.
          // Same construction as libsodium's crypto_scalarmult_curve25519_base.
          scalarMultBase: (k) => {
            const kn = mod(k, ed25519_Point.Fn.ORDER);
            if (kn === _0n6)
              return _0n6;
            const p = ed25519_Point.BASE.multiply(kn);
            return mod((p.Z + p.Y) * powPminus2(mod(p.Z - p.Y, P)), P);
          }
        });
      })();
      ELL2_C1 = /* @__PURE__ */ (() => (ed25519_CURVE_p + _3n2) / _8n3)();
      ELL2_C2 = /* @__PURE__ */ (() => Fp.pow(_2n4, ELL2_C1))();
      ELL2_C3 = /* @__PURE__ */ (() => Fp.sqrt(Fp.neg(Fp.ONE)))();
      ELL2_J = /* @__PURE__ */ BigInt(486662);
      ELL2_C1_EDWARDS = /* @__PURE__ */ (() => FpSqrtEven(Fp, Fp.neg(BigInt(486664))))();
      ed25519_hasher = /* @__PURE__ */ (() => createHasher2(ed25519_Point, (scalars) => map_to_curve_elligator2_edwards25519(scalars[0]), {
        DST: "edwards25519_XMD:SHA-512_ELL2_RO_",
        encodeDST: "edwards25519_XMD:SHA-512_ELL2_NU_",
        p: ed25519_CURVE_p,
        m: 1,
        k: 128,
        expand: "xmd",
        hash: sha512
      }))();
      SQRT_M1 = ED25519_SQRT_M1;
      SQRT_AD_MINUS_ONE = /* @__PURE__ */ BigInt("25063068953384623474111414158702152701244531502492656460079210482610430750235");
      INVSQRT_A_MINUS_D = /* @__PURE__ */ BigInt("54469307008909316920995813868745141605393597292927456921205312896311721017578");
      ONE_MINUS_D_SQ = /* @__PURE__ */ BigInt("1159843021668779879193775521855586647937357759715417654439879720876111806838");
      D_MINUS_ONE_SQ = /* @__PURE__ */ BigInt("40440834346308536858101042469323190826248399146238708352240133220865137265952");
      invertSqrt = (number) => uvRatio(_1n6, number);
      MAX_255B = /* @__PURE__ */ BigInt("0x7fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff");
      bytes255ToNumberLE = (bytes) => Fp.create(bytesToNumberLE(bytes) & MAX_255B);
      _RistrettoPoint = class __RistrettoPoint extends PrimeEdwardsPoint {
        // Do NOT change syntax: the following gymnastics is done,
        // because typescript strips comments, which makes bundlers disable tree-shaking.
        // prettier-ignore
        static BASE = /* @__PURE__ */ (() => new __RistrettoPoint(ed25519_Point.BASE))();
        // prettier-ignore
        static ZERO = /* @__PURE__ */ (() => new __RistrettoPoint(ed25519_Point.ZERO))();
        // prettier-ignore
        static Fp = /* @__PURE__ */ (() => Fp)();
        // prettier-ignore
        static Fn = /* @__PURE__ */ (() => Fn)();
        constructor(ep) {
          super(ep);
        }
        /**
         * Create one Ristretto255 point from affine Edwards coordinates.
         * This wraps the internal Edwards representative directly and is not a
         * canonical ristretto255 decoding path.
         * Use `toBytes()` / `fromBytes()` if canonical ristretto255 bytes matter.
         */
        static fromAffine(ap) {
          return new __RistrettoPoint(ed25519_Point.fromAffine(ap));
        }
        assertSame(other) {
          if (!(other instanceof __RistrettoPoint))
            throw new Error("RistrettoPoint expected");
        }
        init(ep) {
          return new __RistrettoPoint(ep);
        }
        static fromBytes(bytes) {
          abytes(bytes, 32);
          const { a, d } = ed25519_CURVE;
          const s = bytes255ToNumberLE(bytes);
          if (!equalBytes(Fp.toBytes(s), bytes) || Fp.isOdd(s))
            throw new Error("invalid ristretto255 encoding 1");
          const s2 = Fp.sqr(s);
          const u1 = Fp.add(_1n6, Fp.mulN(a, s2));
          const u2 = Fp.sub(_1n6, Fp.mulN(a, s2));
          const u1_2 = Fp.sqr(u1);
          const u2_2 = Fp.sqr(u2);
          const v = Fp.sub(Fp.mulN(Fp.mulN(a, d), u1_2), u2_2);
          const { isValid, value: I } = invertSqrt(Fp.mul(v, u2_2));
          const Dx = Fp.mul(I, u2);
          const Dy = Fp.mul(Fp.mulN(I, Dx), v);
          let x = Fp.mul(Fp.addN(s, s), Dx);
          if (Fp.isOdd(x))
            x = Fp.neg(x);
          const y = Fp.mul(u1, Dy);
          const t2 = Fp.mul(x, y);
          if (!isValid || Fp.isOdd(t2) || Fp.is0(y))
            throw new Error("invalid ristretto255 encoding 2");
          return new __RistrettoPoint(new ed25519_Point(x, y, Fp.ONE, t2));
        }
        /**
         * Converts ristretto-encoded string to ristretto point.
         * Described in [RFC9496](https://www.rfc-editor.org/rfc/rfc9496#name-decode).
         * @param hex - Ristretto-encoded 32 bytes. Not every 32-byte string is valid ristretto encoding
         */
        static fromHex(hex) {
          return __RistrettoPoint.fromBytes(hexToBytes(hex));
        }
        /**
         * Encodes ristretto point to Uint8Array.
         * Described in [RFC9496](https://www.rfc-editor.org/rfc/rfc9496#name-encode).
         */
        toBytes() {
          let { X, Y, Z, T } = this.ep;
          const u1 = Fp.mul(Fp.add(Z, Y), Fp.sub(Z, Y));
          const u2 = Fp.mul(X, Y);
          const u2sq = Fp.sqr(u2);
          const { value: invsqrt } = invertSqrt(Fp.mul(u1, u2sq));
          const D1 = Fp.mul(invsqrt, u1);
          const D2 = Fp.mul(invsqrt, u2);
          const zInv = Fp.mul(Fp.mulN(D1, D2), T);
          let D;
          if (Fp.isOdd(Fp.mul(T, zInv))) {
            let _x = Fp.mul(Y, SQRT_M1);
            let _y = Fp.mul(X, SQRT_M1);
            X = _x;
            Y = _y;
            D = Fp.mul(D1, INVSQRT_A_MINUS_D);
          } else {
            D = D2;
          }
          if (Fp.isOdd(Fp.mul(X, zInv)))
            Y = Fp.neg(Y);
          let s = Fp.mul(Fp.subN(Z, Y), D);
          if (Fp.isOdd(s))
            s = Fp.neg(s);
          return Fp.toBytes(s);
        }
        /**
         * Compares two Ristretto points.
         * Described in [RFC9496](https://www.rfc-editor.org/rfc/rfc9496#name-equals).
         */
        equals(other) {
          this.assertSame(other);
          const { X: X1, Y: Y1 } = this.ep;
          const { X: X2, Y: Y2 } = other.ep;
          const one = Fp.eql(Fp.mul(X1, Y2), Fp.mul(Y1, X2));
          const two = Fp.eql(Fp.mul(Y1, Y2), Fp.mul(X1, X2));
          return one || two;
        }
        is0() {
          return this.equals(__RistrettoPoint.ZERO);
        }
      };
      ristretto255 = /* @__PURE__ */ (() => {
        Object.freeze(_RistrettoPoint.BASE);
        Object.freeze(_RistrettoPoint.ZERO);
        Object.freeze(_RistrettoPoint.prototype);
        Object.freeze(_RistrettoPoint);
        return Object.freeze({ Point: _RistrettoPoint });
      })();
      ristretto255_hasher = /* @__PURE__ */ Object.freeze({
        Point: _RistrettoPoint,
        /**
        * Spec: https://www.rfc-editor.org/rfc/rfc9380.html#name-hashing-to-ristretto255. Caveats:
        * * There are no test vectors
        * * encodeToCurve / mapToCurve is undefined
        * * mapToCurve would be `calcElligatorRistrettoMap(scalars[0])`, not ristretto255_map!
        * * hashToScalar is undefined too, so we just use OPRF implementation
        * * We cannot re-use 'createHasher', because ristretto255_map is different algorithm/RFC
          (os2ip -> bytes255ToNumberLE)
        * * mapToCurve == calcElligatorRistrettoMap, hashToCurve == ristretto255_map
        * * hashToScalar is undefined in RFC9380 for ristretto, so we use the OPRF
          version here. Using `bytes255ToNumblerLE` will create a different result
          if we use `bytes255ToNumberLE` as os2ip
        * * current version is closest to spec.
        */
        hashToCurve(msg, options) {
          const DST = options?.DST === void 0 ? "ristretto255_XMD:SHA-512_R255MAP_RO_" : options.DST;
          const xmd = expand_message_xmd(msg, DST, 64, sha512);
          return ristretto255_hasher.deriveToCurve(xmd);
        },
        hashToScalar(msg, options) {
          const DST = options?.DST === void 0 ? _DST_scalar : options.DST;
          const xmd = expand_message_xmd(msg, DST, 64, sha512);
          return Fn.create(bytesToNumberLE(xmd));
        },
        /**
         * HashToCurve-like construction based on RFC 9496 (Element Derivation).
         * Converts 64 uniform random bytes into a curve point.
         *
         * WARNING: This represents an older hash-to-curve construction from before
         * RFC 9380 was finalized.
         * It was later reused as a component in the newer
         * `hash_to_ristretto255` function defined in RFC 9380.
         */
        deriveToCurve(bytes) {
          abytes(bytes, 64);
          const r1 = bytes255ToNumberLE(bytes.subarray(0, 32));
          const R1 = calcElligatorRistrettoMap(r1);
          const r2 = bytes255ToNumberLE(bytes.subarray(32, 64));
          const R2 = calcElligatorRistrettoMap(r2);
          return new _RistrettoPoint(R1.add(R2));
        }
      });
      ristretto255_oprf = /* @__PURE__ */ (() => createOPRF({
        name: "ristretto255-SHA512",
        Point: _RistrettoPoint,
        hash: sha512,
        hashToGroup: ristretto255_hasher.hashToCurve,
        hashToScalar: ristretto255_hasher.hashToScalar
      }))();
      ristretto255_FROST = /* @__PURE__ */ (() => createFROST({
        name: "FROST-RISTRETTO255-SHA512-v1",
        Point: _RistrettoPoint,
        validatePoint: (p) => {
          p.assertValidity();
        },
        hash: sha512
      }))();
      ED25519_TORSION_SUBGROUP = /* @__PURE__ */ Object.freeze([
        "0100000000000000000000000000000000000000000000000000000000000000",
        "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a",
        "0000000000000000000000000000000000000000000000000000000000000080",
        "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05",
        "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
        "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc85",
        "0000000000000000000000000000000000000000000000000000000000000000",
        "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac03fa"
      ]);
    }
  });

  // node_modules/@noble/hashes/hmac.js
  var hmac_exports = {};
  __export(hmac_exports, {
    _HMAC: () => _HMAC,
    hmac: () => hmac
  });
  var _HMAC, hmac;
  var init_hmac = __esm({
    "node_modules/@noble/hashes/hmac.js"() {
      init_utils();
      _HMAC = class {
        oHash;
        iHash;
        blockLen;
        outputLen;
        canXOF = false;
        finished = false;
        destroyed = false;
        constructor(hash, key) {
          ahash(hash);
          abytes(key, void 0, "key");
          this.iHash = hash.create();
          if (typeof this.iHash.update !== "function")
            throw new Error("expected Hash instance");
          this.blockLen = this.iHash.blockLen;
          this.outputLen = this.iHash.outputLen;
          const blockLen = this.blockLen;
          const pad = new Uint8Array(blockLen);
          pad.set(key.length > blockLen ? hash.create().update(key).digest() : key);
          for (let i = 0; i < pad.length; i++)
            pad[i] ^= 54;
          this.iHash.update(pad);
          this.oHash = hash.create();
          for (let i = 0; i < pad.length; i++)
            pad[i] ^= 54 ^ 92;
          this.oHash.update(pad);
          clean(pad);
        }
        update(buf) {
          aexists(this);
          this.iHash.update(buf);
          return this;
        }
        digestInto(out) {
          aexists(this);
          aoutput(out, this);
          this.finished = true;
          const buf = out.subarray(0, this.outputLen);
          this.iHash.digestInto(buf);
          this.oHash.update(buf);
          this.oHash.digestInto(buf);
          this.destroy();
        }
        digest() {
          const out = new Uint8Array(this.oHash.outputLen);
          this.digestInto(out);
          return out;
        }
        _cloneInto(to) {
          to ||= Object.create(Object.getPrototypeOf(this), {});
          const { oHash, iHash, finished, destroyed, blockLen, outputLen, canXOF } = this;
          to = to;
          to.finished = finished;
          to.destroyed = destroyed;
          to.blockLen = blockLen;
          to.outputLen = outputLen;
          to.canXOF = canXOF;
          to.oHash = oHash._cloneInto(to.oHash);
          to.iHash = iHash._cloneInto(to.iHash);
          return to;
        }
        clone() {
          return this._cloneInto();
        }
        destroy() {
          this.destroyed = true;
          this.oHash.destroy();
          this.iHash.destroy();
        }
      };
      hmac = /* @__PURE__ */ (() => {
        const hmac_ = ((hash, key, message) => new _HMAC(hash, key).update(message).digest());
        hmac_.create = (hash, key) => new _HMAC(hash, key);
        return hmac_;
      })();
    }
  });

  // node_modules/@noble/ciphers/utils.js
  function isBytes3(a) {
    return a instanceof Uint8Array || ArrayBuffer.isView(a) && a.constructor.name === "Uint8Array" && "BYTES_PER_ELEMENT" in a && a.BYTES_PER_ELEMENT === 1;
  }
  function abool2(value, title = "") {
    if (typeof value !== "boolean")
      throw new TypeError(atitle3(title) + "expected boolean, got type=" + typeof value);
    return value;
  }
  function anumber3(n, title = "") {
    if (typeof n !== "number")
      throw new TypeError(atitle3(title) + "expected number, got " + typeof n);
    if (!Number.isSafeInteger(n) || n < 0)
      throw new RangeError(atitle3(title) + "expected integer >= 0, got " + n);
    return n;
  }
  function abytes3(value, length, title = "") {
    if (isBytes3(value) && (length === void 0 || value.length === length))
      return value;
    if (length !== void 0)
      anumber3(length, "length");
    const bytes = isBytes3(value);
    const ofLen = length !== void 0 ? ` of length ${length}` : "";
    const got = bytes ? `length=${value.length}` : `type=${typeof value}`;
    const message = atitle3(title) + "expected Uint8Array" + ofLen + ", got " + got;
    if (!bytes)
      throw new TypeError(message);
    throw new RangeError(message);
  }
  function aexists2(instance, checkFinished = true) {
    if (instance.destroyed)
      throw new Error("hash was destroyed");
    if (checkFinished && instance.finished)
      throw new Error("digest() was already called");
  }
  function aoutput2(out, instance) {
    abytes3(out, void 0, "output");
    const min = instance.outputLen;
    if (!(out.length >= min)) {
      throw new RangeError('"output" expected length >= ' + min);
    }
  }
  function u32(arr) {
    return new Uint32Array(arr.buffer, arr.byteOffset, Math.floor(arr.byteLength / 4));
  }
  function clean2(...arrays) {
    for (let i = 0; i < arrays.length; i++) {
      arrays[i].fill(0);
    }
  }
  function createView2(arr) {
    return new DataView(arr.buffer, arr.byteOffset, arr.byteLength);
  }
  function byteSwap(word) {
    return word << 24 & 4278190080 | word << 8 & 16711680 | word >>> 8 & 65280 | word >>> 24 & 255;
  }
  function byteSwap32(arr) {
    for (let i = 0; i < arr.length; i++) {
      arr[i] = byteSwap(arr[i]);
    }
    return arr;
  }
  function overlapBytes(a, b) {
    if (!a.byteLength || !b.byteLength)
      return false;
    return a.buffer === b.buffer && // best we can do, may fail with an obscure Proxy
    a.byteOffset < b.byteOffset + b.byteLength && // a starts before b end
    b.byteOffset < a.byteOffset + a.byteLength;
  }
  function complexOverlapBytes(input, output) {
    if (overlapBytes(input, output) && input.byteOffset < output.byteOffset)
      throw new Error("complex overlap of input and output is not supported");
  }
  function checkOpts2(defaults, opts) {
    aobject3(defaults, "defaults");
    aobject3(opts, "opts");
    const merged = Object.assign(defaults, opts);
    return merged;
  }
  function equalBytes2(a, b) {
    a = abytes3(a);
    b = abytes3(b);
    if (a.length !== b.length)
      return false;
    let diff = 0;
    for (let i = 0; i < a.length; i++)
      diff |= a[i] ^ b[i];
    return diff === 0;
  }
  function wrapMacConstructor(keyLen, macCons, fromMsg) {
    const mac = macCons;
    const getArgs = fromMsg || (() => []);
    const macC = (msg, key) => mac(key, ...getArgs(msg)).update(msg).digest();
    const tmp = mac(new Uint8Array(keyLen), ...getArgs(new Uint8Array(0)));
    macC.outputLen = tmp.outputLen;
    macC.blockLen = tmp.blockLen;
    macC.create = (key, ...args) => mac(key, ...args);
    return macC;
  }
  function getOutput(expectedLength, out, onlyAligned = true) {
    if (out === void 0)
      return new Uint8Array(expectedLength);
    abytes3(out, expectedLength, "output");
    if (onlyAligned && !isAligned32(out))
      throw new Error("invalid output, must be aligned");
    return out;
  }
  function u64Lengths(dataLength, aadLength, isLE2) {
    anumber3(dataLength);
    anumber3(aadLength);
    abool2(isLE2);
    const num = new Uint8Array(16);
    const view = createView2(num);
    view.setBigUint64(0, BigInt(aadLength), isLE2);
    view.setBigUint64(8, BigInt(dataLength), isLE2);
    return num;
  }
  function isAligned32(bytes) {
    return bytes.byteOffset % 4 === 0;
  }
  function copyBytes2(bytes) {
    return Uint8Array.from(abytes3(bytes));
  }
  function randomBytes3(bytesLength = 32) {
    anumber3(bytesLength, "bytesLength");
    const cr = typeof globalThis === "object" ? globalThis.crypto : null;
    if (typeof cr?.getRandomValues !== "function")
      throw new Error("crypto.getRandomValues must be defined");
    if (bytesLength > 65536)
      throw new RangeError(`"bytesLength" expected <= 65536, got ${bytesLength}`);
    return cr.getRandomValues(new Uint8Array(bytesLength));
  }
  var atitle3, aobject3, isLE, swap32IfBE, wrapCipher;
  var init_utils3 = __esm({
    "node_modules/@noble/ciphers/utils.js"() {
      /*! noble-ciphers - MIT License (c) 2023 Paul Miller (paulmillr.com) */
      atitle3 = (title) => title ? `"${title}" ` : "";
      aobject3 = (value, label) => {
        if (value === null || typeof value !== "object" || Array.isArray(value))
          throw new TypeError(label === "object" ? "expected valid options object" : `"${label}" expected object, got type=${typeof value}`);
      };
      isLE = /* @__PURE__ */ (() => new Uint8Array(new Uint32Array([287454020]).buffer)[0] === 68)();
      swap32IfBE = isLE ? (u) => u : byteSwap32;
      wrapCipher = /* @__NO_SIDE_EFFECTS__ */ (params, constructor) => {
        function wrappedCipher(key, ...args) {
          abytes3(key, void 0, "key");
          if (params.nonceLength !== void 0) {
            const nonce = args[0];
            abytes3(nonce, params.varSizeNonce ? void 0 : params.nonceLength, "nonce");
          }
          const tagl = params.tagLength;
          const aadStart = params.nonceLength !== void 0 ? 1 : 0;
          if (!params.withAAD) {
            for (let i = aadStart; i < args.length; i++)
              if (isBytes3(args[i]))
                throw new Error("AAD not supported");
          }
          if (params.withAAD && args[aadStart] !== void 0)
            abytes3(args[aadStart], void 0, "AAD");
          const cipher = constructor(key, ...args);
          const checkOutput = (fnLength, output) => {
            if (output !== void 0) {
              if (fnLength !== 2)
                throw new Error("cipher output not supported");
              abytes3(output, void 0, "output");
            }
          };
          let called = false;
          const wrCipher = {
            encrypt(data, output) {
              if (called)
                throw new Error("cannot encrypt() twice with same key + nonce");
              called = true;
              abytes3(data, void 0, "data");
              checkOutput(cipher.encrypt.length, output);
              return cipher.encrypt(data, output);
            },
            decrypt(data, output) {
              abytes3(data, void 0, "data");
              if (tagl && data.length < tagl)
                throw new Error('"ciphertext" expected length >= tagLength=' + tagl);
              checkOutput(cipher.decrypt.length, output);
              return cipher.decrypt(data, output);
            }
          };
          return wrCipher;
        }
        Object.assign(wrappedCipher, params);
        return wrappedCipher;
      };
    }
  });

  // node_modules/@noble/ciphers/_arx.js
  function rotl(a, b) {
    return a << b | a >>> 32 - b;
  }
  function runCipher(core, sigma, key, nonce, data, output, counter, rounds) {
    const len = data.length;
    const block = new Uint8Array(BLOCK_LEN);
    const b32 = u32(block);
    const isAligned = isLE && isAligned32(data) && isAligned32(output);
    const d32 = isAligned ? u32(data) : U32_EMPTY;
    const o32 = isAligned ? u32(output) : U32_EMPTY;
    if (!isLE) {
      for (let pos = 0; pos < len; counter++) {
        core(sigma, key, nonce, b32, counter, rounds);
        swap32IfBE(b32);
        if (counter >= MAX_COUNTER)
          throw new Error("arx: counter overflow");
        const take = Math.min(BLOCK_LEN, len - pos);
        for (let j = 0, posj; j < take; j++) {
          posj = pos + j;
          output[posj] = data[posj] ^ block[j];
        }
        pos += take;
      }
      return;
    }
    for (let pos = 0; pos < len; counter++) {
      core(sigma, key, nonce, b32, counter, rounds);
      if (counter >= MAX_COUNTER)
        throw new Error("arx: counter overflow");
      const take = Math.min(BLOCK_LEN, len - pos);
      if (isAligned && take === BLOCK_LEN) {
        const pos32 = pos / 4;
        if (pos % 4 !== 0)
          throw new Error("arx: invalid block position");
        for (let j = 0, posj; j < BLOCK_LEN32; j++) {
          posj = pos32 + j;
          o32[posj] = d32[posj] ^ b32[j];
        }
        pos += BLOCK_LEN;
        continue;
      }
      for (let j = 0, posj; j < take; j++) {
        posj = pos + j;
        output[posj] = data[posj] ^ block[j];
      }
      pos += take;
    }
  }
  function createCipher(core, opts) {
    const { allowShortKeys, extendNonceFn, counterLength, counterRight, rounds } = checkOpts2({ allowShortKeys: false, counterLength: 8, counterRight: false, rounds: 20 }, opts);
    if (typeof core !== "function")
      throw new Error("core must be a function");
    anumber3(counterLength);
    anumber3(rounds);
    abool2(counterRight);
    abool2(allowShortKeys);
    return (key, nonce, data, output, counter = 0) => {
      abytes3(key, void 0, "key");
      abytes3(nonce, void 0, "nonce");
      abytes3(data, void 0, "data");
      const len = data.length;
      const hasOutput = output !== void 0;
      output = getOutput(len, output, false);
      if (hasOutput)
        complexOverlapBytes(data, output);
      anumber3(counter);
      if (counter < 0 || counter >= MAX_COUNTER)
        throw new Error("arx: counter overflow");
      const toClean = [];
      let l = key.length;
      let k;
      let sigma;
      if (l === 32) {
        toClean.push(k = copyBytes2(key));
        sigma = sigma32_32;
      } else if (l === 16 && allowShortKeys) {
        k = new Uint8Array(32);
        k.set(key);
        k.set(key, 16);
        sigma = sigma16_32;
        toClean.push(k);
      } else {
        abytes3(key, 32, "arx key");
        throw new Error("invalid key size");
      }
      if (!isLE || !isAligned32(nonce))
        toClean.push(nonce = copyBytes2(nonce));
      let k32 = u32(k);
      if (extendNonceFn) {
        if (nonce.length !== 24)
          throw new Error("arx: extended nonce must be 24 bytes");
        const n16 = nonce.subarray(0, 16);
        if (isLE)
          extendNonceFn(sigma, k32, u32(n16), k32);
        else {
          const sigmaRaw = swap32IfBE(Uint32Array.from(sigma));
          extendNonceFn(sigmaRaw, k32, u32(n16), k32);
          clean2(sigmaRaw);
          swap32IfBE(k32);
        }
        nonce = nonce.subarray(16);
      } else if (!isLE)
        swap32IfBE(k32);
      const nonceNcLen = 16 - counterLength;
      if (nonceNcLen !== nonce.length)
        throw new Error(`arx: nonce must be ${nonceNcLen} or 16 bytes`);
      if (nonceNcLen !== 12) {
        const nc = new Uint8Array(12);
        nc.set(nonce, counterRight ? 0 : 12 - nonce.length);
        nonce = nc;
        toClean.push(nonce);
      }
      const n32 = swap32IfBE(u32(nonce));
      try {
        runCipher(core, sigma, k32, n32, data, output, counter, rounds);
        return output;
      } finally {
        clean2(...toClean);
      }
    };
  }
  var encodeStr, sigma16_32, sigma32_32, BLOCK_LEN, BLOCK_LEN32, MAX_COUNTER, U32_EMPTY, _XorStreamPRG, createPRG;
  var init_arx = __esm({
    "node_modules/@noble/ciphers/_arx.js"() {
      init_utils3();
      encodeStr = (str) => Uint8Array.from(str.split(""), (c) => c.charCodeAt(0));
      sigma16_32 = /* @__PURE__ */ (() => swap32IfBE(u32(encodeStr("expand 16-byte k"))))();
      sigma32_32 = /* @__PURE__ */ (() => swap32IfBE(u32(encodeStr("expand 32-byte k"))))();
      BLOCK_LEN = 64;
      BLOCK_LEN32 = 16;
      MAX_COUNTER = /* @__PURE__ */ (() => 2 ** 32 - 1)();
      U32_EMPTY = /* @__PURE__ */ Uint32Array.of();
      _XorStreamPRG = class __XorStreamPRG {
        blockLen;
        keyLen;
        nonceLen;
        state;
        buf;
        key;
        nonce;
        pos;
        ctr;
        cipher;
        destroyed = false;
        constructor(cipher, blockLen, keyLen, nonceLen, seed) {
          this.cipher = cipher;
          this.blockLen = blockLen;
          this.keyLen = keyLen;
          this.nonceLen = nonceLen;
          this.state = new Uint8Array(this.keyLen + this.nonceLen);
          this.reseed(seed);
          this.ctr = 0;
          this.pos = this.blockLen;
          this.buf = new Uint8Array(this.blockLen);
          this.key = this.state.subarray(0, this.keyLen);
          this.nonce = this.state.subarray(this.keyLen);
        }
        reseed(seed) {
          abytes3(seed, void 0, "seed");
          if (!seed || seed.length === 0)
            throw new Error("entropy required");
          for (let i = 0; i < seed.length; i++)
            this.state[i % this.state.length] ^= seed[i];
          this.ctr = 0;
          this.pos = this.blockLen;
        }
        addEntropy(seed) {
          if (this.destroyed)
            throw new Error("cannot use destroyed PRG");
          abytes3(seed, void 0, "seed");
          if (seed.length === 0)
            throw new Error("entropy required");
          this.state.set(this.randomBytes(this.state.length));
          this.reseed(seed);
        }
        randomBytes(len) {
          if (this.destroyed)
            throw new Error("cannot use destroyed PRG");
          anumber3(len);
          if (len === 0)
            return new Uint8Array(0);
          const avail = this.pos < this.blockLen ? this.blockLen - this.pos : 0;
          const blocks = Math.ceil(Math.max(0, len - avail) / this.blockLen);
          if (blocks > 0 && this.ctr > MAX_COUNTER - blocks)
            throw new Error("arx: counter overflow");
          const out = new Uint8Array(len);
          let outPos = 0;
          if (this.pos < this.blockLen) {
            const take = Math.min(len, this.blockLen - this.pos);
            out.set(this.buf.subarray(this.pos, this.pos + take), 0);
            this.pos += take;
            outPos += take;
            if (outPos === len)
              return out;
          }
          const full = Math.floor((len - outPos) / this.blockLen);
          if (full > 0) {
            const blockBytes = full * this.blockLen;
            const b = out.subarray(outPos, outPos + blockBytes);
            this.cipher(this.key, this.nonce, b, b, this.ctr);
            this.ctr += full;
            outPos += blockBytes;
          }
          const left = len - outPos;
          if (left > 0) {
            this.buf.fill(0);
            this.cipher(this.key, this.nonce, this.buf, this.buf, this.ctr++);
            out.set(this.buf.subarray(0, left), outPos);
            this.pos = left;
          }
          return out;
        }
        // Clone seeds the new instance from this stream, so the source PRG advances too.
        clone() {
          if (this.destroyed)
            throw new Error("cannot use destroyed PRG");
          return new __XorStreamPRG(this.cipher, this.blockLen, this.keyLen, this.nonceLen, this.randomBytes(this.state.length));
        }
        // Zeroes the current state, leftover buffer, and marks the instance destroyed.
        // The instance fails closed: any later randomBytes()/addEntropy()/clone() throws instead
        // of silently continuing from zero key||nonce state (which would yield predictable output).
        clean() {
          this.pos = 0;
          this.ctr = 0;
          this.buf.fill(0);
          this.state.fill(0);
          this.destroyed = true;
        }
      };
      createPRG = (cipher, blockLen, keyLen, nonceLen) => {
        return ((seed = randomBytes3(32)) => new _XorStreamPRG(cipher, blockLen, keyLen, nonceLen, seed));
      };
    }
  });

  // node_modules/@noble/ciphers/_poly1305.js
  function u8to16(a, i) {
    return a[i++] & 255 | (a[i++] & 255) << 8;
  }
  var Poly1305, poly1305;
  var init_poly1305 = __esm({
    "node_modules/@noble/ciphers/_poly1305.js"() {
      init_utils3();
      Poly1305 = class {
        blockLen = 16;
        outputLen = 16;
        buffer = new Uint8Array(16);
        r = new Uint16Array(10);
        // Allocating 1 array with .subarray() here is slower than 3
        h = new Uint16Array(10);
        pad = new Uint16Array(8);
        pos = 0;
        finished = false;
        destroyed = false;
        // Can be speed-up using BigUint64Array, at the cost of complexity
        constructor(key) {
          key = copyBytes2(abytes3(key, 32, "key"));
          const t0 = u8to16(key, 0);
          const t1 = u8to16(key, 2);
          const t2 = u8to16(key, 4);
          const t3 = u8to16(key, 6);
          const t4 = u8to16(key, 8);
          const t5 = u8to16(key, 10);
          const t6 = u8to16(key, 12);
          const t7 = u8to16(key, 14);
          this.r[0] = t0 & 8191;
          this.r[1] = (t0 >>> 13 | t1 << 3) & 8191;
          this.r[2] = (t1 >>> 10 | t2 << 6) & 7939;
          this.r[3] = (t2 >>> 7 | t3 << 9) & 8191;
          this.r[4] = (t3 >>> 4 | t4 << 12) & 255;
          this.r[5] = t4 >>> 1 & 8190;
          this.r[6] = (t4 >>> 14 | t5 << 2) & 8191;
          this.r[7] = (t5 >>> 11 | t6 << 5) & 8065;
          this.r[8] = (t6 >>> 8 | t7 << 8) & 8191;
          this.r[9] = t7 >>> 5 & 127;
          for (let i = 0; i < 8; i++)
            this.pad[i] = u8to16(key, 16 + 2 * i);
        }
        process(data, offset, isLast = false) {
          const hibit = isLast ? 0 : 1 << 11;
          const { h, r } = this;
          const r0 = r[0];
          const r1 = r[1];
          const r2 = r[2];
          const r3 = r[3];
          const r4 = r[4];
          const r5 = r[5];
          const r6 = r[6];
          const r7 = r[7];
          const r8 = r[8];
          const r9 = r[9];
          const t0 = u8to16(data, offset + 0);
          const t1 = u8to16(data, offset + 2);
          const t2 = u8to16(data, offset + 4);
          const t3 = u8to16(data, offset + 6);
          const t4 = u8to16(data, offset + 8);
          const t5 = u8to16(data, offset + 10);
          const t6 = u8to16(data, offset + 12);
          const t7 = u8to16(data, offset + 14);
          let h0 = h[0] + (t0 & 8191);
          let h1 = h[1] + ((t0 >>> 13 | t1 << 3) & 8191);
          let h2 = h[2] + ((t1 >>> 10 | t2 << 6) & 8191);
          let h3 = h[3] + ((t2 >>> 7 | t3 << 9) & 8191);
          let h4 = h[4] + ((t3 >>> 4 | t4 << 12) & 8191);
          let h5 = h[5] + (t4 >>> 1 & 8191);
          let h6 = h[6] + ((t4 >>> 14 | t5 << 2) & 8191);
          let h7 = h[7] + ((t5 >>> 11 | t6 << 5) & 8191);
          let h8 = h[8] + ((t6 >>> 8 | t7 << 8) & 8191);
          let h9 = h[9] + (t7 >>> 5 | hibit);
          let c = 0;
          let d0 = c + h0 * r0 + h1 * (5 * r9) + h2 * (5 * r8) + h3 * (5 * r7) + h4 * (5 * r6);
          c = d0 >>> 13;
          d0 &= 8191;
          d0 += h5 * (5 * r5) + h6 * (5 * r4) + h7 * (5 * r3) + h8 * (5 * r2) + h9 * (5 * r1);
          c += d0 >>> 13;
          d0 &= 8191;
          let d1 = c + h0 * r1 + h1 * r0 + h2 * (5 * r9) + h3 * (5 * r8) + h4 * (5 * r7);
          c = d1 >>> 13;
          d1 &= 8191;
          d1 += h5 * (5 * r6) + h6 * (5 * r5) + h7 * (5 * r4) + h8 * (5 * r3) + h9 * (5 * r2);
          c += d1 >>> 13;
          d1 &= 8191;
          let d2 = c + h0 * r2 + h1 * r1 + h2 * r0 + h3 * (5 * r9) + h4 * (5 * r8);
          c = d2 >>> 13;
          d2 &= 8191;
          d2 += h5 * (5 * r7) + h6 * (5 * r6) + h7 * (5 * r5) + h8 * (5 * r4) + h9 * (5 * r3);
          c += d2 >>> 13;
          d2 &= 8191;
          let d3 = c + h0 * r3 + h1 * r2 + h2 * r1 + h3 * r0 + h4 * (5 * r9);
          c = d3 >>> 13;
          d3 &= 8191;
          d3 += h5 * (5 * r8) + h6 * (5 * r7) + h7 * (5 * r6) + h8 * (5 * r5) + h9 * (5 * r4);
          c += d3 >>> 13;
          d3 &= 8191;
          let d4 = c + h0 * r4 + h1 * r3 + h2 * r2 + h3 * r1 + h4 * r0;
          c = d4 >>> 13;
          d4 &= 8191;
          d4 += h5 * (5 * r9) + h6 * (5 * r8) + h7 * (5 * r7) + h8 * (5 * r6) + h9 * (5 * r5);
          c += d4 >>> 13;
          d4 &= 8191;
          let d5 = c + h0 * r5 + h1 * r4 + h2 * r3 + h3 * r2 + h4 * r1;
          c = d5 >>> 13;
          d5 &= 8191;
          d5 += h5 * r0 + h6 * (5 * r9) + h7 * (5 * r8) + h8 * (5 * r7) + h9 * (5 * r6);
          c += d5 >>> 13;
          d5 &= 8191;
          let d6 = c + h0 * r6 + h1 * r5 + h2 * r4 + h3 * r3 + h4 * r2;
          c = d6 >>> 13;
          d6 &= 8191;
          d6 += h5 * r1 + h6 * r0 + h7 * (5 * r9) + h8 * (5 * r8) + h9 * (5 * r7);
          c += d6 >>> 13;
          d6 &= 8191;
          let d7 = c + h0 * r7 + h1 * r6 + h2 * r5 + h3 * r4 + h4 * r3;
          c = d7 >>> 13;
          d7 &= 8191;
          d7 += h5 * r2 + h6 * r1 + h7 * r0 + h8 * (5 * r9) + h9 * (5 * r8);
          c += d7 >>> 13;
          d7 &= 8191;
          let d8 = c + h0 * r8 + h1 * r7 + h2 * r6 + h3 * r5 + h4 * r4;
          c = d8 >>> 13;
          d8 &= 8191;
          d8 += h5 * r3 + h6 * r2 + h7 * r1 + h8 * r0 + h9 * (5 * r9);
          c += d8 >>> 13;
          d8 &= 8191;
          let d9 = c + h0 * r9 + h1 * r8 + h2 * r7 + h3 * r6 + h4 * r5;
          c = d9 >>> 13;
          d9 &= 8191;
          d9 += h5 * r4 + h6 * r3 + h7 * r2 + h8 * r1 + h9 * r0;
          c += d9 >>> 13;
          d9 &= 8191;
          c = (c << 2) + c | 0;
          c = c + d0 | 0;
          d0 = c & 8191;
          c = c >>> 13;
          d1 += c;
          h[0] = d0;
          h[1] = d1;
          h[2] = d2;
          h[3] = d3;
          h[4] = d4;
          h[5] = d5;
          h[6] = d6;
          h[7] = d7;
          h[8] = d8;
          h[9] = d9;
        }
        finalize() {
          const { h, pad } = this;
          const g = new Uint16Array(10);
          let c = h[1] >>> 13;
          h[1] &= 8191;
          for (let i = 2; i < 10; i++) {
            h[i] += c;
            c = h[i] >>> 13;
            h[i] &= 8191;
          }
          h[0] += c * 5;
          c = h[0] >>> 13;
          h[0] &= 8191;
          h[1] += c;
          c = h[1] >>> 13;
          h[1] &= 8191;
          h[2] += c;
          g[0] = h[0] + 5;
          c = g[0] >>> 13;
          g[0] &= 8191;
          for (let i = 1; i < 10; i++) {
            g[i] = h[i] + c;
            c = g[i] >>> 13;
            g[i] &= 8191;
          }
          g[9] -= 1 << 13;
          let mask = (c ^ 1) - 1;
          for (let i = 0; i < 10; i++)
            g[i] &= mask;
          mask = ~mask;
          for (let i = 0; i < 10; i++)
            h[i] = h[i] & mask | g[i];
          h[0] = (h[0] | h[1] << 13) & 65535;
          h[1] = (h[1] >>> 3 | h[2] << 10) & 65535;
          h[2] = (h[2] >>> 6 | h[3] << 7) & 65535;
          h[3] = (h[3] >>> 9 | h[4] << 4) & 65535;
          h[4] = (h[4] >>> 12 | h[5] << 1 | h[6] << 14) & 65535;
          h[5] = (h[6] >>> 2 | h[7] << 11) & 65535;
          h[6] = (h[7] >>> 5 | h[8] << 8) & 65535;
          h[7] = (h[8] >>> 8 | h[9] << 5) & 65535;
          let f = h[0] + pad[0];
          h[0] = f & 65535;
          for (let i = 1; i < 8; i++) {
            f = (h[i] + pad[i] | 0) + (f >>> 16) | 0;
            h[i] = f & 65535;
          }
          clean2(g);
        }
        update(data) {
          aexists2(this);
          abytes3(data);
          data = copyBytes2(data);
          const { buffer, blockLen } = this;
          const len = data.length;
          for (let pos = 0; pos < len; ) {
            const take = Math.min(blockLen - this.pos, len - pos);
            if (take === blockLen) {
              for (; blockLen <= len - pos; pos += blockLen)
                this.process(data, pos);
              continue;
            }
            buffer.set(data.subarray(pos, pos + take), this.pos);
            this.pos += take;
            pos += take;
            if (this.pos === blockLen) {
              this.process(buffer, 0, false);
              this.pos = 0;
            }
          }
          return this;
        }
        destroy() {
          this.destroyed = true;
          clean2(this.h, this.r, this.buffer, this.pad);
        }
        digestInto(out) {
          aexists2(this);
          aoutput2(out, this);
          this.finished = true;
          const { buffer, h } = this;
          let { pos } = this;
          if (pos) {
            buffer[pos++] = 1;
            for (; pos < 16; pos++)
              buffer[pos] = 0;
            this.process(buffer, 0, true);
          }
          this.finalize();
          let opos = 0;
          for (let i = 0; i < 8; i++) {
            out[opos++] = h[i] >>> 0;
            out[opos++] = h[i] >>> 8;
          }
        }
        digest() {
          const { buffer, outputLen } = this;
          this.digestInto(buffer);
          const res = buffer.slice(0, outputLen);
          this.destroy();
          return res;
        }
      };
      poly1305 = /* @__PURE__ */ wrapMacConstructor(32, (key) => new Poly1305(key));
    }
  });

  // node_modules/@noble/ciphers/chacha.js
  var chacha_exports = {};
  __export(chacha_exports, {
    __TESTS: () => __TESTS,
    _poly1305_aead: () => _poly1305_aead,
    chacha12: () => chacha12,
    chacha20: () => chacha20,
    chacha20orig: () => chacha20orig,
    chacha20poly1305: () => chacha20poly1305,
    chacha8: () => chacha8,
    hchacha: () => hchacha,
    rngChacha20: () => rngChacha20,
    rngChacha8: () => rngChacha8,
    xchacha20: () => xchacha20,
    xchacha20poly1305: () => xchacha20poly1305
  });
  function chachaCore(s, k, n, out, cnt, rounds = 20) {
    let y00 = s[0], y01 = s[1], y02 = s[2], y03 = s[3], y04 = k[0], y05 = k[1], y06 = k[2], y07 = k[3], y08 = k[4], y09 = k[5], y10 = k[6], y11 = k[7], y12 = cnt, y13 = n[0], y14 = n[1], y15 = n[2];
    let x00 = y00, x01 = y01, x02 = y02, x03 = y03, x04 = y04, x05 = y05, x06 = y06, x07 = y07, x08 = y08, x09 = y09, x10 = y10, x11 = y11, x12 = y12, x13 = y13, x14 = y14, x15 = y15;
    for (let r = 0; r < rounds; r += 2) {
      x00 = x00 + x04 | 0;
      x12 = rotl(x12 ^ x00, 16);
      x08 = x08 + x12 | 0;
      x04 = rotl(x04 ^ x08, 12);
      x00 = x00 + x04 | 0;
      x12 = rotl(x12 ^ x00, 8);
      x08 = x08 + x12 | 0;
      x04 = rotl(x04 ^ x08, 7);
      x01 = x01 + x05 | 0;
      x13 = rotl(x13 ^ x01, 16);
      x09 = x09 + x13 | 0;
      x05 = rotl(x05 ^ x09, 12);
      x01 = x01 + x05 | 0;
      x13 = rotl(x13 ^ x01, 8);
      x09 = x09 + x13 | 0;
      x05 = rotl(x05 ^ x09, 7);
      x02 = x02 + x06 | 0;
      x14 = rotl(x14 ^ x02, 16);
      x10 = x10 + x14 | 0;
      x06 = rotl(x06 ^ x10, 12);
      x02 = x02 + x06 | 0;
      x14 = rotl(x14 ^ x02, 8);
      x10 = x10 + x14 | 0;
      x06 = rotl(x06 ^ x10, 7);
      x03 = x03 + x07 | 0;
      x15 = rotl(x15 ^ x03, 16);
      x11 = x11 + x15 | 0;
      x07 = rotl(x07 ^ x11, 12);
      x03 = x03 + x07 | 0;
      x15 = rotl(x15 ^ x03, 8);
      x11 = x11 + x15 | 0;
      x07 = rotl(x07 ^ x11, 7);
      x00 = x00 + x05 | 0;
      x15 = rotl(x15 ^ x00, 16);
      x10 = x10 + x15 | 0;
      x05 = rotl(x05 ^ x10, 12);
      x00 = x00 + x05 | 0;
      x15 = rotl(x15 ^ x00, 8);
      x10 = x10 + x15 | 0;
      x05 = rotl(x05 ^ x10, 7);
      x01 = x01 + x06 | 0;
      x12 = rotl(x12 ^ x01, 16);
      x11 = x11 + x12 | 0;
      x06 = rotl(x06 ^ x11, 12);
      x01 = x01 + x06 | 0;
      x12 = rotl(x12 ^ x01, 8);
      x11 = x11 + x12 | 0;
      x06 = rotl(x06 ^ x11, 7);
      x02 = x02 + x07 | 0;
      x13 = rotl(x13 ^ x02, 16);
      x08 = x08 + x13 | 0;
      x07 = rotl(x07 ^ x08, 12);
      x02 = x02 + x07 | 0;
      x13 = rotl(x13 ^ x02, 8);
      x08 = x08 + x13 | 0;
      x07 = rotl(x07 ^ x08, 7);
      x03 = x03 + x04 | 0;
      x14 = rotl(x14 ^ x03, 16);
      x09 = x09 + x14 | 0;
      x04 = rotl(x04 ^ x09, 12);
      x03 = x03 + x04 | 0;
      x14 = rotl(x14 ^ x03, 8);
      x09 = x09 + x14 | 0;
      x04 = rotl(x04 ^ x09, 7);
    }
    let oi = 0;
    out[oi++] = y00 + x00 | 0;
    out[oi++] = y01 + x01 | 0;
    out[oi++] = y02 + x02 | 0;
    out[oi++] = y03 + x03 | 0;
    out[oi++] = y04 + x04 | 0;
    out[oi++] = y05 + x05 | 0;
    out[oi++] = y06 + x06 | 0;
    out[oi++] = y07 + x07 | 0;
    out[oi++] = y08 + x08 | 0;
    out[oi++] = y09 + x09 | 0;
    out[oi++] = y10 + x10 | 0;
    out[oi++] = y11 + x11 | 0;
    out[oi++] = y12 + x12 | 0;
    out[oi++] = y13 + x13 | 0;
    out[oi++] = y14 + x14 | 0;
    out[oi++] = y15 + x15 | 0;
  }
  function hchacha(s, k, i, out) {
    const s2 = isLE ? s : swap32IfBE(s.slice(0, 4));
    const k2 = isLE ? k : swap32IfBE(k.slice(0, 8));
    const i2 = isLE ? i : swap32IfBE(i.slice(0, 4));
    const t2 = new Uint32Array(16);
    chachaCore(s2, k2, i2.subarray(1), t2, i2[0]);
    let oi = 0;
    out[oi++] = t2[0] - s2[0] | 0;
    out[oi++] = t2[1] - s2[1] | 0;
    out[oi++] = t2[2] - s2[2] | 0;
    out[oi++] = t2[3] - s2[3] | 0;
    out[oi++] = t2[12] - i2[0] | 0;
    out[oi++] = t2[13] - i2[1] | 0;
    out[oi++] = t2[14] - i2[2] | 0;
    out[oi++] = t2[15] - i2[3] | 0;
    swap32IfBE(out);
    if (!isLE)
      clean2(s2, k2, i2);
    clean2(t2);
  }
  function computeTag(fn, key, nonce, ciphertext, AAD) {
    if (AAD !== void 0)
      abytes3(AAD, void 0, "AAD");
    const authKey = fn(key, nonce, ZEROS32);
    const lengths = u64Lengths(ciphertext.length, AAD ? AAD.length : 0, true);
    const h = poly1305.create(authKey);
    if (AAD)
      updatePadded(h, AAD);
    updatePadded(h, ciphertext);
    h.update(lengths);
    const res = h.digest();
    clean2(authKey, lengths);
    return res;
  }
  var chacha20orig, chacha20, xchacha20, chacha8, chacha12, __TESTS, ZEROS16, updatePadded, ZEROS32, _poly1305_aead, chacha20poly1305, xchacha20poly1305, rngChacha20, rngChacha8;
  var init_chacha = __esm({
    "node_modules/@noble/ciphers/chacha.js"() {
      init_arx();
      init_poly1305();
      init_utils3();
      chacha20orig = /* @__PURE__ */ createCipher(chachaCore, {
        counterRight: false,
        counterLength: 8,
        allowShortKeys: true
      });
      chacha20 = /* @__PURE__ */ createCipher(chachaCore, {
        counterRight: false,
        counterLength: 4,
        allowShortKeys: false
      });
      xchacha20 = /* @__PURE__ */ createCipher(chachaCore, {
        counterRight: false,
        counterLength: 8,
        extendNonceFn: hchacha,
        allowShortKeys: false
      });
      chacha8 = /* @__PURE__ */ createCipher(chachaCore, {
        counterRight: false,
        counterLength: 4,
        rounds: 8
      });
      chacha12 = /* @__PURE__ */ createCipher(chachaCore, {
        counterRight: false,
        counterLength: 4,
        rounds: 12
      });
      __TESTS = /* @__PURE__ */ Object.freeze({ chachaCore });
      ZEROS16 = /* @__PURE__ */ new Uint8Array(16);
      updatePadded = (h, msg) => {
        h.update(msg);
        const leftover = msg.length % 16;
        if (leftover)
          h.update(ZEROS16.subarray(leftover));
      };
      ZEROS32 = /* @__PURE__ */ new Uint8Array(32);
      _poly1305_aead = (xorStream) => (key, nonce, AAD) => {
        const tagLength = 16;
        return {
          encrypt(plaintext, output) {
            const plength = plaintext.length;
            output = getOutput(plength + tagLength, output, false);
            output.set(plaintext);
            const oPlain = output.subarray(0, -tagLength);
            xorStream(key, nonce, oPlain, oPlain, 1);
            const tag = computeTag(xorStream, key, nonce, oPlain, AAD);
            output.set(tag, plength);
            clean2(tag);
            return output;
          },
          decrypt(ciphertext, output) {
            output = getOutput(ciphertext.length - tagLength, output, false);
            const data = ciphertext.subarray(0, -tagLength);
            const passedTag = ciphertext.subarray(-tagLength);
            const tag = computeTag(xorStream, key, nonce, data, AAD);
            if (!equalBytes2(passedTag, tag)) {
              clean2(tag);
              throw new Error("invalid tag");
            }
            output.set(ciphertext.subarray(0, -tagLength));
            xorStream(key, nonce, output, output, 1);
            clean2(tag);
            return output;
          }
        };
      };
      chacha20poly1305 = /* @__PURE__ */ wrapCipher(
        { blockSize: 64, nonceLength: 12, tagLength: 16, withAAD: true },
        /* @__PURE__ */ _poly1305_aead(chacha20)
      );
      xchacha20poly1305 = /* @__PURE__ */ wrapCipher(
        { blockSize: 64, nonceLength: 24, tagLength: 16, withAAD: true },
        /* @__PURE__ */ _poly1305_aead(xchacha20)
      );
      rngChacha20 = /* @__PURE__ */ createPRG(chacha20orig, 64, 32, 8);
      rngChacha8 = /* @__PURE__ */ createPRG(chacha8, 64, 32, 12);
    }
  });

  // src/shared/noise.js
  var require_noise = __commonJS({
    "src/shared/noise.js"(exports, module) {
      "use strict";
      var { x25519: x255192 } = (init_ed25519(), __toCommonJS(ed25519_exports));
      var { sha256: nobleSha256 } = (init_sha2(), __toCommonJS(sha2_exports));
      var { hmac: nobleHmac } = (init_hmac(), __toCommonJS(hmac_exports));
      var { chacha20poly1305: chacha20poly13052 } = (init_chacha(), __toCommonJS(chacha_exports));
      var bytes = require_bytes();
      var PROTOCOL = bytes.utf8("Noise_XX_25519_ChaChaPoly_SHA256");
      var DHLEN = 32;
      var HASHLEN = 32;
      var TAGLEN = 16;
      var EMPTY = bytes.alloc(0);
      var MAX_NONCE = 2n ** 64n - 1n;
      function sha2562(data) {
        return bytes.wrap(nobleSha256(data));
      }
      function hmac2(key, data) {
        return bytes.wrap(nobleHmac(nobleSha256, key, data));
      }
      function hkdf(chainingKey, ikm) {
        const temp = hmac2(chainingKey, ikm);
        const out1 = hmac2(temp, Uint8Array.of(1));
        const out2 = hmac2(temp, bytes.concat([out1, Uint8Array.of(2)]));
        return [out1, out2];
      }
      function checkPublic(publicKey) {
        if (!publicKey || publicKey.length !== DHLEN) throw new Error("Öffentlicher Schlüssel hat falsche Länge");
      }
      var KeyPair = class _KeyPair {
        constructor(privateKey, publicKey, cryptoKey = null) {
          this.privateKey = privateKey ? bytes.copy(privateKey) : null;
          this.publicKey = bytes.copy(publicKey);
          this.cryptoKey = cryptoKey;
        }
        static generate() {
          return _KeyPair.fromPrivate(x255192.utils.randomSecretKey());
        }
        static fromPrivate(raw) {
          if (!raw || raw.length !== DHLEN) throw new Error("X25519-Schlüssel muss 32 Byte lang sein");
          return new _KeyPair(raw, x255192.getPublicKey(raw));
        }
        /** Nicht exportierbarer WebCrypto-Schlüssel (aus IndexedDB) mit seinem öffentlichen Teil. */
        static fromCryptoKey(cryptoKey, publicKey) {
          checkPublic(publicKey);
          return new _KeyPair(null, publicKey, cryptoKey);
        }
        /**
         * Neues Paar, dessen privater Teil sich nicht exportieren lässt (WebCrypto X25519). null, wenn der
         * Browser das nicht kann – dann bleibt es bei generate() (roh, nur in IndexedDB).
         */
        static async generateNonExtractable(subtle = globalThis.crypto?.subtle) {
          try {
            const pair = await subtle.generateKey({ name: "X25519" }, false, ["deriveBits"]);
            const pub = new Uint8Array(await subtle.exportKey("raw", pair.publicKey));
            const keys = _KeyPair.fromCryptoKey(pair.privateKey, pub);
            await keys.dhAsync(_KeyPair.generate().publicKey, subtle);
            return keys;
          } catch {
            return null;
          }
        }
        /** Diffie-Hellman mit rohem privatem Schlüssel. */
        dh(publicKey) {
          checkPublic(publicKey);
          if (!this.privateKey) throw new Error("Dieser Schlüssel geht nur asynchron (dhAsync)");
          return bytes.wrap(x255192.getSharedSecret(this.privateKey, publicKey));
        }
        /** Diffie-Hellman – auch mit dem nicht exportierbaren WebCrypto-Schlüssel. */
        async dhAsync(publicKey, subtle = globalThis.crypto?.subtle) {
          if (this.privateKey) return this.dh(publicKey);
          checkPublic(publicKey);
          const pub = await subtle.importKey("raw", publicKey, { name: "X25519" }, false, []);
          const bits = await subtle.deriveBits({ name: "X25519", public: pub }, this.cryptoKey, 256);
          return bytes.wrap(new Uint8Array(bits));
        }
      };
      var CipherState = class {
        constructor(key = null) {
          this.k = key;
          this.n = 0n;
        }
        hasKey() {
          return this.k !== null;
        }
        nonce() {
          const nonce = new Uint8Array(12);
          new DataView(nonce.buffer).setBigUint64(4, this.n, true);
          return nonce;
        }
        encryptWithAd(ad, plaintext) {
          if (!this.k) return bytes.copy(plaintext);
          if (this.n >= MAX_NONCE) throw new Error("Nonce erschöpft");
          const out = chacha20poly13052(this.k, this.nonce(), ad).encrypt(plaintext);
          this.n += 1n;
          return bytes.wrap(out);
        }
        decryptWithAd(ad, ciphertext) {
          if (!this.k) return bytes.copy(ciphertext);
          if (ciphertext.length < TAGLEN) throw new Error("Chiffretext zu kurz");
          if (this.n >= MAX_NONCE) throw new Error("Nonce erschöpft");
          const out = chacha20poly13052(this.k, this.nonce(), ad).decrypt(ciphertext);
          this.n += 1n;
          return bytes.wrap(out);
        }
      };
      var SymmetricState = class {
        constructor() {
          this.h = PROTOCOL.length <= HASHLEN ? bytes.concat([PROTOCOL, bytes.alloc(HASHLEN - PROTOCOL.length)]) : sha2562(PROTOCOL);
          this.ck = bytes.copy(this.h);
          this.cipher = new CipherState();
        }
        mixHash(data) {
          this.h = sha2562(bytes.concat([this.h, data]));
        }
        mixKey(ikm) {
          const [ck, key] = hkdf(this.ck, ikm);
          this.ck = ck;
          this.cipher = new CipherState(key);
        }
        encryptAndHash(plaintext) {
          const ciphertext = this.cipher.encryptWithAd(this.h, plaintext);
          this.mixHash(ciphertext);
          return ciphertext;
        }
        decryptAndHash(ciphertext) {
          const plaintext = this.cipher.decryptWithAd(this.h, ciphertext);
          this.mixHash(ciphertext);
          return plaintext;
        }
        split() {
          const [k1, k2] = hkdf(this.ck, EMPTY);
          return [new CipherState(k1), new CipherState(k2)];
        }
      };
      var XX = [["e"], ["e", "ee", "s", "es"], ["s", "se"]];
      function runSync(steps) {
        let r = steps.next();
        while (!r.done) {
          const [keys, publicKey] = r.value;
          r = steps.next(keys.dh(publicKey));
        }
        return r.value;
      }
      async function runAsync(steps) {
        let r = steps.next();
        while (!r.done) {
          const [keys, publicKey] = r.value;
          r = steps.next(await keys.dhAsync(publicKey));
        }
        return r.value;
      }
      var HandshakeState = class {
        /**
         * @param {{initiator: boolean, prologue: Uint8Array, s: KeyPair, e?: KeyPair}} options
         *   e nur für Tests mit festen Schlüsseln.
         */
        constructor({ initiator, prologue, s, e = null }) {
          this.initiator = initiator;
          this.s = s;
          this.e = e;
          this.re = null;
          this.rs = null;
          this.step = 0;
          this.symmetric = new SymmetricState();
          this.symmetric.mixHash(prologue);
        }
        get finished() {
          return this.step >= XX.length;
        }
        get handshakeHash() {
          return this.symmetric.h;
        }
        get remoteStaticKey() {
          return this.rs;
        }
        myTurn() {
          return this.step % 2 === 0 === this.initiator;
        }
        /** Welches DH ein Token braucht: [eigenes Paar, fremder öffentlicher Schlüssel]. */
        dhFor(token) {
          switch (token) {
            case "ee":
              return [this.e, this.re];
            case "es":
              return this.initiator ? [this.e, this.rs] : [this.s, this.re];
            case "se":
              return this.initiator ? [this.s, this.re] : [this.e, this.rs];
            default:
              throw new Error(`Unbekanntes Token ${token}`);
          }
        }
        *writeSteps(payload) {
          if (this.finished || !this.myTurn()) throw new Error("Handshake: nicht an der Reihe");
          const parts = [];
          for (const token of XX[this.step]) {
            if (token === "e") {
              if (!this.e) this.e = KeyPair.generate();
              parts.push(this.e.publicKey);
              this.symmetric.mixHash(this.e.publicKey);
            } else if (token === "s") {
              parts.push(this.symmetric.encryptAndHash(this.s.publicKey));
            } else {
              this.symmetric.mixKey(yield this.dhFor(token));
            }
          }
          parts.push(this.symmetric.encryptAndHash(payload));
          this.step += 1;
          return bytes.concat(parts);
        }
        *readSteps(message) {
          if (this.finished || this.myTurn()) throw new Error("Handshake: nicht an der Reihe");
          let offset = 0;
          const take = (n) => {
            if (offset + n > message.length) throw new Error("Handshake-Nachricht zu kurz");
            const part = message.subarray(offset, offset + n);
            offset += n;
            return part;
          };
          for (const token of XX[this.step]) {
            if (token === "e") {
              this.re = bytes.copy(take(DHLEN));
              this.symmetric.mixHash(this.re);
            } else if (token === "s") {
              const len = this.symmetric.cipher.hasKey() ? DHLEN + TAGLEN : DHLEN;
              this.rs = this.symmetric.decryptAndHash(take(len));
            } else {
              this.symmetric.mixKey(yield this.dhFor(token));
            }
          }
          const payload = this.symmetric.decryptAndHash(message.subarray(offset));
          this.step += 1;
          return payload;
        }
        writeMessage(payload = EMPTY) {
          return runSync(this.writeSteps(payload));
        }
        readMessage(message) {
          return runSync(this.readSteps(message));
        }
        /** Wie writeMessage – auch mit nicht exportierbarem eigenem Schlüssel (Browser). */
        writeMessageAsync(payload = EMPTY) {
          return runAsync(this.writeSteps(payload));
        }
        readMessageAsync(message) {
          return runAsync(this.readSteps(message));
        }
        /** Nach dem Handshake: { send, recv } für diese Seite. */
        split() {
          if (!this.finished) throw new Error("Handshake nicht abgeschlossen");
          const [c1, c2] = this.symmetric.split();
          return this.initiator ? { send: c1, recv: c2 } : { send: c2, recv: c1 };
        }
      };
      module.exports = { KeyPair, CipherState, HandshakeState, sha256: sha2562, EMPTY };
    }
  });

  // src/renderer/phonecompat.js
  var require_phonecompat = __commonJS({
    "src/renderer/phonecompat.js"(exports, module) {
      "use strict";
      (function(root, factory) {
        const api = factory();
        if (typeof module === "object" && module.exports) module.exports = api;
        else root.MeshPhoneCompat = api;
      })(globalThis, () => {
        const API_LEVEL = 9;
        const NEEDED = 3;
        const UPDATE_URL = "https://git.3dns.eu/dom1nic/meshup/releases/tag/nightly";
        const LEVEL_2 = "around upload sendMedia sendVoice poll vote edit delete forward retry info votes reactors typing chatSet clearChat deleteChat chatInfo contacts startChat block createGroup group fileInfo fileChunk download search stories storyMedia storySeen storyReply storyPost storyDelete storyViews";
        const LEVEL_3 = "callStart callAccept callDecline callHangUp callJoin callTake callTransfer callMute callCamera callSignal";
        const LEVEL_5 = "broadcast";
        const LEVEL_6 = "pollClose";
        const LEVEL_7 = "locationRequest locationShare locationDecline";
        const REQUEST_LEVEL = Object.freeze(
          Object.fromEntries([
            ...LEVEL_2.split(" ").map((t2) => [t2, 2]),
            ...LEVEL_3.split(" ").map((t2) => [t2, 3]),
            ...LEVEL_5.split(" ").map((t2) => [t2, 5]),
            ...LEVEL_6.split(" ").map((t2) => [t2, 6]),
            ...LEVEL_7.split(" ").map((t2) => [t2, 7])
          ])
        );
        const FEATURE_LEVEL = Object.freeze({
          chats: 1,
          media: 2,
          files: 2,
          voice: 2,
          polls: 2,
          manage: 2,
          groups: 2,
          contacts: 2,
          search: 2,
          status: 2,
          calls: 3,
          broadcast: 5,
          pollEnd: 6,
          locationRequest: 7
        });
        function levelOf(hello) {
          const api = Number(hello?.api);
          if (Number.isInteger(api) && api >= 1) return Math.min(api, 1e3);
          if (Number(hello?.calls) >= 1) return 3;
          return null;
        }
        function requiredLevel(t2) {
          return Object.hasOwn(REQUEST_LEVEL, t2) ? REQUEST_LEVEL[t2] : 1;
        }
        function supports(api, feature) {
          const need = Object.hasOwn(FEATURE_LEVEL, feature) ? FEATURE_LEVEL[feature] : 1;
          return api == null || api >= need;
        }
        function isOutdated(api) {
          return api != null && api < NEEDED;
        }
        function isUnknownRequest(code, message) {
          if (code === "UNKNOWN_REQUEST") return true;
          if (code) return false;
          return /^(unbekannte anfrage|unknown request)$/i.test(String(message ?? "").trim());
        }
        return Object.freeze({ API_LEVEL, NEEDED, UPDATE_URL, REQUEST_LEVEL, FEATURE_LEVEL, levelOf, requiredLevel, supports, isOutdated, isUnknownRequest });
      });
    }
  });

  // src/shared/link.js
  var require_link = __commonJS({
    "src/shared/link.js"(exports, module) {
      "use strict";
      var bytes = require_bytes();
      var { Emitter } = require_emitter();
      var { HandshakeState, EMPTY, sha256: sha2562 } = require_noise();
      var { API_LEVEL, levelOf, requiredLevel, isUnknownRequest } = require_phonecompat();
      var MAGIC = bytes.wrap(Uint8Array.of(77, 83, 72, 68, 1));
      var PROLOGUE = bytes.utf8("MeshUp-desktop/1");
      var CHUNK = 6e4;
      var MAX_MESSAGE = 16 * 1024 * 1024;
      var HANDSHAKE_TIMEOUT_MS = 1e4;
      var REQUEST_TIMEOUT_MS = 2e4;
      var SECRET_LIFETIME_MS = 10 * 60 * 1e3;
      var REJECT_LINGER_MS = 2e3;
      var MIN_RATE = 32 * 1024;
      var TIMING = Object.freeze({ pingActive: 1e4, pingIdle: 25e3, deadActive: 2e4, deadIdle: 45e3, probe: 6e3, tick: 1e3 });
      function unref(timer) {
        timer?.unref?.();
        return timer;
      }
      var Reader = class {
        constructor(socket) {
          this.chunks = [];
          this.length = 0;
          this.waiter = null;
          this.error = null;
          this.ended = false;
          this.onData = null;
          this.listener = (d) => {
            this.chunks.push(d);
            this.length += d.length;
            this.onData?.(d.length);
            this.wake();
          };
          socket.on("data", this.listener);
          const end = () => {
            this.ended = true;
            this.wake();
          };
          socket.on("end", end);
          socket.on("close", end);
          socket.on("error", (e) => {
            this.error = e;
            this.wake();
          });
        }
        wake() {
          const w = this.waiter;
          this.waiter = null;
          if (w) w();
        }
        async read(n) {
          while (this.length < n) {
            if (this.error) throw this.error;
            if (this.ended) throw new Error("Verbindung geschlossen");
            await new Promise((resolve) => {
              this.waiter = resolve;
            });
          }
          const all = this.chunks.length === 1 ? this.chunks[0] : bytes.concat(this.chunks);
          const out = bytes.copy(all.subarray(0, n));
          const rest = all.subarray(n);
          this.chunks = rest.length ? [rest] : [];
          this.length = rest.length;
          return out;
        }
        async readFrame() {
          const len = bytes.readU16(await this.read(2));
          if (len === 0) throw new Error("Leere Nachricht");
          return this.read(len);
        }
      };
      function frame(data) {
        const out = bytes.alloc(2 + data.length);
        out[0] = data.length >> 8;
        out[1] = data.length & 255;
        out.set(data, 2);
        return out;
      }
      function linkError(code, message) {
        return Object.assign(new Error(message), { code });
      }
      function discoveryId(publicKey) {
        return bytes.hex(sha2562(publicKey)).slice(0, 16);
      }
      var Liveness = class {
        /** @param {{now?: () => number, minRate?: number}} [options] */
        constructor({ now = Date.now, minRate = MIN_RATE } = {}) {
          this.now = now;
          this.minRate = minRate;
          const t2 = now();
          this.lastReceived = t2;
          this.lastSent = t2;
          this.lastPing = t2;
          this.sentSince = 0;
          this.probeUntil = 0;
        }
        /** Etwas vom Handy angekommen. */
        received() {
          this.lastReceived = this.now();
          this.sentSince = 0;
          this.probeUntil = 0;
        }
        /** Selbst gesendet (Byte). */
        sent(count) {
          this.lastSent = this.now();
          this.sentSince += count;
        }
        /** Ein Ping ist raus. */
        pinged() {
          this.lastPing = this.now();
        }
        /** Jetzt eine Antwort verlangen: Kommt binnen ms nichts, gilt die Verbindung als tot. */
        probe(ms) {
          const until = this.now() + ms;
          if (!this.probeUntil || until < this.probeUntil) this.probeUntil = until;
        }
        /**
         * 'dead', 'ping' oder null. pingMs: spätestens dann selbst etwas senden; deadMs: so lange darf vom
         * Handy nichts kommen.
         */
        check(pingMs, deadMs) {
          const now = this.now();
          const backlog = this.sentSince / this.minRate * 1e3;
          if (this.probeUntil && now >= this.probeUntil + backlog) return "dead";
          if (now - this.lastReceived >= deadMs + backlog) return "dead";
          if (now - this.lastSent >= pingMs) return "ping";
          if (now - this.lastReceived >= pingMs && now - this.lastPing >= pingMs) return "ping";
          return null;
        }
      };
      var Session = class extends Emitter {
        /**
         * @param {{timing?: typeof TIMING, now?: () => number}} [options] timing/now nur für Tests
         */
        constructor(socket, reader, ciphers, phoneKey, phoneName, { timing = TIMING, now = Date.now } = {}) {
          super();
          this.socket = socket;
          this.reader = reader;
          this.send_ = ciphers.send;
          this.recv = ciphers.recv;
          this.phoneKey = phoneKey;
          this.phoneName = phoneName;
          this.calls = 0;
          this.api = null;
          this.apiReported = false;
          this.appVersion = null;
          this.push = null;
          this.canWake = () => true;
          this.address = socket.label || `${socket.remoteAddress}:${socket.remotePort}`;
          this.pending = /* @__PURE__ */ new Map();
          this.nextId = 1;
          this.closed = false;
          this.active = false;
          this.timing = timing;
          this.liveness = new Liveness({ now });
          reader.onData = () => this.liveness.received();
          this.ticker = unref(setInterval(() => this.tick(), timing.tick));
          socket.on("close", () => this.close());
          this.loop().catch((e) => this.close(e));
        }
        send(message) {
          if (this.closed) throw linkError("NOT_CONNECTED", "Nicht verbunden");
          const data = bytes.utf8(JSON.stringify(message));
          if (data.length > MAX_MESSAGE) throw linkError("TOO_LARGE", "Nachricht zu groß");
          let offset = 0;
          do {
            const n = Math.min(CHUNK, data.length - offset);
            const last = offset + n >= data.length;
            const plain = bytes.alloc(1 + n);
            plain[0] = last ? 1 : 0;
            plain.set(data.subarray(offset, offset + n), 1);
            this.socket.write(frame(this.send_.encryptWithAd(EMPTY, plain)));
            offset += n;
          } while (offset < data.length);
          this.liveness.sent(data.length);
        }
        trySend(message) {
          try {
            this.send(message);
          } catch {
          }
        }
        /** Wie viele Bytes noch auf der Leitung zum Handy warten (Anrufe verwerfen dann Bilder). */
        get backlog() {
          return Number(this.socket.writableLength) || 0;
        }
        /** Fenster vorn oder Anruf: kurze Lebenszeichen, ein verschwundenes Handy fällt schneller auf. */
        setActive(active) {
          this.active = !!active;
        }
        /** Lebt die Verbindung noch? Ping senden; kommt binnen ms nichts zurück, wird getrennt. */
        probe(ms = this.timing.probe) {
          if (this.closed) return;
          this.liveness.probe(ms);
          this.ping();
        }
        ping() {
          this.liveness.pinged();
          this.trySend({ t: "ping" });
        }
        /** So lange kam nichts mehr vom Handy (ms). */
        silentFor() {
          return this.liveness.now() - this.liveness.lastReceived;
        }
        tick() {
          if (this.closed) return;
          const busy = this.active || this.pending.size > 0;
          const t2 = this.timing;
          const state = this.liveness.check(busy ? t2.pingActive : t2.pingIdle, busy ? t2.deadActive : t2.deadIdle);
          if (state === "dead") {
            const silent = Math.round(this.silentFor() / 1e3);
            const sent = Math.round(this.liveness.sentSince / 1024);
            this.close(linkError("SILENT", `Das Handy antwortet nicht mehr (seit ${silent} s still, ${sent} KiB unbeantwortet gesendet)`));
          } else if (state === "ping") {
            this.ping();
          }
        }
        /**
         * Anfrage an das Handy, z. B. request('chats'). Liefert die Antwort ohne id/ok. Kann die App auf
         * dem Handy das nicht (zu alt), gibt es den Fehler OUTDATED – gar nicht erst gesendet, wenn die
         * Stufe schon bekannt ist.
         */
        request(t2, params = {}, timeoutMs = REQUEST_TIMEOUT_MS) {
          if (this.api != null && requiredLevel(t2) > this.api) return Promise.reject(linkError("OUTDATED", "MeshUp auf dem Handy ist zu alt"));
          const id = this.nextId++;
          return new Promise((resolve, reject) => {
            const timer = setTimeout(() => {
              this.pending.delete(id);
              reject(linkError("NO_RESPONSE", "Das Handy antwortet nicht"));
            }, timeoutMs);
            this.pending.set(id, { resolve, reject, timer, t: t2 });
            try {
              this.send({ ...params, id, t: t2 });
            } catch (e) {
              clearTimeout(timer);
              this.pending.delete(id);
              reject(e);
            }
          });
        }
        /**
         * Ältere App ohne Stufe im Hello (1 oder 2): einmal mit einer Anfrage der Stufe 2 nachsehen –
         * die Suche ohne Text kostet auf dem Handy nichts.
         */
        async detectApi() {
          if (this.api != null) return this.api;
          try {
            await this.request("search", { query: "" }, 1e4);
            if (this.api == null) {
              this.api = 2;
              this.emit("api", this.api);
            }
          } catch {
          }
          return this.api;
        }
        /**
         * Das Handy kennt die Anfrage t nicht: Seine Stufe liegt darunter. Eine selbst gemeldete Stufe bleibt –
         * dann ging es um etwas innerhalb der Anfrage (z. B. eine neue Gruppenaktion).
         */
        markOutdated(t2) {
          const below = requiredLevel(t2) - 1;
          if (below < 1 || this.apiReported) return;
          const api = this.api == null ? below : Math.min(this.api, below);
          if (api === this.api) return;
          this.api = api;
          this.emit("api", api);
        }
        async loop() {
          while (!this.closed) {
            const parts = [];
            let size = 0;
            for (; ; ) {
              const plain = this.recv.decryptWithAd(EMPTY, await this.reader.readFrame());
              if (plain.length === 0) throw new Error("Leeres Stück");
              size += plain.length - 1;
              if (size > MAX_MESSAGE) throw new Error("Nachricht zu groß");
              parts.push(plain.subarray(1));
              if (plain[0] & 1) break;
            }
            this.dispatch(JSON.parse(bytes.text(bytes.concat(parts))));
          }
        }
        dispatch(m) {
          if (!m || typeof m !== "object") return;
          if (m.t === "ping") return this.trySend({ t: "pong" });
          if (m.t === "pong") return void 0;
          if (m.t === "event") return this.emit("event", m);
          if (m.t === "unlinked") return this.emit("unlinked");
          if (m.t === "push") return this.updatePush(m.push);
          if (typeof m.id === "number" && this.pending.has(m.id)) {
            const p = this.pending.get(m.id);
            this.pending.delete(m.id);
            clearTimeout(p.timer);
            const { id, ok, error, code, ...result } = m;
            if (ok) {
              p.resolve(result);
            } else if (isUnknownRequest(code, error)) {
              this.markOutdated(p.t);
              p.reject(linkError("OUTDATED", error || "Unbekannte Anfrage"));
            } else if (error) {
              p.reject(Object.assign(new Error(error), typeof code === "string" ? { code } : {}));
            } else {
              p.reject(linkError("PHONE_ERROR", "Fehler auf dem Handy"));
            }
          }
          return void 0;
        }
        /**
         * Neue Push-Adresse des Handys (ab Stufe 8, null = Push aus): übernehmen, melden ('push' – der Server speichert sie
         * für Weckrufe auch ohne Verbindung) und erst danach bestätigen – mit null, wenn dieser Computer sie nicht wecken kann.
         */
        updatePush(push) {
          this.push = typeof push === "string" && push ? push.slice(0, 512) : null;
          this.emit("push", this.push);
          this.trySend({ t: "pushOk", push: this.push && this.canWake(this.push) ? this.push : null });
        }
        /** Letzte Nachricht senden und ordentlich beenden – sie kommt noch an, bevor die Verbindung zugeht. */
        finish(message) {
          if (this.closed) return;
          this.trySend(message);
          try {
            this.socket.end();
          } catch {
          }
          unref(setTimeout(() => this.close(), REJECT_LINGER_MS));
        }
        close(error) {
          if (this.closed) return;
          this.closed = true;
          clearInterval(this.ticker);
          for (const p of this.pending.values()) {
            clearTimeout(p.timer);
            p.reject(linkError("DISCONNECTED", "Verbindung zum Handy getrennt"));
          }
          this.pending.clear();
          this.socket.destroy();
          this.emit("close", error);
        }
      };
      function parseHello(data) {
        try {
          const hello = JSON.parse(bytes.text(data) || "{}");
          return hello && typeof hello === "object" ? hello : {};
        } catch {
          return {};
        }
      }
      function sendRejection(socket, cipher, reason) {
        return new Promise((resolve) => {
          const body = bytes.utf8(JSON.stringify({ t: "rejected", reason }));
          const plain = bytes.concat([Uint8Array.of(1), body]);
          const timer = unref(
            setTimeout(() => {
              socket.destroy();
              resolve();
            }, REJECT_LINGER_MS)
          );
          socket.once("close", () => {
            clearTimeout(timer);
            resolve();
          });
          socket.end(frame(cipher.encryptWithAd(EMPTY, plain)));
        });
      }
      var LinkEndpoint = class extends Emitter {
        /**
         * @param {{identity: import('./noise').KeyPair, store: object, name: string, appVersion?: string|null,
         *          timing?: typeof TIMING, kind?: string|null, relay?: string|null, canWake?: (push: string) => boolean}} options
         *   kind: Art im Handshake (z. B. 'browser', ältere Handys übergehen sie); relay: über welchen Mesh-Node dieser
         *   Computer erreichbar ist (steht dann als r=1 im QR-Code); canWake: kann er diese Push-Adresse wecken?
         */
        constructor({ identity, store, name, appVersion = null, timing = TIMING, kind = null, relay = null, canWake = () => true }) {
          super();
          this.identity = identity;
          this.store = store;
          this.name = name;
          this.appVersion = appVersion;
          this.timing = timing;
          this.kind = kind;
          this.relay = relay;
          this.canWake = canWake;
          this.session = null;
          this.secret = null;
          this.secretExpires = 0;
          this.rotateTimer = null;
        }
        get discoveryId() {
          return discoveryId(this.identity.publicKey);
        }
        stop() {
          clearTimeout(this.rotateTimer);
          this.session?.close();
        }
        /** Neues Kopplungsgeheimnis — gilt zehn Minuten oder bis zur nächsten Kopplung. */
        rotateSecret() {
          this.secret = bytes.random(16);
          this.secretExpires = Date.now() + SECRET_LIFETIME_MS;
          clearTimeout(this.rotateTimer);
          this.rotateTimer = unref(setTimeout(() => this.rotateSecret(), SECRET_LIFETIME_MS));
          this.emit("pairing", this.pairing());
        }
        /** Adressen im lokalen Netz für den QR-Code (DesktopServer); im Browser keine. */
        addresses() {
          return [];
        }
        /**
         * Inhalt des QR-Codes: meshup://link?k=…&s=…&a=…&r=1&n=…&v=1 – a: Adressen im lokalen Netz, r=1: auch über den
         * Mesh-Node erreichbar (Handy ab Stufe 9; ältere brauchen a und übergehen r).
         */
        pairing() {
          const addresses = this.addresses();
          const params = {
            k: bytes.base64url(this.identity.publicKey),
            s: bytes.base64url(this.secret),
            ...addresses.length ? { a: addresses.join(",") } : {},
            ...this.relay ? { r: "1" } : {},
            n: this.name,
            v: "1"
          };
          const query = Object.entries(params).map(([k, v]) => `${k}=${encodeURIComponent(v)}`).join("&");
          return { uri: `meshup://link?${query}`, expires: this.secretExpires, addresses, relay: this.relay };
        }
        /**
         * Neue Verbindung vom Handy annehmen (oder abweisen). Wirft bei Fehlern; der Aufrufer schließt dann den Socket
         * und meldet 'rejected'.
         */
        async accept(socket) {
          socket.setNoDelay?.(true);
          const timer = setTimeout(() => socket.destroy(new Error("Handshake dauert zu lange")), HANDSHAKE_TIMEOUT_MS);
          unref(timer);
          let hello;
          let hs;
          const reader = new Reader(socket);
          try {
            const magic = await reader.read(MAGIC.length);
            if (!bytes.equal(magic, MAGIC)) throw new Error("Kein MeshUp-Handy");
            hs = new HandshakeState({ initiator: false, prologue: PROLOGUE, s: this.identity });
            await hs.readMessageAsync(await reader.readFrame());
            const info = { name: this.name, app: "MeshUp Desktop", version: 1, api: API_LEVEL, appVersion: this.appVersion, ...this.kind ? { kind: this.kind } : {} };
            socket.write(frame(await hs.writeMessageAsync(bytes.utf8(JSON.stringify(info)))));
            hello = parseHello(await hs.readMessageAsync(await reader.readFrame()));
          } finally {
            clearTimeout(timer);
          }
          const phoneKey = bytes.hex(hs.remoteStaticKey);
          const phoneName = String(hello.name || "").slice(0, 64);
          let paired = false;
          let refusal = null;
          if (typeof hello.secret === "string") {
            let given = null;
            try {
              given = bytes.fromBase64(hello.secret);
            } catch {
              given = null;
            }
            const valid = !!this.secret && bytes.equal(given, this.secret) && Date.now() < this.secretExpires;
            if (valid) paired = true;
            else refusal = { reason: "pairing-expired", message: "Kopplungsgeheimnis ungültig oder abgelaufen" };
          } else if (this.store.phone?.key !== phoneKey) {
            refusal = { reason: this.store.phone ? "unknown-phone" : "not-paired", message: "Unbekanntes Handy" };
          }
          const ciphers = hs.split();
          if (refusal) {
            await sendRejection(socket, ciphers.send, refusal.reason);
            throw Object.assign(new Error(refusal.message), { code: "REJECTED", reason: refusal.reason, phone: { key: phoneKey, name: phoneName } });
          }
          const session = new Session(socket, reader, ciphers, phoneKey, phoneName, { timing: this.timing });
          session.canWake = (push) => this.canWake(push);
          session.calls = Math.max(0, Math.floor(Number(hello.calls) || 0));
          session.api = levelOf(hello);
          session.apiReported = Number.isInteger(hello.api) && hello.api >= 1;
          session.appVersion = typeof hello.appVersion === "string" && hello.appVersion ? hello.appVersion.slice(0, 32) : null;
          session.push = typeof hello.push === "string" ? hello.push.slice(0, 512) : null;
          const details = { push: session.push, appVersion: session.appVersion };
          if (paired) {
            this.store.setPhone({ key: phoneKey, name: phoneName, pairedAt: Date.now(), lastSeen: Date.now(), ...details });
            this.rotateSecret();
            this.emit("paired", session);
          } else {
            this.store.touchPhone(phoneName, details);
          }
          const previous = this.session;
          this.session = session;
          previous?.close();
          session.on("close", (error) => {
            if (this.session === session) this.session = null;
            this.emit("closed", session, error);
          });
          session.on("push", (push) => {
            if (this.store.phone?.key === session.phoneKey) this.store.setPhone({ ...this.store.phone, push });
            this.emit("push", session);
          });
          session.once("unlinked", () => {
            if (this.store.phone?.key !== session.phoneKey) return;
            this.unlink();
            this.emit("unlinked", session);
          });
          session.ping();
          if (session.push && !this.canWake(session.push) && (session.api ?? 0) >= 8) session.trySend({ t: "pushOk", push: null });
          this.emit("session", session);
        }
        /**
         * Handy abmelden: vergessen und Verbindung trennen. notify: Ist es gerade verbunden, erfährt es das
         * ({t: 'unlinked'}, ab Stufe 9 vergisst es diesen Computer dann auch).
         */
        unlink({ notify = false } = {}) {
          const session = this.session;
          this.store.clearPhone();
          if (session && notify) session.finish({ t: "unlinked" });
          else session?.close();
          this.rotateSecret();
        }
      };
      module.exports = {
        LinkEndpoint,
        Session,
        Liveness,
        Reader,
        frame,
        discoveryId,
        linkError,
        parseHello,
        sendRejection,
        MAGIC,
        PROLOGUE,
        TIMING,
        CHUNK,
        MAX_MESSAGE,
        SECRET_LIFETIME_MS
      };
    }
  });

  // src/shared/relay.js
  var require_relay = __commonJS({
    "src/shared/relay.js"(exports, module) {
      "use strict";
      var bytes = require_bytes();
      var { Emitter } = require_emitter();
      var { HandshakeState, EMPTY } = require_noise();
      var { Reader, frame } = require_link();
      var MAGIC_CONTROL = bytes.wrap(Uint8Array.of(77, 83, 72, 82, 1));
      var MAGIC_DATA = bytes.wrap(Uint8Array.of(77, 83, 72, 82, 2));
      var PROLOGUE = bytes.utf8("MeshUp-relay/1");
      var CHUNK = 6e4;
      var MAX_MESSAGE = 1024 * 1024;
      var HANDSHAKE_TIMEOUT_MS = 1e4;
      var REQUEST_TIMEOUT_MS = 1e4;
      var PING_MS = 3e4;
      var DEAD_MS = 75e3;
      var BACKOFF_MS = Object.freeze([1e3, 2e3, 5e3, 1e4, 3e4, 6e4]);
      var MAX_OPENING = 4;
      var unref = (timer) => {
        timer?.unref?.();
        return timer;
      };
      var RelayControl = class _RelayControl extends Emitter {
        /** Handshake über einen frisch verbundenen Socket; info = Nachricht 2 des Nodes ({name, version, features, wake?}). */
        static async connect(socket, identity) {
          const timer = unref(setTimeout(() => socket.destroy(new Error("Mesh-Node antwortet nicht")), HANDSHAKE_TIMEOUT_MS));
          try {
            const reader = new Reader(socket);
            socket.write(MAGIC_CONTROL);
            const hs = new HandshakeState({ initiator: true, prologue: PROLOGUE, s: identity });
            socket.write(frame(await hs.writeMessageAsync()));
            let info = {};
            try {
              info = JSON.parse(bytes.text(await hs.readMessageAsync(await reader.readFrame())) || "{}") || {};
            } catch (e) {
              if (!(e instanceof SyntaxError)) throw e;
            }
            socket.write(frame(await hs.writeMessageAsync(bytes.utf8(JSON.stringify({ version: 1 })))));
            return new _RelayControl(socket, reader, hs.split(), info, hs.remoteStaticKey);
          } catch (e) {
            socket.destroy();
            throw e;
          } finally {
            clearTimeout(timer);
          }
        }
        constructor(socket, reader, ciphers, info, nodeKey) {
          super();
          this.socket = socket;
          this.reader = reader;
          this.ciphers = ciphers;
          this.info = info && typeof info === "object" ? info : {};
          this.nodeKey = nodeKey;
          this.lastReceived = Date.now();
          this.nextRef = 1;
          this.waiting = /* @__PURE__ */ new Map();
          this.closedFlag = false;
          reader.onData = () => {
            this.lastReceived = Date.now();
          };
          socket.on("close", () => this.close());
          this.closed = this.loop().then(
            () => null,
            (e) => e
          );
          this.closed.then((e) => this.close(e));
        }
        get features() {
          return Array.isArray(this.info.features) ? this.info.features.map(String) : [];
        }
        send(message) {
          if (this.closedFlag) return;
          try {
            const data = bytes.utf8(JSON.stringify(message));
            let offset = 0;
            do {
              const n = Math.min(CHUNK, data.length - offset);
              const plain = bytes.alloc(1 + n);
              plain[0] = offset + n >= data.length ? 1 : 0;
              plain.set(data.subarray(offset, offset + n), 1);
              this.socket.write(frame(this.ciphers.send.encryptWithAd(EMPTY, plain)));
              offset += n;
            } while (offset < data.length);
          } catch {
            this.socket.destroy();
          }
        }
        /** Anfrage mit eigener ref; liefert die Antwort mit derselben ref – oder null (keine Antwort, getrennt). */
        request(message, timeoutMs = REQUEST_TIMEOUT_MS) {
          if (this.closedFlag) return Promise.resolve(null);
          const ref = this.nextRef++;
          return new Promise((resolve) => {
            const timer = unref(
              setTimeout(() => {
                this.waiting.delete(ref);
                resolve(null);
              }, timeoutMs)
            );
            this.waiting.set(ref, (reply) => {
              clearTimeout(timer);
              resolve(reply);
            });
            this.send({ ...message, ref });
          });
        }
        async loop() {
          for (; ; ) {
            const parts = [];
            let size = 0;
            for (; ; ) {
              const plain = this.ciphers.recv.decryptWithAd(EMPTY, await this.reader.readFrame());
              if (plain.length === 0) throw new Error("Leeres Stück");
              size += plain.length - 1;
              if (size > MAX_MESSAGE) throw new Error("Nachricht zu groß");
              parts.push(plain.subarray(1));
              if (plain[0] & 1) break;
            }
            let m;
            try {
              m = JSON.parse(bytes.text(bytes.concat(parts)));
            } catch {
              continue;
            }
            if (!m || typeof m !== "object") continue;
            if (m.t === "ping") this.send({ t: "pong" });
            if (m.ref != null && this.waiting.has(m.ref)) {
              const done = this.waiting.get(m.ref);
              this.waiting.delete(m.ref);
              done(m);
            }
            this.emit("message", m);
          }
        }
        close(error) {
          if (this.closedFlag) return;
          this.closedFlag = true;
          for (const done of this.waiting.values()) done(null);
          this.waiting.clear();
          this.socket.destroy();
          this.emit("close", error);
        }
      };
      var RelayLink = class extends Emitter {
        /**
         * @param {{dial: () => Promise<object>, identity: import('./noise').KeyPair, onTunnel: (socket: object, from: string) => void,
         *          accept?: (from: string) => boolean, backoff?: number[], pingMs?: number, deadMs?: number}} options
         *   dial: neue Verbindung zum Node (für die Steuerverbindung und jede Datenverbindung); onTunnel: angenommene
         *   Datenverbindung, die Bytes des Handys folgen; accept: von wem Tunnel angenommen werden.
         */
        constructor({ dial, identity, onTunnel, accept = () => true, backoff = BACKOFF_MS, pingMs = PING_MS, deadMs = DEAD_MS }) {
          super();
          this.dial = dial;
          this.identity = identity;
          this.onTunnel = onTunnel;
          this.accept = accept;
          this.backoff = backoff;
          this.pingMs = pingMs;
          this.deadMs = deadMs;
          this.running = false;
          this.control = null;
          this.watching = [];
          this.online = /* @__PURE__ */ new Set();
          this.state = "connecting";
          this.since = Date.now();
          this.error = null;
          this.opening = 0;
          this.kickResolve = null;
          this.info = {};
        }
        get features() {
          return this.control?.features || [];
        }
        /** Rechner, an deren Push-Adressen der Node für uns wecken darf (relay/src/wake.js); leer: keine Weckrufe. */
        get wakeHosts() {
          if (!this.features.includes("wake")) return [];
          const hosts = this.info?.wake?.hosts;
          return Array.isArray(hosts) ? hosts.map((h) => String(h).toLowerCase()) : [];
        }
        setState(state, error = null) {
          this.error = error;
          if (state === this.state) return;
          this.state = state;
          this.since = Date.now();
          this.emit("state", state, error);
        }
        start() {
          if (this.running) return;
          this.running = true;
          this.loop();
        }
        stop() {
          this.running = false;
          this.kick();
          this.control?.close();
        }
        /** Wartende Versuche sofort starten (Netz wieder da, Seite wieder sichtbar); eine stumme Verbindung prüfen. */
        kick() {
          const r = this.kickResolve;
          this.kickResolve = null;
          r?.();
          this.control?.send({ t: "ping" });
        }
        pause(ms) {
          return new Promise((resolve) => {
            const timer = setTimeout(done, ms);
            function done() {
              clearTimeout(timer);
              resolve();
            }
            this.kickResolve = done;
          });
        }
        /** Diese Schlüssel beobachten (das gekoppelte Handy); der Node meldet sie nur, wenn sie uns auch beobachten. */
        watch(keys) {
          this.watching = [...new Set((keys || []).filter((k) => /^[0-9a-f]{64}$/.test(k)))];
          for (const k of [...this.online]) {
            if (!this.watching.includes(k)) this.setOnline(k, false);
          }
          this.control?.send({ t: "watch", keys: this.watching });
        }
        isOnline(key) {
          return this.online.has(key);
        }
        setOnline(key, online) {
          if (this.online.has(key) === online) return;
          if (online) this.online.add(key);
          else this.online.delete(key);
          this.emit("presence", key, online);
        }
        /** Handy über seine Push-Adresse wecken lassen (Node mit „wake“); {status} wie relay/src/wake.js, sonst 'unavailable'. */
        async wake(push) {
          if (!this.control || !this.features.includes("wake")) return { status: "unavailable" };
          const reply = await this.control.request({ t: "wake", push });
          return reply ? { status: String(reply.status || "failed"), retryAfter: reply.retryAfter } : { status: "failed" };
        }
        async loop() {
          let attempt = 0;
          while (this.running) {
            if (attempt === 0) this.setState("connecting");
            let control;
            try {
              control = await RelayControl.connect(await this.dial(), this.identity);
            } catch (e) {
              attempt += 1;
              this.setState("offline", e);
              if (!this.running) break;
              await this.pause(this.backoff[Math.min(attempt - 1, this.backoff.length - 1)]);
              continue;
            }
            if (!this.running) {
              control.close();
              break;
            }
            attempt = 0;
            await this.serve(control);
            if (this.running) await this.pause(500);
          }
        }
        async serve(control) {
          this.control = control;
          this.info = control.info;
          this.setState("online");
          control.send({ t: "watch", keys: this.watching });
          control.on("message", (m) => this.onMessage(m));
          let lastPing = Date.now();
          const heartbeat = setInterval(() => {
            const now = Date.now();
            if (now - control.lastReceived > this.deadMs) control.close(new Error("Mesh-Node antwortet nicht mehr"));
            else if (now - lastPing >= this.pingMs) {
              lastPing = now;
              control.send({ t: "ping" });
            }
          }, Math.min(5e3, this.pingMs / 2));
          unref(heartbeat);
          const error = await control.closed;
          clearInterval(heartbeat);
          this.control = null;
          for (const k of [...this.online]) this.setOnline(k, false);
          if (this.running) this.setState("connecting", error);
        }
        onMessage(m) {
          switch (m.t) {
            case "online": {
              const keys = new Set(Array.isArray(m.keys) ? m.keys : []);
              for (const k of this.watching) this.setOnline(k, keys.has(k));
              break;
            }
            case "presence":
              if (this.watching.includes(m.key)) this.setOnline(m.key, m.online === true);
              break;
            case "incoming":
              if (typeof m.token === "string" && typeof m.from === "string") this.openTunnel(m.token, m.from);
              break;
            default:
              break;
          }
        }
        /** Datenverbindung zum Token öffnen und an onTunnel geben (das Handy schickt gleich „MSHD“). */
        async openTunnel(token, from) {
          if (!this.accept(from) || this.opening >= MAX_OPENING) return;
          let tokenBytes;
          try {
            tokenBytes = bytes.fromBase64(token);
          } catch {
            return;
          }
          if (tokenBytes.length !== 16) return;
          this.opening += 1;
          let socket;
          try {
            socket = await this.dial();
            socket.write(bytes.concat([MAGIC_DATA, tokenBytes]));
          } catch (e) {
            this.opening -= 1;
            socket?.destroy();
            this.emit("error", e);
            return;
          }
          this.opening -= 1;
          this.emit("tunnel", socket, from);
          this.onTunnel(socket, from);
        }
      };
      module.exports = { RelayControl, RelayLink, MAGIC_CONTROL, MAGIC_DATA, PROLOGUE };
    }
  });

  // src/shared/wssocket.js
  var require_wssocket = __commonJS({
    "src/shared/wssocket.js"(exports, module) {
      "use strict";
      var bytes = require_bytes();
      var { Emitter } = require_emitter();
      var CONNECT_TIMEOUT_MS = 1e4;
      var WebSocketSocket = class _WebSocketSocket extends Emitter {
        /**
         * Verbindet sich mit url (wss://…/ws bzw. ws://127.0.0.1:…/ws). label: Anzeige, woher die Verbindung kommt.
         * @returns {Promise<WebSocketSocket>}
         */
        static connect(url, { WebSocketImpl = globalThis.WebSocket, timeoutMs = CONNECT_TIMEOUT_MS, label = null } = {}) {
          return new Promise((resolve, reject) => {
            let ws;
            try {
              ws = new WebSocketImpl(url);
            } catch (e) {
              reject(e);
              return;
            }
            ws.binaryType = "arraybuffer";
            const timer = setTimeout(() => {
              cleanup();
              try {
                ws.close();
              } catch {
              }
              reject(Object.assign(new Error("Mesh-Node antwortet nicht"), { code: "NODE_TIMEOUT" }));
            }, timeoutMs);
            const cleanup = () => {
              clearTimeout(timer);
              ws.onopen = null;
              ws.onerror = null;
              ws.onclose = null;
            };
            ws.onopen = () => {
              cleanup();
              resolve(new _WebSocketSocket(ws, label || hostOf(url)));
            };
            ws.onerror = () => {
              cleanup();
              reject(Object.assign(new Error("Mesh-Node nicht erreichbar"), { code: "NODE_UNREACHABLE" }));
            };
            ws.onclose = (e) => {
              cleanup();
              reject(Object.assign(new Error(`Mesh-Node hat abgelehnt (${e.code})`), { code: "NODE_UNREACHABLE" }));
            };
          });
        }
        constructor(ws, label) {
          super();
          this.ws = ws;
          this.label = label;
          this.remoteAddress = label;
          this.remotePort = 0;
          this.destroyed = false;
          this.closeEmitted = false;
          ws.onmessage = (e) => {
            if (this.destroyed) return;
            const data = e.data instanceof ArrayBuffer ? new Uint8Array(e.data) : null;
            if (data?.length) this.emit("data", bytes.wrap(data));
          };
          ws.onerror = () => {
            if (!this.destroyed) this.emit("error", Object.assign(new Error("Verbindung zum Mesh-Node unterbrochen"), { code: "NODE_LOST" }));
          };
          ws.onclose = () => this.finish();
        }
        get writable() {
          return !this.destroyed && this.ws.readyState === 1;
        }
        /** Was noch auf dem Weg zum Node wartet (Byte) – Anrufe verwerfen dann Bilder. */
        get writableLength() {
          return this.ws.bufferedAmount || 0;
        }
        write(data) {
          if (!this.writable) return false;
          this.ws.send(data);
          return true;
        }
        /** Letzte Bytes senden und schließen. */
        end(data) {
          if (data) this.write(data);
          if (this.destroyed) return;
          this.destroyed = true;
          try {
            this.ws.close(1e3);
          } catch {
          }
          setTimeout(() => this.finish(), 3e3);
        }
        destroy(error) {
          if (error && !this.closeEmitted) this.emit("error", error);
          if (!this.destroyed) {
            this.destroyed = true;
            try {
              this.ws.close(1e3);
            } catch {
            }
          }
          this.finish();
        }
        setNoDelay() {
          return this;
        }
        finish() {
          this.destroyed = true;
          if (this.closeEmitted) return;
          this.closeEmitted = true;
          this.ws.onmessage = null;
          this.emit("end");
          this.emit("close");
        }
      };
      function hostOf(url) {
        try {
          return new URL(url).host;
        } catch {
          return "Mesh-Node";
        }
      }
      module.exports = { WebSocketSocket, hostOf };
    }
  });

  // src/shared/wake.js
  var require_wake = __commonJS({
    "src/shared/wake.js"(exports, module) {
      "use strict";
      var GAPS_MS = Object.freeze([0, 6e4, 2 * 6e4, 5 * 6e4, 10 * 6e4, 30 * 6e4]);
      var TIMEOUT_MS = 1e4;
      var WAKE_BODY = new TextEncoder().encode("wake");
      function validEndpoint(url) {
        if (typeof url !== "string" || url.length > 512) return null;
        let u;
        try {
          u = new URL(url);
        } catch {
          return null;
        }
        const host = u.hostname.toLowerCase();
        if (u.protocol !== "https:" || u.username || u.password) return null;
        if (!host.includes(".") || host === "localhost" || host.endsWith(".local")) return null;
        if (/^[\d.]+$/.test(host) || host.includes(":") || host.startsWith("[")) return null;
        return url;
      }
      var PhoneWaker = class {
        /**
         * @param {{fetch?: typeof fetch, now?: () => number, timeoutMs?: number, send?: (url: string) => Promise<boolean>}} [options]
         *   send: Weckruf auf anderem Weg (Browser: über den Mesh-Node) statt selbst per fetch; true = gesendet.
         */
        constructor({ fetch = globalThis.fetch, now = Date.now, timeoutMs = TIMEOUT_MS, send = null } = {}) {
          this.fetch = fetch;
          this.now = now;
          this.timeoutMs = timeoutMs;
          this.send = send;
          this.count = 0;
          this.lastAt = 0;
          this.last = null;
        }
        /** Darf jetzt wieder geweckt werden? user = jemand nutzt gerade den Computer. */
        due(user = false) {
          if (this.count === 0) return true;
          if (!user && this.count >= GAPS_MS.length) return false;
          const gap = GAPS_MS[Math.min(this.count, GAPS_MS.length - 1)];
          return this.now() - this.lastAt >= gap;
        }
        /** Das Handy hat sich gemeldet: Abstände von vorn. */
        reset() {
          this.count = 0;
          this.last = null;
        }
        /**
         * Weckt, wenn es fällig ist. Liefert true/false (gesendet/fehlgeschlagen) oder null (nicht fällig,
         * keine Adresse). user: jemand nutzt gerade den Computer.
         */
        async wake(endpoint, { user = false } = {}) {
          const url = validEndpoint(endpoint);
          if (!url || !this.fetch && !this.send || !this.due(user)) return null;
          this.count++;
          this.lastAt = this.now();
          let ok = false;
          try {
            if (this.send) {
              ok = !!await this.send(url);
              this.last = { at: this.lastAt, ok };
              return ok;
            }
            const response = await this.fetch(url, {
              method: "POST",
              headers: { "Content-Type": "application/octet-stream", TTL: "60", Urgency: "high" },
              body: WAKE_BODY,
              redirect: "manual",
              signal: AbortSignal.timeout(this.timeoutMs)
            });
            ok = response.status >= 200 && response.status < 300;
          } catch {
            ok = false;
          }
          this.last = { at: this.lastAt, ok };
          return ok;
        }
      };
      module.exports = { PhoneWaker, validEndpoint, GAPS_MS };
    }
  });

  // src/shared/texts.js
  var require_texts = __commonJS({
    "src/shared/texts.js"(exports, module) {
      "use strict";
      var TEXTS = Object.freeze({
        en: {
          NOT_CONNECTED: "Phone not connected",
          NO_RESPONSE: "Your phone isn’t responding",
          DISCONNECTED: "Connection to your phone was lost",
          TOO_LARGE: "Message too large",
          PHONE_ERROR: "Something went wrong on your phone",
          FILE_INCOMPLETE: "The file is still being downloaded to your phone — try again in a moment",
          FILE_GONE: "File no longer available",
          MEDIA: "Photos and videos",
          TRAY_OPEN: "Open MeshUp",
          TRAY_QUIT: "Quit MeshUp",
          TRAY_UNREAD: { one: "{count} unread message", other: "{count} unread messages" },
          TRAY_HINT_TITLE: "MeshUp keeps running",
          TRAY_HINT_BODY: "You’ll still get new messages. Open MeshUp again from the icon in the notification area.",
          CALL_VOICE: "Incoming voice call",
          CALL_VIDEO: "Incoming video call",
          CALL_GROUP: "Incoming group call",
          CALL_GROUP_FROM: "Group call from {name}",
          CALL_GROUP_VIDEO: "Incoming group video call",
          CALL_GROUP_VIDEO_FROM: "Group video call from {name}",
          SOS_TITLE: "🆘 Emergency alert from {name}",
          SOS_BODY: "Needs help",
          OUTDATED: "MeshUp on your phone is too old for this – please update it",
          SILENT: "Your phone stopped responding"
        },
        de: {
          NOT_CONNECTED: "Handy nicht verbunden",
          NO_RESPONSE: "Das Handy antwortet nicht",
          DISCONNECTED: "Verbindung zum Handy getrennt",
          TOO_LARGE: "Nachricht zu groß",
          PHONE_ERROR: "Fehler auf dem Handy",
          FILE_INCOMPLETE: "Die Datei wird gerade aufs Handy geladen – gleich noch einmal versuchen",
          FILE_GONE: "Datei nicht mehr verfügbar",
          MEDIA: "Fotos und Videos",
          TRAY_OPEN: "MeshUp öffnen",
          TRAY_QUIT: "MeshUp beenden",
          TRAY_UNREAD: { one: "{count} ungelesene Nachricht", other: "{count} ungelesene Nachrichten" },
          TRAY_HINT_TITLE: "MeshUp läuft weiter",
          TRAY_HINT_BODY: "Neue Nachrichten kommen weiter an. Öffnen lässt sich MeshUp wieder über das Symbol im Infobereich.",
          CALL_VOICE: "Eingehender Sprachanruf",
          CALL_VIDEO: "Eingehender Videoanruf",
          CALL_GROUP: "Eingehender Gruppenanruf",
          CALL_GROUP_FROM: "Gruppenanruf von {name}",
          CALL_GROUP_VIDEO: "Eingehender Gruppen-Videoanruf",
          CALL_GROUP_VIDEO_FROM: "Gruppen-Videoanruf von {name}",
          SOS_TITLE: "🆘 Notruf von {name}",
          SOS_BODY: "Braucht Hilfe",
          OUTDATED: "Dafür ist MeshUp auf dem Handy zu alt – bitte aktualisieren",
          SILENT: "Das Handy antwortet nicht mehr"
        }
      });
      module.exports = { TEXTS };
    }
  });

  // src/shared/mime.js
  var require_mime = __commonJS({
    "src/shared/mime.js"(exports, module) {
      "use strict";
      var MIME = {
        jpg: "image/jpeg",
        jpeg: "image/jpeg",
        jfif: "image/jpeg",
        png: "image/png",
        gif: "image/gif",
        webp: "image/webp",
        heic: "image/heic",
        heif: "image/heif",
        avif: "image/avif",
        bmp: "image/bmp",
        tif: "image/tiff",
        tiff: "image/tiff",
        mp4: "video/mp4",
        m4v: "video/mp4",
        mov: "video/quicktime",
        webm: "video/webm",
        mkv: "video/x-matroska",
        "3gp": "video/3gpp",
        avi: "video/x-msvideo",
        mp3: "audio/mpeg",
        m4a: "audio/mp4",
        aac: "audio/aac",
        ogg: "audio/ogg",
        opus: "audio/ogg",
        oga: "audio/ogg",
        wav: "audio/wav",
        flac: "audio/flac",
        pdf: "application/pdf",
        zip: "application/zip",
        txt: "text/plain",
        csv: "text/csv",
        json: "application/json",
        doc: "application/msword",
        docx: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        xls: "application/vnd.ms-excel",
        xlsx: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        ppt: "application/vnd.ms-powerpoint",
        pptx: "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        odt: "application/vnd.oasis.opendocument.text",
        ods: "application/vnd.oasis.opendocument.spreadsheet",
        apk: "application/vnd.android.package-archive",
        epub: "application/epub+zip"
      };
      function mimeOf(name) {
        const m = /\.([^./\\]+)$/.exec(String(name || ""));
        return m && MIME[m[1].toLowerCase()] || "application/octet-stream";
      }
      module.exports = { MIME, mimeOf };
    }
  });

  // src/web/store.js
  var require_store = __commonJS({
    "src/web/store.js"(exports, module) {
      "use strict";
      var { KeyPair } = require_noise();
      var DB_NAME = "meshup-web";
      var STORE = "kv";
      function promisify(request) {
        return new Promise((resolve, reject) => {
          request.onsuccess = () => resolve(request.result);
          request.onerror = () => reject(request.error);
        });
      }
      function openDb(indexedDB2 = globalThis.indexedDB) {
        if (!indexedDB2) return Promise.reject(new Error("IndexedDB nicht verfügbar"));
        const request = indexedDB2.open(DB_NAME, 1);
        request.onupgradeneeded = () => {
          if (!request.result.objectStoreNames.contains(STORE)) request.result.createObjectStore(STORE);
        };
        return promisify(request);
      }
      var WebStore = class _WebStore {
        static async open() {
          const db = await openDb();
          const store = new _WebStore(db);
          store.phone = await store.get("phone") || null;
          return store;
        }
        constructor(db) {
          this.db = db;
          db.onversionchange = () => db.close();
          this.phone = null;
          this.queue = Promise.resolve();
        }
        async get(key) {
          const tx = this.db.transaction(STORE, "readonly");
          return promisify(tx.objectStore(STORE).get(key));
        }
        put(key, value) {
          this.queue = this.queue.then(
            () => new Promise((resolve, reject) => {
              const tx = this.db.transaction(STORE, "readwrite");
              if (value === void 0) tx.objectStore(STORE).delete(key);
              else tx.objectStore(STORE).put(value, key);
              tx.oncomplete = () => resolve();
              tx.onerror = () => reject(tx.error);
              tx.onabort = () => reject(tx.error);
            })
          ).catch((e) => console.warn("Speichern fehlgeschlagen:", e?.message || e));
          return this.queue;
        }
        /** Eigener Schlüssel; beim ersten Start erzeugt – möglichst nicht exportierbar. */
        async identity() {
          const saved = await this.get("identity");
          if (saved?.cryptoKey && saved.publicKey) return KeyPair.fromCryptoKey(saved.cryptoKey, new Uint8Array(saved.publicKey));
          if (saved?.privateKey) return KeyPair.fromPrivate(new Uint8Array(saved.privateKey));
          const keys = await KeyPair.generateNonExtractable() || KeyPair.generate();
          const record = keys.cryptoKey ? { cryptoKey: keys.cryptoKey, publicKey: new Uint8Array(keys.publicKey), extractable: false, createdAt: Date.now() } : { privateKey: new Uint8Array(keys.privateKey), publicKey: new Uint8Array(keys.publicKey), extractable: true, createdAt: Date.now() };
          await this.put("identity", record);
          return keys;
        }
        setPhone(phone) {
          this.phone = phone;
          this.put("phone", phone);
        }
        /** Handy hat sich verbunden: Name, „zuletzt gesehen“ und was es im Hello meldet (push, appVersion). */
        touchPhone(name, details = {}) {
          if (!this.phone) return;
          this.setPhone({ ...this.phone, ...details, name: name || this.phone.name, lastSeen: Date.now() });
        }
        clearPhone() {
          this.phone = null;
          this.put("phone", void 0);
        }
        close() {
          this.db.close();
        }
        /** Alles löschen, was MeshUp in diesem Browser gespeichert hat. */
        static async wipe() {
          const tasks = [];
          if (globalThis.indexedDB) {
            tasks.push(
              new Promise((resolve) => {
                const r = indexedDB.deleteDatabase(DB_NAME);
                r.onsuccess = r.onerror = r.onblocked = () => resolve();
              })
            );
          }
          if (globalThis.caches) {
            tasks.push(
              caches.keys().then((keys) => Promise.all(keys.filter((k) => k.startsWith("meshup-web")).map((k) => caches.delete(k)))).catch(() => {
              })
            );
          }
          try {
            localStorage.clear();
            sessionStorage.clear();
          } catch {
          }
          await Promise.all(tasks);
        }
      };
      module.exports = { WebStore, DB_NAME };
    }
  });

  // src/web/files.js
  var require_files = __commonJS({
    "src/web/files.js"(exports, module) {
      "use strict";
      var bytes = require_bytes();
      var { mimeOf } = require_mime();
      var UPLOAD_CHUNK = 1024 * 1024;
      var TRANSFER_TIMEOUT_MS = 9e4;
      var PARALLEL_CHUNKS = 3;
      var PHONE_PARALLEL = 2;
      var PHONE_RETRY_MS = 1e3;
      var PHONE_IDLE_MS = 10 * 60 * 1e3;
      var CHUNK_TRIES = 3;
      var CACHE_LIMIT = 512 * 1024 * 1024;
      var sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
      var cancelled = () => Object.assign(new Error("cancelled"), { code: "CANCELLED" });
      var LocalFiles = class {
        constructor() {
          this.files = /* @__PURE__ */ new Map();
        }
        add(file) {
          for (const [token2, entry] of this.files) if (entry.file === file) return token2;
          const token = bytes.hex(bytes.random(12));
          this.files.set(token, { file, url: URL.createObjectURL(file) });
          return token;
        }
        file(token) {
          return this.files.get(String(token))?.file || null;
        }
        describe(file) {
          const token = this.add(file);
          const name = file.name || "file";
          return { token, name, size: file.size, mime: file.type || mimeOf(name), url: this.files.get(token).url };
        }
        clear() {
          for (const { url } of this.files.values()) URL.revokeObjectURL(url);
          this.files.clear();
        }
      };
      function pickFiles({ media = false } = {}) {
        return new Promise((resolve) => {
          const input = document.createElement("input");
          input.type = "file";
          input.multiple = true;
          if (media) input.accept = "image/*,video/*";
          input.style.display = "none";
          let done = false;
          const finish = (files) => {
            if (done) return;
            done = true;
            input.remove();
            resolve(files);
          };
          input.addEventListener("change", () => finish(Array.from(input.files || [])));
          input.addEventListener("cancel", () => finish([]));
          document.body.append(input);
          input.click();
        });
      }
      async function upload(session, source, onProgress) {
        const id = globalThis.crypto.randomUUID();
        const name = String(source.name || "file").slice(0, 200);
        const blob = source.file || new Blob([source.bytes || new Uint8Array(0)]);
        const size = blob.size;
        let offset = 0;
        do {
          const part = new Uint8Array(await blob.slice(offset, offset + UPLOAD_CHUNK).arrayBuffer());
          await session.request("upload", { upload: id, name, offset, data: bytes.base64(part) }, TRANSFER_TIMEOUT_MS);
          offset += part.length;
          onProgress?.(offset);
          if (part.length === 0) break;
        } while (offset < size);
        return { upload: id, size };
      }
      var Download = class {
        constructor(session, ref, name, { wait = false, onProgress = () => {
        }, retryMs = PHONE_RETRY_MS, idleMs = PHONE_IDLE_MS } = {}) {
          this.session = session;
          this.ref = ref;
          this.name = name;
          this.wait = wait;
          this.onProgress = onProgress;
          this.retryMs = retryMs;
          this.idleMs = idleMs;
          this.state = "loading";
          this.received = 0;
          this.size = 0;
          this.done = this.run();
          this.done.catch(() => {
          });
        }
        cancel() {
          if (this.state === "loading") this.state = "cancelled";
        }
        async run() {
          let info = await this.session.request("fileInfo", this.ref);
          if (!info.complete) {
            await this.session.request("download", this.ref).catch(() => {
            });
            if (!this.wait) throw Object.assign(new Error("incomplete"), { code: "FILE_INCOMPLETE", info });
          }
          this.size = Number(info.size) || 0;
          const chunkSize = Math.max(1, Number(info.chunkSize) || 1);
          const count = Math.ceil(this.size / chunkSize);
          const parts = new Array(count);
          let waiting = !info.complete;
          let next = 0;
          let lastChunkAt = Date.now();
          let misses = 0;
          const lengthOf = (i) => Math.min(chunkSize, this.size - i * chunkSize);
          const fetchChunk = async (i) => {
            for (let attempt = 1; ; attempt++) {
              if (this.state !== "loading") throw cancelled();
              try {
                const r = await this.session.request("fileChunk", { ...this.ref, index: i, ...waiting ? { wait: true } : {} }, TRANSFER_TIMEOUT_MS);
                const data = bytes.fromBase64(r.data || "");
                if (data.length !== lengthOf(i)) throw new Error("Datei unvollständig");
                return data;
              } catch (e) {
                if (this.state !== "loading") throw cancelled();
                if (e?.code === "NOT_CONNECTED" || e?.code === "DISCONNECTED") throw e;
                if (waiting) {
                  if (Date.now() - lastChunkAt > this.idleMs) throw e;
                  if (++misses % 5 === 0) {
                    info = await this.session.request("fileInfo", this.ref).catch(() => info);
                    if (info.complete) waiting = false;
                  }
                  await sleep(this.retryMs);
                  continue;
                }
                if (attempt >= CHUNK_TRIES) throw e;
                await sleep(250 * attempt);
              }
            }
          };
          const worker = async () => {
            while (next < count) {
              const i = next++;
              const data = await fetchChunk(i);
              parts[i] = data;
              lastChunkAt = Date.now();
              this.received += data.length;
              this.onProgress(this.received, this.size);
            }
          };
          try {
            await Promise.all(Array.from({ length: Math.min(waiting ? PHONE_PARALLEL : PARALLEL_CHUNKS, Math.max(1, count)) }, worker));
          } catch (e) {
            if (this.state === "loading") this.state = e?.code === "CANCELLED" ? "cancelled" : "failed";
            throw e;
          }
          if (this.state !== "loading") throw cancelled();
          this.state = "complete";
          return new Blob(parts, { type: mimeOf(this.name) });
        }
      };
      var MediaCache = class {
        constructor(limit = CACHE_LIMIT) {
          this.limit = limit;
          this.entries = /* @__PURE__ */ new Map();
          this.total = 0;
        }
        key(ref, name) {
          return JSON.stringify([ref, String(name || "")]);
        }
        get(ref, name) {
          const k = this.key(ref, name);
          const e = this.entries.get(k);
          if (!e) return null;
          this.entries.delete(k);
          this.entries.set(k, e);
          return e;
        }
        put(ref, name, blob) {
          const k = this.key(ref, name);
          const old = this.entries.get(k);
          if (old) return old;
          const e = { blob, url: URL.createObjectURL(blob), size: blob.size };
          this.entries.set(k, e);
          this.total += e.size;
          for (const [key, entry] of this.entries) {
            if (this.total <= this.limit || entry === e) break;
            this.entries.delete(key);
            this.total -= entry.size;
            URL.revokeObjectURL(entry.url);
          }
          return e;
        }
        clear() {
          for (const e of this.entries.values()) URL.revokeObjectURL(e.url);
          this.entries.clear();
          this.total = 0;
        }
      };
      var Downloads = class {
        constructor(cache, onTransfer = () => {
        }) {
          this.cache = cache;
          this.onTransfer = onTransfer;
          this.running = /* @__PURE__ */ new Map();
        }
        /** Datei als Cache-Eintrag {blob, url} – aus dem Speicher oder vom Handy. */
        async get(session, ref, name, { wait = false } = {}) {
          const cached = this.cache.get(ref, name);
          if (cached) return cached;
          const k = this.cache.key(ref, name);
          let dl = this.running.get(k);
          if (!dl) {
            dl = new Download(session, ref, name, { wait, onProgress: (received, total) => this.onTransfer({ ref, kind: "download", received, total }) });
            this.running.set(k, dl);
            dl.done.then(
              () => this.onTransfer({ ref, kind: "download", done: true }),
              (e) => this.onTransfer({ ref, kind: "download", done: true, failed: true, cancelled: e?.code === "CANCELLED" })
            );
            dl.done.finally(() => {
              if (this.running.get(k) === dl) this.running.delete(k);
            }).catch(() => {
            });
          }
          const blob = await dl.done;
          return this.cache.put(ref, name, blob);
        }
        cancel(ref, name) {
          const dl = this.running.get(this.cache.key(ref, name));
          if (!dl || dl.state !== "loading") return false;
          dl.cancel();
          return true;
        }
      };
      function saveBlob(blob, name) {
        const url = URL.createObjectURL(blob);
        const a = document.createElement("a");
        a.href = url;
        a.download = String(name || "file").replace(/[\\/:*?"<>|\u0000-\u001f]/g, "_").slice(0, 120) || "file";
        a.rel = "noopener";
        a.style.display = "none";
        document.body.append(a);
        a.click();
        a.remove();
        setTimeout(() => URL.revokeObjectURL(url), 6e4);
        return a.download;
      }
      module.exports = { LocalFiles, pickFiles, upload, Download, Downloads, MediaCache, saveBlob, UPLOAD_CHUNK };
    }
  });

  // src/web/api.js
  var require_api = __commonJS({
    "src/web/api.js"(exports, module) {
      "use strict";
      var QRCode = require_browser();
      var bytes = require_bytes();
      var { LinkEndpoint } = require_link();
      var { RelayLink } = require_relay();
      var { WebSocketSocket, hostOf } = require_wssocket();
      var { PhoneWaker, validEndpoint } = require_wake();
      var { TEXTS } = require_texts();
      var { mimeOf } = require_mime();
      var { isOutdated, UPDATE_URL } = require_phonecompat();
      var { WebStore } = require_store();
      var files = require_files();
      var RECONNECT_SHOWN_MS = 2 * 60 * 1e3;
      var OTHER_PHONE_MS = 10 * 60 * 1e3;
      var PROBE_AFTER_SILENCE_MS = 5e3;
      var VIDEO_BACKLOG = 512 * 1024;
      var MAX_FRAGMENTS = 64;
      var DRAFTS_KEY = "meshup.drafts";
      var VIEWABLE = /^(image\/|video\/|audio\/|text\/plain|application\/pdf)/;
      var sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
      function browserName(nav = globalThis.navigator) {
        const ua = String(nav?.userAgent || "");
        const brands = (nav?.userAgentData?.brands || []).map((b) => b.brand);
        let browser = "Browser";
        if (/Edg\//.test(ua) || brands.includes("Microsoft Edge")) browser = "Edge";
        else if (/OPR\//.test(ua) || brands.includes("Opera")) browser = "Opera";
        else if (brands.includes("Brave")) browser = "Brave";
        else if (/Firefox\//.test(ua)) browser = "Firefox";
        else if (/Electron\//.test(ua)) browser = "Electron";
        else if (/Chrome\//.test(ua) || brands.includes("Google Chrome") || brands.includes("Chromium")) browser = "Chrome";
        else if (/Safari\//.test(ua)) browser = "Safari";
        const platform = String(nav?.userAgentData?.platform || ua);
        let os = "";
        if (/Android/i.test(platform)) os = "Android";
        else if (/iPhone|iPad|iOS/i.test(platform)) os = "iOS";
        else if (/CrOS|Chrome OS/i.test(platform)) os = "ChromeOS";
        else if (/Win/i.test(platform)) os = "Windows";
        else if (/Mac/i.test(platform)) os = "macOS";
        else if (/Linux|X11/i.test(platform)) os = "Linux";
        return `Browser (${[browser === "Browser" ? null : browser, os || null].filter(Boolean).join(", ") || "?"})`.slice(0, 64);
      }
      function callsSupported(g = globalThis) {
        return typeof g.AudioWorkletNode === "function" && typeof g.VideoEncoder === "function" && typeof g.VideoDecoder === "function" && typeof g.MediaStreamTrackProcessor === "function" && !!g.navigator?.mediaDevices?.getUserMedia;
      }
      var DraftMap = class extends Map {
        constructor() {
          super();
          try {
            for (const [k, v] of JSON.parse(localStorage.getItem(DRAFTS_KEY) || "[]")) if (typeof v === "string" && v) super.set(k, v);
          } catch {
          }
          this.timer = null;
        }
        set(k, v) {
          if (v) super.set(k, v);
          else super.delete(k);
          this.save();
          return this;
        }
        delete(k) {
          const had = super.delete(k);
          this.save();
          return had;
        }
        save() {
          clearTimeout(this.timer);
          this.timer = setTimeout(() => {
            try {
              localStorage.setItem(DRAFTS_KEY, JSON.stringify([...this.entries()].slice(-200)));
            } catch {
            }
          }, 300);
        }
      };
      var WebCalls = class {
        constructor(client) {
          this.client = client;
          this.current = null;
          this.ringing = null;
          this.note = null;
          this.wakeLock = null;
        }
        onEvent(m) {
          if (m.e === "ca" || m.e === "cv") {
            if (typeof m.d === "string") this.client.emit("callMedia", m.e === "ca" ? "a" : "v", String(m.k || ""), new Uint8Array(bytes.fromBase64(m.d)));
            return true;
          }
          if (m.e === "call") this.onCall(m.call || null);
          return false;
        }
        sendAudio(data) {
          const session = this.client.endpoint?.session;
          if (!session || !(data instanceof Uint8Array) || data.length < 5 || data.length > 1024) return;
          session.trySend({ t: "ca", d: bytes.base64(data) });
        }
        sendVideo(fragments) {
          const session = this.client.endpoint?.session;
          if (!session || !Array.isArray(fragments) || !fragments.length || fragments.length > MAX_FRAGMENTS) return;
          if (!fragments.every((f) => f instanceof Uint8Array)) return;
          if (session.backlog > VIDEO_BACKLOG) {
            this.client.emit("event", { t: "event", e: "callVideoDrop" });
            return;
          }
          session.trySend({ t: "cv", f: fragments.map((f) => bytes.base64(f)) });
        }
        reset() {
          this.onCall(null);
        }
        snapshot() {
          if (!this.current) return null;
          const { call, at } = this.current;
          return call.elapsed == null ? call : { ...call, elapsed: call.elapsed + (Date.now() - at) };
        }
        onCall(call) {
          const active = !!call && call.phase !== "ended";
          this.current = active ? { call, at: Date.now() } : null;
          this.client.updateActivity();
          this.keepAwake(active && call.here && call.video);
          const ringing = active && call.phase === "incoming" ? call.id : null;
          if (ringing && ringing !== this.ringing) {
            this.ringing = ringing;
            this.attention(call);
          } else if (!ringing && this.ringing) {
            this.ringing = null;
            this.note?.close();
            this.note = null;
          }
        }
        /** Videoanruf hier: Bildschirm nicht abdunkeln (Screen Wake Lock, wo vorhanden). */
        keepAwake(on) {
          if (!on) {
            this.wakeLock?.release().catch(() => {
            });
            this.wakeLock = null;
            return;
          }
          if (this.wakeLock || !navigator.wakeLock || document.visibilityState !== "visible") return;
          navigator.wakeLock.request("screen").then((lock) => {
            this.wakeLock = lock;
          }).catch(() => {
          });
        }
        /** Es klingelt, die Seite ist nicht vorn: Benachrichtigung (geklingelt wird in der Oberfläche). */
        attention(call) {
          if (this.client.visible()) return;
          const texts = this.client.texts;
          let body = call.video ? texts.CALL_VIDEO : texts.CALL_VOICE;
          if (call.group && call.caller) body = (call.video ? texts.CALL_GROUP_VIDEO_FROM : texts.CALL_GROUP_FROM).replace("{name}", call.caller);
          else if (call.group) body = call.video ? texts.CALL_GROUP_VIDEO : texts.CALL_GROUP;
          this.client.showNotification({ title: String(call.name || "MeshUp"), body, avatarId: call.avatar || null, tag: `call-${call.id}`, urgent: true }).then((note) => {
            if (this.ringing === call.id) this.note = note;
            else note?.close();
          });
        }
      };
      var WebClient2 = class {
        /**
         * @param {{relayUrl: string, version?: string}} config relayUrl: WebSocket des Mesh-Nodes (Standard
         *   wss://mesh-node1.3xd.eu/ws); version: Stand dieses Builds.
         */
        constructor({ relayUrl: relayUrl2, version = "dev" }) {
          this.relayUrl = relayUrl2;
          this.relayLabel = hostOf(relayUrl2);
          this.version = version;
          this.listeners = /* @__PURE__ */ new Map();
          this.texts = /^de(-|$)/i.test(String(navigator.language || "")) ? TEXTS.de : TEXTS.en;
          this.store = null;
          this.endpoint = null;
          this.link = null;
          this.linkState = { state: "waiting", since: Date.now() };
          this.otherPhone = null;
          this.waker = new PhoneWaker({ send: (url) => this.wakeViaNode(url) });
          this.wakeTimer = null;
          this.local = new files.LocalFiles();
          this.cache = new files.MediaCache();
          this.downloads = new files.Downloads(this.cache, (data) => this.emit("transfer", data));
          this.calls = new WebCalls(this);
          this.callsSupported = callsSupported();
          this.icons = /* @__PURE__ */ new Map();
          this.sosKnown = /* @__PURE__ */ new Set();
          this.qrCache = { uri: null, svg: null };
          this.drafts = new DraftMap();
          this.stopped = false;
          this.ready = new Promise((resolve, reject) => {
            this.resolveReady = resolve;
            this.rejectReady = reject;
          });
          this.ready.catch(() => {
          });
          this.api = this.createApi();
        }
        on(name, fn) {
          if (!this.listeners.has(name)) this.listeners.set(name, /* @__PURE__ */ new Set());
          this.listeners.get(name).add(fn);
          return () => this.listeners.get(name)?.delete(fn);
        }
        emit(name, ...args) {
          for (const fn of this.listeners.get(name) || []) {
            try {
              fn(...args);
            } catch (e) {
              console.error(e);
            }
          }
        }
        errorMessage(e) {
          return e?.code && Object.hasOwn(this.texts, e.code) && this.texts[e.code] || e?.message || String(e);
        }
        visible() {
          return document.visibilityState === "visible" && document.hasFocus();
        }
        // ---------------------------------------------------------------- Start
        /** Nach dem Erhalt der Tab-Sperre: Speicher, Schlüssel, Node. */
        async start() {
          try {
            this.store = await WebStore.open();
            const identity = await this.store.identity();
            this.endpoint = new LinkEndpoint({
              identity,
              store: this.store,
              name: browserName(),
              appVersion: this.version,
              kind: "browser",
              relay: this.relayLabel,
              canWake: (push) => this.hostAllowed(push)
            });
            this.link = new RelayLink({
              dial: () => WebSocketSocket.connect(this.relayUrl),
              identity,
              onTunnel: (socket) => this.endpoint.accept(socket).catch((e) => {
                socket.destroy();
                this.onRejected(e);
              })
            });
            this.wire();
            this.endpoint.rotateSecret();
            if (this.store.phone) this.link.watch([this.store.phone.key]);
            this.link.start();
            this.resolveReady();
          } catch (e) {
            this.rejectReady(e);
            throw e;
          }
        }
        wire() {
          const { endpoint, link } = this;
          endpoint.on("pairing", () => this.pushState());
          endpoint.on("paired", (session) => {
            link.watch([session.phoneKey]);
          });
          endpoint.on("session", (session) => {
            this.linkState = { state: "connected", since: Date.now() };
            this.icons.clear();
            if (this.otherPhone?.key === session.phoneKey) this.otherPhone = null;
            console.log(`Verbunden mit ${session.phoneName || "Handy"} über ${this.relayLabel} (Stufe ${session.api ?? "unbekannt"}${session.appVersion ? `, ${session.appVersion}` : ""})`);
            this.waker.reset();
            clearTimeout(this.wakeTimer);
            session.on("event", (m) => {
              if (this.calls.onEvent(m)) return;
              this.onSos(m);
              this.emit("event", m);
            });
            session.on("api", () => this.pushState());
            this.updateActivity();
            if (session.api == null) session.detectApi();
            this.pushState();
          });
          endpoint.on("closed", (session, error) => {
            if (!endpoint.session) {
              this.calls.reset();
              this.linkState = { state: error?.code === "SILENT" ? "sleeping" : "lost", since: Date.now() };
              console.log(`Verbindung zu ${session.phoneName || "Handy"} getrennt: ${error?.message || "vom Handy beendet"}`);
              this.wakeSoon(1e4);
              setTimeout(() => this.pushState(), RECONNECT_SHOWN_MS + 1e3);
            }
            this.pushState();
          });
          endpoint.on("push", () => this.pushState());
          endpoint.on("unlinked", (session) => {
            console.log(`${session.phoneName || "Das Handy"} hat diesen Browser abgemeldet`);
            link.watch([]);
            this.pushState();
          });
          link.on("state", () => {
            this.pushState();
            if (link.state === "online" && this.store.phone && !endpoint.session) this.wakeSoon(4e3);
          });
          link.on("presence", (key, online) => {
            if (key !== this.store.phone?.key) return;
            if (!online && !endpoint.session) this.wakeSoon(8e3);
            this.pushState();
          });
          window.addEventListener("focus", () => {
            this.emit("focus", true);
            this.onUserActive();
          });
          window.addEventListener("blur", () => {
            this.emit("focus", false);
            this.updateActivity();
          });
          document.addEventListener("visibilitychange", () => {
            this.updateActivity();
            if (document.visibilityState === "visible") {
              link.kick();
              this.onUserActive();
            }
          });
          window.addEventListener("online", () => link.kick());
          setInterval(() => {
            if (!endpoint.session && document.visibilityState === "visible") this.wakePhone();
          }, 6e4);
          if (this.store.phone) this.wakeSoon(8e3);
        }
        /** Ein anderer Tab übernimmt bzw. Abmelden: Verbindungen zu, nichts mehr anzeigen. */
        shutdown() {
          this.stopped = true;
          clearTimeout(this.wakeTimer);
          this.link?.stop();
          this.endpoint?.stop();
          this.calls.reset();
          this.store?.close();
        }
        // ---------------------------------------------------------------- Zustand
        linkInfo() {
          const session = this.endpoint.session;
          if (!session && this.link.state !== "online") return { state: "node", since: this.link.since, wake: this.waker.last };
          const st = this.linkState;
          const shown = st.state !== "connected" && st.state !== "waiting" && Date.now() - st.since > RECONNECT_SHOWN_MS ? "waiting" : st.state;
          return { state: shown, since: st.since, wake: this.waker.last };
        }
        recentOtherPhone() {
          const o = this.otherPhone;
          if (!o || Date.now() - o.at > OTHER_PHONE_MS || o.key === this.store.phone?.key) return null;
          return { name: o.name, at: o.at };
        }
        async qrSvg(uri) {
          if (this.qrCache.uri !== uri) {
            const svg = await QRCode.toString(uri, { type: "svg", margin: 1, errorCorrectionLevel: "Q", color: { dark: "#111b21", light: "#ffffff" } });
            this.qrCache = { uri, svg: `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}` };
          }
          return this.qrCache.svg;
        }
        /** Darf der Mesh-Node an diese Push-Adresse wecken (relay/src/wake.js: --wake-hosts, --fcm-hosts)? */
        hostAllowed(push) {
          try {
            const u = new URL(push);
            const host = u.port ? `${u.hostname}:${u.port}` : u.hostname;
            return this.link.wakeHosts.includes(host.toLowerCase());
          } catch {
            return false;
          }
        }
        canWakePhone() {
          const push = this.store.phone?.push;
          return !!validEndpoint(push) && this.hostAllowed(push);
        }
        async state() {
          const { endpoint, store, link } = this;
          const session = endpoint.session;
          const pairing = endpoint.pairing();
          return {
            web: true,
            name: endpoint.name,
            paired: !!store.phone,
            phone: store.phone,
            connected: !!session,
            link: this.linkInfo(),
            calls: session && this.callsSupported ? session.calls : 0,
            call: session ? this.calls.snapshot() : null,
            phoneApi: session ? session.api : null,
            phoneVersion: session?.appVersion || store.phone?.appVersion || null,
            outdated: !!session && isOutdated(session.api),
            updateUrl: UPDATE_URL,
            otherPhone: this.recentOtherPhone(),
            canWake: this.canWakePhone(),
            pairing: { ...pairing, qr: await this.qrSvg(pairing.uri) },
            relay: { url: this.relayUrl, label: this.relayLabel, state: link.state, since: link.since, phoneOnline: !!store.phone && link.isOnline(store.phone.key) },
            origin: location.origin,
            unsupported: this.callsSupported ? [] : ["calls"],
            version: this.version
          };
        }
        pushState() {
          if (this.stopped || this.statePending) return;
          this.statePending = true;
          queueMicrotask(async () => {
            this.statePending = false;
            if (this.stopped) return;
            try {
              this.emit("state", await this.state());
            } catch (e) {
              console.error(e);
            }
          });
        }
        // ---------------------------------------------------------------- Handy
        phone() {
          const session = this.endpoint?.session;
          if (!session) throw Object.assign(new Error(this.texts.NOT_CONNECTED), { code: "NOT_CONNECTED" });
          return session;
        }
        updateActivity() {
          const focused = document.visibilityState === "visible" && document.hasFocus();
          this.endpoint?.session?.setActive(focused || !!this.calls.current);
        }
        onUserActive() {
          this.updateActivity();
          const session = this.endpoint?.session;
          if (session) {
            if (session.silentFor() > PROBE_AFTER_SILENCE_MS) session.probe();
          } else {
            this.wakePhone({ user: true });
          }
        }
        wakeSoon(delay, user = false) {
          clearTimeout(this.wakeTimer);
          this.wakeTimer = setTimeout(() => this.wakePhone({ user }), delay);
        }
        /** Weckt das Handy, wenn es weder verbunden noch am Node ist (es meldet sich dann von selbst). */
        async wakePhone({ user = false } = {}) {
          const push = this.store?.phone?.push;
          if (this.stopped || !push || this.endpoint.session || this.link.state !== "online" || this.link.isOnline(this.store.phone.key)) return;
          if (!this.canWakePhone()) return;
          const sent = await this.waker.wake(push, { user });
          if (sent === null) return;
          console.log(sent ? "Weckruf ans Handy gesendet (über den Mesh-Node)" : "Weckruf ans Handy fehlgeschlagen");
          this.pushState();
        }
        async wakeViaNode(url) {
          const r = await this.link.wake(url);
          if (r.status === "gone" && this.store.phone?.push === url) this.store.setPhone({ ...this.store.phone, push: null });
          return r.status === "sent" || r.status === "pending";
        }
        onRejected(e) {
          console.warn("Verbindung abgelehnt:", e.message, e.phone?.name ? `(${e.phone.name})` : "");
          if (e.code !== "REJECTED" || !e.phone || e.reason !== "unknown-phone" && e.reason !== "not-paired") return;
          const fresh = !this.recentOtherPhone() || this.otherPhone?.key !== e.phone.key;
          this.otherPhone = { key: e.phone.key, name: e.phone.name, at: Date.now() };
          if (fresh) this.pushState();
        }
        // ---------------------------------------------------------------- Benachrichtigungen
        /** Profilbild für Benachrichtigungen (data:-Adresse) – höchstens 1,5 s warten, sonst das Symbol von MeshUp. */
        async iconFor(avatarId) {
          if (typeof avatarId !== "string" || !avatarId) return "icon-192.png";
          let pending = this.icons.get(avatarId);
          if (!pending) {
            pending = (async () => {
              try {
                const r = await this.endpoint.session?.request("avatar", { avatarId });
                return r?.data ? `data:${r.mime || "image/jpeg"};base64,${r.data}` : null;
              } catch {
                return null;
              }
            })();
            this.icons.set(avatarId, pending);
            if (this.icons.size > 64) this.icons.delete(this.icons.keys().next().value);
            pending.then((icon2) => {
              if (!icon2 && this.icons.get(avatarId) === pending) this.icons.delete(avatarId);
            });
          }
          const icon = await Promise.race([pending, sleep(1500).then(() => null)]);
          return icon || "icon-192.png";
        }
        /** Systembenachrichtigung (Notification API), wenn erlaubt; Klick holt die Seite nach vorn und öffnet den Chat. */
        async showNotification({ title, body, avatarId = null, chat = null, silent = false, tag = null, urgent = false }) {
          if (typeof Notification !== "function" || Notification.permission !== "granted") return null;
          const icon = await this.iconFor(avatarId);
          try {
            const note = new Notification(String(title || "MeshUp"), { body: String(body || ""), icon, silent, tag: tag || (chat ? `chat-${chat}` : void 0), requireInteraction: urgent });
            note.onclick = () => {
              window.focus();
              note.close();
              if (chat) this.emit("openChat", chat);
            };
            return note;
          } catch {
            return null;
          }
        }
        /** Neuer Notruf: dringende Benachrichtigung (angezeigt wird er in der Oberfläche, renderer/sos.js). */
        onSos(m) {
          if (!m || m.e !== "sos" || !Array.isArray(m.alerts)) return;
          for (const a of m.alerts) {
            if (!a || typeof a.id !== "string" || this.sosKnown.has(a.id)) continue;
            this.sosKnown.add(a.id);
            if (a.endedAt > 0) continue;
            this.showNotification({ title: String(this.texts.SOS_TITLE).replace("{name}", a.name || "?"), body: a.text || this.texts.SOS_BODY, avatarId: a.avatarId || null, tag: `sos-${a.id}`, urgent: true });
          }
        }
        // ---------------------------------------------------------------- Abmelden
        /** „Abmelden“: dem Handy Bescheid geben, dann alles löschen, was dieser Browser gespeichert hat. */
        async logout() {
          const session = this.endpoint?.session;
          this.endpoint?.unlink({ notify: true });
          if (session) await Promise.race([new Promise((resolve) => session.once("close", resolve)), sleep(2500)]);
          this.shutdown();
          this.local.clear();
          this.cache.clear();
          await WebStore.wipe();
          this.emit("logout");
        }
        // ---------------------------------------------------------------- window.meshup
        createApi() {
          const c = this;
          const call = (fn) => async (...args) => {
            await c.ready;
            try {
              return await fn(...args);
            } catch (e) {
              throw new Error(c.errorMessage(e));
            }
          };
          const on = (name) => (cb) => c.on(name, cb);
          const describeAll = (list) => Array.from(list || []).slice(0, 30).map((f) => c.local.describe(f));
          const source = (it) => {
            const file = it.token ? c.local.file(it.token) : null;
            if (it.token && !file) throw Object.assign(new Error(c.texts.FILE_GONE), { code: "FILE_GONE" });
            return file ? { file, name: it.name } : { bytes: it.bytes, name: it.name };
          };
          const media = async (ref, name, wait) => c.downloads.get(c.phone(), ref, name, { wait });
          return Object.freeze({
            state: call(() => c.state()),
            rpc: call(async (t2, params) => {
              const session = c.phone();
              if (session.silentFor() > PROBE_AFTER_SILENCE_MS) session.probe();
              return session.request(String(t2), params || {});
            }),
            unlink: call(() => c.logout()),
            refreshPairing: call(() => {
              c.endpoint.rotateSecret();
              return c.state();
            }),
            wakePhone: call(async () => {
              c.waker.reset();
              await c.wakePhone({ user: true });
              return c.state();
            }),
            notify: (n) => {
              if (!n) return;
              c.showNotification({ title: n.title, body: n.body, avatarId: n.avatarId, chat: n.chat ? String(n.chat) : null, silent: !!n.silent });
            },
            badge: (count) => {
              const n = Math.max(0, Number(count) || 0);
              document.title = n ? `(${n}) MeshUp` : "MeshUp";
              if (n) navigator.setAppBadge?.(n).catch(() => {
              });
              else navigator.clearAppBadge?.().catch(() => {
              });
            },
            openExternal: (url) => {
              try {
                const u = new URL(String(url));
                if (u.protocol === "https:" || u.protocol === "http:") window.open(u.toString(), "_blank", "noopener,noreferrer");
              } catch {
              }
            },
            onState: on("state"),
            onEvent: on("event"),
            onOpenChat: on("openChat"),
            onFocus: on("focus"),
            // Dateien: Im Browser gibt es keine Pfade. Abgelegte Dateien bekommen eine Kennung statt eines Pfads – so
            // werden auch große Videos beim Senden stückweise gelesen statt ganz in den Speicher.
            pathOf: (file) => file instanceof Blob ? `web-file:${c.local.add(file)}` : "",
            registerPaths: async (paths) => (Array.isArray(paths) ? paths : []).map((p) => /^web-file:([0-9a-f]+)$/.exec(String(p))?.[1]).map((token) => token && c.local.file(token)).filter(Boolean).slice(0, 30).map((f) => c.local.describe(f)),
            pickFiles: async (opts = {}) => describeAll(await files.pickFiles(opts)),
            clipboardFiles: async () => {
              try {
                for (const item of await navigator.clipboard?.read?.() || []) {
                  const type = item.types.find((x) => x === "image/png") || item.types.find((x) => /^image\//.test(x));
                  if (type) return { files: [], image: new Uint8Array(await (await item.getType(type)).arrayBuffer()) };
                }
              } catch {
              }
              return { files: [], image: null };
            },
            copyImage: call(async (data) => {
              const bitmap = await createImageBitmap(new Blob([data]));
              const canvas = document.createElement("canvas");
              canvas.width = bitmap.width;
              canvas.height = bitmap.height;
              canvas.getContext("2d").drawImage(bitmap, 0, 0);
              const png = await new Promise((resolve) => canvas.toBlob(resolve, "image/png"));
              await navigator.clipboard.write([new ClipboardItem({ "image/png": png })]);
            }),
            copyText: call((text) => navigator.clipboard.writeText(String(text ?? ""))),
            sendMedia: call(async ({ chat, items, quality, replyTo }) => {
              const session = c.phone();
              const list = (Array.isArray(items) ? items : []).slice(0, 30);
              const total = list.reduce((n, it) => n + (Number(it.size) || 0), 0);
              const uploaded = [];
              let done = 0;
              for (const it of list) {
                const base = done;
                const r = await files.upload(session, source(it), (sent) => c.emit("transfer", { chat, kind: "upload", sent: base + sent, total }));
                done += r.size;
                uploaded.push({ upload: r.upload, size: r.size, name: it.name, mime: it.mime, as: it.as, caption: it.caption || null });
              }
              c.emit("transfer", { chat, kind: "upload", done: true });
              return session.request("sendMedia", { chat, quality, replyTo: replyTo || null, items: uploaded });
            }),
            sendVoice: call(async ({ chat, bytes: data, durationMs, waveform, replyTo }) => {
              const session = c.phone();
              const r = await files.upload(session, { bytes: data, name: "voice.webm" });
              return session.request("sendVoice", { chat, upload: r.upload, size: r.size, durationMs, waveform, replyTo: replyTo || null }, 6e4);
            }),
            postStoryImage: call(async ({ token, bytes: data, name, caption }) => {
              const session = c.phone();
              const r = await files.upload(session, source({ token, bytes: data, name: name || "status.png" }));
              return session.request("storyPost", { upload: r.upload, size: r.size, caption: caption || null }, 6e4);
            }),
            mediaFile: call(async (ref, name) => ({ url: (await media(ref, name, false)).url })),
            // Videos und Musik: Im Browser erst ganz geladen (Fortschritt über onTransfer), dann aus dem Speicher.
            mediaStream: call(async (ref, name) => {
              const cached = c.cache.get(ref, name);
              const entry = cached || await media(ref, name, true);
              return { url: entry.url, size: entry.size, received: entry.size, complete: true };
            }),
            cancelMedia: call((ref, name) => c.downloads.cancel(ref, name)),
            openFile: call(async (ref, name) => {
              const entry = await media(ref, name, false);
              if (VIEWABLE.test(entry.blob.type)) window.open(entry.url, "_blank");
              else files.saveBlob(entry.blob, name);
            }),
            saveFile: call(async (ref, name) => files.saveBlob((await media(ref, name, false)).blob, name)),
            saveBytes: call(async (data, name) => files.saveBlob(new Blob([data], { type: mimeOf(name) }), name)),
            // Kontakt bzw. Termin (Karte): als .vcf/.ics herunterladen – das System öffnet sie mit der passenden App.
            openBytes: call(async (data, name) => {
              if (!/\.(vcf|ics)$/i.test(String(name || ""))) throw new Error("Nur .vcf und .ics");
              const type = /\.ics$/i.test(name) ? "text/calendar" : "text/vcard";
              files.saveBlob(new Blob([data], { type }), name);
            }),
            showFile: () => {
            },
            onTransfer: on("transfer"),
            // Anrufe: wie am Computer (renderer/call.js); Bildschirm teilen wählt der Browser selbst aus.
            callAudio: (data) => c.calls.sendAudio(data),
            callVideo: (fragments) => c.calls.sendVideo(fragments),
            onCallMedia: on("callMedia"),
            onScreenPick: () => () => {
            },
            screenPicked: () => {
            },
            // Nur im Browser: Entwürfe überstehen das Neuladen.
            drafts: () => c.drafts
          });
        }
      };
      module.exports = { WebClient: WebClient2, browserName, callsSupported, DraftMap };
    }
  });

  // src/web/tabs.js
  var require_tabs = __commonJS({
    "src/web/tabs.js"(exports, module) {
      "use strict";
      var LOCK = "meshup-web";
      var CHANNEL = "meshup-web";
      var TabLock2 = class {
        constructor({ locks = globalThis.navigator?.locks, BroadcastChannelImpl = globalThis.BroadcastChannel } = {}) {
          this.locks = locks;
          this.channel = BroadcastChannelImpl ? new BroadcastChannelImpl(CHANNEL) : null;
          this.release = null;
          this.onTakenOver = null;
          this.channel?.addEventListener("message", (e) => {
            if (e.data?.t === "takeover" && this.release) {
              const release = this.release;
              this.release = null;
              Promise.resolve(this.onTakenOver?.()).finally(release);
            }
          });
        }
        get held() {
          return !!this.release;
        }
        /** Sperre nehmen, wenn frei; true = genommen. Ohne Web Locks (alter Browser) gilt jeder Tab als allein. */
        async tryAcquire() {
          if (!this.locks) return true;
          return this.request({ ifAvailable: true });
        }
        /** Den anderen Tab bitten loszulassen und warten, bis die Sperre frei ist. */
        async takeOver() {
          if (!this.locks) return true;
          this.channel?.postMessage({ t: "takeover" });
          return this.request({});
        }
        request(options) {
          return new Promise((resolve, reject) => {
            this.locks.request(LOCK, options, (lock) => {
              if (!lock) {
                resolve(false);
                return null;
              }
              resolve(true);
              return new Promise((done) => {
                this.release = done;
              });
            }).catch(reject);
          });
        }
        /** Freiwillig loslassen (Abmelden). */
        drop() {
          const release = this.release;
          this.release = null;
          release?.();
        }
      };
      module.exports = { TabLock: TabLock2 };
    }
  });

  // src/web/main.js
  var { WebClient } = require_api();
  var { TabLock } = require_tabs();
  var NOTIFY_ASKED_KEY = "meshup.notifyAsked";
  var DEFAULT_RELAY = true ? "wss://mesh-node1.3xd.eu/ws" : "wss://mesh-node1.3xd.eu/ws";
  var VERSION = true ? "0.1.0+2cbea26" : "dev";
  function storage(fn, fallback = null) {
    try {
      return fn();
    } catch {
      return fallback;
    }
  }
  function relayUrl() {
    const param = new URLSearchParams(location.search).get("relay");
    try {
      const u = new URL(param);
      if (u.protocol === "wss:" || u.protocol === "ws:" && /^(localhost|127\.0\.0\.1|\[::1\])$/.test(u.hostname)) return param;
    } catch {
    }
    return DEFAULT_RELAY;
  }
  var t = (key, params) => window.MeshI18n?.t(key, params) ?? key;
  function el(tag, props = {}, ...children) {
    const node = document.createElement(tag);
    for (const [k, v] of Object.entries(props)) {
      if (k === "class") node.className = v;
      else if (k.startsWith("on")) node.addEventListener(k.slice(2), v);
      else node.setAttribute(k, v);
    }
    node.append(...children.filter((c) => c != null));
    return node;
  }
  function cover({ title, text, button, onClick }) {
    document.querySelector(".web-cover")?.remove();
    const box = el(
      "div",
      { class: "web-cover", role: "dialog" },
      el("div", { class: "web-cover-card" }, el("div", { class: "web-cover-logo" }), el("h2", {}, title), el("p", {}, text), button ? el("button", { class: "web-cover-btn", onclick: onClick }, button) : null)
    );
    document.body.append(box);
    return box;
  }
  function notificationPrompt(client) {
    if (typeof Notification !== "function" || Notification.permission !== "default") return;
    const asked = Number(storage(() => localStorage.getItem(NOTIFY_ASKED_KEY)) || 0);
    if (Date.now() - asked < 7 * 24 * 3600 * 1e3) return;
    if (document.querySelector(".web-notify")) return;
    const bar = el(
      "div",
      { class: "web-notify", role: "status" },
      el("span", {}, t("web_notify_text")),
      el(
        "button",
        {
          class: "web-notify-on",
          onclick: () => {
            bar.remove();
            Notification.requestPermission().finally(() => client.pushState());
          }
        },
        t("web_notify_on")
      ),
      el(
        "button",
        {
          class: "web-notify-later",
          onclick: () => {
            storage(() => localStorage.setItem(NOTIFY_ASKED_KEY, String(Date.now())));
            bar.remove();
          }
        },
        t("web_notify_later")
      )
    );
    document.body.append(bar);
  }
  async function main() {
    const client = new WebClient({ relayUrl: relayUrl(), version: VERSION });
    window.meshup = client.api;
    window.meshupWeb = { version: VERSION, relay: client.relayUrl };
    const tabs = new TabLock();
    client.on("logout", () => {
      tabs.drop();
      location.replace(location.pathname + location.search);
    });
    tabs.onTakenOver = () => {
      client.shutdown();
      cover({ title: t("web_other_tab_title"), text: t("web_other_tab_text"), button: t("web_use_here"), onClick: () => location.reload() });
    };
    client.on("state", (st) => {
      if (st.paired) notificationPrompt(client);
    });
    if ("serviceWorker" in navigator && location.protocol !== "file:") {
      navigator.serviceWorker.register("sw.js", { scope: "./" }).catch((e) => console.warn("Service Worker:", e?.message || e));
    }
    let got = false;
    try {
      got = await tabs.tryAcquire();
    } catch (e) {
      console.warn("Tab-Sperre nicht verfügbar:", e?.message || e);
      got = true;
    }
    if (!got) {
      await new Promise((resolve) => {
        const box = cover({
          title: t("web_other_tab_title"),
          text: t("web_other_tab_text"),
          button: t("web_use_here"),
          onClick: async () => {
            box.querySelector("button").disabled = true;
            await tabs.takeOver();
            box.remove();
            resolve();
          }
        });
      });
    }
    try {
      await client.start();
    } catch (e) {
      console.error(e);
      cover({ title: t("web_start_failed"), text: String(e?.message || e), button: t("web_reload"), onClick: () => location.reload() });
    }
  }
  main();
})();


// ---- src/renderer/i18n.js ----
'use strict';

/*
 * Texte der Oberfläche auf Englisch (Standard und Rückfall) und Deutsch. Die Sprache folgt dem
 * System: Deutsch, wenn navigator.language mit „de“ beginnt, sonst Englisch.
 *
 *   t('waiting_for', { phone: 'Pixel 9' })     → "Waiting for Pixel 9 …"
 *   t('code_expires', { count: 3 })            → Einzahl/Mehrzahl (one/other) nach Intl.PluralRules
 *   parts('pair_step_open', { app: element })  → ['Open ', element, ' on your phone'] für Hervorhebungen
 *
 * locale ist die Systemsprache für Datums- und Zahlenformate (z. B. en-GB), wenn sie zur
 * gewählten Sprache passt, sonst die Sprache selbst.
 */
(() => {
  const en = {
    // Kopplung
    pair_title: 'Use MeshUp on your computer',
    pair_step_open: 'Open {app} on your phone',
    pair_step_menu: 'Tap {menu} and then {linked}',
    pair_step_scan: 'Tap {add} and scan this code',
    menu: 'Menu',
    linked_devices: 'Linked devices',
    link_device: 'Link a device',
    pair_note:
      'Your phone and computer connect directly with end-to-end encryption, without any server. ' +
      'Both need to be on the same network (Wi-Fi or VPN). Your chats stay on your phone.',
    qr_alt: 'QR code for linking',
    code_expires: { one: 'This code expires in about {count} minute.', other: 'This code expires in about {count} minutes.' },
    new_code: 'Get a new code',
    addresses_title: 'Addresses your phone can use to reach this computer',
    no_network: 'No network connection',

    // MeshUp im Browser (src/web): Kopplung über den Mesh-Node, Abmelden, anderer Tab
    web_pair_title: 'Use MeshUp in your browser',
    web_pair_note:
      'Your phone connects to this browser through the mesh node {node} – end-to-end encrypted, the node only ' +
      'forwards encrypted data. Your chats stay on your phone.',
    web_pair_requires: 'Needs the current MeshUp on your phone with “Mesh nodes” turned on. If your phone says “Invalid code”, please update MeshUp.',
    web_origin_note: 'This page’s code is loaded from {origin}. Only use MeshUp in the browser on computers you trust, and log out on shared computers.',
    web_relay_online: 'Ready via {node}',
    web_relay_offline: 'Mesh node {node} not reachable – retrying …',
    web_offline_hint: 'Open MeshUp on your phone. It connects through the mesh node – your phone needs internet and “Mesh nodes” turned on.',
    web_node_title: 'Mesh node {node} not reachable – retrying …',
    web_node_hint: 'Check this computer’s internet connection. Your phone connects as soon as the mesh node is reachable again.',
    web_this_browser: 'This browser: {name}',
    web_origin_short: 'MeshUp in the browser · code from {origin} · via {node}',
    web_logout: 'Log out',
    web_logout_title: 'Log out of MeshUp in this browser?',
    web_logout_text:
      'Your phone forgets this browser, and this browser deletes everything it stored: its key, settings, drafts ' +
      'and downloaded files. Always log out on shared or public computers.',
    web_logout_confirm: 'Log out',
    web_unsupported: 'not available in this browser (works in Chrome, Edge or Brave)',
    web_other_tab_title: 'MeshUp is open in another tab',
    web_other_tab_text: 'MeshUp can be connected to your phone in only one tab at a time.',
    web_use_here: 'Use here',
    web_notify_text: 'Get notified about new messages?',
    web_notify_on: 'Turn on',
    web_notify_later: 'Later',
    web_start_failed: 'MeshUp couldn’t start',
    web_reload: 'Reload',

    // Seitenleiste und Menü
    chats: 'Chats',
    waiting_for: 'Waiting for {phone} …',
    your_phone: 'your phone',
    offline_hint: 'Open MeshUp on your phone. Your phone and computer need to be on the same network.',
    search: 'Search',
    filter_all: 'All',
    filter_unread: 'Unread',
    filter_favorites: 'Favorites',
    filter_groups: 'Groups',
    phone: 'Phone',
    connected: 'connected',
    not_connected: 'not connected',
    this_computer: 'This computer: {name}',
    search_chats: 'Search chats',
    unlink: 'Unlink phone',
    unlink_title: 'Unlink phone?',
    unlink_text: 'This computer will lose access to your chats. To link it again, scan the QR code with your phone.',
    unlink_confirm: 'Unlink',
    cancel: 'Cancel',

    // Zustand der Verbindung, veraltete App, anderes Handy (main.js: link, outdated, otherPhone)
    your_phone_start: 'Your phone',
    link_sleeping: '{phone} is asleep – reconnecting …',
    link_sleeping_hint: 'It stopped responding. MeshUp continues as soon as it’s reachable again – opening MeshUp on your phone makes it instant.',
    link_lost: 'Connection to {phone} lost – reconnecting …',
    link_lost_hint: 'Your phone reconnects by itself as soon as it can.',
    wake_sent: 'Wake-up call sent to your phone.',
    wake_failed: 'Couldn’t wake your phone (no internet connection?).',
    wake_now: 'Wake phone',
    outdated_title: 'MeshUp on your phone is out of date – please update (Nightly)',
    outdated_text: 'Some features only work with the new app.',
    outdated_version: 'Version {version} on your phone – some features only work with the new app.',
    outdated_download: 'Download',
    needs_update: 'needs a newer MeshUp on your phone',
    phone_version: 'MeshUp {version} on the phone',
    other_phone: 'Another phone ({name}) is trying to connect – switch via “Link again”',
    unknown_phone: 'unknown',
    relink: 'Link again',
    relink_title: 'Link a different phone',
    relink_text: 'Scan this code in MeshUp on the phone you want to use (Menu → Linked devices → Link a device). {phone} will then be unlinked from this computer.',
    relinked: '“{phone}” is now linked',
    pair_other_trying: '{name} is trying to connect – scan the code with this phone to link it again.',

    // Chatliste
    no_chats_found: 'No chats found',
    no_chats_yet: 'No chats yet',
    chats_when_connected: 'Your chats will appear once your phone is connected',
    typing: 'typing…',
    online: 'online',
    today: 'Today',
    yesterday: 'Yesterday',

    // Startbild ohne offenen Chat
    welcome_title: 'MeshUp on your computer',
    welcome_text: 'Send and receive messages without picking up your phone. It just needs to stay switched on and connected to the same network.',
    welcome_lock: 'End-to-end encrypted, no server',

    // Unterhaltung
    group: 'Group',
    scroll_down: 'Scroll to bottom',
    loading_older: 'Loading older messages…',
    edited: 'Edited',
    forwarded: 'Forwarded',
    deleted: 'This message was deleted',
    deleted_mine: 'You deleted this message',
    photo: 'Photo',
    photo_unavailable: 'Photo not available',
    play: 'Play',
    pause: 'Pause',
    voice_seek: 'Voice message – click or drag to seek',
    playback_speed: 'Playback speed',
    voice_message: 'Voice message ({duration})',
    radio_message: 'Walkie-talkie',
    voice_failed: 'Couldn’t play voice message: {error}',
    voice_call: 'Voice call',
    video: 'Video',
    video_play: 'Play video',
    video_load_play: 'Download and play',
    video_seek: 'Video position',
    video_mute: 'Mute',
    video_unmute: 'Unmute',
    video_no_audio: 'No sound',
    video_fullscreen: 'Full screen',
    video_exit_fullscreen: 'Exit full screen',
    video_cancel: 'Cancel download',
    video_replay: 'Play again',
    video_retry: 'Try again',
    video_failed: 'Couldn’t play this video',
    music_seek: 'Playback position – click or drag to seek',
    music_cover: 'Cover',
    music_unsupported: 'This computer can’t play this audio format – open it with another app',
    music_failed: 'Couldn’t play this audio file',
    music_failed_detail: 'Couldn’t play this audio file: {error}',
    gif: 'GIF',
    file: 'File',
    open_on_phone: 'open on your phone',
    location: 'Location',
    live_location_until: 'Live location until {time}',
    // Bitte um den Live-Standort (Handy ab Funktionsstufe 7)
    locreq_request: 'Request live location',
    locreq_title_out: 'You asked for the live location',
    locreq_title_in: '{name} wants to see your live location',
    locreq_waiting: 'Waiting for an answer · until {time}',
    locreq_open_until: 'Open until {time}',
    locreq_tomorrow: 'tomorrow, {time}',
    locreq_shared_out: 'Live location shared',
    locreq_shared_in: 'You shared your live location',
    locreq_declined_out: 'Declined',
    locreq_declined_in: 'You declined',
    locreq_expired: 'Expired',
    locreq_share: 'Share',
    locreq_decline: 'Decline',
    locreq_share_title: 'Share live location',
    locreq_share_text: '{name} will see your location while you share it – even when MeshUp on your phone is closed.',
    locreq_minutes: { one: '{count} minute', other: '{count} minutes' },
    locreq_hours: { one: '{count} hour', other: '{count} hours' },
    locreq_confirm_phone: 'Confirm on your phone',
    locreq_confirm_phone_hint: 'Android only lets MeshUp use your location while the app is open – tap “Share” in the notification on your phone.',
    locreq_preview_in: '📍 is asking for your live location',
    locreq_preview_out: '📍 Live location requested',
    open_in_osm: 'Open in OpenStreetMap',
    reactions: 'Reactions',
    react: 'React',
    remove_reaction: 'Remove reaction',
    reply: 'Reply',

    // Eingabe
    message_placeholder: 'Message',
    composer_waiting: 'Waiting for your phone …',
    // Formatieren wie bei WhatsApp (Leiste über dem Feld bei markiertem Text)
    format: 'Format',
    format_bold: 'Bold',
    format_italic: 'Italic',
    format_strike: 'Strikethrough',
    format_mono: 'Monospace',
    emoji: 'Emoji',
    you: 'You',
    cancel_reply: 'Cancel reply',
    send: 'Send',
    send_failed: 'Couldn’t send message: {error}',
    new_message: 'New message',
    load_failed: 'Couldn’t load chats: {error}',
    // Erweiterungen: Anhänge, Nachrichten, Chats, Status
    about: 'About',
    add: 'Add',
    add_caption: 'Add a caption',
    add_favorite: 'Add to favorites',
    add_members: 'Add members',
    add_more: 'Add more',
    admin: 'Admin',
    attach: 'Attach',
    back: 'Back',
    block: 'Block',
    block_text: 'Blocked contacts can no longer call you or send you messages.',
    block_title: 'Block {name}?',
    cancel_edit: 'Cancel editing',
    clear_chat: 'Clear chat',
    clear_chat_text: 'All messages in this chat will be deleted on your phone. The chat stays in your list.',
    clear_chat_title: 'Clear this chat?',
    close: 'Close',
    contact_info: 'Contact info',
    contacts: 'Contacts',
    copy_image: 'Copy image',
    copy_text: 'Copy',
    create: 'Create',
    create_poll: 'Create poll',
    delete: 'Delete',
    delete_chat: 'Delete chat',
    delete_chat_text: 'The chat and all of its messages will be deleted on your phone.',
    delete_chat_title: 'Delete this chat?',
    delete_for_everyone: 'Delete for everyone',
    delete_for_me: 'Delete for me',
    delete_status_title: 'Delete this status update?',
    delete_text: 'This message will be deleted on your phone.',
    delete_text_everyone: 'Delete it only on your phone, or for everyone in the chat?',
    delete_title: 'Delete message?',
    disappearing: 'Disappearing messages',
    disappearing_text: 'New messages in this chat disappear after the selected time.',
    dismiss_admin: 'Dismiss as admin',
    document: 'Document',
    download_to_phone: 'Download to phone',
    downloading_on_phone: 'Your phone is downloading the file …',
    drop_here: 'Drop files here to send them',
    edit: 'Edit',
    editing: 'Edit message',
    font: 'Font',
    forward: 'Forward',
    forward_partial: 'Forwarded {sent}, {skipped} not possible',
    forward_to: 'Forward to …',
    forwarded_to: { one: 'Forwarded to {count} chat', other: 'Forwarded to {count} chats' },
    group_info: 'Group info',
    group_members: { one: '{count} member', other: '{count} members' },
    group_name: 'Group name',
    groups_in_common: { one: '{count} group in common', other: '{count} groups in common' },
    image_copied: 'Image copied',
    jump_to_message: 'Go to message',
    leave_group: 'Leave group',
    leave_group_text: 'You will no longer receive messages from this group.',
    just_now: 'just now',
    leave_group_title: 'Leave “{name}”?',
    like_status: 'Like',
    liked_status: 'Liked',
    likes_n: { one: '{count} like', other: '{count} likes' },
    make_admin: 'Make admin',
    message_info: 'Message info',
    messages: 'Messages',
    mic_denied: 'No access to the microphone',
    minutes_ago: { one: '{count} min ago', other: '{count} min ago' },
    more_options: 'More',
    mute: 'Mute notifications',
    mute_status: 'Mute',
    mute_status_text: 'New status updates from {name} won’t appear at the top of the list anymore. You can still view them.',
    mute_status_title: 'Mute {name}’s status updates?',
    muted_updates: 'Muted updates ({count})',
    my_status: 'My status',
    new_chat: 'New chat',
    new_group: 'New group',
    next: 'Next',
    no_contacts: 'No contacts found',
    no_receipts: 'No delivery information yet',
    no_results: 'No messages found',
    no_status: 'No status updates from your contacts right now',
    not_a_member: 'You are no longer a member of this group',
    not_in_contacts: 'Not in your contacts',
    not_on_phone: 'not downloaded yet',
    not_sent: 'Message not sent',
    off: 'Off',
    ok: 'OK',
    open: 'Open',
    pasted_image: 'Image',
    phone_loading: 'on your phone {pct} %',
    photo_status: 'Photo',
    photos_videos: 'Photos & videos',
    pin: 'Pin chat',
    poll: 'Poll',
    poll_add: '+ Add',
    poll_allow_multiple: 'Allow multiple answers',
    poll_close: 'End poll',
    poll_close_confirm: 'End',
    poll_close_text: 'After that, nobody can vote anymore.',
    poll_close_title: 'End poll?',
    poll_details: 'Poll details',
    poll_discard: 'Discard',
    poll_discard_title: 'Discard poll?',
    poll_ended: 'Ended',
    poll_ended_at: 'Ended on {date}',
    poll_ends: 'Ends',
    poll_ends_3days: '3 days',
    poll_ends_at: 'Ends on {date}',
    poll_ends_custom: 'Custom date …',
    poll_ends_day: '1 day',
    poll_ends_hour: '1 hour',
    poll_ends_in_days: { one: 'Ends in {count} day', other: 'Ends in {count} days' },
    poll_ends_never: 'Never',
    poll_ends_past: 'That time has already passed – please choose a new one.',
    poll_ends_today: 'Ends today at {time}',
    poll_ends_tomorrow: 'Ends tomorrow at {time}',
    poll_ends_week: '1 week',
    poll_final: 'Final results',
    poll_leading: 'Most votes',
    poll_multiple: 'Select one or more',
    poll_options: 'Options',
    poll_question: 'Ask question',
    poll_question_label: 'Question',
    poll_reorder: 'Drag to reorder',
    poll_single: 'Select one',
    post: 'Post',
    preparing: 'Preparing on your phone …',
    previous: 'Previous',
    quality: 'Quality',
    quality_high: 'High',
    quality_low: 'Low',
    quality_medium: 'Medium',
    quality_original: 'Original',
    recent_updates: 'Recent updates',
    record_voice: 'Record voice message',
    recording_audio: 'recording audio…',
    remove: 'Remove',
    remove_favorite: 'Remove from favorites',
    remove_member: 'Remove from group',
    remove_member_title: 'Remove {name} from the group?',
    rename_group: 'Change group name',
    reply_sent: 'Reply sent',
    reply_to_status: 'Reply …',
    retry: 'Send again',
    voice_loading_phone: 'loading on the phone',
    save: 'Save',
    save_as: 'Save as …',
    saved_to: 'Saved: {path}',
    search_contacts: 'Search contacts',
    search_hint: 'Search for messages in this chat',
    search_in_chat: 'Search messages',
    search_messages: 'Search messages',
    sending: 'Sending …',
    sending_voice: 'Sending voice message …',
    status: 'Status',
    status_add_hint: 'Share a text or a photo',
    status_count: { one: '{count} update', other: '{count} updates' },
    status_posted: 'Status posted',
    status_posting: 'Posting status …',
    status_reply: 'Status update',
    status_unavailable: 'Status update no longer available',
    tap_to_remove: 'Click to remove',
    text_copied: 'Copied',
    text_status: 'Text',
    timer_24h: '24 hours',
    timer_7d: '7 days',
    timer_90d: '90 days',
    type_status: 'Type a status',
    unblock: 'Unblock',
    unblock_text: 'They will be able to call you and send you messages again.',
    unblock_title: 'Unblock {name}?',
    unmute: 'Unmute notifications',
    unmute_status: 'Unmute',
    unmute_status_text: 'New status updates from {name} will appear at the top of the list again.',
    unmute_status_title: 'Unmute {name}’s status updates?',
    unpin: 'Unpin chat',
    updated_at: 'updated {time}',
    uploading: 'Transferring to your phone …',
    verified: 'Verified',
    view_status: 'View status update',
    view_votes: 'View votes',
    viewed_by: { one: 'Viewed by {count}', other: 'Viewed by {count}' },
    viewed_updates: 'Viewed updates',
    views_n: { one: '{count} view', other: '{count} views' },
    voice_limit_sent: 'Maximum length reached – voice message sent',
    voice_near_limit: '{seconds} s left – voice messages here can be up to {max} long',
    voice_too_short: 'Too short – record for at least a second',
    votes_n: { one: '{count} vote', other: '{count} votes' },
    waiting: 'Waiting',
    yesterday_at: 'Yesterday, {time}',

    // Anrufe (call.js)
    call_accept: 'Accept',
    call_accept_audio: 'Audio only',
    call_back: 'Back to call',
    call_bluetooth: 'No video over Bluetooth – audio only',
    call_busy: 'A call is already in progress',
    call_camera: 'Camera',
    call_camera_unavailable: 'Camera not available',
    call_connected: 'Connected',
    call_connecting: 'Connecting…',
    call_decline: 'Decline',
    call_e2e: 'End-to-end encrypted',
    call_ended: 'Call ended',
    call_failed: 'Call not possible: {error}',
    call_group_caller: '{name} is calling',
    call_group_nobody: 'There’s nobody to call in this group',
    call_group_running: 'Group call in progress',
    call_group_video_running: 'Group video call in progress',
    call_group_start_text: 'Who should be called? Up to {count} people.',
    call_group_start_title: 'Start group call',
    call_group_video: 'Group video call',
    call_group_video_hint: 'Video calls with up to {count} people',
    call_hang_up: 'End call',
    call_incoming_group: 'Incoming group call',
    call_incoming_video: 'Incoming video call',
    call_incoming_voice: 'Incoming voice call',
    call_join: 'Join',
    call_leave: 'Leave',
    call_microphone: 'Microphone',
    call_minimize: 'Minimize',
    call_muted: 'Muted',
    call_on_other_computer: 'Call on another computer',
    call_on_phone: 'Call on your phone',
    call_participants: { one: '{count} participant', other: '{count} participants' },
    call_reconnecting: 'Reconnecting…',
    call_remote_camera_off: 'Camera off',
    call_remote_paused: 'Video paused',
    call_ringing: 'Ringing…',
    call_screen_failed: 'Screen sharing isn’t possible',
    call_screen_pick_title: 'What do you want to share?',
    call_screen_screens: 'Screens',
    call_screen_share: 'Share screen',
    call_screen_share_btn: 'Share',
    call_screen_sharing: 'You’re sharing your screen',
    call_screen_stop: 'Stop sharing',
    call_screen_windows: 'Windows',
    call_start_group: 'Group call',
    call_start_video: 'Video call',
    call_start_voice: 'Voice call',
    call_state_busy: 'Busy',
    call_state_connecting: 'Connecting…',
    call_state_declined: 'Declined',
    call_state_invited: 'Invited',
    call_state_joined: 'Connected',
    call_state_left: 'Left',
    call_state_noanswer: 'No answer',
    call_state_reconnecting: 'Reconnecting…',
    call_state_ringing: 'Ringing…',
    call_state_unreachable: 'Not reachable',
    call_take: 'Move here',
    call_to_phone: 'To phone',
    call_via: 'via {transport}',
    call_video_unavailable: 'Video isn’t working on this computer',

    // Markierte Nachrichten
    star: 'Star',
    unstar: 'Unstar',
    starred: 'Starred',
    starred_messages: 'Starred messages',
    no_starred: 'No starred messages',
    no_starred_hint: 'Star a message from its menu to find it here again quickly.',
    starred_route: '{sender} ▸ {chat}',

    // Broadcast-Listen
    new_broadcast: 'New broadcast',
    create_broadcast: 'Create broadcast list',
    broadcast_info: 'Broadcast list info',
    broadcast_list: 'Broadcast list',
    broadcast_recipients: { one: '{count} recipient', other: '{count} recipients' },
    broadcast_selected: '{count} of {max} selected',
    broadcast_limit: 'A broadcast list can have at most {count} recipients.',
    broadcast_hint: 'Each recipient gets the message individually from you and replies in your chat with them – nobody sees the other recipients. Anyone who hasn’t saved you as a contact receives it like a message from someone unknown and can add or block you.',
    add_recipients: 'Add recipients',
    remove_recipient_title: 'Remove {name} from the list?',
    message_to: 'Message {name}',
    rename_broadcast: 'Change list name',
    broadcast_name_auto: 'Leave it empty and the list is called “{name}”.',
    delete_broadcast: 'Delete broadcast list',
    delete_broadcast_title: 'Delete “{name}”?',
    delete_broadcast_text: 'The list and its messages here will be removed. The messages in your chats with the recipients stay.',
    sent_via_broadcast: 'Sent via broadcast list',

    // Angepinnte Nachrichten
    pin: 'Pin',
    unpin: 'Unpin',
    pinned_message: 'Pinned message',
    pinned_n_of: 'Pinned message {n} of {total}',
    pinned_until: 'pinned until {time}',
    pin_how_long: 'How long should it stay pinned?',
    pin_how_long_text: 'Everyone in the chat sees the message at the top. You can unpin it at any time.',
    pin_24h: '24 hours',
    pin_7d: '7 days',
    pin_30d: '30 days',

    // Einmal ansehen
    view_once: 'View once',
    vo_photo: 'Photo',
    vo_video: 'Video',
    vo_voice: 'Voice message',
    vo_opened: 'Opened',
    vo_open_on_phone: 'Open on your phone',

    // Geplante Nachrichten
    schedule_send: 'Schedule message',
    scheduled_messages: 'Scheduled messages',
    scheduled_count: 'Scheduled: {count}',
    sched_when: 'Send on',
    sched_confirm: 'Schedule',
    sched_edit: 'Edit scheduled message',
    sched_past: 'Choose a time in the future.',
    sched_done: 'Scheduled for {time}',
    sched_at: 'Will be sent {time}',
    sched_today: 'today, {time}',
    sched_tomorrow: 'tomorrow, {time}',
    sched_offline: 'The phone sends it at that time. If no one can be reached then, it waits in the outbox like any other message.',
    sched_exact_hint: '“Alarms & reminders” isn’t allowed on the phone – a message may go out up to 10 minutes late.',
    send_now: 'Send now',
    no_scheduled: 'No scheduled messages',

    // Notruf (SOS) vom Handy
    sos_title: 'Emergency alert',
    sos_from: '{name} needs help',
    sos_needs_help: 'Needs help',
    sos_source_contact: 'You are an emergency contact',
    sos_source_nearby: 'Nearby',
    sos_source_hops: { one: 'Nearby · relayed {count} time', other: 'Nearby · relayed {count} times' },
    sos_since: 'Alert {ago}',
    sos_ended: 'Alert ended',
    sos_located: 'Location {ago}',
    sos_no_location: 'No location shared',
    sos_ago_now: 'just now',
    sos_ago_minutes: { one: '{count} minute ago', other: '{count} minutes ago' },
    sos_ago_hours: { one: '{count} hour ago', other: '{count} hours ago' },
    sos_open_map: 'Open map',
    sos_seen: 'Seen',
    sos_coming: 'I’m coming',
    sos_close: 'Close',
    sos_view: 'Show emergency alert',
    sos_replied_seen: 'You replied “Seen”',
    sos_replied_coming: 'You replied “I’m coming”',
    sos_reply_failed: 'Couldn’t send your reply: {error}',
    // Nachrichteninfo
    info_read: 'Read',
    info_delivered: 'Delivered',
    info_played: 'Played',
    info_opened: 'Opened',
    info_read_by: 'Read by',
    info_delivered_to: 'Delivered to',
    info_played_by: 'Played by',
    info_opened_by: 'Opened by',
    info_pending: 'Not delivered yet',
    info_in_transit: 'On the way since {time}',
    info_waiting: 'Waiting for a device nearby',
    info_just_now: 'just now',
    info_minutes_ago: { one: '{count} minute ago', other: '{count} minutes ago' },
    info_today_at: 'Today, {time}',
    info_yesterday_at: 'Yesterday, {time}',
    info_date_at: '{date}, {time}',
    // Kontakte und Termine (cards.js)
    card_contact: 'Contact',
    card_event: 'Event',
    card_untitled: '(No title)',
    card_contacts_label: { one: '{name} and {count} other', other: '{name} and {count} others' },
    card_contacts_n: { one: '{count} contact', other: '{count} contacts' },
    card_more: { one: '+{count} more', other: '+{count} more' },
    card_details: 'Details',
    card_view_all: 'View all',
    card_save_vcf: 'Save contact (.vcf)',
    card_save_ics: 'Save as .ics',
    card_to_calendar: 'Add to calendar (.ics)',
    card_all_day: 'all day',
    card_zone_hint: '{times} in {place}',
    card_copied: 'Copied',
    card_birthday: 'Birthday',
    card_note: 'Note',
    card_location: 'Location',
    card_repeat: 'Repeats',
    // Nachrichteninfo: warum noch nicht zugestellt, und wie sie ankam (delivery.js)
    reason_connected: 'Connected via {via} – being delivered right now',
    reason_woken: '{name} was woken by push {ago} – arrives as soon as the phone responds',
    reason_waking: 'Waking {name} by push – arrives as soon as the phone responds',
    reason_node_connecting: 'Connecting to the mesh node – until then only via devices nearby',
    reason_not_wakeable: "{name} can't be woken by push – arrives as soon as {name} opens MeshUp or another device brings it along",
    reason_node_unreachable: 'Mesh node unreachable – waiting for a device nearby',
    reason_nodes_off: 'Mesh nodes are off – waiting for a device nearby',
    reason_no_internet: 'No internet – waiting for a device nearby',
    reason_expired: "Expired – didn't arrive. You can send it again.",
    via_wifi: 'Wi-Fi',
    via_bluetooth: 'Bluetooth',
    via_node: 'mesh node',
    via_address: 'fixed address',
    ago_now: 'just now',
    ago_minutes: { one: '{count} min ago', other: '{count} min ago' },
    ago_hours: { one: '{count} h ago', other: '{count} h ago' },
    ago_days: { one: '{count} day ago', other: '{count} days ago' },
    since_now: 'just sent',
    since_minutes: { one: 'for {count} min', other: 'for {count} min' },
    since_hours: { one: 'for {count} h', other: 'for {count} h' },
    since_days: { one: 'for {count} day', other: 'for {count} days' },
    expires_minutes: { one: 'expires in {count} min', other: 'expires in {count} min' },
    expires_hours: { one: 'expires in {count} h', other: 'expires in {count} h' },
    expires_days: { one: 'expires in {count} day', other: 'expires in {count} days' },
    pending_handed_on: 'handed to other devices',
    pending_hint: 'Not delivered yet – click to see why',
    delivery_explain: 'Without a server, messages travel directly, via devices nearby or via a mesh node – for up to 14 days.',
    route_wifi: 'via Wi-Fi',
    route_bluetooth: 'via Bluetooth',
    route_node: 'via mesh node (internet)',
    route_address: 'via fixed address',
    route_relayed: 'passed on via other devices',
    route_relayed_stations: { one: 'passed on via other devices ({count} stop)', other: 'passed on via other devices ({count} stops)' },
    route_last: '{route}, last {via}',
  };

  const de = {
    // Kopplung
    pair_title: 'MeshUp am Computer nutzen',
    pair_step_open: 'Öffne {app} auf deinem Handy.',
    pair_step_menu: 'Tippe auf {menu} und dann auf {linked}.',
    pair_step_scan: 'Tippe auf {add} und scanne diesen Code.',
    menu: 'Menü',
    linked_devices: 'Verknüpfte Geräte',
    link_device: 'Gerät hinzufügen',
    pair_note:
      'Handy und Computer sprechen direkt und Ende-zu-Ende-verschlüsselt miteinander – ohne Server. ' +
      'Beide müssen im selben Netz sein (WLAN oder VPN). Deine Chats bleiben auf dem Handy.',
    qr_alt: 'QR-Code zum Koppeln',
    code_expires: { one: 'Der Code gilt noch etwa {count} Minute.', other: 'Der Code gilt noch etwa {count} Minuten.' },
    new_code: 'Neuen Code erzeugen',
    addresses_title: 'Adressen, unter denen das Handy diesen Computer erreicht',
    no_network: 'Keine Netzwerkverbindung',

    // MeshUp im Browser (src/web)
    web_pair_title: 'MeshUp im Browser nutzen',
    web_pair_note:
      'Das Handy verbindet sich mit diesem Browser über den Mesh-Node {node} – Ende-zu-Ende-verschlüsselt, der Node ' +
      'reicht nur verschlüsselte Daten weiter. Deine Chats bleiben auf dem Handy.',
    web_pair_requires: 'Braucht das aktuelle MeshUp auf dem Handy mit eingeschalteten „Mesh-Nodes“. Meldet das Handy „Ungültiger Code“, bitte MeshUp aktualisieren.',
    web_origin_note: 'Der Code dieser Seite wird von {origin} geladen. Nutze MeshUp im Browser nur auf Computern, denen du vertraust, und melde dich auf fremden Computern ab.',
    web_relay_online: 'Bereit über {node}',
    web_relay_offline: 'Mesh-Node {node} nicht erreichbar – neuer Versuch …',
    web_offline_hint: 'Öffne MeshUp auf dem Handy. Es verbindet sich über den Mesh-Node – das Handy braucht Internet und eingeschaltete „Mesh-Nodes“.',
    web_node_title: 'Mesh-Node {node} nicht erreichbar – neuer Versuch …',
    web_node_hint: 'Prüfe die Internetverbindung dieses Computers. Das Handy verbindet sich, sobald der Mesh-Node wieder erreichbar ist.',
    web_this_browser: 'Dieser Browser: {name}',
    web_origin_short: 'MeshUp im Browser · Code von {origin} · über {node}',
    web_logout: 'Abmelden',
    web_logout_title: 'MeshUp in diesem Browser abmelden?',
    web_logout_text:
      'Das Handy vergisst diesen Browser, und der Browser löscht alles, was er gespeichert hat: Schlüssel, Einstellungen, ' +
      'Entwürfe und geladene Dateien. Auf fremden oder geteilten Computern immer abmelden.',
    web_logout_confirm: 'Abmelden',
    web_unsupported: 'in diesem Browser nicht verfügbar (geht in Chrome, Edge oder Brave)',
    web_other_tab_title: 'MeshUp ist in einem anderen Tab geöffnet',
    web_other_tab_text: 'MeshUp kann nur in einem Tab gleichzeitig mit dem Handy verbunden sein.',
    web_use_here: 'Hier verwenden',
    web_notify_text: 'Bei neuen Nachrichten benachrichtigen?',
    web_notify_on: 'Einschalten',
    web_notify_later: 'Später',
    web_start_failed: 'MeshUp konnte nicht starten',
    web_reload: 'Neu laden',

    // Seitenleiste und Menü
    chats: 'Chats',
    waiting_for: 'Warte auf {phone} …',
    your_phone: 'dein Handy',
    offline_hint: 'Öffne MeshUp auf dem Handy. Handy und Computer müssen im selben Netz sein.',
    search: 'Suchen',
    filter_all: 'Alle',
    filter_unread: 'Ungelesen',
    filter_favorites: 'Favoriten',
    filter_groups: 'Gruppen',
    phone: 'Handy',
    connected: 'verbunden',
    not_connected: 'nicht verbunden',
    this_computer: 'Dieser Computer: {name}',
    search_chats: 'Chats durchsuchen',
    unlink: 'Handy abmelden',
    unlink_title: 'Handy abmelden?',
    unlink_text: 'Dieser Computer verliert den Zugriff auf deine Chats. Zum erneuten Verknüpfen scannst du den QR-Code wieder mit dem Handy.',
    unlink_confirm: 'Abmelden',
    cancel: 'Abbrechen',

    // Zustand der Verbindung, veraltete App, anderes Handy (main.js: link, outdated, otherPhone)
    your_phone_start: 'Dein Handy',
    link_sleeping: '{phone} schläft – verbinde neu …',
    link_sleeping_hint: 'Es antwortet nicht mehr. Sobald es wieder erreichbar ist, geht es weiter – öffne MeshUp auf dem Handy, dann geht es sofort.',
    link_lost: 'Verbindung zu {phone} getrennt – verbinde neu …',
    link_lost_hint: 'Das Handy verbindet sich von selbst wieder, sobald es kann.',
    wake_sent: 'Weckruf ans Handy gesendet.',
    wake_failed: 'Wecken hat nicht geklappt (keine Internetverbindung?).',
    wake_now: 'Handy wecken',
    outdated_title: 'MeshUp auf dem Handy ist veraltet – bitte aktualisieren (Nightly)',
    outdated_text: 'Manche Funktionen gehen erst mit der neuen App.',
    outdated_version: 'Version {version} auf dem Handy – manche Funktionen gehen erst mit der neuen App.',
    outdated_download: 'Herunterladen',
    needs_update: 'dafür MeshUp auf dem Handy aktualisieren',
    phone_version: 'MeshUp {version} auf dem Handy',
    other_phone: 'Ein anderes Handy ({name}) versucht sich zu verbinden – über „Neu koppeln“ wechseln',
    unknown_phone: 'unbekannt',
    relink: 'Neu koppeln',
    relink_title: 'Mit einem anderen Handy koppeln',
    relink_text: 'Scanne diesen Code in MeshUp auf dem Handy, das du nutzen möchtest (Menü → Verknüpfte Geräte → Gerät hinzufügen). {phone} wird dann von diesem Computer abgemeldet.',
    relinked: '„{phone}“ ist jetzt gekoppelt',
    pair_other_trying: '{name} versucht sich zu verbinden – scanne den Code mit diesem Handy, um es wieder zu koppeln.',

    // Chatliste
    no_chats_found: 'Keine Chats gefunden',
    no_chats_yet: 'Noch keine Chats',
    chats_when_connected: 'Chats erscheinen, sobald das Handy verbunden ist',
    typing: 'schreibt …',
    online: 'online',
    today: 'Heute',
    yesterday: 'Gestern',

    // Startbild ohne offenen Chat
    welcome_title: 'MeshUp am Computer',
    welcome_text: 'Sende und empfange Nachrichten, ohne dein Handy in die Hand zu nehmen. Es muss dafür eingeschaltet und im selben Netz sein.',
    welcome_lock: 'Ende-zu-Ende-verschlüsselt, ohne Server',

    // Unterhaltung
    group: 'Gruppe',
    scroll_down: 'Nach unten',
    loading_older: 'Ältere Nachrichten werden geladen …',
    edited: 'Bearbeitet',
    forwarded: 'Weitergeleitet',
    deleted: 'Diese Nachricht wurde gelöscht',
    deleted_mine: 'Du hast diese Nachricht gelöscht',
    photo: 'Foto',
    photo_unavailable: 'Foto nicht verfügbar',
    play: 'Abspielen',
    pause: 'Anhalten',
    voice_seek: 'Sprachnachricht – zum Spulen klicken oder ziehen',
    playback_speed: 'Wiedergabegeschwindigkeit',
    voice_message: 'Sprachnachricht ({duration})',
    radio_message: 'Funkspruch',
    voice_failed: 'Sprachnachricht nicht abspielbar: {error}',
    voice_call: 'Sprachanruf',
    video: 'Video',
    video_play: 'Video abspielen',
    video_load_play: 'Laden und abspielen',
    video_seek: 'Stelle im Video',
    video_mute: 'Ton aus',
    video_unmute: 'Ton an',
    video_no_audio: 'Ohne Ton',
    video_fullscreen: 'Vollbild',
    video_exit_fullscreen: 'Vollbild beenden',
    video_cancel: 'Laden abbrechen',
    video_replay: 'Nochmal abspielen',
    video_retry: 'Nochmal versuchen',
    video_failed: 'Das Video lässt sich nicht abspielen',
    music_seek: 'Wiedergabeposition – zum Spulen klicken oder ziehen',
    music_cover: 'Cover',
    music_unsupported: 'Dieses Audioformat kann der Computer nicht abspielen – mit einer anderen App öffnen',
    music_failed: 'Die Audiodatei lässt sich nicht abspielen',
    music_failed_detail: 'Audiodatei nicht abspielbar: {error}',
    gif: 'GIF',
    file: 'Datei',
    open_on_phone: 'auf dem Handy öffnen',
    location: 'Standort',
    live_location_until: 'Live-Standort bis {time}',
    // Bitte um den Live-Standort (Handy ab Funktionsstufe 7)
    locreq_request: 'Live-Standort anfragen',
    locreq_title_out: 'Du hast um den Live-Standort gebeten',
    locreq_title_in: '{name} möchte deinen Live-Standort sehen',
    locreq_waiting: 'Wartet auf Antwort · bis {time}',
    locreq_open_until: 'Gilt bis {time}',
    locreq_tomorrow: 'morgen, {time}',
    locreq_shared_out: 'Live-Standort geteilt',
    locreq_shared_in: 'Du hast deinen Live-Standort geteilt',
    locreq_declined_out: 'Abgelehnt',
    locreq_declined_in: 'Du hast abgelehnt',
    locreq_expired: 'Abgelaufen',
    locreq_share: 'Teilen',
    locreq_decline: 'Ablehnen',
    locreq_share_title: 'Live-Standort teilen',
    locreq_share_text: '{name} sieht deinen Standort, solange du ihn teilst – auch wenn MeshUp auf dem Handy geschlossen ist.',
    locreq_minutes: { one: '{count} Minute', other: '{count} Minuten' },
    locreq_hours: { one: '{count} Stunde', other: '{count} Stunden' },
    locreq_confirm_phone: 'Auf dem Handy bestätigen',
    locreq_confirm_phone_hint: 'Android erlaubt MeshUp den Standort nur bei offener App – tippe auf dem Handy in der Benachrichtigung auf „Teilen“.',
    locreq_preview_in: '📍 bittet um deinen Live-Standort',
    locreq_preview_out: '📍 Live-Standort angefragt',
    open_in_osm: 'In OpenStreetMap öffnen',
    reactions: 'Reaktionen',
    react: 'Reagieren',
    remove_reaction: 'Reaktion entfernen',
    reply: 'Antworten',

    // Eingabe
    message_placeholder: 'Nachricht schreiben',
    composer_waiting: 'Warte auf das Handy …',
    // Formatieren wie bei WhatsApp (Leiste über dem Feld bei markiertem Text)
    format: 'Formatieren',
    format_bold: 'Fett',
    format_italic: 'Kursiv',
    format_strike: 'Durchgestrichen',
    format_mono: 'Monospace',
    emoji: 'Emoji',
    you: 'Du',
    cancel_reply: 'Antwort verwerfen',
    send: 'Senden',
    send_failed: 'Nicht gesendet: {error}',
    new_message: 'Neue Nachricht',
    load_failed: 'Laden fehlgeschlagen: {error}',
    // Erweiterungen: Anhänge, Nachrichten, Chats, Status
    about: 'Info',
    add: 'Hinzufügen',
    add_caption: 'Bildunterschrift hinzufügen',
    add_favorite: 'Zu Favoriten',
    add_members: 'Mitglieder hinzufügen',
    add_more: 'Weitere hinzufügen',
    admin: 'Admin',
    attach: 'Anhängen',
    back: 'Zurück',
    block: 'Blockieren',
    block_text: 'Blockierte Kontakte können dich nicht mehr anrufen und dir keine Nachrichten mehr schicken.',
    block_title: '{name} blockieren?',
    cancel_edit: 'Bearbeiten abbrechen',
    clear_chat: 'Chat leeren',
    clear_chat_text: 'Alle Nachrichten dieses Chats werden auf dem Handy gelöscht. Der Chat bleibt in der Liste.',
    clear_chat_title: 'Diesen Chat leeren?',
    close: 'Schließen',
    contact_info: 'Kontaktinfo',
    contacts: 'Kontakte',
    copy_image: 'Bild kopieren',
    copy_text: 'Kopieren',
    create: 'Erstellen',
    create_poll: 'Abstimmung erstellen',
    delete: 'Löschen',
    delete_chat: 'Chat löschen',
    delete_chat_text: 'Der Chat und alle Nachrichten werden auf dem Handy gelöscht.',
    delete_chat_title: 'Diesen Chat löschen?',
    delete_for_everyone: 'Für alle löschen',
    delete_for_me: 'Für mich löschen',
    delete_status_title: 'Diesen Status löschen?',
    delete_text: 'Die Nachricht wird auf dem Handy gelöscht.',
    delete_text_everyone: 'Nur auf deinem Handy löschen oder für alle im Chat?',
    delete_title: 'Nachricht löschen?',
    disappearing: 'Selbstlöschende Nachrichten',
    disappearing_text: 'Neue Nachrichten in diesem Chat verschwinden nach der gewählten Zeit.',
    dismiss_admin: 'Als Admin entfernen',
    document: 'Dokument',
    download_to_phone: 'Aufs Handy laden',
    downloading_on_phone: 'Das Handy lädt die Datei …',
    drop_here: 'Dateien hier ablegen, um sie zu senden',
    edit: 'Bearbeiten',
    editing: 'Nachricht bearbeiten',
    font: 'Schrift',
    forward: 'Weiterleiten',
    forward_partial: '{sent} weitergeleitet, {skipped} nicht möglich',
    forward_to: 'Weiterleiten an …',
    forwarded_to: { one: 'An {count} Chat weitergeleitet', other: 'An {count} Chats weitergeleitet' },
    group_info: 'Gruppeninfo',
    group_members: { one: '{count} Mitglied', other: '{count} Mitglieder' },
    group_name: 'Gruppenname',
    groups_in_common: { one: '{count} gemeinsame Gruppe', other: '{count} gemeinsame Gruppen' },
    image_copied: 'Bild kopiert',
    jump_to_message: 'Zur Nachricht',
    leave_group: 'Gruppe verlassen',
    leave_group_text: 'Du bekommst dann keine Nachrichten aus dieser Gruppe mehr.',
    just_now: 'gerade eben',
    leave_group_title: '„{name}“ verlassen?',
    like_status: 'Gefällt mir',
    liked_status: 'Geliket',
    likes_n: { one: 'Gefällt {count} Person', other: 'Gefällt {count} Personen' },
    make_admin: 'Zum Admin machen',
    message_info: 'Nachrichteninfo',
    messages: 'Nachrichten',
    mic_denied: 'Kein Zugriff auf das Mikrofon',
    minutes_ago: { one: 'vor {count} Min.', other: 'vor {count} Min.' },
    more_options: 'Mehr',
    mute: 'Stummschalten',
    mute_status: 'Stummschalten',
    mute_status_text: 'Neue Status von {name} erscheinen nicht mehr oben in der Liste. Ansehen kannst du sie weiterhin.',
    mute_status_title: 'Status von {name} stummschalten?',
    muted_updates: 'Stummgeschaltet ({count})',
    my_status: 'Mein Status',
    new_chat: 'Neuer Chat',
    new_group: 'Neue Gruppe',
    next: 'Weiter',
    no_contacts: 'Keine Kontakte gefunden',
    no_receipts: 'Noch keine Zustellinformationen',
    no_results: 'Keine Nachrichten gefunden',
    no_status: 'Gerade keine Statusmeldungen deiner Kontakte',
    not_a_member: 'Du bist nicht mehr Mitglied dieser Gruppe',
    not_in_contacts: 'Nicht in deinen Kontakten',
    not_on_phone: 'noch nicht geladen',
    not_sent: 'Nachricht nicht gesendet',
    off: 'Aus',
    ok: 'OK',
    open: 'Öffnen',
    pasted_image: 'Bild',
    phone_loading: 'auf dem Handy {pct} %',
    photo_status: 'Foto',
    photos_videos: 'Fotos & Videos',
    pin: 'Chat anheften',
    poll: 'Umfrage',
    poll_add: '+ Hinzufügen',
    poll_allow_multiple: 'Mehrere Antworten erlauben',
    poll_close: 'Umfrage beenden',
    poll_close_confirm: 'Beenden',
    poll_close_text: 'Danach kann niemand mehr abstimmen.',
    poll_close_title: 'Umfrage beenden?',
    poll_details: 'Abstimmungsdetails',
    poll_discard: 'Verwerfen',
    poll_discard_title: 'Umfrage verwerfen?',
    poll_ended: 'Beendet',
    poll_ended_at: 'Beendet am {date}',
    poll_ends: 'Endet',
    poll_ends_3days: '3 Tage',
    poll_ends_at: 'Endet am {date}',
    poll_ends_custom: 'Eigenes Datum …',
    poll_ends_day: '1 Tag',
    poll_ends_hour: '1 Stunde',
    poll_ends_in_days: { one: 'Endet in {count} Tag', other: 'Endet in {count} Tagen' },
    poll_ends_never: 'Nie',
    poll_ends_past: 'Dieser Zeitpunkt ist schon vorbei – bitte einen neuen wählen.',
    poll_ends_today: 'Endet heute um {time}',
    poll_ends_tomorrow: 'Endet morgen um {time}',
    poll_ends_week: '1 Woche',
    poll_final: 'Endergebnis',
    poll_leading: 'Meiste Stimmen',
    poll_multiple: 'Wähle mindestens eine Option aus.',
    poll_options: 'Optionen',
    poll_question: 'Stelle eine Frage.',
    poll_question_label: 'Frage',
    poll_reorder: 'Zum Umsortieren ziehen',
    poll_single: 'Wähle eine Option aus.',
    post: 'Posten',
    preparing: 'Wird auf dem Handy vorbereitet …',
    previous: 'Zurück',
    quality: 'Qualität',
    quality_high: 'Hoch',
    quality_low: 'Niedrig',
    quality_medium: 'Mittel',
    quality_original: 'Original',
    recent_updates: 'Neueste Updates',
    record_voice: 'Sprachnachricht aufnehmen',
    recording_audio: 'nimmt Sprachnachricht auf …',
    remove: 'Entfernen',
    remove_favorite: 'Aus Favoriten entfernen',
    remove_member: 'Aus der Gruppe entfernen',
    remove_member_title: '{name} aus der Gruppe entfernen?',
    rename_group: 'Gruppennamen ändern',
    reply_sent: 'Antwort gesendet',
    reply_to_status: 'Antworten …',
    retry: 'Erneut senden',
    voice_loading_phone: 'wird auf dem Handy geladen',
    save: 'Speichern',
    save_as: 'Speichern unter …',
    saved_to: 'Gespeichert: {path}',
    search_contacts: 'Kontakte suchen',
    search_hint: 'Nach Nachrichten in diesem Chat suchen',
    search_in_chat: 'Nachrichten suchen',
    search_messages: 'Nachrichten suchen',
    sending: 'Wird gesendet …',
    sending_voice: 'Sprachnachricht wird gesendet …',
    status: 'Status',
    status_add_hint: 'Text oder Foto teilen',
    status_count: { one: '{count} Update', other: '{count} Updates' },
    status_posted: 'Status gepostet',
    status_posting: 'Status wird gepostet …',
    status_reply: 'Statusmeldung',
    status_unavailable: 'Status nicht mehr verfügbar',
    tap_to_remove: 'Zum Entfernen klicken',
    text_copied: 'Kopiert',
    text_status: 'Text',
    timer_24h: '24 Stunden',
    timer_7d: '7 Tage',
    timer_90d: '90 Tage',
    type_status: 'Status eingeben',
    unblock: 'Nicht mehr blockieren',
    unblock_text: 'Diese Person kann dich dann wieder anrufen und dir schreiben.',
    unblock_title: '{name} nicht mehr blockieren?',
    unmute: 'Ton an',
    unmute_status: 'Stummschaltung aufheben',
    unmute_status_text: 'Neue Status von {name} erscheinen wieder oben in der Liste.',
    unmute_status_title: 'Stummschaltung für {name} aufheben?',
    unpin: 'Chat lösen',
    updated_at: 'aktualisiert {time}',
    uploading: 'Wird aufs Handy übertragen …',
    verified: 'Verifiziert',
    view_status: 'Status ansehen',
    view_votes: 'Stimmen ansehen',
    viewed_by: { one: 'Von {count} angesehen', other: 'Von {count} angesehen' },
    viewed_updates: 'Angesehene Updates',
    views_n: { one: '{count} Aufruf', other: '{count} Aufrufe' },
    voice_limit_sent: 'Höchstlänge erreicht – Sprachnachricht gesendet',
    voice_near_limit: 'Noch {seconds} s – Sprachnachrichten sind hier höchstens {max} lang',
    voice_too_short: 'Zu kurz – mindestens eine Sekunde aufnehmen',
    votes_n: { one: '{count} Stimme', other: '{count} Stimmen' },
    waiting: 'Wartet',
    yesterday_at: 'Gestern, {time}',

    // Anrufe (call.js)
    call_accept: 'Annehmen',
    call_accept_audio: 'Nur Ton',
    call_back: 'Zurück zum Anruf',
    call_bluetooth: 'Kein Video über Bluetooth – nur Ton',
    call_busy: 'Es läuft bereits ein Anruf',
    call_camera: 'Kamera',
    call_camera_unavailable: 'Kamera nicht verfügbar',
    call_connected: 'Verbunden',
    call_connecting: 'Verbinde …',
    call_decline: 'Ablehnen',
    call_e2e: 'Ende-zu-Ende-verschlüsselt',
    call_ended: 'Anruf beendet',
    call_failed: 'Anruf nicht möglich: {error}',
    call_group_caller: '{name} ruft an',
    call_group_nobody: 'In dieser Gruppe ist niemand zum Anrufen',
    call_group_running: 'Gruppenanruf läuft',
    call_group_video_running: 'Gruppen-Videoanruf läuft',
    call_group_start_text: 'Wer soll angerufen werden? Höchstens {count} Personen.',
    call_group_start_title: 'Gruppenanruf starten',
    call_group_video: 'Gruppen-Videoanruf',
    call_group_video_hint: 'Videoanrufe mit höchstens {count} Personen',
    call_hang_up: 'Auflegen',
    call_incoming_group: 'Eingehender Gruppenanruf',
    call_incoming_video: 'Eingehender Videoanruf',
    call_incoming_voice: 'Eingehender Sprachanruf',
    call_join: 'Beitreten',
    call_leave: 'Verlassen',
    call_microphone: 'Mikrofon',
    call_minimize: 'Verkleinern',
    call_muted: 'Stumm',
    call_on_other_computer: 'Anruf läuft auf einem anderen Computer',
    call_on_phone: 'Anruf läuft auf dem Handy',
    call_participants: { one: '{count} Teilnehmer', other: '{count} Teilnehmer' },
    call_reconnecting: 'Verbindung wird wiederhergestellt …',
    call_remote_camera_off: 'Kamera aus',
    call_remote_paused: 'Video pausiert',
    call_ringing: 'Klingelt …',
    call_screen_failed: 'Bildschirm teilen ist nicht möglich',
    call_screen_pick_title: 'Was möchtest du teilen?',
    call_screen_screens: 'Bildschirme',
    call_screen_share: 'Bildschirm teilen',
    call_screen_share_btn: 'Teilen',
    call_screen_sharing: 'Du teilst deinen Bildschirm',
    call_screen_stop: 'Teilen beenden',
    call_screen_windows: 'Fenster',
    call_start_group: 'Gruppenanruf',
    call_start_video: 'Videoanruf',
    call_start_voice: 'Sprachanruf',
    call_state_busy: 'Besetzt',
    call_state_connecting: 'Verbinde …',
    call_state_declined: 'Abgelehnt',
    call_state_invited: 'Eingeladen',
    call_state_joined: 'Verbunden',
    call_state_left: 'Hat verlassen',
    call_state_noanswer: 'Keine Antwort',
    call_state_reconnecting: 'Verbindet neu …',
    call_state_ringing: 'Klingelt …',
    call_state_unreachable: 'Nicht erreichbar',
    call_take: 'Hierher holen',
    call_to_phone: 'Aufs Handy',
    call_via: 'über {transport}',
    call_video_unavailable: 'Video funktioniert auf diesem Computer nicht',

    // Markierte Nachrichten
    star: 'Markieren',
    unstar: 'Markierung entfernen',
    starred: 'Markiert',
    starred_messages: 'Markierte Nachrichten',
    no_starred: 'Keine markierten Nachrichten',
    no_starred_hint: 'Markiere eine Nachricht über ihr Menü, um sie hier schnell wiederzufinden.',
    starred_route: '{sender} ▸ {chat}',

    // Broadcast-Listen
    new_broadcast: 'Neuer Broadcast',
    create_broadcast: 'Broadcast-Liste erstellen',
    broadcast_info: 'Broadcast-Info',
    broadcast_list: 'Broadcast-Liste',
    broadcast_recipients: { one: '{count} Empfänger', other: '{count} Empfänger' },
    broadcast_selected: '{count} von {max} ausgewählt',
    broadcast_limit: 'Eine Broadcast-Liste hat höchstens {count} Empfänger.',
    broadcast_hint: 'Jeder Empfänger bekommt die Nachricht einzeln von dir, Antworten kommen im Einzelchat an – niemand sieht die anderen Empfänger. Wer dich nicht als Kontakt gespeichert hat, bekommt sie wie eine Nachricht von Unbekannten und kann dich hinzufügen oder blockieren.',
    add_recipients: 'Empfänger hinzufügen',
    remove_recipient_title: '{name} aus der Liste entfernen?',
    message_to: 'Nachricht an {name}',
    rename_broadcast: 'Listennamen ändern',
    broadcast_name_auto: 'Bleibt das Feld leer, heißt die Liste „{name}“.',
    delete_broadcast: 'Broadcast-Liste löschen',
    delete_broadcast_title: '„{name}“ löschen?',
    delete_broadcast_text: 'Die Liste und ihre Nachrichten hier verschwinden. Die Nachrichten in den Einzelchats mit den Empfängern bleiben.',
    sent_via_broadcast: 'Über eine Broadcast-Liste gesendet',

    // Angepinnte Nachrichten
    pin: 'Anpinnen',
    unpin: 'Lösen',
    pinned_message: 'Angepinnte Nachricht',
    pinned_n_of: 'Angepinnte Nachricht {n} von {total}',
    pinned_until: 'angepinnt bis {time}',
    pin_how_long: 'Wie lange anpinnen?',
    pin_how_long_text: 'Alle im Chat sehen die Nachricht oben. Du kannst sie jederzeit wieder lösen.',
    pin_24h: '24 Stunden',
    pin_7d: '7 Tage',
    pin_30d: '30 Tage',

    // Einmal ansehen
    view_once: 'Einmal ansehen',
    vo_photo: 'Foto',
    vo_video: 'Video',
    vo_voice: 'Sprachnachricht',
    vo_opened: 'Geöffnet',
    vo_open_on_phone: 'Auf dem Handy öffnen',

    // Geplante Nachrichten
    schedule_send: 'Senden planen',
    scheduled_messages: 'Geplante Nachrichten',
    scheduled_count: 'Geplant: {count}',
    sched_when: 'Senden am',
    sched_confirm: 'Planen',
    sched_edit: 'Geplante Nachricht bearbeiten',
    sched_past: 'Bitte einen Zeitpunkt in der Zukunft wählen.',
    sched_done: 'Geplant für {time}',
    sched_at: 'Wird gesendet: {time}',
    sched_today: 'heute, {time}',
    sched_tomorrow: 'morgen, {time}',
    sched_offline: 'Das Handy sendet sie zum Zeitpunkt. Ist dann niemand erreichbar, wartet sie wie jede andere Nachricht im Postausgang.',
    sched_exact_hint: '„Wecker und Erinnerungen“ ist auf dem Handy nicht erlaubt – eine Nachricht kann bis zu 10 Minuten später rausgehen.',
    send_now: 'Jetzt senden',
    no_scheduled: 'Keine geplanten Nachrichten',

    // Notruf (SOS) vom Handy
    sos_title: 'Notruf',
    sos_from: '{name} braucht Hilfe',
    sos_needs_help: 'Braucht Hilfe',
    sos_source_contact: 'Du bist Notfallkontakt',
    sos_source_nearby: 'Aus der Nähe',
    sos_source_hops: { one: 'Aus der Nähe · {count}-mal weitergereicht', other: 'Aus der Nähe · {count}-mal weitergereicht' },
    sos_since: 'Notruf {ago}',
    sos_ended: 'Notruf beendet',
    sos_located: 'Standort {ago}',
    sos_no_location: 'Kein Standort übermittelt',
    sos_ago_now: 'gerade eben',
    sos_ago_minutes: { one: 'vor {count} Minute', other: 'vor {count} Minuten' },
    sos_ago_hours: { one: 'vor {count} Stunde', other: 'vor {count} Stunden' },
    sos_open_map: 'Karte öffnen',
    sos_seen: 'Gesehen',
    sos_coming: 'Ich komme',
    sos_close: 'Schließen',
    sos_view: 'Notruf anzeigen',
    sos_replied_seen: 'Du hast „Gesehen“ geantwortet',
    sos_replied_coming: 'Du hast „Ich komme“ geantwortet',
    sos_reply_failed: 'Antwort ließ sich nicht senden: {error}',
    // Nachrichteninfo
    info_read: 'Gelesen',
    info_delivered: 'Zugestellt',
    info_played: 'Abgespielt',
    info_opened: 'Geöffnet',
    info_read_by: 'Gelesen von',
    info_delivered_to: 'Zugestellt an',
    info_played_by: 'Abgespielt von',
    info_opened_by: 'Geöffnet von',
    info_pending: 'Noch nicht zugestellt',
    info_in_transit: 'Unterwegs seit {time}',
    info_waiting: 'Wartet auf ein Gerät in der Nähe',
    info_just_now: 'gerade eben',
    info_minutes_ago: { one: 'vor {count} Minute', other: 'vor {count} Minuten' },
    info_today_at: 'Heute, {time}',
    info_yesterday_at: 'Gestern, {time}',
    info_date_at: '{date}, {time}',
    // Kontakte und Termine (cards.js)
    card_contact: 'Kontakt',
    card_event: 'Termin',
    card_untitled: '(Ohne Titel)',
    card_contacts_label: { one: '{name} und {count} weiterer', other: '{name} und {count} weitere' },
    card_contacts_n: { one: '{count} Kontakt', other: '{count} Kontakte' },
    card_more: { one: '+{count} weiteres', other: '+{count} weitere' },
    card_details: 'Details',
    card_view_all: 'Alle ansehen',
    card_save_vcf: 'Kontakt speichern (.vcf)',
    card_save_ics: 'Als .ics speichern',
    card_to_calendar: 'Zum Kalender (.ics)',
    card_all_day: 'ganztägig',
    card_zone_hint: '{times} in {place}',
    card_copied: 'Kopiert',
    card_birthday: 'Geburtstag',
    card_note: 'Notiz',
    card_location: 'Ort',
    card_repeat: 'Wiederholung',
    // Nachrichteninfo: warum noch nicht zugestellt, und wie sie ankam (delivery.js)
    reason_connected: 'Verbunden über {via} – wird gerade zugestellt',
    reason_woken: '{name} wurde {ago} per Push geweckt – kommt an, sobald sich das Handy meldet',
    reason_waking: '{name} wird per Push geweckt – kommt an, sobald sich das Handy meldet',
    reason_node_connecting: 'Verbindet sich mit dem Mesh-Node – bis dahin nur über Geräte in der Nähe',
    reason_not_wakeable: '{name} ist nicht per Push weckbar – kommt an, sobald {name} MeshUp öffnet oder ein anderes Gerät sie mitbringt',
    reason_node_unreachable: 'Mesh-Node nicht erreichbar – wartet auf ein Gerät in der Nähe',
    reason_nodes_off: 'Mesh-Nodes ausgeschaltet – wartet auf ein Gerät in der Nähe',
    reason_no_internet: 'Kein Internet – wartet auf ein Gerät in der Nähe',
    reason_expired: 'Abgelaufen – nicht angekommen. Du kannst sie erneut senden.',
    via_wifi: 'WLAN',
    via_bluetooth: 'Bluetooth',
    via_node: 'Mesh-Node',
    via_address: 'feste Adresse',
    ago_now: 'gerade eben',
    ago_minutes: { one: 'vor {count} Min.', other: 'vor {count} Min.' },
    ago_hours: { one: 'vor {count} Std.', other: 'vor {count} Std.' },
    ago_days: { one: 'vor {count} Tag', other: 'vor {count} Tagen' },
    since_now: 'gerade gesendet',
    since_minutes: { one: 'seit {count} Min.', other: 'seit {count} Min.' },
    since_hours: { one: 'seit {count} Std.', other: 'seit {count} Std.' },
    since_days: { one: 'seit {count} Tag', other: 'seit {count} Tagen' },
    expires_minutes: { one: 'läuft in {count} Min. ab', other: 'läuft in {count} Min. ab' },
    expires_hours: { one: 'läuft in {count} Std. ab', other: 'läuft in {count} Std. ab' },
    expires_days: { one: 'läuft in {count} Tag ab', other: 'läuft in {count} Tagen ab' },
    pending_handed_on: 'an andere Geräte mitgegeben',
    pending_hint: 'Noch nicht zugestellt – klicken für den Grund',
    delivery_explain: 'Ohne Server reisen Nachrichten direkt, über Geräte in der Nähe oder über einen Mesh-Node – bis zu 14 Tage lang.',
    route_wifi: 'über WLAN',
    route_bluetooth: 'über Bluetooth',
    route_node: 'über Mesh-Node (Internet)',
    route_address: 'über feste Adresse',
    route_relayed: 'über andere Geräte weitergereicht',
    route_relayed_stations: { one: 'über andere Geräte weitergereicht ({count} Station)', other: 'über andere Geräte weitergereicht ({count} Stationen)' },
    route_last: '{route}, zuletzt {via}',
  };

  const system = String(navigator.language || 'en');
  const lang = /^de(-|$)/i.test(system) ? 'de' : 'en';
  const texts = lang === 'de' ? de : en;
  let locale = lang;
  try {
    if (system.toLowerCase().startsWith(lang)) locale = Intl.getCanonicalLocales(system)[0];
  } catch {
    // keine gültige Sprachangabe – dann eben nur die Sprache
  }
  const plural = new Intl.PluralRules(lang);
  const own = (dict, key) => (Object.hasOwn(dict, key) ? dict[key] : undefined);

  /** Rohtext zu key; bei Einträgen mit one/other entscheidet params.count. Fehlt er, Englisch. */
  function pick(key, params) {
    const text = own(texts, key) ?? own(en, key) ?? key;
    if (typeof text === 'string') return text;
    return text[plural.select(Number(params.count) || 0)] ?? text.other;
  }

  /** Übersetzter Text; {name} wird durch params.name ersetzt – fehlt der Wert (null/undefined), bleibt die Stelle leer statt „null“. */
  function t(key, params = {}) {
    return pick(key, params).replace(/\{(\w+)\}/g, (m, name) => (Object.hasOwn(params, name) ? String(params[name] ?? '') : m));
  }

  /** Wie t, aber als Liste – Platzhalter werden nicht zu Text, z. B. für fett gesetzte Elemente. */
  function parts(key, params = {}) {
    return pick(key, params)
      .split(/(\{\w+\})/)
      .filter(Boolean)
      .map((part) => {
        const name = /^\{(\w+)\}$/.exec(part)?.[1];
        return name && Object.hasOwn(params, name) ? params[name] : part;
      });
  }

  document.documentElement.lang = lang;
  window.MeshI18n = Object.freeze({ lang, locale, t, parts });
})();


// ---- src/renderer/phonecompat.js ----
'use strict';

/*
 * Wie alt ist MeshUp auf dem Handy? Das Handy meldet im Hello seine Funktionsstufe („api“) und seine
 * Version („appVersion“). Ältere Apps ohne „api“ erkennt man an „calls“ (Stufe 3) – oder gar nicht
 * (Stufe 1 oder 2; main/link.js fragt dann einmal mit einer Anfrage der Stufe 2 nach). Hier steht,
 * welche Anfrage und welche Funktion der Oberfläche welche Stufe braucht:
 *
 *   1  Chats lesen und schreiben (erste Desktop-Version der App)
 *   2  Fotos, Videos, Dateien, Sprachnachrichten, Umfragen, Nachrichten bearbeiten, löschen und
 *      weiterleiten, Chats verwalten, Gruppen, Kontakte, Suche, Status
 *   3  Anrufe über den Computer (Hello „calls“: 1)
 *   4  Fehler mit Code, Absage verstehen, Weckruf-Adresse im Hello, Lebenszeichen
 *   5  Broadcast-Listen (Anfrage „broadcast“)
 *   6  Umfragen mit Laufzeit und beenden (poll mit „endsAt“, Anfrage „pollClose“)
 *   7  Bitte um den Live-Standort (Anfragen „locationRequest“, „locationShare“, „locationDecline“; Blasen der Art 8)
 *   8  Neue Push-Adresse während der Verbindung ({t: 'push', push} vom Handy, Bestätigung {t: 'pushOk', push};
 *      shared/link.js) – vorher kam sie nur im Hello
 *   9  Über den Mesh-Node: QR-Code mit r=1 (MeshUp im Browser nur so), das Handy verbindet sich durch einen Tunnel
 *      (shared/relay.js); {t: 'unlinked'} vom Computer – das Handy vergisst ihn dann auch; {t: 'pushOk', push: null},
 *      wenn der Computer eine Adresse nicht wecken kann
 *
 * Läuft in der Oberfläche (window.MeshPhoneCompat) und im Hauptprozess (require).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshPhoneCompat = api;
})(globalThis, () => {
  /** Stufe dieses Computers – geht im Handshake ans Handy. */
  const API_LEVEL = 9;
  /** Höchste Stufe, die eine Funktion dieses Computers braucht; darunter gilt die App als veraltet. */
  const NEEDED = 3;
  /** Neueste App zum Herunterladen. */
  const UPDATE_URL = 'https://git.3dns.eu/dom1nic/meshup/releases/tag/nightly';

  const LEVEL_2 =
    'around upload sendMedia sendVoice poll vote edit delete forward retry info votes reactors typing chatSet clearChat ' +
    'deleteChat chatInfo contacts startChat block createGroup group fileInfo fileChunk download search stories storyMedia ' +
    'storySeen storyReply storyPost storyDelete storyViews';
  const LEVEL_3 = 'callStart callAccept callDecline callHangUp callJoin callTake callTransfer callMute callCamera callSignal';
  const LEVEL_5 = 'broadcast';
  const LEVEL_6 = 'pollClose';
  const LEVEL_7 = 'locationRequest locationShare locationDecline';

  /** Anfrage → nötige Stufe; was hier fehlt, gibt es seit Stufe 1. */
  const REQUEST_LEVEL = Object.freeze(
    Object.fromEntries([
      ...LEVEL_2.split(' ').map((t) => [t, 2]),
      ...LEVEL_3.split(' ').map((t) => [t, 3]),
      ...LEVEL_5.split(' ').map((t) => [t, 5]),
      ...LEVEL_6.split(' ').map((t) => [t, 6]),
      ...LEVEL_7.split(' ').map((t) => [t, 7]),
    ]),
  );

  /** Funktionen der Oberfläche → nötige Stufe. */
  const FEATURE_LEVEL = Object.freeze({
    chats: 1,
    media: 2,
    files: 2,
    voice: 2,
    polls: 2,
    manage: 2,
    groups: 2,
    contacts: 2,
    search: 2,
    status: 2,
    calls: 3,
    broadcast: 5,
    pollEnd: 6,
    locationRequest: 7,
  });

  /** Stufe laut Hello; null = ältere App ohne Angabe (Stufe 1 oder 2). */
  function levelOf(hello) {
    const api = Number(hello?.api);
    if (Number.isInteger(api) && api >= 1) return Math.min(api, 1000);
    if (Number(hello?.calls) >= 1) return 3;
    return null;
  }

  function requiredLevel(t) {
    return Object.hasOwn(REQUEST_LEVEL, t) ? REQUEST_LEVEL[t] : 1;
  }

  /** Kann die App auf dem Handy das? Unbekannte Stufe (null): ja – bis das Gegenteil feststeht. */
  function supports(api, feature) {
    const need = Object.hasOwn(FEATURE_LEVEL, feature) ? FEATURE_LEVEL[feature] : 1;
    return api == null || api >= need;
  }

  function isOutdated(api) {
    return api != null && api < NEEDED;
  }

  /**
   * Kennt das Handy die Anfrage nicht? Ab Stufe 4 mit Code, ältere Apps schicken nur den Text –
   * auf Deutsch oder Englisch, je nach Sprache des Handys.
   */
  function isUnknownRequest(code, message) {
    if (code === 'UNKNOWN_REQUEST') return true;
    if (code) return false;
    return /^(unbekannte anfrage|unknown request)$/i.test(String(message ?? '').trim());
  }

  return Object.freeze({ API_LEVEL, NEEDED, UPDATE_URL, REQUEST_LEVEL, FEATURE_LEVEL, levelOf, requiredLevel, supports, isOutdated, isUnknownRequest });
});


// ---- src/renderer/links.js ----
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


// ---- src/renderer/textformat.js ----
'use strict';

/*
 * Textformatierung wie bei WhatsApp – dieselbe Logik wie TextFormat.kt in der App (app/…/meshup/util), beide
 * prüfen dieselben Fälle (app/src/test/resources/text_format_cases.json): *fett*, _kursiv_, ~durchgestrichen~,
 * ```Monospace``` (auch über Zeilen), `Code`; Zeilen mit „> “ = Zitat, „- “/„* “ = Aufzählung, „1. “ = Liste.
 * Markierungen nur an Wortgrenzen, nicht über Zeilenumbrüche (außer ```), verschachtelbar, in Code nichts weiter,
 * Zeichen in Links zählen nicht (nur an ihrem Ende).
 *
 * Dazu die Anzeige als DOM-Knoten (nie innerHTML mit Nutzertext) und das Umschalten für die Tastenkürzel.
 * Läuft in der Oberfläche (window.MeshTextFormat) und unter Node (test/textformat.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshTextFormat = api;
})(globalThis, () => {
  const MARK_CHARS = '*_~`';
  const EMPHASIS = '*_~';
  const FENCE = '```';
  const STYLE_OF = { '*': 'bold', _: 'italic', '~': 'strike' };
  const SPACE = /[\t\n\v\f\r\p{Zs}\p{Zl}\p{Zp}]/u;
  const WORD = /[\p{L}\p{Nd}]/u;

  /** Leerraum wie TextFormat.isSpace (je UTF-16-Einheit). */
  const isSpace = (c) => c !== undefined && SPACE.test(c);
  /** Buchstabe oder Ziffer wie Character.isLetterOrDigit (je UTF-16-Einheit). */
  const isWord = (c) => c !== undefined && WORD.test(c);

  /**
   * Zerlegt text; links = [{start, end}] (z. B. von MeshLinks.findLinks) bleiben ganz. Ergebnis: spans
   * [{start, end, style}], markers [{start, end, replacement}], lines [{start, end, kind}], links (ohne
   * Markierungszeichen am Ende), display (angezeigter Text) und toDisplay(stelle).
   */
  function parse(text, links = []) {
    const n = text.length;
    const guarded = new Uint8Array(n);
    const atomEnd = new Int32Array(n).fill(-1);
    const spans = [];
    const markers = [];
    const lines = [];
    const blocks = [];
    const inLinks = links.map((link) => {
      const start = Math.min(Math.max(link.start, 0), n);
      const end = Math.min(Math.max(link.end, start), n);
      let inner = end;
      while (inner > start && MARK_CHARS.includes(text[inner - 1])) inner--;
      for (let p = start; p < inner; p++) guarded[p] = 1;
      return { start, end };
    });
    const free = (from, to) => {
      for (let p = from; p < to; p++) if (guarded[p]) return false;
      return true;
    };
    const hasContent = (from, to) => {
      for (let p = from; p < to; p++) if (!isSpace(text[p])) return true;
      return false;
    };

    // ```Monospace``` – auch über Zeilen.
    let i = 0;
    while (i <= n - 3) {
      const open = text.indexOf(FENCE, i);
      if (open < 0) break;
      const opens = free(open, open + 3) && (open === 0 || (!isWord(text[open - 1]) && text[open - 1] !== '`')) && open + 3 < n && text[open + 3] !== '`';
      if (!opens) {
        i = open + 1;
        continue;
      }
      let close = -1;
      let k = open + 3;
      for (;;) {
        const c = text.indexOf(FENCE, k);
        if (c < 0) break;
        const closes = free(c, c + 3) && text[c - 1] !== '`' && (c + 3 === n || (!isWord(text[c + 3]) && text[c + 3] !== '`'));
        if (closes && hasContent(open + 3, c)) {
          close = c;
          break;
        }
        k = c + 1;
      }
      if (close < 0) {
        i = open + 1;
        continue;
      }
      let contentStart = open + 3;
      let contentEnd = close;
      if ((open === 0 || text[open - 1] === '\n') && text[contentStart] === '\n') contentStart++;
      if ((close + 3 === n || text[close + 3] === '\n') && text[contentEnd - 1] === '\n') contentEnd--;
      markers.push({ start: open, end: contentStart, replacement: '' }, { start: contentEnd, end: close + 3, replacement: '' });
      spans.push({ start: contentStart, end: contentEnd, style: 'mono' });
      atomEnd[open] = close + 3;
      blocks.push({ start: open, end: close + 3 });
      i = close + 3;
    }

    // Zitat, Aufzählung, nummerierte Liste – nicht innerhalb von ```.
    for (let start = 0; ; ) {
      let end = text.indexOf('\n', start);
      if (end < 0) end = n;
      if (!blocks.some((b) => b.start < start && start < b.end)) {
        if (text.startsWith('> ', start) && hasContent(start + 2, end)) {
          lines.push({ start, end, kind: 'quote' });
          markers.push({ start, end: start + 2, replacement: '' });
        } else if ((text.startsWith('- ', start) || text.startsWith('* ', start)) && hasContent(start + 2, end)) {
          lines.push({ start, end, kind: 'bullet' });
          markers.push({ start, end: start + 2, replacement: '• ' });
        } else {
          let d = start;
          while (d < end && d - start < 3 && text[d] >= '0' && text[d] <= '9') d++;
          if (d > start && text.startsWith('. ', d) && hasContent(d + 2, end)) lines.push({ start, end, kind: 'numbered' });
        }
      }
      if (end >= n) break;
      start = end + 1;
    }

    const opensCode = (j, to) =>
      !guarded[j] && (j === 0 || (!isWord(text[j - 1]) && text[j - 1] !== '`')) && j + 1 < to && !isSpace(text[j + 1]) && text[j + 1] !== '`';
    const closeCode = (j, to) => {
      for (let c = j + 2; c < to; c++) {
        if (atomEnd[c] >= 0) return -1;
        if (text[c] === '`' && !guarded[c] && !isSpace(text[c - 1]) && text[c - 1] !== '`' && (c + 1 === n || (!isWord(text[c + 1]) && text[c + 1] !== '`'))) return c;
      }
      return -1;
    };
    const opens = (j, to) => !guarded[j] && (j === 0 || !isWord(text[j - 1])) && j + 1 < to && !isSpace(text[j + 1]) && text[j + 1] !== text[j];
    const closeAt = (j, to) => {
      const c = text[j];
      for (let k = j + 1; k < to; ) {
        if (atomEnd[k] >= 0) {
          k = atomEnd[k];
          continue;
        }
        if (k > j + 1 && text[k] === c && !guarded[k] && !isSpace(text[k - 1]) && (k + 1 >= n || !isWord(text[k + 1]))) return k;
        k++;
      }
      return -1;
    };
    const emphasis = (from, to) => {
      for (let j = from; j < to; ) {
        if (atomEnd[j] >= 0) {
          j = atomEnd[j];
          continue;
        }
        const c = text[j];
        if (EMPHASIS.includes(c) && opens(j, to)) {
          const close = closeAt(j, to);
          if (close >= 0) {
            markers.push({ start: j, end: j + 1, replacement: '' }, { start: close, end: close + 1, replacement: '' });
            spans.push({ start: j + 1, end: close, style: STYLE_OF[c] });
            emphasis(j + 1, close);
            j = close + 1;
            continue;
          }
        }
        j++;
      }
    };
    const inline = (from, to) => {
      for (let j = from; j < to; ) {
        if (atomEnd[j] >= 0) {
          j = atomEnd[j];
          continue;
        }
        if (text[j] === '`' && opensCode(j, to)) {
          const close = closeCode(j, to);
          if (close >= 0) {
            markers.push({ start: j, end: j + 1, replacement: '' }, { start: close, end: close + 1, replacement: '' });
            spans.push({ start: j + 1, end: close, style: 'code' });
            atomEnd[j] = close + 1;
            j = close + 1;
            continue;
          }
        }
        j++;
      }
      emphasis(from, to);
    };

    let segment = 0;
    for (let p = 0; p < n; ) {
      if (atomEnd[p] >= 0) {
        p = atomEnd[p];
        continue;
      }
      if (text[p] === '\n') {
        inline(segment, p);
        segment = p + 1;
      }
      p++;
    }
    inline(segment, n);

    spans.sort((a, b) => a.start - b.start || b.end - a.end);
    // Ein Link endet vor einer Markierung an seinem Ende („*https://x.de*“), sonst bleibt er, wie er ist.
    const outLinks = inLinks.map((l) => {
      let end = l.end;
      for (const mk of markers) if (mk.start >= l.start && mk.start < end) end = mk.start;
      return { start: l.start, end };
    });
    markers.sort((a, b) => a.start - b.start);
    lines.sort((a, b) => a.start - b.start);

    // Angezeigter Text und Stellen im Original → Stellen darin.
    const map = new Int32Array(n + 1);
    const rawOf = [];
    let display = '';
    for (let r = 0, mi = 0; r <= n; ) {
      const m = markers[mi];
      if (m && m.start === r) {
        map[r] = display.length;
        display += m.replacement;
        for (let k = 0; k < m.replacement.length; k++) rawOf.push(-1);
        for (let p = m.start + 1; p < m.end; p++) map[p] = display.length;
        r = m.end;
        mi++;
        continue;
      }
      map[r] = display.length;
      if (r < n) {
        display += text[r];
        rawOf.push(r);
      }
      r++;
    }
    /** Bereich des angezeigten Texts → derselbe Text am Stück im Original ({start, end}) oder null (wie Parsed.rawRange). */
    const rawRange = (start, end) => {
      if (start < 0 || end > display.length || start >= end) return null;
      const raw = rawOf[start];
      if (raw < 0) return null;
      for (let k = 1; k < end - start; k++) if (rawOf[start + k] !== raw + k) return null;
      return { start: raw, end: raw + (end - start) };
    };
    return { text, spans, markers, lines, links: outLinks, display, toDisplay: (index) => map[Math.min(Math.max(index, 0), n)], rawRange };
  }

  /** Text ohne Markierungen – für Benachrichtigungen und Suchtreffer. */
  function plain(text) {
    if (!text || !/[*_~`>-]/.test(text)) return text || '';
    return parse(text).display;
  }

  /** Suchtext ohne Markierungszeichen (wie TextFormat.searchable). */
  const searchable = (text) => (text || '').replace(/[*_~`]/g, '');

  /** Steht query in text – mit oder ohne Markierungen, Groß und klein egal? */
  function matches(text, query) {
    const q = (query || '').trim().toLowerCase();
    if (!q || (text || '').toLowerCase().includes(q)) return true;
    const p = searchable(q).trim();
    return !!p && searchable(text).toLowerCase().includes(p);
  }

  /** Wo query im angezeigten Text steht (erst wie getippt, sonst ohne Markierungszeichen): {start, end} oder null. */
  function find(shown, query, from = 0) {
    const q = (query || '').trim();
    if (!q) return null;
    const lower = shown.toLowerCase();
    for (const candidate of new Set([q, searchable(q).trim()])) {
      if (!candidate) continue;
      const at = lower.indexOf(candidate.toLowerCase(), from);
      if (at >= 0) return { start: at, end: at + candidate.length };
    }
    return null;
  }

  /**
   * Formatierung der Auswahl [selStart, selEnd) umschalten wie TextFormat.toggle: umschließen bzw. entfernen,
   * Leerzeichen am Rand außen vor, mehrere Zeilen je Zeile (``` als Ganzes). → {text, start, end}.
   */
  function toggle(text, selStart, selEnd, marker) {
    const a = Math.min(Math.max(Math.min(selStart, selEnd), 0), text.length);
    const b = Math.min(Math.max(Math.max(selStart, selEnd), 0), text.length);
    const m = marker.length;
    if (a === b) return { text: text.slice(0, a) + marker + marker + text.slice(a), start: a + m, end: a + m };
    const pieces = [];
    if (marker === FENCE) {
      pieces.push({ start: a, end: b });
    } else {
      for (let s = a; s <= b; ) {
        let nl = text.indexOf('\n', s);
        if (nl < 0 || nl > b) nl = b;
        pieces.push({ start: s, end: nl });
        s = nl + 1;
      }
    }
    const trimmed = [];
    for (const p of pieces) {
      let s = p.start;
      let e = p.end;
      while (s < e && isSpace(text[s])) s++;
      while (e > s && isSpace(text[e - 1])) e--;
      if (s < e) trimmed.push({ start: s, end: e });
    }
    if (!trimmed.length) return { text, start: a, end: b };
    const marks = trimmed.map((r) => marksAround(text, r, marker));
    const unwrap = marks.every(Boolean);
    const edits = [];
    trimmed.forEach((r, i) => {
      const found = marks[i];
      if (unwrap && found) edits.push([found.start, m, ''], [found.end, m, '']);
      else if (!found) edits.push([r.start, 0, marker], [r.end, 0, marker]);
    });
    let out = text;
    for (const [at, removed, inserted] of [...edits].reverse()) out = out.slice(0, at) + inserted + out.slice(at + removed);
    return { text: out, start: mapThrough(a, edits, true), end: mapThrough(b, edits, false), edits };
  }

  /** Umschließt marker den Bereich schon (innen, außen oder gemischt)? {start, end} der beiden Markierungen oder null. */
  function marksAround(text, r, marker) {
    const m = marker.length;
    const lefts = [r.start, r.start - m].filter((p, i) => (i === 0 || p >= 0) && text.startsWith(marker, p));
    const rights = [r.end - m, r.end].filter((p, i) => (i === 1 || p >= r.start) && text.startsWith(marker, p));
    for (const left of lefts) for (const right of rights) if (right >= left + m + 1) return { start: left, end: right };
    return null;
  }

  function mapThrough(p, edits, after) {
    let shift = 0;
    for (const [at, removed, inserted] of edits) {
      const end = at + removed;
      if (end < p || (end === p && (removed > 0 || after))) shift += inserted.length - removed;
      else if (at < p) return at + shift + (after ? inserted.length : 0);
      else break;
    }
    return p + shift;
  }

  /**
   * Zerlegen samt Links: find(text) → [{start, end, url}] (z. B. MeshLinks.findLinks). Links im Original bleiben ganz;
   * dazu die, die erst ohne Markierungen erkennbar sind („_www.x.de_“), wenn sie im Original am Stück stehen.
   * → { parsed, links: [{start, end, url}] } (Bereiche im Original, sortiert, ohne Überlappung).
   */
  function withLinks(text, find) {
    const found = find ? find(text) : [];
    const usable = [];
    for (const l of found) if (!usable.length || l.start >= usable[usable.length - 1].end) usable.push(l);
    const parsed = parse(text, usable);
    const links = [];
    usable.forEach((l, idx) => {
      const r = parsed.links[idx];
      if (r.end <= r.start) return;
      // Endet der Link vor einer Markierung („*https://x.de*“), gilt die Adresse ohne sie.
      const url = r.end === l.end ? l.url : find(text.slice(r.start, r.end)).find((x) => x.start === 0 && x.end === r.end - r.start)?.url;
      if (url) links.push({ start: r.start, end: r.end, url });
    });
    if (find && parsed.markers.length) {
      for (const l of find(parsed.display)) {
        const r = parsed.rawRange(l.start, l.end);
        if (r && !links.some((x) => x.start < r.end && r.start < x.end)) links.push({ start: r.start, end: r.end, url: l.url });
      }
      links.sort((a, b) => a.start - b.start);
    }
    return { parsed, links };
  }

  const TAGS = { bold: 'strong', italic: 'em', strike: 's', mono: 'code', code: 'code' };

  /**
   * Formatierten Text als DOM-Knoten (nur createElement/createTextNode – nie innerHTML mit Nutzertext).
   * options: links (Funktion text → [{start, end, url}], sonst keine Links), compact (eine Zeile: keine
   * Zitat-/Listenblöcke), doc (Dokument, Standard document). Zurück: Liste von Knoten.
   */
  function render(text, options = {}) {
    const doc = options.doc || globalThis.document;
    const value = text || '';
    const { parsed, links } = withLinks(value, options.links);
    const shown = parsed.display;
    const items = [];
    for (const s of parsed.spans) items.push({ start: parsed.toDisplay(s.start), end: parsed.toDisplay(s.end), rs: s.start, re: s.end, kind: s.style, prio: 1 });
    for (const l of links) items.push({ start: parsed.toDisplay(l.start), end: parsed.toDisplay(l.end), rs: l.start, re: l.end, kind: 'link', url: l.url, prio: 2 });
    items.sort((x, y) => x.rs - y.rs || y.re - x.re || x.prio - y.prio);

    const element = (item) => {
      if (item.kind === 'link') {
        const a = doc.createElement('a');
        a.setAttribute('href', '#');
        a.setAttribute('data-url', item.url);
        a.setAttribute('title', item.url);
        return a;
      }
      const el = doc.createElement(TAGS[item.kind]);
      if (item.kind === 'mono') el.className = 'fmt-mono';
      if (item.kind === 'code') el.className = 'fmt-code';
      return el;
    };
    /** Inhalt [from, to) des angezeigten Texts – Elemente an diesen Grenzen abgeschnitten, damit alles schachtelt. */
    const build = (from, to) => {
      const out = [];
      const stack = [{ el: null, kids: out, end: to }];
      let pos = from;
      const flush = (until) => {
        if (until > pos) stack[stack.length - 1].kids.push(doc.createTextNode(shown.slice(pos, until)));
        pos = Math.max(pos, until);
      };
      const closeTop = () => {
        const top = stack[stack.length - 1];
        flush(top.end);
        stack.pop();
        top.el.append(...top.kids);
        stack[stack.length - 1].kids.push(top.el);
      };
      for (const item of items) {
        const s = Math.max(item.start, from);
        const e = Math.min(item.end, to);
        if (s >= e) continue;
        while (stack.length > 1 && stack[stack.length - 1].end <= s) closeTop();
        flush(s);
        stack.push({ el: element(item), kids: [], end: Math.min(e, stack[stack.length - 1].end) });
      }
      while (stack.length > 1) closeTop();
      flush(to);
      return out;
    };

    if (options.compact || !parsed.lines.length) return build(0, shown.length);
    // Zeilen mit Zitat/Liste als eigene Blöcke, dazwischen Text mit den Zeilenumbrüchen.
    const nodes = [];
    let pos = 0;
    for (const line of parsed.lines) {
      const s = parsed.toDisplay(line.start);
      const e = parsed.toDisplay(line.end);
      nodes.push(...build(pos, s));
      const block = doc.createElement('span');
      block.className = `fmt-line fmt-${line.kind}`;
      block.append(...build(s, e));
      nodes.push(block);
      // Der Block bricht selbst um – sein Zeilenumbruch fällt weg.
      pos = shown[e] === '\n' ? e + 1 : e;
    }
    nodes.push(...build(pos, shown.length));
    return nodes;
  }

  return { MARK_CHARS, parse, withLinks, plain, searchable, matches, find, toggle, render, isSpace };
});


// ---- src/renderer/voicewave.js ----
'use strict';

/*
 * Wellenform der Sprachnachrichten – genau wie VoiceWaveform.kt in der App (bitgleich, siehe
 * test/voicewave.test.js): Spitzen je 50-ms-Fenster → 64 Balken (je 0…255). Pegel in dB, je Balken
 * gemittelt, Rauschboden (15. Perzentil, 20…42 dB unter der lautesten Stelle) abgezogen, auf die
 * lauteste Stelle normiert und mit einer Kurve gespreizt; alles unter −54 dBFS bleibt flach.
 *
 * Ältere Versionen schickten 48 Balken mit der Spitze in dB (−50…0 dB, Maximum je Balken) – das sah
 * bei allem über ein paar Sekunden wie ein Block aus. Solche und fehlende Wellenformen rechnet die
 * Oberfläche aus der Tondatei nach (analyzeAudio mit WebAudio), bis dahin zeigt sie das alte Format
 * umgerechnet (fromLegacy).
 *
 * Läuft in der Oberfläche (window.MeshVoiceWave) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshVoiceWave = api;
})(globalThis, () => {
  const BARS = 64;
  const FRAME_MS = 50;
  const LEGACY_BARS = 48;
  const MIN_DB = -80;
  const SILENCE_DB = -54;
  const FLOOR_PERCENTILE = 0.15;
  const MIN_RANGE_DB = 20;
  const MAX_RANGE_DB = 42;
  const CURVE = 1.45;
  const LIVE_FLOOR_DB = -56;
  const LIVE_TOP_DB = -2;
  const LIVE_CURVE = 1.6;

  const clamp = (v, lo, hi) => (v < lo ? lo : v > hi ? hi : v);
  const toDb = (a) => (a > 0 ? Math.max(MIN_DB, 20 * Math.log10(a)) : MIN_DB);

  /** Spitzen (0…1) je Zeitfenster → Uint8Array mit bars Balken (0…255). */
  function fromFrames(frames, bars = BARS) {
    const n = frames.length;
    if (!n || bars <= 0) return new Uint8Array(Math.max(bars, 0));
    const db = new Float64Array(n);
    for (let k = 0; k < n; k++) db[k] = toDb(frames[k]);
    const values = new Float64Array(bars);
    for (let i = 0; i < bars; i++) {
      if (n >= bars) {
        const from = Math.floor((i * n) / bars);
        const to = Math.max(from + 1, Math.floor(((i + 1) * n) / bars));
        let sum = 0;
        for (let k = from; k < to; k++) sum += db[k];
        values[i] = sum / (to - from);
      } else {
        const p = clamp(((i + 0.5) * n) / bars - 0.5, 0, n - 1);
        const lo = Math.floor(p);
        const hi = Math.min(lo + 1, n - 1);
        values[i] = db[lo] + (db[hi] - db[lo]) * (p - lo);
      }
    }
    let top = -Infinity;
    for (const v of values) top = Math.max(top, v);
    const out = new Uint8Array(bars);
    if (top < SILENCE_DB) return out;
    const sorted = Float64Array.from(db).sort();
    const floorAt = sorted[Math.floor(FLOOR_PERCENTILE * (n - 1))];
    const range = clamp(top - floorAt, MIN_RANGE_DB, MAX_RANGE_DB);
    const floor = top - range;
    for (let i = 0; i < bars; i++) out[i] = Math.round(Math.pow(clamp((values[i] - floor) / range, 0, 1), CURVE) * 255);
    return out;
  }

  const allZero = (w) => {
    for (const v of w) if (v) return false;
    return true;
  };

  /** Fehlt, nur Nullen (Platzhalter) oder altes Format: aus der Tondatei neu berechnen. */
  function needsAnalysis(waveform) {
    return !waveform || !waveform.length || waveform.length === LEGACY_BARS || allZero(waveform);
  }

  /** Altes Format (Spitze −50…0 dB, Maximum je Balken) in die neue Darstellung; 0 hieß „nichts gemessen“. */
  function fromLegacy(waveform) {
    const frames = new Float32Array(waveform.length);
    for (let i = 0; i < waveform.length; i++) frames[i] = waveform[i] ? Math.pow(10, ((waveform[i] / 255) * 50 - 50) / 20) : 0;
    return fromFrames(frames);
  }

  /** Höhen 0…1 für die Anzeige; ohne brauchbare Wellenform flach. */
  function forDisplay(waveform) {
    if (!waveform || !waveform.length || allZero(waveform)) return new Float32Array(BARS);
    const bytes = waveform.length === LEGACY_BARS ? fromLegacy(waveform) : waveform;
    return Float32Array.from(bytes, (v) => v / 255);
  }

  /** Auf count Balken: beim Verkleinern gewichtet mitteln, beim Vergrößern interpolieren. */
  function resample(levels, count) {
    const n = levels.length;
    const out = new Float32Array(Math.max(0, count));
    if (count <= 0 || !n) return out;
    if (n === count) return Float32Array.from(levels);
    for (let j = 0; j < count; j++) {
      const a = (j * n) / count;
      const b = ((j + 1) * n) / count;
      if (b - a <= 1) {
        const p = clamp(((j + 0.5) * n) / count - 0.5, 0, n - 1);
        const lo = Math.floor(p);
        const hi = Math.min(lo + 1, n - 1);
        out[j] = levels[lo] + (levels[hi] - levels[lo]) * (p - lo);
      } else {
        let total = 0;
        let weight = 0;
        for (let i = Math.floor(a); i < b && i < n; i++) {
          const w = Math.min(b, i + 1) - Math.max(a, i);
          total += levels[i] * w;
          weight += w;
        }
        out[j] = total / weight;
      }
    }
    return out;
  }

  /** Pegel während der Aufnahme: Spitze 0…1 → Höhe 0…1 (−56…−2 dBFS, gespreizt, damit laute Silben nicht alle anschlagen). */
  function liveLevel(peak) {
    if (!(peak > 0)) return 0;
    const x = clamp((20 * Math.log10(peak) - LIVE_FLOOR_DB) / (LIVE_TOP_DB - LIVE_FLOOR_DB), 0, 1);
    return Math.pow(x, LIVE_CURVE);
  }

  /** Spitzen je 50-ms-Fenster aus dekodierten Kanälen (Float32Array je Kanal); ein halbes Fenster am Ende zählt. */
  function framesFromChannels(channels, sampleRate) {
    const length = channels.length ? channels[0].length : 0;
    const per = Math.max(1, Math.floor((sampleRate * FRAME_MS) / 1000));
    const count = Math.floor(length / per) + (length % per && (length % per) * 2 >= per ? 1 : 0);
    const out = new Float32Array(count);
    for (let f = 0; f < count; f++) {
      const end = Math.min(length, (f + 1) * per);
      let peak = 0;
      for (const data of channels) {
        for (let i = f * per; i < end; i++) {
          const a = Math.abs(data[i]);
          if (a > peak) peak = a;
        }
      }
      out[f] = peak;
    }
    return out;
  }

  /**
   * Wellenform aus einer Tondatei (Opus in Ogg oder WebM) mit WebAudio – nur in der Oberfläche.
   * Liefert null, wenn sie sich nicht dekodieren lässt.
   */
  async function analyzeAudio(buffer) {
    const Ctx = globalThis.OfflineAudioContext;
    if (!Ctx) return null;
    try {
      const audio = await new Ctx(1, 1, 48000).decodeAudioData(buffer);
      const channels = [];
      for (let c = 0; c < audio.numberOfChannels; c++) channels.push(audio.getChannelData(c));
      const frames = framesFromChannels(channels, audio.sampleRate);
      return frames.length ? fromFrames(frames) : null;
    } catch {
      return null;
    }
  }

  function toBase64(bytes) {
    let s = '';
    for (const b of bytes) s += String.fromCharCode(b);
    return btoa(s);
  }

  function fromBase64(b64) {
    try {
      return b64 ? Uint8Array.from(atob(b64), (c) => c.charCodeAt(0)) : null;
    } catch {
      return null;
    }
  }

  return {
    BARS,
    FRAME_MS,
    LEGACY_BARS,
    fromFrames,
    needsAnalysis,
    fromLegacy,
    forDisplay,
    resample,
    liveLevel,
    framesFromChannels,
    analyzeAudio,
    toBase64,
    fromBase64,
  };
});


// ---- src/renderer/voicelimits.js ----
'use strict';

/*
 * Wie lang eine Sprachnachricht vom Computer sein darf – wie VoiceLimits.kt in der App. Lange gehen vom
 * Handy wie Videos als Datei, Schluss ist nach 30 Minuten (Schutz vor Versehen). In anonymen Gruppen gibt
 * es keine Dateien (die Blöcke liefen über Verbindungen mit der echten Identität): Dort bleibt es bei dem,
 * was in einen Umschlag passt – 3 Minuten. Dafür nimmt der Computer dort mit festen 16 statt 24 kbit/s auf
 * (wie die App); mit 24 kbit/s passten nur gut 2 Minuten. 15 Sekunden vor dem Ende kommt ein Hinweis.
 *
 * Läuft in der Oberfläche (window.MeshVoiceLimits) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshVoiceLimits = api;
})(globalThis, () => {
  /** Obergrenze einer Aufnahme (VoiceLimits.MAX_MS). */
  const MAX_MS = 30 * 60 * 1000;
  /** Ohne Dateien (anonyme Gruppen): was sicher in einen Umschlag passt (VoiceLimits.INLINE_MS). */
  const INLINE_MS = 3 * 60 * 1000;
  /** So lange vor dem Ende kommt der Hinweis (VoiceLimits.WARN_BEFORE_MS). */
  const WARN_BEFORE_MS = 15000;
  /**
   * Größte Tondatei, die das Handy annimmt (VoiceLimits.MAX_FILE_BYTES), mit etwas Luft: WebM braucht je
   * Paket ein paar Bytes mehr als das Ogg, in das das Handy umpackt – so bleibt das Ogg sicher darunter.
   */
  const MAX_BYTES = 6 * 1024 * 1024 - 64 * 1024;
  const BITRATE = 24000;
  /** Wie die App: 16 kbit/s, fest – 3 Minuten ergeben so immer ~360 KB Ton (VoiceLimits.INLINE_FILE_BYTES 380 KB). */
  const INLINE_BITRATE = 16000;

  /**
   * Grenzen einer Aufnahme in einem Chat; anonymous = als Pseudonym in einer anonymen Gruppe. bytes ist
   * dort null: Bei fester Bitrate begrenzt schon die Dauer die Größe (das WebM ist größer als der Ton darin).
   */
  function forChat(anonymous) {
    return anonymous
      ? { ms: INLINE_MS, bytes: null, bitrate: INLINE_BITRATE, mode: 'constant', warnBefore: WARN_BEFORE_MS }
      : { ms: MAX_MS, bytes: MAX_BYTES, bitrate: BITRATE, mode: 'variable', warnBefore: WARN_BEFORE_MS };
  }

  /** Zeit für den Hinweis kurz vor dem Ende? Dann die Restsekunden (mindestens 1), sonst 0. */
  function warning(elapsedMs, limit) {
    if (elapsedMs < limit.ms - limit.warnBefore || elapsedMs >= limit.ms) return 0;
    return Math.max(1, Math.ceil((limit.ms - elapsedMs) / 1000));
  }

  /** Ist Schluss – Höchstdauer oder (wo begrenzt) Höchstgröße erreicht? */
  function reached(elapsedMs, bytes, limit) {
    return elapsedMs >= limit.ms || (limit.bytes != null && bytes >= limit.bytes);
  }

  return { MAX_MS, INLINE_MS, WARN_BEFORE_MS, MAX_BYTES, BITRATE, INLINE_BITRATE, forChat, warning, reached };
});


// ---- src/renderer/dayfloat.js ----
'use strict';

/*
 * Schwebendes Datum beim Scrollen durch den Verlauf (wie bei Element X und FloatingDate.kt in der App): oben
 * mittig eine Pille mit dem Tag der obersten sichtbaren Nachricht. Hier die reine Regel, welcher Tag – oder ob
 * gar keiner, weil der Datumstrenner schon dort steht.
 *
 * Läuft in der Oberfläche (window.MeshDayFloat) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshDayFloat = api;
})(globalThis, () => {
  /** So lange bleibt die Pille nach dem Scrollen stehen, dann blendet sie aus. */
  const LINGER_MS = 1200;
  /** Nach Mausrad, Taste oder Berührung zählt Scrollen so lange als vom Nutzer (sanftes Scrollen läuft nach). */
  const INTENT_MS = 500;

  /**
   * Zeitpunkt des Tages, den die Pille zeigt – der obersten sichtbaren Nachricht –, oder null, wenn sie weg
   * bleibt: Es ist nichts zu sehen, der Datumstrenner dieses Tages steht schon oben (auch unter einem Eintrag
   * ohne Tag wie „Ältere Nachrichten werden geladen …“), oder ein Trenner reicht in den Streifen band unter dem
   * oberen Rand – dort läge die Pille halb über ihm.
   *
   * items: Einträge der Liste mit { top, height, time, separator } – top in Pixeln vom oberen Rand der Liste
   * (negativ: oben angeschnitten), time null bei Einträgen ohne Tag; viewport: Höhe der Liste.
   */
  function pick(items, viewport, band) {
    const visible = items.filter((it) => it.top + it.height > 0 && it.top < viewport).sort((a, b) => a.top - b.top);
    const first = visible.find((it) => it.time != null);
    if (!first || first.separator) return null;
    if (visible.some((it) => it.separator && it.top < band)) return null;
    return first.time;
  }

  return { LINGER_MS, INTENT_MS, pick };
});


// ---- src/renderer/media.js ----
'use strict';
/* global api, S, h, setChildren, icon, t, toast, errorText, closeFloating, KIND, loadMedia, bytes, duration, renderComposer, renderMessages, fmtTime, senderOf, overlayRoot, MeshVoiceWave,
   videoTransfer, viewerVideo, leaveViewerVideo, toggleViewerVideo, videoEscape, MeshVoiceLimits, currentChat, MeshMusicInfo */

/*
 * Medien am Computer: Fotos, Videos und Dateien senden (Auswahl, Ziehen & Ablegen, Einfügen aus der
 * Zwischenablage), Sprachnachrichten aufnehmen, Dateien vom Handy öffnen und speichern, Bilder
 * kopieren und die Vollbildansicht. Übertragen wird im Hauptprozess (src/main/files.js).
 */

const QUALITIES = ['low', 'medium', 'high', 'original'];
const MAX_ATTACH = 30;

const isImage = (mime) => /^image\/(jpeg|png|gif|webp|bmp|avif|heic|heif)$/.test(mime || '');
const isVideo = (mime) => /^video\//.test(mime || '');

/** Anhang vor dem Senden: lokale Datei (token) oder Bytes (z. B. Bild aus der Zwischenablage). */
function attachment(file, asDocument = false) {
  const as = asDocument ? 'file' : isImage(file.mime) ? 'image' : isVideo(file.mime) ? 'video' : 'file';
  return { ...file, as, caption: '' };
}

/** Dateien aus einem Drop- oder Einfügen-Ereignis: mit Pfad über den Hauptprozess, sonst als Bytes. */
async function fromFileList(list) {
  const withPath = [];
  const out = [];
  for (const f of Array.from(list || []).slice(0, MAX_ATTACH)) {
    const p = api.pathOf(f);
    if (p) {
      withPath.push(p);
    } else {
      const data = new Uint8Array(await f.arrayBuffer());
      const name = f.name || `${t('pasted_image')}.${(f.type.split('/')[1] || 'png').replace('jpeg', 'jpg')}`;
      out.push({ bytes: data, name, size: data.length, mime: f.type || 'application/octet-stream', url: URL.createObjectURL(f) });
    }
  }
  if (withPath.length) out.unshift(...(await api.registerPaths(withPath)));
  return out;
}

/** Einfügen (Strg+V) im Eingabefeld: Bilder und kopierte Dateien werden zu Anhängen. */
async function onPaste(e) {
  if (!S.open || !S.app.connected) return;
  const items = e.clipboardData?.files;
  if (items && items.length) {
    e.preventDefault();
    const files = await fromFileList(items);
    if (files.length) openSendDialog(files.map((f) => attachment(f)));
    return;
  }
  // Im Dateimanager kopierte Dateien liefert Chromium nicht immer mit – dann selbst nachsehen.
  if (e.clipboardData?.getData('text/plain')) return;
  e.preventDefault();
  try {
    const clip = await api.clipboardFiles();
    if (clip.files?.length) {
      openSendDialog(clip.files.map((f) => attachment(f)));
    } else if (clip.image) {
      const data = new Uint8Array(clip.image);
      const blob = new Blob([data], { type: 'image/png' });
      openSendDialog([attachment({ bytes: data, name: `${t('pasted_image')}.png`, size: data.length, mime: 'image/png', url: URL.createObjectURL(blob) })]);
    }
  } catch (err) {
    toast(errorText(err));
  }
}

/** Ziehen & Ablegen auf das Gespräch. */
function wireDrop(el) {
  let depth = 0;
  const hint = () => el.querySelector('.drop-hint');
  el.addEventListener('dragenter', (e) => {
    if (!S.open || !S.app.connected || !e.dataTransfer?.types?.includes('Files')) return;
    e.preventDefault();
    if (depth++ === 0 && !hint()) el.append(h('div', { class: 'drop-hint' }, h('div', {}, icon('attach'), t('drop_here'))));
  });
  el.addEventListener('dragover', (e) => {
    if (e.dataTransfer?.types?.includes('Files')) e.preventDefault();
  });
  el.addEventListener('dragleave', () => {
    if (--depth <= 0) {
      depth = 0;
      hint()?.remove();
    }
  });
  el.addEventListener('drop', async (e) => {
    depth = 0;
    hint()?.remove();
    if (!S.open || !e.dataTransfer?.files?.length) return;
    e.preventDefault();
    try {
      const files = await fromFileList(e.dataTransfer.files);
      if (files.length) openSendDialog(files.map((f) => attachment(f)));
    } catch (err) {
      toast(errorText(err));
    }
  });
}

async function pickAndSend(asDocument) {
  closeFloating();
  try {
    const files = await api.pickFiles({ media: !asDocument });
    if (files.length) openSendDialog(files.map((f) => attachment(f, asDocument)));
  } catch (err) {
    toast(errorText(err));
  }
}

function previewEl(item, big = false) {
  if (item.as === 'image' && item.url) return h('img', { src: item.url, alt: '', draggable: 'false' });
  if (item.as === 'video' && item.url) {
    const v = h('video', { src: item.url, muted: true, preload: 'metadata' });
    if (big) v.controls = true;
    return v;
  }
  const ext = (item.name.split('.').pop() || '').slice(0, 4).toUpperCase();
  // Tondatei: gleich anhören, die Dauer zeigt der Spieler.
  const audio = big && item.url && MeshMusicInfo.isAudio(item.mime, item.name) ? h('audio', { class: 'sd-audio', src: item.url, controls: true, preload: 'metadata' }) : null;
  return h(
    'div',
    { class: 'doc-preview' },
    h('div', { class: 'file-icon big' }, ext || t('file')),
    big ? h('div', { class: 'a-name' }, item.name) : null,
    big ? h('div', { class: 'a-sub' }, bytes(item.size || 0)) : null,
    audio,
  );
}

/**
 * Vorschau vor dem Senden wie bei WhatsApp: großes Bild, Bildunterschrift je Teil, Leiste mit allen
 * Teilen (hinzufügen, entfernen) und Qualität wie in der App. Mehrere Fotos/Videos werden ein Album.
 */
function openSendDialog(initial) {
  const chat = S.open;
  if (!chat) return;
  closeFloating();
  document.querySelector('.send-dialog')?.remove();
  const items = initial.slice(0, MAX_ATTACH);
  let index = 0;
  let quality = S.quality || 'medium';
  const replyTo = S.replyTo?.id || null;

  const stage = h('div', { class: 'sd-stage' });
  const caption = h('input', {
    class: 'sd-caption',
    type: 'text',
    placeholder: t('add_caption'),
    maxlength: '4000',
    oninput: (e) => {
      items[index].caption = e.target.value;
    },
    onkeydown: (e) => {
      if (e.key === 'Enter' && !e.isComposing) {
        e.preventDefault();
        submit();
      }
    },
  });
  const strip = h('div', { class: 'sd-strip' });
  const qualityRow = h('div', { class: 'sd-quality' });
  const sendBtn = h('button', { class: 'send', title: t('send'), onclick: () => submit() }, icon('send'));
  const counter = h('span', { class: 'sd-count' });
  const overlay = h(
    'div',
    { class: 'send-dialog', role: 'dialog' },
    h('div', { class: 'sd-head' }, h('button', { class: 'icon-btn', title: t('cancel'), onclick: () => close() }, icon('close')), h('span', { class: 'sd-title' }, currentTitle())),
    stage,
    h('div', { class: 'sd-bottom' }, caption, qualityRow, h('div', { class: 'sd-row' }, strip, h('div', { class: 'sd-send' }, counter, sendBtn))),
  );

  function currentTitle() {
    return S.chats.find((c) => c.id === chat)?.title || '';
  }

  function close() {
    overlay.remove();
    document.removeEventListener('keydown', onKey, true);
  }

  function onKey(e) {
    if (e.key === 'Escape') {
      e.stopPropagation();
      close();
    }
  }

  function render() {
    if (!items.length) return close();
    index = Math.min(index, items.length - 1);
    const item = items[index];
    stage.replaceChildren(previewEl(item, true));
    caption.value = item.caption || '';
    counter.textContent = items.length > 1 ? String(items.length) : '';
    const visual = items.some((it) => it.as !== 'file');
    qualityRow.replaceChildren(
      ...(visual
        ? [
            h('span', {}, t('quality')),
            ...QUALITIES.map((q) =>
              h('button', { class: q === quality ? 'on' : '', onclick: () => { quality = q; S.quality = q; render(); } }, t(`quality_${q}`)),
            ),
          ]
        : []),
    );
    // Bei voller Auswahl ohne „+“ – setChildren lässt den leeren Platz weg (replaceChildren machte daraus „null“).
    setChildren(
      strip,
      ...items.map((it, i) =>
        h(
          'div',
          { class: `sd-thumb${i === index ? ' on' : ''}`, onclick: () => { index = i; render(); } },
          previewEl(it),
          h('button', { class: 'sd-remove', title: t('remove'), onclick: (e) => { e.stopPropagation(); items.splice(i, 1); render(); } }, icon('close')),
        ),
      ),
      items.length < MAX_ATTACH
        ? h('button', { class: 'sd-add', title: t('add_more'), onclick: () => addMore() }, icon('add'))
        : null,
    );
    caption.focus();
  }

  async function addMore() {
    try {
      const files = await api.pickFiles({ media: items.every((it) => it.as !== 'file') });
      for (const f of files) if (items.length < MAX_ATTACH) items.push(attachment(f, items.every((it) => it.as === 'file')));
      index = items.length - 1;
      render();
    } catch (err) {
      toast(errorText(err));
    }
  }

  async function submit() {
    if (!items.length) return;
    const list = items.map((it) => ({ token: it.token, bytes: it.bytes, name: it.name, size: it.size, mime: it.mime, as: it.as, caption: (it.caption || '').trim() }));
    close();
    if (S.replyTo?.id === replyTo) S.replyTo = null;
    renderComposer();
    setSending(chat, { label: t('uploading'), progress: 0 });
    try {
      await api.sendMedia({ chat, items: list, quality, replyTo });
    } catch (err) {
      setSending(chat, null);
      toast(t('send_failed', { error: errorText(err) }));
    }
  }

  document.addEventListener('keydown', onKey, true);
  overlayRoot().append(overlay);
  render();
}

// ------------------------------------------------------------------ Fortschritt beim Senden

/** Karte über der Eingabe wie in der App: was gerade gesendet wird, mit Fortschritt. */
function setSending(chat, value) {
  if (value) S.sending.set(chat, { ...S.sending.get(chat), ...value });
  else S.sending.delete(chat);
  if (chat === S.open) renderSendingCard();
}

function renderSendingCard() {
  const box = document.getElementById('sending-card');
  if (!box) return;
  const s = S.open && S.sending.get(S.open);
  if (!s) {
    box.replaceChildren();
    box.hidden = true;
    return;
  }
  box.hidden = false;
  const pct = Math.round((s.progress || 0) * 100);
  box.replaceChildren(
    h('div', { class: 'sc-text' }, h('span', {}, s.label || t('sending')), h('span', { class: 'sc-pct' }, `${pct} %`)),
    h('div', { class: 'wavy' }, h('i', { style: { width: `${pct}%` } })),
  );
}

function onTransfer(ev) {
  if (ev.kind === 'upload' && ev.chat) {
    if (ev.done) setSending(ev.chat, { label: t('preparing'), progress: 0 });
    else if (ev.total > 0) setSending(ev.chat, { label: t('uploading'), progress: ev.sent / ev.total });
    return;
  }
  if (ev.kind === 'download' && ev.ref) {
    const key = refKey(ev.ref);
    if (ev.done) S.downloads.delete(key);
    else S.downloads.set(key, ev.total > 0 ? ev.received / ev.total : 0);
    for (const el of document.querySelectorAll(`[data-dl="${CSS.escape(key)}"]`)) el.style.width = `${Math.round((S.downloads.get(key) || 0) * 100)}%`;
    for (const el of document.querySelectorAll(`[data-dl-wrap="${CSS.escape(key)}"]`)) el.hidden = !S.downloads.has(key);
    // Ladekreis und Ladeanzeige der Videos (video.js).
    videoTransfer(ev);
  }
}

/** Fortschritt und Ergebnis vom Handy (Umkodieren, Album …). */
function onSendProgress(m) {
  if (m.done) {
    setSending(m.chat, null);
    if (m.error) toast(t('send_failed', { error: m.error }));
    return;
  }
  setSending(m.chat, { label: m.label, progress: m.progress });
}

const refKey = (ref) => (ref.message ? `m:${ref.message}` : `s:${ref.story}`);

// ------------------------------------------------------------------ Dateien vom Handy

/** Laufende Übertragung zum Computer als Balken im Element. */
function downloadBar(ref) {
  const key = refKey(ref);
  return h('div', { class: 'dl-bar', 'data-dl-wrap': key, hidden: !S.downloads.has(key) }, h('i', { 'data-dl': key, style: { width: `${Math.round((S.downloads.get(key) || 0) * 100)}%` } }));
}

async function openMessageFile(m) {
  try {
    await api.openFile({ message: m.id }, m.file?.name || 'file');
  } catch (err) {
    toast(errorText(err));
  }
}

async function saveMessageFile(m) {
  try {
    // Foto bzw. Sprachnachricht (Ogg/Opus, auch Funksprüche): dieselben Bytes wie zum Anzeigen bzw. Abspielen, benannt wie
    // beim Speichern in der App (ChatRepository.saveMedia). Im Browser lädt saveBytes als Blob herunter.
    if (m.kind === KIND.IMAGE || m.kind === KIND.VOICE) {
      const data = await mediaBytes(m.id, { message: m.id });
      const name = m.kind === KIND.VOICE ? `MeshUp_Sprachnachricht_${stamp(m.time)}.ogg` : `MeshUp_${stamp(m.time)}.jpg`;
      const saved = await api.saveBytes(data, name);
      if (saved) toast(t('saved_to', { path: saved }));
      return;
    }
    const saved = await api.saveFile({ message: m.id }, m.file?.name || 'file');
    if (saved) toast(t('saved_to', { path: saved }));
  } catch (err) {
    toast(errorText(err));
  }
}

/** Datei liegt beim Empfänger noch nicht auf dem Handy: dort laden lassen. */
async function fetchToPhone(m) {
  try {
    await api.rpc('download', { message: m.id });
    toast(t('downloading_on_phone'));
  } catch (err) {
    toast(errorText(err));
  }
}

function stamp(time) {
  const d = new Date(time || Date.now());
  const p = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}_${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}`;
}

/** Bytes eines vom Handy geladenen Bildes (aus dem Zwischenspeicher der Oberfläche). */
async function mediaBytes(key, params) {
  await loadMedia(key, params);
  const blob = S.blobs.get(key);
  if (!blob) throw new Error(t('photo_unavailable'));
  return new Uint8Array(await blob.arrayBuffer());
}

async function copyImageMessage(m) {
  try {
    await api.copyImage(await mediaBytes(m.id, { message: m.id }));
    toast(t('image_copied'));
  } catch (err) {
    toast(errorText(err));
  }
}

// ------------------------------------------------------------------ Vollbild

/** Fotos und Videos des geöffneten Chats, chronologisch – zum Durchblättern. */
function galleryItems() {
  return S.msgs.filter((m) => !m.deleted && ((m.kind === KIND.IMAGE && m.image) || (m.kind === KIND.FILE && isVideo(m.file?.mime))));
}

/**
 * Vollbild zum Durchblättern; Videos spielen darin mit derselben Leiste wie in der Blase (video.js) –
 * kommt eins aus der Blase, läuft es an derselben Stelle weiter und beim Schließen dort weiter.
 */
function openViewer(messageId) {
  closeFloating();
  document.querySelector('.viewer')?.closeViewer?.();
  document.querySelector('.viewer')?.remove();
  let list = galleryItems();
  // Nur das angetippte Medium: Fehlt es in der Liste, lieber nichts öffnen als ein anderes (früher das erste des Chats).
  let index = list.findIndex((m) => m.id === messageId);
  if (index < 0) return;
  const body = h('div', { class: 'v-body' });
  const info = h('div', { class: 'v-info' });
  const tools = h('div', { class: 'v-tools' });
  const prev = h('button', { class: 'v-nav prev', title: t('previous'), onclick: (e) => { e.stopPropagation(); go(-1); } }, icon('left'));
  const next = h('button', { class: 'v-nav next', title: t('next'), onclick: (e) => { e.stopPropagation(); go(1); } }, icon('right'));
  const overlay = h('div', { class: 'viewer', onclick: (e) => { if (e.target === overlay || e.target === body) close(); } }, h('div', { class: 'v-head' }, info, tools), body, prev, next);

  function close() {
    leaveViewerVideo(true);
    overlay.remove();
    document.removeEventListener('keydown', onKey, true);
  }
  overlay.closeViewer = close;

  function onKey(e) {
    const onSeekBar = !!e.target.closest?.('.vp-seek');
    // Escape verlässt erst das echte Vollbild eines Videos, dann die Ansicht.
    if (e.key === 'Escape') {
      if (!videoEscape()) close();
    } else if ((e.key === 'ArrowLeft' || e.key === 'ArrowRight') && onSeekBar) {
      return; // auf der Leiste spulen die Pfeile
    } else if (e.key === 'ArrowLeft') {
      go(-1);
    } else if (e.key === 'ArrowRight') {
      go(1);
    } else if (!(e.key === ' ' && !e.target.closest?.('button') && toggleViewerVideo())) {
      return;
    }
    e.preventDefault();
    e.stopPropagation();
  }

  function go(d) {
    list = galleryItems();
    const at = list.findIndex((m) => m.id === current.id);
    const n = (at < 0 ? index : at) + d;
    if (n < 0 || n >= list.length) return;
    index = n;
    show();
  }

  let current = list[index];
  function show() {
    current = list[index];
    const m = current;
    // Weitergeblättert: ein Video von vorhin hält an (und geht zurück in seine Blase).
    leaveViewerVideo(false);
    prev.hidden = index === 0;
    next.hidden = index === list.length - 1;
    info.replaceChildren(h('b', {}, senderOf(m)), h('span', {}, fmtTime.format(m.time)));
    const save = h('button', { class: 'icon-btn', title: t('save_as'), onclick: () => saveMessageFile(m) }, icon('download'));
    const copy = m.kind === KIND.IMAGE ? h('button', { class: 'icon-btn', title: t('copy_image'), onclick: () => copyImageMessage(m) }, icon('copy')) : null;
    tools.replaceChildren(...[copy, save, h('button', { class: 'icon-btn', title: t('close'), onclick: close }, icon('close'))].filter(Boolean));
    if (m.kind === KIND.IMAGE) {
      const img = h('img', { alt: '' });
      body.replaceChildren(img);
      loadMedia(m.id, { message: m.id }).then((url) => { if (current === m) img.src = url; }).catch(() => body.replaceChildren(h('div', { class: 'v-msg' }, t('photo_unavailable'))));
    } else {
      body.replaceChildren(viewerVideo(m));
    }
  }

  document.addEventListener('keydown', onKey, true);
  overlayRoot().append(overlay);
  show();
}

// ------------------------------------------------------------------ Sprachnachrichten aufnehmen

/** So viele Live-Pegel hält die Anzeige vor (8 s; mehr passt nicht in die Leiste). */
const LIVE_LEVELS = 160;

/**
 * Aufnahme läuft: Leiste statt Eingabe mit Zeit, mitlaufender Wellenform, Abbrechen und Senden. Wie in der
 * App höchstens 30 Minuten, in anonymen Gruppen 3 (voicelimits.js) – 15 s vorher ein Hinweis, am Ende wird
 * gesendet.
 */
async function startRecording() {
  if (S.recording || !S.open) return;
  const chat = S.open;
  const limit = MeshVoiceLimits.forChat(!!currentChat()?.anonymous);
  let stream;
  try {
    // Ohne automatische Lautstärkeregelung, wie bei Anrufen: die Aufnahme bleibt so laut, wie gesprochen wird.
    stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: false } });
  } catch {
    toast(t('mic_denied'));
    return;
  }
  const ctx = new AudioContext();
  ctx.resume().catch(() => {});
  const analyser = ctx.createAnalyser();
  // Länger als ein Fenster von 50 ms (auch bei 96 kHz) – so entgeht der Spitze nichts.
  analyser.fftSize = 8192;
  ctx.createMediaStreamSource(stream).connect(analyser);
  const samples = new Float32Array(analyser.fftSize);
  const recorder = new MediaRecorder(stream, { mimeType: 'audio/webm;codecs=opus', audioBitsPerSecond: limit.bitrate, audioBitrateMode: limit.mode });
  const chunks = [];
  const started = performance.now();
  const rec = { chat, recorder, stream, ctx, started, limit, bytes: 0, warned: false, full: false, frames: [], live: [], liveAt: started, cancelled: false, replyTo: S.replyTo?.id || null };
  S.recording = rec;
  // Wie in der App: Die Gegenseite sieht „nimmt Sprachnachricht auf …“ (Signal läuft nach 6 s ab).
  const announce = () => api.rpc('typing', { chat, typing: true, recording: true }).catch(() => {});
  announce();
  rec.signal = setInterval(announce, 3000);
  recorder.ondataavailable = (e) => {
    if (!e.data.size) return;
    chunks.push(e.data);
    rec.bytes += e.data.size;
  };
  recorder.onstop = async () => {
    clearInterval(rec.timer);
    clearInterval(rec.signal);
    cancelAnimationFrame(rec.raf);
    api.rpc('typing', { chat, typing: false }).catch(() => {});
    stream.getTracks().forEach((tr) => tr.stop());
    ctx.close().catch(() => {});
    S.recording = null;
    renderComposer();
    if (rec.cancelled) return;
    const ms = Math.round(performance.now() - started);
    if (ms < 700) {
      toast(t('voice_too_short'));
      return;
    }
    const blob = new Blob(chunks, { type: 'audio/webm' });
    const data = new Uint8Array(await blob.arrayBuffer());
    setSending(chat, { label: t('sending_voice'), progress: 0.5 });
    try {
      // Wellenform aus der fertigen Aufnahme (genau wie in der App), sonst aus den Live-Pegeln.
      const wave = (await MeshVoiceWave.analyzeAudio(data.buffer.slice(0))) || MeshVoiceWave.fromFrames(rec.frames);
      await api.sendVoice({ chat, bytes: data, durationMs: Math.min(ms, limit.ms), waveform: MeshVoiceWave.toBase64(wave), replyTo: rec.replyTo });
      if (S.replyTo?.id === rec.replyTo) S.replyTo = null;
      renderComposer();
      if (rec.full) toast(t('voice_limit_sent'));
    } catch (err) {
      toast(t('send_failed', { error: errorText(err) }));
    } finally {
      setSending(chat, null);
    }
  };
  const perFrame = Math.min(samples.length, Math.round((ctx.sampleRate * MeshVoiceWave.FRAME_MS) / 1000));
  rec.timer = setInterval(() => {
    analyser.getFloatTimeDomainData(samples);
    // Spitze der letzten 50 ms.
    let peak = 0;
    for (let i = samples.length - perFrame; i < samples.length; i++) peak = Math.max(peak, Math.abs(samples[i]));
    rec.frames.push(peak);
    rec.live.push(MeshVoiceWave.liveLevel(peak));
    if (rec.live.length > LIVE_LEVELS) rec.live.shift();
    rec.liveAt = performance.now();
    const elapsed = performance.now() - started;
    const el = document.getElementById('rec-time');
    if (el) el.textContent = duration(elapsed);
    // Kurz vor dem Ende Bescheid sagen (wie die App), am Ende senden.
    const left = MeshVoiceLimits.warning(elapsed, limit);
    if (left && !rec.warned) {
      rec.warned = true;
      toast(t('voice_near_limit', { seconds: left, max: duration(limit.ms) }));
    }
    if (!rec.full && MeshVoiceLimits.reached(elapsed, rec.bytes, limit) && recorder.state !== 'inactive') {
      rec.full = true;
      recorder.stop();
    }
  }, MeshVoiceWave.FRAME_MS);
  const draw = () => {
    drawLiveWave(rec);
    rec.raf = requestAnimationFrame(draw);
  };
  rec.raf = requestAnimationFrame(draw);
  recorder.start(250);
  renderComposer();
}

/**
 * Mitlaufende Wellenform wie in der App: neuester Pegel rechts, zwischen zwei Messungen gleitet alles
 * weich nach links, ältere Balken blenden links aus.
 */
function drawLiveWave(rec) {
  const canvas = document.getElementById('rec-wave');
  if (!canvas) return;
  const dpr = window.devicePixelRatio || 1;
  const width = canvas.clientWidth;
  const height = canvas.clientHeight;
  if (!width || !height) return;
  if (canvas.width !== Math.round(width * dpr) || canvas.height !== Math.round(height * dpr)) {
    canvas.width = Math.round(width * dpr);
    canvas.height = Math.round(height * dpr);
  }
  const g = canvas.getContext('2d');
  g.setTransform(dpr, 0, 0, dpr, 0, 0);
  g.clearRect(0, 0, width, height);
  const color = getComputedStyle(canvas).color;
  const bar = 3;
  const slot = bar + 2;
  const shift = Math.min(1, (performance.now() - rec.liveAt) / MeshVoiceWave.FRAME_MS);
  const fade = width * 0.22;
  g.fillStyle = color;
  for (let k = 0; k < rec.live.length; k++) {
    const x = width - bar - (k + shift) * slot;
    if (x < -bar) break;
    const grow = k === 0 ? 0.45 + 0.55 * Math.min(1, shift * 3) : 1;
    const hgt = Math.max(bar, rec.live[rec.live.length - 1 - k] * height * grow);
    g.globalAlpha = x < fade ? Math.max(0, x / fade) * 0.85 + 0.15 : 1;
    g.beginPath();
    g.roundRect(x, (height - hgt) / 2, bar, hgt, bar / 2);
    g.fill();
  }
  g.globalAlpha = 1;
}

function stopRecording(cancel) {
  const rec = S.recording;
  if (!rec) return;
  rec.cancelled = !!cancel;
  if (rec.recorder.state !== 'inactive') rec.recorder.stop();
}

function recordingBar() {
  return h(
    'div',
    { class: 'compose-row recording' },
    h('button', { class: 'icon-btn', title: t('cancel'), onclick: () => stopRecording(true) }, icon('delete')),
    h('div', { class: 'rec-box' }, h('span', { class: 'rec-dot' }), h('span', { id: 'rec-time' }, '0:00'), h('canvas', { id: 'rec-wave', class: 'rec-wave' })),
    h('button', { class: 'send', title: t('send'), onclick: () => stopRecording(false) }, icon('send')),
  );
}


// ---- src/renderer/videostate.js ----
'use strict';

/*
 * Rechenteil der Videos im Chat (video.js), ohne DOM: Zeitanzeige, Spulen mit Maus und Tastatur,
 * gepufferter Teil, wie viel einer Blase noch zu sehen ist (Scrollen hält an), ob ein Video Ton hat
 * und wann es wie ein GIF stumm in Schleife läuft.
 *
 * Läuft in der Oberfläche (window.MeshVideoState) und unter Node (test/videostate.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshVideoState = api;
})(globalThis, () => {
  /** Bis zu dieser Länge laufen Videos ohne Ton wie GIFs: stumm, in Schleife, von selbst. */
  const GIF_MAX_MS = 30000;
  /** GIF-artige laufen beim Sichtbarwerden nur von selbst, wenn sie höchstens so groß sind. */
  const GIF_AUTO_MAX_BYTES = 8 * 1024 * 1024;
  /** Spulen mit den Pfeiltasten. */
  const SEEK_STEP_S = 5;
  /** Weniger sichtbar (Anteil), und das Video hält an; GIFs laufen ab RESUME_SHARE weiter. */
  const PAUSE_SHARE = 0.25;
  const RESUME_SHARE = 0.5;
  /** Ab so viel Wiedergabe sagen Chromiums Zähler verlässlich, ob Ton dabei ist. */
  const AUDIO_PROBE_S = 0.6;

  const clamp = (v, lo, hi) => (v < lo ? lo : v > hi ? hi : v);
  const pad = (n) => String(n).padStart(2, '0');

  /** Sekunden → „0:07“, ab einer Stunde „1:02:07“ (total bestimmt die Form, damit nichts springt). */
  function clock(seconds, total = seconds) {
    const s = Math.floor(Number.isFinite(seconds) && seconds > 0 ? seconds : 0);
    const long = s >= 3600 || (Number.isFinite(total) && total >= 3600);
    if (long) return `${Math.floor(s / 3600)}:${pad(Math.floor((s % 3600) / 60))}:${pad(s % 60)}`;
    return `${Math.floor(s / 60)}:${pad(s % 60)}`;
  }

  /** Länge in Sekunden: vom Video, solange es die noch nicht kennt aus der Nachricht (ms). */
  function lengthOf(elementDuration, ms) {
    return Number.isFinite(elementDuration) && elementDuration > 0 ? elementDuration : Math.max(0, Number(ms) || 0) / 1000;
  }

  /** Stelle (0…1) unter dem Zeiger auf einer Leiste von left bis left + width. */
  function fraction(clientX, left, width) {
    return width > 0 ? clamp((clientX - left) / width, 0, 1) : 0;
  }

  /** Neue Position nach Spulen um delta Sekunden, innerhalb des Videos. */
  function seekBy(time, delta, total) {
    return clamp((Number(time) || 0) + delta, 0, Math.max(0, total || 0));
  }

  /** Ende des gepufferten Bereichs ([[start, end], …]), in dem time liegt – sonst time selbst. */
  function bufferedEnd(ranges, time) {
    for (const [start, end] of ranges) if (time >= start - 0.25 && time <= end) return end;
    return time;
  }

  /**
   * Taste bei fokussiertem Video → Aktion: Leertaste/K spielt bzw. hält an, ←/→ spulen 5 s, Pos1/Ende
   * an Anfang/Ende, M schaltet den Ton, F Vollbild. null = nicht unsere Taste.
   */
  function keyAction(key) {
    switch (key) {
      case ' ':
      case 'k':
      case 'K':
        return { type: 'toggle' };
      case 'ArrowLeft':
        return { type: 'seek', by: -SEEK_STEP_S };
      case 'ArrowRight':
        return { type: 'seek', by: SEEK_STEP_S };
      case 'Home':
        return { type: 'to', at: 0 };
      case 'End':
        return { type: 'to', at: 1 };
      case 'm':
      case 'M':
        return { type: 'mute' };
      case 'f':
      case 'F':
        return { type: 'full' };
      default:
        return null;
    }
  }

  /**
   * Sichtbarer Anteil einer Blase im Gesprächsbereich (aus dem IntersectionObserver). Hohe Videos
   * zählen gegen die Höhe des Bereichs – sonst wären sie nie „ganz“ zu sehen.
   */
  function visibleShare(visibleHeight, elementHeight, rootHeight) {
    const full = Math.min(elementHeight, rootHeight > 0 ? rootHeight : elementHeight);
    return full > 0 ? clamp(visibleHeight / full, 0, 1) : 0;
  }

  /**
   * Hat das Video Ton? Chromium zählt dekodierte Bytes je Spur; aussagekräftig erst, wenn schon Bild
   * dekodiert und etwas gespielt wurde (und nicht stumm geschaltet). true/false, null = noch unklar.
   */
  function hasAudio({ audioBytes, videoBytes, time, muted = false }) {
    if (audioBytes > 0) return true;
    if (muted || audioBytes === undefined || !(videoBytes > 0) || !(time >= AUDIO_PROBE_S)) return null;
    return false;
  }

  /** Läuft wie ein GIF? Kurz und ohne Ton (audio: true/false/null), oder vom Handy so markiert. */
  function gifLike(ms, audio, flagged = false) {
    if (flagged) return true;
    return audio === false && ms > 0 && ms <= GIF_MAX_MS;
  }

  /** Strichversatz des Ladekreises (Umfang c) für Fortschritt p (0…1). */
  function ringOffset(p, c) {
    return c * (1 - clamp(Number(p) || 0, 0, 1));
  }

  return {
    GIF_MAX_MS,
    GIF_AUTO_MAX_BYTES,
    SEEK_STEP_S,
    PAUSE_SHARE,
    RESUME_SHARE,
    clock,
    lengthOf,
    fraction,
    seekBy,
    bufferedEnd,
    keyAction,
    visibleShare,
    hasAudio,
    gifLike,
    ringOffset,
  };
});


// ---- src/renderer/video.js ----
'use strict';
/* global api, S, h, icon, t, errorText, bytes, duration, loadMedia, openViewer, openMessageFile, phoneProgress, MeshVideoState, pauseMusic */

/*
 * Videos im Chat wie bei Telegram am Computer: Vorschaubild mit Play-Knopf, Dauer und Größe; ein Klick
 * spielt das Video direkt in der Blase ab (das Seitenverhältnis der Blase bleibt) – mit eigener
 * schlanker Leiste: Play/Pause, Fortschritt zum Spulen, Zeit, Ton, Vollbild. Vollbild übergibt den
 * laufenden Spieler an die Vollbildansicht (media.js), dort geht es an derselben Stelle weiter und
 * auf Wunsch ins echte Vollbild; beim Schließen kehrt er in die Blase zurück.
 *
 * Geladen wird im Hauptprozess (files.js, MediaStreams): Die Adresse spielt ab, sobald die ersten
 * Stücke vom Handy da sind, Spulen holt die Stelle vor; der Ring zeigt, wie weit die Datei ist, das ✕
 * bricht ab. Hat das Handy das Video selbst noch nicht, lädt es es und der Computer wartet darauf.
 *
 * Es läuft immer nur ein Video mit Ton (auch Sprachnachrichten halten an); was aus dem Bild scrollt,
 * hält an. Kurze Videos ohne Ton laufen wie GIFs stumm in Schleife – ob Ton dabei ist, merkt sich die
 * Oberfläche beim ersten Abspielen; danach starten sie von selbst, wenn sie ins Bild kommen.
 *
 * Neu gezeichnete Nachrichtenlisten (renderMessages) bekommen über videoBox() den laufenden Spieler
 * zurück statt eines neuen Vorschaubilds – im selben Durchgang umgehängt, spielt er einfach weiter.
 */

const VS = MeshVideoState;
/** Umfang des Ladekreises (r = 21 im viewBox 48). */
const RING_C = 2 * Math.PI * 21;
/** So lange bleibt die Leiste nach der letzten Mausbewegung stehen, während das Video läuft. */
const UI_HIDE_MS = 2500;
const AUDIO_STORE = 'videoaudio:';

/**
 * Spieler je Nachricht (in der Blase oder in der Vollbildansicht); viewer: der in der Vollbildansicht;
 * declined: abgebrochene – die starten auch als GIF nicht mehr von selbst.
 */
const VP = { players: new Map(), viewer: null, declined: new Set(), observer: null, root: null, frame: 0, fullscreenLeft: 0 };

/** Seitenverhältnis der Blase wie bei Fotos: aus dem Vorschaubild, in Grenzen, sonst 16:9. */
function videoRatio(f) {
  return f?.w > 0 && f?.h > 0 ? Math.min(1.9, Math.max(0.6, f.w / f.h)) : 16 / 9;
}

/** Ob das Video Ton hat: hier schon festgestellt, vom Handy gemeldet (file.audio) oder null. */
function knownAudio(m) {
  try {
    const v = localStorage.getItem(AUDIO_STORE + m.id);
    if (v === '1' || v === '0') return v === '1';
  } catch {
    // gesperrt – dann eben nicht gemerkt
  }
  return typeof m.file?.audio === 'boolean' ? m.file.audio : null;
}

function rememberAudio(id, audio) {
  try {
    localStorage.setItem(AUDIO_STORE + id, audio ? '1' : '0');
  } catch {
    // voll oder gesperrt
  }
}

const isGifVideo = (m, audio = knownAudio(m)) => VS.gifLike(m.file?.ms || 0, audio, m.file?.gif === true);

function ringEl(extra = '') {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 48 48');
  svg.setAttribute('class', `vp-ring ${extra}`.trim());
  svg.setAttribute('aria-hidden', 'true');
  for (const name of ['track', 'arc']) {
    const c = document.createElementNS(ns, 'circle');
    c.setAttribute('cx', '24');
    c.setAttribute('cy', '24');
    c.setAttribute('r', '21');
    c.setAttribute('class', name);
    svg.append(c);
  }
  return svg;
}

function setRing(svg, p) {
  if (!svg) return;
  svg.classList.toggle('indeterminate', !(p > 0));
  svg.querySelector('.arc').style.strokeDashoffset = String(VS.ringOffset(p > 0 ? p : 0.25, RING_C));
}

/** „0:08 · 1,2 MB“ bzw. „GIF · 1,2 MB“ unten links auf dem Vorschaubild. */
function idleMeta(m) {
  const f = m.file || {};
  const length = isGifVideo(m) ? t('gif') : f.ms ? duration(f.ms) : '';
  return [length, f.size ? bytes(f.size) : ''].filter(Boolean).join(' · ');
}

// ------------------------------------------------------------------ Blase

/** Video in der Blase: der Spieler, der dort gerade läuft, oder ein Vorschaubild. */
function videoBox(m) {
  const p = VP.players.get(m.id);
  if (p && p.place === 'bubble' && !p.dead) {
    p.m = m;
    observeBox(p.box);
    syncPlayer(p);
    return p.box;
  }
  return idleBox(m);
}

/** Vorschaubild mit Play-Knopf, Dauer und Größe; ein Klick spielt in der Blase ab. */
function idleBox(m) {
  const f = m.file || {};
  const pct = Math.round(phoneProgress(f) * 100);
  const img = h('img', { class: 'vp-thumb', alt: '' });
  const badge = f.complete ? icon('play') : f.wanted ? h('span', { class: 'pct' }, `${pct}%`) : icon('download');
  const box = h(
    'div',
    {
      class: 'image video',
      'data-vid': m.id,
      title: f.complete ? t('video_play') : f.wanted ? t('phone_loading', { pct }) : t('video_load_play'),
    },
    img,
    h('div', { class: 'play-badge' }, badge),
    h('div', { class: 'video-meta' }, icon('video'), h('span', {}, idleMeta(m))),
  );
  box.style.setProperty('--ratio', String(videoRatio(f)));
  box.onclick = (e) => {
    e.stopPropagation();
    startPlayer(createPlayer(m, box, 'bubble'));
  };
  if (f.thumb) loadMedia(`${m.id}#thumb`, { message: m.id, thumb: true }).then((url) => { img.src = url; }).catch(() => {});
  observeBox(box);
  return box;
}

/** Aus dem Vorschaubild wird ein Spieler: Video, Mitte (Play/Ladekreis), Leiste, Ladeanzeige, Fehler. */
function createPlayer(m, box, place) {
  const video = h('video', { playsinline: true, preload: 'auto', disablepictureinpicture: true, disableremoteplayback: true });
  const fill = h('i', { class: 'vp-done' });
  const buffered = h('i', { class: 'vp-buf' });
  const seek = h(
    'div',
    { class: 'vp-seek', role: 'slider', tabindex: '0', 'aria-label': t('video_seek'), 'aria-valuemin': '0', 'aria-valuemax': '100', 'aria-valuenow': '0' },
    h('div', { class: 'vp-track' }, buffered, fill),
    h('span', { class: 'vp-knob' }),
  );
  const p = {
    id: m.id,
    m,
    box,
    video,
    place,
    seek,
    state: 'idle',
    ref: { message: m.id },
    name: m.file?.name || 'video.mp4',
    audio: knownAudio(m),
    size: m.file?.size || 0,
    received: 0,
    downloading: false,
    wantPlay: false,
    modes: {},
  };
  p.gif = isGifVideo(m, p.audio);
  p.center = h('button', { class: 'vp-center', type: 'button' });
  p.play = h('button', { class: 'vp-btn vp-play', type: 'button' });
  p.mute = h('button', { class: 'vp-btn vp-mute', type: 'button' });
  p.full = h('button', { class: 'vp-btn vp-full', type: 'button' });
  p.time = h('span', { class: 'vp-time' });
  p.gifLabel = h('span', { class: 'vp-gif-label' }, t('gif'));
  p.dlRing = ringEl('mini');
  p.dlText = h('span', { class: 'vp-dl-text' });
  p.dl = h('div', { class: 'vp-dl', hidden: true }, p.dlRing, p.dlText, h('button', { class: 'vp-dl-cancel', type: 'button', title: t('video_cancel'), onclick: (e) => { e.stopPropagation(); cancelVideo(p); } }, icon('close')));
  p.errorText = h('span', {});
  p.error = h(
    'div',
    { class: 'vp-error', hidden: true },
    p.errorText,
    h(
      'div',
      { class: 'vp-error-btns' },
      h('button', { type: 'button', onclick: (e) => { e.stopPropagation(); startPlayer(p); } }, t('video_retry')),
      h('button', { type: 'button', onclick: (e) => { e.stopPropagation(); openMessageFile(p.m); } }, t('open')),
    ),
  );
  p.bar = h('div', { class: 'vp-bar' }, p.play, p.time, seek, p.gifLabel, p.mute, p.full);
  box.onclick = null;
  box.removeAttribute('title');
  box.querySelector('.play-badge')?.remove();
  box.classList.add('vp');
  box.tabIndex = 0;
  box.setAttribute('aria-label', t('video'));
  box.append(video, p.center, p.dl, p.bar, p.error);
  wirePlayer(p);
  VP.players.set(m.id, p);
  return p;
}

function wirePlayer(p) {
  const { video, box } = p;
  video.addEventListener('playing', () => {
    p.state = 'playing';
    p.buffering = false;
    syncPlayer(p);
    showUi(p);
    startLoop();
  });
  video.addEventListener('pause', () => {
    if (p.state !== 'error' && video.src) p.state = video.ended && !video.loop ? 'ended' : 'paused';
    syncPlayer(p);
  });
  video.addEventListener('ended', () => {
    if (video.loop) return;
    p.state = 'ended';
    syncPlayer(p);
  });
  video.addEventListener('waiting', () => {
    p.buffering = true;
    syncPlayer(p);
  });
  video.addEventListener('canplay', () => {
    p.buffering = false;
    syncPlayer(p);
  });
  video.addEventListener('loadedmetadata', () => {
    if (video.videoWidth > 0 && video.videoHeight > 0) box.style.setProperty('--vratio', String(video.videoWidth / video.videoHeight));
    paint(p);
  });
  video.addEventListener('loadeddata', () => box.classList.add('has-frame'));
  video.addEventListener('timeupdate', () => {
    detectAudio(p);
    if (video.paused) paint(p);
  });
  for (const ev of ['durationchange', 'progress', 'seeked']) video.addEventListener(ev, () => paint(p));
  video.addEventListener('volumechange', () => syncPlayer(p));
  video.addEventListener('error', () => {
    if (p.state !== 'idle' && !p.dead && video.getAttribute('src')) showError(p, t('video_failed'));
  });

  box.addEventListener('click', (e) => {
    if (e.target.closest('.vp-bar, .vp-dl, .vp-error')) return;
    e.stopPropagation();
    box.focus({ preventScroll: true });
    if (p.state !== 'loading') toggleVideo(p);
  });
  box.addEventListener('dblclick', (e) => {
    if (e.target.closest('.vp-bar, .vp-dl, .vp-error, .vp-center')) return;
    e.stopPropagation();
    fullscreenVideo(p);
  });
  box.addEventListener('keydown', (e) => onVideoKey(p, e));
  box.addEventListener('mousemove', () => showUi(p));
  box.addEventListener('mouseleave', () => hideUiSoon(p, 400));
  p.center.addEventListener('click', (e) => {
    e.stopPropagation();
    box.focus({ preventScroll: true });
    if (p.state === 'loading') cancelVideo(p);
    else toggleVideo(p);
  });
  // Nach einem Klick auf die Leiste bekommt das Video den Fokus zurück – die Leertaste spielt dann weiter.
  const button = (el, fn) =>
    el.addEventListener('click', (e) => {
      e.stopPropagation();
      fn();
      box.focus({ preventScroll: true });
    });
  button(p.play, () => toggleVideo(p));
  button(p.mute, () => muteVideo(p));
  button(p.full, () => fullscreenVideo(p));
  wireSeek(p);
}

/** Klicken springt, Ziehen zeigt die Stelle sofort und spult beim Loslassen. */
function wireSeek(p) {
  const seek = p.seek;
  const at = (e) => {
    const r = seek.getBoundingClientRect();
    return VS.fraction(e.clientX, r.left, r.width);
  };
  seek.addEventListener('click', (e) => e.stopPropagation());
  seek.addEventListener('pointerdown', (e) => {
    if (e.button !== 0) return;
    e.preventDefault();
    e.stopPropagation();
    seek.setPointerCapture(e.pointerId);
    p.dragging = true;
    p.dragAt = at(e);
    p.box.classList.add('vp-dragging');
    paint(p);
    const move = (ev) => {
      p.dragAt = at(ev);
      paint(p);
    };
    const end = (ev) => {
      seek.removeEventListener('pointermove', move);
      seek.removeEventListener('pointerup', end);
      seek.removeEventListener('pointercancel', end);
      p.dragging = false;
      p.box.classList.remove('vp-dragging');
      if (ev.type === 'pointerup') seekVideo(p, at(ev));
      paint(p);
      showUi(p);
    };
    seek.addEventListener('pointermove', move);
    seek.addEventListener('pointerup', end);
    seek.addEventListener('pointercancel', end);
  });
}

function onVideoKey(p, e) {
  // Knöpfe der Leiste bedienen sich mit Leertaste und Enter selbst.
  if (e.target !== p.box && e.target !== p.seek) return;
  if (e.ctrlKey || e.metaKey || e.altKey) return;
  const action = VS.keyAction(e.key);
  if (!action) return;
  e.preventDefault();
  e.stopPropagation();
  showUi(p);
  const total = VS.lengthOf(p.video.duration, p.m.file?.ms);
  if (action.type === 'toggle') toggleVideo(p);
  else if (action.type === 'seek' && total > 0) seekVideo(p, VS.seekBy(p.video.currentTime, action.by, total) / total);
  else if (action.type === 'to') seekVideo(p, action.at);
  else if (action.type === 'mute') muteVideo(p);
  else if (action.type === 'full') fullscreenVideo(p);
}

// ------------------------------------------------------------------ Abspielen

/** Adresse vom Hauptprozess holen und abspielen, sobald genug da ist. */
async function startPlayer(p) {
  if (p.dead) return;
  if (!p.gif) pauseVideos(p);
  p.state = 'loading';
  p.wantPlay = true;
  p.buffering = false;
  syncPlayer(p);
  let r;
  try {
    r = await api.mediaStream(p.ref, p.name);
  } catch (e) {
    if (!p.dead && p.state === 'loading') showError(p, errorText(e));
    return;
  }
  if (p.dead || p.state !== 'loading') return;
  p.size = r.size || p.size;
  p.received = r.received || 0;
  p.downloading = !r.complete;
  p.video.loop = p.gif;
  p.video.muted = p.gif || !!p.userMuted;
  p.video.src = r.url;
  syncPlayer(p);
  // Inzwischen lief ein anderes an (oder es scrollte weg): bereit, aber nicht losspielen.
  if (!p.wantPlay) {
    p.state = 'paused';
    syncPlayer(p);
    return;
  }
  playVideo(p);
}

function playVideo(p) {
  if (!p.gif) {
    pauseVideos(p);
    if (S.audio && !S.audio.el.paused) S.audio.el.pause();
    pauseMusic();
  }
  p.wantPlay = true;
  p.video.play()?.catch((e) => {
    // Angehalten, bevor es losging (anderes Video, weggescrollt) – kein Fehler.
    if (p.dead || e?.name === 'AbortError') return;
    showError(p, t('video_failed'));
  });
}

function toggleVideo(p) {
  if (p.dead) return;
  if (p.state === 'idle' || p.state === 'error' || !p.video.getAttribute('src')) {
    startPlayer(p);
  } else if (p.video.paused || p.video.ended) {
    if (p.video.ended) p.video.currentTime = 0;
    playVideo(p);
  } else {
    p.wantPlay = false;
    p.video.pause();
  }
}

function seekVideo(p, at) {
  const v = p.video;
  const apply = () => {
    const total = VS.lengthOf(v.duration, p.m.file?.ms);
    if (total > 0) v.currentTime = Math.min(total, Math.max(0, at * total));
    if (p.state === 'ended' && at < 1) p.state = 'paused';
    paint(p);
    syncPlayer(p);
  };
  if (v.readyState >= 1) apply();
  else v.addEventListener('loadedmetadata', apply, { once: true });
}

function muteVideo(p) {
  if (p.gif || p.audio === false) return;
  p.video.muted = !p.video.muted;
  p.userMuted = p.video.muted;
}

/** In der Blase: Vollbildansicht (läuft dort weiter); dort: echtes Vollbild an und aus. */
function fullscreenVideo(p) {
  if (p.place === 'bubble') {
    openViewer(p.id);
  } else if (document.fullscreenElement) {
    document.exitFullscreen().catch(() => {});
  } else {
    p.box.requestFullscreen?.().catch(() => {});
  }
}

/** Alle Videos mit Ton anhalten (außer except) – auch die, die gerade erst laden. */
function pauseVideos(except = null) {
  for (const q of VP.players.values()) {
    if (q === except || q.gif) continue;
    q.wantPlay = false;
    if (!q.video.paused) q.video.pause();
  }
}

/** Laden abbrechen: Übertragung weg, zurück zum Vorschaubild. */
function cancelVideo(p) {
  VP.declined.add(p.id);
  api.cancelMedia(p.ref, p.name).catch(() => {});
  if (VP.viewer === p) {
    // In der Vollbildansicht bleibt das Vorschaubild mit Play-Knopf stehen.
    p.state = 'idle';
    p.downloading = false;
    p.received = 0;
    p.video.removeAttribute('src');
    p.video.load();
    p.box.classList.remove('has-frame');
    syncPlayer(p);
    return;
  }
  destroyPlayer(p, true);
}

function showError(p, text) {
  p.state = 'error';
  p.wantPlay = false;
  p.errorText.textContent = text;
  syncPlayer(p);
}

/** Spieler aufgeben (Blase verschwunden, abgebrochen); restore: wieder das Vorschaubild hinstellen. */
function destroyPlayer(p, restore = false) {
  if (VP.players.get(p.id) === p) VP.players.delete(p.id);
  if (VP.viewer === p) VP.viewer = null;
  p.dead = true;
  clearTimeout(p.uiTimer);
  VP.observer?.unobserve(p.box);
  p.video.pause();
  p.video.removeAttribute('src');
  p.video.load();
  if (restore && p.box.isConnected) p.box.replaceWith(idleBox(p.m));
}

/** Nach dem Neuzeichnen: Spieler, deren Blase nicht mehr da ist (anderer Chat, gelöscht), aufräumen. */
function sweepVideos() {
  for (const p of [...VP.players.values()]) if (!p.box.isConnected) destroyPlayer(p);
}

/** Fortschritt einer Übertragung vom Handy (media.js, onTransfer). */
function videoTransfer(ev) {
  const p = ev.ref?.message ? VP.players.get(ev.ref.message) : null;
  if (!p || p.dead) return;
  if (ev.done) {
    p.downloading = false;
    if (!ev.failed) p.received = p.size;
    else if (ev.cancelled && p.state === 'loading') return destroyPlayer(p, true);
    else if (p.state === 'loading') showError(p, t('video_failed'));
  } else {
    p.downloading = true;
    p.received = ev.received || 0;
    if (ev.total > 0) p.size = ev.total;
  }
  syncLoad(p);
  return undefined;
}

/** Ton erkannt (beim ersten Abspielen): merken; kurze ohne Ton laufen ab jetzt wie GIFs. */
function detectAudio(p) {
  if (p.audio !== null) return;
  const v = p.video;
  const audio = VS.hasAudio({ audioBytes: v.webkitAudioDecodedByteCount, videoBytes: v.webkitVideoDecodedByteCount, time: v.currentTime, muted: v.muted });
  if (audio === null) return;
  p.audio = audio;
  rememberAudio(p.id, audio);
  if (isGifVideo(p.m, audio)) {
    p.gif = true;
    v.loop = true;
    v.muted = true;
  }
  syncPlayer(p);
}

// ------------------------------------------------------------------ Anzeige

/** Leiste einblenden; während das Video läuft, verschwindet sie nach UI_HIDE_MS wieder. */
function showUi(p) {
  p.box.classList.add('vp-ui');
  hideUiSoon(p, UI_HIDE_MS);
}

function hideUiSoon(p, ms) {
  clearTimeout(p.uiTimer);
  p.uiTimer = setTimeout(() => {
    // Wer mit der Tastatur auf der Leiste spult, behält sie.
    if (!p.video.paused && !p.dragging && document.activeElement !== p.seek) p.box.classList.remove('vp-ui');
  }, ms);
}

/** Inhalt nur tauschen, wenn sich etwas geändert hat (syncPlayer kommt oft). */
function swap(p, key, el, mode, build) {
  if (p.modes[key] === mode) return;
  p.modes[key] = mode;
  el.replaceChildren(...[].concat(build()));
}

/** Zustand → Klassen, Symbole und Texte. */
function syncPlayer(p) {
  const v = p.video;
  const playing = !v.paused && !v.ended;
  const started = p.state !== 'idle' && p.state !== 'loading';
  const box = p.box;
  box.classList.toggle('vp-loading', p.state === 'loading');
  box.classList.toggle('vp-started', started);
  box.classList.toggle('vp-playing', playing);
  box.classList.toggle('vp-ended', p.state === 'ended');
  box.classList.toggle('vp-buffering', !!p.buffering && playing);
  box.classList.toggle('vp-gif', !!p.gif);
  box.classList.toggle('vp-failed', p.state === 'error');
  box.classList.toggle('vp-viewer', p.place === 'viewer');
  p.error.hidden = p.state !== 'error';
  const center = p.state === 'loading' ? 'loading' : p.buffering && playing ? 'buffering' : p.state === 'ended' ? 'ended' : 'play';
  swap(p, 'center', p.center, center, () => {
    if (center === 'loading') {
      p.ring = ringEl();
      return [p.ring, icon('close')];
    }
    p.ring = null;
    if (center === 'buffering') return h('span', { class: 'spinner' });
    return icon(center === 'ended' ? 'replay' : 'play');
  });
  p.center.title = center === 'loading' ? t('video_cancel') : center === 'ended' ? t('video_replay') : t('play');
  p.center.setAttribute('aria-label', p.center.title);
  swap(p, 'play', p.play, playing ? 'pause' : 'play', () => icon(playing ? 'pause' : 'play'));
  p.play.title = t(playing ? 'pause' : 'play');
  const silent = p.audio === false;
  const muted = v.muted || silent;
  swap(p, 'mute', p.mute, muted ? 'off' : 'on', () => icon(muted ? 'muted' : 'volume'));
  p.mute.title = silent ? t('video_no_audio') : t(v.muted ? 'video_unmute' : 'video_mute');
  p.mute.disabled = silent;
  p.mute.hidden = !!p.gif;
  p.gifLabel.hidden = !p.gif;
  const inFullscreen = !!document.fullscreenElement && document.fullscreenElement === box;
  swap(p, 'full', p.full, inFullscreen ? 'exit' : 'enter', () => icon(inFullscreen ? 'fullscreenExit' : 'fullscreen'));
  p.full.title = t(inFullscreen ? 'video_exit_fullscreen' : 'video_fullscreen');
  syncLoad(p);
  paint(p);
}

/** Ladekreis, Ladeanzeige beim Abspielen und Text unten links. */
function syncLoad(p) {
  const total = p.size || p.m.file?.size || 0;
  const share = total > 0 ? Math.min(1, (p.received || 0) / total) : 0;
  setRing(p.ring, share);
  const progress = total > 0 ? `${bytes(p.received || 0)} / ${bytes(total)}` : '';
  const f = p.m.file || {};
  const phone = f.complete ? '' : t('phone_loading', { pct: Math.round(phoneProgress(f) * 100) });
  const meta = p.box.querySelector('.video-meta span');
  if (meta) meta.textContent = p.state === 'loading' ? [progress, phone].filter(Boolean).join(' · ') : idleMeta(p.m);
  p.dl.hidden = !(p.downloading && (p.state === 'playing' || p.state === 'paused' || p.state === 'ended'));
  if (!p.dl.hidden) {
    setRing(p.dlRing, share);
    p.dlText.textContent = progress;
  }
}

/** Fortschritt, Puffer und Zeit; während das Video läuft je Bild (startLoop). */
function paint(p) {
  const v = p.video;
  const total = VS.lengthOf(v.duration, p.m.file?.ms);
  const now = p.dragging ? p.dragAt * total : v.currentTime || 0;
  const at = total > 0 ? Math.min(1, now / total) : 0;
  const ranges = Array.from({ length: v.buffered.length }, (_, i) => [v.buffered.start(i), v.buffered.end(i)]);
  const buffered = total > 0 ? Math.min(1, VS.bufferedEnd(ranges, v.currentTime || 0) / total) : 0;
  p.box.style.setProperty('--vp', at.toFixed(4));
  p.box.style.setProperty('--vb', buffered.toFixed(4));
  const text = `${VS.clock(now, total)} / ${VS.clock(total, total)}`;
  if (p.time.textContent === text) return;
  p.time.textContent = text;
  p.seek.setAttribute('aria-valuenow', String(Math.round(at * 100)));
  p.seek.setAttribute('aria-valuetext', text);
}

function startLoop() {
  if (VP.frame) return;
  const step = () => {
    VP.frame = 0;
    let running = false;
    for (const p of VP.players.values()) {
      if (p.video.paused) continue;
      paint(p);
      running = true;
    }
    if (running) VP.frame = requestAnimationFrame(step);
  };
  VP.frame = requestAnimationFrame(step);
}

// ------------------------------------------------------------------ Sichtbarkeit

/** Beobachter für den Gesprächsbereich – neu, wenn der Bereich neu gebaut wurde. */
function observeBox(box) {
  const root = document.getElementById('messages');
  if (!root) return;
  if (VP.root !== root) {
    VP.observer?.disconnect();
    VP.root = root;
    VP.observer = new IntersectionObserver(onVisibility, { root, threshold: Array.from({ length: 21 }, (_, i) => i / 20) });
  }
  VP.observer.observe(box);
}

/** Aus dem Bild gescrollt: anhalten. GIF-artige laufen beim Zurückkommen weiter bzw. von selbst an. */
function onVisibility(entries) {
  for (const e of entries) {
    const box = e.target;
    const share = e.isIntersecting ? VS.visibleShare(e.intersectionRect.height, e.boundingClientRect.height, e.rootBounds?.height || 0) : 0;
    const p = VP.players.get(box.dataset.vid);
    if (p && p.box === box) {
      if (p.place !== 'bubble' || p.dead) continue;
      if (share < VS.PAUSE_SHARE) {
        if (p.wantPlay || !p.video.paused) {
          p.autoPaused = true;
          p.wantPlay = false;
          p.video.pause();
        }
      } else if (share >= VS.RESUME_SHARE && p.gif && p.autoPaused) {
        p.autoPaused = false;
        playVideo(p);
      }
    } else if (!p && share >= VS.RESUME_SHARE) {
      autoGif(box);
    }
  }
}

/** Bekannt GIF-artiges Video im Bild: stumm in Schleife starten (nur kleine, die das Handy hat). */
function autoGif(box) {
  const m = S.msgs.find((x) => x.id === box.dataset.vid);
  if (!m || !box.isConnected || VP.players.has(m.id) || VP.declined.has(m.id)) return;
  const f = m.file || {};
  if (!f.complete || (f.size || 0) > VS.GIF_AUTO_MAX_BYTES || !isGifVideo(m)) return;
  startPlayer(createPlayer(m, box, 'bubble'));
}

// ------------------------------------------------------------------ Vollbildansicht (media.js)

/**
 * Video für die Vollbildansicht: der Spieler aus der Blase – er läuft an derselben Stelle weiter, in
 * der Blase steht solange das Vorschaubild – oder ein neuer, der gleich startet.
 */
function viewerVideo(m) {
  let p = VP.players.get(m.id);
  if (p && !p.dead) {
    if (p.place === 'bubble' && p.box.isConnected) p.box.replaceWith(idleBox(m));
    p.m = m;
  } else {
    p = createPlayer(m, idleBox(m), 'viewer');
    startPlayer(p);
  }
  p.place = 'viewer';
  VP.viewer = p;
  syncPlayer(p);
  requestAnimationFrame(() => {
    if (p.box.isConnected) p.box.focus({ preventScroll: true });
  });
  return p.box;
}

/**
 * Vollbildansicht schließt oder blättert weiter: Spieler zurück in seine Blase (keepPlaying: läuft dort
 * weiter wie zuvor, sonst angehalten) oder aufgeben, wenn es dort keine gibt (Album, nicht geladen).
 */
function leaveViewerVideo(keepPlaying) {
  const p = VP.viewer;
  if (!p) return;
  VP.viewer = null;
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
  if (!keepPlaying) {
    p.wantPlay = false;
    p.video.pause();
  }
  const slot = document.querySelector(`#messages .image.video[data-vid="${CSS.escape(p.id)}"]`);
  if (p.dead || !slot || slot === p.box || p.state === 'idle') {
    destroyPlayer(p);
    return;
  }
  p.place = 'bubble';
  slot.replaceWith(p.box);
  observeBox(p.box);
  syncPlayer(p);
}

/** Leertaste in der Vollbildansicht. */
function toggleViewerVideo() {
  if (!VP.viewer) return false;
  toggleVideo(VP.viewer);
  return true;
}

/**
 * Escape in der Vollbildansicht: erst das echte Vollbild verlassen. Gleich danach ankommende Escapes
 * gehören noch dazu (manche Systeme verlassen das Vollbild selbst und reichen die Taste weiter).
 */
function videoEscape() {
  if (document.fullscreenElement) {
    document.exitFullscreen().catch(() => {});
    return true;
  }
  return performance.now() - VP.fullscreenLeft < 400;
}

document.addEventListener('fullscreenchange', () => {
  if (!document.fullscreenElement) VP.fullscreenLeft = performance.now();
  for (const p of VP.players.values()) syncPlayer(p);
});


// ---- src/renderer/delivery.js ----
'use strict';

/*
 * Nachrichteninfo am Computer: warum eine Nachricht noch nicht zugestellt ist („pending“) und wie sie ankam
 * („route“). Beides schickt das Handy in der Antwort auf „info“ (DesktopApi.messageInfo, delivery.PendingReasons und
 * delivery.DeliveryRoute in der App); ältere Handys schicken es nicht – dann bleibt es beim bisherigen Text. Den Text
 * baut der Computer in seiner Sprache aus dem Grund; einen unbekannten Grund (neueres Handy) zeigt er so, wie das
 * Handy ihn mitschickt.
 *
 * Läuft in der Oberfläche (window.MeshDelivery) und in den Tests (require). t ist MeshI18n.t.
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshDelivery = api;
})(globalThis, () => {
  const MINUTE = 60000;
  const HOUR = 60 * MINUTE;
  const DAY = 24 * HOUR;

  /** Grund (PendingReason.key in der App) → Text. */
  const REASONS = Object.freeze({
    connected: 'reason_connected',
    woken: 'reason_woken',
    waking: 'reason_waking',
    nodeConnecting: 'reason_node_connecting',
    notWakeable: 'reason_not_wakeable',
    nodeUnreachable: 'reason_node_unreachable',
    nodesOff: 'reason_nodes_off',
    noInternet: 'reason_no_internet',
    expired: 'reason_expired',
  });

  /** Wege (DeliveryPath.key in der App) → Name bzw. Zustellweg und Symbol. */
  const VIA = Object.freeze({ wifi: 'via_wifi', bluetooth: 'via_bluetooth', node: 'via_node', address: 'via_address' });
  const ROUTE = Object.freeze({ wifi: 'route_wifi', bluetooth: 'route_bluetooth', node: 'route_node', address: 'route_address' });
  const ICON = Object.freeze({ wifi: 'wifi', bluetooth: 'bluetooth', node: 'cloud', address: 'lan', relayed: 'devices' });

  /** Vergangene Zeit, abgerundet: {unit: 'now'|'minutes'|'hours'|'days', n}. */
  function elapsed(ms) {
    if (ms < MINUTE) return { unit: 'now', n: 0 };
    if (ms < HOUR) return { unit: 'minutes', n: Math.floor(ms / MINUTE) };
    if (ms < DAY) return { unit: 'hours', n: Math.floor(ms / HOUR) };
    return { unit: 'days', n: Math.floor(ms / DAY) };
  }

  /** Verbleibende Zeit, aufgerundet: ein frisch gesendeter Umschlag „läuft in 14 Tagen ab“. */
  function remaining(ms) {
    const minutes = Math.max(1, Math.ceil(ms / MINUTE));
    if (minutes < 60) return { unit: 'minutes', n: minutes };
    const hours = Math.ceil(ms / HOUR);
    if (hours < 24) return { unit: 'hours', n: hours };
    return { unit: 'days', n: Math.ceil(ms / DAY) };
  }

  function span(prefix, s, t) {
    return s.unit === 'now' ? t(`${prefix}_now`) : t(`${prefix}_${s.unit}`, { count: s.n });
  }

  /** „gerade eben“, „vor 3 Min.“ … */
  const ago = (ms, t) => span('ago', elapsed(ms), t);
  /** „gerade gesendet“, „seit 5 Min.“ … */
  const since = (ms, t) => span('since', elapsed(ms), t);
  /** „läuft in 14 Tagen ab“; null, wenn schon abgelaufen. */
  const expiresIn = (ms, t) => (ms > 0 ? span('expires', remaining(ms), t) : null);

  /** Grund für name in der Sprache des Computers; ohne Angabe null, unbekannter Grund → Text des Handys. */
  function reasonText(p, name, now, t) {
    if (!p) return null;
    const key = Object.hasOwn(REASONS, p.reason) ? REASONS[p.reason] : null;
    if (!key) return p.text || null;
    const via = Object.hasOwn(VIA, p.via) ? t(VIA[p.via]) : '';
    return t(key, { name, via, ago: p.at ? ago(now - p.at, t) : t('ago_now') });
  }

  /** Zweite Zeile: „seit 5 Min. · an andere Geräte mitgegeben · läuft in 14 Tagen ab“. */
  function detailsText(p, now, t) {
    if (!p) return '';
    return [p.since ? since(now - p.since, t) : null, p.handedOn ? t('pending_handed_on') : null, p.expires ? expiresIn(p.expires - now, t) : null]
      .filter(Boolean)
      .join(' · ');
  }

  /** „über WLAN“ bzw. „über andere Geräte weitergereicht (2 Stationen), zuletzt über Bluetooth“; ohne Angabe null. */
  function routeText(r, t) {
    if (!r) return null;
    if (r.via === 'relayed') {
      const relayed = Number(r.stations) > 0 ? t('route_relayed_stations', { count: Number(r.stations) }) : t('route_relayed');
      return Object.hasOwn(ROUTE, r.last) ? t('route_last', { route: relayed, via: t(ROUTE[r.last]) }) : relayed;
    }
    return Object.hasOwn(ROUTE, r.via) ? t(ROUTE[r.via]) : r.text || null;
  }

  /** Symbol zum Zustellweg (Name in ICONS der Oberfläche). */
  function routeIcon(r) {
    return r && Object.hasOwn(ICON, r.via) ? ICON[r.via] : null;
  }

  return Object.freeze({ REASONS, elapsed, remaining, ago, since, expiresIn, reasonText, detailsText, routeText, routeIcon });
});


// ---- src/renderer/musicinfo.js ----
'use strict';

/*
 * Musik und andere Tondateien im Chat – wie AudioFiles.kt in der App: erkennen (am MIME, ist der unbrauchbar, an der
 * Endung), kurzer Typ („MP3“, „FLAC“ …), Titel mit Rückfall auf den Dateinamen, Dauer („3:45“, ab einer Stunde
 * „1:02:03“). Titel, Interpret und Dauer liefert neuere Apps im Nachrichten-JSON (file.music); ältere nicht – dann
 * zählen MIME und Dateiname.
 *
 * Läuft in der Oberfläche (window.MeshMusicInfo) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshMusicInfo = api;
})(globalThis, () => {
  /** Endungen der Formate, die abspielbar sind (wie AudioFiles.EXTENSIONS). */
  const EXTENSIONS = new Set(['mp3', 'mp2', 'mpga', 'wav', 'wave', 'm4a', 'm4b', 'aac', 'ogg', 'oga', 'opus', 'flac', 'amr', 'awb', '3ga', 'mka', 'weba']);
  /** MIME → kurzer Typ, auch in Schreibweisen anderer Apps. */
  const LABELS = {
    'audio/mpeg': 'MP3', 'audio/mp3': 'MP3', 'audio/mpeg3': 'MP3', 'audio/x-mpeg': 'MP3',
    'audio/x-wav': 'WAV', 'audio/wav': 'WAV', 'audio/wave': 'WAV', 'audio/vnd.wave': 'WAV',
    'audio/mp4': 'M4A', 'audio/x-m4a': 'M4A', 'audio/m4a': 'M4A',
    'audio/aac': 'AAC', 'audio/x-aac': 'AAC', 'audio/aac-adts': 'AAC',
    'audio/ogg': 'OGG', 'application/ogg': 'OGG', 'audio/vorbis': 'OGG', 'audio/opus': 'OPUS',
    'audio/flac': 'FLAC', 'audio/x-flac': 'FLAC',
    'audio/amr': 'AMR', 'audio/amr-wb': 'AMR', 'audio/3gpp': '3GP', 'audio/webm': 'WEBM', 'audio/x-matroska': 'MKA',
  };
  /** „audio/…“, aber keine Tondatei: Wiedergabelisten. */
  const PLAYLISTS = new Set(['audio/x-mpegurl', 'audio/mpegurl', 'audio/x-scpls', 'audio/scpls']);

  const normalized = (mime) => String(mime || '').toLowerCase().split(';')[0].trim();

  /** Endung in Kleinbuchstaben; '' ohne (auch bei „.versteckt“). */
  function extension(name) {
    const n = String(name || '').trim();
    const dot = n.lastIndexOf('.');
    return dot <= 0 || dot === n.length - 1 ? '' : n.slice(dot + 1).toLowerCase();
  }

  /** Sagt der MIME nichts über den Inhalt? */
  function isVague(mime) {
    const m = normalized(mime);
    return !m || m.endsWith('octet-stream') || m.includes('*') || m === 'application/unknown';
  }

  /** Eine Tondatei? Am MIME; ist der unbrauchbar, an der Endung. */
  function isAudio(mime, name) {
    const m = normalized(mime);
    if (PLAYLISTS.has(m)) return false;
    if (m.startsWith('audio/') || m === 'application/ogg' || m === 'application/x-ogg') return true;
    return isVague(m) && EXTENSIONS.has(extension(name));
  }

  /** Kurzer Typ: nach der Endung, sonst nach dem MIME; [given] (vom Handy) hat Vorrang. */
  function label(name, mime, given) {
    if (given) return String(given);
    const ext = extension(name);
    if (EXTENSIONS.has(ext)) return ext.toUpperCase();
    if (LABELS[normalized(mime)]) return LABELS[normalized(mime)];
    return ext && ext.length <= 5 ? ext.toUpperCase() : 'AUDIO';
  }

  /** Titel aus den Tags, sonst der Dateiname ohne kurze Endung. */
  function title(tagTitle, name) {
    const tag = String(tagTitle || '').trim().replace(/\s+/g, ' ');
    if (tag) return tag;
    const n = String(name || '').trim();
    const ext = extension(n);
    return ext && ext.length <= 5 ? n.slice(0, n.length - ext.length - 1) : n;
  }

  /** Eine Zeile für Zitate: „Titel – Interpret“, ohne Interpret nur der Titel (wie AudioFiles.label). */
  function line(tagTitle, artist, name) {
    const t = title(tagTitle, name);
    const by = String(artist || '').trim().replace(/\s+/g, ' ');
    if (!by) return t;
    return t ? `${t} – ${by}` : by;
  }

  /** „0:42“, „3:45“, ab einer Stunde „1:02:03“. */
  function duration(ms) {
    const s = Math.max(0, Math.floor((Number(ms) || 0) / 1000));
    const pad = (n) => String(n).padStart(2, '0');
    return s >= 3600 ? `${Math.floor(s / 3600)}:${pad(Math.floor(s / 60) % 60)}:${pad(s % 60)}` : `${Math.floor(s / 60)}:${pad(s % 60)}`;
  }

  /** Während der Wiedergabe „1:23 / 3:45“; ohne bekannte Dauer nur die Stelle. */
  function progress(positionMs, durationMs) {
    return durationMs > 0 ? `${duration(positionMs)} / ${duration(durationMs)}` : duration(positionMs);
  }

  return Object.freeze({ extension, isVague, isAudio, label, title, line, duration, progress });
});


// ---- src/renderer/music.js ----
'use strict';
/* global api, S, h, icon, t, toast, errorText, bytes, loadMedia, saveMessageFile, openMessageFile, fetchToPhone, phoneProgress,
   pauseVideos, downloadBar, speedLabel, VOICE_SPEEDS, MeshMusicInfo */

/*
 * Musik und andere Tondateien im Chat wie in der App: Cover (vom Handy aus den Tags oder das mitgeschickte
 * Vorschaubild, sonst eine Note in der Akzentfarbe), Titel und Interpret (sonst der Dateiname), runder Abspielknopf,
 * Leiste zum Spulen (Klicken, Ziehen, Pfeiltasten), Zeit und Geschwindigkeit wie bei Sprachnachrichten; darunter Typ
 * und Größe mit „Öffnen“ und „Speichern unter …“.
 *
 * Abgespielt wird mit <audio> über dieselbe Stück-Übertragung wie Videos (api.mediaStream, meshup-media://s/…): Es
 * spielt, sobald die ersten Stücke vom Handy da sind, Spulen holt die Stelle vor; hat das Handy die Datei selbst noch
 * nicht, lädt es sie und der Computer wartet darauf. Immer nur eine Tonquelle: Musik, Sprachnachrichten und Videos
 * halten sich gegenseitig an (pauseMusic aus app.js und video.js).
 */

const MI = MeshMusicInfo;
const MUSIC_SPEED_STORE = 'musicSpeed';
/** Der eine Spieler: {id, el (Audio), ms, m}; null, wenn nichts geladen ist. */
let musicNow = null;
let musicSpeed = null;
let musicFrame = 0;

function currentMusicSpeed() {
  if (musicSpeed == null) {
    try {
      const v = Number(localStorage.getItem(MUSIC_SPEED_STORE));
      musicSpeed = VOICE_SPEEDS.includes(v) ? v : 1;
    } catch {
      musicSpeed = 1;
    }
  }
  return musicSpeed;
}

/** Tondatei? Neuere Apps schicken file.music mit, sonst nach MIME und Dateiname. */
function isAudioFile(m) {
  return !!m.file?.music || MI.isAudio(m.file?.mime, m.file?.name);
}

/** Länge in ms: vom Handy (Tags oder Absender), sonst aus dem Spieler, sobald bekannt. */
function musicLength(m, a = null) {
  if (a && Number.isFinite(a.duration) && a.duration > 0) return a.duration * 1000;
  return m.file?.music?.ms || m.file?.ms || 0;
}

/** Vorschau in Zitaten und Antworten: „🎵 Titel – Interpret“ (ohne Tags der Dateiname). */
function musicPreview(m) {
  return `🎵 ${MI.line(m.file?.music?.title, m.file?.music?.artist, m.file?.name || t('file'))}`;
}

function musicEl(m) {
  const f = m.file || {};
  const info = f.music || {};
  const name = f.name || t('file');
  const cover = h('div', { class: 'mu-cover' }, icon('music'));
  // Cover aus den Tags (neuere Apps) bzw. das Vorschaubild, das der Absender mitschickte (auch ältere Apps).
  const coverParams = info.cover ? { message: m.id, cover: true } : f.thumb ? { message: m.id, thumb: true } : null;
  if (coverParams) {
    loadMedia(`${m.id}#${info.cover ? 'cover' : 'thumb'}`, coverParams)
      .then((url) => cover.replaceChildren(h('img', { src: url, alt: t('music_cover'), draggable: 'false' })))
      .catch(() => {});
  }
  const title = MI.title(info.title, name);
  const btn = h('button', { class: 'play', title: t('play') }, icon('play'));
  const seek = h(
    'div',
    { class: 'mu-seek', role: 'slider', tabindex: '0', 'aria-label': t('music_seek'), 'aria-valuemin': '0', 'aria-valuemax': '100', 'aria-valuenow': '0' },
    h('div', { class: 'mu-track' }, h('i', { class: 'mu-buf' }), h('i', { class: 'mu-done' })),
    h('span', { class: 'knob' }),
  );
  const speed = h('button', { class: 'speed', title: t('playback_speed') }, speedLabel(currentMusicSpeed()));
  const pct = Math.round(phoneProgress(f) * 100);
  const state = f.complete ? '' : f.wanted ? t('phone_loading', { pct }) : t('not_on_phone');
  const action = (name_, title_, fn) => h('button', { class: 'icon-btn small', title: title_, onclick: (e) => { e.stopPropagation(); fn(); } }, icon(name_));
  const actions = f.complete
    ? [action('open', t('open'), () => openMessageFile(m)), action('download', t('save_as'), () => saveMessageFile(m))]
    : f.wanted
      ? []
      : [action('download', t('download_to_phone'), () => fetchToPhone(m))];
  const el = h(
    'div',
    { class: 'music', 'data-music-id': m.id, 'data-ms': String(musicLength(m)) },
    h('div', { class: 'mu-head' }, cover, h('div', { class: 'mu-titles' }, h('div', { class: 'mu-title', title: name }, title), info.artist ? h('div', { class: 'mu-artist' }, info.artist) : null)),
    h('div', { class: 'mu-player' }, btn, h('div', { class: 'mu-main' }, seek, h('div', { class: 'mu-foot' }, h('span', { class: 'dur' }), speed))),
    h(
      'div',
      { class: 'mu-info' },
      h('span', { class: 'mu-details' }, [MI.label(f.name, f.mime, info.label), f.size ? bytes(f.size) : '', state].filter(Boolean).join(' · ')),
      h('div', { class: 'a-actions' }, actions),
    ),
    !f.complete && f.wanted ? h('div', { class: 'dl-bar phone' }, h('i', { style: { width: `${pct}%` } })) : null,
    downloadBar({ message: m.id }),
  );
  btn.onclick = (e) => {
    e.stopPropagation();
    toggleMusic(m);
  };
  speed.onclick = (e) => {
    e.stopPropagation();
    cycleMusicSpeed();
  };
  wireMusicSeek(seek, m);
  syncMusicEl(el);
  return el;
}

/** Spieler der Nachricht – der laufende oder ein neuer (der alte hört dann auf). */
async function musicAudio(m) {
  if (musicNow?.id === m.id) return musicNow.el;
  stopMusic();
  const now = { id: m.id, el: null, ms: musicLength(m), m, loading: true };
  musicNow = now;
  syncAllMusic();
  let r;
  try {
    r = await api.mediaStream({ message: m.id }, m.file?.name || 'audio');
  } finally {
    now.loading = false;
  }
  if (musicNow !== now) throw Object.assign(new Error('superseded'), { name: 'AbortError' });
  const a = new Audio(r.url);
  a.preservesPitch = true;
  a.playbackRate = currentMusicSpeed();
  now.el = a;
  a.onplay = () => {
    // Nie zwei Tonquellen zugleich: Videos mit Ton und Sprachnachrichten halten an.
    pauseVideos();
    if (S.audio && !S.audio.el.paused) S.audio.el.pause();
    syncAllMusic();
    startMusicLoop();
  };
  a.onpause = () => syncAllMusic();
  a.onended = () => {
    // Wie in der App: am Ende wieder am Anfang, bereit zum nächsten Mal.
    a.currentTime = 0;
    syncAllMusic();
  };
  a.onloadedmetadata = () => {
    now.ms = musicLength(m, a);
    syncAllMusic();
  };
  a.onprogress = () => paintMusicProgress();
  a.onerror = () => {
    if (musicNow !== now) return;
    const unsupported = a.error?.code === MediaError.MEDIA_ERR_SRC_NOT_SUPPORTED || a.error?.code === MediaError.MEDIA_ERR_DECODE;
    toast(unsupported ? t('music_unsupported') : t('music_failed'));
    stopMusic();
  };
  return a;
}

async function toggleMusic(m) {
  try {
    if (musicNow?.id === m.id && musicNow.loading) return;
    const a = await musicAudio(m);
    if (a.paused) await a.play();
    else a.pause();
  } catch (e) {
    // Abgelöst (anderes Stück) bzw. nicht abspielbar – Letzteres meldet onerror.
    if (e?.name === 'AbortError' || e?.name === 'NotSupportedError') return;
    toast(t('music_failed_detail', { error: errorText(e) }));
    if (musicNow?.id === m.id && !musicNow.el) stopMusic();
  }
}

/** Anhalten – für Sprachnachrichten und Videos, die zu spielen beginnen (app.js, video.js). */
function pauseMusic() {
  if (musicNow?.el && !musicNow.el.paused) musicNow.el.pause();
}

function stopMusic() {
  const now = musicNow;
  musicNow = null;
  if (now?.el) {
    now.el.onpause = null;
    now.el.pause();
    now.el.removeAttribute('src');
    now.el.load();
  }
  syncAllMusic();
}

async function seekMusic(m, p) {
  try {
    const a = await musicAudio(m);
    const apply = () => {
      const total = musicLength(m, a) / 1000;
      if (total > 0) a.currentTime = Math.min(total, Math.max(0, p * total));
      paintMusicProgress();
    };
    if (a.readyState >= 1) apply();
    else a.addEventListener('loadedmetadata', apply, { once: true });
    if (a.paused) await a.play();
  } catch (e) {
    if (e?.name !== 'AbortError' && e?.name !== 'NotSupportedError') toast(t('music_failed_detail', { error: errorText(e) }));
  }
}

function cycleMusicSpeed() {
  musicSpeed = VOICE_SPEEDS[(VOICE_SPEEDS.indexOf(currentMusicSpeed()) + 1) % VOICE_SPEEDS.length];
  if (musicNow?.el) musicNow.el.playbackRate = musicSpeed;
  try {
    localStorage.setItem(MUSIC_SPEED_STORE, String(musicSpeed));
  } catch {
    // nur für diese Sitzung
  }
  syncAllMusic();
}

/** Klicken springt, Ziehen zeigt die Stelle sofort und spult beim Loslassen; Pfeiltasten ±5 s, Leertaste spielt. */
function wireMusicSeek(seek, m) {
  const fraction = (e) => {
    const r = seek.getBoundingClientRect();
    return Math.min(1, Math.max(0, (e.clientX - r.left) / (r.width || 1)));
  };
  seek.addEventListener('pointerdown', (e) => {
    if (e.button !== 0) return;
    e.preventDefault();
    e.stopPropagation();
    const el = seek.closest('.music');
    seek.setPointerCapture(e.pointerId);
    el.classList.add('dragging');
    setMusicProgress(el, fraction(e));
    const move = (ev) => setMusicProgress(el, fraction(ev));
    const end = (ev) => {
      seek.removeEventListener('pointermove', move);
      seek.removeEventListener('pointerup', end);
      seek.removeEventListener('pointercancel', end);
      el.classList.remove('dragging');
      if (ev.type === 'pointerup') seekMusic(m, fraction(ev));
      else syncMusicEl(el);
    };
    seek.addEventListener('pointermove', move);
    seek.addEventListener('pointerup', end);
    seek.addEventListener('pointercancel', end);
  });
  seek.addEventListener('click', (e) => e.stopPropagation());
  seek.addEventListener('keydown', (e) => {
    if (e.key === ' ' || e.key === 'Enter') {
      e.preventDefault();
      toggleMusic(m);
    } else if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
      e.preventDefault();
      const a = musicNow?.id === m.id ? musicNow.el : null;
      const total = musicLength(m, a) / 1000;
      const now = a ? a.currentTime : 0;
      if (total > 0) seekMusic(m, Math.min(1, Math.max(0, (now + (e.key === 'ArrowLeft' ? -5 : 5)) / total)));
    }
  });
}

function setMusicProgress(el, p) {
  el.style.setProperty('--p', p.toFixed(4));
  el.querySelector('.mu-seek')?.setAttribute('aria-valuenow', String(Math.round(p * 100)));
}

/** Wie weit der Spieler die Datei schon hat (0…1) – heller Teil der Leiste. */
function bufferedShare(a, total) {
  if (!a || !(total > 0) || !a.buffered?.length) return 0;
  return Math.min(1, a.buffered.end(a.buffered.length - 1) / total);
}

/** Zustand eines Elements: aktiv, spielt, lädt, Fortschritt, Zeit, Geschwindigkeit. */
function syncMusicEl(el) {
  const now = musicNow;
  const active = !!now && now.id === el.dataset.musicId;
  const a = active ? now.el : null;
  const playing = !!a && !a.paused;
  el.classList.toggle('active', active);
  el.classList.toggle('playing', playing);
  el.classList.toggle('loading', active && !!now.loading);
  const btn = el.querySelector('.play');
  btn.replaceChildren(icon(playing ? 'pause' : 'play'));
  btn.title = t(playing ? 'pause' : 'play');
  el.querySelector('.speed').textContent = speedLabel(currentMusicSpeed());
  if (el.classList.contains('dragging')) return;
  const total = active ? musicLength(now.m, a) / 1000 : 0;
  setMusicProgress(el, a && total > 0 ? Math.min(1, a.currentTime / total) : 0);
  el.style.setProperty('--b', bufferedShare(a, total).toFixed(4));
  const length = active ? total * 1000 : Number(el.dataset.ms);
  el.querySelector('.dur').textContent = a && (playing || a.currentTime > 0) ? MI.progress(a.currentTime * 1000, length) : length > 0 ? MI.duration(length) : '';
}

function syncAllMusic() {
  for (const el of document.querySelectorAll('.music[data-music-id]')) syncMusicEl(el);
}

/** Fortschritt je Bild (timeupdate kommt nur etwa viermal je Sekunde). */
function paintMusicProgress() {
  const now = musicNow;
  if (!now?.el) return;
  const a = now.el;
  const total = musicLength(now.m, a) / 1000;
  for (const el of document.querySelectorAll(`.music[data-music-id="${CSS.escape(now.id)}"]`)) {
    if (el.classList.contains('dragging')) continue;
    setMusicProgress(el, total > 0 ? Math.min(1, a.currentTime / total) : 0);
    el.style.setProperty('--b', bufferedShare(a, total).toFixed(4));
    el.querySelector('.dur').textContent = MI.progress(a.currentTime * 1000, total * 1000);
  }
}

function startMusicLoop() {
  if (musicFrame) return;
  const step = () => {
    musicFrame = 0;
    paintMusicProgress();
    if (musicNow?.el && !musicNow.el.paused) musicFrame = requestAnimationFrame(step);
  };
  musicFrame = requestAnimationFrame(step);
}


// ---- src/renderer/actions.js ----
'use strict';
/* global api, S, h, icon, t, toast, errorText, closeFloating, placeNear, dialog, KIND, STATUS, fmtTime, avatar, renderComposer, renderMessages,
   openReactions, copyImageMessage, saveMessageFile, openMessageFile, overlayRoot, replyText, quoteEl, setStarred, setPinned, quoteThumb, canUse,
   lockTitle, openPanel, closePanel, panelHead, sameDay, isYesterday, fmtDayMonth, fmtFull, plainText, emojiCount, bigEmojiEl, bubbleEl, tickIcon,
   fmtShort, metaEl, currentChat, avatarKind, MeshDelivery, cardEl, openCard, saveCard */

/*
 * Was man mit einer Nachricht tun kann (Menü per Rechtsklick oder ⌄): antworten, reagieren,
 * kopieren, speichern, weiterleiten, bearbeiten, Info, löschen – dazu Umfragen anzeigen, abstimmen
 * und erstellen. Erlaubt ist nur, was auch die App erlaubt; das Handy rechnet es aus (canEdit …).
 */

/** feature: nötige Funktion der App auf dem Handy (phonecompat.js) – fehlt sie, ist der Eintrag gesperrt. */
function menuButton(label, iconName, onClick, danger = false, feature = null) {
  const locked = !!feature && !canUse(feature);
  return h(
    'button',
    { class: danger ? 'danger' : '', disabled: locked, title: locked ? lockTitle(feature, label) : null, onclick: () => { closeFloating(); onClick(); } },
    iconName ? icon(iconName) : null,
    h('span', {}, label),
  );
}

/** Menü zu einer Nachricht – an einem Element oder an der Mausposition. */
function openMessageMenu(m, anchor, point) {
  closeFloating();
  const items = [];
  if (!m.deleted && m.kind !== KIND.CALL && !m.system) {
    items.push(menuButton(t('reply'), 'reply', () => startReply(m)));
    // In einer Broadcast-Liste sähe niemand eine Reaktion – reagiert wird im Einzelchat.
    if (!currentChat()?.broadcast) items.push(menuButton(t('react'), 'emoji', () => openReactions(m, anchor || document.querySelector(`.msg[data-id="${CSS.escape(m.id)}"] .bubble`))));
  }
  // Wie in der App: Text, Bildunterschrift bzw. die Frage einer Umfrage.
  if (!m.deleted && m.text && (m.kind === KIND.TEXT || m.kind === KIND.IMAGE || m.kind === KIND.FILE || m.kind === KIND.POLL)) {
    items.push(menuButton(t('copy_text'), 'copy', () => api.copyText(m.text).then(() => toast(t('text_copied')))));
  }
  // „Einmal ansehen“ lässt sich weder kopieren noch speichern.
  if (!m.deleted && m.kind === KIND.IMAGE && !m.viewOnce) {
    items.push(menuButton(t('copy_image'), 'image', () => copyImageMessage(m)));
    items.push(menuButton(t('save_as'), 'download', () => saveMessageFile(m), false, 'files'));
  }
  // Sprachnachricht bzw. Funkspruch als Ogg/Opus wie „Speichern“ in der App (ohne „voice“ ist es „Einmal ansehen“).
  if (!m.deleted && m.kind === KIND.VOICE && m.voice && !m.viewOnce) {
    items.push(menuButton(t('save_as'), 'download', () => saveMessageFile(m)));
  }
  if (!m.deleted && m.kind === KIND.FILE && m.file) {
    items.push(menuButton(t('open'), 'open', () => openMessageFile(m), false, 'files'));
    items.push(menuButton(t('save_as'), 'download', () => saveMessageFile(m), false, 'files'));
  }
  // Kontakt bzw. Termin als Karten-Nachricht: wie die Knöpfe in der Karte (.vcf/.ics); als Datei gilt das Menü oben.
  if (!m.deleted && (m.kind === KIND.CONTACT || m.kind === KIND.EVENT) && m.card && !m.card.file && cardEl(m)) {
    items.push(menuButton(t('open'), 'open', () => openCard(m)));
    items.push(menuButton(t('save_as'), 'download', () => saveCard(m)));
  }
  if (m.canStar) items.push(menuButton(m.starred ? t('unstar') : t('star'), 'star', () => setStarred(m, !m.starred)));
  if (m.canPin) items.push(menuButton(m.pinned ? t('unpin') : t('pin'), 'pin', () => setPinned(m, !m.pinned)));
  if (m.forwardable) items.push(menuButton(t('forward'), 'forward', () => forwardDialog([m]), false, 'manage'));
  if (m.canEdit) items.push(menuButton(t('edit'), 'edit', () => startEdit(m), false, 'manage'));
  if (m.poll) items.push(menuButton(t('view_votes'), 'poll', () => votersDialog(m), false, 'polls'));
  // Eigene, noch offene Umfrage: beenden (Funktionsstufe 6 auf dem Handy).
  if (m.poll?.canClose && !m.deleted) items.push(menuButton(t('poll_close'), 'lock', () => closePollDialog(m), true, 'pollEnd'));
  if (m.reactions?.length) items.push(menuButton(t('reactions'), 'emoji', () => reactorsDialog(m), false, 'manage'));
  if (m.outgoing && !m.deleted && !m.system && m.kind !== KIND.CALL) items.push(menuButton(t('message_info'), 'info', () => openMessageInfo(m), false, 'manage'));
  if (m.outgoing && m.status === STATUS.FAILED) items.push(menuButton(t('retry'), 'send', () => api.rpc('retry', { message: m.id }).catch((e) => toast(errorText(e))), false, 'manage'));
  if (!m.system) items.push(menuButton(t('delete'), 'delete', () => deleteDialog(m), true, 'manage'));
  if (!items.length) return;
  const menu = h('div', { class: 'menu with-icons' }, items);
  document.querySelector(`.msg[data-id="${CSS.escape(m.id)}"]`)?.classList.add('menu-open');
  if (point) {
    document.body.append(menu);
    const r = menu.getBoundingClientRect();
    menu.style.left = `${Math.min(point.x, window.innerWidth - r.width - 8)}px`;
    menu.style.top = `${Math.min(point.y, window.innerHeight - r.height - 8)}px`;
  } else {
    placeNear(menu, anchor, false);
  }
}

/**
 * Am roten Ausrufezeichen einer nicht gesendeten Nachricht (failedEl): erneut senden – vom Handy
 * wie dort mit „Erneut senden“, beim Album alle nicht gesendeten Teile – oder löschen.
 */
function openFailedMenu(list, anchor) {
  closeFloating();
  const ids = list.map((x) => x.id);
  const retry = async () => {
    for (const id of ids) {
      try {
        await api.rpc('retry', { message: id });
      } catch (e) {
        toast(errorText(e));
        return;
      }
    }
  };
  const menu = h(
    'div',
    { class: 'menu with-icons failed-menu' },
    // Nicht .menu-info – die ergänzt update.js im ⋮-Menü um Version und Updates.
    h('div', { class: 'menu-title' }, t('not_sent')),
    menuButton(t('retry'), 'send', retry),
    menuButton(t('delete'), 'delete', () => deleteDialog(list[0], ids), true),
  );
  anchor.closest('.msg')?.classList.add('menu-open');
  placeNear(menu, anchor, false);
}

function startReply(m) {
  S.editing = null;
  S.replyTo = m;
  renderComposer();
  document.getElementById('input')?.focus();
}

function startEdit(m) {
  S.replyTo = null;
  S.editing = m;
  renderComposer();
  const input = document.getElementById('input');
  if (input) {
    input.value = m.text || '';
    input.focus();
    input.selectionStart = input.selectionEnd = input.value.length;
    input.dispatchEvent(new Event('input'));
  }
}

async function saveEdit(text) {
  const m = S.editing;
  if (!m) return;
  S.editing = null;
  renderComposer();
  if (!text.trim() || text.trim() === (m.text || '').trim()) return;
  try {
    await api.rpc('edit', { message: m.id, text: text.trim() });
  } catch (e) {
    toast(errorText(e));
  }
}

/** Löschen für mich oder alle; ids = mehrere zugleich (die nicht gesendeten Teile eines Albums). */
function deleteDialog(m, ids = [m.id]) {
  const buttons = [h('button', { onclick: () => overlay.remove() }, t('cancel'))];
  const run = (everyone) => {
    overlay.remove();
    api.rpc('delete', { messages: ids, everyone }).catch((e) => toast(errorText(e)));
  };
  buttons.push(h('button', { class: 'danger', onclick: () => run(false) }, t('delete_for_me')));
  if (m.canRevoke) buttons.push(h('button', { class: 'danger', onclick: () => run(true) }, t('delete_for_everyone')));
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h('div', { class: 'dialog', role: 'dialog' }, h('h3', {}, t('delete_title')), h('p', {}, m.canRevoke ? t('delete_text_everyone') : t('delete_text')), h('div', { class: 'buttons wrap' }, buttons)),
  );
  overlayRoot().append(overlay);
}

/** Weiterleiten an einen oder mehrere Chats (wie in der App mit „Weitergeleitet“). */
function forwardDialog(messages) {
  const chosen = new Set();
  let query = '';
  const list = h('div', { class: 'pick-list' });
  const sendBtn = h('button', { class: 'send', title: t('forward'), disabled: true }, icon('send'));
  const footer = h('div', { class: 'pick-footer' }, h('span', { class: 'pick-names' }), sendBtn);
  const search = h('input', {
    type: 'search',
    placeholder: t('search'),
    oninput: (e) => {
      query = e.target.value.trim().toLowerCase();
      render();
    },
  });
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h('div', { class: 'dialog pick', role: 'dialog' }, h('div', { class: 'pick-head' }, h('h3', {}, t('forward_to')), h('button', { class: 'icon-btn', onclick: () => overlay.remove() }, icon('close'))), h('label', { class: 'search' }, icon('search'), search), list, footer),
  );

  function render() {
    const chats = S.chats.filter((c) => !c.anonymous && (!c.group || c.active) && (!query || c.title.toLowerCase().includes(query)));
    list.replaceChildren(
      ...chats.map((c) =>
        h(
          'label',
          { class: `pick-row${chosen.has(c.id) ? ' on' : ''}` },
          h('input', { type: 'checkbox', checked: chosen.has(c.id), onchange: (e) => { if (e.target.checked) chosen.add(c.id); else chosen.delete(c.id); render(); } }),
          avatar(c.avatarId, 40, c.title, c.id, avatarKind(c)),
          h('span', { class: 'pick-title' }, c.title),
        ),
      ),
    );
    footer.querySelector('.pick-names').textContent = S.chats.filter((c) => chosen.has(c.id)).map((c) => c.title).join(', ');
    sendBtn.disabled = chosen.size === 0;
    footer.classList.toggle('on', chosen.size > 0);
  }

  sendBtn.onclick = async () => {
    overlay.remove();
    try {
      const r = await api.rpc('forward', { messages: messages.map((m) => m.id), chats: [...chosen] });
      toast(r.skipped ? t('forward_partial', { sent: r.sent, skipped: r.skipped }) : t('forwarded_to', { count: chosen.size }));
    } catch (e) {
      toast(errorText(e));
    }
  };
  overlayRoot().append(overlay);
  render();
  search.focus();
}

// ------------------------------------------------------------------ Nachrichteninfo

/**
 * Nachrichteninfo wie bei WhatsApp am Computer in der Leiste rechts: oben die Nachricht auf dem
 * Chat-Hintergrund, darunter im Einzelchat „Gelesen“ und „Zugestellt“ (bei Sprachnachrichten auch
 * „Abgespielt“, bei „Einmal ansehen“ „Geöffnet“), in Gruppen je Mitglied nach Stand geordnet.
 */
function openMessageInfo(m) {
  S.infoMessage = m.id;
  openPanel('msginfo');
}

/** „gerade eben“, „vor 53 Minuten“, „Heute, 14:05“, „Gestern, 14:05“ oder Datum und Uhrzeit; ohne Zeit „–“. */
function infoTime(time) {
  if (!time) return '–';
  const ago = Date.now() - time;
  if (ago < 60000) return t('info_just_now');
  if (ago < 3600000) return t('info_minutes_ago', { count: Math.floor(ago / 60000) });
  const clock = fmtTime.format(time);
  if (sameDay(time, Date.now())) return t('info_today_at', { time: clock });
  if (isYesterday(time)) return t('info_yesterday_at', { time: clock });
  const date = new Date(time).getFullYear() === new Date().getFullYear() ? fmtDayMonth.format(time) : fmtFull.format(time);
  return t('info_date_at', { date, time: clock });
}

/** Noch nicht zugestellt: der Grund vom Handy (neuere Apps), sonst unterwegs über andere Geräte oder wartend. */
function infoPending(x) {
  return MeshDelivery.reasonText(x.pending, x.name, Date.now(), t) || (x.sent ? t('info_in_transit', { time: fmtTime.format(x.sent) }) : t('info_waiting'));
}

/** Darunter klein: seit wann unterwegs, an andere Geräte mitgegeben, Ablauf (nur mit Grund vom Handy). */
function infoPendingDetails(x) {
  const text = MeshDelivery.detailsText(x.pending, Date.now(), t);
  return text ? h('div', { class: 'info-sub info-details' }, text) : null;
}

/** Zugestellt: wie die Nachricht ankam, mit kleinem Symbol (neuere Apps); sonst nichts. */
function infoRoute(x) {
  const text = MeshDelivery.routeText(x.route, t);
  if (!text) return null;
  const name = MeshDelivery.routeIcon(x.route);
  return h('div', { class: 'info-sub info-route' }, name ? icon(name) : null, h('span', {}, text));
}

/** Unter „Noch nicht zugestellt“: wie Nachrichten ohne Server reisen (nur mit Grund vom Handy, sonst wie bisher). */
function infoExplain() {
  return h('div', { class: 'info-sub info-explain' }, t('delivery_explain'));
}

/** Die Nachricht als Blase wie im Chat, auf dem Chat-Hintergrund. */
function infoPreviewEl(m) {
  const count = plainText(m) ? emojiCount(m.text) : 0;
  const content = count ? bigEmojiEl(m, count, false) : bubbleEl(m, false);
  return h('div', { class: 'msginfo-preview' }, h('div', { class: `msg ${m.outgoing ? 'out' : 'in'} first` }, content));
}

/** Symbol zum Stand: blaues Mikrofon (abgespielt), Eins (geöffnet), Häkchen, Uhr. */
function infoIcon(kind) {
  switch (kind) {
    case 'played':
      return icon('mic', 'tick read');
    case 'opened':
      return h('span', { class: 'vo-icon small' }, '1');
    case 'read':
      return tickIcon(STATUS.READ);
    case 'delivered':
      return tickIcon(STATUS.DELIVERED);
    default:
      return tickIcon(STATUS.PENDING);
  }
}

/** Was es zusätzlich zu Gelesen/Zugestellt gibt: bei Sprachnachrichten „Abgespielt“, bei „Einmal ansehen“ „Geöffnet“. */
function infoExtra(m) {
  if (m.viewOnce) return 'opened';
  return m.kind === KIND.VOICE ? 'played' : null;
}

/** Einzelchat: ein Eintrag je Stand mit Zeitpunkt bzw. „–“; bei „Zugestellt“ der Weg bzw. der Grund. */
function infoDirectEls(m, r) {
  const x = r.receipts[0] || {};
  const extra = infoExtra(m);
  const pending = !x.delivered && r.receipts.length > 0;
  const row = (kind, label, time, ...more) =>
    h('div', { class: 'msginfo-status' }, infoIcon(kind), h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, label), h('div', { class: 'info-sub' }, infoTime(time)), ...more));
  return [
    h(
      'div',
      { class: 'info-card msginfo-card' },
      extra ? row(extra, t(extra === 'played' ? 'info_played' : 'info_opened'), x.opened) : null,
      row('read', t('info_read'), x.read),
      pending
        ? row('delivered', t('info_delivered'), x.delivered, h('div', { class: 'info-sub' }, infoPending(x)), infoPendingDetails(x), x.pending ? infoExplain() : null)
        : row('delivered', t('info_delivered'), x.delivered, x.delivered ? infoRoute(x) : null),
    ),
  ];
}

/** Gruppe: Abschnitte „Abgespielt von“/„Geöffnet von“, „Gelesen von“, „Zugestellt an“, „Ausstehend“. */
function infoGroupEls(m, r) {
  const extra = infoExtra(m);
  const stage = (x) => (extra && x.opened ? extra : x.read ? 'read' : x.delivered ? 'delivered' : 'pending');
  const sections = [
    extra ? { kind: extra, title: t(extra === 'played' ? 'info_played_by' : 'info_opened_by'), time: (x) => infoTime(x.opened) } : null,
    { kind: 'read', title: t('info_read_by'), time: (x) => infoTime(x.read) },
    { kind: 'delivered', title: t('info_delivered_to'), time: (x) => infoTime(x.delivered) },
    { kind: 'pending', title: t('info_pending'), time: infoPending },
  ].filter(Boolean);
  const out = sections
    .map((s) => {
      const list = r.receipts.filter((x) => stage(x) === s.kind);
      if (!list.length) return null;
      return h(
        'div',
        { class: 'info-card msginfo-card' },
        h('div', { class: 'msginfo-head' }, infoIcon(s.kind), h('span', {}, s.title)),
        list.map((x) =>
          h(
            'div',
            { class: 'info-row' },
            avatar(x.avatarId, 40, x.name, x.key),
            h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, x.name), h('div', { class: 'info-sub' }, s.time(x)), s.kind === 'pending' ? infoPendingDetails(x) : infoRoute(x)),
          ),
        ),
        s.kind === 'pending' && list.some((x) => x.pending) ? infoExplain() : null,
      );
    })
    .filter(Boolean);
  return out.length ? out : [h('div', { class: 'info-card msginfo-card' }, h('div', { class: 'info-sub' }, t('no_receipts')))];
}

async function renderMessageInfoPanel(panel) {
  const chat = S.open;
  const id = S.infoMessage;
  const m = S.msgs.find((x) => x.id === id);
  if (!m) {
    // Gelöscht oder anderer Chat geöffnet.
    closePanel();
    return;
  }
  const fill = (children) => panel.replaceChildren(panelHead(t('message_info')), h('div', { class: 'panel-body msginfo' }, infoPreviewEl(m), children));
  if (!panel.querySelector('.msginfo')) fill([h('div', { class: 'spinner center' })]);
  try {
    const r = await api.rpc('info', { message: id });
    if (S.open !== chat || S.panel !== 'msginfo' || S.infoMessage !== id) return;
    fill(r.group ? infoGroupEls(m, r) : infoDirectEls(m, r));
  } catch (e) {
    fill([h('div', { class: 'empty-list' }, errorText(e))]);
  }
}

async function reactorsDialog(m) {
  try {
    const r = await api.rpc('reactors', { message: m.id });
    simpleDialog(
      t('reactions'),
      r.reactions.map((x) =>
        h(
          'div',
          { class: 'info-row' },
          avatar(null, 36, x.name, x.key),
          h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, x.mine ? t('you') : x.name), x.mine ? h('div', { class: 'info-sub link', onclick: () => { document.querySelector('.overlay')?.remove(); api.rpc('react', { message: m.id, emoji: null }); } }, t('tap_to_remove')) : null),
          h('span', { class: 'info-emoji' }, x.emoji),
        ),
      ),
    );
  } catch (e) {
    toast(errorText(e));
  }
}

function simpleDialog(title, children) {
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h('div', { class: 'dialog list', role: 'dialog' }, h('div', { class: 'pick-head' }, h('h3', {}, title), h('button', { class: 'icon-btn', onclick: () => overlay.remove() }, icon('close'))), h('div', { class: 'dialog-scroll' }, children)),
  );
  overlayRoot().append(overlay);
  return overlay;
}

// ------------------------------------------------------------------ Umfragen

/** Bis zu drei Profilbilder der zuletzt Wählenden, leicht übereinander – der neueste vorn. */
function voterStack(people) {
  if (!people?.length) return null;
  // Umgekehrt eingefügt und von rechts nach links gelegt: So liegt der neueste links und obenauf.
  return h('span', { class: 'poll-voters' }, [...people].reverse().map((p) => avatar(p.avatarId, 20, p.name, p.key)));
}

/** Zu Ende – vom Ersteller beendet (Endstand da) oder nach der Uhr des Computers abgelaufen? */
function pollEnded(p, now = Date.now()) {
  return !!p.closedAt || (!!p.endsAt && p.endsAt <= now);
}

/** Kalendertage von [from] bis [to] (0 = heute, 1 = morgen). */
function calendarDays(from, to) {
  const a = new Date(from);
  const b = new Date(to);
  a.setHours(0, 0, 0, 0);
  b.setHours(0, 0, 0, 0);
  return Math.round((b - a) / 86400000);
}

/** Zeile unter der Frage wie in der App: „Endet heute um 18:00“, „… morgen um …“, „Endet in 3 Tagen“, „Beendet“, „Endergebnis“. */
function pollStatus(p, now = Date.now()) {
  if (p.closedAt) return t('poll_final');
  if (!p.endsAt) return '';
  if (p.endsAt <= now) return t('poll_ended');
  const days = calendarDays(now, p.endsAt);
  if (days === 0) return t('poll_ends_today', { time: fmtTime.format(p.endsAt) });
  if (days === 1) return t('poll_ends_tomorrow', { time: fmtTime.format(p.endsAt) });
  return t('poll_ends_in_days', { count: days });
}

/** „Beendet am 3. Oktober 2026, 15:40“ bzw. „Endet am …“ für die Abstimmungsdetails; ohne Laufzeit und offen leer. */
function pollEndLine(p, now = Date.now()) {
  const at = (x) => `${fmtFull.format(x)}, ${fmtTime.format(x)}`;
  if (p.closedAt) return t('poll_ended_at', { date: at(p.closedAt) });
  if (p.endsAt && p.endsAt <= now) return t('poll_ended_at', { date: at(p.endsAt) });
  if (p.endsAt) return t('poll_ends_at', { date: at(p.endsAt) });
  return '';
}

/** Zum nächsten Ende (oder um Mitternacht, „heute“/„morgen“) einer gezeigten Umfrage neu zeichnen – auch ohne neue Daten. */
let pollTimer = null;
let pollTimerAt = 0;
function schedulePollRender(p, now = Date.now()) {
  if (p.closedAt || !p.endsAt || p.endsAt <= now) return;
  const midnight = new Date(now);
  midnight.setHours(24, 0, 0, 0);
  const at = Math.min(p.endsAt, midnight.getTime());
  if (pollTimer && pollTimerAt > now && pollTimerAt <= at) return;
  clearTimeout(pollTimer);
  pollTimerAt = at;
  pollTimer = setTimeout(() => {
    pollTimer = null;
    pollTimerAt = 0;
    renderMessages();
  }, Math.max(500, at - now + 50));
}

/** „Umfrage beenden?“ – danach kann niemand mehr abstimmen; das Handy schickt den Endstand an alle im Chat. */
function closePollDialog(m) {
  dialog({
    title: t('poll_close_title'),
    text: t('poll_close_text'),
    confirm: t('poll_close_confirm'),
    danger: true,
    onConfirm: () => api.rpc('pollClose', { message: m.id }).catch((e) => toast(errorText(e))),
  });
}

/**
 * Umfrage in der Blase wie in der App: Frage, Hinweis zur Auswahl, je Antwort Auswahlkreis, Profilbilder
 * und Anzahl, darunter ein dicker Balken (Anteil an allen Stimmen, eigene Wahl in der Akzentfarbe).
 * Unten Uhrzeit und Haken, nach einer Trennlinie „Stimmen ansehen“. Klick stimmt ab bzw. ändert die Stimme.
 * Mit Laufzeit „Endet heute um 18:00“ usw.; zu Ende „Beendet“ bzw. „Endergebnis“, gesperrt, die meisten mit Stern.
 */
function pollEl(m) {
  const p = m.poll;
  const now = Date.now();
  const ended = pollEnded(p, now);
  schedulePollRender(p, now);
  const most = ended ? Math.max(0, ...p.options.map((o) => o.count)) : 0;
  const vote = (index) => {
    if (pollEnded(p)) return;
    const mine = new Set(p.options.map((o, i) => (o.mine ? i : -1)).filter((i) => i >= 0));
    const had = mine.size > 0;
    if (mine.has(index)) mine.delete(index);
    else if (p.multiple) mine.add(index);
    else {
      mine.clear();
      mine.add(index);
    }
    // Sofort zeigen; der richtige Stand kommt gleich vom Handy.
    const me = p.options.flatMap((o) => o.recent || []).find((r) => r.mine) || { key: S.profile?.key, name: S.profile?.name, avatarId: S.profile?.avatarId, mine: true };
    p.options.forEach((o, i) => {
      const was = o.mine;
      o.mine = mine.has(i);
      o.count += (o.mine ? 1 : 0) - (was ? 1 : 0);
      const others = (o.recent || []).filter((r) => !r.mine);
      o.recent = (o.mine ? [me, ...others] : others).slice(0, 3);
    });
    p.voters += (mine.size > 0 ? 1 : 0) - (had ? 1 : 0);
    renderMessages();
    api.rpc('vote', { message: m.id, choices: [...mine] }).catch((e) => toast(errorText(e)));
  };
  return h(
    'div',
    { class: 'poll' },
    h('div', { class: 'poll-q' }, m.text || ''),
    h('div', { class: 'poll-hint' }, icon(ended ? 'lock' : 'checks'), ended ? pollStatus(p, now) : p.multiple ? t('poll_multiple') : t('poll_single')),
    !ended && p.endsAt ? h('div', { class: 'poll-hint poll-ends-line' }, icon('schedule'), pollStatus(p, now)) : null,
    p.options.map((o, i) =>
      h(
        'button',
        { class: `poll-opt${o.mine ? ' mine' : ''}`, role: p.multiple ? 'checkbox' : 'radio', 'aria-checked': o.mine ? 'true' : 'false', disabled: m.deleted || ended, onclick: () => vote(i) },
        h('span', { class: 'poll-mark' }, o.mine ? icon('check') : null),
        h(
          'span',
          { class: 'poll-body' },
          h(
            'span',
            { class: 'poll-line' },
            h('span', { class: 'poll-text' }, o.text),
            voterStack(o.recent),
            most > 0 && o.count === most ? h('span', { class: 'poll-star', title: t('poll_leading') }, icon('star')) : null,
            h('span', { class: 'poll-count' }, String(o.count)),
          ),
          h('span', { class: 'poll-bar' }, h('i', { style: { width: `${p.voters ? Math.min(100, (o.count / p.voters) * 100) : 0}%` } })),
        ),
      ),
    ),
    h('div', { class: 'poll-foot' }, metaEl(m)),
    h('button', { class: 'poll-votes', onclick: () => votersDialog(m) }, t('view_votes')),
  );
}

/** Zeitpunkt einer Stimme wie in der App: „gerade eben“, „vor 5 Min.“, heute die Uhrzeit, „Gestern, 14:05“, sonst Datum. */
function voteTime(at, now = Date.now()) {
  const ago = now - at;
  if (ago < 60000) return t('just_now');
  if (ago < 3600000) return t('minutes_ago', { count: Math.floor(ago / 60000) });
  if (sameDay(at, now)) return fmtTime.format(at);
  if (isYesterday(at)) return t('yesterday_at', { time: fmtTime.format(at) });
  return `${fmtShort.format(at)}, ${fmtTime.format(at)}`;
}

/** Offene „Abstimmungsdetails“: Nachricht, zuletzt gesehener Stand der Umfrage und Neuladen. */
let openVotes = null;

/** Stand einer Umfrage aus der Nachricht – ändert er sich, sind neue Stimmen da. */
const pollSignature = (m) => JSON.stringify(m?.poll ?? null);

/**
 * „Abstimmungsdetails“ wie in der App: die Frage, je Antwort die Anzahl (Stern bei den meisten) und wer
 * wann gewählt hat. Bleibt offen live: Neue Stimmen (Ereignis „messages“, pollMessages) laden nach; nur
 * geänderte Antworten werden ersetzt, die Bildlaufposition bleibt, Zeitangaben laufen weiter.
 */
async function votersDialog(m) {
  let r;
  try {
    r = await api.rpc('votes', { message: m.id });
  } catch (e) {
    toast(errorText(e));
    return;
  }
  const question = h('div', { class: 'votes-question' });
  const endLine = h('div', { class: 'votes-end' });
  // Eigene, offene Umfrage: unten „Umfrage beenden“ (ab Stufe 6 auf dem Handy).
  const closeRow = h('div', { class: 'votes-close-row' }, h('button', { class: 'votes-close', onclick: () => closePollDialog(m) }, t('poll_close')));
  const overlay = simpleDialog(t('poll_details'), [question]);
  overlay.querySelector('.dialog').classList.add('votes-dialog');
  const scroll = overlay.querySelector('.dialog-scroll');
  let cards = [];
  let shown = '';
  const render = () => {
    const now = Date.now();
    const json = JSON.stringify(r);
    if (json !== shown) {
      shown = json;
      question.textContent = r.question || m.text || '';
      const most = Math.max(0, ...r.options.map((o) => o.voters.length));
      const top = scroll.scrollTop;
      // Je Antwort eine Karte; unveränderte bleiben stehen (kein Flackern der Profilbilder).
      cards = r.options.map((o, i) => {
        const key = JSON.stringify([o, most > 0 && o.voters.length === most]);
        return cards[i]?.key === key ? cards[i] : { key, el: votesCard(o, most) };
      });
      scroll.replaceChildren(question, endLine, ...cards.map((c) => c.el), closeRow);
      scroll.scrollTop = top;
    }
    endLine.textContent = pollEndLine(r, now);
    endLine.hidden = !endLine.textContent;
    closeRow.hidden = !(r.canClose && canUse('pollEnd'));
    scroll.querySelectorAll('.votes-row').forEach((row) => {
      const at = Number(row.dataset.at);
      row.querySelector('.info-sub').textContent = voteTime(at, now);
    });
  };
  render();
  let busy = false;
  let again = false;
  const refresh = async () => {
    if (busy) {
      again = true;
      return;
    }
    busy = true;
    try {
      do {
        again = false;
        r = await api.rpc('votes', { message: m.id });
        if (overlay.isConnected) render();
      } while (again && overlay.isConnected);
    } catch {
      // Nicht mehr da oder Handy weg: der zuletzt gezeigte Stand bleibt stehen.
    } finally {
      busy = false;
    }
  };
  openVotes = { id: m.id, signature: pollSignature(S.msgs.find((x) => x.id === m.id) || m), overlay, refresh };
  // „gerade eben“ und „vor N Min.“ laufen weiter, solange die Details offen sind (wie in der App).
  const clock = setInterval(() => (overlay.isConnected ? render() : clearInterval(clock)), 20000);
}

function votesCard(o, most) {
  return h(
    'div',
    { class: 'votes-card' },
    h(
      'div',
      { class: 'votes-head' },
      h('b', {}, o.text),
      most > 0 && o.voters.length === most ? h('span', { class: 'votes-star', title: t('poll_leading') }, icon('star')) : null,
      h('span', { class: 'votes-count' }, t('votes_n', { count: o.voters.length })),
    ),
    o.voters.map((v) =>
      h(
        'div',
        { class: 'votes-row', 'data-at': String(v.at) },
        avatar(v.avatarId, 36, v.name, v.key),
        h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, v.mine ? t('you') : v.name)),
        h('span', { class: 'info-sub' }, voteTime(v.at)),
      ),
    ),
  );
}

/**
 * Neue Nachrichtenliste des offenen Chats: Hat sich die Umfrage der offenen Abstimmungsdetails geändert,
 * neu laden. Liegt sie außerhalb der mitgeschickten neuesten Nachrichten, bei jedem Ereignis nachsehen –
 * gezeichnet wird ohnehin nur, wenn sich etwas geändert hat.
 */
function pollMessages(messages) {
  const open = openVotes;
  if (!open) return;
  if (!open.overlay.isConnected) {
    openVotes = null;
    return;
  }
  const m = messages.find((x) => x.id === open.id);
  if (m) {
    const signature = pollSignature(m);
    if (signature === open.signature) return;
    open.signature = signature;
  }
  open.refresh();
}

/**
 * „Abstimmung erstellen“ wie in der App: Frage, Antworten in umrandeten Feldern – sobald man ins letzte
 * tippt, kommt darunter ein neues (bis 12) –, am Griff umsortieren, mit × entfernen, mehrere Antworten
 * erlauben und runder Senden-Knopf (erst mit Frage und zwei Antworten aktiv). Schließen (×, Escape,
 * Klick daneben) fragt mit Eingabe erst „Umfrage verwerfen?“.
 */
function pollDialog() {
  const chat = S.open;
  if (!chat) return;
  closeFloating();
  const MAX = 12;
  const options = ['', ''];
  let dragFrom = -1;
  const question = h('input', { type: 'text', class: 'poll-input', maxlength: '255', placeholder: t('poll_question') });
  const list = h('div', { class: 'poll-fields' });
  const multi = h('input', { type: 'checkbox', class: 'switch', role: 'switch', checked: true });
  // „Endet“ wie in der App: Nie, Laufzeiten ab dem Senden oder ein eigener Zeitpunkt – nur, wenn das Handy es kann (Stufe 6).
  const HOUR = 3600000;
  const ends = h(
    'select',
    { class: 'poll-ends-select', 'aria-label': t('poll_ends') },
    [
      ['never', t('poll_ends_never')],
      [String(HOUR), t('poll_ends_hour')],
      [String(24 * HOUR), t('poll_ends_day')],
      [String(72 * HOUR), t('poll_ends_3days')],
      [String(168 * HOUR), t('poll_ends_week')],
      ['custom', t('poll_ends_custom')],
    ].map(([value, label]) => h('option', { value }, label)),
  );
  const localValue = (ms) => {
    const d = new Date(ms - new Date(ms).getTimezoneOffset() * 60000);
    return d.toISOString().slice(0, 16);
  };
  const custom = h('input', { type: 'datetime-local', class: 'poll-input poll-ends-custom', hidden: true, 'aria-label': t('poll_ends_custom') });
  const endError = h('div', { class: 'poll-ends-error', hidden: true }, t('poll_ends_past'));
  ends.onchange = () => {
    custom.hidden = ends.value !== 'custom';
    if (!custom.hidden) {
      custom.min = localValue(Date.now());
      if (!custom.value) custom.value = localValue(Date.now() + HOUR);
    }
    endError.hidden = true;
  };
  custom.oninput = () => {
    endError.hidden = true;
  };
  const endsRow = canUse('pollEnd') ? [h('label', { class: 'poll-ends' }, h('span', {}, t('poll_ends')), ends), custom, endError] : [];
  /** Ende in ms nach der Uhr des Computers; null = ohne, NaN = eigener Zeitpunkt ungültig oder vorbei. */
  const endsAt = () => {
    if (!canUse('pollEnd') || ends.value === 'never') return null;
    const now = Date.now();
    if (ends.value === 'custom') {
      const at = new Date(custom.value).getTime();
      return Number.isFinite(at) && at > now ? at : NaN;
    }
    return now + Number(ends.value);
  };
  const send = h('button', { class: 'poll-send', title: t('send'), 'aria-label': t('send'), disabled: true }, icon('send'));
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.requestClose() },
    h(
      'div',
      { class: 'dialog list poll-dialog', role: 'dialog' },
      h('div', { class: 'pick-head' }, h('h3', {}, t('create_poll')), h('button', { class: 'icon-btn', onclick: () => overlay.requestClose() }, icon('close'))),
      h(
        'div',
        { class: 'dialog-scroll' },
        h('div', { class: 'poll-label' }, t('poll_question_label')),
        question,
        h('div', { class: 'poll-label' }, t('poll_options')),
        list,
        h('label', { class: 'poll-switch' }, h('span', {}, t('poll_allow_multiple')), multi),
        endsRow,
      ),
      h('div', { class: 'poll-send-row' }, send),
    ),
  );
  const clean = () => [...new Set(options.map((o) => o.trim()).filter(Boolean))];
  // Wie bei WhatsApp: Mit Eingabe erst nachfragen; Abbrechen kehrt ins Feld von vorher zurück.
  overlay.requestClose = () => {
    if (!question.value.trim() && !options.some((o) => o.trim())) {
      overlay.remove();
      return;
    }
    const focused = document.activeElement;
    const ask = dialog({ title: t('poll_discard_title'), confirm: t('poll_discard'), danger: true, onConfirm: () => overlay.remove(), onCancel: () => focused?.focus() });
    ask.requestClose = () => {
      ask.remove();
      focused?.focus();
    };
    // Fokus aus dem Feld darunter – sonst tippte man dort weiter; Enter bricht ab, verwirft also nichts.
    ask.querySelector('.buttons button')?.focus();
  };
  const update = () => {
    send.disabled = !(question.value.trim() && clean().length >= 2);
  };
  /** Unten genau ein leeres Feld (bis zur Höchstzahl), mindestens zwei Felder. */
  const normalize = () => {
    while (options.length > 2 && !options.at(-1).trim() && !options.at(-2).trim()) options.pop();
    if (options.at(-1).trim() && options.length < MAX) options.push('');
  };
  function remove(i) {
    if (options.length > 2) options.splice(i, 1);
    else options[i] = '';
    normalize();
    render();
  }
  function render(focus = -1) {
    list.replaceChildren(
      ...options.map((value, i) => {
        const filled = !!value.trim();
        const input = h('input', {
          type: 'text',
          class: 'poll-input',
          maxlength: '100',
          placeholder: t('poll_add'),
          value,
          oninput: (e) => {
            const before = options.length;
            options[i] = e.target.value;
            normalize();
            // Neues oder weggefallenes Feld, Griff und × erscheinen oder verschwinden: neu aufbauen, Fokus bleibt.
            if (options.length !== before || filled !== !!e.target.value.trim()) render(i);
            update();
          },
          onblur: () => {
            // Ein geleertes Feld mitten in der Liste verschwindet beim Verlassen.
            if (i < options.length - 1 && !options[i]?.trim() && options.length > 2) {
              options.splice(i, 1);
              normalize();
              setTimeout(() => render(), 0);
            }
          },
        });
        const row = h(
          'div',
          { class: `poll-field${filled ? ' filled' : ''}` },
          input,
          filled ? h('button', { class: 'icon-btn', title: t('remove'), onclick: () => remove(i) }, icon('close')) : null,
          filled
            ? h(
                'span',
                {
                  class: 'poll-grip',
                  title: t('poll_reorder'),
                  // Nur am Griff ziehbar – sonst ließe sich im Feld kein Text mehr mit der Maus markieren.
                  onmousedown: () => row.setAttribute('draggable', 'true'),
                  onmouseup: () => row.removeAttribute('draggable'),
                },
                icon('drag'),
              )
            : null,
        );
        // Beim Ziehen zählt die aktuelle Stelle der Zeile, nicht die beim Aufbauen.
        const at = () => [...list.children].indexOf(row);
        row.addEventListener('dragstart', (e) => {
          dragFrom = at();
          row.classList.add('dragging');
          e.dataTransfer.effectAllowed = 'move';
        });
        row.addEventListener('dragend', () => {
          dragFrom = -1;
          render();
        });
        row.addEventListener('dragover', (e) => {
          const to = at();
          // Nur zwischen ausgefüllten Antworten; das leere Feld bleibt unten.
          if (dragFrom < 0 || !options[to]?.trim()) return;
          e.preventDefault();
          if (to === dragFrom) return;
          const [moved] = options.splice(dragFrom, 1);
          options.splice(to, 0, moved);
          // Zeilen nur umhängen statt neu bauen – sonst bricht der Browser das Ziehen ab.
          const rows = [...list.children];
          list.insertBefore(rows[dragFrom], to > dragFrom ? rows[to].nextSibling : rows[to]);
          dragFrom = to;
        });
        // Ablegen fügt sonst Text ins Feld darunter ein.
        row.addEventListener('drop', (e) => e.preventDefault());
        return row;
      }),
    );
    if (focus >= 0) {
      const input = list.querySelectorAll('input')[focus];
      input?.focus();
      input?.setSelectionRange(input.value.length, input.value.length);
    }
    update();
  }
  question.oninput = update;
  send.onclick = async () => {
    const end = endsAt();
    if (Number.isNaN(end)) {
      endError.hidden = false;
      custom.focus();
      return;
    }
    overlay.remove();
    try {
      await api.rpc('poll', { chat, question: question.value.trim(), options: clean(), multiple: multi.checked, ...(end ? { endsAt: end } : {}) });
    } catch (e) {
      toast(errorText(e));
    }
  };
  overlayRoot().append(overlay);
  render();
  question.focus();
}


// ---- src/renderer/panels.js ----
'use strict';
/* global api, S, h, icon, t, toast, errorText, closeFloating, placeNear, dialog, avatar, currentChat, openChat, renderSidebar,
   renderMessages, renderMain, fmtTime, chatTime, overlayRoot, loadAvatar, pickAndSend, KIND, b64ToBlob, loadMedia, scrollToMessage, duration,
   renderStarredPanel, renderScheduledPanel, pauseVideos, renderMessageInfoPanel, infoTitle, MeshTextFormat */

/*
 * Alles rund um die Chats: Menü im Chatkopf, Info-Leiste rechts (Kontakt, Gruppe mit Mitgliedern
 * bzw. Broadcast-Liste mit Empfängern), Suche im Chat und über alle Chats, neuer Chat, neue Gruppe,
 * neuer Broadcast und der Status.
 */

const TIMERS = [0, 24 * 3600000, 7 * 24 * 3600000, 90 * 24 * 3600000];
/** Höchstens so viele Empfänger je Broadcast-Liste (wie in der App). */
const BROADCAST_MAX = 256;
const STORY_BACKGROUNDS = ['#0078D4', '#7B47B8', '#1F7A72', '#B23A6B', '#E65100', '#2E7D4F', '#37474F', '#C2185B', '#5C6BC0', '#8D6E63'];
const STORY_SHOW_MS = 6000;
const STORY_KIND = { IMAGE: 0, VIDEO: 1, TEXT: 2 };
/** Breite eines Handys (dp), auf die sich Schrift und Rand des Textstatus beziehen – der Rahmen hier rechnet um. */
const STORY_PHONE_WIDTH = 400;

function timerLabel(ms) {
  if (!ms) return t('off');
  if (ms === TIMERS[1]) return t('timer_24h');
  if (ms === TIMERS[2]) return t('timer_7d');
  return t('timer_90d');
}

/** Kurz-ID in Vierergruppen wie in der App: „B140 A32E 852A F634“. */
function shortIdText(id) {
  return String(id || '').toUpperCase().replace(/(.{4})(?=.)/g, '$1 ');
}

// ------------------------------------------------------------------ Menü im Chatkopf

function openChatMenu(anchor) {
  closeFloating();
  const c = currentChat();
  if (!c) return;
  const item = (label, fn, danger = false) => h('button', { class: danger ? 'danger' : '', onclick: () => { closeFloating(); fn(); } }, label);
  const set = (params) => api.rpc('chatSet', { chat: c.id, ...params }).catch((e) => toast(errorText(e)));
  if (c.broadcast) {
    // Broadcast-Liste: Es kommt nichts herein, und es gilt die Nachrichtendauer der Einzelchats.
    const broadcastItems = [
      item(t('broadcast_info'), () => openPanel('info')),
      item(t('search_in_chat'), () => openPanel('search')),
      item(c.pinned ? t('unpin') : t('pin'), () => set({ pinned: !c.pinned })),
      item(c.favorite ? t('remove_favorite') : t('add_favorite'), () => set({ favorite: !c.favorite })),
      item(t('clear_chat'), () => dialog({ title: t('clear_chat_title'), text: t('clear_chat_text'), confirm: t('clear_chat'), danger: true, onConfirm: () => api.rpc('clearChat', { chat: c.id }).catch((e) => toast(errorText(e))) }), true),
      item(t('delete_broadcast'), () => deleteBroadcastDialog(c), true),
    ];
    placeNear(h('div', { class: 'menu' }, broadcastItems), anchor, false);
    return;
  }
  const items = [
    item(c.group ? t('group_info') : t('contact_info'), () => openPanel('info')),
    item(t('search_in_chat'), () => openPanel('search')),
    item(c.muted ? t('unmute') : t('mute'), () => set({ muted: !c.muted })),
    item(c.pinned ? t('unpin') : t('pin'), () => set({ pinned: !c.pinned })),
    item(c.favorite ? t('remove_favorite') : t('add_favorite'), () => set({ favorite: !c.favorite })),
  ];
  if (!c.group || (c.active && c.admin)) items.push(item(t('disappearing'), () => timerDialog(c)));
  items.push(item(t('clear_chat'), () => dialog({ title: t('clear_chat_title'), text: t('clear_chat_text'), confirm: t('clear_chat'), danger: true, onConfirm: () => api.rpc('clearChat', { chat: c.id }).catch((e) => toast(errorText(e))) }), true));
  if (!c.group) {
    items.push(item(c.blocked ? t('unblock') : t('block'), () => blockDialog(c), !c.blocked));
  } else if (c.active) {
    items.push(item(t('leave_group'), () => dialog({ title: t('leave_group_title', { name: c.title }), text: t('leave_group_text'), confirm: t('leave_group'), danger: true, onConfirm: () => api.rpc('group', { chat: c.id, action: 'leave' }).catch((e) => toast(errorText(e))) }), true));
  }
  items.push(
    item(t('delete_chat'), () => dialog({ title: t('delete_chat_title'), text: t('delete_chat_text'), confirm: t('delete_chat'), danger: true, onConfirm: () => api.rpc('deleteChat', { chat: c.id }).then(() => closeChatAfterDelete(c.id)).catch((e) => toast(errorText(e))) }), true),
  );
  placeNear(h('div', { class: 'menu' }, items), anchor, false);
}

function closeChatAfterDelete(id) {
  if (S.open !== id) return;
  S.open = null;
  S.msgs = [];
  S.panel = null;
  renderMain();
}

function blockDialog(c) {
  dialog({
    title: c.blocked ? t('unblock_title', { name: c.title }) : t('block_title', { name: c.title }),
    text: c.blocked ? t('unblock_text') : t('block_text'),
    confirm: c.blocked ? t('unblock') : t('block'),
    danger: !c.blocked,
    onConfirm: () => api.rpc('block', { key: c.peerKey, blocked: !c.blocked }).catch((e) => toast(errorText(e))),
  });
}

function timerDialog(c) {
  let value = c.disappearing || 0;
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog', role: 'dialog' },
      h('h3', {}, t('disappearing')),
      h('p', {}, t('disappearing_text')),
      h('div', { class: 'radio-list' }, TIMERS.map((ms) => h('label', { class: 'radio-row' }, h('input', { type: 'radio', name: 'timer', checked: ms === value, onchange: () => { value = ms; } }), h('span', {}, timerLabel(ms))))),
      h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel')), h('button', { onclick: () => { overlay.remove(); api.rpc('chatSet', { chat: c.id, disappearing: value }).catch((e) => toast(errorText(e))); } }, t('ok'))),
    ),
  );
  overlayRoot().append(overlay);
}

// ------------------------------------------------------------------ Leiste rechts

function openPanel(kind) {
  S.panel = kind;
  S.chatSearch = { query: '', hits: [] };
  renderPanel();
  if (kind === 'search') setTimeout(() => document.getElementById('chat-search')?.focus(), 0);
}

function closePanel() {
  S.panel = null;
  renderPanel();
}

/** Info bzw. Suche neben dem Gespräch (wie WhatsApp am Computer). */
async function renderPanel() {
  const app = document.querySelector('.app');
  let panel = document.getElementById('panel');
  if (!S.panel || !S.open) {
    panel?.remove();
    app?.classList.remove('with-panel');
    return;
  }
  if (!panel) {
    panel = h('aside', { class: 'panel', id: 'panel' });
    app?.append(panel);
  }
  app?.classList.add('with-panel');
  if (S.panel === 'search') {
    renderSearchPanel(panel);
    return;
  }
  if (S.panel === 'starred') {
    renderStarredPanel(panel);
    return;
  }
  if (S.panel === 'scheduled') {
    renderScheduledPanel(panel);
    return;
  }
  if (S.panel === 'msginfo') {
    renderMessageInfoPanel(panel);
    return;
  }
  const chat = S.open;
  panel.replaceChildren(panelHead(infoTitle(currentChat())), h('div', { class: 'panel-body' }, h('div', { class: 'spinner center' })));
  try {
    const info = await api.rpc('chatInfo', { chat });
    if (S.open !== chat || S.panel !== 'info') return;
    panel.replaceChildren(panelHead(infoTitle(info)), info.broadcast ? broadcastInfoEl(info) : info.group ? groupInfoEl(info) : contactInfoEl(info));
  } catch (e) {
    panel.replaceChildren(panelHead(t('contact_info')), h('div', { class: 'panel-body empty-list' }, errorText(e)));
  }
}

/** „Markierte Nachrichten“ in der Chatinfo – öffnet sie in der Leiste rechts. */
function starredAction() {
  return h('button', { class: 'info-action', onclick: () => openPanel('starred') }, icon('star'), h('span', {}, t('starred_messages')));
}

function panelHead(title) {
  return h('div', { class: 'panel-head' }, h('button', { class: 'icon-btn', title: t('close'), onclick: closePanel }, icon('close')), h('h3', {}, title));
}

function contactInfoEl(info) {
  const c = currentChat();
  const name = info.alias || info.name || c?.title || '';
  return h(
    'div',
    { class: 'panel-body' },
    h(
      'div',
      { class: 'info-hero' },
      avatar(info.avatarId, 200, name, info.key),
      h('h2', {}, name),
      info.alias && info.name && info.alias !== info.name ? h('div', { class: 'info-sub' }, `~${info.name}`) : null,
      h('div', { class: 'info-id' }, shortIdText(info.shortId)),
      h('div', { class: 'info-badges' }, info.verified ? h('span', { class: 'chip ok' }, icon('check'), t('verified')) : null, !info.saved ? h('span', { class: 'chip' }, t('not_in_contacts')) : null),
    ),
    info.about ? h('div', { class: 'info-card' }, h('div', { class: 'info-label' }, t('about')), h('div', {}, info.about)) : null,
    h('div', { class: 'info-card' }, h('button', { class: 'info-action', onclick: () => timerDialog(c) }, icon('timer'), h('span', {}, t('disappearing')), h('span', { class: 'info-value' }, timerLabel(info.disappearing))), starredAction()),
    info.groups?.length
      ? h(
          'div',
          { class: 'info-card' },
          h('div', { class: 'info-label' }, t('groups_in_common', { count: info.groups.length })),
          info.groups.map((g) => h('button', { class: 'member-row', onclick: () => openChat(g.id) }, avatar(g.avatarId, 40, g.title, g.id, true), h('span', {}, g.title || t('group')))),
        )
      : null,
    h('div', { class: 'info-card' }, h('button', { class: 'info-action danger', onclick: () => blockDialog({ ...c, blocked: info.blocked }) }, icon('block'), h('span', {}, info.blocked ? t('unblock') : t('block')))),
  );
}

function groupInfoEl(info) {
  const c = currentChat();
  const members = [...info.members].sort((a, b) => (b.me - a.me) || (b.admin - a.admin) || a.name.localeCompare(b.name));
  return h(
    'div',
    { class: 'panel-body' },
    h(
      'div',
      { class: 'info-hero' },
      avatar(info.avatarId, 200, info.title, c?.id, true),
      h('h2', {}, info.title),
      h('div', { class: 'info-sub' }, t('group_members', { count: info.members.length })),
      info.admin && info.active ? h('button', { class: 'link-btn', onclick: () => renameDialog(c, info.title) }, t('rename_group')) : null,
    ),
    h('div', { class: 'info-card' }, h('button', { class: 'info-action', disabled: !(info.admin && info.active), onclick: () => timerDialog(c) }, icon('timer'), h('span', {}, t('disappearing')), h('span', { class: 'info-value' }, timerLabel(info.disappearing))), starredAction()),
    h(
      'div',
      { class: 'info-card' },
      h('div', { class: 'info-label' }, t('group_members', { count: info.members.length })),
      info.admin && info.active ? h('button', { class: 'member-row add', onclick: () => addMembersDialog(c, info) }, h('span', { class: 'round-icon' }, icon('add')), h('span', {}, t('add_members'))) : null,
      members.map((mm) => {
        const row = h(
          'div',
          { class: 'member-row' },
          avatar(mm.avatarId, 40, mm.name, mm.key),
          h('div', { class: 'member-body' }, h('div', {}, mm.me ? t('you') : mm.name), mm.about ? h('div', { class: 'info-sub' }, mm.about) : null),
          mm.admin ? h('span', { class: 'chip' }, t('admin')) : null,
        );
        if (info.admin && info.active && !mm.me) {
          row.classList.add('clickable');
          row.onclick = (e) => {
            e.stopPropagation();
            memberMenu(c, mm, e.currentTarget);
          };
        }
        return row;
      }),
    ),
    info.active
      ? h('div', { class: 'info-card' }, h('button', { class: 'info-action danger', onclick: () => dialog({ title: t('leave_group_title', { name: info.title }), text: t('leave_group_text'), confirm: t('leave_group'), danger: true, onConfirm: () => api.rpc('group', { chat: c.id, action: 'leave' }).then(() => renderPanel()).catch((e) => toast(errorText(e))) }) }, icon('back'), h('span', {}, t('leave_group'))))
      : h('div', { class: 'info-card info-sub' }, t('not_a_member')),
  );
}

/** Broadcast-Info: Name, Empfänger (hinzufügen, entfernen), Hinweis zur Zustellung, Liste löschen. */
function broadcastInfoEl(info) {
  // Neue Liste, die noch nicht in der Chatliste angekommen ist: Was es braucht, steht in der Info.
  const c = currentChat() || { id: S.open, title: info.title, broadcast: true };
  const run = (params) => api.rpc('broadcast', { chat: c.id, ...params }).then(() => renderPanel()).catch((e) => toast(errorText(e)));
  return h(
    'div',
    { class: 'panel-body' },
    h(
      'div',
      { class: 'info-hero' },
      avatar(null, 200, info.title, c.id, 'broadcast'),
      h('h2', {}, info.title),
      // Heißt die Liste automatisch „3 Empfänger“, steht die Zahl schon im Namen.
      h('div', { class: 'info-sub' }, info.name ? `${t('broadcast_list')} · ${t('broadcast_recipients', { count: info.recipients.length })}` : t('broadcast_list')),
      h('button', { class: 'link-btn', onclick: () => renameBroadcastDialog(c, info) }, t('rename_broadcast')),
    ),
    h('div', { class: 'info-card' }, starredAction()),
    h(
      'div',
      { class: 'info-card' },
      h('div', { class: 'info-label' }, t('broadcast_recipients', { count: info.recipients.length })),
      h('button', { class: 'member-row add', onclick: () => addRecipientsDialog(c, info) }, h('span', { class: 'round-icon' }, icon('add')), h('span', {}, t('add_recipients'))),
      info.recipients.map((r) => {
        const row = h(
          'div',
          { class: 'member-row clickable' },
          avatar(r.avatarId, 40, r.name, r.key),
          h('div', { class: 'member-body' }, h('div', {}, r.name), r.about ? h('div', { class: 'info-sub' }, r.about) : null),
        );
        row.onclick = (e) => {
          e.stopPropagation();
          closeFloating();
          placeNear(
            h(
              'div',
              { class: 'menu' },
              h('button', { onclick: () => { closeFloating(); startChatWith(r.key); } }, t('message_to', { name: r.name })),
              h('button', { class: 'danger', onclick: () => { closeFloating(); dialog({ title: t('remove_recipient_title', { name: r.name }), text: '', confirm: t('remove'), danger: true, onConfirm: () => run({ action: 'remove', key: r.key }) }); } }, t('remove')),
            ),
            e.currentTarget,
            false,
          );
        };
        return row;
      }),
    ),
    h('div', { class: 'info-card info-sub' }, t('broadcast_hint')),
    h('div', { class: 'info-card' }, h('button', { class: 'info-action danger', onclick: () => deleteBroadcastDialog(c) }, icon('delete'), h('span', {}, t('delete_broadcast')))),
  );
}

function renameBroadcastDialog(c, info) {
  const input = h('input', { type: 'text', class: 'field', value: info.name || '', maxlength: '64', placeholder: info.autoName });
  const save = () => {
    overlay.remove();
    api.rpc('broadcast', { chat: c.id, action: 'rename', name: input.value }).then(() => renderPanel()).catch((e) => toast(errorText(e)));
  };
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog', role: 'dialog' },
      h('h3', {}, t('rename_broadcast')),
      input,
      h('p', { class: 'info-sub' }, t('broadcast_name_auto', { name: info.autoName })),
      h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel')), h('button', { onclick: save }, t('ok'))),
    ),
  );
  input.onkeydown = (e) => {
    if (e.key === 'Enter') save();
  };
  overlayRoot().append(overlay);
  input.focus();
  input.select();
}

function deleteBroadcastDialog(c) {
  dialog({
    title: t('delete_broadcast_title', { name: c.title }),
    text: t('delete_broadcast_text'),
    confirm: t('delete_broadcast'),
    danger: true,
    onConfirm: () => api.rpc('broadcast', { chat: c.id, action: 'delete' }).then(() => closeChatAfterDelete(c.id)).catch((e) => toast(errorText(e))),
  });
}

async function addRecipientsDialog(c, info) {
  try {
    const { contacts } = await api.rpc('contacts');
    const inList = new Set(info.recipients.map((r) => r.key));
    pickContacts(
      t('add_recipients'),
      contacts.filter((x) => !inList.has(x.key) && !x.blocked),
      async (keys) => {
        await api.rpc('broadcast', { chat: c.id, action: 'add', keys });
        renderPanel();
      },
      t('add'),
      { max: info.max - info.recipients.length, limit: info.max },
    );
  } catch (e) {
    toast(errorText(e));
  }
}

function memberMenu(c, mm, anchor) {
  closeFloating();
  const run = (params) => api.rpc('group', { chat: c.id, ...params }).then(() => renderPanel()).catch((e) => toast(errorText(e)));
  placeNear(
    h(
      'div',
      { class: 'menu' },
      h('button', { onclick: () => { closeFloating(); run({ action: 'admin', key: mm.key, admin: !mm.admin }); } }, mm.admin ? t('dismiss_admin') : t('make_admin')),
      h('button', { class: 'danger', onclick: () => { closeFloating(); dialog({ title: t('remove_member_title', { name: mm.name }), text: '', confirm: t('remove'), danger: true, onConfirm: () => run({ action: 'remove', key: mm.key }) }); } }, t('remove_member')),
    ),
    anchor,
    false,
  );
}

function renameDialog(c, current) {
  const input = h('input', { type: 'text', class: 'field', value: current, maxlength: '80' });
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h('div', { class: 'dialog', role: 'dialog' }, h('h3', {}, t('rename_group')), input, h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel')), h('button', { onclick: () => { overlay.remove(); api.rpc('group', { chat: c.id, action: 'rename', name: input.value }).then(() => renderPanel()).catch((e) => toast(errorText(e))); } }, t('ok')))),
  );
  overlayRoot().append(overlay);
  input.focus();
  input.select();
}

async function addMembersDialog(c, info) {
  try {
    const { contacts } = await api.rpc('contacts');
    const inGroup = new Set(info.members.map((m) => m.key));
    pickContacts(t('add_members'), contacts.filter((x) => !inGroup.has(x.key) && !x.blocked), async (keys) => {
      await api.rpc('group', { chat: c.id, action: 'add', keys });
      renderPanel();
    });
  } catch (e) {
    toast(errorText(e));
  }
}

/**
 * Kontakte auswählen (Gruppe anlegen, Mitglieder hinzufügen, neuer Broadcast). options.max begrenzt
 * die Auswahl, options.counter zeigt „3 von 256 ausgewählt“ (Grenze options.limit), options.hint
 * steht über der Liste.
 */
function pickContacts(title, contacts, onDone, confirmLabel = t('add'), options = {}) {
  const chosen = new Set();
  let query = '';
  const max = options.max ?? Infinity;
  const list = h('div', { class: 'pick-list' });
  const okBtn = h('button', { class: 'send', title: confirmLabel, disabled: true }, icon('check'));
  const counter = options.counter ? h('div', { class: 'info-sub' }) : null;
  const search = h('input', { type: 'search', placeholder: t('search'), oninput: (e) => { query = e.target.value.trim().toLowerCase(); render(); } });
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog pick', role: 'dialog' },
      h('div', { class: 'pick-head' }, h('div', {}, h('h3', {}, title), counter), h('button', { class: 'icon-btn', onclick: () => overlay.remove() }, icon('close'))),
      h('label', { class: 'search' }, icon('search'), search),
      options.hint ? h('p', { class: 'pick-hint' }, options.hint) : null,
      list,
      h('div', { class: 'pick-footer on' }, h('span', { class: 'pick-names' }), okBtn),
    ),
  );
  function render() {
    const visible = contacts.filter((x) => !query || x.name.toLowerCase().includes(query));
    list.replaceChildren(
      ...(visible.length
        ? visible.map((x) =>
            h(
              'label',
              { class: `pick-row${chosen.has(x.key) ? ' on' : ''}` },
              h('input', {
                type: 'checkbox',
                checked: chosen.has(x.key),
                onchange: (e) => {
                  if (e.target.checked && chosen.size >= max) {
                    e.target.checked = false;
                    toast(t('broadcast_limit', { count: options.limit ?? max }));
                    return;
                  }
                  if (e.target.checked) chosen.add(x.key);
                  else chosen.delete(x.key);
                  render();
                },
              }),
              avatar(x.avatarId, 40, x.name, x.key),
              h('span', { class: 'pick-title' }, x.name, x.about ? h('small', {}, x.about) : null),
            ),
          )
        : [h('div', { class: 'empty-list' }, t('no_contacts'))]),
    );
    overlay.querySelector('.pick-names').textContent = contacts.filter((x) => chosen.has(x.key)).map((x) => x.name).join(', ');
    if (counter) counter.textContent = t('broadcast_selected', { count: chosen.size, max: options.limit ?? max });
    okBtn.disabled = chosen.size === 0;
  }
  okBtn.onclick = async () => {
    overlay.remove();
    try {
      await onDone([...chosen]);
    } catch (e) {
      toast(errorText(e));
    }
  };
  overlayRoot().append(overlay);
  render();
  search.focus();
}

// ------------------------------------------------------------------ Suche

/** Suche im geöffneten Chat (rechts), Treffer springen in den Verlauf. */
function renderSearchPanel(panel) {
  const chat = S.open;
  const results = h('div', { class: 'search-results' });
  const input = h('input', {
    id: 'chat-search',
    type: 'search',
    placeholder: t('search_messages'),
    value: S.chatSearch.query,
    oninput: (e) => {
      S.chatSearch.query = e.target.value;
      clearTimeout(renderSearchPanel.timer);
      renderSearchPanel.timer = setTimeout(async () => {
        const q = S.chatSearch.query.trim();
        if (q.length < 2) {
          S.chatSearch.hits = [];
          show();
          return;
        }
        try {
          const r = await api.rpc('search', { query: q });
          S.chatSearch.hits = r.hits.filter((x) => x.chat === chat);
        } catch {
          S.chatSearch.hits = [];
        }
        show();
      }, 250);
    },
  });
  function show() {
    const q = S.chatSearch.query.trim();
    results.replaceChildren(
      ...(S.chatSearch.hits.length
        ? S.chatSearch.hits.map((x) => h('button', { class: 'hit', onclick: () => jumpTo(chat, x.id) }, h('div', { class: 'hit-time' }, chatTime(x.time)), h('div', { class: 'hit-text' }, highlight(x.text || '', q))))
        : [h('div', { class: 'empty-list' }, q.length < 2 ? t('search_hint') : t('no_results'))]),
    );
  }
  panel.replaceChildren(panelHead(t('search_messages')), h('div', { class: 'panel-search' }, h('label', { class: 'search' }, icon('search'), input)), results);
  show();
}

/** Suchtreffer: Text ohne Markierungen der Formatierung, der Treffer hervorgehoben (auch „*fett*“ findet „fett“). */
function highlight(text, q) {
  const shown = MeshTextFormat.plain(text);
  const hit = q ? MeshTextFormat.find(shown, q) : null;
  if (!hit) return shown;
  const start = Math.max(0, hit.start - 40);
  return [start > 0 ? '…' : '', shown.slice(start, hit.start), h('mark', {}, shown.slice(hit.start, hit.end)), shown.slice(hit.end, hit.end + 120)];
}

/** Globale Suche in der Seitenleiste: Nachrichten unter den passenden Chats. */
function searchMessages() {
  clearTimeout(searchMessages.timer);
  const q = S.query.trim();
  if (q.length < 2 || !S.app.connected) {
    S.searchHits = [];
    return;
  }
  searchMessages.timer = setTimeout(async () => {
    try {
      const r = await api.rpc('search', { query: q });
      if (S.query.trim() === q) {
        S.searchHits = r.hits;
        renderSidebar();
      }
    } catch {
      // Suche ist nur eine Hilfe – Fehler still übergehen.
    }
  }, 300);
}

function searchHitsEl() {
  const q = S.query.trim();
  if (q.length < 2 || !S.searchHits.length) return null;
  return h(
    'div',
    { class: 'hit-list' },
    h('div', { class: 'list-label' }, t('messages')),
    S.searchHits.slice(0, 80).map((x) =>
      h(
        'button',
        { class: 'hit', onclick: () => jumpTo(x.chat, x.id) },
        h('div', { class: 'hit-line' }, h('b', {}, x.title || ''), h('span', { class: 'hit-time' }, chatTime(x.time))),
        h('div', { class: 'hit-text' }, x.outgoing ? `${t('you')}: ` : '', highlight(x.text || '', q)),
      ),
    ),
  );
}

/** Zu einer Nachricht springen; fehlt sie im geladenen Verlauf, lädt das Handy bis zu ihr. */
async function jumpTo(chat, messageId) {
  if (S.open !== chat) await openChat(chat);
  if (!S.msgs.some((m) => m.id === messageId)) {
    try {
      const r = await api.rpc('around', { chat, message: messageId });
      if (S.open !== chat) return;
      const ids = new Set(r.messages.map((m) => m.id));
      S.msgs = [...r.messages, ...S.msgs.filter((m) => !ids.has(m.id) && m.time > (r.messages.at(-1)?.time ?? 0))];
      S.hasMore = r.hasMore;
      renderMessages();
    } catch (e) {
      toast(errorText(e));
      return;
    }
  }
  scrollToMessage(messageId);
}

// ------------------------------------------------------------------ Neuer Chat, neue Gruppe

async function showContacts() {
  closeFloating();
  S.sideMode = 'contacts';
  S.contacts = null;
  renderSidebar();
  try {
    S.contacts = (await api.rpc('contacts')).contacts;
  } catch (e) {
    toast(errorText(e));
    S.contacts = [];
  }
  if (S.sideMode === 'contacts') renderSidebar();
}

function contactsSidebar() {
  const q = (S.contactQuery || '').trim().toLowerCase();
  const list = (S.contacts || []).filter((x) => !x.blocked && (!q || x.name.toLowerCase().includes(q)));
  return [
    h('div', { class: 'side-head sub' }, h('button', { class: 'icon-btn', title: t('back'), onclick: () => { S.sideMode = 'chats'; renderSidebar(); } }, icon('back')), h('h2', {}, t('new_chat'))),
    h('label', { class: 'search' }, icon('search'), h('input', { type: 'search', placeholder: t('search_contacts'), value: S.contactQuery || '', oninput: (e) => { S.contactQuery = e.target.value; renderContactRows(); } })),
    h('div', { class: 'chat-list', id: 'contact-list' }, contactRows(list)),
  ];
}

function renderContactRows() {
  const q = (S.contactQuery || '').trim().toLowerCase();
  document.getElementById('contact-list')?.replaceChildren(...contactRows((S.contacts || []).filter((x) => !x.blocked && (!q || x.name.toLowerCase().includes(q)))));
}

function contactRows(list) {
  if (!S.contacts) return [h('div', { class: 'empty-list' }, h('div', { class: 'spinner center' }))];
  return [
    h('div', { class: 'chat-row', onclick: () => newGroup() }, h('span', { class: 'round-icon big' }, icon('group')), h('div', { class: 'body' }, h('span', { class: 'title' }, t('new_group')))),
    h('div', { class: 'list-label' }, t('contacts')),
    ...(list.length
      ? list.map((x) =>
          h(
            'div',
            { class: 'chat-row', onclick: () => startChatWith(x.key) },
            avatar(x.avatarId, 49, x.name, x.key),
            h('div', { class: 'body' }, h('div', { class: 'line' }, h('span', { class: 'title' }, x.name)), h('div', { class: 'line' }, h('span', { class: 'preview' }, x.about || shortIdText(x.shortId)))),
          ),
        )
      : [h('div', { class: 'empty-list' }, t('no_contacts'))]),
  ];
}

async function startChatWith(key) {
  try {
    const r = await api.rpc('startChat', { key });
    S.sideMode = 'chats';
    renderSidebar();
    openChat(r.chat);
  } catch (e) {
    toast(errorText(e));
  }
}

/** Neuer Broadcast: Empfänger wählen (bis 256); die Liste heißt erst einmal „N Empfänger“. */
async function newBroadcast() {
  closeFloating();
  let contacts;
  try {
    contacts = (await api.rpc('contacts')).contacts;
  } catch (e) {
    toast(errorText(e));
    return;
  }
  S.contacts = contacts;
  pickContacts(
    t('new_broadcast'),
    contacts.filter((x) => !x.blocked),
    async (keys) => {
      const r = await api.rpc('broadcast', { action: 'create', keys });
      S.sideMode = 'chats';
      renderSidebar();
      openChat(r.chat);
    },
    t('create_broadcast'),
    { max: BROADCAST_MAX, limit: BROADCAST_MAX, counter: true, hint: t('broadcast_hint') },
  );
}

async function newGroup() {
  closeFloating();
  if (!S.contacts) {
    try {
      S.contacts = (await api.rpc('contacts')).contacts;
    } catch (e) {
      toast(errorText(e));
      return;
    }
  }
  pickContacts(
    t('new_group'),
    (S.contacts || []).filter((x) => !x.blocked),
    async (keys) => {
      const input = h('input', { type: 'text', class: 'field', maxlength: '80', placeholder: t('group_name') });
      const overlay = h(
        'div',
        { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
        h(
          'div',
          { class: 'dialog', role: 'dialog' },
          h('h3', {}, t('new_group')),
          input,
          h(
            'div',
            { class: 'buttons' },
            h('button', { onclick: () => overlay.remove() }, t('cancel')),
            h('button', {
              onclick: async () => {
                const name = input.value.trim();
                if (!name) return input.focus();
                overlay.remove();
                try {
                  const r = await api.rpc('createGroup', { name, members: keys });
                  S.sideMode = 'chats';
                  renderSidebar();
                  openChat(r.chat);
                } catch (e) {
                  toast(errorText(e));
                }
                return undefined;
              },
            }, t('create')),
          ),
        ),
      );
      overlayRoot().append(overlay);
      input.focus();
    },
    t('next'),
  );
}

// ------------------------------------------------------------------ Status

async function showStatus() {
  closeFloating();
  S.sideMode = 'status';
  renderSidebar();
  await loadStories();
}

async function loadStories() {
  try {
    S.stories = (await api.rpc('stories')).authors;
  } catch (e) {
    toast(errorText(e));
    S.stories = S.stories || [];
  }
  if (S.sideMode === 'status') renderSidebar();
}

/**
 * Klick auf das Status-Zitat einer Antwort: den Status frisch vom Handy holen und genau dort öffnen – eigene mit
 * Aufrufen und Likes, auch von Stummgeschalteten. Abgelaufen, gelöscht oder nicht zu sehen: nur ein Hinweis.
 */
async function openQuotedStory(storyId) {
  await loadStories();
  const author = (S.stories || []).find((a) => a.stories.some((s) => s.id === storyId));
  if (!author) {
    toast(t('status_unavailable'));
    return;
  }
  openStoryViewer(author.key, storyId);
}

function statusSidebar() {
  const authors = S.stories;
  const mine = authors?.find((a) => a.mine);
  const others = (authors || []).filter((a) => !a.mine);
  // Wie in der App: Stummgeschaltete eingeklappt ganz unten, nicht bei den neuen oder angesehenen.
  const muted = others.filter((a) => a.muted);
  const fresh = others.filter((a) => a.unseen && !a.muted);
  const seen = others.filter((a) => !a.unseen && !a.muted);
  const row = (a, label) =>
    h(
      'div',
      { class: `chat-row${a.muted ? ' muted-story' : ''}`, onclick: () => openStoryViewer(a.key), oncontextmenu: (e) => storyRowMenu(e, a) },
      h('div', { class: `story-ring${a.unseen ? ' unseen' : ''}` }, avatar(a.avatarId, 44, a.name, a.key)),
      h('div', { class: 'body' }, h('div', { class: 'line' }, h('span', { class: 'title' }, label || a.name)), h('div', { class: 'line' }, h('span', { class: 'preview' }, chatTime(a.stories.at(-1).created)))),
    );
  const toggleMuted = () => {
    S.mutedStoriesOpen = !S.mutedStoriesOpen;
    renderSidebar();
  };
  return [
    h('div', { class: 'side-head sub' }, h('button', { class: 'icon-btn', title: t('back'), onclick: () => { S.sideMode = 'chats'; renderSidebar(); } }, icon('back')), h('h2', {}, t('status'))),
    h(
      'div',
      { class: 'chat-list' },
      authors === null || authors === undefined
        ? h('div', { class: 'empty-list' }, h('div', { class: 'spinner center' }))
        : [
            h(
              'div',
              { class: 'chat-row', onclick: () => (mine ? openStoryViewer(mine.key) : null) },
              h('div', { class: `story-ring${mine ? ' own' : ' none'}` }, avatar(S.profile?.avatarId, 44, S.profile?.name, S.profile?.key)),
              h('div', { class: 'body' }, h('div', { class: 'line' }, h('span', { class: 'title' }, t('my_status'))), h('div', { class: 'line' }, h('span', { class: 'preview' }, mine ? t('status_count', { count: mine.stories.length }) : t('status_add_hint')))),
            ),
            h('div', { class: 'status-actions' }, h('button', { class: 'pill', onclick: () => textStatusDialog() }, icon('text'), t('text_status')), h('button', { class: 'pill', onclick: () => photoStatus() }, icon('image'), t('photo_status'))),
            // h() glättet nur eine Ebene: die Zeilen ausbreiten, sonst stünde dort „[object HTMLDivElement]“.
            fresh.length ? h('div', { class: 'list-label' }, t('recent_updates')) : null,
            ...fresh.map((a) => row(a)),
            seen.length ? h('div', { class: 'list-label' }, t('viewed_updates')) : null,
            ...seen.map((a) => row(a)),
            muted.length ? h('button', { class: `list-label muted-toggle${S.mutedStoriesOpen ? ' open' : ''}`, 'aria-expanded': String(!!S.mutedStoriesOpen), onclick: toggleMuted }, t('muted_updates', { count: muted.length }), icon('down')) : null,
            ...(S.mutedStoriesOpen ? muted.map((a) => row(a)) : []),
            !others.length ? h('div', { class: 'empty-list' }, t('no_status')) : null,
          ],
    ),
  ];
}

function textStatusDialog() {
  let bg = STORY_BACKGROUNDS[0];
  let font = 0;
  const text = h('textarea', { class: 'story-text-input', maxlength: '700', placeholder: t('type_status') });
  const preview = h('div', { class: 'story-preview' }, text);
  const apply = () => {
    preview.style.background = bg;
    text.className = `story-text-input font-${font}`;
  };
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog story-dialog', role: 'dialog' },
      preview,
      h('div', { class: 'swatches' }, STORY_BACKGROUNDS.map((c) => h('button', { class: 'swatch', style: { background: c }, title: c, onclick: () => { bg = c; apply(); } }))),
      h(
        'div',
        { class: 'buttons' },
        h('button', { onclick: () => { font = (font + 1) % 3; apply(); } }, t('font')),
        h('button', { onclick: () => overlay.remove() }, t('cancel')),
        h('button', {
          onclick: async () => {
            if (!text.value.trim()) return text.focus();
            overlay.remove();
            try {
              await api.rpc('storyPost', { text: text.value.trim(), background: bg, font });
              toast(t('status_posted'));
              loadStories();
            } catch (e) {
              toast(errorText(e));
            }
            return undefined;
          },
        }, t('post')),
      ),
    ),
  );
  overlayRoot().append(overlay);
  apply();
  text.focus();
}

async function photoStatus() {
  try {
    const files = (await api.pickFiles({ media: true })).filter((f) => /^image\//.test(f.mime));
    if (!files.length) return;
    const f = files[0];
    const caption = h('input', { type: 'text', class: 'field', maxlength: '700', placeholder: t('add_caption') });
    const overlay = h(
      'div',
      { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
      h(
        'div',
        { class: 'dialog story-dialog', role: 'dialog' },
        h('div', { class: 'story-preview photo' }, h('img', { src: f.url, alt: '' })),
        caption,
        h(
          'div',
          { class: 'buttons' },
          h('button', { onclick: () => overlay.remove() }, t('cancel')),
          h('button', {
            onclick: async () => {
              overlay.remove();
              toast(t('status_posting'));
              try {
                await api.postStoryImage({ token: f.token, name: f.name, caption: caption.value.trim() });
                toast(t('status_posted'));
                loadStories();
              } catch (e) {
                toast(errorText(e));
              }
            },
          }, t('post')),
        ),
      ),
    );
    overlayRoot().append(overlay);
    caption.focus();
  } catch (e) {
    toast(errorText(e));
  }
}

/** Automatische Schriftgröße eines Textstatus nach Länge – wie textStorySize in der App (sp). */
function textStorySize(text) {
  const n = text.length;
  if (n <= 40) return 38;
  if (n <= 120) return 30;
  return n <= 300 ? 24 : 19;
}

/**
 * Textstatus wie am Handy (TextStoryLayout in der App): automatische Größe nach Länge mal der dort per Pinch gewählten
 * ([textScale]; ältere Handys schicken keine, dann 1), Zeilenhöhe 1,2 und Rand 32 – alles auf die Breite des Rahmens
 * umgerechnet, so bricht der Text um wie auf einem Handy. Passt er nicht auf die Fläche, wird er kleiner statt
 * abgeschnitten (höchstens bis zur Hälfte), wie im Betrachter am Handy.
 */
function fitTextStory(el, textScale) {
  const width = el.clientWidth;
  if (!width) return;
  const k = width / STORY_PHONE_WIDTH;
  el.style.padding = `${32 * k}px`;
  const base = textStorySize(el.textContent) * k;
  const wanted = Number.isFinite(textScale) && textScale > 0 ? Math.min(Math.max(textScale, 0.5), 4) : 1;
  const fits = (scale) => {
    el.style.fontSize = `${base * scale}px`;
    el.style.lineHeight = `${base * scale * 1.2}px`;
    return el.scrollHeight <= el.clientHeight + 1 && el.scrollWidth <= el.clientWidth + 1;
  };
  if (fits(wanted)) return;
  let low = Math.min(0.5, wanted);
  if (!fits(low)) return;
  let high = wanted;
  for (let i = 0; i < 10; i++) {
    const mid = (low + high) / 2;
    if (fits(mid)) low = mid;
    else high = mid;
  }
  fits(low);
}

/** Betrachter wie in der App: Balken oben, Klick links/rechts zurück/weiter, Halten pausiert. */
function openStoryViewer(authorKey, storyId = null) {
  closeFloating();
  // Status mit Ton: ein Video im Chat hält an (video.js).
  pauseVideos();
  const all = (S.stories || []).filter((a) => a.stories.length);
  // Stummgeschaltete laufen nicht automatisch nach den anderen; selbst geöffnet, zeigt der Betrachter nur diesen Kontakt.
  // Ebenso gezielt aus dem Zitat einer Antwort ([storyId]): nach dem letzten Status dieses Kontakts zurück in den Chat.
  const start = all.find((a) => a.key === authorKey);
  const authors = start?.muted || storyId ? [start].filter(Boolean) : all.filter((a) => !a.muted);
  let ai = authors.findIndex((a) => a.key === authorKey);
  if (ai < 0) return;
  let si = Math.max(0, authors[ai].stories.findIndex((s) => !s.viewed));
  if (authors[ai].mine) si = 0;
  const wanted = storyId ? authors[ai].stories.findIndex((s) => s.id === storyId) : -1;
  if (wanted >= 0) si = wanted;
  let timer = null;
  let started = 0;
  let elapsed = 0;
  let length = STORY_SHOW_MS;
  let paused = false;
  const bars = h('div', { class: 'sv-bars' });
  const head = h('div', { class: 'sv-head' });
  const stage = h('div', { class: 'sv-stage' });
  const foot = h('div', { class: 'sv-foot' });
  const overlay = h('div', { class: 'story-viewer' }, h('div', { class: 'sv-frame' }, bars, head, stage, foot));
  // Ändert sich die Fenstergröße, passt sich der Textstatus an (der Rahmen wächst und schrumpft mit dem Fenster).
  const resized = new ResizeObserver(() => {
    const text = stage.querySelector('.sv-text');
    if (text) fitTextStory(text, authors[ai]?.stories[si]?.textScale);
  });

  function close() {
    resized.disconnect();
    clearInterval(timer);
    overlay.querySelector('video')?.pause();
    overlay.remove();
    document.removeEventListener('keydown', onKey, true);
    loadStories();
  }

  function onKey(e) {
    if (e.target?.tagName === 'INPUT') {
      if (e.key === 'Escape') close();
      return;
    }
    if (e.key === 'Escape') close();
    else if (e.key === 'ArrowLeft') step(-1);
    else if (e.key === 'ArrowRight') step(1);
    else return;
    e.preventDefault();
    e.stopPropagation();
  }

  function step(d) {
    const list = authors[ai].stories;
    if (si + d >= 0 && si + d < list.length) {
      si += d;
    } else if (ai + d >= 0 && ai + d < authors.length) {
      ai += d;
      si = d > 0 ? 0 : authors[ai].stories.length - 1;
    } else if (d > 0) {
      close();
      return;
    } else {
      si = 0;
    }
    show();
  }

  function tick() {
    if (paused) return;
    const now = performance.now();
    const video = stage.querySelector('video');
    const p = video && video.duration ? video.currentTime / video.duration : (elapsed + (now - started)) / length;
    const fill = bars.querySelector('.on i');
    if (fill) fill.style.width = `${Math.min(100, p * 100)}%`;
    if (!video && p >= 1) step(1);
  }

  function setPaused(v) {
    if (paused === v) return;
    paused = v;
    const video = stage.querySelector('video');
    if (v) {
      elapsed += performance.now() - started;
      video?.pause();
    } else {
      started = performance.now();
      video?.play().catch(() => {});
    }
  }

  function show() {
    clearInterval(timer);
    overlay.querySelector('video')?.pause();
    const a = authors[ai];
    const s = a.stories[si];
    elapsed = 0;
    started = performance.now();
    paused = false;
    length = STORY_SHOW_MS;
    bars.replaceChildren(...a.stories.map((x, i) => h('span', { class: i < si ? 'done' : i === si ? 'on' : '' }, h('i'))));
    // replaceChildren machte aus null den Text „null“ – leere Plätze vorher herausnehmen.
    head.replaceChildren(
      ...[
        avatar(a.mine ? S.profile?.avatarId : a.avatarId, 40, a.name, a.key),
        h('div', { class: 'sv-who' }, h('b', {}, a.mine ? t('my_status') : a.name), h('span', {}, chatTime(s.created))),
        a.mine ? h('button', { class: 'icon-btn', title: t('delete'), onclick: () => deleteStory(s) }, icon('delete')) : null,
        h('button', { class: 'icon-btn', title: t('close'), onclick: close }, icon('close')),
      ].filter(Boolean),
    );
    if (s.kind === STORY_KIND.TEXT) {
      const text = h('div', { class: `sv-text font-${s.font}`, style: { background: s.background } }, MeshTextFormat.render(s.text || '', { compact: true }));
      stage.replaceChildren(text);
      fitTextStory(text, s.textScale);
    } else if (s.kind === STORY_KIND.IMAGE) {
      const img = h('img', { alt: '' });
      stage.replaceChildren(...[img, s.text ? h('div', { class: 'sv-caption' }, MeshTextFormat.render(s.text, { compact: true })) : null].filter(Boolean));
      loadStoryMedia(s).then((url) => { img.src = url; }).catch(() => stage.replaceChildren(h('div', { class: 'v-msg' }, t('photo_unavailable'))));
    } else {
      setPaused(true);
      const wait = h('div', { class: 'v-msg' }, h('div', { class: 'spinner' }));
      stage.replaceChildren(wait);
      api.mediaFile({ story: s.id }, `status_${s.id}.mp4`)
        .then(({ url }) => {
          if (authors[ai]?.stories[si] !== s) return;
          const v = h('video', { src: url, autoplay: true, playsinline: true });
          v.onended = () => step(1);
          stage.replaceChildren(...[v, s.text ? h('div', { class: 'sv-caption' }, MeshTextFormat.render(s.text, { compact: true })) : null].filter(Boolean));
          paused = false;
          started = performance.now();
        })
        .catch((e) => stage.replaceChildren(h('div', { class: 'v-msg' }, errorText(e))));
    }
    if (a.mine) {
      foot.replaceChildren(h('button', { class: 'sv-views', onclick: () => storyViews(s) }, icon('eye'), t('views_n', { count: s.views || 0 }), likeCount(s.likes)));
    } else {
      // Wie in der App: rechts das Herz, sobald etwas eingetippt ist, stattdessen „Senden“.
      const like = h('button', { class: 'icon-btn sv-like', title: t('like_status'), onclick: () => toggleLike(s, like) });
      paintLike(like, s.liked);
      const send = h('button', { class: 'icon-btn', title: t('send'), hidden: true, onclick: () => input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter' })) }, icon('send'));
      const input = h('input', {
        type: 'text',
        placeholder: t('reply_to_status'),
        onfocus: () => setPaused(true),
        onblur: () => setPaused(false),
        oninput: () => {
          send.hidden = !input.value.trim();
          like.hidden = !send.hidden;
        },
        onkeydown: async (e) => {
          if (e.key !== 'Enter' || !input.value.trim()) return;
          const text = input.value.trim();
          input.value = '';
          input.dispatchEvent(new Event('input'));
          try {
            await api.rpc('storyReply', { story: s.id, text });
            toast(t('reply_sent'));
          } catch (err) {
            toast(errorText(err));
          }
        },
      });
      foot.replaceChildren(h('div', { class: 'sv-reply' }, input, send, like));
      if (!s.viewed) {
        s.viewed = true;
        api.rpc('storySeen', { story: s.id }).catch(() => {});
      }
    }
    timer = setInterval(tick, 50);
  }

  async function deleteStory(s) {
    setPaused(true);
    dialog({
      title: t('delete_status_title'),
      text: '',
      confirm: t('delete'),
      danger: true,
      onConfirm: async () => {
        try {
          await api.rpc('storyDelete', { story: s.id });
          close();
        } catch (e) {
          toast(errorText(e));
        }
      },
    });
  }

  async function storyViews(s) {
    setPaused(true);
    try {
      const r = await api.rpc('storyViews', { story: s.id });
      // Oben die Aufrufe und daneben die Likes, bei jedem, dem es gefällt, ein rotes Herz.
      const label = h('div', { class: 'list-label sv-count' }, t('viewed_by', { count: r.views.length }), likeCount(r.views.filter((v) => v.liked).length));
      const rows = r.views.map((v) =>
        h(
          'div',
          { class: 'info-row' },
          avatar(null, 32, v.name, v.key),
          h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, v.name)),
          v.liked ? h('span', { class: 'sv-liked', title: t('liked_status') }, icon('heart')) : null,
          h('span', { class: 'info-sub' }, fmtTime.format(v.at)),
        ),
      );
      const box = h('div', { class: 'sv-viewers' }, label, rows);
      foot.replaceChildren(box, h('button', { class: 'link-btn', onclick: () => { setPaused(false); show(); } }, t('close')));
    } catch (e) {
      toast(errorText(e));
    }
  }

  stage.addEventListener('pointerdown', () => setPaused(true));
  stage.addEventListener('pointerup', (e) => {
    const held = performance.now() - started > 400 && paused;
    setPaused(false);
    if (held && e.timeStamp) return;
    const r = stage.getBoundingClientRect();
    step(e.clientX < r.left + r.width / 3 ? -1 : 1);
  });
  document.addEventListener('keydown', onKey, true);
  overlayRoot().append(overlay);
  resized.observe(stage);
  show();
}

/** Rechtsklick auf einen Status in der Liste: Stummschalten bzw. Stummschaltung aufheben (rein lokal, wie am Handy). */
function storyRowMenu(e, a) {
  if (a.mine) return;
  e.preventDefault();
  closeFloating();
  const label = a.muted ? t('unmute_status') : t('mute_status');
  const item = h('button', { onclick: () => { closeFloating(); muteStoryDialog(a); } }, label);
  placeNear(h('div', { class: 'menu' }, item), e.currentTarget, false);
}

function muteStoryDialog(a) {
  dialog({
    title: t(a.muted ? 'unmute_status_title' : 'mute_status_title', { name: a.name }),
    text: t(a.muted ? 'unmute_status_text' : 'mute_status_text', { name: a.name }),
    confirm: a.muted ? t('unmute_status') : t('mute_status'),
    onConfirm: async () => {
      try {
        await api.rpc('storyMute', { key: a.key, muted: !a.muted });
        loadStories();
      } catch (err) {
        toast(errorText(err));
      }
    },
  });
}

/** Rotes Herz mit der Zahl der Likes (nichts bei keinem). */
function likeCount(count) {
  if (!count) return null;
  return h('span', { class: 'sv-likes', title: t('likes_n', { count }) }, icon('heart'), String(count));
}

/** Herz-Knopf im Betrachter: ausgefüllt rot, wenn der Status gefällt; pop = kurz aufspringen. */
function paintLike(button, liked, pop = false) {
  button.classList.toggle('on', !!liked);
  button.setAttribute('aria-pressed', String(!!liked));
  button.replaceChildren(icon(liked ? 'heart' : 'heartOutline'));
  button.classList.remove('pop');
  if (pop && liked) {
    void button.offsetWidth; // Animation neu starten
    button.classList.add('pop');
  }
}

/** Like setzen bzw. zurücknehmen – sofort zeigen, das Handy schickt es (auch später, wenn der Verfasser offline ist). */
async function toggleLike(s, button) {
  const liked = !s.liked;
  s.liked = liked;
  paintLike(button, liked, true);
  try {
    await api.rpc('storyLike', { story: s.id, liked });
  } catch (e) {
    s.liked = !liked;
    paintLike(button, !liked);
    toast(errorText(e));
  }
}

function loadStoryMedia(s) {
  const key = `story:${s.id}`;
  if (!S.media.has(key)) {
    const p = api.rpc('storyMedia', { story: s.id }).then((r) => URL.createObjectURL(b64ToBlob(r.data, r.mime)));
    p.catch(() => S.media.delete(key));
    S.media.set(key, p);
  }
  return S.media.get(key);
}


// ---- src/renderer/extras.js ----
'use strict';
/* global api, S, h, icon, t, toast, errorText, closeFloating, renderSidebar, jumpTo, chatTime, fmtTime, panelHead, overlayRoot, fmtFull, duration,
   placeNear, openPanel, renderPanel, renderComposer, stopTyping, fmtShort, previewNodes, formattedNodes */

/*
 * Chat-Extras am Computer: markierte Nachrichten (Stern), angepinnte Nachrichten, „Einmal ansehen“
 * (nur als Platzhalter) und geplante Nachrichten. Was erlaubt ist, rechnet das Handy aus (canStar,
 * canPin); hier wird nur angezeigt und weitergegeben. Geplantes senden das Handy zum Zeitpunkt.
 */

// ------------------------------------------------------------------ Markierte Nachrichten

function setStarred(m, starred) {
  api.rpc('star', { messages: [m.id], starred }).catch((e) => toast(errorText(e)));
}

/** Alle markierten Nachrichten in der Seitenleiste (Hauptmenü). */
async function showStarred() {
  closeFloating();
  S.sideMode = 'starred';
  S.starred = null;
  renderSidebar();
  await refreshStarred();
}

async function refreshStarred() {
  try {
    const list = (await api.rpc('starred', {})).messages;
    if (S.sideMode !== 'starred') return;
    S.starred = list;
  } catch (e) {
    toast(errorText(e));
    S.starred = S.starred || [];
  }
  if (S.sideMode === 'starred') renderSidebar();
}

function starredSidebar() {
  return [
    h('div', { class: 'side-head sub' }, h('button', { class: 'icon-btn', title: t('back'), onclick: () => { S.sideMode = 'chats'; renderSidebar(); } }, icon('back')), h('h2', {}, t('starred_messages'))),
    h('div', { class: 'chat-list starred-list' }, starredRows(S.starred, true)),
  ];
}

/** Markierte Nachrichten des offenen Chats in der Leiste rechts. */
async function renderStarredPanel(panel) {
  const chat = S.open;
  const fill = (children) => panel.replaceChildren(panelHead(t('starred_messages')), h('div', { class: 'panel-body starred-list' }, children));
  if (!panel.querySelector('.starred-list')) fill(starredRows(null, false));
  try {
    const r = await api.rpc('starred', { chat });
    if (S.open !== chat || S.panel !== 'starred') return;
    fill(starredRows(r.messages, false));
  } catch (e) {
    fill([h('div', { class: 'empty-list' }, errorText(e))]);
  }
}

/** „Anna ▸ Freunde“ bzw. „Du ▸ Ben“ – wer und wo (nur in der Liste über alle Chats). */
function starredRoute(m) {
  if (m.group) return t('starred_route', { sender: m.sender, chat: m.chatTitle });
  return m.outgoing ? t('starred_route', { sender: t('you'), chat: m.chatTitle }) : t('starred_route', { sender: m.sender, chat: t('you') });
}

function starredRows(list, withChat) {
  if (!list) return [h('div', { class: 'empty-list' }, h('div', { class: 'spinner center' }))];
  if (!list.length) {
    return [h('div', { class: 'starred-empty' }, h('span', { class: 'starred-badge' }, icon('star')), h('b', {}, t('no_starred')), h('span', {}, t('no_starred_hint')))];
  }
  return list.map((m) =>
    h(
      'button',
      { class: `starred-row ${m.outgoing ? 'out' : 'in'}`, title: t('jump_to_message'), onclick: () => jumpTo(m.chat, m.id) },
      h('div', { class: 'starred-head' }, h('span', { class: 'starred-who' }, withChat ? starredRoute(m) : m.sender), h('span', { class: 'starred-time' }, chatTime(m.time))),
      h('div', { class: 'starred-bubble' }, h('span', { class: 'starred-text' }, formattedNodes(m.text, m.kind)), h('span', { class: 'starred-meta' }, icon('star'), fmtTime.format(m.time))),
    ),
  );
}

// ------------------------------------------------------------------ Einmal ansehen

/**
 * „Einmal ansehen“: Der Computer bekommt das Medium nie (das Handy liefert es auch nicht aus) –
 * die Blase zeigt nur die Eins, die Art und den Zustand, geöffnet wird auf dem Handy.
 */
function viewOnceEl(m) {
  const vo = m.viewOnce;
  const label = vo.kind === 'voice' ? t('vo_voice') : vo.kind === 'video' ? t('vo_video') : t('vo_photo');
  const sub = vo.opened ? t('vo_opened') : m.outgoing ? t('view_once') : t('vo_open_on_phone');
  const fresh = !m.outgoing && !vo.opened;
  return h(
    'div',
    { class: `view-once${vo.opened ? ' opened' : ''}${fresh ? ' fresh' : ''}`, title: fresh ? t('vo_open_on_phone') : t('view_once') },
    h('span', { class: 'vo-icon' }, '1'),
    h('div', { class: 'vo-main' }, h('div', { class: 'vo-label' }, vo.kind === 'voice' && vo.ms ? `${label} · ${duration(vo.ms)}` : label), h('div', { class: 'vo-sub' }, sub)),
    h('span', { class: 'meta-space' }),
  );
}

// ------------------------------------------------------------------ Angepinnte Nachrichten

/** Dauern wie in der App: 24 Stunden, 7 Tage (vorgewählt), 30 Tage. */
const PIN_DURATIONS = [
  { ms: 24 * 3600000, key: 'pin_24h' },
  { ms: 7 * 24 * 3600000, key: 'pin_7d' },
  { ms: 30 * 24 * 3600000, key: 'pin_30d' },
];

/** Stand aus „open“ bzw. dem Ereignis „messages“ übernehmen. */
function applyChatExtras(r) {
  S.pins = Array.isArray(r.pins) ? r.pins : [];
  S.canPin = !!r.canPin;
  if (!S.pins.length) S.pinIndex = 0;
  S.scheduled = Array.isArray(r.scheduled) ? r.scheduled : [];
  S.exactAlarms = r.exactAlarms !== false;
  renderPinBar();
  renderScheduledBar();
  if (S.panel === 'scheduled') renderPanel();
}

/**
 * Leiste oben im Chat wie in der App: ein Strich je Pin, Absender und Vorschau; ein Klick springt zur
 * Nachricht und zeigt danach die nächste. Lösen nur, wenn man darf.
 */
function renderPinBar() {
  const bar = document.getElementById('pin-bar');
  if (!bar) return;
  const pins = S.pins || [];
  if (!pins.length) {
    bar.replaceChildren();
    bar.hidden = true;
    return;
  }
  const index = Math.min(S.pinIndex || 0, pins.length - 1);
  const p = pins[index];
  const label = pins.length > 1 ? t('pinned_n_of', { n: index + 1, total: pins.length }) : t('pinned_message');
  const segments = h('div', { class: 'pin-segments' }, pins.map((_, i) => h('i', { class: i === index ? 'on' : '' })));
  const open = () => {
    jumpTo(S.open, p.id);
    if (pins.length > 1) {
      S.pinIndex = (index + 1) % pins.length;
      renderPinBar();
    }
  };
  const unpin = S.canPin
    ? h('button', { class: 'icon-btn small', title: t('unpin'), onclick: (e) => { e.stopPropagation(); setPinned({ id: p.id }, false); } }, icon('close'))
    : null;
  bar.hidden = false;
  bar.replaceChildren(
    h(
      'div',
      { class: 'pin-bar-inner', title: `${t('jump_to_message')} · ${t('pinned_until', { time: fmtFull.format(p.until) })}`, onclick: open },
      segments,
      h('span', { class: 'pin-icon' }, icon('pin')),
      h('div', { class: 'pin-main' }, h('div', { class: 'pin-label' }, label), h('div', { class: 'pin-text' }, p.sender ? `${p.sender}: ` : null, previewNodes(p.text, p.kind))),
      unpin,
    ),
  );
}

/** Anpinnen (mit Dauer-Auswahl wie in der App) bzw. lösen. */
function setPinned(m, pin) {
  if (!pin) {
    api.rpc('unpin', { message: m.id }).catch((e) => toast(errorText(e)));
    return;
  }
  let choice = PIN_DURATIONS[1].ms;
  const options = PIN_DURATIONS.map((d) =>
    h(
      'label',
      { class: 'radio-row' },
      h('input', { type: 'radio', name: 'pin-duration', checked: d.ms === choice, onchange: () => { choice = d.ms; } }),
      h('span', {}, t(d.key)),
    ),
  );
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog', role: 'dialog' },
      h('h3', {}, t('pin_how_long')),
      h('p', {}, t('pin_how_long_text')),
      h('div', { class: 'radio-list' }, options),
      h(
        'div',
        { class: 'buttons' },
        h('button', { onclick: () => overlay.remove() }, t('cancel')),
        h(
          'button',
          {
            onclick: () => {
              overlay.remove();
              S.pinIndex = 0;
              api.rpc('pin', { message: m.id, duration: choice }).catch((e) => toast(errorText(e)));
            },
          },
          t('pin'),
        ),
      ),
    ),
  );
  overlayRoot().append(overlay);
}

// ------------------------------------------------------------------ Geplante Nachrichten

/** Zeitpunkt für <input type="datetime-local"> (lokale Zeit, ohne Sekunden). */
function toLocalInput(ms) {
  const d = new Date(ms);
  const pad = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

/** Vorschlag wie in der App: die übernächste volle Stunde (mindestens eine halbe Stunde Luft). */
function suggestedTime() {
  const d = new Date();
  d.setMinutes(0, 0, 0);
  d.setHours(d.getHours() + 1);
  if (d.getTime() - Date.now() < 30 * 60000) d.setHours(d.getHours() + 1);
  return d.getTime();
}

/** „heute, 18:30“, „morgen, 08:00“ oder das Datum mit Uhrzeit. */
function scheduledLabel(ms) {
  const day = new Date(ms).toDateString();
  const time = fmtTime.format(ms);
  if (day === new Date().toDateString()) return t('sched_today', { time });
  if (day === new Date(Date.now() + 86400000).toDateString()) return t('sched_tomorrow', { time });
  return `${fmtShort.format(ms)}, ${time}`;
}

/**
 * Zeitpunkt (und beim Bearbeiten den Text) wählen. Planen ist erlaubt, wenn der Zeitpunkt in der
 * Zukunft liegt; das Handy prüft es noch einmal.
 */
function scheduleDialog({ title, text, at, editText, confirm, onConfirm }) {
  const when = h('input', { type: 'datetime-local', value: toLocalInput(at || suggestedTime()), min: toLocalInput(Date.now()) });
  const area = editText ? h('textarea', { class: 'sched-text', rows: 4, value: text || '' }) : null;
  if (area) area.value = text || '';
  const error = h('p', { class: 'sched-error', hidden: true }, t('sched_past'));
  const hint = S.exactAlarms ? null : h('p', { class: 'sched-hint' }, t('sched_exact_hint'));
  const go = () => {
    const ms = new Date(when.value).getTime();
    const body = area ? area.value.trim() : text;
    if (!Number.isFinite(ms) || ms <= Date.now() || !body) {
      error.hidden = false;
      return;
    }
    overlay.remove();
    onConfirm(ms, body);
  };
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog', role: 'dialog' },
      h('h3', {}, title),
      area || (text ? h('p', { class: 'sched-preview' }, text) : null),
      h('label', { class: 'sched-when' }, h('span', {}, t('sched_when')), when),
      error,
      hint,
      h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel')), h('button', { onclick: go }, confirm)),
    ),
  );
  overlayRoot().append(overlay);
  (area || when).focus();
}

/** Text aus dem Eingabefeld planen (Rechtsklick auf Senden). */
function scheduleFromComposer() {
  const input = document.getElementById('input');
  const text = input?.value.trim();
  if (!text || !S.open) return;
  const chat = S.open;
  const replyTo = S.replyTo?.id || null;
  scheduleDialog({
    title: t('schedule_send'),
    text,
    confirm: t('sched_confirm'),
    onConfirm: async (at) => {
      try {
        await api.rpc('schedule', { chat, text, at, replyTo });
        toast(t('sched_done', { time: scheduledLabel(at) }));
        if (S.open === chat) {
          const box = document.getElementById('input');
          if (box && box.value.trim() === text) {
            box.value = '';
            S.drafts.delete(chat);
          }
          if (S.replyTo?.id === replyTo) S.replyTo = null;
          stopTyping();
          renderComposer();
        }
      } catch (e) {
        toast(errorText(e));
      }
    },
  });
}

/** Menü am Senden-Knopf (Rechtsklick): „Senden planen“. */
function openSendMenu(anchor, e) {
  const input = document.getElementById('input');
  if (!input?.value.trim() || S.editing) return;
  e.preventDefault();
  closeFloating();
  const menu = h(
    'div',
    { class: 'menu with-icons' },
    h('button', { onclick: () => { closeFloating(); scheduleFromComposer(); } }, icon('schedule'), h('span', {}, t('schedule_send'))),
  );
  placeNear(menu, anchor, true);
}

/** Über dem Eingabefeld, solange im Chat etwas geplant ist; ein Klick öffnet die Liste rechts. */
function renderScheduledBar() {
  const bar = document.getElementById('sched-bar');
  if (!bar) return;
  const list = S.scheduled || [];
  if (!list.length) {
    bar.hidden = true;
    bar.replaceChildren();
    return;
  }
  bar.hidden = false;
  bar.replaceChildren(
    h(
      'button',
      { class: 'sched-chip', onclick: () => openPanel('scheduled') },
      icon('schedule'),
      h('span', {}, `${t('scheduled_count', { count: list.length })} · ${scheduledLabel(list[0].at)}`),
    ),
  );
}

/** Geplante Nachrichten des offenen Chats in der Leiste rechts: jetzt senden, bearbeiten, löschen. */
function renderScheduledPanel(panel) {
  const list = S.scheduled || [];
  const run = (method, params) => api.rpc(method, params).catch((e) => toast(errorText(e)));
  const rows = list.map((s) =>
    h(
      'div',
      { class: 'sched-row' },
      h('div', { class: 'sched-when-label' }, t('sched_at', { time: scheduledLabel(s.at) })),
      h('div', { class: 'sched-row-text' }, formattedNodes(s.text)),
      h(
        'div',
        { class: 'sched-actions' },
        // Kennung als „scheduled“, nicht „id“ – „id“ ist die Nummer der Anfrage.
        h('button', { class: 'link-btn', onclick: () => run('scheduledSend', { scheduled: s.id }) }, t('send_now')),
        h(
          'button',
          {
            class: 'link-btn',
            onclick: () =>
              scheduleDialog({
                title: t('sched_edit'),
                text: s.text,
                at: s.at,
                editText: true,
                confirm: t('save'),
                onConfirm: (at, text) => run('scheduledEdit', { scheduled: s.id, text, at }),
              }),
          },
          t('edit'),
        ),
        h('button', { class: 'link-btn danger', onclick: () => run('scheduledDelete', { scheduled: s.id }) }, t('delete')),
      ),
    ),
  );
  const body = list.length
    ? [S.exactAlarms ? null : h('p', { class: 'sched-hint' }, t('sched_exact_hint')), h('p', { class: 'sched-offline' }, t('sched_offline')), ...rows].filter(Boolean)
    : [h('div', { class: 'empty-list' }, t('no_scheduled'))];
  panel.replaceChildren(panelHead(t('scheduled_messages')), h('div', { class: 'panel-body sched-list' }, body));
}


// ---- src/renderer/locreq.js ----
'use strict';
/* global api, S, h, icon, t, toast, errorText, canUse, lockTitle, fmtTime, renderMessages, currentChat, overlayRoot */

/*
 * Bitte um den Live-Standort am Computer (Funktionsstufe 7 auf dem Handy): Blasen „Du hast um den Live-Standort
 * gebeten“ bzw. „Anna möchte deinen Live-Standort sehen“ mit Stand (wartet, geteilt, abgelehnt, abgelaufen), anfragen
 * aus dem Anhang-Menü, ablehnen und teilen. Teilen startet das Handy nur selbst, wenn die App dort gerade offen ist –
 * Android erlaubt den Standort sonst nicht. Dann meldet es „confirmOnPhone“, hier steht „Auf dem Handy bestätigen“,
 * und das Handy zeigt eine Benachrichtigung mit „Teilen“. Den Stand rechnet das Handy aus; offen wird hier nach der Uhr
 * des Computers zu abgelaufen (until).
 */

/** Wie LocationRequests.DURATIONS in der App: 15 Minuten, 1 Stunde (vorgewählt), 8 Stunden. */
const LOCREQ_DURATIONS = [15 * 60000, 3600000, 8 * 3600000];

/** Anfragen, bei denen das Handy „Auf dem Handy bestätigen“ gemeldet hat – bis sie nicht mehr offen sind. */
const locreqConfirm = new Set();

/** Stand nach der Uhr des Computers: open, shared, declined oder expired. */
function locreqState(r, now = Date.now()) {
  return r.state === 'open' && !(r.until > now) ? 'expired' : r.state;
}

/** „14:30“ bzw. „morgen, 14:30“ – eine Anfrage gilt höchstens einen Tag. */
function locreqUntil(until, now = Date.now()) {
  const time = fmtTime.format(until);
  return new Date(until).toDateString() === new Date(now).toDateString() ? time : t('locreq_tomorrow', { time });
}

/** „15 Minuten“, „1 Stunde“ … */
function locreqDuration(ms) {
  const minutes = Math.round(ms / 60000);
  return minutes % 60 === 0 ? t('locreq_hours', { count: minutes / 60 }) : t('locreq_minutes', { count: minutes });
}

/** Zum Ablauf der nächsten offenen Anfrage neu zeichnen – auch ohne neue Daten vom Handy. */
let locreqTimer = null;
let locreqTimerAt = 0;
function scheduleLocreqRender(r, now = Date.now()) {
  if (locreqState(r, now) !== 'open') return;
  if (locreqTimer && locreqTimerAt > now && locreqTimerAt <= r.until) return;
  clearTimeout(locreqTimer);
  locreqTimerAt = r.until;
  locreqTimer = setTimeout(() => {
    locreqTimer = null;
    locreqTimerAt = 0;
    renderMessages();
  }, Math.min(2 ** 31 - 1, Math.max(500, r.until - now + 50)));
}

/** Die Blase einer Anfrage (Nachricht der Art 8 mit m.locationRequest). */
function locationRequestEl(m) {
  const r = m.locationRequest;
  const now = Date.now();
  const state = locreqState(r, now);
  scheduleLocreqRender(r, now);
  if (state !== 'open') locreqConfirm.delete(m.id);
  const status = {
    open: ['schedule', m.outgoing ? t('locreq_waiting', { time: locreqUntil(r.until, now) }) : t('locreq_open_until', { time: locreqUntil(r.until, now) })],
    shared: ['check', m.outgoing ? t('locreq_shared_out') : t('locreq_shared_in')],
    declined: ['block', m.outgoing ? t('locreq_declined_out') : t('locreq_declined_in')],
    expired: ['timer', t('locreq_expired')],
  }[state] || ['timer', t('locreq_expired')];
  const title = m.outgoing ? t('locreq_title_out') : t('locreq_title_in', { name: m.sender || '' });
  const answerable = !m.outgoing && state === 'open' && r.canAnswer && !m.deleted;
  const locked = !canUse('locationRequest');
  let actions = null;
  if (answerable && locreqConfirm.has(m.id)) {
    actions = h('div', { class: 'locreq-confirm', title: t('locreq_confirm_phone_hint') }, icon('phone'), h('span', {}, t('locreq_confirm_phone')));
  } else if (answerable) {
    actions = h(
      'div',
      { class: 'locreq-actions' },
      h('button', { class: 'locreq-decline', disabled: locked, title: lockTitle('locationRequest', t('locreq_decline')), onclick: () => declineLocationRequest(m) }, t('locreq_decline')),
      h('button', { class: 'locreq-share', disabled: locked, title: lockTitle('locationRequest', t('locreq_share')), onclick: () => shareLocationDialog(m) }, icon('place'), t('locreq_share')),
    );
  }
  return h(
    'div',
    { class: `locreq ${state}` },
    h(
      'div',
      { class: 'locreq-head' },
      h('span', { class: 'locreq-icon' }, icon('place')),
      h('div', { class: 'locreq-body' }, h('div', { class: 'locreq-title' }, title), h('div', { class: 'locreq-status' }, icon(status[0]), h('span', {}, status[1]))),
    ),
    actions,
  );
}

/** Im Einzelchat um den Live-Standort bitten (Anhang-Menü). Läuft schon eine Anfrage, sagt das Handy es. */
function requestLiveLocation() {
  const c = currentChat();
  if (!c || c.group || c.broadcast) return;
  api.rpc('locationRequest', { chat: c.id }).catch((e) => toast(errorText(e)));
}

/** Gibt es hier „Live-Standort anfragen“? Nur in Einzelchats mit nicht blockierten Kontakten. */
function canRequestLiveLocation(c = currentChat()) {
  return !!c && !c.group && !c.broadcast && !c.blocked;
}

function declineLocationRequest(m) {
  api.rpc('locationDecline', { message: m.id }).catch((e) => toast(errorText(e)));
}

/** „Teilen“: Dauer wählen wie in der App, dann ans Handy – das startet selbst oder lässt dort bestätigen. */
function shareLocationDialog(m) {
  let choice = LOCREQ_DURATIONS[1];
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog locreq-dialog', role: 'dialog' },
      h('h3', {}, t('locreq_share_title')),
      h('p', {}, t('locreq_share_text', { name: m.sender || '' })),
      h(
        'div',
        { class: 'radio-list' },
        LOCREQ_DURATIONS.map((ms) =>
          h(
            'label',
            { class: 'radio-row' },
            h('input', { type: 'radio', name: 'locreq-duration', checked: ms === choice, onchange: () => { choice = ms; } }),
            h('span', {}, locreqDuration(ms)),
          ),
        ),
      ),
      h(
        'div',
        { class: 'buttons' },
        h('button', { onclick: () => overlay.remove() }, t('cancel')),
        h('button', { class: 'locreq-confirm-share', onclick: () => { overlay.remove(); shareLocation(m, choice); } }, t('locreq_share')),
      ),
    ),
  );
  overlayRoot().append(overlay);
}

async function shareLocation(m, duration) {
  try {
    const result = await api.rpc('locationShare', { message: m.id, duration });
    if (result?.confirmOnPhone) {
      locreqConfirm.add(m.id);
      renderMessages();
      toast(t('locreq_confirm_phone_hint'));
    }
  } catch (e) {
    toast(errorText(e));
  }
}


// ---- src/renderer/cards.js ----
'use strict';
/* global h, icon, t, api, toast, errorText, simpleDialog, openMessageFile, saveMessageFile, initialsOf, javaHash, darkMode,
   INITIALS_DARK, INITIALS_LIGHT, LOCALE, fmtTime */

/*
 * Kontakte (Visitenkarten) und Termine im Chat am Computer. Das Handy schickt sie fertig gelesen im Feld „card“ der
 * Nachricht (DesktopCards.kt) – für Karten-Nachrichten und für .vcf-/.ics-Dateien (card.file). Speichern und mit der
 * Standard-App öffnen: Karten-Nachrichten holen ihre Datei per „media“ (card: true), Dateien gehen die gewohnten
 * Datei-Wege. Ältere Handys schicken kein „card“ – dann bleibt es beim Text bzw. bei der Datei.
 */

const CARD_RED = '#e5484d';

/** Karte einer Nachricht (Kontakte bzw. Termin); null, wenn keine dabei ist. */
function cardEl(m) {
  const card = m.card;
  if (card?.type === 'contact' && card.contacts?.length) return contactCardEl(m, card);
  if (card?.type === 'event' && card.event) return eventCardEl(m, card.event);
  return null;
}

/** „👤 Max Mustermann“ bzw. „📅 Teamtreffen“ – für Zitate; null ohne Karte. */
function cardPreview(m) {
  const card = m.card;
  if (card?.type === 'contact' && card.contacts?.length) return `👤 ${contactsLabel(card.contacts)}`;
  if (card?.type === 'event' && card.event) return `📅 ${card.event.title || t('card_event')}`;
  return null;
}

function contactsLabel(list) {
  return list.length === 1 ? list[0].name : t('card_contacts_label', { name: list[0].name, count: list.length - 1 });
}

/** Foto aus der vCard oder Initialen auf einer festen Farbe je Name (wie in der App). */
function cardAvatar(c, size) {
  const el = h('div', { class: 'avatar card-avatar', style: { width: `${size}px`, height: `${size}px`, fontSize: `${Math.round(size * 0.4)}px` } });
  if (c.photo) {
    el.append(h('img', { src: `data:image/jpeg;base64,${c.photo}`, alt: '' }));
    return el;
  }
  const initials = initialsOf(c.name);
  const pairs = darkMode.matches ? INITIALS_DARK : INITIALS_LIGHT;
  if (initials) {
    const [bg, fg] = pairs[((javaHash(c.name || '') % pairs.length) + pairs.length) % pairs.length];
    el.style.background = bg;
    el.style.color = fg;
    el.textContent = initials;
  } else {
    el.append(icon('person'));
  }
  return el;
}

function contactCardEl(m, card) {
  const list = card.contacts;
  const first = list[0];
  const single = list.length === 1;
  const primary = first.phones?.[0]?.value || first.emails?.[0]?.value || null;
  const fields = (first.phones?.length || 0) + (first.emails?.length || 0) + (first.addresses?.length || 0) + (first.urls?.length || 0);
  const more = Math.max(0, fields - (primary ? 1 : 0));
  const sub = [first.org, first.title].filter(Boolean).join(' · ');
  const head = h(
    'button',
    { class: 'card-head', title: t('card_details'), onclick: () => contactDetails(m) },
    single ? cardAvatar(first, 46) : h('span', { class: 'card-stack' }, list.slice(0, 3).map((c) => cardAvatar(c, 38))),
    h(
      'span',
      { class: 'card-body' },
      h('span', { class: 'card-title' }, single ? first.name : contactsLabel(list)),
      single && sub ? h('span', { class: 'card-sub' }, sub) : null,
      single && primary ? h('span', { class: 'card-line' }, primary) : null,
      single && more ? h('span', { class: 'card-sub' }, t('card_more', { count: more })) : null,
      single ? null : h('span', { class: 'card-sub' }, list.slice(1).map((c) => c.name).join(', ')),
    ),
  );
  return h(
    'div',
    { class: 'card contact-card' },
    head,
    h(
      'div',
      { class: 'card-actions' },
      h('button', { class: 'card-save', onclick: () => saveCard(m) }, icon('download'), t('card_save_vcf')),
      h('button', { class: 'card-open', onclick: () => contactDetails(m) }, single ? t('card_details') : t('card_view_all')),
    ),
  );
}

// ------------------------------------------------------------------ Termine

/** Termin als lokale Daten: ganztägig nach Datum (Ende ausschließlich), sonst nach Zeitpunkt. */
function eventDates(e) {
  if (e.allDay && e.startDate) {
    const [y1, m1, d1] = e.startDate.split('-').map(Number);
    const [y2, m2, d2] = (e.endDate || e.startDate).split('-').map(Number);
    return { start: new Date(y1, m1 - 1, d1), end: new Date(y2, m2 - 1, d2) };
  }
  return { start: new Date(e.start), end: new Date(e.end || e.start) };
}

function dayText(d, long) {
  const sameYear = d.getFullYear() === new Date().getFullYear();
  const opts = long ? { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' } : { weekday: 'short', day: 'numeric', month: 'short' };
  if (!long && !sameYear) opts.year = 'numeric';
  return new Intl.DateTimeFormat(LOCALE, opts).format(d);
}

/** „Di., 6. Okt. · 14:00–15:00“, ganztägig nur das Datum (mehrere Tage „… – …“), über Mitternacht mit beiden Tagen. */
function eventWhen(e, long = false) {
  const { start, end } = eventDates(e);
  if (e.allDay) {
    const last = new Date(end.getFullYear(), end.getMonth(), end.getDate() - 1);
    const range = last > start ? `${dayText(start, long)} – ${dayText(last, long)}` : dayText(start, long);
    return `${range} · ${t('card_all_day')}`;
  }
  const from = fmtTime.format(start);
  if (end <= start) return `${dayText(start, long)} · ${from}`;
  const midnight = end.getHours() === 0 && end.getMinutes() === 0 && end - start <= 86400000;
  if (start.toDateString() === end.toDateString() || midnight) return `${dayText(start, long)} · ${from}–${fmtTime.format(end)}`;
  return `${dayText(start, long)}, ${from} – ${dayText(end, long)}, ${fmtTime.format(end)}`;
}

/** Weicht die Zone des Termins von der eigenen ab: „13:00–14:00 in London“, sonst null. */
function eventZoneHint(e) {
  if (e.allDay || !e.zone) return null;
  try {
    const there = new Intl.DateTimeFormat(LOCALE, { hour: '2-digit', minute: '2-digit', timeZone: e.zone });
    const here = new Intl.DateTimeFormat(LOCALE, { hour: '2-digit', minute: '2-digit' });
    const start = new Date(e.start);
    const end = new Date(e.end || e.start);
    if (there.format(start) === here.format(start)) return null;
    const times = end > start ? `${there.format(start)}–${there.format(end)}` : there.format(start);
    const place = /^[A-Za-z]+\//.test(e.zone) ? e.zone.split('/').pop().replace(/_/g, ' ') : e.zone;
    return t('card_zone_hint', { times, place });
  } catch {
    return null;
  }
}

/** Kalenderblatt: Monat im roten Kopf, groß der Tag, darunter der Wochentag. */
function calendarTile(e, big = false) {
  const { start } = eventDates(e);
  const month = new Intl.DateTimeFormat(LOCALE, { month: 'short' }).format(start).replace(/\.$/, '').toLocaleUpperCase(LOCALE);
  return h(
    'span',
    { class: `cal-tile${big ? ' big' : ''}` },
    h('span', { class: 'cal-month', style: { background: CARD_RED } }, month),
    h('span', { class: 'cal-day' }, String(start.getDate())),
    h('span', { class: 'cal-weekday' }, new Intl.DateTimeFormat(LOCALE, { weekday: 'short' }).format(start)),
  );
}

function eventCardEl(m, e) {
  const hint = eventZoneHint(e);
  const head = h(
    'button',
    { class: 'card-head', title: t('card_details'), onclick: () => eventDetails(m) },
    calendarTile(e),
    h(
      'span',
      { class: 'card-body' },
      h('span', { class: 'card-title' }, e.title || t('card_untitled')),
      h('span', { class: 'card-line' }, eventWhen(e)),
      hint ? h('span', { class: 'card-sub' }, hint) : null,
      e.location ? h('span', { class: 'card-sub' }, `📍 ${e.location}`) : null,
      e.repeat ? h('span', { class: 'card-sub' }, `🔁 ${e.repeat}`) : null,
      e.description ? h('span', { class: 'card-desc' }, e.description) : null,
    ),
  );
  return h(
    'div',
    { class: 'card event-card' },
    head,
    h(
      'div',
      { class: 'card-actions' },
      h('button', { class: 'card-open', onclick: () => openCard(m) }, icon('open'), t('card_to_calendar')),
      h('button', { class: 'card-save', title: t('save_as'), onclick: () => saveCard(m) }, icon('download')),
    ),
  );
}

// ------------------------------------------------------------------ Speichern, öffnen, Details

/** Bytes und Name einer Karten-Nachricht vom Handy. */
async function cardBytes(m) {
  const r = await api.rpc('media', { message: m.id, card: true });
  const bin = atob(r.data);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return { bytes, name: r.name || (m.card?.type === 'event' ? 'event.ics' : 'contact.vcf') };
}

/** „Kontakt speichern (.vcf)“ bzw. Termin als .ics speichern – mit „Speichern unter“. */
async function saveCard(m) {
  if (m.card?.file) return saveMessageFile(m);
  try {
    const { bytes, name } = await cardBytes(m);
    const saved = await api.saveBytes(bytes, name);
    if (saved) toast(t('saved_to', { path: saved }));
  } catch (err) {
    toast(errorText(err));
  }
}

/** „Zum Kalender (.ics)“ bzw. Kontakt mit der Standard-App öffnen (Kalender, Adressbuch). */
async function openCard(m) {
  if (m.card?.file) return openMessageFile(m);
  try {
    const { bytes, name } = await cardBytes(m);
    await api.openBytes(bytes, name);
  } catch (err) {
    toast(errorText(err));
  }
}

function copyValue(value) {
  api.copyText(value).then(() => toast(t('card_copied')));
}

/** Zeile in den Details: Wert und Art; Klick kopiert (bzw. öffnet Webseite und Karte). */
function cardField(label, value, open) {
  return h(
    'button',
    { class: 'card-field', title: open ? t('open') : t('copy_text'), onclick: () => (open ? api.openExternal(open) : copyValue(value)) },
    h('span', { class: 'card-field-value' }, value),
    label ? h('span', { class: 'card-field-label' }, label) : null,
  );
}

function webUrl(url) {
  const u = String(url || '').trim();
  if (/^https?:\/\//i.test(u)) return u;
  if (/^[a-z][a-z0-9+.-]*:(?!\d)/i.test(u)) return null;
  return `https://${u}`;
}

/** Geburtstag wie in der App: „1985-04-12“ → „12. April 1985“, ohne Jahr „--04-12“ → „12. April“; sonst unverändert. */
function birthdayText(raw, locale) {
  const s = String(raw || '').trim();
  const full = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s);
  const noYear = /^--(\d{2})-(\d{2})$/.exec(s);
  try {
    if (full) return new Intl.DateTimeFormat(locale, { day: 'numeric', month: 'long', year: 'numeric', timeZone: 'UTC' }).format(Date.UTC(+full[1], +full[2] - 1, +full[3]));
    // Schaltjahr als Platzhalter, damit auch der 29. Februar bleibt.
    if (noYear) return new Intl.DateTimeFormat(locale, { day: 'numeric', month: 'long', timeZone: 'UTC' }).format(Date.UTC(2000, +noYear[1] - 1, +noYear[2]));
  } catch {
    // Unbekannte Sprache: wie geliefert.
  }
  return s.replace(/^--/, '');
}

function contactDetails(m) {
  const list = m.card?.contacts || [];
  const sections = list.map((c) =>
    h(
      'div',
      { class: 'card-detail' },
      h(
        'div',
        { class: 'card-detail-head' },
        cardAvatar(c, 56),
        h('div', {}, h('div', { class: 'card-detail-name' }, c.name), c.org || c.title ? h('div', { class: 'card-sub' }, [c.title, c.org].filter(Boolean).join(' · ')) : null),
      ),
      (c.phones || []).map((f) => cardField(f.label, f.value)),
      (c.emails || []).map((f) => cardField(f.label, f.value)),
      (c.addresses || []).map((a) => cardField(a.label, (a.lines || [a.value]).join('\n'), `https://www.openstreetmap.org/search?query=${encodeURIComponent(a.value)}`)),
      (c.urls || []).map((f) => cardField(f.label, f.value, webUrl(f.value))),
      c.birthday ? cardField(t('card_birthday'), birthdayText(c.birthday, LOCALE)) : null,
      c.note ? cardField(t('card_note'), c.note) : null,
    ),
  );
  const overlay = simpleDialog(list.length > 1 ? t('card_contacts_n', { count: list.length }) : list[0]?.name || t('card_contact'), [
    ...sections,
    h('div', { class: 'card-detail-actions' }, h('button', { onclick: () => saveCard(m) }, icon('download'), t('card_save_vcf')), h('button', { onclick: () => openCard(m) }, icon('open'), t('open'))),
  ]);
  overlay.querySelector('.dialog').classList.add('card-dialog');
  return overlay;
}

function eventDetails(m) {
  const e = m.card?.event;
  if (!e) return null;
  const hint = eventZoneHint(e);
  const overlay = simpleDialog(e.title || t('card_untitled'), [
    h('div', { class: 'card-detail-head' }, calendarTile(e, true), h('div', {}, h('div', { class: 'card-line' }, eventWhen(e, true)), hint ? h('div', { class: 'card-sub' }, hint) : null)),
    e.location ? cardField(t('card_location'), e.location, `https://www.openstreetmap.org/search?query=${encodeURIComponent(e.location)}`) : null,
    e.repeat ? cardField(t('card_repeat'), e.repeat) : null,
    e.url ? cardField('', e.url, webUrl(e.url)) : null,
    e.description ? h('div', { class: 'card-detail-desc' }, e.description) : null,
    h('div', { class: 'card-detail-actions' }, h('button', { onclick: () => openCard(m) }, icon('open'), t('card_to_calendar')), h('button', { onclick: () => saveCard(m) }, icon('download'), t('card_save_ics'))),
  ]);
  overlay.querySelector('.dialog').classList.add('card-dialog');
  return overlay;
}

if (typeof module === 'object' && module.exports) module.exports = { eventDates, webUrl, birthdayText };


// ---- src/renderer/callcodec.js ----
'use strict';

/*
 * Formate und Regeln der Anrufe – genau wie in der App (app/…/meshup/call): IMA-ADPCM (Adpcm.kt),
 * Jitterpuffer (CallAudio.kt mit JitterControl.kt), Videofragmente (VideoPackets.kt) samt
 * VideoReassembler und VideoDelayMonitor, die Bitratenregelung aus VideoSender.kt, das Profil für
 * den geteilten Bildschirm (VideoProfile.kt) und was WebCodecs für H.264 braucht (NAL-Einheiten
 * trennen, Codec-Name aus dem SPS).
 *
 * Läuft unverändert in der Oberfläche (window.MeshCallCodec), im AudioWorklet (callworklet.js)
 * und unter Node (test/call-codec.test.js prüft gegen Vektoren aus dem Kotlin-Code).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshCallCodec = api;
})(globalThis, () => {
  const clamp = (v, lo, hi) => (v < lo ? lo : v > hi ? hi : v);

  // ---------------------------------------------------------------- IMA-ADPCM (Adpcm.kt)

  const STEPS = Int32Array.of(
    7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
    50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230,
    253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963,
    1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327,
    3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487,
    12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
  );
  const INDEX_TABLE = Int8Array.of(-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8);
  const ADPCM_HEADER = 3;

  /** Zustand des Encoders – läuft über die Blöcke weiter wie Adpcm.EncoderState. */
  function encoderState() {
    return { predictor: 0, index: 0 };
  }

  /** count Abtastwerte (Int16Array) → Block: predictor i16 LE | index u8 | Nibbles (erstes Sample unten). */
  function adpcmEncode(pcm, count, state) {
    const out = new Uint8Array(ADPCM_HEADER + ((count + 1) >> 1));
    out[0] = state.predictor & 0xff;
    out[1] = (state.predictor >> 8) & 0xff;
    out[2] = state.index;
    let predictor = state.predictor;
    let index = state.index;
    for (let i = 0; i < count; i++) {
      let step = STEPS[index];
      let diff = pcm[i] - predictor;
      let nibble = 0;
      if (diff < 0) {
        nibble = 8;
        diff = -diff;
      }
      let delta = step >> 3;
      if (diff >= step) {
        nibble |= 4;
        diff -= step;
        delta += step;
      }
      step >>= 1;
      if (diff >= step) {
        nibble |= 2;
        diff -= step;
        delta += step;
      }
      step >>= 1;
      if (diff >= step) {
        nibble |= 1;
        delta += step;
      }
      predictor = clamp(nibble & 8 ? predictor - delta : predictor + delta, -32768, 32767);
      index = clamp(index + INDEX_TABLE[nibble], 0, 88);
      const pos = ADPCM_HEADER + (i >> 1);
      out[pos] = i % 2 === 0 ? nibble : out[pos] | (nibble << 4);
    }
    state.predictor = predictor;
    state.index = index;
    return out;
  }

  /** Dekodiert einen Block aus block[offset, offset+length) nach out; liefert die Anzahl Abtastwerte. */
  function adpcmDecode(block, offset, length, out) {
    if (length < ADPCM_HEADER) return 0;
    let predictor = block[offset] | (block[offset + 1] << 8);
    if (predictor & 0x8000) predictor -= 0x10000;
    let index = clamp(block[offset + 2], 0, 88);
    const samples = Math.min(out.length, (length - ADPCM_HEADER) * 2);
    for (let i = 0; i < samples; i++) {
      const byte = block[offset + ADPCM_HEADER + (i >> 1)];
      const nibble = i % 2 === 0 ? byte & 0x0f : (byte >> 4) & 0x0f;
      const step = STEPS[index];
      let delta = step >> 3;
      if (nibble & 4) delta += step;
      if (nibble & 2) delta += step >> 1;
      if (nibble & 1) delta += step >> 2;
      predictor = clamp(nibble & 8 ? predictor - delta : predictor + delta, -32768, 32767);
      index = clamp(index + INDEX_TABLE[nibble], 0, 88);
      out[i] = predictor;
    }
    return samples;
  }

  // ---------------------------------------------------------------- Ton: Pakete und Jitterpuffer

  /** 16 kHz, 20-ms-Blöcke – wie CallAudio.RATE/FRAME. */
  const RATE = 16000;
  const FRAME = 320;
  const QUEUE = 64;
  /** Mittlerer Pegel, unter dem ein Block als Sprechpause gilt (≈ −40 dBFS). */
  const QUIET_LEVEL = 330;

  /** Tonpaket: seq (u16 BE) | ADPCM-Block. */
  function audioPacket(seq, block) {
    const packet = new Uint8Array(2 + block.length);
    packet[0] = (seq >> 8) & 0xff;
    packet[1] = seq & 0xff;
    packet.set(block, 2);
    return packet;
  }

  /** Mittlerer Betrag der Abtastwerte eines Blocks (0 … 32768). */
  function meanLevel(frame) {
    let sum = 0;
    for (let i = 0; i < frame.length; i++) sum += Math.abs(frame[i]);
    return frame.length ? sum / frame.length : 0;
  }

  const isQuiet = (frame) => meanLevel(frame) < QUIET_LEVEL;

  const JITTER = {
    MIN_FRAMES: 3,
    MAX_FRAMES: 16,
    LONG_GAP_MS: 1000,
    /** 10 s ohne Abriss, bevor der Vorlauf schrumpft. */
    CALM_FRAMES: 500,
    SLACK: 2,
    /** Überschuss erst nach 1 s abbauen, mitten im Satz erst nach 3 s; dazwischen ≥ 200 ms Abstand. */
    EXCESS_FRAMES: 50,
    FORCE_FRAMES: 150,
    SKIP_SPACING: 10,
    BURST_FRAMES: 6,
  };

  /**
   * Wie viel Vorlauf der Jitterpuffer hält, in 20-ms-Blöcken (JitterControl.kt): anfangs 60 ms,
   * nach Abrissen bis 320 ms, nach ruhiger Zeit wieder weniger; Überschuss wird abgebaut.
   */
  class JitterControl {
    constructor(minFrames = JITTER.MIN_FRAMES, maxFrames = JITTER.MAX_FRAMES) {
      this.minFrames = minFrames;
      this.maxFrames = maxFrames;
      this.target = minFrames;
      this.played = 0;
      this.lowest = Infinity;
      this.excess = 0;
    }

    /** Ab so viel Vorrat sofort verwerfen (Stoß nach einem Hänger). */
    get burstLimit() {
      return this.target + JITTER.BURST_FRAMES;
    }

    /** Der Puffer lief leer und bekam nach gapMs wieder etwas; refilled = es wurde neu vorgepuffert. */
    onUnderrun(gapMs, refilled) {
      this.played = 0;
      this.lowest = Infinity;
      if (gapMs > JITTER.LONG_GAP_MS) return;
      this.target = Math.min(this.maxFrames, this.target + (refilled ? 2 : 1));
    }

    /** Ein Block wurde abgespielt; queued = was danach noch wartet. */
    onPlayed(queued) {
      if (queued < this.lowest) this.lowest = queued;
      if (++this.played < JITTER.CALM_FRAMES) return;
      // Eine Weile ohne Abriss und nie knapp: einen Block weniger.
      if (this.lowest >= 2 && this.target > this.minFrames) this.target--;
      this.played = 0;
      this.lowest = Infinity;
    }

    /** Den nächsten Block auslassen, um aufgestaute Verzögerung abzubauen? quiet = Sprechpause. */
    skip(queued, quiet) {
      if (queued <= this.target + JITTER.SLACK) {
        this.excess = 0;
        return false;
      }
      this.excess++;
      if (this.excess < JITTER.EXCESS_FRAMES || (!quiet && this.excess < JITTER.FORCE_FRAMES)) return false;
      this.excess = JITTER.EXCESS_FRAMES - JITTER.SKIP_SPACING;
      return true;
    }
  }

  /**
   * Jitterpuffer eines Absenders wie CallAudio.receive/playback, nur gezogen statt geschoben: Die
   * Wiedergabe (AudioWorklet) holt mit next() den nächsten 20-ms-Block, sobald sie ihn braucht.
   * Verdecken: erster fehlender Block = letzter halb so laut, danach Stille; nach mehr als drei
   * Fehlblöcken wird neu vorgepuffert.
   */
  class JitterBuffer {
    constructor() {
      this.queue = [];
      this.lastSeq = -1;
      this.jitter = new JitterControl();
      this.primed = false;
      this.misses = 0;
      this.dryAt = null;
      this.last = null;
      this.stats = { received: 0, played: 0, concealed: 0, skipped: 0, dropped: 0 };
    }

    /** Ein Paket seq | ADPCM-Block. Nach einem Verbindungswechsel kommt evtl. Altes – das fällt weg. */
    receive(packet) {
      if (packet.length < 2 + ADPCM_HEADER) return false;
      const seq = (packet[0] << 8) | packet[1];
      if (this.lastSeq >= 0 && ((seq - this.lastSeq) & 0xffff) > 0x8000) return false;
      this.lastSeq = seq;
      const pcm = new Int16Array(FRAME);
      if (adpcmDecode(packet, 2, packet.length - 2, pcm) !== FRAME) return false;
      if (this.queue.length >= QUEUE) {
        this.queue.shift();
        this.stats.dropped++;
      }
      this.queue.push(pcm);
      this.stats.received++;
      return true;
    }

    /** Nächster Block zum Abspielen (Int16Array) oder null für Stille; now in ms. */
    next(now) {
      for (;;) {
        if (!this.primed) {
          if (this.dryAt !== null && this.queue.length > 0) {
            // Wieder Ton nach einem Abriss – war die Lücke kurz, braucht es mehr Vorlauf.
            this.jitter.onUnderrun(now - this.dryAt, true);
            this.dryAt = null;
          }
          if (this.queue.length < this.jitter.target) return null;
          while (this.queue.length > this.jitter.target) this.queue.shift(); // nach einem Stoß nicht mehr als nötig
          this.primed = true;
          this.misses = 0;
        }
        while (this.queue.length > this.jitter.burstLimit) this.queue.shift(); // Verzögerung begrenzen
        const frame = this.queue.shift();
        if (!frame) {
          // Kurze Lücken überbrücken: letzten Block leiser wiederholen, dann Stille.
          if (this.misses++ === 0) this.dryAt = now;
          if (this.misses > 3) this.primed = false;
          this.stats.concealed++;
          if (this.misses !== 1 || !this.last) return null;
          const prev = this.last;
          const half = new Int16Array(FRAME);
          for (let i = 0; i < FRAME; i++) half[i] = (prev[i] / 2) | 0;
          return half;
        }
        if (this.misses > 0) {
          this.jitter.onUnderrun(now - this.dryAt, false);
          this.misses = 0;
          this.dryAt = null;
        }
        if (this.jitter.skip(this.queue.length, isQuiet(frame))) {
          this.stats.skipped++;
          continue;
        }
        this.last = frame;
        this.jitter.onPlayed(this.queue.length);
        this.stats.played++;
        return frame;
      }
    }
  }

  // ---------------------------------------------------------------- Video: Fragmente (VideoPackets.kt)

  const VIDEO_HEADER = 18;
  const MAX_PACKET = 48 * 1024;
  const FLAG_KEYFRAME = 0x01;
  const FLAG_CONFIG = 0x02;
  /** Geteilter Bildschirm: der Empfänger zeigt ihn ganz (eingepasst) statt beschnitten. */
  const FLAG_SCREEN = 0x04;
  /** Obergrenze je Bild – schützt den Empfänger vor unsinnigen Anzahlen. */
  const MAX_FRAGMENTS = 64;
  const MAX_DIMENSION = 4096;
  const KEYFRAME_REQUEST_INTERVAL_MS = 1000;
  /** Fragmente eines Bildes, das so lange nicht fertig wird, kommen nicht mehr. */
  const STALE_MS = 2000;
  const MAX_PENDING = 8;
  /** Signale an die Gegenseite (CallSignal.KEYFRAME, CallSignal.VIDEO_SLOW). */
  const SIGNAL = { KEYFRAME: 8, VIDEO_SLOW: 9 };

  const u32 = (b, at) => ((b[at] << 24) | (b[at + 1] << 16) | (b[at + 2] << 8) | b[at + 3]) >>> 0;
  const u16 = (b, at) => (b[at] << 8) | b[at + 1];

  function putU32(b, at, v) {
    b[at] = (v >>> 24) & 0xff;
    b[at + 1] = (v >>> 16) & 0xff;
    b[at + 2] = (v >>> 8) & 0xff;
    b[at + 3] = v & 0xff;
  }

  function putU16(b, at, v) {
    b[at] = (v >> 8) & 0xff;
    b[at + 1] = v & 0xff;
  }

  /**
   * Teilt ein Bild {seq, timestampMs, keyframe, rotation, width, height, config, data, screen} in
   * Fragmente zu höchstens maxPacket Byte. Kopf (18 Byte, BE): u32 seq | u32 Zeit ms | u8 Flags |
   * u8 Drehung/90 | u16 Fragment | u16 Fragmente | u16 Breite | u16 Höhe. Flags: Bit 0 Schlüsselbild,
   * Bit 1 mit SPS/PPS, Bit 2 Bildschirm. Inhalt mit SPS/PPS: u16 Länge | SPS/PPS | Bild.
   * Leer, wenn das Bild zu groß ist (dann lieber verwerfen).
   */
  function splitFrame(frame, maxPacket = MAX_PACKET) {
    if (!(maxPacket > VIDEO_HEADER)) throw new Error('Paket zu klein');
    const config = frame.config && frame.config.length > 0 && frame.config.length <= 0xffff ? frame.config : null;
    const payloadSize = (config ? 2 + config.length : 0) + frame.data.length;
    const chunk = maxPacket - VIDEO_HEADER;
    const count = Math.max(1, Math.ceil(payloadSize / chunk));
    if (count > MAX_FRAGMENTS || frame.data.length === 0) return [];
    const payload = new Uint8Array(payloadSize);
    let offset = 0;
    if (config) {
      putU16(payload, 0, config.length);
      payload.set(config, 2);
      offset = 2 + config.length;
    }
    payload.set(frame.data, offset);
    const flags = (frame.keyframe ? FLAG_KEYFRAME : 0) | (config ? FLAG_CONFIG : 0) | (frame.screen ? FLAG_SCREEN : 0);
    const rotation = (((Math.trunc(frame.rotation / 90)) % 4) + 4) % 4;
    const out = [];
    for (let i = 0; i < count; i++) {
      const start = i * chunk;
      const n = Math.min(chunk, payloadSize - start);
      const packet = new Uint8Array(VIDEO_HEADER + n);
      putU32(packet, 0, frame.seq);
      putU32(packet, 4, frame.timestampMs);
      packet[8] = flags;
      packet[9] = rotation;
      putU16(packet, 10, i);
      putU16(packet, 12, count);
      putU16(packet, 14, frame.width);
      putU16(packet, 16, frame.height);
      packet.set(payload.subarray(start, start + n), VIDEO_HEADER);
      out.push(packet);
    }
    return out;
  }

  /** Ein Fragment lesen; null = ungültig. */
  function parsePacket(packet) {
    if (packet.length <= VIDEO_HEADER) return null;
    const index = u16(packet, 10);
    const count = u16(packet, 12);
    const rotation = packet[9];
    const width = u16(packet, 14);
    const height = u16(packet, 16);
    if (count < 1 || count > MAX_FRAGMENTS || index >= count || rotation > 3) return null;
    if (width < 1 || width > MAX_DIMENSION || height < 1 || height > MAX_DIMENSION) return null;
    const flags = packet[8];
    return {
      seq: u32(packet, 0),
      timestampMs: u32(packet, 4),
      flags,
      rotation: rotation * 90,
      index,
      count,
      width,
      height,
      payload: packet.subarray(VIDEO_HEADER),
      keyframe: (flags & FLAG_KEYFRAME) !== 0,
      screen: (flags & FLAG_SCREEN) !== 0,
    };
  }

  /** Ist die Nummer a neuer als b? Mit Überlauf bei 2³². */
  function isNewer(a, b) {
    const d = (a - b) >>> 0;
    return d !== 0 && d < 0x80000000;
  }

  /**
   * Setzt Bilder aus Fragmenten zusammen (VideoReassembler): Unvollständige und veraltete fallen
   * weg, nach einer Lücke geht es erst mit dem nächsten Schlüsselbild weiter – angefordert
   * höchstens einmal pro Sekunde. Fragmente dürfen in falscher Reihenfolge kommen.
   */
  class VideoReassembler {
    constructor(now = () => Date.now()) {
      this.now = now;
      this.pending = new Map();
      this.lastSeq = -1;
      this.waitingForKeyframe = true;
      this.keyframeWanted = false;
      this.lastRequestAt = 0;
      this.requested = false;
    }

    /** Ein Fragment von der Leitung; liefert ein vollständiges, dekodierbares Bild oder null. */
    accept(packet) {
      const p = parsePacket(packet);
      if (!p) return null;
      const t = this.now();
      // Schon geliefert oder älter als das zuletzt gelieferte Bild.
      if (this.lastSeq >= 0 && !isNewer(p.seq, this.lastSeq)) return null;
      for (const [seq, partial] of this.pending) if (t - partial.since > STALE_MS) this.pending.delete(seq);
      let partial = this.pending.get(p.seq);
      if (!partial) {
        if (this.pending.size >= MAX_PENDING) {
          let oldest = null;
          for (const [seq, other] of this.pending) if (oldest === null || other.since < this.pending.get(oldest).since) oldest = seq;
          this.pending.delete(oldest);
        }
        partial = { first: p, since: t, parts: new Array(p.count).fill(null), received: 0 };
        this.pending.set(p.seq, partial);
      }
      const f = partial.first;
      const matches = p.count === f.count && p.flags === f.flags && p.timestampMs === f.timestampMs && p.rotation === f.rotation && p.width === f.width && p.height === f.height;
      if (!matches || partial.parts[p.index] !== null) return null;
      partial.parts[p.index] = p.payload;
      partial.received++;
      if (partial.received < partial.parts.length) return null;

      this.pending.delete(p.seq);
      // Ältere, noch unvollständige Bilder sind jetzt wertlos.
      for (const seq of [...this.pending.keys()]) if (!isNewer(seq, p.seq)) this.pending.delete(seq);
      const frame = assemble(p.seq, partial);
      if (!frame) {
        this.needKeyframe();
        return null;
      }
      return this.deliver(frame);
    }

    deliver(frame) {
      const contiguous = this.lastSeq >= 0 && frame.seq === (this.lastSeq + 1) >>> 0;
      if (!frame.keyframe && (this.waitingForKeyframe || !contiguous)) {
        // Ohne das fehlende Bild wäre dieses nur Bildsalat.
        this.needKeyframe();
        return null;
      }
      this.lastSeq = frame.seq;
      if (frame.keyframe) {
        this.waitingForKeyframe = false;
        this.keyframeWanted = false;
      }
      return frame;
    }

    /** Bis zum nächsten Schlüsselbild nichts mehr liefern und eines anfordern (Lücke, Decoderfehler). */
    needKeyframe() {
      this.waitingForKeyframe = true;
      this.keyframeWanted = true;
    }

    /** Gegenseite hat ihr Bild ausgeschaltet: neu mit einem Schlüsselbild beginnen, ohne nachzufragen. */
    reset() {
      this.pending.clear();
      this.waitingForKeyframe = true;
      this.keyframeWanted = false;
    }

    /** Soll jetzt ein Schlüsselbild angefordert werden? Höchstens einmal pro Sekunde. */
    takeKeyframeRequest() {
      if (!this.keyframeWanted) return false;
      const t = this.now();
      if (this.requested && t - this.lastRequestAt < KEYFRAME_REQUEST_INTERVAL_MS) return false;
      this.requested = true;
      this.lastRequestAt = t;
      return true;
    }
  }

  function assemble(seq, partial) {
    const size = partial.parts.reduce((n, part) => n + part.length, 0);
    const payload = new Uint8Array(size);
    let at = 0;
    for (const part of partial.parts) {
      payload.set(part, at);
      at += part.length;
    }
    const first = partial.first;
    let offset = 0;
    let config = null;
    if (first.flags & FLAG_CONFIG) {
      if (payload.length < 2) return null;
      const len = u16(payload, 0);
      if (len === 0 || 2 + len >= payload.length) return null;
      config = payload.slice(2, 2 + len);
      offset = 2 + len;
    }
    return {
      seq,
      timestampMs: first.timestampMs,
      keyframe: first.keyframe,
      rotation: first.rotation,
      width: first.width,
      height: first.height,
      config,
      data: offset === 0 ? payload : payload.subarray(offset),
      screen: (first.flags & FLAG_SCREEN) !== 0,
    };
  }

  const DELAY = { WINDOW_MS: 10000, CONGESTED_MS: 400, SUSTAIN_MS: 500, REPORT_INTERVAL_MS: 2000 };

  /**
   * Erkennt Stau unterwegs (VideoDelayMonitor): Ankunft minus Aufnahmezeit, verglichen mit dem
   * kleinsten Wert der letzten Sekunden. Liegt der Abstand eine Weile deutlich darüber, soll die
   * Gegenseite die Bitrate senken. Meldet höchstens alle zwei Sekunden.
   */
  class VideoDelayMonitor {
    constructor(now = () => Date.now()) {
      this.now = now;
      this.window = [];
      this.congestedSince = -1;
      this.lastReport = 0;
      this.reported = false;
    }

    /** true = jetzt eine niedrigere Bitrate anfordern. */
    onFrame(timestampMs) {
      const t = this.now();
      const offset = t - timestampMs;
      const w = this.window;
      while (w.length && w[w.length - 1][1] >= offset) w.pop();
      w.push([t, offset]);
      while (w[0][0] < t - DELAY.WINDOW_MS) w.shift();
      const excess = offset - w[0][1];
      if (excess < DELAY.CONGESTED_MS / 2) {
        this.congestedSince = -1;
        return false;
      }
      if (excess < DELAY.CONGESTED_MS) return false;
      if (this.congestedSince < 0) this.congestedSince = t;
      if (t - this.congestedSince < DELAY.SUSTAIN_MS) return false;
      if (this.reported && t - this.lastReport < DELAY.REPORT_INTERVAL_MS) return false;
      this.reported = true;
      this.lastReport = t;
      return true;
    }

    reset() {
      this.window = [];
      this.congestedSince = -1;
    }
  }

  // ---------------------------------------------------------------- Bitrate (VideoSender.kt)

  const RATE_CONTROL = { SYNC_INTERVAL_MS: 1000, LOWER_INTERVAL_MS: 500, RAISE_AFTER_MS: 4000, RAISE_INTERVAL_MS: 2000 };

  /**
   * Bitrate und Schlüsselbilder des Senders wie in VideoSender.adapt/lower: senken auf
   * max(Profil/4, ×0,7), höchstens alle 500 ms; nach 4 s ohne Senken alle 2 s ×1,15 bis zum
   * Profilwert; Schlüsselbild auf Anforderung höchstens einmal pro Sekunde.
   */
  class BitrateControl {
    constructor(profileBitrate) {
      this.profile = profileBitrate;
      this.bitrate = profileBitrate;
      this.lastLowerAt = -Infinity;
      this.lastRaiseAt = -Infinity;
      this.lastSyncAt = -Infinity;
      this.keyframeWanted = false;
      this.slowReported = false;
      this.newPath = false;
    }

    /** Neues Profil (andere Verbindung): wieder mit dessen Bitrate. */
    setProfile(profileBitrate) {
      if (profileBitrate === this.profile) return;
      this.profile = profileBitrate;
      this.bitrate = profileBitrate;
    }

    requestKeyframe() {
      this.keyframeWanted = true;
    }

    /** Bei der Gegenseite kommen die Bilder immer später an. */
    onRemoteSlow() {
      this.slowReported = true;
    }

    /** Neuer Weg zur Gegenseite: mit voller Bitrate und einem Schlüsselbild weiter. */
    onNewPath() {
      this.newPath = true;
      this.keyframeWanted = true;
    }

    /** Vor jedem Bild: {changed: Bitrate geändert, keyframe: jetzt ein Schlüsselbild}. */
    adapt(now) {
      let changed = false;
      if (this.newPath) {
        this.newPath = false;
        if (this.bitrate < this.profile) {
          this.bitrate = this.profile;
          changed = true;
        }
      }
      if (this.slowReported) {
        this.slowReported = false;
        if (this.lower(now)) changed = true;
      }
      // Langsam wieder hoch, solange es eine Weile ohne Stau lief.
      if (this.bitrate < this.profile && now - this.lastLowerAt > RATE_CONTROL.RAISE_AFTER_MS && now - this.lastRaiseAt > RATE_CONTROL.RAISE_INTERVAL_MS) {
        this.bitrate = Math.min(this.profile, Math.floor((this.bitrate * 115) / 100));
        this.lastRaiseAt = now;
        changed = true;
      }
      let keyframe = false;
      if (this.keyframeWanted && now - this.lastSyncAt >= RATE_CONTROL.SYNC_INTERVAL_MS) {
        this.keyframeWanted = false;
        this.lastSyncAt = now;
        keyframe = true;
      }
      return { changed, keyframe };
    }

    /** Senken; false = gerade erst gesenkt. */
    lower(now) {
      if (now - this.lastLowerAt < RATE_CONTROL.LOWER_INTERVAL_MS) return false;
      this.bitrate = Math.max(Math.floor(this.profile / 4), Math.floor((this.bitrate * 7) / 10));
      this.lastLowerAt = now;
      return true;
    }
  }

  // ---------------------------------------------------------------- Geteilter Bildschirm (VideoProfile.kt)

  /**
   * Profil für den geteilten Bildschirm aus dem Kamera-Profil des Anrufs (VideoProfile.screen):
   * Schrift muss lesbar bleiben – mehr Pixel, dafür wenige Bilder je Sekunde. width = height =
   * längere Seite. Nach der Größe wie im Protokoll: 640×480 → 1280, 12 fps, 1,2 Mbit; 480×360
   * (Mesh-Node, Gruppe) → 960, 8 fps, 600 kbit; 320×240 (Gruppe über Mesh-Node) → 720, 6 fps,
   * 300 kbit mit 16-KiB-Fragmenten.
   */
  function screenProfile(camera) {
    if (camera.width <= 320) return { width: 720, height: 720, fps: 6, bitrate: 300000, maxPacket: 16 * 1024 };
    const maxPacket = camera.maxPacket || MAX_PACKET;
    if (camera.width <= 480) return { width: 960, height: 960, fps: 8, bitrate: 600000, maxPacket };
    return { width: 1280, height: 1280, fps: 12, bitrate: 1200000, maxPacket };
  }

  /**
   * Größe für den Bildschirm-Encoder (VideoProfile.screenSize): Seitenverhältnis wie width×height,
   * längere Seite höchstens longSide, beide Kanten auf Vielfache von 16 abgerundet.
   */
  function screenSize(width, height, longSide) {
    const scale = Math.min(1, longSide / Math.max(width, height));
    return { width: Math.max(16, Math.trunc(width * scale) & ~15), height: Math.max(16, Math.trunc(height * scale) & ~15) };
  }

  // ---------------------------------------------------------------- H.264 (Annex B)

  /** NAL-Einheiten eines Annex-B-Stroms: [{type, start, end}] – start/end ohne Startcode. */
  function nalUnits(bytes) {
    const out = [];
    let i = 0;
    let begin = -1;
    while (i + 2 < bytes.length) {
      if (bytes[i] === 0 && bytes[i + 1] === 0 && bytes[i + 2] === 1) {
        if (begin >= 0) {
          let end = i;
          while (end > begin && bytes[end - 1] === 0) end--; // Nullen vor dem nächsten Startcode
          out.push({ type: bytes[begin] & 0x1f, start: begin, end });
        }
        i += 3;
        begin = i;
      } else {
        i++;
      }
    }
    if (begin >= 0 && begin < bytes.length) out.push({ type: bytes[begin] & 0x1f, start: begin, end: bytes.length });
    return out;
  }

  const START_CODE = Uint8Array.of(0, 0, 0, 1);

  function joinNals(bytes, units) {
    const size = units.reduce((n, u) => n + 4 + (u.end - u.start), 0);
    const out = new Uint8Array(size);
    let at = 0;
    for (const u of units) {
      out.set(START_CODE, at);
      out.set(bytes.subarray(u.start, u.end), at + 4);
      at += 4 + (u.end - u.start);
    }
    return out;
  }

  /**
   * Ausgabe des Encoders (Annex B) wie MediaCodec in der App: SPS/PPS (NAL 7/8) als config mit
   * Startcodes, getrennt vom Bild. config = null, wenn das Bild keine trägt.
   */
  function splitConfig(bytes) {
    const units = nalUnits(bytes);
    const config = units.filter((u) => u.type === 7 || u.type === 8);
    if (!config.length) return { config: null, data: bytes };
    return { config: joinNals(bytes, config), data: joinNals(bytes, units.filter((u) => u.type !== 7 && u.type !== 8)) };
  }

  /** Codec-Name für WebCodecs aus dem SPS, z. B. „avc1.42c01e“; null ohne SPS. */
  function codecFromSps(bytes) {
    if (!bytes) return null;
    const sps = nalUnits(bytes).find((u) => u.type === 7 && u.end - u.start >= 4);
    if (!sps) return null;
    const hex = (v) => v.toString(16).padStart(2, '0');
    return `avc1.${hex(bytes[sps.start + 1])}${hex(bytes[sps.start + 2])}${hex(bytes[sps.start + 3])}`;
  }

  function concatBytes(a, b) {
    const out = new Uint8Array(a.length + b.length);
    out.set(a, 0);
    out.set(b, a.length);
    return out;
  }

  function sameBytes(a, b) {
    if (a === b) return true;
    if (!a || !b || a.length !== b.length) return false;
    for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
    return true;
  }

  // ---------------------------------------------------------------- Base64 (für Node und Browser)

  function toBase64(bytes) {
    if (typeof Buffer !== 'undefined') return Buffer.from(bytes.buffer, bytes.byteOffset, bytes.byteLength).toString('base64');
    let s = '';
    for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
    return btoa(s);
  }

  function fromBase64(text) {
    if (typeof Buffer !== 'undefined') return new Uint8Array(Buffer.from(text, 'base64'));
    const bin = atob(text);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }

  return {
    ADPCM_HEADER,
    RATE,
    FRAME,
    QUIET_LEVEL,
    JITTER,
    VIDEO_HEADER,
    MAX_PACKET,
    MAX_FRAGMENTS,
    FLAG_KEYFRAME,
    FLAG_CONFIG,
    FLAG_SCREEN,
    SIGNAL,
    encoderState,
    adpcmEncode,
    adpcmDecode,
    audioPacket,
    meanLevel,
    isQuiet,
    JitterControl,
    JitterBuffer,
    splitFrame,
    parsePacket,
    isNewer,
    VideoReassembler,
    VideoDelayMonitor,
    BitrateControl,
    screenProfile,
    screenSize,
    nalUnits,
    splitConfig,
    codecFromSps,
    concatBytes,
    sameBytes,
    toBase64,
    fromBase64,
  };
});


// ---- src/renderer/callaudio.js ----
'use strict';
/* global MeshCallCodec */

/*
 * Ton eines Anrufs in der Oberfläche: AudioContext mit 16 kHz, Mikrofon mit Echo- und
 * Rauschunterdrückung und automatischer Lautstärke → AudioWorklet (callworklet.js) → Pakete ans
 * Handy; Pakete vom Handy → Worklet (Jitterpuffer je Teilnehmer, gemischt) → Lautsprecher.
 * Dazu die Töne – Klingeln, Freizeichen, Piepen beim Wiederverbinden –, erzeugt statt aus Dateien.
 */
const MeshCallAudio = (() => {
  let ctx = null;
  let node = null;
  let mic = null;
  let starting = null;
  let generation = 0;
  let sending = false;
  let micOk = false;
  let onPacket = () => {};
  let onLevels = () => {};
  let last = null;

  function stopTracks(stream) {
    stream?.getTracks().forEach((track) => track.stop());
  }

  /**
   * Wiedergabe und Mikrofon starten (mehrfach aufrufbar). Liefert true, wenn das Mikrofon läuft –
   * ohne Mikrofon (verweigert, keins da) hört man trotzdem zu.
   */
  function start() {
    if (node) return Promise.resolve(micOk);
    if (starting) return starting;
    const gen = ++generation;
    starting = (async () => {
      let stream = null;
      try {
        stream = await navigator.mediaDevices.getUserMedia({
          // Ohne automatische Lautstärkeregelung: sie zieht Pausen hoch und lässt die Stimme pumpen.
          audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: false, channelCount: 1 },
        });
      } catch (e) {
        console.warn('Mikrofon nicht verfügbar:', e?.name || e);
      }
      const context = new AudioContext({ sampleRate: MeshCallCodec.RATE, latencyHint: 'interactive' });
      try {
        await context.audioWorklet.addModule('callcodec.js');
        await context.audioWorklet.addModule('callworklet.js');
        if (gen !== generation) throw new Error('abgebrochen');
        const worklet = new AudioWorkletNode(context, 'meshup-call', {
          numberOfInputs: 1,
          numberOfOutputs: 1,
          outputChannelCount: [1],
          channelCount: 1,
          channelCountMode: 'explicit',
        });
        worklet.port.onmessage = (e) => {
          if (e.data.type === 'packet') onPacket(e.data.data);
          else if (e.data.type === 'levels') {
            last = e.data;
            onLevels(e.data);
          }
        };
        if (stream) context.createMediaStreamSource(stream).connect(worklet);
        worklet.connect(context.destination);
        worklet.port.postMessage({ type: 'sending', on: sending });
        await context.resume();
        if (gen !== generation) throw new Error('abgebrochen');
        ctx = context;
        node = worklet;
        mic = stream;
        micOk = !!stream;
        return micOk;
      } catch (e) {
        stopTracks(stream);
        context.close().catch(() => {});
        if (gen !== generation) return false;
        throw e;
      } finally {
        if (gen === generation) starting = null;
      }
    })();
    return starting;
  }

  /** Alles aus: Mikrofon frei, kein Ton mehr. */
  function stop() {
    generation++;
    starting = null;
    node?.port.postMessage({ type: 'stop' });
    node?.disconnect();
    stopTracks(mic);
    ctx?.close().catch(() => {});
    ctx = null;
    node = null;
    mic = null;
    micOk = false;
    last = null;
  }

  /** Eigenen Ton senden (verbunden und nicht stumm)? */
  function setSending(on) {
    if (sending === !!on) return;
    sending = !!on;
    node?.port.postMessage({ type: 'sending', on: sending });
  }

  /** Tonpaket von Teilnehmer k (seq | ADPCM-Block). Vor dem Start verworfen. */
  function receive(k, data) {
    node?.port.postMessage({ type: 'packet', k, data });
  }

  /** Teilnehmer ist weg: seinen Puffer freigeben. */
  function drop(k) {
    node?.port.postMessage({ type: 'drop', k });
  }

  return {
    start,
    stop,
    setSending,
    receive,
    drop,
    get running() {
      return !!node;
    },
    get micOk() {
      return micOk;
    },
    /** Letzte Pegel/Statistik aus dem Worklet (für Anzeige und Tests). */
    get last() {
      return last;
    },
    get sending() {
      return sending;
    },
    onPacket: (cb) => {
      onPacket = cb;
    },
    onLevels: (cb) => {
      onLevels = cb;
    },
  };
})();

/**
 * Töne rund um den Anruf, erzeugt mit WebAudio: 'ring' (eingehend), 'ringback' (Freizeichen wie
 * in der App: 425 Hz, 1 s an, 4 s aus), 'reconnect' (nach 2 s alle 2,5 s zwei kurze Pieper, wie
 * TONE_PROP_BEEP2) oder null.
 */
const MeshCallTones = (() => {
  let ctx = null;
  let mode = null;
  let timer = null;
  let out = null;
  let idle = null;

  function context() {
    clearTimeout(idle);
    if (!ctx || ctx.state === 'closed') ctx = new AudioContext({ latencyHint: 'playback' });
    ctx.resume().catch(() => {});
    return ctx;
  }

  /** Ein Ton: Frequenzen mit Lautstärke, Beginn und Dauer (Sekunden), weicher Anfang und Ende. */
  function tone(freqs, at, length, volume, decay = false) {
    const g = ctx.createGain();
    g.gain.setValueAtTime(0, at);
    g.gain.linearRampToValueAtTime(volume, at + 0.012);
    if (decay) g.gain.exponentialRampToValueAtTime(0.0008, at + length);
    else {
      g.gain.setValueAtTime(volume, at + length - 0.015);
      g.gain.linearRampToValueAtTime(0, at + length);
    }
    g.connect(out);
    for (const [freq, level] of freqs) {
      const osc = ctx.createOscillator();
      osc.frequency.value = freq;
      const mix = ctx.createGain();
      mix.gain.value = level;
      osc.connect(mix).connect(g);
      osc.start(at);
      osc.stop(at + length + 0.02);
    }
  }

  const PATTERNS = {
    // Aufsteigender Dreiklang mit Glockenklang, zweimal, dann Pause.
    ring: {
      period: 3200,
      play(t) {
        const notes = [659.25, 830.61, 987.77, 1318.51];
        for (let r = 0; r < 2; r++) {
          notes.forEach((f, i) => tone([[f, 1], [f * 2, 0.22], [f * 3, 0.06]], t + r * 0.9 + i * 0.13, 0.55, 0.16, true));
        }
      },
    },
    ringback: {
      period: 5000,
      play(t) {
        tone([[425, 1]], t, 1, 0.12);
      },
    },
    reconnect: {
      delay: 2000,
      period: 2500,
      play(t) {
        tone([[400, 0.6], [1200, 0.4]], t, 0.04, 0.1);
        tone([[400, 0.6], [1200, 0.4]], t + 0.14, 0.04, 0.1);
      },
    },
  };

  function set(next) {
    const wanted = next && PATTERNS[next] ? next : null;
    if (wanted === mode) return;
    mode = wanted;
    clearTimeout(timer);
    timer = null;
    if (out) {
      // Laufende Töne kurz ausblenden statt abzuschneiden.
      const old = out;
      old.gain.setTargetAtTime(0, ctx.currentTime, 0.03);
      setTimeout(() => old.disconnect(), 300);
      out = null;
    }
    if (!mode) {
      // Gerät freigeben, wenn eine Weile nichts mehr klingt.
      clearTimeout(idle);
      idle = setTimeout(() => {
        if (mode || !ctx) return;
        ctx.close().catch(() => {});
        ctx = null;
      }, 3000);
      return;
    }
    context();
    out = ctx.createGain();
    out.connect(ctx.destination);
    const pattern = PATTERNS[mode];
    const current = mode;
    const tick = () => {
      if (mode !== current || !out) return;
      pattern.play(ctx.currentTime + 0.05);
      timer = setTimeout(tick, pattern.period);
    };
    timer = setTimeout(tick, pattern.delay || 0);
  }

  return {
    set,
    get mode() {
      return mode;
    },
  };
})();


// ---- src/renderer/callvideo.js ----
'use strict';
/* global MeshCallCodec */

/*
 * Bild eines Videoanrufs, wie VideoSender.kt und VideoReceiver.kt in der App. Senden – ein Encoder
 * für alle, im Gruppen-Videoanruf verteilt das Handy das Bild an jeden: Kamera oder geteilter
 * Bildschirm → H.264 mit WebCodecs (Constrained Baseline, Annex B, Echtzeit) → SPS/PPS als config
 * abgetrennt → Fragmente nach VideoPackets → Handy. Empfangen, je Absender ein VideoReceiver:
 * Fragmente zusammensetzen → VideoDecoder → Zeichenfläche, gedreht wie vom Sender angegeben,
 * geteilte Bildschirme ganz (eingepasst) statt beschnitten. Die Bitrate folgt der Leitung wie in
 * der App: senken bei Stau oder verworfenen Bildern, danach langsam wieder hoch.
 */
const MeshVideoCall = (() => {
  const C = MeshCallCodec;
  const CODEC = 'avc1.42E01F';
  /** Schlüsselbild spätestens alle 2 s – so steigt ein Empfänger auch ohne Nachfrage bald ein. */
  const KEYFRAME_INTERVAL_MS = 2000;
  /** Mehr Bilder warten nicht im Encoder bzw. Decoder; sonst wächst nur die Verzögerung. */
  const ENCODE_QUEUE = 2;
  const DECODE_QUEUE = 6;
  const MAX_META = 32;
  const MAX_FAILURES = 3;
  /**
   * Ein stehender Bildschirm liefert keine neuen Bilder. Dann das letzte nach dieser Pause noch
   * einmal kodieren (wie KEY_REPEAT_PREVIOUS_FRAME_AFTER in der App) – sonst bekäme ein Empfänger
   * nach einer Lücke kein Schlüsselbild, bis sich auf dem Bildschirm etwas bewegt.
   */
  const SCREEN_REPEAT_MS = 200;

  /** Mittiger Ausschnitt von rect im Seitenverhältnis width×height (gerade Werte – sonst passt die Farbebene nicht). */
  function centerCrop(rect, width, height) {
    const w = rect.width;
    const h = rect.height;
    let cw = w;
    let ch = h;
    if (w * height > h * width) cw = Math.round((h * width) / height);
    else ch = Math.round((w * height) / width);
    cw &= ~1;
    ch &= ~1;
    const x = (rect.x + ((w - cw) >> 1)) & ~1;
    const y = (rect.y + ((h - ch) >> 1)) & ~1;
    return { x, y, width: cw, height: ch };
  }

  /**
   * Größe für den Encoder: Kamerabild in das Profil eingepasst (Querformat wie in der App, ein
   * hochkant liegendes Bild entsprechend), auf Vielfache von 16 abgerundet; dazu der mittige
   * Ausschnitt der Kamera im selben Seitenverhältnis.
   */
  function encodeSize(rect, profile) {
    const w = rect.width;
    const h = rect.height;
    if (!w || !h) return null;
    const pw = w >= h ? profile.width : profile.height;
    const ph = w >= h ? profile.height : profile.width;
    const scale = Math.min(1, pw / w, ph / h);
    const width = Math.floor((w * scale) / 16) * 16;
    const height = Math.floor((h * scale) / 16) * 16;
    if (width < 16 || height < 16) return null;
    return { width, height, rect: centerCrop(rect, width, height) };
  }

  /**
   * Größe für den geteilten Bildschirm (VideoProfile.screenSize): Seitenverhältnis der Quelle,
   * längere Seite höchstens wie im Bildschirm-Profil, Vielfache von 16; die Rundung schneidet
   * höchstens ein paar Pixel am Rand ab.
   */
  function screenEncodeSize(rect, profile) {
    if (!rect.width || !rect.height) return null;
    const { width, height } = C.screenSize(rect.width, rect.height, Math.max(profile.width, profile.height));
    return { width, height, rect: centerCrop(rect, width, height) };
  }

  /** Was getDisplayMedia liefern soll: nicht größer und nicht öfter, als das Bildschirm-Profil braucht. */
  function screenConstraints(cameraProfile) {
    const p = C.screenProfile(cameraProfile);
    return { video: { width: { max: p.width }, height: { max: p.height }, frameRate: { max: p.fps } }, audio: false };
  }

  /**
   * Eigenes Bild (VideoSender.kt): Kamera oder geteilter Bildschirm → H.264 → sendFrame. Ein
   * Encoder für alle Empfänger; das Profil kommt vom Handy (im Gruppenanruf entscheidet der
   * langsamste Weg), beim Teilen gilt das daraus abgeleitete Bildschirm-Profil.
   */
  class VideoSender {
    /**
     * @param {{sendFrame: (fragments: Uint8Array[]) => void, onChange: () => void,
     *          onError: (kind: 'camera'|'send', error: any) => void, onScreenEnded: () => void}} hooks
     *   onScreenEnded: die Aufnahme des Bildschirms endete von außen (Fenster zu, über das System beendet).
     */
    constructor({ sendFrame, onChange, onError, onScreenEnded }) {
      this.sendFrame = sendFrame;
      this.onChange = onChange;
      this.onError = onError;
      this.onScreenEnded = onScreenEnded;
      this.started = performance.now();
      this.released = false;
      this.profile = null;
      this.cameraWanted = false;
      /** Kamera (auch für die eigene Vorschau); ruht, solange der Bildschirm geteilt wird. */
      this.stream = null;
      this.cameraStarting = false;
      /** Geteilter Bildschirm (MediaStream aus getDisplayMedia) oder null. */
      this.screen = null;
      this.screenLimits = '';
      this.sending = false;
      this.reader = null;
      this.readerTrack = null;
      this.repeatTimer = null;
      /** Letztes Bild des Bildschirms – wird wiederholt, solange sich dort nichts tut. */
      this.held = null;
      this.lastEncodeAt = -Infinity;
      this.encoder = null;
      this.encoderKey = '';
      this.encoderConfig = null;
      this.encoderSize = null;
      this.encoderProfile = null;
      this.encoderScreen = false;
      this.rate = null;
      this.seq = 0;
      this.nextFrameAt = 0;
      this.lastKeyAt = -Infinity;
      this.awaitingKeyframe = false;
      this.config = null;
      this.failures = 0;
      this.gaveUp = false;
      this.stats = { sent: 0, sentKeys: 0, dropped: 0, repeated: 0, bitrate: 0, size: null, screen: false };
    }

    /** Qualität für die aktuelle Verbindung; null = gerade kein Video (Bluetooth). */
    setProfile(profile) {
      const p = profile && profile.width > 0 && profile.height > 0 && profile.fps > 0 && profile.bitrate > 0 ? profile : null;
      this.profile = p;
      if (!p) this.releaseEncoder();
      else this.limitScreen();
    }

    /** Profil, mit dem gerade kodiert wird: das der Kamera bzw. beim Teilen das Bildschirm-Profil. */
    activeProfile() {
      if (!this.profile) return null;
      return this.screen ? C.screenProfile(this.profile) : this.profile;
    }

    /** Eigene Kamera an (auch für die Vorschau) oder aus. */
    setCamera(on) {
      this.cameraWanted = !!on && !this.released;
      this.syncCamera();
    }

    /** Kamera öffnen bzw. schließen; beim Bildschirm teilen bleibt sie zu (Gerät frei, Lampe aus). */
    syncCamera() {
      const want = this.cameraWanted && !this.screen;
      if (want && !this.stream && !this.cameraStarting) this.openCamera();
      else if (!want && (this.stream || this.cameraStarting)) this.closeCamera();
    }

    async openCamera() {
      this.cameraStarting = true;
      const p = this.profile || { width: 640, height: 480, fps: 24 };
      try {
        const stream = await navigator.mediaDevices.getUserMedia({
          video: { width: { ideal: p.width }, height: { ideal: p.height }, frameRate: { ideal: Math.max(24, p.fps) } },
        });
        if (this.released || !this.cameraWanted || this.screen || !this.cameraStarting) {
          stream.getTracks().forEach((track) => track.stop());
          return;
        }
        this.stream = stream;
        stream.getVideoTracks()[0]?.addEventListener('ended', () => {
          if (this.stream !== stream) return;
          this.closeCamera();
          this.onError('camera', new Error('Kamera beendet'));
        });
        if (this.sending) this.startReading();
        this.onChange();
      } catch (e) {
        if (this.cameraStarting && !this.released) {
          this.cameraWanted = false;
          this.onError('camera', e);
        }
      } finally {
        this.cameraStarting = false;
      }
    }

    closeCamera() {
      this.cameraStarting = false;
      if (!this.screen) {
        this.stopReading();
        this.releaseEncoder();
      }
      const stream = this.stream;
      this.stream = null;
      stream?.getTracks().forEach((track) => track.stop());
      if (stream) this.onChange();
    }

    /**
     * Bildschirm statt Kamera senden (MediaStream aus getDisplayMedia); null = zurück zur Kamera,
     * sofern sie gewünscht ist. Ein frischer Encoder beginnt mit einem Schlüsselbild.
     */
    setScreen(stream) {
      const next = stream && !this.released ? stream : null;
      if (next === this.screen) return;
      this.stopReading();
      this.releaseEncoder();
      const old = this.screen;
      this.screen = next;
      this.screenLimits = '';
      old?.getTracks().forEach((track) => track.stop());
      this.syncCamera();
      if (next) {
        next.getVideoTracks()[0]?.addEventListener('ended', () => {
          if (this.screen === next) this.onScreenEnded();
        });
        this.limitScreen();
      }
      if (this.sending) this.startReading();
      this.onChange();
    }

    /** Die Aufnahme nicht größer und nicht häufiger als nötig – das Profil kann während des Teilens wechseln. */
    limitScreen() {
      const track = this.screen?.getVideoTracks()[0];
      if (!track || !this.profile) return;
      const { video } = screenConstraints(this.profile);
      const key = JSON.stringify(video);
      if (key === this.screenLimits) return;
      this.screenLimits = key;
      track.applyConstraints(video).catch(() => {});
    }

    /** Nur senden, wenn verbunden, Kamera oder Bildschirm an und ein Profil da ist. */
    setSending(on) {
      const next = !!on && !this.released;
      if (this.sending === next) return;
      this.sending = next;
      if (next) {
        // Wieder (oder erstmals) senden: volle Bitrate, frischer Encoder beginnt mit einem Schlüsselbild.
        this.rate?.onNewPath();
        this.startReading();
      } else {
        this.stopReading();
        this.releaseEncoder();
      }
    }

    startReading() {
      const stream = this.screen || this.stream;
      const track = stream?.getVideoTracks()[0];
      if (this.reader || !track || track.readyState !== 'live') return;
      const screen = stream === this.screen;
      // Eigene Kopie der Spur: Abbrechen des Lesens beendet sie, Vorschau bzw. Aufnahme bleiben.
      const copy = track.clone();
      const reader = new MediaStreamTrackProcessor({ track: copy }).readable.getReader();
      this.reader = reader;
      this.readerTrack = copy;
      (async () => {
        try {
          for (;;) {
            const { value: frame, done } = await reader.read();
            if (done) break;
            if (this.reader !== reader) {
              frame.close();
              break;
            }
            this.onFrame(frame, screen);
          }
        } catch {
          // Aufnahme beendet oder Lesen abgebrochen.
        }
      })();
      if (screen) this.repeatTimer = setInterval(() => this.repeat(), SCREEN_REPEAT_MS / 2);
    }

    stopReading() {
      const reader = this.reader;
      this.reader = null;
      reader?.cancel().catch(() => {});
      this.readerTrack?.stop();
      this.readerTrack = null;
      clearInterval(this.repeatTimer);
      this.repeatTimer = null;
      this.held?.close();
      this.held = null;
    }

    onFrame(frame, screen) {
      try {
        if (screen) {
          this.held?.close();
          this.held = frame.clone();
        }
        this.encode(frame, screen, performance.now());
      } finally {
        frame.close();
      }
    }

    /** Bildschirm steht still: das letzte Bild noch einmal, damit Empfänger (wieder) einsteigen können. */
    repeat() {
      const now = performance.now();
      if (!this.held || now - this.lastEncodeAt < SCREEN_REPEAT_MS) return;
      this.stats.repeated++;
      this.encode(this.held, true, now);
    }

    encode(frame, screen, now) {
      try {
        const p = this.activeProfile();
        if (!this.sending || this.released || this.gaveUp || !p) return;
        // Bildrate begrenzen (Kameras liefern meist 30/s), ohne nach Pausen nachzuholen.
        if (now < this.nextFrameAt) return;
        const interval = 1000 / p.fps;
        this.nextFrameAt = Math.max(this.nextFrameAt + interval, now - interval / 2);
        const rect = frame.visibleRect || { x: 0, y: 0, width: frame.displayWidth, height: frame.displayHeight };
        const size = screen ? screenEncodeSize(rect, p) : encodeSize(rect, p);
        if (!size) return;
        const encoder = this.encoderFor(size, p, screen);
        if (!encoder || encoder.encodeQueueSize > ENCODE_QUEUE) return;
        const { changed, keyframe } = this.rate.adapt(now);
        if (changed) this.applyBitrate();
        const key = keyframe || now - this.lastKeyAt >= KEYFRAME_INTERVAL_MS;
        // Anzeigegröße ausdrücklich: Liefert die Aufnahme verkleinert (Anzeige kleiner als der sichtbare
        // Bereich, z. B. 480×360 aus 640×480), scheitert Chromium sonst beim Ausschnitt.
        const input = new VideoFrame(frame, { visibleRect: size.rect, displayWidth: size.width, displayHeight: size.height, timestamp: Math.round((now - this.started) * 1000) });
        try {
          encoder.encode(input, { keyFrame: key });
        } finally {
          input.close();
        }
        if (key) this.lastKeyAt = now;
        this.lastEncodeAt = now;
      } catch (e) {
        this.encoderFailed(e);
      }
    }

    encoderFor(size, p, screen) {
      const key = `${screen ? 'screen' : 'camera'} ${size.width}x${size.height}/${p.width}x${p.height}@${p.fps}/${p.bitrate}`;
      if (this.encoder && this.encoder.state !== 'closed' && this.encoderKey === key) return this.encoder;
      this.releaseEncoder();
      if (this.rate) this.rate.setProfile(p.bitrate);
      else this.rate = new C.BitrateControl(p.bitrate);
      const encoder = new VideoEncoder({
        output: (chunk) => this.onEncoded(encoder, chunk),
        error: (e) => {
          if (this.encoder === encoder) this.encoderFailed(e);
        },
      });
      this.encoderConfig = {
        codec: CODEC,
        width: size.width,
        height: size.height,
        bitrate: this.rate.bitrate,
        framerate: p.fps,
        latencyMode: 'realtime',
        bitrateMode: 'constant',
        avc: { format: 'annexb' },
        // Nach einem Fehler mit dem Software-Encoder weiter.
        ...(this.failures > 0 ? { hardwareAcceleration: 'prefer-software' } : {}),
      };
      encoder.configure(this.encoderConfig);
      this.encoder = encoder;
      this.encoderKey = key;
      this.encoderSize = size;
      this.encoderProfile = p;
      this.encoderScreen = screen;
      // SPS/PPS gehören zu diesem Encoder; die alten passten nicht mehr.
      this.config = null;
      this.awaitingKeyframe = false;
      this.lastKeyAt = -Infinity;
      this.stats.bitrate = this.rate.bitrate;
      this.stats.size = `${size.width}x${size.height}`;
      this.stats.screen = screen;
      return encoder;
    }

    applyBitrate() {
      if (!this.encoder || this.encoder.state !== 'configured') return;
      this.encoderConfig = { ...this.encoderConfig, bitrate: this.rate.bitrate };
      this.encoder.configure(this.encoderConfig);
      this.stats.bitrate = this.rate.bitrate;
    }

    onEncoded(encoder, chunk) {
      if (encoder !== this.encoder || !this.sending) return;
      const key = chunk.type === 'key';
      // Nach einem verworfenen Bild wären die folgenden für den Empfänger nur Bildsalat.
      if (this.awaitingKeyframe && !key) return;
      const bytes = new Uint8Array(chunk.byteLength);
      chunk.copyTo(bytes);
      let data = bytes;
      if (key) {
        // Wie MediaCodec in der App: SPS/PPS getrennt vom Bild, mit jedem Schlüsselbild.
        const split = C.splitConfig(bytes);
        if (split.config) this.config = split.config;
        data = split.data;
      }
      const frame = {
        seq: this.seq,
        timestampMs: Math.floor(chunk.timestamp / 1000) >>> 0,
        keyframe: key,
        rotation: 0,
        width: this.encoderSize.width,
        height: this.encoderSize.height,
        config: key ? this.config : null,
        data,
        screen: this.encoderScreen,
      };
      const packets = C.splitFrame(frame, this.encoderProfile?.maxPacket || C.MAX_PACKET);
      if (!packets.length) {
        this.onDropped();
        return;
      }
      this.sendFrame(packets);
      this.seq = (this.seq + 1) >>> 0;
      if (key) this.awaitingKeyframe = false;
      this.stats.sent++;
      if (key) this.stats.sentKeys++;
      this.failures = 0;
    }

    encoderFailed(e) {
      console.warn('Video-Encoder gescheitert:', e?.message || e);
      this.releaseEncoder();
      if (++this.failures >= MAX_FAILURES && !this.gaveUp) {
        this.gaveUp = true;
        this.onError('send', e);
      }
    }

    releaseEncoder() {
      const encoder = this.encoder;
      this.encoder = null;
      this.encoderKey = '';
      if (encoder && encoder.state !== 'closed') encoder.close();
    }

    /** Ein Empfänger braucht ein Schlüsselbild (höchstens eines pro Sekunde). */
    requestKeyframe() {
      this.rate?.requestKeyframe();
    }

    /** Bei einem Empfänger kommen die Bilder immer später an: Bitrate senken. */
    onRemoteSlow() {
      this.rate?.onRemoteSlow();
    }

    /** Das Handy (oder die eigene Leitung) wurde ein Bild nicht los: weniger Bitrate, weiter mit Schlüsselbild. */
    onDropped() {
      this.stats.dropped++;
      if (!this.rate) return;
      this.awaitingKeyframe = true;
      this.rate.requestKeyframe();
      if (this.rate.lower(performance.now())) this.applyBitrate();
    }

    release() {
      if (this.released) return;
      this.released = true;
      this.sending = false;
      this.cameraWanted = false;
      this.stopReading();
      this.releaseEncoder();
      for (const stream of [this.stream, this.screen]) stream?.getTracks().forEach((track) => track.stop());
      this.stream = null;
      this.screen = null;
    }
  }

  /**
   * Bild eines Absenders (VideoReceiver.kt): Fragmente zusammensetzen → Decoder → Zeichenfläche.
   * Im 1:1-Anruf einer, im Gruppen-Videoanruf einer je Teilnehmer – mit eigener Nummernfolge,
   * eigenem Decoder und eigener Stau-Erkennung.
   */
  class VideoReceiver {
    /**
     * @param {{sendSignal: (type: number) => void, onChange: () => void, onError: (kind: 'receive', error: any) => void}} hooks
     *   sendSignal geht an genau diesen Absender (KEYFRAME, VIDEO_SLOW).
     */
    constructor({ sendSignal, onChange, onError }) {
      this.sendSignal = sendSignal;
      this.onChange = onChange;
      this.onError = onError;
      this.released = false;
      this.reassembler = new C.VideoReassembler(() => performance.now());
      this.delays = new C.VideoDelayMonitor(() => performance.now());
      this.decoder = null;
      this.decoderConfig = null;
      this.decoderSize = '';
      this.waitKey = true;
      this.meta = [];
      this.failures = 0;
      this.gaveUp = false;
      this.canvas = null;
      this.ctx = null;
      this.fill = '#0b141a';
      /** Was gerade von diesem Absender zu sehen ist: {width, height, rotation, screen} oder null. */
      this.remote = null;
      this.stats = { fragmentsIn: 0, framesIn: 0, decoded: 0, drawn: 0, keyRequests: 0, slowReports: 0 };
    }

    /** Ein Fragment vom Handy. */
    receive(bytes) {
      if (this.released) return;
      this.stats.fragmentsIn++;
      const frame = this.reassembler.accept(bytes);
      if (frame) {
        this.stats.framesIn++;
        if (this.delays.onFrame(frame.timestampMs)) {
          this.stats.slowReports++;
          this.sendSignal(C.SIGNAL.VIDEO_SLOW);
        }
        this.decode(frame);
      }
      if (this.reassembler.takeKeyframeRequest()) {
        this.stats.keyRequests++;
        this.sendSignal(C.SIGNAL.KEYFRAME);
      }
    }

    decode(frame) {
      if (this.gaveUp) return;
      const size = `${frame.width}x${frame.height}`;
      const restart =
        !this.decoder ||
        this.decoder.state === 'closed' ||
        (frame.keyframe && frame.config && (!C.sameBytes(frame.config, this.decoderConfig) || size !== this.decoderSize));
      if (restart) {
        if (!frame.keyframe) {
          this.needKeyframe();
          return;
        }
        if (!this.startDecoder(frame, size)) return;
      }
      if (this.waitKey && !frame.keyframe) return;
      if (this.decoder.decodeQueueSize >= DECODE_QUEUE) {
        // Decoder kommt nicht nach: verwerfen und mit dem nächsten Schlüsselbild weiter.
        this.needKeyframe();
        return;
      }
      const config = frame.config || this.decoderConfig;
      const data = frame.keyframe && config ? C.concatBytes(config, frame.data) : frame.data;
      const timestamp = frame.timestampMs * 1000;
      this.meta.push({ timestamp, rotation: frame.rotation, width: frame.width, height: frame.height, screen: !!frame.screen });
      if (this.meta.length > MAX_META) this.meta.shift();
      try {
        this.decoder.decode(new EncodedVideoChunk({ type: frame.keyframe ? 'key' : 'delta', timestamp, data }));
      } catch (e) {
        this.decoderFailed(e);
        return;
      }
      if (frame.keyframe) this.waitKey = false;
    }

    needKeyframe() {
      this.waitKey = true;
      this.reassembler.needKeyframe();
    }

    startDecoder(frame, size) {
      this.releaseDecoder(false);
      const codec = C.codecFromSps(frame.config) || C.codecFromSps(frame.data) || CODEC;
      const decoder = new VideoDecoder({
        output: (videoFrame) => this.onDecoded(decoder, videoFrame),
        error: (e) => {
          if (this.decoder === decoder) this.decoderFailed(e);
        },
      });
      try {
        decoder.configure({ codec, codedWidth: frame.width, codedHeight: frame.height, optimizeForLatency: true });
      } catch (e) {
        this.decoder = decoder;
        this.decoderFailed(e);
        return false;
      }
      this.decoder = decoder;
      this.decoderConfig = frame.config;
      this.decoderSize = size;
      this.meta = [];
      this.waitKey = true;
      return true;
    }

    onDecoded(decoder, videoFrame) {
      if (decoder !== this.decoder) {
        videoFrame.close();
        return;
      }
      this.failures = 0;
      let meta = null;
      while (this.meta.length && this.meta[0].timestamp <= videoFrame.timestamp) meta = this.meta.shift();
      const shown = meta
        ? { width: meta.width, height: meta.height, rotation: meta.rotation, screen: meta.screen }
        : this.remote || { width: videoFrame.displayWidth, height: videoFrame.displayHeight, rotation: 0, screen: false };
      try {
        this.draw(videoFrame, shown);
      } finally {
        videoFrame.close();
      }
      this.stats.decoded++;
      const r = this.remote;
      if (!r || r.width !== shown.width || r.height !== shown.height || r.rotation !== shown.rotation || r.screen !== shown.screen) {
        this.remote = shown;
        this.onChange();
      }
    }

    decoderFailed(e) {
      console.warn('Video-Decoder gescheitert:', e?.message || e);
      this.releaseDecoder(true);
      this.needKeyframe();
      if (++this.failures >= MAX_FAILURES && !this.gaveUp) {
        this.gaveUp = true;
        this.onError('receive', e);
      }
    }

    releaseDecoder(notify) {
      const decoder = this.decoder;
      this.decoder = null;
      this.decoderConfig = null;
      this.decoderSize = '';
      this.meta = [];
      this.waitKey = true;
      if (decoder && decoder.state !== 'closed') decoder.close();
      if (notify && this.remote) {
        this.remote = null;
        this.onChange();
      }
    }

    /** Der Absender hat seine Kamera aus- oder auf Pause geschaltet: neu mit einem Schlüsselbild beginnen. */
    remoteStopped() {
      this.reassembler.reset();
      this.delays.reset();
      this.releaseDecoder(true);
    }

    /** Wohin das Bild kommt (oder null). */
    attachCanvas(canvas) {
      if (canvas === this.canvas) return;
      this.canvas = canvas;
      this.ctx = null;
    }

    /**
     * Zeichnen wie VideoGeometry in der App: Ein geteilter Bildschirm erscheint immer ganz (fit);
     * eine Kamera füllt die Fläche, wenn beide hoch- bzw. querformatig sind, sonst ganz mit Rand
     * (scale). Ränder in der Hintergrundfarbe der Zeichenfläche. rotation = Grad im Uhrzeigersinn.
     */
    draw(videoFrame, shown) {
      const canvas = this.canvas;
      if (!canvas || !canvas.isConnected) return;
      const dpr = window.devicePixelRatio || 1;
      const w = Math.round(canvas.clientWidth * dpr);
      const h = Math.round(canvas.clientHeight * dpr);
      if (!w || !h) return;
      if (canvas.width !== w || canvas.height !== h) {
        canvas.width = w;
        canvas.height = h;
      }
      if (!this.ctx) {
        this.ctx = canvas.getContext('2d', { alpha: false });
        this.fill = getComputedStyle(canvas).backgroundColor || '#0b141a';
      }
      const ctx = this.ctx;
      const rotation = shown.rotation;
      const fw = videoFrame.displayWidth;
      const fh = videoFrame.displayHeight;
      const turned = rotation % 180 !== 0;
      const sw = turned ? fh : fw;
      const sh = turned ? fw : fh;
      const fill = !shown.screen && sw < sh === w < h;
      const s = fill ? Math.max(w / sw, h / sh) : Math.min(w / sw, h / sh);
      ctx.setTransform(1, 0, 0, 1, 0, 0);
      ctx.fillStyle = this.fill;
      ctx.fillRect(0, 0, w, h);
      ctx.translate(w / 2, h / 2);
      ctx.rotate((rotation * Math.PI) / 180);
      ctx.scale(s, s);
      ctx.drawImage(videoFrame, -fw / 2, -fh / 2, fw, fh);
      this.stats.drawn++;
    }

    release() {
      if (this.released) return;
      this.released = true;
      this.releaseDecoder(false);
      this.canvas = null;
      this.ctx = null;
    }
  }

  /**
   * Bild eines Videoanrufs hier: ein Sender für das eigene Bild und je Absender (k aus „cv“) ein
   * Empfänger. Die Zeichenflächen gibt die Oberfläche je Absender vor (attachCanvas); kommt das
   * erste Fragment eines Absenders, bekommt sein Empfänger die schon hinterlegte Fläche.
   */
  class VideoCall {
    /**
     * @param {{sendFrame: (fragments: Uint8Array[]) => void, sendSignal: (key: string, type: number) => void,
     *          onChange: (key: string|null) => void, onError: (kind: 'camera'|'send'|'receive', error: any) => void,
     *          onScreenEnded: () => void}} hooks  onChange(null) = eigenes Bild
     */
    constructor({ sendFrame, sendSignal, onChange, onError, onScreenEnded }) {
      this.sendSignal = sendSignal;
      this.onChange = onChange;
      this.onError = onError;
      this.released = false;
      this.sender = new VideoSender({ sendFrame, onChange: () => onChange(null), onError, onScreenEnded });
      this.receivers = new Map();
      this.canvases = new Map();
    }

    /** Ein Fragment von Absender key. */
    receive(key, bytes) {
      if (this.released) return;
      let r = this.receivers.get(key);
      if (!r) {
        r = new VideoReceiver({ sendSignal: (type) => this.sendSignal(key, type), onChange: () => this.onChange(key), onError: this.onError });
        r.attachCanvas(this.canvases.get(key) || null);
        this.receivers.set(key, r);
      }
      r.receive(bytes);
    }

    receiver(key) {
      return this.receivers.get(key) || null;
    }

    /** Zeichenfläche für Absender key (null = nirgends zeichnen). */
    attachCanvas(key, canvas) {
      if (canvas) this.canvases.set(key, canvas);
      else this.canvases.delete(key);
      this.receivers.get(key)?.attachCanvas(canvas || null);
    }

    /** Ansicht verkleinert: weiter dekodieren (sonst bräuchte es danach ein Schlüsselbild), aber nicht zeichnen. */
    detachCanvases() {
      this.canvases.clear();
      for (const r of this.receivers.values()) r.attachCanvas(null);
    }

    /** Absender key hat seine Kamera ausgeschaltet. */
    remoteStopped(key) {
      this.receivers.get(key)?.remoteStopped();
    }

    /** Absender key ist nicht mehr dabei. */
    drop(key) {
      this.receivers.get(key)?.release();
      this.receivers.delete(key);
      this.canvases.delete(key);
    }

    release() {
      if (this.released) return;
      this.released = true;
      this.sender.release();
      for (const r of this.receivers.values()) r.release();
      this.receivers.clear();
      this.canvases.clear();
    }
  }

  return { VideoCall, VideoSender, VideoReceiver, encodeSize, screenEncodeSize, screenConstraints };
})();


// ---- src/renderer/call.js ----
'use strict';
/* global api, S, h, icon, t, toast, errorText, avatar, closeFloating, currentChat, overlayRoot, MeshCallAudio, MeshCallTones, MeshVideoCall,
   pauseVideos, canUse, lockTitle */

/*
 * Anrufe am Computer. Der Anruf läuft im CallManager des Handys (Signalisierung, Verbindung,
 * Verschlüsselung); der Computer ist nur Mikrofon, Lautsprecher, Kamera und Bildschirm. Das Handy
 * meldet den Stand mit dem Ereignis „call“; Ton und Bild gehen als „ca“/„cv“ hin und her
 * (callaudio.js, callvideo.js). Es klingelt auf Handy und Computer – wo angenommen wird, laufen
 * Ton und Bild, und das lässt sich während des Anrufs wechseln.
 *
 * Hier: Anrufknöpfe im Chatkopf samt Auswahl für Gruppenanrufe, „Beitreten“ bei einem laufenden
 * Gruppenanruf, die Anrufansicht (ganzes Fenster oder schmale Leiste oben) – im Gruppen-Videoanruf
 * ein Raster mit Kachel je Teilnehmer –, Bildschirm teilen und welche Geräte gerade laufen.
 */

const CALL_ICONS = {
  callEnd:
    'M12 9c-1.6 0-3.15.25-4.6.72v3.1c0 .39-.23.74-.56.9-.98.49-1.87 1.12-2.66 1.85-.18.18-.43.28-.7.28-.28 0-.53-.11-.71-.29L.29 13.08a.956.956 0 0 1-.29-.7c0-.28.11-.53.29-.71C3.34 8.78 7.46 7 12 7s8.66 1.78 11.71 4.67c.18.18.29.43.29.71 0 .28-.11.53-.29.71l-2.48 2.48c-.18.18-.43.29-.71.29-.27 0-.52-.11-.7-.28a11.27 11.27 0 0 0-2.67-1.85.996.996 0 0 1-.56-.9v-3.1C15.15 9.25 13.6 9 12 9z',
  micOff:
    'M19 11h-1.7c0 .74-.16 1.43-.43 2.05l1.23 1.23c.56-.98.9-2.09.9-3.28zm-4.02.17c0-.06.02-.11.02-.17V5c0-1.66-1.34-3-3-3S9 3.34 9 5v.18l5.98 5.99zM4.27 3 3 4.27l6.01 6.01V11c0 1.66 1.33 3 2.99 3 .22 0 .44-.03.65-.08l1.66 1.66c-.71.33-1.5.52-2.31.52-2.76 0-5.3-2.1-5.3-5.1H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c.91-.13 1.77-.45 2.54-.9L19.73 21 21 19.73 4.27 3z',
  videoOff:
    'M21 6.5l-4 4V7c0-.55-.45-1-1-1H9.82L21 17.18V6.5zM3.27 2 2 3.27 4.73 6H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.21 0 .39-.08.54-.18L19.73 21 21 19.73 3.27 2z',
  computer: 'M21 2H3c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h7v2H8v2h8v-2h-2v-2h7c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm0 14H3V4h18v12z',
  minimize: 'M22 3.41 16.71 8.7H20v2h-7v-7h2v3.29L20.29 2 22 3.41zM3.41 22l5.29-5.29V20h2v-7h-7v2h3.29L2 20.29 3.41 22z',
  expand: 'M21 11V3h-8l3.29 3.29-10 10L3 13v8h8l-3.29-3.29 10-10z',
  screen: 'M20 18c1.1 0 1.99-.9 1.99-2L22 6c0-1.11-.9-2-2-2H4c-1.11 0-2 .89-2 2v10c0 1.1.89 2 2 2H0v2h24v-2h-4zm-7-3.53v-2.19c-2.78 0-4.61.85-6 2.72.56-2.67 2.11-5.33 6-5.87V7l4 3.73-4 3.74z',
  stopScreen:
    'M21.22 18.02l2 2H24v-2h-2.78zm.77-2l.01-10c0-1.11-.9-2-2-2H7.22l5.23 5.23c.18-.04.36-.07.55-.1V7.02l4 3.73-1.58 1.47 5.54 5.54c.61-.33 1.03-.99 1.03-1.74zM2.39 1.73L1.11 3l1.54 1.54c-.4.36-.65.89-.65 1.48v10c0 1.1.89 2 2 2H0v2h18.13l2.71 2.71 1.27-1.27L2.39 1.73zM7 15.02c.31-1.48.92-2.95 2.07-4.06l1.59 1.59c-1.54.38-2.7 1.18-3.66 2.47z',
  window: 'M19 4H5c-1.11 0-2 .9-2 2v12c0 1.1.89 2 2 2h14c1.1 0 2-.9 2-2V6c0-1.1-.89-2-2-2zm0 14H5V8h14v10z',
};

/** Phasen, in denen Ton (und Bild) laufen, wenn der Anruf hier ist. */
const CALL_LIVE = ['calling', 'ringing', 'connected', 'reconnecting'];
/** Teilnehmer, die nicht (mehr) dabei sind – abgeblendet, ihr Tonpuffer wird frei. */
const CALL_GONE = ['declined', 'busy', 'noanswer', 'unreachable', 'left'];
/** Zustände mit Text; das Handy kann weitere schicken, die bleiben dann ohne Text. */
const CALL_STATES = ['invited', 'ringing', 'connecting', 'reconnecting', 'declined', 'busy', 'noanswer', 'unreachable', 'left'];
/** Noch nicht drin: im Gruppen-Videoanruf klein unter dem Raster. */
const CALL_WAITING = ['invited', 'ringing', 'connecting'];
/** Ab diesem mittleren Pegel (0 … 32768) „spricht gerade“; QUIET_LEVEL der App ist 330. */
const SPEAKING_LEVEL = 600;
const SPEAKING_HOLD_MS = 450;
/** Andere Teilnehmer höchstens (CallManager.MAX_GROUP_CALL − 1 bzw. MAX_GROUP_VIDEO − 1). */
const GROUP_CALL_MAX = 7;
const GROUP_VIDEO_MAX = 3;

const CALL = {
  /** Stand vom Handy (Ereignis „call“) oder null. */
  call: null,
  /** Hier gestartet, das Handy hat den Anruf noch nicht gemeldet: {chat, name, avatar, colorKey, group, video}. */
  pending: null,
  pendingTimer: null,
  /** Ton soll hierher (starten, annehmen, beitreten, holen) – bis das Handy „here“ meldet. */
  claiming: false,
  claimTimer: null,
  /** Ganze Ansicht (true) oder Leiste oben. */
  expanded: true,
  /** performance.now() bei „verbunden“, aus elapsed (die Uhren von Handy und Computer weichen ab). */
  connectedAt: null,
  /** Bild eines Videoanrufs hier (MeshVideoCall.VideoCall) oder null. */
  video: null,
  /** Von wem gerade Bild kommt (Gegenseite bzw. Teilnehmer mit camera) – wer ausschaltet, beginnt neu. */
  cameras: new Set(),
  /** Bildschirm teilen hier: {stream (null, solange gewählt wird), camera: danach wieder Kamera?} oder null. */
  screen: null,
  /** Wer zuletzt laut war: Schlüssel (bzw. 'me') → performance.now(). */
  loud: new Map(),
  endTimer: null,
  ticker: null,
  canvas: null,
  preview: null,
  /** Zeichenflächen der Kacheln im Gruppen-Videoanruf je Teilnehmer – bleiben beim Neuaufbau erhalten. */
  tiles: new Map(),
  /** Angenommen bzw. abgelehnt (Anruf-ID): kein Klingeln mehr, Knöpfe gesperrt, bis das Handy umschaltet. */
  answered: null,
  /** „Hierher holen“ läuft. */
  busy: false,
};

function callIcon(name, cls = '') {
  if (!CALL_ICONS[name]) return icon(name, cls);
  const svg = icon('call', cls);
  svg.firstChild.setAttribute('d', CALL_ICONS[name]);
  return svg;
}

/** Kann das Handy Anrufe über den Computer führen (Hello mit „calls“)? */
function callsAvailable() {
  return !!S.app?.connected && Number(S.app?.calls) >= 1;
}

/** Läuft gerade ein Anruf (oder startet einer)? Dann keine neuen Anrufe. */
function callBusy() {
  return !!CALL.pending || (!!CALL.call && CALL.call.phase !== 'ended');
}

function callDuration(ms) {
  const s = Math.max(0, Math.floor(ms / 1000));
  const hh = Math.floor(s / 3600);
  const mm = Math.floor((s % 3600) / 60);
  const ss = String(s % 60).padStart(2, '0');
  return hh ? `${hh}:${String(mm).padStart(2, '0')}:${ss}` : `${mm}:${ss}`;
}

// ------------------------------------------------------------------ Bedienung

/** Mikrofon und Lautsprecher schon vorbereiten – dann klappt es sofort, wenn das Handy umschaltet. */
async function claimAudio() {
  CALL.claiming = true;
  clearTimeout(CALL.claimTimer);
  CALL.claimTimer = setTimeout(() => {
    CALL.claiming = false;
    syncCallMedia();
  }, 15000);
  try {
    const mic = await MeshCallAudio.start();
    if (!mic) toast(t('mic_denied'));
  } catch (e) {
    toast(errorText(e));
  }
}

function releaseClaim() {
  CALL.claiming = false;
  clearTimeout(CALL.claimTimer);
  syncCallMedia();
}

/** Meldet das Handy nach dem Starten bzw. Beitreten keinen Anruf, nicht ewig „Verbinde …“ zeigen. */
function expectCall() {
  clearTimeout(CALL.pendingTimer);
  if (!CALL.pending) return;
  CALL.pendingTimer = setTimeout(() => {
    CALL.pending = null;
    if (!CALL.call) releaseClaim();
    renderCall();
    refreshCallHead();
  }, 10000);
}

/** Anfrage ans Handy; Fehler als Hinweis – beim Starten, Annehmen und Beitreten mit „Anruf nicht möglich“. */
async function callRpc(t_, params = {}) {
  try {
    await api.rpc(t_, params);
    return true;
  } catch (e) {
    toast(['callStart', 'callAccept', 'callJoin'].includes(t_) ? t('call_failed', { error: errorText(e) }) : errorText(e));
    return false;
  }
}

/**
 * Anruf aus dem Chatkopf: 1:1 als Sprach- oder Videoanruf, in Gruppen (über groupCallDialog) mit den
 * gewählten Teilnehmern. Das Handy lehnt zu viele ab – die Meldung erscheint als Hinweis.
 */
async function startCall(chat, video, members = null) {
  if (!chat || callBusy() || !callsAvailable()) return;
  closeFloating();
  CALL.pending = { chat: chat.id, name: chat.title, avatar: chat.avatarId, colorKey: chat.group ? chat.id : chat.peerKey || chat.id, group: !!chat.group, video: !!video };
  CALL.expanded = true;
  renderCall();
  refreshCallHead();
  await claimAudio();
  const params = { chat: chat.id, video: !!video };
  if (members) params.members = members;
  if (await callRpc('callStart', params)) {
    expectCall();
  } else {
    CALL.pending = null;
    releaseClaim();
  }
  renderCall();
  refreshCallHead();
}

/**
 * Gruppenanruf starten wie GroupCallDialog in der App: wen anrufen (anfangs alle bis zur Höchstzahl;
 * Pseudonyme lassen sich nicht anrufen), dann als Video- oder Sprachanruf.
 */
async function groupCallDialog(chat) {
  if (!chat?.group || callBusy() || !callsAvailable()) return;
  closeFloating();
  let info;
  try {
    info = await api.rpc('chatInfo', { chat: chat.id });
  } catch (e) {
    toast(t('call_failed', { error: errorText(e) }));
    return;
  }
  const members = (info.members || []).filter((m) => !m.me && !m.anonymous);
  if (!members.length) {
    toast(t('call_failed', { error: t('call_group_nobody') }));
    return;
  }
  const selected = new Set(members.slice(0, GROUP_CALL_MAX).map((m) => m.key));
  const list = h('div', { class: 'pick-list' });
  const start = (video) => {
    overlay.remove();
    startCall(chat, video, members.filter((m) => selected.has(m.key)).map((m) => m.key));
  };
  const videoBtn = h('button', { class: 'start-video', onclick: () => start(true) }, t('call_start_video'));
  const voiceBtn = h('button', { class: 'start-voice', onclick: () => start(false) }, t('call_start_voice'));
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog pick group-call-pick', role: 'dialog', 'aria-label': t('call_group_start_title') },
      h('div', { class: 'pick-head' }, h('h3', {}, t('call_group_start_title')), h('button', { class: 'icon-btn', title: t('cancel'), onclick: () => overlay.remove() }, icon('close'))),
      h('div', { class: 'group-call-text' }, h('p', {}, t('call_group_start_text', { count: GROUP_CALL_MAX })), h('small', {}, t('call_group_video_hint', { count: GROUP_VIDEO_MAX + 1 }))),
      list,
      h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel')), videoBtn, voiceBtn),
    ),
  );
  function render() {
    list.replaceChildren(
      ...members.map((m) => {
        const checked = selected.has(m.key);
        const enabled = checked || selected.size < GROUP_CALL_MAX;
        const name = m.name || `~${m.key.slice(0, 8)}`;
        return h(
          'label',
          { class: `pick-row${enabled ? '' : ' off'}`, 'data-key': m.key },
          h('input', {
            type: 'checkbox',
            checked,
            disabled: !enabled,
            onchange: (e) => {
              if (e.target.checked) selected.add(m.key);
              else selected.delete(m.key);
              render();
            },
          }),
          avatar(m.avatarId, 40, name, m.key),
          h('span', { class: 'pick-title' }, name),
        );
      }),
    );
    videoBtn.disabled = selected.size === 0 || selected.size > GROUP_VIDEO_MAX;
    voiceBtn.disabled = selected.size === 0;
  }
  overlayRoot().append(overlay);
  render();
}

async function acceptCall(camera) {
  const c = CALL.call;
  if (!c || c.phase !== 'incoming' || CALL.answered === c.id) return;
  // Klingeln sofort aus; bis das Handy umschaltet, sind die Knöpfe gesperrt.
  CALL.answered = c.id;
  CALL.expanded = true;
  syncCallMedia();
  renderCall();
  await claimAudio();
  if (!(await callRpc('callAccept', c.video ? { camera: !!camera } : {}))) {
    CALL.answered = null;
    releaseClaim();
  }
  renderCall();
}

async function declineCall() {
  const c = CALL.call;
  if (!c || CALL.answered === c.id) return;
  CALL.answered = c.id;
  syncCallMedia();
  renderCall();
  if (!(await callRpc('callDecline'))) {
    CALL.answered = null;
    syncCallMedia();
    renderCall();
  }
}

function hangUp() {
  // Sofort still – das Handy bestätigt gleich mit „ended“.
  MeshCallAudio.setSending(false);
  MeshCallTones.set(null);
  if (!CALL.call) {
    // Noch nicht gemeldet: vielleicht gibt es den Anruf auf dem Handy schon.
    CALL.pending = null;
    releaseClaim();
    renderCall();
    refreshCallHead();
    api.rpc('callHangUp').catch(() => {});
    return;
  }
  callRpc('callHangUp');
}

async function toggleMute() {
  const c = CALL.call;
  if (!c) return;
  const muted = !c.muted;
  c.muted = muted;
  syncCallMedia();
  renderCall();
  if (!(await callRpc('callMute', { muted })) && CALL.call === c) {
    c.muted = !muted;
    syncCallMedia();
    renderCall();
  }
}

async function toggleCamera() {
  const c = CALL.call;
  if (!c || !c.video) return;
  if (CALL.screen?.stream) {
    // Beim Bildschirm teilen gilt der Knopf für danach: zurück zur Kamera oder ohne Bild (wie in der App).
    CALL.screen.camera = !CALL.screen.camera;
    renderCall();
    return;
  }
  const on = !c.cameraOn;
  c.cameraOn = on;
  syncCallMedia();
  renderCall();
  if (!(await callRpc('callCamera', { on })) && CALL.call === c) {
    c.cameraOn = !on;
    syncCallMedia();
    renderCall();
  }
}

/** Laufenden Anruf auf diesen Computer holen. */
async function takeCall() {
  if (!CALL.call || CALL.busy) return;
  CALL.busy = true;
  CALL.expanded = true;
  renderCall();
  await claimAudio();
  const ok = await callRpc('callTake');
  CALL.busy = false;
  if (!ok) releaseClaim();
  renderCall();
}

/** Ton und Bild zurück aufs Handy. */
function transferCall() {
  callRpc('callTransfer');
}

/** Laufendem Gruppenanruf beitreten – ob mit Bild, sagt danach der Stand vom Handy (call.video). */
async function joinCall(chat) {
  if (!chat?.groupCall || callBusy()) return;
  CALL.pending = { chat: chat.id, name: chat.title, avatar: chat.avatarId, colorKey: chat.id, group: true, video: false, join: true };
  CALL.expanded = true;
  renderCall();
  refreshCallHead();
  await claimAudio();
  if (await callRpc('callJoin', { chat: chat.id })) {
    expectCall();
  } else {
    CALL.pending = null;
    releaseClaim();
  }
  renderCall();
  refreshCallHead();
}

function minimizeCall() {
  CALL.expanded = false;
  renderCall();
}

function expandCall() {
  CALL.expanded = true;
  renderCall();
}

/** Escape in der ganzen Ansicht: nur verkleinern. */
function callLayerOpen() {
  return !!document.getElementById('call-layer');
}

// ------------------------------------------------------------------ Bildschirm teilen

/** Geht Bildschirm teilen gerade: Videoanruf hier, verbunden und mit Bild (nicht über Bluetooth)? */
function canShareScreen(c) {
  return !!c && !!c.here && !!c.video && c.phase === 'connected' && !!c.profile && typeof navigator.mediaDevices?.getDisplayMedia === 'function';
}

/**
 * Bildschirm statt Kamera teilen (1:1 und Gruppe). Was geteilt wird, wählt man in pickScreenSource
 * (Windows, X11) bzw. in der Auswahl des Systems (Wayland); der Encoder sendet dann mit dem
 * Bildschirm-Profil, und das Handy meldet den anderen „Bild an“ (callCamera mit screen).
 */
async function startScreenShare() {
  const c = CALL.call;
  if (!canShareScreen(c) || CALL.screen || !CALL.video) return;
  const share = { stream: null, camera: !!c.cameraOn };
  CALL.screen = share;
  renderCall();
  let stream;
  try {
    stream = await navigator.mediaDevices.getDisplayMedia(MeshVideoCall.screenConstraints(c.profile));
  } catch (e) {
    if (CALL.screen === share) {
      CALL.screen = null;
      // Auswahl abgebrochen (AbortError) ist kein Fehler.
      if (e?.name !== 'AbortError') toast(t('call_screen_failed'));
      renderCall();
    }
    return;
  }
  if (CALL.screen !== share || !CALL.video || !CALL.call?.here) {
    // Inzwischen aufgelegt oder das Gerät gewechselt.
    stream.getTracks().forEach((track) => track.stop());
    return;
  }
  share.stream = stream;
  CALL.video.sender.setScreen(stream);
  const now = CALL.call;
  now.cameraOn = false;
  now.screenSharing = true;
  syncCallMedia();
  renderCall();
  if (!(await callRpc('callCamera', { on: true, screen: true })) && CALL.screen === share) stopScreenShare(false);
}

/**
 * Teilen beenden – per Knopf oder weil die Aufnahme von außen endete: zurück zur Kamera, wenn sie
 * vorher an war (oder beim Teilen eingeschaltet wurde), sonst ohne Bild.
 */
function stopScreenShare(notify = true) {
  const share = CALL.screen;
  if (!share?.stream) return;
  CALL.screen = null;
  CALL.video?.sender.setScreen(null);
  const c = CALL.call;
  if (c) {
    c.cameraOn = share.camera;
    c.screenSharing = false;
  }
  syncCallMedia();
  renderCall();
  if (notify && c?.here) api.rpc('callCamera', share.camera ? { on: true, screen: false } : { on: false }).catch((e) => toast(errorText(e)));
}

function toggleScreenShare() {
  if (CALL.screen?.stream) stopScreenShare();
  else startScreenShare();
}

/** Offene Auswahl, was geteilt wird: {id, close}; der Hauptprozess wartet auf die Antwort. */
let screenPick = null;

/**
 * Was geteilt wird: Bildschirme und Fenster mit Vorschaubild (desktopCapturer im Hauptprozess,
 * main/call.js). Unter Wayland wählt man in der Auswahl des Systems – dann kommt diese gar nicht.
 */
function pickScreenSource({ id, sources }) {
  closeScreenPicker();
  let chosen = null;
  const shareBtn = h('button', { class: 'share', disabled: true, onclick: () => done(chosen) }, t('call_screen_share_btn'));
  const done = (source) => {
    if (screenPick?.id !== id) return;
    screenPick = null;
    overlay.remove();
    document.removeEventListener('keydown', onKey, true);
    window.meshup.screenPicked(id, source || null);
  };
  // Vor der Escape-Behandlung von app.js (die würde den Anruf verkleinern): nur abbrechen.
  const onKey = (e) => {
    if (e.key !== 'Escape') return;
    e.preventDefault();
    e.stopImmediatePropagation();
    done(null);
  };
  const card = (s) =>
    h(
      'button',
      {
        class: 'screen-src',
        title: s.name,
        'data-id': s.id,
        onclick: (e) => {
          chosen = s.id;
          for (const el of overlay.querySelectorAll('.screen-src')) el.classList.toggle('on', el === e.currentTarget);
          shareBtn.disabled = false;
        },
        ondblclick: () => done(s.id),
      },
      h('div', { class: 'screen-thumb' }, s.thumbnail ? h('img', { src: s.thumbnail, alt: '' }) : callIcon(s.screen ? 'computer' : 'window')),
      h('div', { class: 'screen-src-name' }, s.icon ? h('img', { src: s.icon, alt: '' }) : null, h('span', {}, s.name || '…')),
    );
  const section = (label, list) => (list.length ? [h('div', { class: 'screen-pick-label' }, label), h('div', { class: 'screen-pick-grid' }, list.map(card))] : []);
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && done(null) },
    h(
      'div',
      { class: 'dialog screen-pick', role: 'dialog', 'aria-label': t('call_screen_pick_title') },
      h('h3', {}, t('call_screen_pick_title')),
      h('div', { class: 'screen-pick-body' }, ...section(t('call_screen_screens'), sources.filter((s) => s.screen)), ...section(t('call_screen_windows'), sources.filter((s) => !s.screen))),
      h('div', { class: 'buttons' }, h('button', { onclick: () => done(null) }, t('cancel')), shareBtn),
    ),
  );
  screenPick = { id, close: () => done(null) };
  document.addEventListener('keydown', onKey, true);
  overlayRoot().append(overlay);
}

function closeScreenPicker() {
  screenPick?.close();
}

// ------------------------------------------------------------------ Ereignisse vom Handy

/** Ereignisse „call“, „callKeyframe“, „callSlow“, „callVideoDrop“ – die drei letzten gelten dem eigenen Bild. */
function onCallMessage(m) {
  if (m.e === 'call') onCallUpdate(m.call || null);
  else if (m.e === 'callKeyframe') CALL.video?.sender.requestKeyframe();
  else if (m.e === 'callSlow') CALL.video?.sender.onRemoteSlow();
  else if (m.e === 'callVideoDrop') CALL.video?.sender.onDropped();
}

function onCallUpdate(call) {
  const prev = CALL.call;
  CALL.call = call;
  if (call) {
    CALL.pending = null;
    clearTimeout(CALL.pendingTimer);
  }
  if (!call || call.here || call.phase === 'ended') {
    // Hier angekommen – oder vorbei: Mikrofon nicht länger auf Verdacht offen halten.
    CALL.claiming = false;
    clearTimeout(CALL.claimTimer);
  }
  if (call && (!prev || prev.id !== call.id)) {
    // Neuer Anruf: ganze Ansicht, wenn es hier klingelt oder hier läuft; auf dem Handy nur die Leiste.
    CALL.expanded = call.phase === 'incoming' || !!call.here;
    CALL.connectedAt = null;
    CALL.loud.clear();
    CALL.cameras = new Set();
    if (CALL.expanded) document.activeElement?.blur?.();
  } else if (call && prev && call.phase !== 'ended' && (prev.here !== call.here || (prev.phase === 'incoming' && call.phase !== 'incoming'))) {
    // Gerät gewechselt bzw. angenommen: hier groß, auf dem Handy nur die Leiste.
    CALL.expanded = !!call.here;
  }
  // Klingelt es hier oder kommt der Anruf hierher, halten Videos mit Ton an (video.js).
  if (call && call.phase !== 'ended' && CALL.expanded && (!prev || prev.id !== call.id || prev.here !== call.here)) pauseVideos();
  if (call?.here && CALL.screen?.stream) {
    // Ein Stand von vor callCamera kann noch unterwegs sein; beim Teilen zählt, was hier gesendet wird.
    call.cameraOn = false;
    call.screenSharing = true;
  }
  if (call && call.elapsed != null && (call.phase === 'connected' || call.phase === 'reconnecting')) {
    // Abstand zum Empfang statt Uhrzeit des Handys; kleine Schwankungen nicht nachführen.
    const at = performance.now() - call.elapsed;
    if (CALL.connectedAt === null || Math.abs(at - CALL.connectedAt) > 1500) CALL.connectedAt = at;
  }
  // Teilnehmer, die nicht mehr dabei sind, brauchen keinen Puffer mehr.
  for (const p of prev?.participants || []) {
    const now = call?.participants?.find((x) => x.key === p.key);
    if (!now || CALL_GONE.includes(now.state)) MeshCallAudio.drop(p.key);
  }
  syncCallMedia();
  renderCall();
  refreshCallHead();
  clearTimeout(CALL.endTimer);
  if (call?.phase === 'ended') {
    // Kurz „Anruf beendet“ zeigen; meldet das Handy danach nicht selbst null, trotzdem schließen.
    CALL.endTimer = setTimeout(() => {
      if (CALL.call?.id === call.id && CALL.call.phase === 'ended') onCallUpdate(null);
    }, 4000);
  }
}

/** Stand aus dem Hauptprozess (neues Fenster): nur übernehmen, wenn hier noch keiner bekannt ist. */
function onCallSnapshot(call) {
  if (!CALL.call && call.phase !== 'ended') onCallUpdate(call);
}

/** Verbindung zum Handy weg: Der Anruf läuft (wenn überhaupt) nur noch dort. */
function onCallDisconnected() {
  CALL.pending = null;
  CALL.claiming = false;
  if (CALL.call) onCallUpdate(null);
  else {
    syncCallMedia();
    renderCall();
  }
}

/**
 * Kein Video über diese Verbindung? profile = null heißt „gerade kein Video (Bluetooth)“ – aber nur,
 * wenn die Verbindung schon feststeht; beim Wählen ohne Verbindung läuft die Vorschau schon (wie
 * cameraInUse in der App).
 */
function videoBlocked(c) {
  return !c.profile && !!c.transport;
}

/** Mikrofon, Lautsprecher, Töne und Kamera passend zum Stand. */
function syncCallMedia() {
  const c = CALL.call;
  const live = !!c && CALL_LIVE.includes(c.phase);
  const here = live && !!c.here;
  if (here || CALL.claiming) MeshCallAudio.start().catch((e) => console.warn('Ton nicht verfügbar:', e?.message || e));
  else MeshCallAudio.stop();
  MeshCallAudio.setSending(here && (c.phase === 'connected' || c.phase === 'reconnecting') && !c.muted);
  let tone = null;
  if (c?.phase === 'incoming' && CALL.answered !== c.id) tone = 'ring';
  else if (here && c.phase === 'ringing') tone = 'ringback';
  else if (here && c.phase === 'reconnecting') tone = 'reconnect';
  MeshCallTones.set(tone);
  syncCallVideo(here ? c : null);
}

/**
 * Bild passend zum Stand: ein Sender (Kamera bzw. geteilter Bildschirm) und je Absender ein
 * Empfänger – im 1:1-Anruf die Gegenseite, im Gruppen-Videoanruf jeder, von dem „cv“ kommt.
 */
function syncCallVideo(c) {
  if (!c || !c.video) {
    releaseCallVideo();
    return;
  }
  if (!CALL.video) {
    CALL.video = new MeshVideoCall.VideoCall({
      sendFrame: (fragments) => api.callVideo(fragments),
      // Schlüsselbild bzw. „langsamer“ an genau diesen Absender (im 1:1-Anruf ist „to“ dem Handy gleich).
      sendSignal: (key, type) => api.rpc('callSignal', { type, to: key }).catch(() => {}),
      onChange: () => renderCallVideo(),
      onError: onVideoError,
      onScreenEnded: () => stopScreenShare(),
    });
  }
  const v = CALL.video;
  const sharing = !!CALL.screen?.stream;
  // Kein Video über Bluetooth: Profil null (wie VideoProfile.forTransport in der App).
  v.sender.setProfile(c.profile);
  v.sender.setCamera(c.cameraOn && !videoBlocked(c));
  v.sender.setSending(c.phase === 'connected' && !!c.profile && (c.cameraOn || sharing));
  // Wer seine Kamera ausschaltet (oder pausiert), beginnt danach neu mit einem Schlüsselbild.
  const people = c.participants || [];
  const cameras = new Set(c.group ? people.filter((p) => p.camera).map((p) => p.key) : c.remoteCamera && c.peerKey ? [c.peerKey] : []);
  for (const key of CALL.cameras) if (!cameras.has(key)) v.remoteStopped(key);
  CALL.cameras = cameras;
  if (c.group) {
    // Wer nicht mehr dabei ist, braucht keinen Decoder mehr.
    const present = new Set(people.filter((p) => !CALL_GONE.includes(p.state)).map((p) => p.key));
    for (const key of [...v.receivers.keys()]) {
      if (present.has(key)) continue;
      v.drop(key);
      CALL.tiles.delete(key);
    }
  }
}

function releaseCallVideo() {
  closeScreenPicker();
  // Läuft getDisplayMedia noch, verwirft es sein Ergebnis selbst (CALL.screen passt nicht mehr).
  CALL.screen = null;
  if (CALL.video) {
    CALL.video.release();
    CALL.video = null;
  }
  CALL.cameras = new Set();
  CALL.tiles.clear();
}

function onVideoError(kind) {
  if (kind === 'receive') {
    toast(t('call_video_unavailable'));
    return;
  }
  toast(t(kind === 'camera' ? 'call_camera_unavailable' : 'call_video_unavailable'));
  // Ohne eigenes Bild weiter – das Handy meldet den anderen „Kamera aus“.
  if (CALL.screen?.stream) {
    CALL.screen.camera = false;
    stopScreenShare();
    return;
  }
  const c = CALL.call;
  if (c?.cameraOn) {
    c.cameraOn = false;
    syncCallMedia();
    renderCall();
    api.rpc('callCamera', { on: false }).catch(() => {});
  }
}

/** Ton und Bild vom Handy (main/call.js schickt sie als Bytes, ohne Umweg über JSON); key = Absender. */
function onCallMedia(kind, key, data) {
  if (kind === 'a') MeshCallAudio.receive(key, data);
  else if (kind === 'v') CALL.video?.receive(key, data);
}

/** Pegel aus dem Worklet: wer spricht gerade? */
function onCallLevels(m) {
  const now = performance.now();
  if (m.mic > SPEAKING_LEVEL && MeshCallAudio.sending) CALL.loud.set('me', now);
  for (const [key, level] of m.peers) if (level > SPEAKING_LEVEL) CALL.loud.set(key, now);
  for (const el of document.querySelectorAll('[data-call-key]')) {
    const at = CALL.loud.get(el.dataset.callKey);
    el.classList.toggle('speaking', at !== undefined && now - at < SPEAKING_HOLD_MS);
  }
}

// ------------------------------------------------------------------ Texte

function callStatusText(c) {
  switch (c.phase) {
    case 'calling':
      return t('call_connecting');
    case 'ringing':
      return t('call_ringing');
    case 'incoming':
      if (c.group) return c.caller ? t('call_group_caller', { name: c.caller }) : t('call_incoming_group');
      return t(c.video ? 'call_incoming_video' : 'call_incoming_voice');
    case 'connected':
      return CALL.connectedAt === null ? t('call_connected') : callDuration(performance.now() - CALL.connectedAt);
    case 'reconnecting':
      return t('call_reconnecting');
    default:
      return c.endReason || t('call_ended');
  }
}

/** Wo der Anruf gerade läuft, wenn nicht hier. */
function elsewhereText(c) {
  return c.device === 'desktop' ? t('call_on_other_computer') : t('call_on_phone');
}

function participantState(p) {
  return CALL_STATES.includes(p.state) ? t(`call_state_${p.state}`) : '';
}

// ------------------------------------------------------------------ Darstellung

/** 'full' (ganze Ansicht), 'bar' (Leiste oben) oder null. */
function callView() {
  const c = CALL.call;
  if (!c && !CALL.pending) return null;
  if (!c) return 'full';
  return CALL.expanded ? 'full' : 'bar';
}

function renderCall() {
  const view = callView();
  const shown = !!document.getElementById('call-layer');
  document.getElementById('call-layer')?.remove();
  document.getElementById('call-bar')?.remove();
  document.body.classList.toggle('has-call-bar', view === 'bar');
  if (view === 'full') {
    const layer = callLayer();
    // Nur beim Öffnen einblenden, nicht bei jeder Änderung des Anrufs.
    if (!shown) layer.classList.add('enter');
    document.body.append(layer);
  } else if (view === 'bar') {
    document.body.append(callBar());
  }
  // Verkleinert: weiter dekodieren, aber nirgends zeichnen.
  if (view !== 'full') CALL.video?.detachCanvases();
  // Zeit im Anruf weiterzählen.
  if (view && !CALL.ticker) {
    CALL.ticker = setInterval(() => {
      const c = CALL.call;
      if (!c) return;
      for (const el of document.querySelectorAll('.call-status-text')) el.textContent = callStatusText(c);
    }, 1000);
  } else if (!view && CALL.ticker) {
    clearInterval(CALL.ticker);
    CALL.ticker = null;
  }
}

/** Runder Knopf mit Beschriftung darunter (wie in der App). */
function callControl(name, label, onClick, cls = '', disabled = false) {
  return h('div', { class: `call-ctl ${cls}`.trim() }, h('button', { title: label, 'aria-label': label, disabled, onclick: onClick }, callIcon(name)), h('span', {}, label));
}

/** Wen die Ansicht zeigt: Gegenüber bzw. Gruppe, aus dem Anruf oder dem gerade gestarteten. */
function callSubject() {
  const c = CALL.call;
  if (c) return { name: c.name || '…', avatar: c.avatar, colorKey: c.group ? c.chat || c.id : c.peerKey || c.chat || c.id, group: !!c.group };
  const p = CALL.pending;
  return { name: p.name || '…', avatar: p.avatar, colorKey: p.colorKey, group: p.group };
}

function callLayer() {
  const c = CALL.call;
  const subject = callSubject();
  const here = !!c && !!c.here && CALL_LIVE.includes(c.phase);
  const videoHere = here && c.video && !c.group;
  const group = c ? !!c.group : CALL.pending.group;
  const groupVideo = here && c.video && group && c.phase !== 'incoming';
  const layer = h('div', { class: `call-layer${videoHere ? ' video' : ''}${group ? ' group' : ''}${groupVideo ? ' group-video' : ''}`, id: 'call-layer', role: 'dialog', 'aria-label': subject.name });
  const head = h(
    'div',
    { class: 'call-head' },
    groupVideo ? callHeadWho(c, subject) : null,
    h('div', { class: 'call-lock' }, icon('lock'), h('span', {}, t('call_e2e'))),
    c && c.phase !== 'ended' ? h('button', { class: 'call-icon-btn', title: t('call_minimize'), onclick: minimizeCall }, callIcon('minimize')) : null,
  );
  layer.append(head, callStage(c, subject, here, videoHere), h('div', { class: 'call-controls' }, callControls(c)));
  return layer;
}

/** Gruppen-Videoanruf: Name und Stand oben links in der Kopfzeile (wie in der App) – die Höhe bleibt den Kacheln. */
function callHeadWho(c, subject) {
  const via = c.transport && c.phase !== 'ended' ? ` · ${t('call_via', { transport: c.transport })}` : '';
  return h(
    'div',
    { class: 'call-head-who' },
    avatar(subject.avatar, 36, subject.name, subject.colorKey, true),
    h('div', {}, h('b', {}, subject.name), h('span', {}, h('span', { class: 'call-status-text' }, callStatusText(c)), via)),
  );
}

/** Profilbild mit pulsierendem Ring, solange es klingelt, und Ring beim Sprechen. */
function callHero(c, subject, size = 160) {
  const ringing = !c || ['calling', 'ringing', 'incoming'].includes(c.phase);
  const status = c ? callStatusText(c) : t('call_connecting');
  const sub = [];
  if (c?.group && c.video && c.phase === 'incoming') sub.push(t('call_group_video'));
  if (c && c.phase !== 'ended' && c.phase !== 'incoming' && !c.here) sub.push(elsewhereText(c));
  else if (c?.transport && c.phase !== 'ended') sub.push(t('call_via', { transport: c.transport }));
  const notice = c && c.video && !c.group && c.here && videoBlocked(c) && c.phase !== 'ended' ? t('call_bluetooth') : null;
  return h(
    'div',
    { class: 'call-hero' },
    h('h2', { class: 'call-name' }, subject.name),
    h('div', { class: 'call-status call-status-text' }, status),
    sub.length ? h('div', { class: 'call-sub' }, sub.join(' · ')) : null,
    notice ? h('div', { class: 'call-notice' }, notice) : null,
    h('div', { class: `call-avatar${ringing ? ' pulse' : ''}`, 'data-call-key': !subject.group && c?.peerKey ? c.peerKey : null, style: { width: `${size + 40}px`, height: `${size + 40}px` } }, avatar(subject.avatar, size, subject.name, subject.colorKey, subject.group)),
  );
}

function callStage(c, subject, here, videoHere) {
  const stage = h('div', { class: 'call-stage' });
  if (c?.group && c.phase !== 'incoming') {
    stage.append(here && c.video ? groupVideoStage(c, subject) : groupStage(c, subject));
    return stage;
  }
  if (!videoHere) {
    stage.append(callHero(c, subject));
    return stage;
  }
  // Videoanruf hier: Bild der Gegenseite, solange es läuft – sonst Profilbild mit Hinweis.
  if (!CALL.canvas) CALL.canvas = h('canvas', { class: 'call-remote' });
  if (c.peerKey) CALL.video?.attachCanvas(c.peerKey, CALL.canvas);
  const info = h('div', { class: 'call-video-info' }, h('b', {}, subject.name), h('span', { class: 'call-status-text' }, callStatusText(c)));
  const placeholder = callHero(c, subject, 120);
  placeholder.classList.add('call-placeholder');
  const remoteNote = c.phase === 'connected' && !c.remoteCamera ? h('div', { class: 'call-notice' }, t(c.remotePaused ? 'call_remote_paused' : 'call_remote_camera_off')) : null;
  if (remoteNote) placeholder.append(remoteNote);
  // Ohne geteilten Bildschirm kein Hinweis – leere Plätze heraus, append machte aus null sonst den Text „null“.
  stage.append(...[CALL.canvas, placeholder, info, preview('call-preview'), CALL.screen?.stream ? screenPill() : null].filter(Boolean));
  renderCallVideo(stage);
  return stage;
}

/** Eigene Kamera als Vorschau (gespiegelt): ein Element für die Ecke im 1:1-Anruf und die eigene Kachel. */
function preview(cls) {
  if (!CALL.preview) CALL.preview = h('video', { autoplay: true, muted: true, playsinline: true });
  CALL.preview.className = cls;
  CALL.preview.hidden = false;
  const stream = CALL.video?.sender.stream || null;
  if (CALL.preview.srcObject !== stream) CALL.preview.srcObject = stream;
  return CALL.preview;
}

/** Hinweis, solange der eigene Bildschirm geteilt wird, mit „Teilen beenden“ (ScreenSharingPill der App). */
function screenPill() {
  return h('div', { class: 'call-screen-pill', role: 'status' }, callIcon('screen'), h('span', {}, t('call_screen_sharing')), h('button', { onclick: () => stopScreenShare() }, t('call_screen_stop')));
}

/** Bilder bzw. Platzhalter und die eigene Vorschau umschalten, ohne alles neu zu bauen. */
function renderCallVideo(stage = document.querySelector('#call-layer .call-stage')) {
  const c = CALL.call;
  const v = CALL.video;
  if (!stage || !c || !v) return;
  const stream = v.sender.stream || null;
  if (CALL.preview && CALL.preview.srcObject !== stream) CALL.preview.srcObject = stream;
  const sharing = !!CALL.screen?.stream;
  if (c.group) {
    for (const tile of stage.querySelectorAll('.call-vtile')) {
      const key = tile.dataset.callKey;
      if (key === 'me') tile.classList.toggle('has-video', !!stream && !sharing);
      else tile.classList.toggle('has-video', !!c.participants?.find((p) => p.key === key)?.camera && !!v.receiver(key)?.remote);
    }
    return;
  }
  if (!CALL.canvas) return;
  const remote = !!v.receiver(c.peerKey)?.remote && !!c.remoteCamera;
  CALL.canvas.hidden = !remote;
  stage.querySelector('.call-placeholder')?.toggleAttribute('hidden', remote);
  stage.querySelector('.call-video-info')?.toggleAttribute('hidden', !remote);
  if (CALL.preview) CALL.preview.hidden = !stream || sharing;
}

function groupStage(c, subject) {
  const me = S.profile;
  const tiles = [
    h(
      'div',
      { class: 'call-tile me', 'data-call-key': 'me' },
      h('div', { class: 'call-tile-avatar' }, avatar(me?.avatarId, 88, me?.name, me?.key)),
      h('div', { class: 'call-tile-name' }, t('you')),
      h('div', { class: 'call-tile-state' }, c.muted ? [callIcon('micOff'), t('call_muted')] : c.here ? '' : elsewhereText(c)),
    ),
    ...(c.participants || []).map((p) =>
      h(
        'div',
        { class: `call-tile${CALL_GONE.includes(p.state) ? ' gone' : ''}`, 'data-call-key': p.key, 'data-state': p.state },
        h('div', { class: `call-tile-avatar${CALL_WAITING.includes(p.state) ? ' pulse' : ''}` }, avatar(p.avatar, 88, p.name, p.key)),
        h('div', { class: 'call-tile-name' }, p.name || '…'),
        h('div', { class: 'call-tile-state' }, participantState(p)),
      ),
    ),
  ];
  const where = c.phase !== 'ended' && !c.here ? elsewhereText(c) : c.transport && c.phase !== 'ended' ? t('call_via', { transport: c.transport }) : null;
  const sub = [c.video ? t('call_group_video') : null, where].filter(Boolean).join(' · ');
  return h(
    'div',
    { class: 'call-group' },
    h('div', { class: 'call-group-head' }, avatar(subject.avatar, 44, subject.name, subject.colorKey, true), h('div', {}, h('h2', { class: 'call-name' }, subject.name), h('div', { class: 'call-status call-status-text' }, callStatusText(c)), sub ? h('div', { class: 'call-sub' }, sub) : null)),
    h('div', { class: `call-grid n${Math.min(tiles.length, 8)}` }, tiles),
  );
}

/**
 * Gruppen-Videoanruf hier (wie GroupVideoScreen in der App): Kachel je Teilnehmer, ich zuerst, dann
 * wer drin ist, je zwei pro Reihe. Wessen Bild kommt, dessen Kachel zeigt es, sonst Profilbild;
 * unten links Name und Stumm-Symbol, beim Sprechen ein Ring. Wer noch klingelt oder verbindet,
 * steht klein darunter.
 */
function groupVideoStage(c, subject) {
  const people = c.participants || [];
  const inCall = people.filter((p) => p.state === 'joined' || p.state === 'reconnecting');
  const waiting = people.filter((p) => CALL_WAITING.includes(p.state));
  const tiles = [selfTile(c), ...inCall.map((p) => peerTile(p))];
  const notes = [];
  if (CALL.screen?.stream) notes.push(screenPill());
  if (videoBlocked(c) && c.phase !== 'ended') notes.push(h('div', { class: 'call-notice' }, t('call_bluetooth')));
  // Name und Stand stehen in der Kopfzeile (callHeadWho).
  const stage = h(
    'div',
    { class: 'call-group video', 'aria-label': subject.name },
    notes.length ? h('div', { class: 'call-vnotes' }, notes) : null,
    h('div', { class: 'call-vgrid-box' }, h('div', { class: `call-vgrid n${Math.min(tiles.length, 4)}` }, tiles)),
    waiting.length
      ? h(
          'div',
          { class: 'call-waiting' },
          waiting.map((p) => h('div', { class: 'call-waiting-item', 'data-call-key': p.key, title: participantState(p) }, h('div', { class: 'call-waiting-avatar pulse' }, avatar(p.avatar, 36, p.name, p.key)), h('span', {}, p.name || '…'))),
        )
      : null,
  );
  return stage;
}

/** Eigene Kachel: Kamera (gespiegelt), beim Teilen das Bildschirm-Symbol, sonst das Profilbild. */
function selfTile(c) {
  const me = S.profile;
  const sharing = !!CALL.screen?.stream;
  const camera = !sharing && !!CALL.video?.sender.stream;
  return h(
    'div',
    { class: `call-vtile me${camera ? ' has-video' : ''}${sharing ? ' sharing' : ''}`, 'data-call-key': 'me' },
    preview('call-vtile-video self'),
    h('div', { class: 'call-vtile-avatar' }, avatar(me?.avatarId, 96, me?.name, me?.key)),
    sharing ? h('div', { class: 'call-vtile-screen', title: t('call_screen_sharing') }, callIcon('screen')) : null,
    tileLabel(t('you'), c.muted, null),
  );
}

/** Kachel eines Teilnehmers; seine Zeichenfläche bleibt über den Neuaufbau erhalten. */
function peerTile(p) {
  let canvas = CALL.tiles.get(p.key);
  if (!canvas) {
    canvas = h('canvas', { class: 'call-vtile-video' });
    CALL.tiles.set(p.key, canvas);
  }
  CALL.video?.attachCanvas(p.key, canvas);
  const video = !!p.camera && !!CALL.video?.receiver(p.key)?.remote;
  return h(
    'div',
    { class: `call-vtile${video ? ' has-video' : ''}`, 'data-call-key': p.key, 'data-state': p.state },
    canvas,
    h('div', { class: 'call-vtile-avatar' }, avatar(p.avatar, 96, p.name, p.key)),
    tileLabel(p.name || '…', false, p.state === 'reconnecting' ? participantState(p) : null),
  );
}

function tileLabel(name, muted, state) {
  return h('div', { class: 'call-vtile-label' }, muted ? callIcon('micOff') : null, h('span', {}, state ? `${name} · ${state}` : name));
}

function callControls(c) {
  if (!c) return [callControl('callEnd', t('call_hang_up'), hangUp, 'end')];
  if (c.phase === 'ended') return [];
  if (c.phase === 'incoming') {
    const answered = CALL.answered === c.id;
    const out = [callControl('callEnd', t('call_decline'), declineCall, 'decline', answered)];
    if (c.video) out.push(callControl('call', t('call_accept_audio'), () => acceptCall(false), 'audio-only', answered));
    out.push(callControl(c.video ? 'video' : 'call', t('call_accept'), () => acceptCall(true), 'accept', answered));
    return out;
  }
  if (!c.here) {
    return [callControl('computer', t('call_take'), takeCall, 'take', CALL.busy), callControl('callEnd', c.group ? t('call_leave') : t('call_hang_up'), hangUp, 'end')];
  }
  const out = [callControl(c.muted ? 'micOff' : 'mic', c.muted ? t('call_muted') : t('call_microphone'), toggleMute, c.muted ? 'on' : '')];
  if (c.video) {
    // Beim Teilen zeigt der Kamera-Knopf, ob danach die Kamera wieder angeht.
    const sharing = !!CALL.screen?.stream;
    const camera = sharing ? CALL.screen.camera : c.cameraOn;
    out.push(callControl(camera ? 'video' : 'videoOff', t('call_camera'), toggleCamera, camera ? 'camera' : 'camera on', videoBlocked(c)));
    out.push(callControl(sharing ? 'stopScreen' : 'screen', t(sharing ? 'call_screen_stop' : 'call_screen_share'), toggleScreenShare, sharing ? 'screen on' : 'screen', !sharing && (!canShareScreen(c) || !!CALL.screen)));
  }
  out.push(callControl('phone', t('call_to_phone'), transferCall));
  out.push(callControl('callEnd', c.group ? t('call_leave') : t('call_hang_up'), hangUp, 'end'));
  return h('div', { class: 'call-pill' }, out);
}

/** Schmale Leiste oben: Anruf läuft (hier oder auf dem Handy), klingelt oder ist verkleinert. */
function callBar() {
  const c = CALL.call;
  const subject = callSubject();
  const pill = (label, onClick, cls = '', name = null, disabled = false) => h('button', { class: `call-bar-btn ${cls}`.trim(), title: label, disabled, onclick: (e) => { e.stopPropagation(); onClick(); } }, name ? callIcon(name) : null, h('span', {}, label));
  const round = (name, label, onClick, cls = '') => h('button', { class: `call-bar-icon ${cls}`.trim(), title: label, 'aria-label': label, onclick: (e) => { e.stopPropagation(); onClick(); } }, callIcon(name));
  let text;
  let actions;
  if (c.phase === 'incoming') {
    text = [h('b', {}, subject.name), h('span', { class: 'call-status-text' }, callStatusText(c))];
    const answered = CALL.answered === c.id;
    actions = [pill(t('call_decline'), declineCall, 'danger', 'callEnd', answered), pill(t('call_accept'), () => acceptCall(true), 'accept', c.video ? 'video' : 'call', answered)];
  } else if (!c.here && c.phase !== 'ended') {
    text = [h('b', {}, elsewhereText(c)), h('span', {}, subject.name), h('span', { class: 'call-status-text' }, callStatusText(c))];
    actions = [pill(t('call_take'), takeCall, '', 'computer', CALL.busy), pill(c.group ? t('call_leave') : t('call_hang_up'), hangUp, 'danger', 'callEnd')];
  } else {
    text = [h('b', {}, subject.name), h('span', { class: 'call-status-text' }, callStatusText(c)), c.muted ? h('span', { class: 'call-bar-muted' }, callIcon('micOff'), t('call_muted')) : null];
    actions = c.phase === 'ended' ? [] : [round(c.muted ? 'micOff' : 'mic', c.muted ? t('call_muted') : t('call_microphone'), toggleMute, c.muted ? 'on' : ''), pill(t('call_back'), expandCall, '', 'expand'), round('callEnd', t('call_hang_up'), hangUp, 'danger')];
  }
  return h(
    'div',
    { class: `call-bar${c.phase === 'incoming' ? ' ringing' : ''}`, id: 'call-bar', role: 'status', title: t('call_back'), onclick: expandCall },
    h('span', { class: 'call-bar-dot' }),
    h('div', { class: 'call-bar-text' }, text),
    h('div', { class: 'call-bar-actions' }, actions),
  );
}

// ------------------------------------------------------------------ Chatkopf und Gruppen

/** Anrufknöpfe für den Chatkopf: 1:1 Video und Sprache, in Gruppen einer mit Auswahl (groupCallDialog). */
function callButtons(chat) {
  // Broadcast-Listen: keine Anrufe.
  if (!chat || chat.broadcast) return [];
  // App auf dem Handy zu alt für Anrufe am Computer: Knöpfe gesperrt, mit Erklärung im Tooltip.
  if (S.app?.connected && !canUse('calls')) {
    const locked = (name, label) => h('button', { class: 'icon-btn', title: lockTitle('calls', label), disabled: true }, callIcon(name));
    return chat.group ? [locked('call', t('call_start_group'))] : [locked('video', t('call_start_video')), locked('call', t('call_start_voice'))];
  }
  if (!callsAvailable()) return [];
  const blocked = !!chat.blocked || (chat.group && chat.active === false);
  const disabled = callBusy() || blocked;
  const title = (label) => (callBusy() ? t('call_busy') : label);
  const btn = (name, label, onClick) => h('button', { class: 'icon-btn', title: title(label), disabled, onclick: onClick }, callIcon(name));
  return chat.group ? [btn('call', t('call_start_group'), () => groupCallDialog(chat))] : [btn('video', t('call_start_video'), () => startCall(chat, true)), btn('call', t('call_start_voice'), () => startCall(chat, false))];
}

/** Hinweis im Gruppenchat: Hier läuft ein Gruppenanruf – beitreten. */
function joinBanner(chat) {
  const gc = chat?.group ? chat.groupCall : null;
  if (!gc || !callsAvailable() || CALL.call?.id === gc.id) return null;
  return h(
    'div',
    { class: 'call-join' },
    h('span', { class: 'call-join-icon' }, callIcon(gc.video ? 'video' : 'call')),
    h('div', { class: 'call-join-text' }, h('b', {}, t(gc.video ? 'call_group_video_running' : 'call_group_running')), h('span', {}, t('call_participants', { count: gc.count || 0 }))),
    h('button', { class: 'call-join-btn', disabled: callBusy(), title: callBusy() ? t('call_busy') : t('call_join'), onclick: () => joinCall(chat) }, t('call_join')),
  );
}

/** Knöpfe und Hinweis im geöffneten Chat auffrischen (Anrufstand, Chats oder Verbindung geändert). */
function refreshCallHead() {
  const chat = currentChat();
  document.getElementById('call-btns')?.replaceChildren(...callButtons(chat));
  const slot = document.getElementById('call-join');
  if (slot) slot.replaceChildren(...[joinBanner(chat)].filter(Boolean));
}

window.meshup.onCallMedia(onCallMedia);
window.meshup.onScreenPick(pickScreenSource);
MeshCallAudio.onPacket((data) => api.callAudio(data));
MeshCallAudio.onLevels(onCallLevels);


// ---- src/renderer/app.js ----
'use strict';
/* global MeshLinks, MeshTextFormat, MeshI18n, MeshVoiceWave, callButtons, joinBanner, refreshCallHead, onCallMessage, onCallDisconnected, onCallSnapshot,
   callLayerOpen, minimizeCall, showStarred, starredSidebar, refreshStarred, applyChatExtras, renderPinBar, viewOnceEl, renderScheduledBar,
   openSendMenu, videoBox, sweepVideos, pauseVideos, MeshPhoneCompat, pollMessages, locationRequestEl, requestLiveLocation, canRequestLiveLocation, cardEl, cardPreview, openMessageInfo,
   musicEl, isAudioFile, pauseMusic, musicPreview */

/*
 * Oberfläche von MeshUp am Computer. Alle Daten kommen per RPC vom Handy (window.meshup.rpc);
 * hier wird nur angezeigt und gesendet. Aufbau wie WhatsApp am Computer. Texte über t() aus
 * i18n.js (Englisch oder Deutsch, je nach Systemsprache).
 */

const api = window.meshup;
const { t, parts, locale: LOCALE } = MeshI18n;
const KIND = { TEXT: 0, IMAGE: 1, SYSTEM: 2, VOICE: 3, CALL: 4, FILE: 5, LOCATION: 6, POLL: 7, LOCATION_REQUEST: 8, CONTACT: 9, EVENT: 10 };
const STATUS = { PENDING: 0, SENT: 1, DELIVERED: 2, READ: 3, FAILED: 4 };
const PAGE = 80;
const QUICK = ['👍', '❤️', '😂', '😮', '😢', '🙏'];
const EMOJIS = (
  '😀 😃 😄 😁 😆 😅 🤣 😂 🙂 🙃 😉 😊 😇 🥰 😍 🤩 😘 😗 😚 😋 😛 😜 🤪 😝 🤑 🤗 🤭 🤫 🤔 🤐 🤨 😐 ' +
  '😑 😶 😏 😒 🙄 😬 😮‍💨 🤥 😌 😔 😪 🤤 😴 😷 🤒 🤕 🤢 🤮 🥵 🥶 🥴 😵 🤯 🤠 🥳 😎 🤓 🧐 😕 😟 🙁 😮 ' +
  '😯 😲 😳 🥺 😦 😧 😨 😰 😥 😢 😭 😱 😖 😣 😞 😓 😩 😫 🥱 😤 😡 😠 🤬 😈 💀 💩 🤡 👻 👽 🤖 😺 🙈 ' +
  '👍 👎 👌 ✌️ 🤞 🤟 🤘 🤙 👈 👉 👆 👇 ☝️ ✋ 🤚 🖐️ 👋 🤝 🙏 👏 🙌 👐 🤲 💪 🫶 ✍️ 💅 👀 🧠 🫡 🤷 🤦 ' +
  '❤️ 🧡 💛 💚 💙 💜 🖤 🤍 🤎 💔 ❤️‍🔥 💕 💞 💓 💗 💯 🔥 ✨ ⭐ 🌟 💫 🎉 🎊 🎁 🎂 🍻 🥂 🍾 ☕ 🍕 🍔 🍟 ' +
  '⚽ 🏀 🎮 🎵 🎶 📷 📍 🚗 ✈️ 🚀 🏖️ ⛰️ 🌈 ☀️ 🌙 ⚡ ✅ ❌ ⚠️ ❓ ❗ 💡 📌 🔒 🕒 📅 💬 👑 🇩🇪 🇦🇹 🇨🇭 🇸🇪'
).split(' ');

// Farben wie in der App (Theme.kt), Auswahl über Java-hashCode – gleiche Farbe wie auf dem Handy.
const NAMES_LIGHT = ['#1f7aec', '#d62976', '#00a884', '#e26a00', '#8e44ad', '#009de2', '#c0392b', '#2e8b57'];
const NAMES_DARK = ['#53bdeb', '#ff72a1', '#25d366', '#ffa86f', '#c58af9', '#6bcbef', '#ff6b6b', '#7fd99b'];
const INITIALS_LIGHT = [['#ffe8d5', '#a35a1d'], ['#d7eefb', '#1a6ca0'], ['#ddf5e3', '#2e7d4f'], ['#eee2fb', '#7b47b8'], ['#d5f3f1', '#1f7a72'], ['#fce1ec', '#b23a6b'], ['#fde2e0', '#b33a33'], ['#fbf2cf', '#8a6d00']];
const INITIALS_DARK = [['#3e2d23', '#f2a65a'], ['#0f3349', '#53bdeb'], ['#1c3a2b', '#7fd99b'], ['#34254a', '#c58af9'], ['#123a3a', '#4fd1c5'], ['#3e1f2e', '#ff72a1'], ['#3f2020', '#ff8a80'], ['#3a3418', '#ffd54f']];
const darkMode = window.matchMedia('(prefers-color-scheme: dark)');

const ICONS = {
  more: 'M12 8c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm0 2c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0 6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2z',
  search: 'M15.5 14h-.79l-.28-.27A6.47 6.47 0 0 0 16 9.5 6.5 6.5 0 1 0 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z',
  send: 'M2.01 21 23 12 2.01 3 2 10l15 2-15 2z',
  emoji: 'M15.5 11a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zm-7 0a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zm3.49-9C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm0-4c-1.48 0-2.75-.81-3.45-2H6.88c.8 2.05 2.79 3.5 5.12 3.5s4.32-1.45 5.12-3.5h-1.67c-.69 1.19-1.97 2-3.45 2z',
  reply: 'M10 9V5l-7 7 7 7v-4.1c5 0 8.5 1.6 11 5.1-1-5-4-10-11-11z',
  close: 'M19 6.41 17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z',
  lock: 'M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm-6 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zm3.1-9H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z',
  check: 'M9 16.17 4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z',
  checks: 'M18 7l-1.41-1.41-6.34 6.34 1.41 1.41L18 7zm4.24-1.41L11.66 16.17 7.48 12l-1.41 1.41L11.66 19l12-12-1.42-1.41zM.41 13.41 6 19l1.41-1.41L1.83 12 .41 13.41z',
  clock: 'M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm.5-13H11v6l5.25 3.15.75-1.23-4.5-2.67z',
  error: 'M11 15h2v2h-2zm0-8h2v6h-2zm.99-5C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z',
  alert: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-2h2v2zm0-4h-2V7h2v6z',
  play: 'M8 5v14l11-7z',
  music: 'M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z',
  pause: 'M6 19h4V5H6v14zm8-14v14h4V5h-4z',
  place: 'M12 2C8.13 2 5 5.13 5 9c0 5.25 7 13 7 13s7-7.75 7-13c0-3.87-3.13-7-7-7zm0 9.5a2.5 2.5 0 0 1 0-5 2.5 2.5 0 0 1 0 5z',
  forward: 'M14 9V5l7 7-7 7v-4.1c-5 0-8.5 1.6-11 5.1 1-5 4-10 11-11z',
  down: 'M7.41 8.59 12 13.17l4.59-4.58L18 10l-6 6-6-6 1.41-1.41z',
  call: 'M20.01 15.38c-1.23 0-2.42-.2-3.53-.56a.98.98 0 0 0-1.01.24l-1.57 1.97c-2.83-1.35-5.48-3.9-6.89-6.83l1.95-1.66c.27-.28.35-.67.24-1.02-.37-1.11-.56-2.3-.56-3.53 0-.54-.45-.99-.99-.99H4.19C3.65 3 3 3.24 3 3.99 3 13.28 10.73 21 20.01 21c.71 0 .99-.63.99-1.18v-3.45c0-.54-.45-.99-.99-.99z',
  muted: 'M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51A8.8 8.8 0 0 0 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3 3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06a8.99 8.99 0 0 0 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4 9.91 6.09 12 8.18V4z',
  pin: 'M16 9V4h1c.55 0 1-.45 1-1s-.45-1-1-1H7c-.55 0-1 .45-1 1s.45 1 1 1h1v5c0 1.66-1.34 3-3 3v2h5.97v7l1 1 1-1v-7H19v-2c-1.66 0-3-1.34-3-3z',
  broadcast: 'M18 11v2h4v-2h-4zm-2 6.61c.96.71 2.21 1.65 3.2 2.39.4-.53.8-1.07 1.2-1.6-.99-.74-2.24-1.68-3.2-2.4-.4.54-.8 1.08-1.2 1.61zM20.4 5.6c-.4-.53-.8-1.07-1.2-1.6-.99.74-2.24 1.68-3.2 2.4.4.53.8 1.07 1.2 1.6.96-.72 2.21-1.65 3.2-2.4zM4 9c-1.1 0-2 .9-2 2v2c0 1.1.9 2 2 2h1v4h2v-4h1l5 3V6L8 9H4zm11.5 3c0-1.33-.58-2.53-1.5-3.35v6.69c.92-.81 1.5-2.01 1.5-3.34z',
  group: 'M16 11c1.66 0 2.99-1.34 2.99-3S17.66 5 16 5c-1.66 0-3 1.34-3 3s1.34 3 3 3zm-8 0c1.66 0 2.99-1.34 2.99-3S9.66 5 8 5C6.34 5 5 6.34 5 8s1.34 3 3 3zm0 2c-2.33 0-7 1.17-7 3.5V19h14v-2.5c0-2.33-4.67-3.5-7-3.5zm8 0c-.29 0-.62.02-.97.05 1.16.84 1.97 1.97 1.97 3.45V19h6v-2.5c0-2.33-4.67-3.5-7-3.5z',
  person: 'M12 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm0 2c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z',
  phone: 'M15.5 1h-8A2.5 2.5 0 0 0 5 3.5v17A2.5 2.5 0 0 0 7.5 23h8a2.5 2.5 0 0 0 2.5-2.5v-17A2.5 2.5 0 0 0 15.5 1zm-4 21c-.83 0-1.5-.67-1.5-1.5s.67-1.5 1.5-1.5 1.5.67 1.5 1.5-.67 1.5-1.5 1.5zm4.5-4H7V4h9v14z',
  wifi: 'M1 9l2 2c4.97-4.97 13.03-4.97 18 0l2-2C16.93 2.93 7.08 2.93 1 9zm8 8 3 3 3-3a4.24 4.24 0 0 0-6 0zm-4-4 2 2a7.07 7.07 0 0 1 10 0l2-2C15.14 9.14 8.87 9.14 5 13z',
  attach: 'M16.5 6v11.5c0 2.21-1.79 4-4 4s-4-1.79-4-4V5a2.5 2.5 0 0 1 5 0v10.5c0 .55-.45 1-1 1s-1-.45-1-1V6H10v9.5a2.5 2.5 0 0 0 5 0V5c0-2.21-1.79-4-4-4S7 2.79 7 5v12.5c0 3.04 2.46 5.5 5.5 5.5s5.5-2.46 5.5-5.5V6h-1.5z',
  mic: 'M12 14c1.66 0 2.99-1.34 2.99-3L15 5c0-1.66-1.34-3-3-3S9 3.34 9 5v6c0 1.66 1.34 3 3 3zm5.3-3c0 3-2.54 5.1-5.3 5.1S6.7 14 6.7 11H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c3.28-.48 6-3.3 6-6.72h-1.7z',
  delete: 'M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z',
  image: 'M21 19V5c0-1.1-.9-2-2-2H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2zM8.5 13.5l2.5 3.01L14.5 12l4.5 6H5l3.5-4.5z',
  doc: 'M14 2H6c-1.1 0-1.99.9-1.99 2L4 20c0 1.1.89 2 1.99 2H18c1.1 0 2-.9 2-2V8l-6-6zm2 16H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V3.5L18.5 9H13z',
  poll: 'M19 3H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2zM9 17H7v-7h2v7zm4 0h-2V7h2v10zm4 0h-2v-4h2v4z',
  info: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-6h2v6zm0-8h-2V7h2v2z',
  copy: 'M16 1H4c-1.1 0-2 .9-2 2v14h2V3h12V1zm3 4H8c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h11c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2zm0 16H8V7h11v14z',
  download: 'M19 9h-4V3H9v6H5l7 7 7-7zM5 18v2h14v-2H5z',
  edit: 'M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04a.996.996 0 0 0 0-1.41l-2.34-2.34a.996.996 0 0 0-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z',
  chatAdd: 'M20 2H4c-1.1 0-1.99.9-1.99 2L2 22l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-3 9h-4v4h-2v-4H7V9h4V5h2v4h4v2z',
  status: 'M12 2a10 10 0 1 0 10 10A10 10 0 0 0 12 2zm0 18a8 8 0 1 1 8-8 8 8 0 0 1-8 8zm0-13a5 5 0 1 0 5 5 5 5 0 0 0-5-5z',
  back: 'M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z',
  video: 'M17 10.5V7c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4z',
  open: 'M19 19H5V5h7V3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14c1.1 0 2-.9 2-2v-7h-2v7zM14 3v2h3.59l-9.83 9.83 1.41 1.41L19 6.41V10h2V3h-7z',
  left: 'M15.41 7.41 14 6l-6 6 6 6 1.41-1.41L10.83 12z',
  right: 'M10 6 8.59 7.41 13.17 12l-4.58 4.59L10 18l6-6z',
  block: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zM4 12c0-4.42 3.58-8 8-8 1.85 0 3.55.63 4.9 1.69L5.69 16.9A7.902 7.902 0 0 1 4 12zm8 8c-1.85 0-3.55-.63-4.9-1.69L18.31 7.1A7.902 7.902 0 0 1 20 12c0 4.42-3.58 8-8 8z',
  timer: 'M15 1H9v2h6V1zm-4 13h2V8h-2v6zm8.03-6.61 1.42-1.42c-.43-.51-.9-.99-1.41-1.41l-1.42 1.42A8.962 8.962 0 0 0 12 4c-4.97 0-9 4.03-9 9s4.02 9 9 9 9-4.03 9-9c0-2.12-.74-4.07-1.97-5.61zM12 20c-3.87 0-7-3.13-7-7s3.13-7 7-7 7 3.13 7 7-3.13 7-7 7z',
  add: 'M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z',
  star: 'M12 17.27 18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z',
  drag: 'M20 9H4v2h16V9zM4 15h16v-2H4v2z',
  text: 'M2.5 4v3h5v12h3V7h5V4h-13zm19 5h-9v3h3v7h3v-7h3V9z',
  star: 'M12 17.27 18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z',
  pin: 'M16 9V4h1c.55 0 1-.45 1-1s-.45-1-1-1H7c-.55 0-1 .45-1 1s.45 1 1 1h1v5c0 1.66-1.34 3-3 3v2h5.97v7l1 1 1-1v-7H19v-2c-1.66 0-3-1.34-3-3z',
  schedule: 'M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm.5-13H11v6l5.25 3.15.75-1.23-4.5-2.67z',
  volume: 'M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z',
  fullscreen: 'M7 14H5v5h5v-2H7v-3zm-2-4h2V7h3V5H5v5zm12 7h-3v2h5v-5h-2v3zM14 5v2h3v3h2V5h-5z',
  fullscreenExit: 'M5 16h3v3h2v-5H5v2zm3-8H5v2h5V5H8v3zm6 11h2v-3h3v-2h-5v5zm2-11V5h-2v5h5V8h-3z',
  replay: 'M12 5V1L7 6l5 5V7c3.31 0 6 2.69 6 6s-2.69 6-6 6-6-2.69-6-6H4c0 4.42 3.58 8 8 8s8-3.58 8-8-3.58-8-8-8z',
  heart: 'M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z',
  heartOutline: 'M16.5 3c-1.74 0-3.41.81-4.5 2.09C10.91 3.81 9.24 3 7.5 3 4.42 3 2 5.42 2 8.5c0 3.78 3.4 6.86 8.55 11.54L12 21.35l1.45-1.32C18.6 15.36 22 12.28 22 8.5 22 5.42 19.58 3 16.5 3zm-4.4 15.55-.1.1-.1-.1C7.14 14.24 4 11.39 4 8.5 4 6.5 5.5 5 7.5 5c1.54 0 3.04.99 3.57 2.36h1.87C13.46 5.99 14.96 5 16.5 5c2 0 3.5 1.5 3.5 3.5 0 2.89-3.14 5.74-7.9 10.05z',
  eye: 'M12 4.5C7 4.5 2.73 7.61 1 12c1.73 4.39 6 7.5 11 7.5s9.27-3.11 11-7.5c-1.73-4.39-6-7.5-11-7.5zM12 17c-2.76 0-5-2.24-5-5s2.24-5 5-5 5 2.24 5 5-2.24 5-5 5zm0-8c-1.66 0-3 1.34-3 3s1.34 3 3 3 3-1.34 3-3-1.34-3-3-3z',
  // Zustellweg in der Nachrichteninfo (delivery.js)
  bluetooth: 'M17.71 7.71 12 2h-1v7.59L6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 11 14.41V22h1l5.71-5.71-4.3-4.29 4.3-4.29zM13 5.83l1.88 1.88L13 9.59V5.83zm1.88 10.46L13 18.17v-3.76l1.88 1.88z',
  cloud: 'M19.35 10.04A7.49 7.49 0 0 0 12 4C9.11 4 6.6 5.64 5.35 8.04A5.994 5.994 0 0 0 0 14c0 3.31 2.69 6 6 6h13c2.76 0 5-2.24 5-5 0-2.64-2.05-4.78-4.65-4.96z',
  lan: 'M13 22h8v-7h-3v-4h-5V9h3V2H8v7h3v2H6v4H3v7h8v-7H8v-2h8v2h-3z',
  devices: 'M4 6h18V4H4c-1.1 0-2 .9-2 2v11H0v3h14v-3H4V6zm19 2h-6c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h6c.55 0 1-.45 1-1V9c0-.55-.45-1-1-1zm-1 9h-4v-7h4v7z',
};

const LOGO =
  'data:image/svg+xml;charset=utf-8,' +
  encodeURIComponent(
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108"><rect width="108" height="108" rx="26" fill="#0078D4"/>' +
      '<g transform="translate(27.6 27.6) scale(2.2)"><path fill="#fff" d="M12 2C6.48 2 2 6.03 2 11c0 2.39 1.05 4.56 2.75 6.17L4 22l4.32-2.16C9.47 20.27 10.71 20.5 12 20.5c5.52 0 10-4.03 10-9S17.52 2 12 2z"/>' +
      '<path fill="none" stroke="#0078D4" stroke-width="1.2" stroke-linejoin="round" d="M7.5 13.2 12 7.4l4.5 5.8z"/>' +
      '<g fill="#0078D4"><circle cx="7.5" cy="13.2" r="2"/><circle cx="12" cy="7.4" r="2"/><circle cx="16.5" cy="13.2" r="2"/></g></g></svg>',
  );

/** Zuletzt gewählte Abspielgeschwindigkeit der Sprachnachrichten (1, 1,5 oder 2). */
function storedVoiceSpeed() {
  try {
    const v = Number(localStorage.getItem('voiceSpeed'));
    return [1, 1.5, 2].includes(v) ? v : 1;
  } catch {
    return 1;
  }
}

/** Zustand der Oberfläche. Nachrichten des offenen Chats chronologisch in msgs. */
const S = {
  app: null,
  profile: null,
  chats: [],
  filter: 'all',
  query: '',
  open: null,
  msgs: [],
  hasMore: false,
  loadingMore: false,
  replyTo: null,
  // Im Browser überstehen Entwürfe das Neuladen (src/web/api.js), am Computer bleiben sie im Speicher.
  drafts: api.drafts?.() ?? new Map(),
  focused: document.hasFocus(),
  unreadSeen: null,
  avatars: new Map(),
  media: new Map(),
  audio: null,
  /** Hier aus der Tondatei nachgerechnete Wellenformen (Nachrichten-ID → Uint8Array). */
  waves: new Map(),
  voiceSpeed: storedVoiceSpeed(),
  layout: null,
  // Erweiterungen (media.js, actions.js, panels.js)
  editing: null,
  sending: new Map(),
  downloads: new Map(),
  blobs: new Map(),
  panel: null,
  /** Nachricht der Nachrichteninfo (Leiste rechts, actions.js). */
  infoMessage: null,
  chatSearch: { query: '', hits: [] },
  sideMode: 'chats',
  searchHits: [],
  stories: null,
  /** Abschnitt „Stummgeschaltet“ in der Statusliste aufgeklappt (Standard: zu). */
  mutedStoriesOpen: false,
  contacts: null,
  contactQuery: '',
  quality: 'medium',
  recording: null,
  lastTyping: 0,
  // Chat-Extras (extras.js): angepinnte und geplante Nachrichten des offenen Chats.
  pins: [],
  pinIndex: 0,
  canPin: false,
  scheduled: [],
  exactAlarms: true,
};

// ------------------------------------------------------------------ Hilfsfunktionen

function h(tag, props, ...children) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v == null || v === false) continue;
    if (k === 'class') el.className = v;
    else if (k === 'style') Object.assign(el.style, v);
    else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else el.setAttribute(k, v === true ? '' : v);
  }
  el.append(...childNodes(children));
  return el;
}

/** Kinder für h() und setChildren(): Listen werden flach, null/undefined/false fallen weg, der Rest wird Knoten bzw. Text. */
function childNodes(children) {
  return children.flat().filter((c) => c != null && c !== false).map((c) => (c instanceof Node ? c : document.createTextNode(String(c))));
}

/**
 * Wie el.replaceChildren(…), aber leere Plätze fallen weg wie in h(). replaceChildren, append & Co. machen aus null
 * den Text „null“ – so stand im Kopf des Gesprächs „null“ unter dem Namen, sobald sich der Chat änderte und der
 * Kontakt keinen Online-Status hatte.
 */
function setChildren(el, ...children) {
  el.replaceChildren(...childNodes(children));
}

function icon(name, cls = '') {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('class', `icon ${cls}`.trim());
  svg.setAttribute('aria-hidden', 'true');
  const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  path.setAttribute('d', ICONS[name]);
  svg.append(path);
  return svg;
}

function javaHash(s) {
  let hash = 0;
  for (let i = 0; i < s.length; i++) hash = (Math.imul(31, hash) + s.charCodeAt(i)) | 0;
  return hash;
}

function senderColor(key) {
  const palette = darkMode.matches ? NAMES_DARK : NAMES_LIGHT;
  return palette[(javaHash(key || '') & 0x7fffffff) % palette.length];
}

function initialsOf(name) {
  const n = (name || '').trim();
  if (!n || n.startsWith('~')) return null;
  const words = n.split(/\s+/).map((w) => [...w].find((c) => /[\p{L}\p{N}]/u.test(c))).filter(Boolean);
  if (!words.length) return null;
  return (words.length >= 2 ? words[0] + words[words.length - 1] : words[0]).toUpperCase();
}

function b64ToBlob(data, mime) {
  const bin = atob(data);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return new Blob([bytes], { type: mime });
}

function loadAvatar(id) {
  if (!id) return null;
  if (!S.avatars.has(id)) {
    const p = api.rpc('avatar', { avatarId: id }).then((r) => URL.createObjectURL(b64ToBlob(r.data, r.mime)));
    p.catch(() => S.avatars.delete(id));
    S.avatars.set(id, p);
  }
  return S.avatars.get(id);
}

function loadMedia(key, params) {
  if (!S.media.has(key)) {
    const p = api.rpc('media', params).then((r) => {
      const blob = b64ToBlob(r.data, r.mime);
      S.blobs.set(key, blob);
      return URL.createObjectURL(blob);
    });
    p.catch(() => S.media.delete(key));
    S.media.set(key, p);
  }
  return S.media.get(key);
}

/** Profilbild oder Initialen auf einer festen Farbe je Kontakt (wie in der App); group = 'broadcast' zeigt das Megafon. */
function avatar(avatarId, size, name, colorKey, group = false) {
  const el = h('div', { class: 'avatar', style: { width: `${size}px`, height: `${size}px`, fontSize: `${Math.round(size * 0.4)}px` } });
  const initials = group ? null : initialsOf(name);
  const pairs = darkMode.matches ? INITIALS_DARK : INITIALS_LIGHT;
  if (initials) {
    const [bg, fg] = pairs[(((javaHash(colorKey || name || '') % pairs.length) + pairs.length) % pairs.length)];
    el.style.background = bg;
    el.style.color = fg;
    el.textContent = initials;
  } else {
    el.style.background = darkMode.matches ? '#3b4a54' : '#dfe5e7';
    el.style.color = darkMode.matches ? '#aebac1' : '#ffffff';
    const i = icon(group === 'broadcast' ? 'broadcast' : group ? 'group' : 'person');
    i.style.width = i.style.height = `${Math.round(size * 0.6)}px`;
    el.append(i);
  }
  const p = loadAvatar(avatarId);
  p?.then((url) => {
    el.replaceChildren(h('img', { src: url, alt: '' }));
    el.style.background = 'transparent';
  }).catch(() => {});
  return el;
}

// Formate der Systemsprache; auf Deutsch wie bisher „09:41“ und „02.10.26“, auf Englisch z. B. „9:41 AM“.
const fmtTime = new Intl.DateTimeFormat(LOCALE, { timeStyle: 'short' });
const fmtWeekday = new Intl.DateTimeFormat(LOCALE, { weekday: 'long' });
const fmtShort = new Intl.DateTimeFormat(LOCALE, { dateStyle: 'short' });
const fmtDayMonth = new Intl.DateTimeFormat(LOCALE, { day: 'numeric', month: 'long' });
const fmtFull = new Intl.DateTimeFormat(LOCALE, { day: 'numeric', month: 'long', year: 'numeric' });
const fmtMegabytes = new Intl.NumberFormat(LOCALE, { minimumFractionDigits: 1, maximumFractionDigits: 1, useGrouping: false });

const sameDay = (a, b) => new Date(a).toDateString() === new Date(b).toDateString();
const isYesterday = (time) => sameDay(time, Date.now() - 86400000);
const recent = (time) => Date.now() - time < 6 * 86400000;

function chatTime(time) {
  if (!time) return '';
  if (sameDay(time, Date.now())) return fmtTime.format(time);
  if (isYesterday(time)) return t('yesterday');
  if (recent(time)) return fmtWeekday.format(time);
  return fmtShort.format(time);
}

function dayHeader(time) {
  if (sameDay(time, Date.now())) return t('today');
  if (isYesterday(time)) return t('yesterday');
  if (recent(time)) return fmtWeekday.format(time);
  if (new Date(time).getFullYear() === new Date().getFullYear()) return fmtDayMonth.format(time);
  return fmtFull.format(time);
}

function duration(ms) {
  const s = Math.max(0, Math.round((ms || 0) / 1000));
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
}

function bytes(n) {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${Math.round(n / 1024)} KB`;
  return `${fmtMegabytes.format(n / 1024 / 1024)} MB`;
}

const EMOJI_SEGMENT =
  /^(?:[0-9#*]️?⃣|\p{Regional_Indicator}{2}|(?:\p{Emoji_Presentation}|\p{Extended_Pictographic}️)(?:\p{Emoji_Modifier}|️|[\u{E0020}-\u{E007F}]|‍(?:\p{Emoji_Presentation}|\p{Extended_Pictographic})️?)*)$/u;
const graphemes = new Intl.Segmenter(LOCALE, { granularity: 'grapheme' });

/** Wie EmojiOnly.kt: 1–3 Emojis (und Leerzeichen) → Anzahl, sonst 0. */
function emojiCount(text) {
  const t = (text || '').trim();
  if (!t || t.length > 80) return 0;
  let n = 0;
  for (const { segment } of graphemes.segment(t)) {
    if (/^\s+$/u.test(segment)) continue;
    if (!EMOJI_SEGMENT.test(segment) || ++n > 3) return 0;
  }
  return n;
}

/**
 * Fehlertext für die Anzeige. Electron stellt Fehlern aus dem Hauptprozess „Error invoking
 * remote method 'rpc': Error: “ voran; die eigentliche Meldung (dort schon übersetzt) steht dahinter.
 */
function errorText(e) {
  return String(e?.message ?? e).replace(/^Error invoking remote method '[^']*': (?:\w*Error: )?/, '');
}

/**
 * Kann die App auf dem Handy das (Funktionsstufe, phonecompat.js)? Solange die Stufe unbekannt ist:
 * ja. Gesperrte Knöpfe sagen im Tooltip, dass die App auf dem Handy dafür zu alt ist.
 */
function canUse(feature) {
  // Im Browser kann der Browser selbst etwas nicht (etwa Anrufe ohne WebCodecs) – dann gesperrt wie bei alter App.
  if (S.app?.unsupported?.includes(feature)) return false;
  return MeshPhoneCompat.supports(S.app?.phoneApi ?? null, feature);
}

function lockTitle(feature, title) {
  if (S.app?.unsupported?.includes(feature)) return `${title} – ${t('web_unsupported')}`;
  return canUse(feature) ? title : `${title} – ${t('needs_update')}`;
}

/** Wohin Dialoge und Vollbildansichten kommen. */
function overlayRoot() {
  return document.body;
}

/** Name des Absenders für Anzeigen außerhalb der Blase. */
function senderOf(m) {
  return m.outgoing ? t('you') : m.sender || '';
}

/** Nachricht in die Mitte holen und kurz aufleuchten lassen. */
function scrollToMessage(id) {
  const el = document.querySelector(`.msg[data-id="${CSS.escape(id)}"], .msg[data-ids~="${CSS.escape(id)}"]`);
  if (!el) return;
  el.scrollIntoView({ block: 'center', behavior: 'smooth' });
  el.classList.remove('flash');
  void el.offsetWidth;
  el.classList.add('flash');
}

function toast(text) {
  const el = document.getElementById('toast');
  el.textContent = text;
  el.hidden = false;
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => {
    el.hidden = true;
  }, 3500);
}

function closeFloating() {
  document.querySelectorAll('.popover, .menu, .emoji-panel').forEach((el) => el.remove());
  document.querySelectorAll('.msg.menu-open').forEach((el) => el.classList.remove('menu-open'));
}

function placeNear(el, anchor, above = true) {
  document.body.append(el);
  const a = anchor.getBoundingClientRect();
  const r = el.getBoundingClientRect();
  let left = Math.min(Math.max(8, a.left + a.width / 2 - r.width / 2), window.innerWidth - r.width - 8);
  let top = above ? a.top - r.height - 8 : a.bottom + 6;
  if (top < 8) top = a.bottom + 6;
  if (top + r.height > window.innerHeight - 8) top = Math.max(8, a.top - r.height - 8);
  el.style.left = `${left}px`;
  el.style.top = `${top}px`;
}

/** Rückfrage mit Abbrechen und [confirm]; ohne [text] nur die Überschrift. [onCancel] auch bei Klick daneben. */
function dialog({ title, text, confirm, danger, onConfirm, onCancel }) {
  const cancel = () => {
    overlay.remove();
    onCancel?.();
  };
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && cancel() },
    h(
      'div',
      { class: 'dialog', role: 'dialog' },
      h('h3', {}, title),
      text ? h('p', {}, text) : null,
      h(
        'div',
        { class: 'buttons' },
        h('button', { onclick: cancel }, t('cancel')),
        h('button', { class: danger ? 'danger' : '', onclick: () => { overlay.remove(); onConfirm(); } }, confirm),
      ),
    ),
  );
  document.body.append(overlay);
  return overlay;
}

// ------------------------------------------------------------------ Kopplung

function renderPairing() {
  S.layout = 'pair';
  const st = S.app;
  const minutes = Math.max(1, Math.round((st.pairing.expires - Date.now()) / 60000));
  const root = document.getElementById('root');
  root.replaceChildren(
    h(
      'div',
      { class: 'pair' },
      h(
        'div',
        { class: 'pair-card' },
        h(
          'div',
          {},
          h('div', { class: 'pair-brand' }, h('img', { src: LOGO, alt: '' }), 'MeshUp'),
          h('h1', {}, t(st.web ? 'web_pair_title' : 'pair_title')),
          h(
            'ol',
            {},
            h('li', {}, h('span', {}, parts('pair_step_open', { app: h('b', {}, 'MeshUp') }))),
            h(
              'li',
              {},
              h('span', {}, parts('pair_step_menu', { menu: h('span', { class: 'kbd' }, t('menu'), icon('more')), linked: h('b', {}, t('linked_devices')) })),
            ),
            h('li', {}, h('span', {}, parts('pair_step_scan', { add: h('b', {}, t('link_device')) }))),
          ),
          st.web ? webPairNotes(st) : h('div', { class: 'pair-note' }, icon('lock'), h('span', {}, t('pair_note'))),
        ),
        h(
          'div',
          { class: 'qr-box' },
          h('div', { class: 'qr' }, h('img', { src: st.pairing.qr, alt: t('qr_alt') }), h('img', { class: 'logo', src: LOGO, alt: '' })),
          h('div', { class: 'qr-meta' }, t('code_expires', { count: minutes })),
          h('button', { class: 'link-btn', onclick: () => api.refreshPairing().then(onState) }, t('new_code')),
          st.web ? relayState(st) : h('div', { class: 'addresses', title: t('addresses_title') }, st.pairing.addresses.join(' · ') || t('no_network')),
          st.otherPhone ? h('div', { class: 'pair-other' }, icon('phone'), h('span', {}, t('pair_other_trying', { name: st.otherPhone.name || t('unknown_phone') }))) : null,
        ),
      ),
    ),
  );
}

/**
 * MeshUp im Browser: Das Handy verbindet sich über den Mesh-Node statt im lokalen Netz; der Code kommt von der
 * Seite (Hinweis für fremde Computer); das Handy braucht dafür eine aktuelle App.
 */
function webPairNotes(st) {
  return h(
    'div',
    { class: 'pair-web' },
    h('div', { class: 'pair-note' }, icon('lock'), h('span', {}, t('web_pair_note', { node: st.relay?.label || '' }))),
    h('div', { class: 'pair-note' }, icon('phone'), h('span', {}, t('web_pair_requires'), ' ', h('button', { class: 'link-btn', onclick: () => api.openExternal(st.updateUrl) }, t('outdated_download')))),
    h('div', { class: 'pair-note' }, icon('info'), h('span', {}, t('web_origin_note', { origin: st.origin || '' }))),
  );
}

/** Unter dem QR-Code im Browser: über welchen Mesh-Node – und ob er gerade erreichbar ist. */
function relayState(st) {
  const online = st.relay?.state === 'online';
  return h('div', { class: `relay-state${online ? '' : ' offline'}`, title: st.relay?.url || '' }, t(online ? 'web_relay_online' : 'web_relay_offline', { node: st.relay?.label || '' }));
}

// ------------------------------------------------------------------ Hauptansicht

function renderMain() {
  if (S.layout !== 'main') {
    S.layout = 'main';
    document.getElementById('root').replaceChildren(
      h(
        'div',
        { class: 'app' },
        h('aside', { class: 'sidebar', id: 'sidebar' }),
        h('main', { class: 'conversation', id: 'conversation' }),
      ),
    );
  }
  renderSidebar();
  renderConversation();
}

function renderSidebar() {
  const side = document.getElementById('sidebar');
  if (!side) return;
  if (S.sideMode === 'contacts') return side.replaceChildren(...contactsSidebar());
  if (S.sideMode === 'status') return side.replaceChildren(...statusSidebar());
  if (S.sideMode === 'starred') return side.replaceChildren(...starredSidebar());
  const st = S.app;
  const me = S.profile;
  const head = h(
    'div',
    { class: 'side-head' },
    avatar(me?.avatarId, 40, me?.name || st.phone?.name, me?.key),
    h('h2', {}, t('chats')),
    h('button', { class: 'icon-btn', title: lockTitle('status', t('status')), disabled: !st.connected || !canUse('status'), onclick: () => showStatus() }, icon('status')),
    h('button', { class: 'icon-btn', title: lockTitle('contacts', t('new_chat')), disabled: !st.connected || !canUse('contacts'), onclick: () => showContacts() }, icon('chatAdd')),
    h('button', { class: 'icon-btn', title: t('menu'), onclick: (e) => { e.stopPropagation(); openMainMenu(e.currentTarget); } }, icon('more')),
  );
  const banner = linkBanner(st);
  const search = h(
    'label',
    { class: 'search' },
    icon('search'),
    h('input', {
      id: 'search',
      type: 'search',
      placeholder: t('search'),
      value: S.query,
      oninput: (e) => {
        S.query = e.target.value;
        searchMessages();
        renderChatList();
      },
    }),
  );
  const filters = h(
    'div',
    { class: 'filters' },
    [['all', t('filter_all')], ['unread', t('filter_unread')], ['favorites', t('filter_favorites')], ['groups', t('filter_groups')]].map(([key, label]) =>
      h('button', { class: S.filter === key ? 'on' : '', onclick: () => { S.filter = key; renderSidebar(); } }, label),
    ),
  );
  side.replaceChildren(...[head, banner, outdatedBanner(st), otherPhoneNote(st), search, filters, h('div', { class: 'chat-list', id: 'chat-list' })].filter(Boolean));
  renderChatList();
  return undefined;
}

/**
 * Hinweis, solange das Handy nicht verbunden ist – ehrlich: Wartet der Computer, schläft das Handy
 * (keine Lebenszeichen mehr) oder ist die Verbindung abgerissen? Dazu, ob es geweckt wurde.
 */
function linkBanner(st) {
  if (st.connected) return null;
  const state = st.link?.state || 'waiting';
  const name = st.phone?.name;
  let title = t('waiting_for', { phone: name || t('your_phone') });
  let hint = t(st.web ? 'web_offline_hint' : 'offline_hint');
  if (state === 'node') {
    // Nur im Browser: Der Mesh-Node selbst ist nicht erreichbar.
    title = t('web_node_title', { node: st.relay?.label || '' });
    hint = t('web_node_hint');
  } else if (state === 'sleeping') {
    title = t('link_sleeping', { phone: name || t('your_phone_start') });
    hint = t('link_sleeping_hint');
  } else if (state === 'lost') {
    title = t('link_lost', { phone: name || t('your_phone') });
    hint = t('link_lost_hint');
  }
  const wake = st.link?.wake;
  const woke = wake && Date.now() - wake.at < 5 * 60000 ? h('span', { class: 'wake-note' }, wake.ok ? t('wake_sent') : t('wake_failed')) : null;
  const wakeBtn = st.canWake
    ? h('button', { class: 'link-btn', onclick: (e) => { e.currentTarget.disabled = true; api.wakePhone().then(onState).catch(() => {}); } }, t('wake_now'))
    : null;
  return h('div', { class: `offline ${state}` }, h('div', { class: 'spinner' }), h('div', {}, h('strong', {}, title), h('span', {}, hint), woke, wakeBtn));
}

/** MeshUp auf dem Handy ist zu alt für Funktionen dieses Computers: Hinweis mit Link zur Nightly. */
function outdatedBanner(st) {
  if (!st.connected || !st.outdated) return null;
  return h(
    'div',
    { class: 'phone-banner' },
    h('div', { class: 'pb-icon' }, icon('phone')),
    h(
      'div',
      { class: 'pb-text' },
      h('strong', {}, t('outdated_title')),
      h('span', {}, st.phoneVersion ? t('outdated_version', { version: st.phoneVersion }) : t('outdated_text')),
      h('button', { class: 'link-btn', title: st.updateUrl, onclick: () => api.openExternal(st.updateUrl) }, t('outdated_download')),
    ),
  );
}

/** Ein anderes Handy versucht sich zu verbinden (abgewiesen) – dezent, mit „Neu koppeln“. */
function otherPhoneNote(st) {
  if (!st.otherPhone) return null;
  return h(
    'div',
    { class: 'other-phone' },
    h('span', {}, t('other_phone', { name: st.otherPhone.name || t('unknown_phone') })),
    h('button', { class: 'link-btn', onclick: () => openRelinkDialog() }, t('relink')),
  );
}

/** QR-Code für ein anderes Handy; das bisherige bleibt gekoppelt, bis das neue gescannt hat. */
function openRelinkDialog() {
  closeFloating();
  document.querySelector('.overlay.relink')?.remove();
  const overlay = h(
    'div',
    { class: 'overlay relink', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog relink-dialog', role: 'dialog' },
      h('h3', {}, t('relink_title')),
      h('p', {}, t('relink_text', { phone: S.app.phone?.name || t('your_phone_start') })),
      h('div', { class: 'qr' }, h('img', { class: 'relink-qr', alt: t('qr_alt') }), h('img', { class: 'logo', src: LOGO, alt: '' })),
      h('div', { class: 'qr-meta relink-meta' }),
      h(
        'div',
        { class: 'buttons' },
        h('button', { onclick: () => api.refreshPairing().then(onState) }, t('new_code')),
        h('button', { onclick: () => overlay.remove() }, t('close')),
      ),
    ),
  );
  overlay.dataset.phone = S.app.phone?.key || '';
  document.body.append(overlay);
  refreshRelinkDialog();
}

/** Neuer Code bzw. neues Handy gekoppelt: Dialog nachziehen oder schließen. */
function refreshRelinkDialog() {
  const overlay = document.querySelector('.overlay.relink');
  if (!overlay) return;
  const st = S.app;
  if (!st?.paired) {
    overlay.remove();
    return;
  }
  if (overlay.dataset.phone !== (st.phone?.key || '')) {
    overlay.remove();
    toast(t('relinked', { phone: st.phone?.name || t('your_phone_start') }));
    return;
  }
  overlay.querySelector('.relink-qr').src = st.pairing.qr;
  overlay.querySelector('.relink-meta').textContent = t('code_expires', { count: Math.max(1, Math.round((st.pairing.expires - Date.now()) / 60000)) });
}

function openMainMenu(anchor) {
  closeFloating();
  const st = S.app;
  const phone = st.phone;
  const menu = h(
    'div',
    { class: 'menu' },
    h(
      'div',
      { class: 'menu-info' },
      h('div', {}, h('b', {}, phone?.name || t('phone')), ` · ${st.connected ? t('connected') : t('not_connected')}`),
      st.phoneVersion ? h('div', {}, t('phone_version', { version: st.phoneVersion })) : null,
      h('div', {}, t(st.web ? 'web_this_browser' : 'this_computer', { name: st.name })),
      st.web ? h('div', { class: 'web-origin' }, t('web_origin_short', { origin: st.origin || '', node: st.relay?.label || '' })) : null,
    ),
    st.connected ? h('button', { disabled: !canUse('contacts'), title: canUse('contacts') ? null : t('needs_update'), onclick: () => showContacts() }, t('new_chat')) : null,
    st.connected ? h('button', { disabled: !canUse('groups'), title: canUse('groups') ? null : t('needs_update'), onclick: () => newGroup() }, t('new_group')) : null,
    st.connected ? h('button', { disabled: !canUse('broadcast'), title: canUse('broadcast') ? null : t('needs_update'), onclick: () => newBroadcast() }, t('new_broadcast')) : null,
    st.connected ? h('button', { disabled: !canUse('status'), title: canUse('status') ? null : t('needs_update'), onclick: () => showStatus() }, t('status')) : null,
    st.connected ? h('button', { onclick: () => showStarred() }, t('starred_messages')) : null,
    h('button', { onclick: () => { closeFloating(); document.getElementById('search')?.focus(); } }, t('search_chats')),
    h('button', { onclick: () => openRelinkDialog() }, t('relink')),
    h(
      'button',
      {
        class: 'danger',
        onclick: () => {
          closeFloating();
          // Im Browser heißt es „Abmelden“ – und löscht alles, was dieser Browser gespeichert hat.
          dialog({
            title: t(st.web ? 'web_logout_title' : 'unlink_title'),
            text: t(st.web ? 'web_logout_text' : 'unlink_text'),
            confirm: t(st.web ? 'web_logout_confirm' : 'unlink_confirm'),
            danger: true,
            onConfirm: () => api.unlink(),
          });
        },
      },
      t(st.web ? 'web_logout' : 'unlink'),
    ),
  );
  placeNear(menu, anchor, false);
}

function visibleChats() {
  const q = S.query.trim().toLowerCase();
  return S.chats.filter((c) => {
    // Die Vorschau zählt auch ohne Markierungen („fett“ findet „*fett*“).
    if (q && !c.title.toLowerCase().includes(q) && !MeshTextFormat.matches(c.lastText || '', q)) return false;
    if (S.filter === 'unread') return c.unread > 0;
    if (S.filter === 'favorites') return c.favorite;
    if (S.filter === 'groups') return c.group;
    return true;
  });
}

function tickIcon(status) {
  switch (status) {
    case STATUS.PENDING:
      return icon('clock', 'tick');
    case STATUS.SENT:
      return icon('check', 'tick');
    case STATUS.DELIVERED:
      return icon('checks', 'tick');
    case STATUS.READ:
      return icon('checks', 'tick read');
    case STATUS.FAILED:
      return icon('error', 'tick failed');
    default:
      return null;
  }
}

function renderChatList() {
  const list = document.getElementById('chat-list');
  if (!list) return;
  const chats = visibleChats();
  const hits = searchHitsEl();
  if (!chats.length) {
    const text = S.chats.length ? t('no_chats_found') : S.app.connected ? t('no_chats_yet') : t('chats_when_connected');
    list.replaceChildren(...[hits ? null : h('div', { class: 'empty-list' }, text), hits].filter(Boolean));
    return;
  }
  list.replaceChildren(
    ...chats.map((c) => {
      const preview = c.typing
        ? h('span', { class: 'typing' }, c.recording ? t('recording_audio') : t('typing'))
        : [c.lastOutgoing && c.lastKind !== KIND.SYSTEM ? tickIcon(c.lastStatus) : null, h('span', {}, previewNodes(c.lastText, c.lastKind))];
      const av = h('div', { class: 'avatar-wrap' }, avatar(c.avatarId, 49, c.title, c.id, avatarKind(c)), c.online ? h('span', { class: 'online-dot', title: t('online') }) : null);
      return h(
        'div',
        { class: `chat-row${c.id === S.open ? ' active' : ''}${c.unread > 0 ? ' unread' : ''}`, onclick: () => openChat(c.id) },
        av,
        h(
          'div',
          { class: 'body' },
          h('div', { class: 'line' }, h('span', { class: 'title' }, c.title), h('span', { class: 'time' }, chatTime(c.lastTime))),
          h(
            'div',
            { class: 'line' },
            h('span', { class: 'preview' }, preview),
            c.groupCall ? h('span', { class: 'call-live', title: t('call_group_running') }, icon('call')) : null,
            c.muted ? icon('muted', 'muted-icon') : null,
            c.pinned ? icon('pin', 'muted-icon') : null,
            c.unread > 0 ? h('span', { class: 'badge' }, c.unread > 99 ? '99+' : String(c.unread)) : null,
          ),
        ),
      );
    }),
  );
  if (hits) list.append(hits);
}

function welcome() {
  return h(
    'div',
    { class: 'welcome' },
    h(
      'div',
      {},
      h('img', { src: LOGO, alt: '', style: { width: '96px', height: '96px' } }),
      h('h1', {}, t('welcome_title')),
      h('p', {}, t('welcome_text')),
      h('div', { class: 'lock' }, icon('lock'), t('welcome_lock')),
    ),
  );
}

function currentChat() {
  return S.chats.find((c) => c.id === S.open) || null;
}

/** Platzhalter fürs Profilbild eines Chats: Gruppe, Broadcast-Liste (Megafon) oder Person. */
function avatarKind(c) {
  return c?.broadcast ? 'broadcast' : !!c?.group;
}

/** Überschrift der Info-Leiste zum Chat. */
function infoTitle(c) {
  return c?.group ? t('group_info') : c?.broadcast ? t('broadcast_info') : t('contact_info');
}

/** Zeile unter dem Namen im Kopf: tippt bzw. nimmt auf, „Gruppe“ oder der Online-Status vom Handy – sonst leer, nie null. */
function chatSubtitle(chat) {
  if (chat?.typing) return chat.recording ? t('recording_audio') : t('typing');
  if (chat?.group) return t('group');
  return typeof chat?.status === 'string' ? chat.status : '';
}

/** Name und Zeile darunter im Kopf des Gesprächs (beim Öffnen und bei jeder neuen Chatliste). */
function convWhoNodes(chat) {
  const status = chatSubtitle(chat);
  return [h('div', { class: 'name' }, chat?.title || ''), status ? h('div', { class: `status${chat?.typing ? ' typing' : ''}` }, status) : null];
}

function renderConversation() {
  const conv = document.getElementById('conversation');
  if (!conv) return;
  const chat = currentChat();
  if (!S.open) {
    conv.replaceChildren(welcome());
    return;
  }
  const head = h(
    'div',
    { class: 'conv-head' },
    h('div', { class: 'conv-who', title: infoTitle(chat), onclick: () => openPanel('info') }, avatar(chat?.avatarId, 40, chat?.title, chat?.id, avatarKind(chat)), h('div', { class: 'who' }, convWhoNodes(chat))),
    h('div', { class: 'call-btns', id: 'call-btns' }, callButtons(chat)),
    h('button', { class: 'icon-btn', id: 'conv-search', title: lockTitle('search', t('search_in_chat')), disabled: !S.app.connected || !canUse('search'), onclick: () => openPanel('search') }, icon('search')),
    h('button', { class: 'icon-btn', id: 'conv-menu', title: lockTitle('manage', t('menu')), disabled: !S.app.connected || !canUse('manage'), onclick: (e) => { e.stopPropagation(); openChatMenu(e.currentTarget); } }, icon('more')),
  );
  // Laufender Gruppenanruf: Hinweis mit „Beitreten“ (call.js).
  const join = h('div', { id: 'call-join' }, ...[joinBanner(chat)].filter(Boolean));
  // Angepinnte Nachrichten (extras.js).
  const pinBar = h('div', { class: 'pin-bar', id: 'pin-bar', hidden: true });
  const messages = h('div', { class: 'messages', id: 'messages', onscroll: onMessagesScroll, onclick: onMessagesClick, oncontextmenu: onMessagesContextMenu });
  wireDayFloat(messages);
  const toBottom = h('button', { class: 'to-bottom', id: 'to-bottom', hidden: true, title: t('scroll_down'), onclick: () => scrollToBottom(true) }, icon('down'));
  // Schwebendes Datum beim Scrollen: oben über der Liste, nimmt keine Klicks an; der Bildschirmleser liest
  // stattdessen die Trenner im Verlauf.
  // Mit Leerzeichen hat die Pille schon vor dem ersten Datum ihre Höhe (Streifen in updateDayFloat).
  const dayFloat = h('div', { class: 'day-float', id: 'day-float', 'aria-hidden': 'true' }, h('span', {}, '\u00a0'));
  // „Nach unten“ hängt am unteren Rand der Liste – über Antwort- und Bearbeiten-Leiste, Sendekarte und
  // geplanten Nachrichten, wie hoch die auch werden, und verdeckt nie deren ✕.
  const list = h('div', { class: 'messages-wrap' }, messages, dayFloat, toBottom);
  // Geplante Nachrichten (extras.js): Hinweis über dem Eingabefeld.
  const schedBar = h('div', { class: 'sched-bar', id: 'sched-bar', hidden: true });
  conv.replaceChildren(head, join, pinBar, list, h('div', { class: 'sending-card', id: 'sending-card', hidden: true }), schedBar, composer());
  renderPinBar();
  renderScheduledBar();
  if (!conv.dataset.drop) {
    conv.dataset.drop = '1';
    wireDrop(conv);
  }
  renderMessages(true);
  renderComposer();
  renderSendingCard();
  renderPanel();
}

/** Rechtsklick auf eine Nachricht: dasselbe Menü wie über ⌄. */
function onMessagesContextMenu(e) {
  const row = e.target.closest('.msg');
  if (!row || e.target.closest('a, input, textarea')) return;
  const id = e.target.closest('[data-mid]')?.dataset.mid || row.dataset.id;
  const m = S.msgs.find((x) => x.id === id);
  if (!m) return;
  // Markierter Text: Kopieren wie gewohnt dem System überlassen.
  if (String(window.getSelection() || '').trim()) return;
  e.preventDefault();
  openMessageMenu(m, null, { x: e.clientX, y: e.clientY });
}

function updateConversationHead() {
  const conv = document.getElementById('conversation');
  const head = conv?.querySelector('.conv-head');
  if (!head) return;
  const who = head.querySelector('.who');
  if (who) setChildren(who, convWhoNodes(currentChat()));
  refreshCallHead();
}

// ------------------------------------------------------------------ Nachrichten

function onMessagesScroll(e) {
  const box = e.currentTarget;
  if (box.scrollTop < 160) loadMore();
  S.atBottom = box.scrollHeight - box.scrollTop - box.clientHeight < 120;
  const away = box.scrollHeight - box.scrollTop - box.clientHeight > 300;
  const btn = document.getElementById('to-bottom');
  if (btn) btn.hidden = !away;
  dayFloatScrolled(box);
}

// ------------------------------------------------------------------ Schwebendes Datum (dayfloat.js)

/**
 * Wie bei Element X: Beim Scrollen steht oben mittig der Tag der obersten sichtbaren Nachricht, gut eine Sekunde
 * nach dem Scrollen blendet er aus. Nur wenn der Nutzer scrollt (Mausrad, Tasten, Berührung, Bildlaufleiste) –
 * nicht beim Öffnen des Chats oder wenn unten Neues ankommt und die Liste mitläuft.
 */
const DF = { intentUntil: 0, dragging: false, active: false, timer: 0, frame: 0 };
const SCROLL_KEYS = new Set(['PageUp', 'PageDown', 'ArrowUp', 'ArrowDown', 'Home', 'End', ' ']);

function wireDayFloat(box) {
  DF.active = false;
  clearTimeout(DF.timer);
  const intent = () => {
    DF.intentUntil = Date.now() + MeshDayFloat.INTENT_MS;
  };
  box.addEventListener('wheel', intent, { passive: true });
  box.addEventListener('touchstart', intent, { passive: true });
  box.addEventListener('keydown', (e) => {
    if (SCROLL_KEYS.has(e.key)) intent();
  });
  // Bildlaufleiste: rechts neben dem Inhalt der Liste.
  box.addEventListener('pointerdown', (e) => {
    if (e.target === box && e.offsetX >= box.clientWidth) {
      DF.dragging = true;
      intent();
    }
  });
}

window.addEventListener(
  'pointerup',
  () => {
    if (!DF.dragging) return;
    DF.dragging = false;
    if (DF.active) hideDayFloatLater();
  },
  true,
);

function dayFloatScrolled(box) {
  if (!DF.active && !DF.dragging && Date.now() > DF.intentUntil) return;
  DF.active = true;
  hideDayFloatLater();
  if (!DF.frame) {
    DF.frame = requestAnimationFrame(() => {
      DF.frame = 0;
      updateDayFloat(box);
    });
  }
}

function hideDayFloatLater() {
  clearTimeout(DF.timer);
  DF.timer = setTimeout(() => {
    // Bildlaufleiste noch gehalten: stehen lassen, bis sie losgelassen wird.
    if (DF.dragging) return;
    DF.active = false;
    document.getElementById('day-float')?.classList.remove('show', 'fast');
  }, MeshDayFloat.LINGER_MS);
}

function updateDayFloat(box) {
  const pill = document.getElementById('day-float');
  if (!pill || !DF.active || !box.isConnected) return;
  const top = box.getBoundingClientRect().top;
  const viewport = box.clientHeight;
  const items = [];
  for (const el of box.children) {
    const r = el.getBoundingClientRect();
    if (r.top - top >= viewport) break;
    if (r.bottom <= top) continue;
    const time = el.dataset.time ? Number(el.dataset.time) : null;
    items.push({ top: r.top - top, height: r.height, time, separator: el.classList.contains('day') });
  }
  // Streifen unter dem oberen Rand: die Pille samt etwas Luft.
  const band = pill.firstChild.getBoundingClientRect().bottom - top + 4;
  const time = MeshDayFloat.pick(items, viewport, band);
  if (time != null) {
    pill.firstChild.textContent = dayHeader(time);
    // Mittig über dem Inhalt, nicht über Inhalt samt Bildlaufleiste.
    pill.style.right = `${box.offsetWidth - box.clientWidth}px`;
  }
  pill.classList.toggle('show', time != null);
  // Weicht sie einem Trenner, schnell – sonst liegen kurz zwei Daten übereinander.
  pill.classList.toggle('fast', time == null);
}

function onMessagesClick(e) {
  const a = e.target.closest('a[data-url]');
  if (a) {
    e.preventDefault();
    api.openExternal(a.dataset.url);
    return;
  }
  // Uhr bzw. Häkchen an einer noch nicht zugestellten Nachricht: warum (Nachrichteninfo rechts).
  const pending = e.target.closest('[data-pending]');
  const m = pending && S.msgs.find((x) => x.id === pending.closest('.msg')?.dataset.id);
  if (m) {
    e.stopPropagation();
    openMessageInfo(m);
  }
}

function scrollToBottom(smooth = false) {
  const box = document.getElementById('messages');
  if (box) box.scrollTo({ top: box.scrollHeight, behavior: smooth ? 'smooth' : 'auto' });
}

/**
 * Nachrichtentext wie in der App formatiert (*fett*, _kursiv_, ~durchgestrichen~, ```Monospace```, `Code`, Zitat und
 * Listen – textformat.js), Links anklickbar, auch in formatierten Stellen. Nur DOM-Knoten, nie innerHTML.
 */
function textWithLinks(text) {
  return MeshTextFormat.render(text || '', { links: MeshLinks.findLinks });
}

/** Formatiert wird wie in der App nur Text und Bildunterschriften – keine Dateinamen, Systemtexte o. Ä. */
function formatsKind(kind) {
  return kind === KIND.TEXT || kind === KIND.IMAGE;
}

/** Vorschau in einer Zeile (Chatliste, Zitat, angepinnt): formatiert ohne Markierungen, ohne Links und Blöcke. */
function previewNodes(text, kind) {
  return formatsKind(kind) ? MeshTextFormat.render(text || '', { compact: true }) : [text || ''];
}

/** Mehrzeilig außerhalb der Blase (gemerkt, geplant): formatiert samt Zitat und Listen, ohne Links. */
function formattedNodes(text, kind = KIND.TEXT) {
  return formatsKind(kind) ? MeshTextFormat.render(text || '') : [text || ''];
}

/** Benachrichtigungen und Suchtreffer: Text ohne Markierungen (nur bei Text und Bildunterschriften). */
function plainPreview(text, kind) {
  return formatsKind(kind) ? MeshTextFormat.plain(text || '') : text || '';
}

/** Kopie einer eigenen Rundnachricht im Einzelchat: kleines Megafon wie in der App. */
function broadcastMark(m) {
  return m.broadcast && !m.deleted ? h('span', { class: 'star', title: t('sent_via_broadcast') }, icon('broadcast')) : null;
}

function metaEl(m, onImage = false) {
  const edited = m.edited && !m.deleted ? `${t('edited')} ` : '';
  const star = m.starred && !m.deleted ? h('span', { class: 'star', title: t('starred') }, icon('star')) : null;
  return h('span', { class: `meta${onImage ? ' on-image' : ''}` }, star, broadcastMark(m), edited + fmtTime.format(m.time), m.outgoing && !m.deleted ? statusTick(m) : null);
}

/** Häkchen bzw. Uhr; noch nicht zugestellt (Uhr oder ein Häkchen) erklärt ein Klick, warum (Nachrichteninfo). */
function statusTick(m) {
  if (m.status !== STATUS.PENDING && m.status !== STATUS.SENT) return tickIcon(m.status);
  return h('span', { class: 'tick-hint', 'data-pending': '1', title: t('pending_hint') }, tickIcon(m.status));
}

/** Zitat; thumb (quoteThumb) zeigt rechts ein kleines Vorschaubild wie in der App. */
function quoteEl(reply, thumb = null) {
  // Text und Bildunterschriften formatiert wie in der Blase (reply.kind vom Handy bzw. der zitierten Nachricht).
  const main = [h('div', { class: 'q-name' }, reply.sender || ''), h('div', { class: 'q-text' }, previewNodes(reply.text, reply.kind))];
  if (!thumb) return h('div', { class: 'quote' }, main);
  return h('div', { class: 'quote with-thumb' }, h('div', { class: 'q-main' }, main), thumb);
}

/** Vorschaubild für ein Zitat, wenn die zitierte Nachricht ein Foto oder Video ist (sonst null). */
function quoteThumb(m) {
  if (!m || m.deleted) return null;
  const video = m.kind === KIND.FILE && isVideoFile(m);
  if (!video && !(m.kind === KIND.IMAGE && m.image)) return null;
  const img = h('img', { alt: '' });
  const el = h('div', { class: `q-thumb${video ? ' video' : ''}` }, img, video ? icon('play') : null);
  if (video && !m.file?.thumb) return el;
  (video ? loadMedia(`${m.id}#thumb`, { message: m.id, thumb: true }) : loadMedia(m.id, { message: m.id }))
    .then((url) => {
      img.src = url;
    })
    .catch(() => {});
  return el;
}

/**
 * Zitat in einer Antwort auf einen Status. Wie in der App öffnet ein Klick den Status (storyId vom Handy, ältere
 * Handys schicken es nicht – dann bleibt das Zitat, wie es war); ist er weg, steht „nicht mehr verfügbar“ da.
 */
function storyQuoteEl(m) {
  const q = quoteEl({ sender: t('status'), text: m.storyGone ? t('status_unavailable') : t('status_reply') });
  if (m.storyGone) q.classList.add('gone');
  if (m.storyId) {
    q.classList.add('clickable');
    q.title = t('view_status');
    q.onclick = (e) => {
      e.stopPropagation();
      openQuotedStory(m.storyId);
    };
  }
  return q;
}

function senderEl(m) {
  return h('div', { class: 'sender', style: { color: senderColor(m.senderKey) } }, m.sender);
}

function imageEl(m) {
  const w = m.image?.w || 0;
  const hgt = m.image?.h || 0;
  const ratio = w > 0 && hgt > 0 ? Math.min(1.9, Math.max(0.6, w / hgt)) : 1;
  const img = h('img', { alt: t('photo') });
  const box = h('div', { class: 'image', style: { width: '330px', maxWidth: '100%', aspectRatio: String(ratio) } }, img);
  loadMedia(m.id, { message: m.id })
    .then((url) => {
      img.src = url;
      box.onclick = () => openViewer(m.id);
    })
    .catch(() => box.replaceChildren(h('div', { class: 'compose-hint', style: { padding: '40px 12px' } }, t('photo_unavailable'))));
  return box;
}

// ------------------------------------------------------------------ Sprachnachrichten

const VW = MeshVoiceWave;
const VOICE_BARS_SHOWN = 46;
const VOICE_SPEEDS = [1, 1.5, 2];
const WAVE_STORE = 'voicewave:';
/** So lange auf eine Wellenform vom Handy warten, bevor wir selbst rechnen (neue Apps rechnen dort nach). */
const WAVE_ANALYSIS_DELAY_MS = 1500;
const fmtSpeed = new Intl.NumberFormat(LOCALE, { maximumFractionDigits: 1 });
const waveJobs = { queue: [], running: 0, pending: new Set(), failed: new Set() };

/** Hier aus der Tondatei nachgerechnete Wellenform (Speicher, dann localStorage) oder null. */
function cachedWave(id) {
  if (S.waves.has(id)) return S.waves.get(id);
  let wave = null;
  try {
    wave = VW.fromBase64(localStorage.getItem(WAVE_STORE + id));
  } catch {
    wave = null;
  }
  if (wave && !VW.needsAnalysis(wave)) {
    S.waves.set(id, wave);
    return wave;
  }
  return null;
}

/**
 * Wellenform einer Sprachnachricht: vom Handy, wenn brauchbar; sonst (ältere App, altes Format, fehlend)
 * hier aus der Tondatei nachgerechnet und gemerkt – bis dahin die alte umgerechnet bzw. flach.
 */
function voiceWaveform(m) {
  const fromPhone = VW.fromBase64(m.voice?.waveform);
  if (!VW.needsAnalysis(fromPhone)) return fromPhone;
  const known = cachedWave(m.id);
  if (known) return known;
  scheduleWaveAnalysis(m.id);
  return fromPhone;
}

function scheduleWaveAnalysis(id) {
  if (waveJobs.pending.has(id) || waveJobs.failed.has(id)) return;
  waveJobs.pending.add(id);
  setTimeout(() => {
    // Hat das Handy inzwischen eine geliefert, ist nichts zu tun.
    const m = S.msgs.find((x) => x.id === id);
    if (!m || !VW.needsAnalysis(VW.fromBase64(m.voice?.waveform))) {
      waveJobs.pending.delete(id);
      return;
    }
    waveJobs.queue.push(id);
    runWaveJobs();
  }, WAVE_ANALYSIS_DELAY_MS);
}

async function runWaveJobs() {
  while (waveJobs.running < 2 && waveJobs.queue.length) {
    const id = waveJobs.queue.shift();
    waveJobs.running++;
    analyzeVoice(id)
      .catch(() => waveJobs.failed.add(id))
      .finally(() => {
        waveJobs.running--;
        waveJobs.pending.delete(id);
        runWaveJobs();
      });
  }
}

async function analyzeVoice(id) {
  await loadMedia(id, { message: id });
  const blob = S.blobs.get(id);
  const wave = blob ? await VW.analyzeAudio(await blob.arrayBuffer()) : null;
  if (!wave) {
    waveJobs.failed.add(id);
    return;
  }
  S.waves.set(id, wave);
  try {
    localStorage.setItem(WAVE_STORE + id, VW.toBase64(wave));
  } catch {
    // voll oder gesperrt – dann nur für diese Sitzung
  }
  for (const el of document.querySelectorAll(`.voice[data-voice-id="${CSS.escape(id)}"]`)) {
    const levels = VW.forDisplay(wave);
    for (const bars of el.querySelectorAll('.wave-bars')) bars.replaceChildren(...waveBarEls(levels));
  }
}

function waveBarEls(levels) {
  return Array.from(VW.resample(levels, VOICE_BARS_SHOWN), (v) => h('i', { style: { height: `${Math.round(v * 1000) / 10}%` } }));
}

const speedLabel = (speed) => `${fmtSpeed.format(speed)}×`;

/**
 * Sprachnachricht wie in der App: runder Abspielknopf, Wellenform mit gespieltem Teil in der
 * Akzentfarbe (fließend, je Bild), Klicken oder Ziehen spult, Geschwindigkeit während der Wiedergabe.
 */
function voiceEl(m) {
  const levels = VW.forDisplay(voiceWaveform(m));
  const wave = h(
    'div',
    { class: 'wave', role: 'slider', tabindex: '0', 'aria-label': t('voice_seek'), 'aria-valuemin': '0', 'aria-valuemax': '100', 'aria-valuenow': '0' },
    h('div', { class: 'wave-bars' }, waveBarEls(levels)),
    h('div', { class: 'wave-bars fill' }, waveBarEls(levels)),
    h('span', { class: 'knob' }),
  );
  // Funkspruch (Funkgerät am Handy): wie eine Sprachnachricht, mit Kennzeichen.
  const radio = m.voice?.radio ? h('span', { class: 'radio-badge' }, t('radio_message')) : null;
  // Lange Sprachnachricht (als Datei), die das Handy noch lädt: Antippen stößt das Laden dort an.
  const loading = m.voice?.ready === false;
  const btn = h('button', { class: 'play', title: loading ? t('voice_loading_phone') : t('play') }, icon(loading ? 'download' : 'play'));
  const speed = h('button', { class: 'speed', title: t('playback_speed') }, speedLabel(S.voiceSpeed));
  const unplayed = !m.outgoing && m.voice && m.voice.played === false;
  const el = h(
    'div',
    { class: `voice${unplayed ? ' unplayed' : ''}`, 'data-voice-id': m.id, 'data-ms': String(m.voice?.ms || 0) },
    btn,
    h('div', { class: 'v-main' }, wave, h('div', { class: 'v-foot' }, h('span', { class: 'dur' }, duration(m.voice?.ms) + (loading ? ` · ${t('voice_loading_phone')}` : '')), radio, speed)),
  );
  btn.onclick = () => toggleVoice(m);
  speed.onclick = (e) => {
    e.stopPropagation();
    cycleVoiceSpeed();
  };
  wireVoiceSeek(wave, m);
  syncVoiceEl(el);
  return el;
}

/** Audio-Element der Nachricht; es spielt immer nur eine. */
async function voiceAudio(m) {
  if (S.audio?.id === m.id) return S.audio.el;
  S.audio?.el.pause();
  const url = await loadMedia(m.id, { message: m.id });
  const a = new Audio(url);
  a.preservesPitch = true;
  a.playbackRate = S.voiceSpeed;
  S.audio = { id: m.id, el: a, ms: m.voice?.ms || 0 };
  a.onplay = () => {
    // Nie zwei Tonquellen zugleich: Videos mit Ton und Musik halten an (video.js, music.js).
    pauseVideos();
    pauseMusic();
    markVoicePlayed(m.id);
    syncAllVoice();
    startVoiceLoop();
  };
  a.onpause = () => syncAllVoice();
  a.onended = () => {
    if (S.audio?.el === a) S.audio = null;
    syncAllVoice();
  };
  return a;
}

/**
 * Hier abgespielt: Das Handy markiert die Sprachnachricht als gehört wie beim Abspielen in der App,
 * der Absender erfährt es (ältere Apps kennen „played“ nicht – dann bleibt es beim Punkt). Der Punkt
 * verschwindet sofort.
 */
function markVoicePlayed(id) {
  const m = S.msgs.find((x) => x.id === id);
  if (!m || m.outgoing || m.voice?.played !== false) return;
  m.voice = { ...m.voice, played: true };
  for (const el of document.querySelectorAll(`.voice[data-voice-id="${CSS.escape(id)}"]`)) el.classList.remove('unplayed');
  if (S.app.connected) api.rpc('played', { message: id }).catch(() => {});
}

async function toggleVoice(m) {
  try {
    const a = await voiceAudio(m);
    if (a.paused) {
      await a.play();
    } else {
      a.pause();
    }
  } catch (e) {
    toast(t('voice_failed', { error: errorText(e) }));
  }
}

/** Gesamtdauer in Sekunden – Chromium kennt sie bei manchen Dateien erst spät. */
function voiceSeconds(a, ms) {
  return Number.isFinite(a.duration) && a.duration > 0 ? a.duration : (ms || 0) / 1000;
}

async function seekVoice(m, p) {
  try {
    const a = await voiceAudio(m);
    const apply = () => {
      a.currentTime = p * voiceSeconds(a, m.voice?.ms);
      paintVoiceProgress();
    };
    if (a.readyState >= 1) apply();
    else a.addEventListener('loadedmetadata', apply, { once: true });
    if (a.paused) await a.play();
  } catch (e) {
    toast(t('voice_failed', { error: errorText(e) }));
  }
}

/** Klicken springt, Ziehen zeigt die Stelle sofort und spult beim Loslassen; Pfeiltasten ±5 s. */
function wireVoiceSeek(wave, m) {
  const fraction = (e) => {
    const r = wave.getBoundingClientRect();
    return Math.min(1, Math.max(0, (e.clientX - r.left) / (r.width || 1)));
  };
  wave.addEventListener('pointerdown', (e) => {
    if (e.button !== 0) return;
    e.preventDefault();
    const el = wave.closest('.voice');
    wave.setPointerCapture(e.pointerId);
    el.classList.add('dragging');
    setVoiceProgress(el, fraction(e));
    const move = (ev) => setVoiceProgress(el, fraction(ev));
    const end = (ev) => {
      wave.removeEventListener('pointermove', move);
      wave.removeEventListener('pointerup', end);
      wave.removeEventListener('pointercancel', end);
      el.classList.remove('dragging');
      if (ev.type === 'pointerup') seekVoice(m, fraction(ev));
      else syncVoiceEl(el);
    };
    wave.addEventListener('pointermove', move);
    wave.addEventListener('pointerup', end);
    wave.addEventListener('pointercancel', end);
  });
  wave.addEventListener('keydown', (e) => {
    if (e.key === ' ' || e.key === 'Enter') {
      e.preventDefault();
      toggleVoice(m);
    } else if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
      e.preventDefault();
      const a = S.audio?.id === m.id ? S.audio.el : null;
      const total = a ? voiceSeconds(a, m.voice?.ms) : (m.voice?.ms || 0) / 1000;
      const now = a ? a.currentTime : 0;
      if (total > 0) seekVoice(m, Math.min(1, Math.max(0, (now + (e.key === 'ArrowLeft' ? -5 : 5)) / total)));
    }
  });
}

function setVoiceProgress(el, p) {
  el.style.setProperty('--p', p.toFixed(4));
  el.querySelector('.wave')?.setAttribute('aria-valuenow', String(Math.round(p * 100)));
}

/** Zustand eines Elements aus S.audio: aktiv, spielt, Fortschritt, Zeit, Geschwindigkeit. */
function syncVoiceEl(el) {
  const s = S.audio;
  const active = !!s && s.id === el.dataset.voiceId;
  const playing = active && !s.el.paused;
  el.classList.toggle('active', active);
  el.classList.toggle('playing', playing);
  const btn = el.querySelector('.play');
  btn.replaceChildren(icon(playing ? 'pause' : 'play'));
  btn.title = t(playing ? 'pause' : 'play');
  el.querySelector('.speed').textContent = speedLabel(S.voiceSpeed);
  if (el.classList.contains('dragging')) return;
  const total = active ? voiceSeconds(s.el, s.ms) : 0;
  setVoiceProgress(el, active && total > 0 ? Math.min(1, s.el.currentTime / total) : 0);
  el.querySelector('.dur').textContent = duration(active && s.el.currentTime > 0 ? s.el.currentTime * 1000 : Number(el.dataset.ms));
}

function syncAllVoice() {
  for (const el of document.querySelectorAll('.voice[data-voice-id]')) syncVoiceEl(el);
}

/**
 * Wiedergabeposition für die Anzeige in Sekunden. Steht currentTime zwischen zwei Bildern still (die
 * Uhr des Audios springt unter Last in Stücken), wird mit der Geschwindigkeit weitergerechnet –
 * höchstens 0,25 s und nie zurück, außer beim Spulen.
 */
function voicePosition(s) {
  const a = s.el;
  const now = performance.now();
  if (a.paused || a.currentTime !== s.clockTime) {
    s.clockTime = a.currentTime;
    s.clockAt = now;
  }
  let shown = a.paused ? a.currentTime : Math.min(a.currentTime + 0.25, a.currentTime + ((now - s.clockAt) / 1000) * a.playbackRate);
  if (!a.paused && s.shown !== undefined && shown < s.shown && s.shown - shown < 0.3) shown = s.shown;
  s.shown = shown;
  return shown;
}

/** Fortschritt je Bild statt bei timeupdate (das kommt nur etwa viermal je Sekunde). */
function paintVoiceProgress() {
  const s = S.audio;
  if (!s) return;
  const position = voicePosition(s);
  const total = voiceSeconds(s.el, s.ms);
  for (const el of document.querySelectorAll(`.voice[data-voice-id="${CSS.escape(s.id)}"]`)) {
    if (el.classList.contains('dragging')) continue;
    setVoiceProgress(el, total > 0 ? Math.min(1, position / total) : 0);
    el.querySelector('.dur').textContent = duration(position * 1000);
  }
}

let voiceFrame = 0;
function startVoiceLoop() {
  if (voiceFrame) return;
  const step = () => {
    voiceFrame = 0;
    paintVoiceProgress();
    if (S.audio && !S.audio.el.paused) voiceFrame = requestAnimationFrame(step);
  };
  voiceFrame = requestAnimationFrame(step);
}

function cycleVoiceSpeed() {
  S.voiceSpeed = VOICE_SPEEDS[(VOICE_SPEEDS.indexOf(S.voiceSpeed) + 1) % VOICE_SPEEDS.length];
  if (S.audio) S.audio.el.playbackRate = S.voiceSpeed;
  try {
    localStorage.setItem('voiceSpeed', String(S.voiceSpeed));
  } catch {
    // nur für diese Sitzung
  }
  syncAllVoice();
}

const isVideoFile = (m) => /^video\//.test(m.file?.mime || '');

/** Wie weit eine eingehende Datei schon auf dem Handy ist (P2P), 0…1. */
function phoneProgress(f) {
  return f.chunks ? Math.min(1, (f.have || 0) / f.chunks) : 0;
}

function fileEl(m) {
  const f = m.file || {};
  const ext = (f.name || '').split('.').pop().slice(0, 4).toUpperCase() || t('file').toUpperCase();
  const pct = Math.round(phoneProgress(f) * 100);
  const state = f.complete ? '' : f.wanted ? t('phone_loading', { pct }) : t('not_on_phone');
  const btn = (name, title, fn) => h('button', { class: 'icon-btn small', title, onclick: (e) => { e.stopPropagation(); fn(); } }, icon(name));
  const actions = f.complete
    ? [btn('open', t('open'), () => openMessageFile(m)), btn('download', t('save_as'), () => saveMessageFile(m))]
    : f.wanted
      ? []
      : [btn('download', t('download_to_phone'), () => fetchToPhone(m))];
  return h(
    'div',
    { class: 'attachment', ondblclick: () => f.complete && openMessageFile(m) },
    h('div', { class: 'file-icon' }, ext),
    h(
      'div',
      { class: 'a-main' },
      h('div', { class: 'a-name', title: f.name || '' }, f.name || t('file')),
      h('div', { class: 'a-sub' }, [f.size ? bytes(f.size) : '', state].filter(Boolean).join(' · ')),
      !f.complete && f.wanted ? h('div', { class: 'dl-bar phone' }, h('i', { style: { width: `${pct}%` } })) : null,
      downloadBar({ message: m.id }),
    ),
    h('div', { class: 'a-actions' }, actions),
  );
}

/** Video in der Blase: Vorschaubild, Klick spielt dort ab (video.js). */
function videoEl(m) {
  return videoBox(m);
}

function locationEl(m) {
  const loc = m.location;
  const url = `https://www.openstreetmap.org/?mlat=${loc.lat}&mlon=${loc.lon}#map=16/${loc.lat}/${loc.lon}`;
  const map = h('a', { class: 'map', href: '#', 'data-url': url, title: t('open_in_osm') }, icon('place'));
  // Live-Standorte wandern – die Kachel hängt an der Position.
  const key = `${m.id}#map#${loc.lat.toFixed(4)},${loc.lon.toFixed(4)}`;
  loadMedia(key, { message: m.id, map: true, w: 640, h: 300 })
    .then((src) => {
      map.classList.add('has-image');
      map.replaceChildren(h('img', { src, alt: '' }), h('span', { class: `map-pin${loc.live ? ' live' : ''}` }, icon('place')), h('span', { class: 'map-attr' }, '© OpenStreetMap'));
    })
    .catch(() => {});
  const sub = loc.live
    ? t('updated_at', { time: fmtTime.format(loc.updated || m.time) })
    : `${loc.lat.toFixed(5)}, ${loc.lon.toFixed(5)}`;
  return h(
    'div',
    { class: 'location' },
    map,
    loc.live ? h('div', { class: 'live' }, h('span', { class: 'live-dot' }), t('live_location_until', { time: fmtTime.format(loc.until) })) : h('div', { class: 'loc-title' }, t('location')),
    h('div', { class: 'compose-hint left' }, sub),
  );
}

function linkCardEl(m) {
  const link = m.link;
  let host = '';
  try {
    host = new URL(link.url).hostname.replace(/^www\./, '');
  } catch {
    host = link.url;
  }
  const card = h(
    'a',
    { class: 'link-card', href: '#', 'data-url': link.url },
    h('div', { class: 'lc-body' }, link.title ? h('div', { class: 'lc-title' }, link.title) : null, link.description ? h('div', { class: 'lc-desc' }, link.description) : null, h('div', { class: 'lc-host' }, host)),
  );
  if (link.hasImage) {
    loadMedia(`${m.id}#link`, { message: m.id, link: true })
      .then((url) => card.prepend(h('img', { src: url, alt: '' })))
      .catch(() => {});
  }
  return card;
}

function reactionsEl(m) {
  if (!m.reactions?.length) return null;
  const total = m.reactions.reduce((n, r) => n + r.count, 0);
  const top = [...m.reactions].sort((a, b) => b.count - a.count).slice(0, 3);
  const el = h('div', { class: 'reactions', title: t('reactions') }, top.map((r) => r.emoji).join(''), total > 1 ? h('span', { class: 'count' }, String(total)) : null);
  el.onclick = (e) => {
    e.stopPropagation();
    openReactions(m, el);
  };
  return el;
}

function openReactions(m, anchor) {
  closeFloating();
  const mine = m.reactions?.find((r) => r.mine)?.emoji || null;
  const pop = h(
    'div',
    { class: 'popover' },
    QUICK.map((emoji) =>
      h(
        'button',
        {
          class: emoji === mine ? 'mine' : '',
          title: emoji === mine ? t('remove_reaction') : t('react'),
          onclick: () => {
            closeFloating();
            api.rpc('react', { message: m.id, emoji: emoji === mine ? null : emoji }).catch((e) => toast(errorText(e)));
          },
        },
        emoji,
      ),
    ),
  );
  anchor.closest('.msg')?.classList.add('menu-open');
  placeNear(pop, anchor, true);
}

/**
 * Nicht gesendet: rotes Ausrufezeichen neben der Blase wie bei WhatsApp; ein Klick bietet „Erneut
 * senden“ und „Löschen“ (actions.js). Beim Album gilt es für alle nicht gesendeten Teile.
 */
function failedEl(list) {
  const failed = list.filter((x) => x.outgoing && !x.deleted && x.status === STATUS.FAILED);
  if (!failed.length) return null;
  const btn = h('button', { class: 'failed-mark', title: t('not_sent'), 'aria-label': t('not_sent') }, icon('alert'));
  btn.onclick = (e) => {
    e.stopPropagation();
    openFailedMenu(failed, btn);
  };
  return btn;
}

function actionsEl(m) {
  if (m.kind === KIND.CALL || m.id.startsWith('pending-')) return h('div', { class: 'actions' });
  const more = h('button', { title: t('more_options') }, icon('down'));
  more.onclick = (e) => {
    e.stopPropagation();
    openMessageMenu(m, more);
  };
  if (m.deleted) return h('div', { class: 'actions' }, more);
  // In einer Broadcast-Liste sähe niemand eine Reaktion – reagiert wird im Einzelchat.
  const react = currentChat()?.broadcast ? null : h('button', { title: t('react') }, icon('emoji'));
  if (react) {
    react.onclick = (e) => {
      e.stopPropagation();
      openReactions(m, react);
    };
  }
  const reply = h('button', { title: t('reply') }, icon('reply'));
  reply.onclick = () => startReply(m);
  return h('div', { class: 'actions' }, (m.outgoing ? [more, react, reply] : [reply, react, more]).filter(Boolean));
}

function bubbleEl(m, showSender) {
  const bubble = h('div', { class: 'bubble' });
  if (showSender) bubble.append(senderEl(m));
  if (m.forwarded && !m.deleted) bubble.append(h('div', { class: 'forwarded' }, icon('forward'), t('forwarded')));
  if (m.story && !m.deleted) bubble.append(storyQuoteEl(m));
  if (m.reply && !m.deleted) {
    // Zitiertes Foto oder Video (wenn geladen): mit Vorschaubild und „🎥 Video“ statt „Datei“.
    const target = m.reply.id ? S.msgs.find((x) => x.id === m.reply.id) : null;
    const thumb = quoteThumb(target);
    const q = quoteEl(thumb ? { sender: m.reply.sender, text: replyText(target), kind: target.kind } : m.reply, thumb);
    if (m.reply.id) {
      q.classList.add('clickable');
      q.title = t('jump_to_message');
      q.onclick = (e) => {
        e.stopPropagation();
        jumpTo(S.open, m.reply.id);
      };
    }
    bubble.append(q);
  }
  const caption = (text) => h('div', { class: 'text' }, textWithLinks(text), h('span', { class: 'meta-space' }));
  if (m.deleted) {
    bubble.append(h('div', { class: 'text deleted' }, m.outgoing ? t('deleted_mine') : t('deleted'), h('span', { class: 'meta-space' })), metaEl(m));
  } else if (m.viewOnce) {
    // „Einmal ansehen“ (extras.js): nur ein Platzhalter, geöffnet wird auf dem Handy.
    bubble.append(viewOnceEl(m), metaEl(m));
  } else if (m.card && cardEl(m)) {
    // Kontakte bzw. Termin (cards.js) – als Karten-Nachricht oder .vcf-/.ics-Datei.
    bubble.classList.add('card-bubble');
    bubble.append(cardEl(m));
    if (m.kind === KIND.FILE && m.text) bubble.append(caption(m.text));
    bubble.append(metaEl(m));
  } else if (m.kind === KIND.IMAGE) {
    bubble.append(imageEl(m));
    if (m.text) bubble.append(caption(m.text), metaEl(m));
    else bubble.append(metaEl(m, true));
  } else if (m.kind === KIND.VOICE) {
    bubble.append(voiceEl(m), metaEl(m));
  } else if (m.kind === KIND.FILE && isVideoFile(m)) {
    bubble.append(videoEl(m));
    if (m.text) bubble.append(caption(m.text), metaEl(m));
    else bubble.append(metaEl(m, true));
  } else if (m.kind === KIND.FILE && isAudioFile(m)) {
    // Musik und andere Tondateien: eigene Blase mit Spieler (music.js).
    bubble.append(musicEl(m));
    if (m.text) bubble.append(caption(m.text));
    bubble.append(metaEl(m));
  } else if (m.kind === KIND.FILE) {
    bubble.append(fileEl(m));
    if (m.text) bubble.append(caption(m.text));
    bubble.append(metaEl(m));
  } else if (m.kind === KIND.POLL && m.poll) {
    // Uhrzeit und Haken stehen in der Umfrage über „Stimmen ansehen“.
    bubble.classList.add('wide');
    bubble.append(pollEl(m));
  } else if (m.kind === KIND.LOCATION && m.location) {
    bubble.append(locationEl(m), metaEl(m));
  } else if (m.kind === KIND.LOCATION_REQUEST && m.locationRequest) {
    // Bitte um den Live-Standort (locreq.js); ältere Handys schicken kein locationRequest – dann bleibt es der Text.
    bubble.append(locationRequestEl(m), metaEl(m));
  } else if (m.kind === KIND.CALL) {
    bubble.append(h('div', { class: 'call' }, icon('call'), h('span', {}, m.text || t('voice_call'))), metaEl(m));
  } else {
    if (m.link) bubble.append(linkCardEl(m));
    bubble.append(caption(m.text || ''), metaEl(m));
  }
  const reactions = reactionsEl(m);
  if (reactions) bubble.append(reactions);
  return bubble;
}

function bigEmojiEl(m, count, showSender) {
  const col = h('div', { class: 'emoji-col', style: { position: 'relative' } });
  if (showSender) col.append(senderEl(m));
  col.append(h('div', { class: `big-emoji n${count}` }, m.text.trim()));
  col.append(h('span', { class: 'emoji-meta' }, m.starred ? h('span', { class: 'star', title: t('starred') }, icon('star')) : null, broadcastMark(m), fmtTime.format(m.time), m.outgoing ? statusTick(m) : null));
  const reactions = reactionsEl(m);
  if (reactions) col.append(reactions);
  return col;
}

function plainText(m) {
  return m.kind === KIND.TEXT && !m.deleted && !m.reply && !m.forwarded && !m.link;
}

function groupable(m) {
  return m && !m.system && m.kind !== KIND.CALL;
}

/**
 * Album-Kachel: Foto oder Video, Klick öffnet die Vollbildansicht an dieser Stelle – Videos spielen
 * dort gleich ab (fehlt eins noch auf dem Handy, lädt es es und die Ansicht wartet).
 */
function albumTile(m, more) {
  const img = h('img', { alt: '' });
  const video = m.kind === KIND.FILE;
  const tile = h('div', { class: 'tile', 'data-mid': m.id, onclick: () => openViewer(m.id) }, img);
  if (video) tile.append(h('div', { class: 'play-badge small' }, m.file?.complete ? icon('play') : icon('download')));
  if (video && m.file?.ms && !more) tile.append(h('span', { class: 'tile-dur' }, duration(m.file.ms)));
  if (more) tile.append(h('div', { class: 'more' }, `+${more}`));
  const p = video ? (m.file?.thumb ? loadMedia(`${m.id}#thumb`, { message: m.id, thumb: true }) : null) : loadMedia(m.id, { message: m.id });
  p?.then((url) => { img.src = url; }).catch(() => {});
  return tile;
}

/** Mehrere Fotos/Videos zusammen gesendet: Raster wie in der App (ab vier 2×2 mit „+N“). */
function albumBubble(list, showSender) {
  const first = list[0];
  const last = list[list.length - 1];
  const bubble = h('div', { class: 'bubble album' });
  if (showSender) bubble.append(senderEl(first));
  if (first.forwarded) bubble.append(h('div', { class: 'forwarded' }, icon('forward'), t('forwarded')));
  const shown = list.slice(0, 4);
  const extra = list.length - shown.length;
  bubble.append(h('div', { class: `album-grid n${Math.min(4, list.length)}` }, shown.map((m, i) => albumTile(m, i === 3 && extra > 0 ? extra : 0))));
  const captionText = list.map((m) => m.text).find(Boolean);
  if (captionText) bubble.append(h('div', { class: 'text' }, textWithLinks(captionText), h('span', { class: 'meta-space' })), metaEl(last));
  else bubble.append(metaEl(last, true));
  const reactions = reactionsEl(first);
  if (reactions) bubble.append(reactions);
  return bubble;
}

function messageEls() {
  const chat = currentChat();
  const group = !!chat?.group;
  const directAvatars = new Map(S.chats.filter((c) => !c.group).map((c) => [c.id, c.avatarId]));
  const out = [];
  if (S.hasMore) out.push(h('div', { class: 'load-more' }, S.loadingMore ? t('loading_older') : ''));
  let prev = null;
  const visualAlbum = (m) => m.album && !m.deleted && (m.kind === KIND.IMAGE || (m.kind === KIND.FILE && isVideoFile(m)));
  for (let i = 0; i < S.msgs.length; i++) {
    const m = S.msgs[i];
    const newDay = !prev || !sameDay(prev.time, m.time);
    // Trenner als Überschrift: Mit dem Bildschirmleser springt man von Tag zu Tag (statt der schwebenden Pille).
    if (newDay) out.push(h('div', { class: 'day', role: 'heading', 'aria-level': '3', 'data-time': m.time }, h('span', {}, dayHeader(m.time))));
    if (m.system) {
      out.push(h('div', { class: 'system', 'data-time': m.time }, h('span', {}, m.text || '')));
      prev = m;
      continue;
    }
    // Teile eines Albums hintereinander zusammenfassen.
    let album = null;
    if (visualAlbum(m)) {
      album = [m];
      while (i + 1 < S.msgs.length && visualAlbum(S.msgs[i + 1]) && S.msgs[i + 1].album.id === m.album.id && S.msgs[i + 1].senderKey === m.senderKey) album.push(S.msgs[++i]);
      if (album.length < 2) album = null;
    }
    const first = newDay || !groupable(prev) || !groupable(m) || prev.senderKey !== m.senderKey || prev.outgoing !== m.outgoing;
    const row = h('div', {
      class: `msg ${m.outgoing ? 'out' : 'in'}${first ? ' first' : ''}${m.reactions?.length ? ' has-reactions' : ''}${m.edited ? ' edited' : ''}${(album || [m]).some((x) => x.starred) ? ' starred' : ''}`,
      'data-id': m.id,
      'data-ids': album ? album.map((x) => x.id).join(' ') : null,
      'data-time': m.time,
    });
    if (group && !m.outgoing) {
      // Profilbild nur, wenn es einen Einzelchat mit dem Absender gibt (dort kennt das Handy das Bild).
      row.append(h('div', { class: 'gutter' }, first ? avatar(directAvatars.get(m.senderKey), 28, m.sender, m.senderKey) : null));
    }
    const count = plainText(m) ? emojiCount(m.text) : 0;
    const showSender = group && first && !m.outgoing;
    const content = album ? albumBubble(album, showSender) : count ? bigEmojiEl(m, count, showSender) : bubbleEl(m, showSender);
    const actions = actionsEl(m);
    if (m.outgoing) row.append(...[actions, failedEl(album || [m]), content].filter(Boolean));
    else row.append(content, actions);
    out.push(row);
    prev = album ? album[album.length - 1] : m;
  }
  return out;
}

function renderMessages(toBottom = false) {
  const box = document.getElementById('messages');
  if (!box) return;
  const nearBottom = box.scrollHeight - box.scrollTop - box.clientHeight < 120;
  const fromBottom = box.scrollHeight - box.scrollTop;
  // Ein laufendes Video wird dabei nur umgehängt (videoBox) – den Fokus nimmt es mit (Leertaste).
  const focused = document.activeElement;
  box.replaceChildren(...messageEls());
  if (focused !== document.activeElement && focused?.isConnected && box.contains(focused)) focused.focus({ preventScroll: true });
  sweepVideos();
  if (toBottom || nearBottom) box.scrollTop = box.scrollHeight;
  else box.scrollTop = box.scrollHeight - fromBottom;
  S.atBottom = toBottom || nearBottom;
}

// Bilder laden nach dem Scrollen: Wer unten war, bleibt unten.
document.addEventListener(
  'load',
  (e) => {
    if (e.target.tagName === 'IMG' && S.atBottom && e.target.closest('#messages')) scrollToBottom();
  },
  true,
);

/** Neue Seite vom Handy (die neuesten n) in die geladene Liste einsortieren. */
function mergeLatest(list) {
  if (!list.length) {
    S.msgs = [];
    return;
  }
  const from = list[0].time;
  const ids = new Set(list.map((m) => m.id));
  S.msgs = [...S.msgs.filter((m) => m.time < from && !ids.has(m.id)), ...list];
}

async function openChat(id) {
  if (!id) return;
  closeFloating();
  if (S.open !== id) {
    const input = document.getElementById('input');
    if (S.open && input && !S.editing) S.drafts.set(S.open, input.value);
    stopTyping();
    stopRecording(true);
    S.open = id;
    S.msgs = [];
    S.hasMore = false;
    S.replyTo = null;
    S.editing = null;
    S.chatSearch = { query: '', hits: [] };
    S.pins = [];
    S.pinIndex = 0;
    S.canPin = false;
    S.scheduled = [];
    renderChatList();
    renderConversation();
  }
  if (!S.app.connected) return;
  try {
    const r = await api.rpc('open', { chat: id, limit: PAGE });
    if (S.open !== id) return;
    S.msgs = r.messages;
    S.hasMore = r.messages.length >= PAGE;
    applyChatExtras(r);
    renderMessages(true);
  } catch (e) {
    toast(errorText(e));
  }
}

function closeChat() {
  if (!S.open) return;
  const input = document.getElementById('input');
  if (input && !S.editing) S.drafts.set(S.open, input.value);
  stopTyping();
  stopRecording(true);
  S.editing = null;
  S.panel = null;
  S.open = null;
  S.msgs = [];
  if (S.app.connected) api.rpc('close').catch(() => {});
  renderChatList();
  renderConversation();
}

async function loadMore() {
  if (S.loadingMore || !S.hasMore || !S.open || !S.msgs.length || !S.app.connected) return;
  S.loadingMore = true;
  const chat = S.open;
  try {
    const r = await api.rpc('more', { chat, before: S.msgs[0].time, limit: PAGE });
    if (S.open !== chat) return;
    const ids = new Set(S.msgs.map((m) => m.id));
    S.msgs = [...r.messages.filter((m) => !ids.has(m.id)), ...S.msgs];
    S.hasMore = r.messages.length >= PAGE;
  } catch (e) {
    toast(errorText(e));
  } finally {
    S.loadingMore = false;
    renderMessages();
  }
}

function markRead() {
  const chat = currentChat();
  if (!chat || !S.app.connected || !S.focused || chat.unread === 0) return;
  api.rpc('read', { chat: chat.id }).catch(() => {});
}

// ------------------------------------------------------------------ Eingabe

function composer() {
  return h('div', { class: 'composer', id: 'composer' });
}

function renderComposer() {
  const box = document.getElementById('composer');
  if (!box) return;
  const connected = S.app.connected;
  if (S.recording && S.recording.chat === S.open) {
    box.replaceChildren(recordingBar());
    return;
  }
  const input = h('textarea', {
    id: 'input',
    rows: 1,
    placeholder: connected ? t('message_placeholder') : t('composer_waiting'),
    disabled: !connected,
    oninput: (e) => {
      autosize(e.target);
      onInputChanged(e.target.value);
      composerChanged();
    },
    onpaste: (e) => onPaste(e),
    onselect: () => updateFormatBar(input),
    onkeyup: () => updateFormatBar(input),
    onmouseup: () => updateFormatBar(input),
    onblur: () => updateFormatBar(input),
    onkeydown: (e) => {
      const marker = formatShortcut(e);
      if (marker) {
        e.preventDefault();
        applyFormat(input, marker);
      } else if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
        e.preventDefault();
        if (S.editing) saveEdit(input.value);
        else send();
      } else if (e.key === 'ArrowUp' && !input.value && !S.editing) {
        // Wie bei WhatsApp: ↑ im leeren Feld bearbeitet die letzte eigene Nachricht.
        const last = [...S.msgs].reverse().find((x) => x.outgoing && x.canEdit);
        if (last) {
          e.preventDefault();
          startEdit(last);
        }
      }
    },
  });
  input.value = S.editing ? S.editing.text || '' : S.drafts.get(S.open) || '';
  const emojiBtn = h('button', { class: 'icon-btn', title: t('emoji'), disabled: !connected }, icon('emoji'));
  emojiBtn.onclick = (e) => {
    e.stopPropagation();
    toggleEmojiPanel(input);
  };
  const attachBtn = h('button', { class: 'icon-btn', title: lockTitle('media', t('attach')), disabled: !connected || !!S.editing || !canUse('media') }, icon('attach'));
  attachBtn.onclick = (e) => {
    e.stopPropagation();
    openAttachMenu(attachBtn);
  };
  let top = null;
  if (S.editing) {
    top = h(
      'div',
      { class: 'reply-bar edit' },
      h('div', { class: 'quote' }, h('div', { class: 'q-name' }, icon('edit'), t('editing')), h('div', { class: 'q-text' }, previewNodes(S.editing.text, KIND.TEXT))),
      h('button', { class: 'icon-btn', title: t('cancel_edit'), onclick: () => { S.editing = null; renderComposer(); } }, icon('close')),
    );
  } else if (S.replyTo) {
    top = h(
      'div',
      { class: 'reply-bar' },
      quoteEl({ sender: S.replyTo.outgoing ? t('you') : S.replyTo.sender, text: replyText(S.replyTo), kind: S.replyTo.kind }, quoteThumb(S.replyTo)),
      h('button', { class: 'icon-btn', title: t('cancel_reply'), onclick: () => { S.replyTo = null; renderComposer(); } }, icon('close')),
    );
  }
  // Rechts wie bei Element X: leer ein schlichtes Mikrofon, mit Text (oder beim Bearbeiten) der runde
  // Senden-Knopf – beide am selben Platz, composerChanged() schaltet um.
  const voiceTitle = lockTitle('voice', t('record_voice'));
  const mic = h('button', { class: 'icon-btn mic-btn', id: 'mic-btn', title: voiceTitle, 'aria-label': voiceTitle, disabled: !connected || !canUse('voice'), onclick: () => startRecording() }, icon('mic'));
  const sendTitle = S.editing ? t('save') : t('send');
  const sendBtn = h(
    'button',
    { class: 'send', id: 'send-btn', title: sendTitle, 'aria-label': sendTitle, disabled: !connected, onclick: () => (S.editing ? saveEdit(input.value) : send()) },
    icon(S.editing ? 'check' : 'send'),
  );
  // Rechtsklick auf Senden (wie langer Druck in der App): „Senden planen“ (extras.js).
  sendBtn.oncontextmenu = (e) => openSendMenu(sendBtn, e);
  const action = h('div', { class: 'compose-action', id: 'compose-action' }, mic, sendBtn);
  // Neu gezeichnet (nach dem Senden, Bearbeiten, Antworten …): vom bisherigen Knopf aus umschalten, damit
  // der Senden-Knopf auch dann sichtbar aus- bzw. einblendet.
  const wasReady = !!box.querySelector('.compose-action.ready');
  // Fokus war hier (getippt, mit Enter oder per Klick gesendet): im neuen Feld weiterschreiben, wie bei Element X.
  const active = document.activeElement;
  const keepFocus = active !== document.body && box.contains(active);
  const caret = active?.id === 'input' && active.value === input.value ? [active.selectionStart, active.selectionEnd] : [input.value.length, input.value.length];
  const row = h('div', { class: 'compose-row' }, formatBar(input), h('div', { class: 'compose-box' }, emojiBtn, attachBtn, input), action);
  box.replaceChildren(...[top, row].filter(Boolean));
  if (wasReady) {
    action.classList.add('ready');
    void action.offsetWidth;
  }
  composerChanged();
  if (keepFocus && connected) {
    input.focus();
    input.setSelectionRange(...caret);
  }
  requestAnimationFrame(() => autosize(input));
}

// ------------------------------------------------------------------ Formatieren wie bei WhatsApp

/** Tastenkürzel: Strg+B fett, Strg+I kursiv, Strg+Umschalt+X durchgestrichen, Strg+Umschalt+M Monospace (Mac: ⌘). */
const FORMATS = [
  { marker: '*', key: 'b', shift: false, label: 'B', title: 'format_bold' },
  { marker: '_', key: 'i', shift: false, label: 'I', title: 'format_italic' },
  { marker: '~', key: 'x', shift: true, label: 'S', title: 'format_strike' },
  { marker: '```', key: 'm', shift: true, label: '</>', title: 'format_mono' },
];
const shortcutLabel = (f) => `${/Mac/.test(navigator.platform) ? '⌘' : 'Ctrl+'}${f.shift ? 'Shift+' : ''}${f.key.toUpperCase()}`;

function formatShortcut(e) {
  if (!(e.ctrlKey || e.metaKey) || e.altKey || e.isComposing) return null;
  const key = (e.key || '').toLowerCase();
  return FORMATS.find((f) => f.key === key && f.shift === e.shiftKey)?.marker || null;
}

/**
 * Auswahl im Feld umschließen bzw. die Markierung entfernen (MeshTextFormat.toggle). Ersetzt wird nur der geänderte
 * Teil per insertText – so bleibt Strg+Z möglich, und das input-Ereignis merkt den Entwurf und schaltet den Knopf um.
 */
function applyFormat(input, marker) {
  const before = input.value;
  const r = MeshTextFormat.toggle(before, input.selectionStart, input.selectionEnd, marker);
  input.focus();
  if (r.text !== before) {
    let from = 0;
    while (from < before.length && from < r.text.length && before[from] === r.text[from]) from++;
    let endOld = before.length;
    let endNew = r.text.length;
    while (endOld > from && endNew > from && before[endOld - 1] === r.text[endNew - 1]) {
      endOld--;
      endNew--;
    }
    input.setSelectionRange(from, endOld);
    const done = document.execCommand('insertText', false, r.text.slice(from, endNew));
    if (!done || input.value !== r.text) {
      input.value = r.text;
      input.dispatchEvent(new Event('input', { bubbles: true }));
    }
  }
  input.setSelectionRange(r.start, r.end);
  updateFormatBar(input);
}

/** Kleine Formatleiste über dem Feld, solange darin Text markiert ist. */
function formatBar(input) {
  const bar = h(
    'div',
    { class: 'format-bar', id: 'format-bar', hidden: true, role: 'toolbar', 'aria-label': t('format') },
    FORMATS.map((f) =>
      h(
        'button',
        {
          class: `fmt-btn fmt-${f.title}`,
          title: `${t(f.title)} (${shortcutLabel(f)})`,
          'aria-label': t(f.title),
          // Fokus und Auswahl im Feld behalten.
          onmousedown: (e) => e.preventDefault(),
          onclick: () => applyFormat(input, f.marker),
        },
        f.label,
      ),
    ),
  );
  return bar;
}

function updateFormatBar(input) {
  const bar = document.getElementById('format-bar');
  if (!bar) return;
  bar.hidden = !(document.activeElement === input && input.selectionStart !== input.selectionEnd && input.value.slice(input.selectionStart, input.selectionEnd).trim());
}

/**
 * Eingabefeld geändert – getippt oder von hier aus gesetzt (Emoji, Senden, Entwurf, Bearbeiten). Den Text
 * als Entwurf merken (so überlebt er jedes Neuzeichnen) und rechts umschalten: leer das Mikrofon, mit
 * Text der Senden-Knopf. Nur Leerzeichen und Zeilenumbrüche zählen als leer. Wer input.value selbst
 * setzt, ruft das hier auf – ein input-Ereignis gibt es dann nicht.
 */
function composerChanged() {
  const input = document.getElementById('input');
  const action = document.getElementById('compose-action');
  if (!input || !action) return;
  if (S.open && !S.editing) S.drafts.set(S.open, input.value);
  const ready = !!S.editing || !!input.value.trim();
  action.classList.toggle('ready', ready);
  // Der ausgeblendete Knopf ist sofort weder klick- noch fokussierbar, auch während er noch ausblendet.
  document.getElementById('mic-btn').inert = ready;
  document.getElementById('send-btn').inert = !ready;
}

function openAttachMenu(anchor) {
  closeFloating();
  const item = (name, label, fn) => h('button', { onclick: () => { closeFloating(); fn(); } }, icon(name), h('span', {}, label));
  const lockedItem = (name, label, feature, fn) =>
    h('button', { disabled: !canUse(feature), title: canUse(feature) ? null : lockTitle(feature, label), onclick: () => { closeFloating(); fn(); } }, icon(name), h('span', {}, label));
  const menu = h(
    'div',
    { class: 'menu with-icons attach-menu' },
    item('image', t('photos_videos'), () => pickAndSend(false)),
    item('doc', t('document'), () => pickAndSend(true)),
    // Umfragen nicht an Broadcast-Listen: Abgestimmt würde in jedem Einzelchat für sich.
    currentChat()?.broadcast ? null : item('poll', t('poll'), () => pollDialog()),
    // Bitte um den Live-Standort: nur in Einzelchats; mit älterer App auf dem Handy gesperrt (Stufe 7).
    canRequestLiveLocation() ? lockedItem('place', t('locreq_request'), 'locationRequest', () => requestLiveLocation()) : null,
  );
  placeNear(menu, anchor, true);
}

/** Tipp-Signal wie in der App: höchstens alle 3 s „tippt“, beim Leeren „fertig“. */
function onInputChanged(text) {
  if (!S.open || !S.app.connected || S.editing) return;
  const now = Date.now();
  if (text.trim() && now - S.lastTyping > 3000) {
    S.lastTyping = now;
    api.rpc('typing', { chat: S.open, typing: true }).catch(() => {});
  } else if (!text.trim() && S.lastTyping) {
    stopTyping();
  }
}

function stopTyping() {
  if (!S.lastTyping || !S.open) return;
  S.lastTyping = 0;
  if (S.app.connected) api.rpc('typing', { chat: S.open, typing: false }).catch(() => {});
}

function replyText(m) {
  const card = cardPreview(m);
  if (card) return card;
  if (m.kind === KIND.IMAGE) return `📷 ${m.text || t('photo')}`;
  if (m.kind === KIND.VOICE && m.voice?.radio) return `📻 ${t('radio_message')}`;
  if (m.kind === KIND.VOICE) return `🎤 ${t('voice_message', { duration: duration(m.voice?.ms) })}`;
  if (m.kind === KIND.LOCATION) return `📍 ${t('location')}`;
  if (m.kind === KIND.LOCATION_REQUEST && m.locationRequest) return m.outgoing ? t('locreq_preview_out') : t('locreq_preview_in');
  if (m.kind === KIND.FILE && isVideoFile(m)) return `🎥 ${m.text || t('video')}`;
  if (m.kind === KIND.FILE && isAudioFile(m)) return m.text ? `🎵 ${m.text}` : musicPreview(m);
  if (m.kind === KIND.FILE) return `📎 ${m.file?.name || t('file')}`;
  return m.text || '';
}

function autosize(el) {
  el.style.height = 'auto';
  el.style.height = `${Math.min(140, el.scrollHeight)}px`;
}

function toggleEmojiPanel(input) {
  const existing = document.querySelector('.emoji-panel');
  closeFloating();
  if (existing) return;
  const panel = h(
    'div',
    { class: 'emoji-panel', onclick: (e) => e.stopPropagation() },
    EMOJIS.map((emoji) =>
      h(
        'button',
        {
          onclick: () => {
            // Inzwischen neu gezeichnet (etwa nach einem Ereignis vom Handy)? Dann ins aktuelle Feld.
            const field = input.isConnected ? input : document.getElementById('input');
            if (!field) return;
            const start = field.selectionStart ?? field.value.length;
            const end = field.selectionEnd ?? field.value.length;
            field.value = field.value.slice(0, start) + emoji + field.value.slice(end);
            field.selectionStart = field.selectionEnd = start + emoji.length;
            field.focus();
            // Wie getippt: Höhe, „tippt …“ und Senden-Knopf statt Mikrofon.
            field.dispatchEvent(new Event('input'));
          },
        },
        emoji,
      ),
    ),
  );
  document.getElementById('conversation')?.append(panel);
}

async function send() {
  const input = document.getElementById('input');
  if (!input || !S.open) return;
  const text = input.value.trim();
  if (!text) return;
  const chat = S.open;
  const replyTo = S.replyTo?.id || null;
  input.value = '';
  S.drafts.delete(chat);
  S.replyTo = null;
  stopTyping();
  closeFloating();
  // Sofort anzeigen; die echte Nachricht kommt gleich mit dem nächsten Ereignis vom Handy.
  S.msgs = [...S.msgs, { id: `pending-${Date.now()}`, outgoing: true, sender: t('you'), senderKey: '', kind: KIND.TEXT, text, time: Date.now(), status: STATUS.PENDING, reactions: [] }];
  renderComposer();
  renderMessages(true);
  try {
    await api.rpc('send', { chat, text, replyTo });
  } catch (e) {
    toast(t('send_failed', { error: errorText(e) }));
    S.msgs = S.msgs.filter((m) => !(m.id.startsWith('pending-') && m.text === text));
    if (S.open === chat) {
      const box = document.getElementById('input');
      if (box) {
        box.value = text;
        autosize(box);
        composerChanged();
      }
      renderMessages();
    }
  }
}

// ------------------------------------------------------------------ Daten vom Handy

function onChats(chats) {
  const before = S.unreadSeen;
  S.unreadSeen = new Map(chats.map((c) => [c.id, c.unread]));
  if (before) {
    for (const c of chats) {
      const prev = before.get(c.id) ?? 0;
      const visible = S.open === c.id && S.focused;
      // Ohne Markierungszeichen der Formatierung – Benachrichtigungen können nicht formatieren.
      if (c.unread > prev && !c.muted && !visible) api.notify({ title: c.title, body: plainPreview(c.lastText, c.lastKind) || t('new_message'), chat: c.id, avatarId: c.avatarId || null });
    }
  }
  api.badge(chats.filter((c) => !c.muted).reduce((n, c) => n + c.unread, 0));
  S.chats = chats;
  renderChatList();
  updateConversationHead();
  if (S.open && S.focused && currentChat()?.unread > 0) markRead();
}

async function loadAll() {
  try {
    const [profile, chats] = await Promise.all([api.rpc('profile'), api.rpc('chats')]);
    S.profile = profile;
    onChats(chats.chats);
    renderSidebar();
    if (S.open) openChat(S.open);
    else renderComposer();
  } catch (e) {
    toast(t('load_failed', { error: errorText(e) }));
  }
}

function onEvent(m) {
  if (m.e === 'progress') onSendProgress(m);
  else if (m.e === 'stories') {
    S.stories = m.authors;
    if (S.sideMode === 'status') renderSidebar();
  } else if (m.e === 'chats') onChats(m.chats);
  else if (m.e === 'messages' && m.chat === S.open) {
    mergeLatest(m.messages);
    renderMessages();
    applyChatExtras(m);
    markRead();
    // Neue Stimmen: offene Abstimmungsdetails nachziehen (actions.js).
    pollMessages(m.messages);
    // Stern gesetzt oder entfernt: offene Listen markierter Nachrichten nachziehen.
    if (S.sideMode === 'starred') refreshStarred();
    if (S.panel === 'starred') renderPanel();
    // Neue Häkchen: offene Nachrichteninfo nachziehen.
    if (S.panel === 'msginfo') renderPanel();
  } else if (m.e === 'profile') {
    S.profile = m;
    renderSidebar();
  } else if (/^call/.test(m.e)) {
    onCallMessage(m);
  }
}

/** Was Seitenleiste und Sperren betrifft – ändert es sich, wird nachgezogen. */
function linkSignature(st) {
  return JSON.stringify([st?.link?.state, st?.link?.wake?.at, st?.outdated, st?.phoneApi, st?.phoneVersion, st?.otherPhone?.name, st?.canWake]);
}

/** Knöpfe im Chatkopf nach der Funktionsstufe des Handys sperren bzw. freigeben. */
function refreshLocks() {
  const connected = !!S.app?.connected;
  const search = document.getElementById('conv-search');
  if (search) {
    search.disabled = !connected || !canUse('search');
    search.title = lockTitle('search', t('search_in_chat'));
  }
  const menu = document.getElementById('conv-menu');
  if (menu) {
    menu.disabled = !connected || !canUse('manage');
    menu.title = lockTitle('manage', t('menu'));
  }
  refreshCallHead();
}

function onState(st) {
  const wasConnected = S.app?.connected;
  const wasPaired = S.app?.paired;
  const before = linkSignature(S.app);
  S.app = st;
  refreshRelinkDialog();
  // Ohne Handy kein Anruf am Computer (das Handy schickt den Stand nach dem Verbinden neu).
  if (wasConnected && !st.connected) onCallDisconnected();
  if (!st.paired) {
    S.profile = null;
    S.chats = [];
    S.open = null;
    S.msgs = [];
    S.unreadSeen = null;
    renderPairing();
    return;
  }
  if (S.layout !== 'main' || wasConnected !== st.connected || !wasPaired) {
    renderMain();
  } else if (before !== linkSignature(st)) {
    renderSidebar();
    refreshLocks();
  }
  // Neues Fenster während eines Anrufs: Stand aus dem Hauptprozess übernehmen.
  if (st.connected && st.call) onCallSnapshot(st.call);
  renderComposer();
  if (st.connected && !wasConnected) loadAll();
}

document.addEventListener('click', (e) => {
  if (!e.target.closest('.popover, .menu, .emoji-panel')) closeFloating();
});

document.addEventListener('keydown', (e) => {
  if (e.key === 'Escape') {
    const layers = [...document.querySelectorAll('.viewer, .overlay')];
    if (layers.length) {
      // Von oben nach unten schließen; ein Dialog mit Eingabe (requestClose) fragt stattdessen erst nach,
      // etwa „Umfrage verwerfen?“ – und dessen Rückfrage schließt Escape allein.
      for (const el of layers.reverse()) {
        if (el.requestClose) {
          el.requestClose();
          break;
        }
        el.remove();
      }
    } else if (document.querySelector('.popover, .menu, .emoji-panel')) {
      closeFloating();
    } else if (callLayerOpen()) {
      minimizeCall();
    } else if (S.recording) {
      stopRecording(true);
    } else if (S.editing) {
      S.editing = null;
      renderComposer();
    } else if (S.replyTo) {
      S.replyTo = null;
      renderComposer();
    } else if (S.panel) {
      closePanel();
    } else if (S.sideMode !== 'chats') {
      S.sideMode = 'chats';
      renderSidebar();
    } else {
      closeChat();
    }
  } else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'f') {
    e.preventDefault();
    document.getElementById('search')?.focus();
  }
});

darkMode.addEventListener('change', () => {
  if (S.layout === 'main') renderMain();
});

setInterval(() => {
  // Zeitangaben („Heute“, „Gestern“) und den QR-Code-Countdown aktuell halten.
  if (S.layout === 'pair') renderPairing();
  else renderChatList();
}, 60000);

(async () => {
  api.onState(onState);
  api.onEvent(onEvent);
  api.onTransfer(onTransfer);
  api.onOpenChat((id) => openChat(id));
  api.onFocus((focused) => {
    S.focused = focused;
    if (focused) markRead();
  });
  onState(await api.state());
})();


// ---- src/renderer/update.js ----
'use strict';

/*
 * Update-Hinweis der Oberfläche (Hauptprozess: main/updater.js). Läuft neben app.js, ohne es
 * anzufassen: ein Banner oben in der Seitenleiste bzw. über der Kopplungskarte, im ⋮-Menü die
 * Version und „Nach Updates suchen“. app.js baut Seitenleiste, Kopplungsseite und Menü bei jedem
 * Rendern neu auf; MutationObserver hängen die Teile dann wieder ein. Texte en/de, Sprache wie
 * in i18n.js.
 */
(() => {
  const api = window.meshupUpdate;
  if (!api) return;

  const TEXTS = {
    en: {
      downloading_title: 'Downloading update',
      downloading_text: 'MeshUp {version} · {percent}',
      ready_title: 'Update ready',
      ready_text: 'MeshUp {version} will be installed when you restart.',
      restart: 'Restart',
      restarting: 'Restarting…',
      failed_title: 'Update failed',
      retry: 'Retry',
      dismiss: 'Dismiss',
      version: 'MeshUp {version}',
      menu_check: 'Check for updates',
      menu_restart: 'Restart to update',
      menu_downloading: 'Downloading update… {percent}',
      checking: 'Checking for updates…',
      up_to_date: 'MeshUp is up to date ({version})',
      check_failed: 'Couldn’t check for updates: {error}',
      install_failed: 'Couldn’t install the update',
      off_dev: 'Development build – no automatic updates',
      off_off: 'Automatic updates are turned off',
      off_unsupported: 'Automatic updates only for the AppImage and the Windows installer',
      error_OFFLINE: 'can’t reach the update server',
      error_NO_FEED: 'currently not available on the server',
      error_CORRUPT: 'the download was damaged',
      error_FAILED: 'something went wrong',
    },
    de: {
      downloading_title: 'Update wird geladen',
      downloading_text: 'MeshUp {version} · {percent}',
      ready_title: 'Update bereit',
      ready_text: 'MeshUp {version} wird beim Neustart installiert.',
      restart: 'Neu starten',
      restarting: 'Wird neu gestartet …',
      failed_title: 'Update fehlgeschlagen',
      retry: 'Wiederholen',
      dismiss: 'Ausblenden',
      version: 'MeshUp {version}',
      menu_check: 'Nach Updates suchen',
      menu_restart: 'Neu starten und aktualisieren',
      menu_downloading: 'Update wird geladen … {percent}',
      checking: 'Suche nach Updates …',
      up_to_date: 'MeshUp ist aktuell ({version})',
      check_failed: 'Updatesuche fehlgeschlagen: {error}',
      install_failed: 'Update konnte nicht installiert werden',
      off_dev: 'Entwicklungsversion – keine automatischen Updates',
      off_off: 'Automatische Updates sind aus',
      off_unsupported: 'Automatische Updates nur für AppImage und Windows-Installer',
      error_OFFLINE: 'Update-Server nicht erreichbar',
      error_NO_FEED: 'auf dem Server gerade nicht verfügbar',
      error_CORRUPT: 'Download beschädigt',
      error_FAILED: 'unbekannter Fehler',
    },
  };
  const { lang = 'en', locale = 'en' } = window.MeshI18n || {};
  const texts = Object.hasOwn(TEXTS, lang) ? TEXTS[lang] : TEXTS.en;
  const t = (key, params = {}) =>
    (texts[key] ?? TEXTS.en[key] ?? key).replace(/\{(\w+)\}/g, (m, name) => (Object.hasOwn(params, name) ? String(params[name] ?? '') : m));
  const percentFormat = new Intl.NumberFormat(locale, { style: 'percent', maximumFractionDigits: 0 });
  const percent = (p) => percentFormat.format((Number(p) || 0) / 100);
  const reason = (code) => t(`error_${code || 'FAILED'}`);

  const ICONS = {
    download: 'M19 9h-4V3H9v6H5l7 7 7-7zM5 18v2h14v-2H5z',
    restart:
      'M12 5V2L8 6l4 4V7c3.31 0 6 2.69 6 6 0 2.97-2.17 5.43-5 5.91v2.02c3.95-.49 7-3.85 7-7.93 0-4.42-3.58-8-8-8zm-6 8c0-1.65.67-3.15 1.76-4.24L6.34 7.34A7.95 7.95 0 0 0 4 13c0 4.08 3.05 7.44 7 7.93v-2.02c-2.83-.48-5-2.94-5-5.91z',
    error: 'M11 15h2v2h-2zm0-8h2v6h-2zm.99-5C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z',
    retry: 'M17.65 6.35A7.958 7.958 0 0 0 12 4c-4.42 0-7.99 3.58-7.99 8s3.57 8 7.99 8c3.73 0 6.84-2.55 7.73-6h-2.08A5.99 5.99 0 0 1 12 18c-3.31 0-6-2.69-6-6s2.69-6 6-6c1.66 0 3.14.69 4.22 1.78L13 11h7V4l-2.35 2.35z',
    close: 'M19 6.41 17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z',
  };

  function el(tag, props, ...children) {
    const node = document.createElement(tag);
    for (const [k, v] of Object.entries(props || {})) {
      if (v == null || v === false) continue;
      if (k === 'class') node.className = v;
      else if (k === 'style') Object.assign(node.style, v); // CSSOM statt Attribut, sonst greift die CSP
      else if (k.startsWith('on')) node.addEventListener(k.slice(2), v);
      else node.setAttribute(k, v === true ? '' : v);
    }
    node.append(...children.flat().filter((c) => c != null && c !== false));
    return node;
  }

  function icon(name) {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('class', 'icon');
    svg.setAttribute('aria-hidden', 'true');
    const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
    path.setAttribute('d', ICONS[name]);
    svg.append(path);
    return svg;
  }

  let toastTimer = null;
  /** Hinweis unten in der Mitte – dasselbe Element wie in app.js. */
  function toast(text, ms = 3500) {
    const box = document.getElementById('toast');
    if (!box) return;
    clearTimeout(toastTimer);
    box.hidden = !text;
    if (!text) return;
    box.textContent = text;
    toastTimer = setTimeout(() => {
      box.hidden = true;
    }, ms);
  }

  let st = null; // letzter Zustand aus dem Hauptprozess
  let dismissed = null; // ausgeblendeter Hinweis (Zustand und Version)
  let restarting = false;
  const banner = el('div', { class: 'update-banner' });
  const noteKey = () => `${st.status}:${st.next}`;
  const showBanner = () => !!st?.enabled && st.status !== 'idle' && dismissed !== noteKey();

  function render() {
    if (!st) return;
    banner.dataset.status = st.status;
    const close = el(
      'button',
      {
        class: 'update-icon-btn',
        title: t('dismiss'),
        'aria-label': t('dismiss'),
        onclick: () => {
          dismissed = noteKey();
          place();
        },
      },
      icon('close'),
    );
    if (st.status === 'downloading') {
      banner.replaceChildren(
        el('div', { class: 'update-icon' }, icon('download')),
        el(
          'div',
          { class: 'update-text' },
          el('strong', {}, t('downloading_title')),
          el('span', {}, t('downloading_text', { version: st.next, percent: percent(st.percent) })),
          el('div', { class: 'update-progress', role: 'progressbar', 'aria-valuenow': st.percent, 'aria-valuemin': 0, 'aria-valuemax': 100 }, el('i', { style: { width: `${st.percent}%` } })),
        ),
      );
    } else if (st.status === 'ready') {
      banner.replaceChildren(
        el('div', { class: 'update-icon' }, icon('restart')),
        el(
          'div',
          { class: 'update-text', title: t('ready_text', { version: st.next }) },
          el('strong', {}, t('ready_title')),
          // in der schmalen Seitenleiste nur die Version, auf der Kopplungsseite der ganze Satz
          el('span', { class: 'update-short' }, t('version', { version: st.next })),
          el('span', { class: 'update-long' }, t('ready_text', { version: st.next })),
        ),
        el('button', { class: 'update-action', disabled: restarting, onclick: install }, restarting ? t('restarting') : t('restart')),
        // Beim Neustart ohne ✕ – leere Plätze heraus, replaceChildren machte aus null sonst den Text „null“.
        ...(restarting ? [] : [close]),
      );
    } else if (st.status === 'failed') {
      banner.replaceChildren(
        el('div', { class: 'update-icon' }, icon('error')),
        el('div', { class: 'update-text' }, el('strong', {}, t('failed_title')), el('span', {}, reason(st.error))),
        el('button', { class: 'update-icon-btn', title: t('retry'), 'aria-label': t('retry'), onclick: () => check() }, icon('retry')),
        close,
      );
    }
  }

  /** Hängt das Banner an die passende Stelle oder nimmt es weg; ändert nichts, wenn es schon passt. */
  function place() {
    const head = showBanner() && document.querySelector('#sidebar > .side-head');
    const card = showBanner() && !head && document.querySelector('.pair > .pair-card');
    if (head) {
      if (head.nextElementSibling !== banner) head.after(banner);
    } else if (card) {
      if (card.previousElementSibling !== banner) card.before(banner);
    } else if (banner.isConnected) {
      banner.remove();
    }
    banner.classList.toggle('in-pair', !!card);
  }

  /** Ergänzt das ⋮-Menü aus app.js um Version und Updatesuche. */
  function extendMenu(menu) {
    const info = menu.querySelector('.menu-info');
    if (!info || !st || menu.querySelector('.update-menu')) return;
    info.append(el('div', { class: 'update-version' }, t('version', { version: st.version })));
    if (!st.enabled) {
      info.append(el('div', {}, t(`off_${st.reason}`)));
    } else {
      const downloading = st.status === 'downloading';
      const label = st.status === 'ready' ? t('menu_restart') : downloading ? t('menu_downloading', { percent: percent(st.percent) }) : t('menu_check');
      const action = st.status === 'ready' ? install : check;
      const item = el(
        'button',
        {
          class: 'update-menu',
          disabled: downloading,
          onclick: () => {
            menu.remove();
            action();
          },
        },
        label,
      );
      menu.insertBefore(item, menu.querySelector('button.danger'));
    }
    // app.js hat das Menü schon platziert; mit den neuen Zeilen darf es nicht aus dem Fenster ragen.
    const r = menu.getBoundingClientRect();
    if (r.bottom > window.innerHeight - 8) menu.style.top = `${Math.max(8, window.innerHeight - 8 - r.height)}px`;
    if (r.right > window.innerWidth - 8) menu.style.left = `${Math.max(8, window.innerWidth - 8 - r.width)}px`;
  }

  function apply(next) {
    if (!next) return;
    st = next;
    if (st.status !== 'ready') restarting = false;
    render();
    place();
  }

  async function check() {
    dismissed = null;
    toast(t('checking'), 60000);
    try {
      const { result, error, state } = await api.check();
      apply(state);
      if (result === 'latest') toast(t('up_to_date', { version: state.version }));
      else if (result === 'error') toast(t('check_failed', { error: reason(error) }), 6000);
      else if (result === 'disabled') toast(t(`off_${state.reason}`));
      else toast(null); // Update gefunden oder schon unterwegs: das Banner zeigt es
    } catch (e) {
      toast(t('check_failed', { error: String(e?.message || e) }), 6000);
    }
  }

  async function install() {
    restarting = true;
    render();
    let ok = false;
    try {
      ok = await api.install();
    } catch {
      ok = false;
    }
    if (!ok) {
      restarting = false;
      render();
      toast(t('install_failed'), 6000);
    }
  }

  new MutationObserver(place).observe(document.getElementById('root'), { childList: true, subtree: true });
  new MutationObserver((records) => {
    for (const record of records) {
      for (const node of record.addedNodes) if (node instanceof HTMLElement && node.classList.contains('menu')) extendMenu(node);
    }
  }).observe(document.body, { childList: true });

  api.onState(apply);
  api.state().then((initial) => st || apply(initial));
})();


// ---- src/renderer/desktopentry.js ----
'use strict';
/* global h, icon, toast */

/*
 * „Im App-Menü anzeigen“ im ⋮-Menü – nur wenn MeshUp unter Linux als AppImage läuft (Hauptprozess:
 * main/desktopentry.js legt meshup.desktop und die Symbole an bzw. entfernt sie). Eine eigene
 * Einstellungsseite gibt es nicht; im ⋮-Menü stehen schon Version und Updates. Das Symbol im
 * Infobereich taugt nicht als einziger Ort: Unter GNOME – wo das Problem auffällt – fehlt der
 * Infobereich ohne Erweiterung. Wie update.js hängt sich der Eintrag per MutationObserver in das
 * Menü aus app.js. Texte en/de, Sprache wie in i18n.js.
 */
(() => {
  const api = window.meshupDesktopEntry;
  if (!api) return;

  const TEXTS = {
    en: {
      label: 'Show in app menu',
      hint: 'Adds MeshUp with its icon to the app menu and dock, so you can pin it',
      on: 'MeshUp is now in the app menu',
      off: 'MeshUp was removed from the app menu',
      failed: 'Couldn’t change the app menu entry',
    },
    de: {
      label: 'Im App-Menü anzeigen',
      hint: 'Trägt MeshUp mit Symbol ins App-Menü und Dock ein – so lässt es sich anheften',
      on: 'MeshUp steht jetzt im App-Menü',
      off: 'MeshUp wurde aus dem App-Menü entfernt',
      failed: 'Eintrag im App-Menü ließ sich nicht ändern',
    },
  };
  const { lang = 'en' } = window.MeshI18n || {};
  const texts = Object.hasOwn(TEXTS, lang) ? TEXTS[lang] : TEXTS.en;

  let st = null;

  async function toggle(enabled) {
    try {
      st = await api.set(enabled);
      toast(st.enabled ? texts.on : texts.off);
    } catch {
      toast(texts.failed);
    }
  }

  /** Ergänzt das ⋮-Menü aus app.js (erkennbar an .menu-info) um den Schalter – vor „Entkoppeln“. */
  function extendMenu(menu) {
    if (!st?.available || !menu.querySelector('.menu-info') || menu.querySelector('.desktop-entry-menu')) return;
    const item = h(
      'button',
      {
        class: 'desktop-entry-menu',
        role: 'menuitemcheckbox',
        'aria-checked': st.enabled ? 'true' : 'false',
        title: texts.hint,
        onclick: () => {
          menu.remove();
          toggle(!st.enabled);
        },
      },
      h('span', {}, texts.label),
      icon('check'),
    );
    menu.insertBefore(item, menu.querySelector('button.danger'));
    // app.js hat das Menü schon platziert; mit der neuen Zeile darf es nicht aus dem Fenster ragen.
    const r = menu.getBoundingClientRect();
    if (r.bottom > window.innerHeight - 8) menu.style.top = `${Math.max(8, window.innerHeight - 8 - r.height)}px`;
  }

  new MutationObserver((records) => {
    for (const record of records) {
      for (const node of record.addedNodes) if (node instanceof HTMLElement && node.classList.contains('menu')) extendMenu(node);
    }
  }).observe(document.body, { childList: true });

  api
    .state()
    .then((initial) => {
      st = initial;
    })
    .catch(() => {});
})();


// ---- src/renderer/sos.js ----
'use strict';

/*
 * Notrufe am Computer. Das Handy meldet empfangene Notrufe mit dem Ereignis „sos“ (laufende und
 * kürzlich beendete; Felder wie in DesktopApi.sosJson). Hier: für jeden neuen Notruf ein
 * Hinweisfenster über allem – Name, Text, seit wann, woher, Standort (OpenStreetMap im Browser) –,
 * „Gesehen“ und „Ich komme“ gehen ans Handy, das Ende-zu-Ende antwortet. Solange ein Notruf läuft,
 * bleibt oben eine rote Leiste, die das Fenster wieder öffnet. Systembenachrichtigung und Blinken
 * des Fensters: main/sos.js.
 *
 * Die Regeln (Texte, Karte, was neu ist) laufen auch unter Node (test/sos.test.js).
 */
(function (root, factory) {
  const lib = factory();
  if (typeof module === 'object' && module.exports) module.exports = lib;
  else root.MeshSos = lib;
})(globalThis, () => {
  /** Antwort wie Payload.SosReply in der App. */
  const RESPONSE = { NONE: 0, SEEN: 1, COMING: 2 };

  const hasLocation = (a) => typeof a.lat === 'number' && typeof a.lon === 'number';

  /** Ort in OpenStreetMap (im Browser) – auf fünf Nachkommastellen, das sind etwa 1 m. */
  function mapUrl(lat, lon) {
    const la = lat.toFixed(5);
    const lo = lon.toFixed(5);
    return `https://www.openstreetmap.org/?mlat=${la}&mlon=${lo}#map=16/${la}/${lo}`;
  }

  /** „gerade eben“, „vor 3 Minuten“, „vor 2 Stunden“. */
  function ago(ms, t) {
    const minutes = Math.floor(Math.max(0, ms) / 60000);
    if (minutes < 1) return t('sos_ago_now');
    if (minutes < 60) return t('sos_ago_minutes', { count: minutes });
    return t('sos_ago_hours', { count: Math.floor(minutes / 60) });
  }

  /** Laufende Notrufe (endedAt 0). */
  function running(alerts) {
    return (Array.isArray(alerts) ? alerts : []).filter((a) => a && typeof a.id === 'string' && !(a.endedAt > 0));
  }

  /** Laufende Notrufe, die hier noch niemand gesehen hat (für das Hinweisfenster). */
  function unseen(alerts, seen) {
    return running(alerts).filter((a) => !seen.has(a.id));
  }

  /** Alles, was die Anzeige eines Notrufs braucht. */
  function view(a, now, t) {
    const ended = a.endedAt > 0;
    let source;
    if (a.direct) source = t('sos_source_contact');
    else if (a.hops > 0) source = t('sos_source_hops', { count: a.hops });
    else source = t('sos_source_nearby');
    return {
      title: t('sos_from', { name: a.name || '?' }),
      text: a.text || t('sos_needs_help'),
      quoted: !!a.text,
      source,
      when: ended ? t('sos_ended') : t('sos_since', { ago: ago(now - (a.receivedAt || now), t) }),
      located: hasLocation(a) ? t('sos_located', { ago: ago(now - (a.locatedAt || now), t) }) : t('sos_no_location'),
      map: hasLocation(a) ? mapUrl(a.lat, a.lon) : null,
      ended,
      response: a.response || RESPONSE.NONE,
    };
  }

  const lib = { RESPONSE, mapUrl, ago, running, unseen, view };
  if (typeof window !== 'undefined' && window.meshup && window.MeshI18n) start();
  return lib;

  // ---------------------------------------------------------------- Oberfläche

  function start() {
    const api = window.meshup;
    const { t } = window.MeshI18n;
    /** Zuletzt gemeldete Notrufe. */
    let alerts = [];
    /** Hinweisfenster geschlossen bzw. beantwortet – die Leiste bleibt. */
    const dismissed = new Set();
    /** Gerade wird geantwortet (Knöpfe gesperrt). */
    const busy = new Set();
    let ticker = null;

    const layer = el('div', { id: 'sos-layer' });
    document.body.append(layer);

    api.onEvent((m) => {
      if (m && m.e === 'sos') update(m.alerts);
    });
    api.onState((st) => {
      if (st && st.connected) load();
      else update([]);
    });
    api.state().then((st) => {
      if (st && st.connected) load();
    });
    document.addEventListener('keydown', (e) => {
      const top = shown();
      if (e.key === 'Escape' && top) {
        dismissed.add(top.id);
        render();
      }
    });

    async function load() {
      try {
        const r = await api.rpc('sosAlerts');
        update(r.alerts);
      } catch {
        // Ältere App ohne Notruf: Es gibt nichts anzuzeigen.
      }
    }

    function update(list) {
      alerts = Array.isArray(list) ? list : [];
      render();
      if (running(alerts).length && !ticker) {
        ticker = setInterval(render, 30000);
      } else if (!running(alerts).length && ticker) {
        clearInterval(ticker);
        ticker = null;
      }
    }

    function shown() {
      return running(alerts).find((a) => !dismissed.has(a.id)) || null;
    }

    function render() {
      const now = Date.now();
      const active = running(alerts);
      const top = shown();
      layer.replaceChildren(
        ...active.slice(0, 3).map((a) => pill(a)),
        ...(top ? [dialog(top, now)] : []),
      );
    }

    function pill(a) {
      return el(
        'button',
        {
          class: 'sos-pill',
          title: t('sos_view'),
          onclick: () => {
            dismissed.delete(a.id);
            render();
          },
        },
        el('span', { class: 'sos-badge' }, 'SOS'),
        el('span', { class: 'sos-pill-text' }, t('sos_from', { name: a.name || '?' })),
      );
    }

    function dialog(a, now) {
      const v = view(a, now, t);
      const close = () => {
        dismissed.add(a.id);
        render();
      };
      const reply = (kind) => respond(a, kind);
      const answered =
        v.response === RESPONSE.COMING ? t('sos_replied_coming') : v.response === RESPONSE.SEEN ? t('sos_replied_seen') : null;
      return el(
        'div',
        { class: 'sos-overlay', role: 'alertdialog', 'aria-modal': 'true', 'aria-label': v.title },
        el(
          'div',
          { class: 'sos-dialog' },
          el(
            'div',
            { class: 'sos-head' },
            el('div', { class: 'sos-label' }, t('sos_title')),
            el('div', { class: 'sos-name' }, v.title),
            el('div', { class: 'sos-meta' }, `${v.when} · ${v.source}`),
          ),
          el('div', { class: v.quoted ? 'sos-text quoted' : 'sos-text' }, v.text),
          el('div', { class: 'sos-location' }, v.located),
          answered ? el('div', { class: 'sos-answered' }, answered) : null,
          el(
            'div',
            { class: 'sos-replies' },
            el(
              'button',
              { class: 'sos-outline', disabled: busy.has(a.id) || v.response >= RESPONSE.SEEN, onclick: () => reply('seen') },
              t('sos_seen'),
            ),
            el(
              'button',
              { class: 'sos-primary', disabled: busy.has(a.id) || v.response >= RESPONSE.COMING, onclick: () => reply('coming') },
              t('sos_coming'),
            ),
          ),
          el(
            'div',
            { class: 'sos-actions' },
            v.map ? el('button', { class: 'sos-secondary', onclick: () => api.openExternal(v.map) }, t('sos_open_map')) : null,
            el('span', { class: 'sos-spacer' }),
            el('button', { class: 'sos-secondary', onclick: close }, t('sos_close')),
          ),
        ),
      );
    }

    async function respond(a, kind) {
      busy.add(a.id);
      render();
      try {
        // Nicht „id“: Das ist die Nummer der Anfrage (main/link.js).
        await api.rpc('sosRespond', { sos: a.id, kind });
        a.response = Math.max(a.response || 0, kind === 'coming' ? RESPONSE.COMING : RESPONSE.SEEN);
        dismissed.add(a.id);
      } catch (e) {
        const toast = document.getElementById('toast');
        if (toast) {
          toast.textContent = t('sos_reply_failed', { error: String(e?.message || e) });
          toast.hidden = false;
          setTimeout(() => (toast.hidden = true), 5000);
        }
      } finally {
        busy.delete(a.id);
        render();
      }
    }

    function el(tag, props, ...children) {
      const node = document.createElement(tag);
      for (const [k, v] of Object.entries(props || {})) {
        if (v == null || v === false) continue;
        if (k === 'class') node.className = v;
        else if (k.startsWith('on')) node.addEventListener(k.slice(2), v);
        else node.setAttribute(k, v === true ? '' : v);
      }
      for (const c of children) {
        if (c == null || c === false) continue;
        node.append(c instanceof Node ? c : document.createTextNode(String(c)));
      }
      return node;
    }
  }
});

