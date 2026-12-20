/* M3U parsing. Stable key is tvg-id, else the EXTINF name, else a hash of the URL. */
(function (root) {
  function sha256Hex(text) {
    // Synchronous SHA-256 is not available; use a short stable FNV-style hash for the fallback key.
    // The browser crypto API is async. A non-crypto hash is enough to tell two URLs apart.
    var h1 = 0x811c9dc5;
    var i;
    for (i = 0; i < text.length; i++) {
      h1 ^= text.charCodeAt(i);
      h1 = Math.imul(h1, 0x01000193);
    }
    var hex = (h1 >>> 0).toString(16);
    while (hex.length < 8) hex = "0" + hex;
    return hex;
  }

  function splitExtInf(body) {
    var quote = null;
    var i;
    for (i = 0; i < body.length; i++) {
      var c = body.charAt(i);
      if (quote) {
        if (c === quote) quote = null;
      } else if (c === '"' || c === "'") {
        quote = c;
      } else if (c === ",") {
        return { meta: body.substring(0, i).trim(), name: body.substring(i + 1).trim() };
      }
    }
    return { meta: body.trim(), name: "" };
  }

  function attrsOf(meta) {
    var space = meta.search(/\s/);
    var attrText = space < 0 ? "" : meta.substring(space + 1);
    var re = /([A-Za-z0-9-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s,]+))/g;
    var attrs = {};
    var match;
    while ((match = re.exec(attrText))) {
      var value = match[2] != null ? match[2] : match[3] != null ? match[3] : match[4] || "";
      attrs[match[1].toLowerCase()] = value.trim();
    }
    return attrs;
  }

  function uniqueKey(base, used) {
    var key = base.length > 240 ? base.substring(0, 80) + "#" + sha256Hex(base) : base;
    if (!used[key]) {
      used[key] = true;
      return key;
    }
    var n = 2;
    while (true) {
      var candidate = key + "#" + n;
      if (!used[candidate]) {
        used[candidate] = true;
        return candidate;
      }
      n++;
    }
  }

  function resolveUrl(base, raw) {
    var trimmed = (raw || "").trim();
    if (!trimmed) return null;
    try {
      var url = base ? new URL(trimmed, base) : new URL(trimmed);
      var scheme = (url.protocol || "").replace(":", "").toLowerCase();
      if (scheme !== "http" && scheme !== "https" && scheme !== "rtsp" && scheme !== "rtsps") return null;
      return url.toString();
    } catch (e) {
      return null;
    }
  }

  function parse(text, playlistUrl) {
    var used = {};
    var out = [];
    var pending = null;
    var stickyGroup = "";
    var lines = String(text || "").replace(/^\uFEFF/, "").split("\n");
    var i;
    for (i = 0; i < lines.length; i++) {
      var line = lines[i].trim();
      if (!line) continue;
      if (line.toUpperCase().indexOf("#EXTGRP:") === 0) {
        stickyGroup = line.substring(8).trim();
        continue;
      }
      if (line.toUpperCase().indexOf("#EXTINF:") === 0) {
        var parts = splitExtInf(line.substring(line.indexOf(":") + 1));
        var attrs = attrsOf(parts.meta);
        pending = {
          tvgId: attrs["tvg-id"] || "",
          tvgName: attrs["tvg-name"] || "",
          name: parts.name,
          group: attrs["group-title"] || "",
          logo: attrs["tvg-logo"] || "",
          snapshot: attrs["tvg-snapshot"] || "",
          number: attrs["tvg-chno"] || ""
        };
        continue;
      }
      if (line.charAt(0) === "#") continue;
      if (!pending) continue;
      var ext = pending;
      pending = null;
      var url = resolveUrl(playlistUrl, line);
      if (!url) continue;
      var explicit = ext.name || ext.tvgName;
      var baseKey = ext.tvgId || explicit || "u" + sha256Hex(url);
      var group = ext.group || stickyGroup || "";
      out.push({
        key: uniqueKey(baseKey, used),
        name: explicit || ext.tvgId || "Channel",
        group: group,
        logo: ext.logo ? resolveUrl(playlistUrl, ext.logo) : "",
        snapshot: ext.snapshot ? resolveUrl(playlistUrl, ext.snapshot) : "",
        number: ext.number,
        url: url
      });
    }
    return out;
  }

  function assignNumbers(entries) {
    var used = {};
    var i;
    for (i = 0; i < entries.length; i++) {
      var raw = parseInt(entries[i].number, 10);
      if (raw > 0 && !used[raw]) {
        entries[i].displayNumber = String(raw);
        used[raw] = true;
      } else {
        entries[i].displayNumber = "";
      }
    }
    var next = 1;
    for (i = 0; i < entries.length; i++) {
      if (entries[i].displayNumber) continue;
      while (used[next]) next++;
      entries[i].displayNumber = String(next);
      used[next] = true;
      next++;
    }
    return entries;
  }

  function kindOf(url) {
    var value = String(url || "").toLowerCase();
    if (value.indexOf("rtsp://") === 0 || value.indexOf("rtsps://") === 0) return "rtsp";
    if (/[.]mpd([?#]|$)/.test(value)) return "dash";
    if (/[.]m3u8([?#]|$)/.test(value)) return "hls";
    if (/[.](mjpg|mjpeg)([?#]|$)/.test(value)) return "mjpeg";
    return "file";
  }

  root.PlaylistM3u = {
    parse: parse,
    assignNumbers: assignNumbers,
    kindOf: kindOf
  };
})(window);
