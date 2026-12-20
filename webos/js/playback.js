/* HLS manifests are fetched and inflated here. A gzipped .m3u8 is never given to <video>. */
(function (root) {
  var hlsLoad = null;

  function loadHls() {
    if (window.Hls) return Promise.resolve(window.Hls);
    if (hlsLoad) return hlsLoad;
    hlsLoad = new Promise(function (resolve, reject) {
      var script = document.createElement("script");
      script.src = "lib/hls.min.js";
      script.onload = function () { resolve(window.Hls); };
      script.onerror = function () { reject(new Error("hls.js")); };
      document.head.appendChild(script);
    });
    return hlsLoad;
  }

  function nativeHls() {
    var video = document.createElement("video");
    return video.canPlayType("application/vnd.apple.mpegurl") !== "";
  }

  function headerMap(playlist) {
    var map = {};
    var lines = String(playlist.headers || "").split("\n");
    var i;
    for (i = 0; i < lines.length; i++) {
      var line = lines[i].trim();
      if (!line) continue;
      var colon = line.indexOf(":");
      if (colon <= 0) continue;
      var name = line.substring(0, colon).trim();
      var value = line.substring(colon + 1).trim();
      if (!name) continue;
      map[name] = value;
    }
    if ((playlist.user || playlist.password) && !map.Authorization && !map.authorization) {
      map.Authorization = "Basic " + btoa(unescape(encodeURIComponent(playlist.user + ":" + playlist.password)));
    }
    return map;
  }

  function hasCustomHeaders(map) {
    var key;
    for (key in map) {
      if (!map.hasOwnProperty(key)) continue;
      if (key.toLowerCase() !== "authorization") return true;
      if (map[key].indexOf("Basic ") !== 0) return true;
    }
    return false;
  }

  function applyBasic(playlist, streamUrl) {
    if (!playlist.user && !playlist.password) return streamUrl;
    try {
      var home = new URL(playlist.url);
      var target = new URL(streamUrl);
      if (target.host !== home.host) return streamUrl;
      if (target.username) return streamUrl;
      target.username = playlist.user || "";
      target.password = playlist.password || "";
      return target.toString();
    } catch (e) {
      return streamUrl;
    }
  }

  function isPlaylistRequest(context) {
    var type = context && context.type;
    return context && (context.responseType === "text" || type === "manifest" || type === "level" || type === "audioTrack" || type === "subtitleTrack");
  }

  function emptyStats() {
    return {
      aborted: false,
      loaded: 0,
      retry: 0,
      total: 0,
      chunkCount: 1,
      bwEstimate: 0,
      loading: { start: 0, first: 0, end: 0 },
      parsing: { start: 0, end: 0 },
      buffering: { start: 0, first: 0, end: 0 }
    };
  }

  function decodingLoader(headers) {
    function Loader() {
      this.aborted = false;
      this.xhr = null;
      this.stats = emptyStats();
    }
    Loader.prototype.load = function (context, config, callbacks) {
      var self = this;
      var now = typeof performance !== "undefined" ? performance.now() : Date.now();
      self.stats.loading.start = now;
      if (isPlaylistRequest(context)) {
        PlaylistHttp.fetchText(context.url, headers).then(function (text) {
          if (self.aborted) return;
          var end = typeof performance !== "undefined" ? performance.now() : Date.now();
          self.stats.loading.first = self.stats.loading.start;
          self.stats.loading.end = end;
          self.stats.loaded = text.length;
          self.stats.total = text.length;
          callbacks.onSuccess({ url: context.url, data: text, code: 200 }, self.stats, context, null);
        }).catch(function (error) {
          if (self.aborted) return;
          callbacks.onError({ code: 0, text: error && error.message ? error.message : "playlist" }, context, null, self.stats);
        });
        return;
      }
      var xhr = new XMLHttpRequest();
      self.xhr = xhr;
      xhr.open("GET", context.url, true);
      xhr.responseType = context.responseType || "arraybuffer";
      var name;
      for (name in headers) {
        if (headers.hasOwnProperty(name)) {
          try { xhr.setRequestHeader(name, headers[name]); } catch (e) { /* forbidden header */ }
        }
      }
      xhr.onload = function () {
        if (self.aborted) return;
        self.stats.loading.first = self.stats.loading.start;
        self.stats.loading.end = typeof performance !== "undefined" ? performance.now() : Date.now();
        var data = xhr.response;
        self.stats.loaded = data && data.byteLength ? data.byteLength : 0;
        self.stats.total = self.stats.loaded;
        callbacks.onSuccess({ url: xhr.responseURL || context.url, data: data, code: xhr.status }, self.stats, context, xhr);
      };
      xhr.onerror = function () {
        if (self.aborted) return;
        callbacks.onError({ code: xhr.status, text: "request failed" }, context, xhr, self.stats);
      };
      xhr.send();
    };
    Loader.prototype.abort = function () {
      this.aborted = true;
      if (this.xhr) this.xhr.abort();
    };
    Loader.prototype.destroy = function () { this.abort(); };
    return Loader;
  }

  function unwrappedPlaylist(url, headers) {
    return PlaylistHttp.fetchText(url, headers).then(function (text) {
      var media = PlaylistHttp.mediaPlaylistUrl(text, url);
      if (!media) return PlaylistHttp.absolutize(text, url);
      return PlaylistHttp.fetchText(media, headers).then(function (mediaText) {
        return PlaylistHttp.absolutize(mediaText, media);
      });
    });
  }

  function create(video, image) {
    var hls = null;
    var generation = 0;
    var blobUrl = "";

    function revokeBlob() {
      if (!blobUrl) return;
      URL.revokeObjectURL(blobUrl);
      blobUrl = "";
    }

    function stop() {
      generation++;
      if (hls) {
        hls.destroy();
        hls = null;
      }
      revokeBlob();
      video.removeAttribute("src");
      video.load();
      image.removeAttribute("src");
    }

    function playBlob(text) {
      revokeBlob();
      video.dataset.live = text.indexOf("#EXT-X-ENDLIST") < 0 ? "1" : "0";
      var blob = new Blob([text], { type: "application/vnd.apple.mpegurl" });
      blobUrl = URL.createObjectURL(blob);
      video.removeAttribute("crossorigin");
      video.src = blobUrl;
      return video.play().catch(function () {});
    }

    function startHls(gen, url, headers) {
      return loadHls().then(function (Hls) {
        if (gen !== generation) return;
        if (!Hls || !Hls.isSupported()) return playUnwrapped(gen, url, headers);
        video.crossOrigin = "anonymous";
        hls = new Hls({
          enableWorker: false,
          loader: decodingLoader(headers),
          xhrSetup: function (xhr) {
            var name;
            for (name in headers) {
              if (headers.hasOwnProperty(name)) xhr.setRequestHeader(name, headers[name]);
            }
          }
        });
        var fellBack = false;
        hls.loadSource(url);
        hls.attachMedia(video);
        hls.on(Hls.Events.LEVEL_LOADED, function (event, data) {
          video.dataset.live = data && data.details && data.details.live ? "1" : "0";
        });
        hls.on(Hls.Events.ERROR, function (event, data) {
          if (gen !== generation || !data || !data.fatal || fellBack) return;
          fellBack = true;
          if (hls) {
            hls.destroy();
            hls = null;
          }
          playUnwrapped(gen, url, headers).catch(function () {
            if (gen === generation) video.dispatchEvent(new Event("error"));
          });
        });
        return video.play().catch(function () {});
      }).catch(function () {
        if (gen !== generation) return;
        return playUnwrapped(gen, url, headers);
      });
    }

    function playUnwrapped(gen, url, headers) {
      return unwrappedPlaylist(url, headers).then(function (text) {
        if (gen !== generation) return;
        if (text.indexOf("#EXTM3U") < 0) throw new Error("Could not read the playlist");
        return playBlob(text);
      });
    }

    function start(kind, url, headers) {
      var gen = ++generation;
      if (hls) {
        hls.destroy();
        hls = null;
      }
      revokeBlob();
      image.removeAttribute("src");
      video.removeAttribute("src");
      if (kind === "mjpeg") {
        image.src = url;
        return Promise.resolve();
      }
      if (kind === "hls") return startHls(gen, url, headers || {});
      video.removeAttribute("crossorigin");
      video.src = url;
      return video.play().catch(function () {});
    }

    return { start: start, stop: stop };
  }

  root.PlaylistPlayback = {
    create: create,
    headerMap: headerMap,
    hasCustomHeaders: hasCustomHeaders,
    applyBasic: applyBasic,
    nativeHls: nativeHls
  };
})(window);
