/* Stills come from the playlist image, never from the hardware video plane. */
(function (root) {
  var DB = "playlisttv";
  var STORE = "frames";
  var MIN_STILL_BYTES = 8192;
  var MIN_LUMA_VARIANCE = 2;
  var memory = {};

  function open() {
    return new Promise(function (resolve, reject) {
      var request = indexedDB.open(DB, 1);
      request.onupgradeneeded = function () {
        var db = request.result;
        if (!db.objectStoreNames.contains(STORE)) db.createObjectStore(STORE);
      };
      request.onsuccess = function () { resolve(request.result); };
      request.onerror = function () { reject(request.error); };
    });
  }

  function keyOf(playlistId, entryKey) {
    return playlistId + "\u001f" + entryKey;
  }

  function lumaVariance(rgba) {
    var count = Math.floor(rgba.length / 4);
    if (!count) return 0;
    var sum = 0;
    var samples = new Array(count);
    var i;
    for (i = 0; i < count; i++) {
      var offset = i * 4;
      var luma = (rgba[offset] * 299 + rgba[offset + 1] * 587 + rgba[offset + 2] * 114) / 1000;
      samples[i] = luma;
      sum += luma;
    }
    var mean = sum / count;
    var square = 0;
    for (i = 0; i < count; i++) {
      var delta = samples[i] - mean;
      square += delta * delta;
    }
    return square / count;
  }

  /* A ~2 KB 640x360 canvas JPEG is the hardware plane, not a picture. */
  function usableBytes(bytes) {
    return !!(bytes && bytes.length >= MIN_STILL_BYTES);
  }

  function usableSamples(rgba) {
    return lumaVariance(rgba) >= MIN_LUMA_VARIANCE;
  }

  function dataUrlBytes(url) {
    var comma = url.indexOf(",");
    if (comma < 0) return new Uint8Array(0);
    var binary = atob(url.substring(comma + 1));
    var out = new Uint8Array(binary.length);
    var i;
    for (i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i);
    return out;
  }

  function asBlob(value) {
    if (!value) return null;
    if (typeof Blob !== "undefined" && value instanceof Blob) return value;
    if (typeof value === "string" && value.indexOf("data:image/") === 0) {
      var bytes = dataUrlBytes(value);
      if (!usableBytes(bytes)) return null;
      return new Blob([bytes], { type: "image/jpeg" });
    }
    return null;
  }

  function objectUrl(blob) {
    if (!blob || blob.size < MIN_STILL_BYTES) return "";
    return URL.createObjectURL(blob);
  }

  function put(playlistId, entryKey, blob) {
    if (!blob || blob.size < MIN_STILL_BYTES) return Promise.resolve(false);
    var key = keyOf(playlistId, entryKey);
    memory[key] = blob;
    return open().then(function (db) {
      return new Promise(function (resolve) {
        var tx = db.transaction(STORE, "readwrite");
        tx.objectStore(STORE).put(blob, key);
        tx.oncomplete = function () { resolve(true); };
        tx.onerror = function () { resolve(false); };
      });
    }).catch(function () { return false; });
  }

  function get(playlistId, entryKey) {
    var key = keyOf(playlistId, entryKey);
    if (memory[key]) return Promise.resolve(objectUrl(asBlob(memory[key])));
    return open().then(function (db) {
      return new Promise(function (resolve) {
        var tx = db.transaction(STORE, "readonly");
        var request = tx.objectStore(STORE).get(key);
        request.onsuccess = function () {
          var blob = asBlob(request.result);
          if (blob) memory[key] = blob;
          resolve(objectUrl(blob));
        };
        request.onerror = function () { resolve(""); };
      });
    }).catch(function () { return ""; });
  }

  root.PlaylistFrames = {
    get: get,
    put: put,
    keyOf: keyOf,
    usableBytes: usableBytes,
    usableSamples: usableSamples,
    lumaVariance: lumaVariance,
    MIN_STILL_BYTES: MIN_STILL_BYTES
  };
})(typeof window !== "undefined" ? window : global);
