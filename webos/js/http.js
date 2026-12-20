/* Inflate playlist bodies. Some servers gzip an .m3u8 even when asked for identity. */
(function (root) {
  function encodingOf(bytes, header) {
    if (bytes && bytes.length >= 2 && bytes[0] === 0x1f && bytes[1] === 0x8b) return "gzip";
    if (bytes && bytes.length >= 2 && bytes[0] === 0x78 && (bytes[1] === 0x01 || bytes[1] === 0x5e || bytes[1] === 0x9c || bytes[1] === 0xda)) {
      return "deflate";
    }
    return "";
  }

  function decodeBytes(bytes, header) {
    var kind = encodingOf(bytes, header);
    if (!kind) return Promise.resolve(new TextDecoder("utf-8").decode(bytes));
    return inflate(bytes, kind).catch(function () {
      if (kind !== "deflate") throw new Error("Could not decode the playlist");
      return inflate(bytes, "deflate-raw");
    });
  }

  function inflate(bytes, kind) {
    if (typeof DecompressionStream !== "function") {
      return Promise.reject(new Error("Could not decode the playlist"));
    }
    var stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream(kind));
    return new Response(stream).arrayBuffer().then(function (buf) {
      return new TextDecoder("utf-8").decode(new Uint8Array(buf));
    });
  }

  function fetchText(url, headers) {
    var requestHeaders = {};
    var name;
    if (headers) {
      for (name in headers) {
        if (headers.hasOwnProperty(name)) requestHeaders[name] = headers[name];
      }
    }
    return fetch(url, { headers: requestHeaders, cache: "no-store" }).then(function (response) {
      if (!response.ok) throw new Error("HTTP " + response.status);
      return response.arrayBuffer().then(function (buf) {
        return decodeBytes(new Uint8Array(buf), response.headers.get("content-encoding"));
      });
    });
  }

  function absolutize(text, base) {
    return String(text || "").split(/\r?\n/).map(function (line) {
      var trimmed = line.trim();
      if (!trimmed) return line;
      if (trimmed.charAt(0) !== "#") {
        try {
          return line.replace(trimmed, new URL(trimmed, base).toString());
        } catch (e) {
          return line;
        }
      }
      return line.replace(/URI="([^"]*)"/g, function (all, uri) {
        try {
          return 'URI="' + new URL(uri, base).toString() + '"';
        } catch (e) {
          return all;
        }
      });
    }).join("\n");
  }

  /* First variant in a master playlist, or "" when this file is already a media playlist. */
  function mediaPlaylistUrl(text, base) {
    var lines = String(text || "").split(/\r?\n/);
    var variant = false;
    var i;
    for (i = 0; i < lines.length; i++) {
      var line = lines[i].trim();
      if (line.indexOf("#EXT-X-STREAM-INF") === 0) {
        variant = true;
        continue;
      }
      if (!variant || !line || line.charAt(0) === "#") continue;
      try {
        return new URL(line, base).toString();
      } catch (e) {
        return "";
      }
    }
    return "";
  }

  root.PlaylistHttp = {
    encodingOf: encodingOf,
    decodeBytes: decodeBytes,
    fetchText: fetchText,
    absolutize: absolutize,
    mediaPlaylistUrl: mediaPlaylistUrl
  };
})(typeof window !== "undefined" ? window : global);
