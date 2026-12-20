"use strict";

/* QR Code, byte mode, error level M, versions 1–10. ISO/IEC 18004. */

var ECC = {
  1: { L: [[1, 26, 19]], M: [[1, 26, 16]], Q: [[1, 26, 13]], H: [[1, 26, 9]] },
  2: { L: [[1, 44, 34]], M: [[1, 44, 28]], Q: [[1, 44, 22]], H: [[1, 44, 16]] },
  3: { L: [[1, 70, 55]], M: [[1, 70, 44]], Q: [[2, 35, 17]], H: [[2, 35, 13]] },
  4: { L: [[1, 100, 80]], M: [[2, 50, 32]], Q: [[2, 50, 24]], H: [[4, 25, 9]] },
  5: { L: [[1, 134, 108]], M: [[2, 67, 43]], Q: [[2, 33, 15], [2, 34, 16]], H: [[2, 33, 11], [2, 34, 12]] },
  6: { L: [[2, 86, 68]], M: [[4, 43, 27]], Q: [[4, 43, 19]], H: [[4, 43, 15]] },
  7: { L: [[2, 98, 78]], M: [[4, 49, 31]], Q: [[2, 32, 14], [4, 33, 15]], H: [[4, 39, 13], [1, 40, 14]] },
  8: { L: [[2, 121, 97]], M: [[2, 60, 38], [2, 61, 39]], Q: [[4, 40, 18], [2, 41, 19]], H: [[4, 40, 14], [2, 41, 15]] },
  9: { L: [[2, 146, 116]], M: [[3, 58, 36], [2, 59, 37]], Q: [[4, 36, 16], [4, 37, 17]], H: [[4, 36, 12], [4, 37, 13]] },
  10: { L: [[2, 86, 68], [2, 87, 69]], M: [[4, 69, 43], [1, 70, 44]], Q: [[6, 43, 19], [2, 44, 20]], H: [[6, 43, 15], [2, 44, 16]] }
};

var ALIGN = {
  2: [6, 18],
  3: [6, 22],
  4: [6, 26],
  5: [6, 30],
  6: [6, 34],
  7: [6, 22, 38],
  8: [6, 24, 42],
  9: [6, 26, 46],
  10: [6, 28, 50]
};

var EXP = new Array(512);
var LOG = new Array(256);
(function () {
  var x = 1;
  var i;
  for (i = 0; i < 255; i++) {
    EXP[i] = x;
    LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
})();

function mul(a, b) {
  if (a === 0 || b === 0) return 0;
  return EXP[LOG[a] + LOG[b]];
}

var GENERATORS = {};
function generator(nsym) {
  if (GENERATORS[nsym]) return GENERATORS[nsym];
  var g = [1];
  var i;
  var j;
  for (i = 0; i < nsym; i++) {
    var next = new Array(g.length + 1);
    for (j = 0; j < next.length; j++) next[j] = 0;
    for (j = 0; j < g.length; j++) {
      next[j] ^= g[j];
      next[j + 1] ^= mul(g[j], EXP[i]);
    }
    g = next;
  }
  GENERATORS[nsym] = g;
  return g;
}

function rsRemainder(data, nsym) {
  var gen = generator(nsym);
  var res = data.slice();
  var i;
  var j;
  for (i = 0; i < nsym; i++) res.push(0);
  for (i = 0; i < data.length; i++) {
    var coef = res[i];
    if (coef === 0) continue;
    for (j = 0; j < gen.length; j++) res[i + j] ^= mul(gen[j], coef);
  }
  return res.slice(data.length);
}

function dataCodewords(version) {
  var groups = ECC[version].M;
  var n = 0;
  var i;
  for (i = 0; i < groups.length; i++) n += groups[i][0] * groups[i][2];
  return n;
}

function chooseVersion(length) {
  var version;
  for (version = 1; version <= 10; version++) {
    var countBits = version <= 9 ? 8 : 16;
    var bits = 4 + countBits + length * 8;
    var capacity = dataCodewords(version) * 8;
    if (bits <= capacity) return version;
  }
  return 0;
}

function pushBits(out, value, length) {
  var i;
  for (i = length - 1; i >= 0; i--) out.push((value >>> i) & 1);
}

function bytesOf(text) {
  var out = [];
  var i;
  for (i = 0; i < text.length; i++) {
    var code = text.charCodeAt(i);
    if (code > 0x7f) {
      // UTF-8
      var encoded = unescape(encodeURIComponent(text.charAt(i)));
      var j;
      for (j = 0; j < encoded.length; j++) out.push(encoded.charCodeAt(j));
    } else {
      out.push(code);
    }
  }
  return out;
}

function dataBits(text, version) {
  var bytes = bytesOf(text);
  var bits = [];
  pushBits(bits, 0x4, 4);
  pushBits(bits, bytes.length, version <= 9 ? 8 : 16);
  var i;
  for (i = 0; i < bytes.length; i++) pushBits(bits, bytes[i], 8);
  var capacity = dataCodewords(version) * 8;
  var term = Math.min(4, capacity - bits.length);
  pushBits(bits, 0, term);
  while (bits.length % 8 !== 0) bits.push(0);
  var pad = 0xec;
  while (bits.length < capacity) {
    pushBits(bits, pad, 8);
    pad = pad === 0xec ? 0x11 : 0xec;
  }
  var codewords = [];
  for (i = 0; i < bits.length; i += 8) {
    var value = 0;
    var b;
    for (b = 0; b < 8; b++) value = (value << 1) | bits[i + b];
    codewords.push(value);
  }
  return codewords;
}

function interleave(codewords, version) {
  var groups = ECC[version].M;
  var blocks = [];
  var offset = 0;
  var g;
  var i;
  for (g = 0; g < groups.length; g++) {
    var count = groups[g][0];
    var dataLen = groups[g][2];
    var eccLen = groups[g][1] - groups[g][2];
    for (i = 0; i < count; i++) {
      var data = codewords.slice(offset, offset + dataLen);
      offset += dataLen;
      blocks.push({ data: data, ecc: rsRemainder(data, eccLen) });
    }
  }
  var out = [];
  var maxData = 0;
  var maxEcc = 0;
  for (i = 0; i < blocks.length; i++) {
    if (blocks[i].data.length > maxData) maxData = blocks[i].data.length;
    if (blocks[i].ecc.length > maxEcc) maxEcc = blocks[i].ecc.length;
  }
  var k;
  for (k = 0; k < maxData; k++) {
    for (i = 0; i < blocks.length; i++) {
      if (k < blocks[i].data.length) out.push(blocks[i].data[k]);
    }
  }
  for (k = 0; k < maxEcc; k++) {
    for (i = 0; i < blocks.length; i++) {
      if (k < blocks[i].ecc.length) out.push(blocks[i].ecc[k]);
    }
  }
  var bits = [];
  for (i = 0; i < out.length; i++) pushBits(bits, out[i], 8);
  if (version >= 2 && version <= 6) {
    for (i = 0; i < 7; i++) bits.push(0);
  }
  return bits;
}

function blank(size) {
  var rows = [];
  var reserved = [];
  var r;
  var c;
  for (r = 0; r < size; r++) {
    rows.push(new Array(size));
    reserved.push(new Array(size));
    for (c = 0; c < size; c++) {
      rows[r][c] = 0;
      reserved[r][c] = false;
    }
  }
  return { modules: rows, reserved: reserved };
}

function set(grid, r, c, dark) {
  grid.modules[r][c] = dark ? 1 : 0;
  grid.reserved[r][c] = true;
}

function finder(grid, r, c) {
  var dr;
  var dc;
  for (dr = -1; dr <= 7; dr++) {
    for (dc = -1; dc <= 7; dc++) {
      var rr = r + dr;
      var cc = c + dc;
      if (rr < 0 || cc < 0 || rr >= grid.modules.length || cc >= grid.modules.length) continue;
      var dist = Math.max(Math.abs(dr - 3), Math.abs(dc - 3));
      var on = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6 && dist !== 2;
      // finder is 7x7 at (r,c). Separator is the -1 and 7 ring, left light.
      if (dr < 0 || dr > 6 || dc < 0 || dc > 6) set(grid, rr, cc, false);
      else set(grid, rr, cc, on);
    }
  }
}

function alignment(grid, r, c) {
  var dr;
  var dc;
  for (dr = -2; dr <= 2; dr++) {
    for (dc = -2; dc <= 2; dc++) {
      var dist = Math.max(Math.abs(dr), Math.abs(dc));
      set(grid, r + dr, c + dc, dist !== 1);
    }
  }
}

function functionPatterns(version) {
  var size = 17 + 4 * version;
  var grid = blank(size);
  finder(grid, 0, 0);
  finder(grid, 0, size - 7);
  finder(grid, size - 7, 0);
  var i;
  for (i = 0; i < size; i++) {
    if (!grid.reserved[6][i]) set(grid, 6, i, i % 2 === 0);
    if (!grid.reserved[i][6]) set(grid, i, 6, i % 2 === 0);
  }
  var pos = ALIGN[version] || [];
  var a;
  var b;
  if (pos.length) {
    var min = pos[0];
    var max = pos[pos.length - 1];
    for (a = 0; a < pos.length; a++) {
      for (b = 0; b < pos.length; b++) {
        var onFinder = (pos[a] === min && pos[b] === min) ||
          (pos[a] === min && pos[b] === max) ||
          (pos[a] === max && pos[b] === min);
        if (onFinder) continue;
        alignment(grid, pos[a], pos[b]);
      }
    }
  }
  // Format info areas, reserved before data placement. Dark module too.
  for (i = 0; i < 9; i++) {
    if (!grid.reserved[8][i]) grid.reserved[8][i] = true;
    if (!grid.reserved[i][8]) grid.reserved[i][8] = true;
  }
  for (i = 0; i < 8; i++) {
    grid.reserved[8][size - 1 - i] = true;
    grid.reserved[size - 1 - i][8] = true;
  }
  if (version >= 7) {
    var r;
    var c;
    for (r = 0; r < 6; r++) {
      for (c = 0; c < 3; c++) {
        grid.reserved[r][size - 11 + c] = true;
        grid.reserved[size - 11 + c][r] = true;
      }
    }
  }
  return grid;
}

function placeData(grid, bits) {
  var size = grid.modules.length;
  var index = 0;
  var col;
  var upward = true;
  for (col = size - 1; col > 0; col -= 2) {
    if (col === 6) col--;
    var i;
    for (i = 0; i < size; i++) {
      var row = upward ? size - 1 - i : i;
      var k;
      for (k = 0; k < 2; k++) {
        var c = col - k;
        if (grid.reserved[row][c]) continue;
        grid.modules[row][c] = index < bits.length && bits[index] ? 1 : 0;
        index++;
      }
    }
    upward = !upward;
  }
}

function maskOf(mask, row, col) {
  switch (mask) {
    case 0: return (row + col) % 2 === 0;
    case 1: return row % 2 === 0;
    case 2: return col % 3 === 0;
    case 3: return (row + col) % 3 === 0;
    case 4: return (Math.floor(row / 2) + Math.floor(col / 3)) % 2 === 0;
    case 5: return ((row * col) % 2) + ((row * col) % 3) === 0;
    case 6: return (((row * col) % 2) + ((row * col) % 3)) % 2 === 0;
    default: return (((row + col) % 2) + ((row * col) % 3)) % 2 === 0;
  }
}

function applyMask(grid, mask) {
  var size = grid.modules.length;
  var copy = [];
  var r;
  var c;
  for (r = 0; r < size; r++) {
    copy.push(grid.modules[r].slice());
    for (c = 0; c < size; c++) {
      if (grid.reserved[r][c]) continue;
      if (maskOf(mask, r, c)) copy[r][c] ^= 1;
    }
  }
  return copy;
}

function formatBits(mask) {
  // Level M is 00.
  var data = mask & 7;
  var rem = data << 10;
  var i;
  for (i = 14; i >= 10; i--) {
    if ((rem >>> i) & 1) rem ^= 0x537 << (i - 10);
  }
  return ((data << 10) | (rem & 0x3ff)) ^ 0x5412;
}

function versionBits(version) {
  var rem = version << 12;
  var i;
  for (i = 17; i >= 12; i--) {
    if ((rem >>> i) & 1) rem ^= 0x1f25 << (i - 12);
  }
  return (version << 12) | (rem & 0xfff);
}

function writeFormat(modules, mask) {
  var size = modules.length;
  var bits = formatBits(mask);
  var i;
  var positionsA = [[0, 8], [1, 8], [2, 8], [3, 8], [4, 8], [5, 8], [7, 8], [8, 8]];
  var positionsB = [[8, 7], [8, 5], [8, 4], [8, 3], [8, 2], [8, 1], [8, 0]];
  // LSB of format at (8,0) horizontally after the timing skip, and vertically.
  // Spec order matches segno: vertical top bits 0..7 with a skip at the timing row,
  // horizontal bits 14..7.
  for (i = 0; i < 8; i++) {
    var vbit = (bits >> i) & 1;
    var hbit = (bits >> (14 - i)) & 1;
    var vrow = i < 6 ? i : i + 1;
    var hcol = i < 6 ? i : i + 1;
    if (i === 6) hcol = 7;
    modules[vrow][8] = vbit;
    modules[8][hcol] = hbit;
    modules[8][size - 1 - i] = vbit;
    modules[size - 1 - i][8] = hbit;
  }
  modules[size - 8][8] = 1;
}

function writeVersion(modules, version) {
  if (version < 7) return;
  var size = modules.length;
  var bits = versionBits(version);
  var i;
  for (i = 0; i < 6; i++) {
    var b0 = (bits >> (i * 3)) & 1;
    var b1 = (bits >> (i * 3 + 1)) & 1;
    var b2 = (bits >> (i * 3 + 2)) & 1;
    modules[size - 11][i] = b0;
    modules[size - 10][i] = b1;
    modules[size - 9][i] = b2;
    modules[i][size - 11] = b0;
    modules[i][size - 10] = b1;
    modules[i][size - 9] = b2;
  }
}

function penalty(modules) {
  var size = modules.length;
  var score = 0;
  var r;
  var c;
  var run;
  var color;
  for (r = 0; r < size; r++) {
    run = 1;
    color = modules[r][0];
    for (c = 1; c < size; c++) {
      if (modules[r][c] === color) {
        run++;
      } else {
        if (run >= 5) score += 3 + (run - 5);
        color = modules[r][c];
        run = 1;
      }
    }
    if (run >= 5) score += 3 + (run - 5);
  }
  for (c = 0; c < size; c++) {
    run = 1;
    color = modules[0][c];
    for (r = 1; r < size; r++) {
      if (modules[r][c] === color) run++;
      else {
        if (run >= 5) score += 3 + (run - 5);
        color = modules[r][c];
        run = 1;
      }
    }
    if (run >= 5) score += 3 + (run - 5);
  }
  for (r = 0; r < size - 1; r++) {
    for (c = 0; c < size - 1; c++) {
      var v = modules[r][c];
      if (v === modules[r][c + 1] && v === modules[r + 1][c] && v === modules[r + 1][c + 1]) score += 3;
    }
  }
  function finderLike(line) {
    var extra = 0;
    var pattern = [1, 0, 1, 1, 1, 0, 1];
    var i;
    var j;
    for (i = 0; i <= line.length - 7; i++) {
      var match = true;
      for (j = 0; j < 7; j++) if (line[i + j] !== pattern[j]) match = false;
      if (!match) continue;
      var left = true;
      for (j = 1; j <= 4; j++) {
        if (i - j < 0 || line[i - j] !== 0) left = false;
      }
      var right = true;
      for (j = 1; j <= 4; j++) {
        if (i + 6 + j >= line.length || line[i + 6 + j] !== 0) right = false;
      }
      if (left || right) extra += 40;
    }
    return extra;
  }
  for (r = 0; r < size; r++) score += finderLike(modules[r]);
  for (c = 0; c < size; c++) {
    var col = [];
    for (r = 0; r < size; r++) col.push(modules[r][c]);
    score += finderLike(col);
  }
  var dark = 0;
  for (r = 0; r < size; r++) {
    for (c = 0; c < size; c++) dark += modules[r][c];
  }
  var percent = (dark * 100) / (size * size);
  var k = Math.floor(Math.abs(percent - 50) / 5);
  score += k * 10;
  return score;
}

function matrix(text) {
  var version = chooseVersion(bytesOf(text).length);
  if (!version) throw new Error("URL is too long for a QR code");
  var bits = interleave(dataBits(text, version), version);
  var grid = functionPatterns(version);
  placeData(grid, bits);
  var best = null;
  var bestScore = Infinity;
  var bestMask = 0;
  var mask;
  for (mask = 0; mask < 8; mask++) {
    var modules = applyMask(grid, mask);
    writeFormat(modules, mask);
    writeVersion(modules, version);
    var score = penalty(modules);
    if (score < bestScore) {
      bestScore = score;
      best = modules;
      bestMask = mask;
    }
  }
  return { size: best.length, modules: best, version: version, mask: bestMask };
}

var api = { matrix: matrix };

if (typeof module !== "undefined" && module.exports) module.exports = api;
if (typeof window !== "undefined") window.Qr = api;
