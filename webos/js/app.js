(function () {
  var LABEL_HIDE_MS = 3000;
  var FRAME_FIRST_MS = 1000;
  var FRAME_EVERY_MS = 45000;
  var RETRY_MAX_MS = 15000;
  // Live cells a grid plays at once on this TV. Measured; see the README.
  var GRID_LIVE_MAX = 4;

  // Cells that play live at once. localStorage "playlisttv.gridLiveMax" overrides it for testing.
  function gridLiveMax() {
    var raw = 0;
    try { raw = parseInt(localStorage.getItem("playlisttv.gridLiveMax"), 10); } catch (e) { raw = 0; }
    return raw >= 1 && raw <= 16 ? raw : GRID_LIVE_MAX;
  }

  var home = document.getElementById("home");
  var playerScreen = document.getElementById("player");
  var setupScreen = document.getElementById("setup");
  var groups = document.getElementById("groups");
  var homeStatus = document.getElementById("home-status");
  var video = document.getElementById("video");
  var mjpeg = document.getElementById("mjpeg");
  var label = document.getElementById("label");
  var statusEl = document.getElementById("status");
  var digitsEl = document.getElementById("digits");
  var engine = PlaylistPlayback.create(video, mjpeg);
  var qrCanvas = document.getElementById("qr");
  var qrSmall = document.getElementById("qr-small");
  var setupUrl = document.getElementById("setup-url");
  var overlayUrl = document.getElementById("qr-overlay-url");
  var overlay = document.getElementById("qr-overlay");
  var toastEl = document.getElementById("toast");
  var tvFields = document.getElementById("tv-fields");
  var tvPicks = document.getElementById("tv-picks");
  var tvStatus = document.getElementById("tv-status");
  var layouts = { layouts: [] };
  var gridPlayer = PlaylistGridPlayer.create(document.getElementById("grid"), {
    playlistOf: function (entry) { return currentPlaylist(entry); },
    resolveUrl: function (playlist, entry, refresh) { return resolveEntryUrl(playlist, entry, refresh); },
    stillFor: function (entry) { return gridStill(entry); },
    liveMax: gridLiveMax,
    labelMs: LABEL_HIDE_MS
  });
  var schema = [];
  var editingId = null;
  var adding = false;
  var knownChannels = [];
  var toastTimer = 0;
  var okDown = 0;
  var overlayOpen = false;

  var screen = "home";
  var sections = [];
  var flat = [];
  var playingIndex = -1;
  var generation = 0;
  var retryMs = 1000;
  var retryTimer = 0;
  var labelTimer = 0;
  var frameTimer = 0;
  var frameRepeat = 0;
  var stallTimer = 0;
  var digitTimer = 0;
  var digits = "";
  var pendingPlay = null;

  function show(next) {
    screen = next;
    home.className = "screen" + (next === "home" ? " active" : "");
    playerScreen.className = "screen" + (next === "player" ? " active" : "");
    setupScreen.className = "screen" + (next === "setup" ? " active" : "");
    if (next !== "player") closeOverlay();
  }

  function focusables() {
    var root = screen === "home" ? home : screen === "setup" ? setupScreen : null;
    if (!root) return [];
    return Array.prototype.slice.call(root.querySelectorAll("button, input, textarea")).filter(function (el) {
      return el.offsetParent !== null;
    });
  }

  function moveFocus(dx, dy) {
    var items = focusables();
    var current = document.activeElement;
    if (!current || items.indexOf(current) < 0) {
      if (items[0]) items[0].focus();
      return;
    }
    var rect = current.getBoundingClientRect();
    var cx = rect.left + rect.width / 2;
    var cy = rect.top + rect.height / 2;
    var best = null;
    var bestScore = Infinity;
    var i;
    for (i = 0; i < items.length; i++) {
      if (items[i] === current) continue;
      var r = items[i].getBoundingClientRect();
      var x = r.left + r.width / 2 - cx;
      var y = r.top + r.height / 2 - cy;
      if (dx && Math.sign(x) !== dx) continue;
      if (dy && Math.sign(y) !== dy) continue;
      if (dx && Math.abs(y) > Math.abs(x) * 1.2) continue;
      if (dy && Math.abs(x) > Math.abs(y) * 1.2) continue;
      var score = x * x + y * y;
      if (score < bestScore) {
        bestScore = score;
        best = items[i];
      }
    }
    if (best) best.focus();
  }

  function launchParams() {
    var fromPalm = null;
    try {
      if (window.PalmSystem && PalmSystem.launchParams) fromPalm = JSON.parse(PalmSystem.launchParams);
    } catch (e) {
      fromPalm = null;
    }
    if (fromPalm && fromPalm.playlist) return fromPalm;
    var query = new URLSearchParams(window.location.search);
    if (!query.get("playlist")) return fromPalm;
    return {
      playlist: query.get("playlist"),
      name: query.get("name") || "",
      cache: query.get("cache"),
      user: query.get("user") || "",
      password: query.get("password") || "",
      headers: query.get("headers") || "",
      play: query.get("play"),
      channel: query.get("channel") || ""
    };
  }

  function applyLaunch(params) {
    if (!params) return;
    PlaylistStore.upsertFromParams(params);
    if (params.channel) pendingPlay = { channel: String(params.channel) };
    else if (params.play === true || params.play === "1" || params.play === "true") pendingPlay = { channel: "" };
  }

  function fetchPlaylist(playlist) {
    return PlaylistHttp.fetchText(playlist.url, PlaylistPlayback.headerMap(playlist));
  }

  function resolveEntryUrl(playlist, entry, refresh) {
    if (playlist.cache && !refresh) {
      var cached = PlaylistStore.cachedUrl(playlist.id, entry.key);
      if (cached) return Promise.resolve(cached);
    }
    return fetchPlaylist(playlist).then(function (text) {
      var parsed = PlaylistM3u.parse(text, playlist.url);
      var found = null;
      var i;
      for (i = 0; i < parsed.length; i++) {
        if (parsed[i].key === entry.key) found = parsed[i];
      }
      if (!found) throw new Error("Channel is not in the playlist");
      if (playlist.cache) PlaylistStore.putCachedUrl(playlist.id, entry.key, found.url);
      return found.url;
    });
  }

  function renderHome() {
    groups.innerHTML = "";
    if (!sections.length) {
      homeStatus.textContent = PlaylistStore.list().length ? "No channels yet." : "No playlists yet.";
      document.getElementById("open-settings").focus();
      return;
    }
    var count = flat.length;
    homeStatus.textContent = count + (count === 1 ? " channel" : " channels");
    var first = null;
    sections.forEach(function (section) {
      var block = document.createElement("div");
      block.className = "section";
      var title = document.createElement("h2");
      title.textContent = section.name || section.host || "Playlist";
      block.appendChild(title);
      if (section.error) {
        var note = document.createElement("p");
        note.className = "note";
        note.textContent = section.error;
        block.appendChild(note);
      }
      var row = document.createElement("div");
      row.className = "row";
      section.entries.forEach(function (entry) {
        var button = document.createElement("button");
        button.type = "button";
        button.className = "tile";
        button.setAttribute("data-index", String(entry.flatIndex));
        var frame = document.createElement("span");
        frame.className = "frame";
        var still = document.createElement("img");
        still.className = "still";
        still.alt = "";
        var card = document.createElement("span");
        card.className = "card";
        var num = document.createElement("span");
        num.className = "num";
        num.textContent = entry.displayNumber;
        var nm = document.createElement("span");
        nm.className = "nm";
        nm.textContent = entry.name;
        card.appendChild(num);
        card.appendChild(nm);
        frame.appendChild(still);
        frame.appendChild(card);
        var caption = document.createElement("span");
        caption.className = "caption";
        caption.textContent = entry.displayNumber + "  " + entry.name + (entry.favorite ? "  ★" : "");
        button.appendChild(frame);
        button.appendChild(caption);
        button.addEventListener("click", function () { playIndex(entry.flatIndex); });
        row.appendChild(button);
        if (!first) first = button;
        showStoredStill(button, entry).then(function (shown) {
          if (!shown) refreshStill(entry, false);
        });
      });
      block.appendChild(row);
      groups.appendChild(block);
    });
    if (screen === "home" && first) first.focus();
  }

  function paintTile(button, url) {
    var still = button.querySelector(".still");
    var card = button.querySelector(".card");
    if (!still || !card) return;
    if (!url) {
      still.removeAttribute("src");
      still.style.display = "none";
      card.style.display = "";
      return;
    }
    still.onload = function () {
      if (!still.getAttribute("src")) return;
      still.style.display = "block";
      card.style.display = "none";
    };
    still.onerror = function () {
      still.style.display = "none";
      card.style.display = "";
    };
    still.style.display = "none";
    card.style.display = "";
    still.src = url;
  }

  function stillSource(entry) {
    return entry.snapshot || entry.logo || "";
  }

  function cacheBust(url) {
    try {
      var parsed = new URL(url);
      parsed.searchParams.set("_", String(Date.now()));
      return parsed.toString();
    } catch (e) {
      return url;
    }
  }

  function stillHeaders(entry, url) {
    var playlist = currentPlaylist(entry);
    if (!playlist) return {};
    try {
      if (new URL(url).host !== new URL(playlist.url).host) return {};
    } catch (e) {
      return {};
    }
    return PlaylistPlayback.headerMap(playlist);
  }

  function showStoredStill(button, entry) {
    return PlaylistFrames.get(entry.playlistId, entry.key).then(function (url) {
      if (!url) return false;
      paintTile(button, url);
      return true;
    });
  }

  function channelId(entry) {
    return entry.playlistId + ":" + entry.key;
  }

  function arrange(rows) {
    var prefs = PlaylistStore.prefs();
    var rank = {};
    var i;
    for (i = 0; i < prefs.order.length; i++) if (rank[prefs.order[i]] == null) rank[prefs.order[i]] = i;
    var hidden = {};
    var favorite = {};
    for (i = 0; i < prefs.hidden.length; i++) hidden[prefs.hidden[i]] = true;
    for (i = 0; i < prefs.favorite.length; i++) favorite[prefs.favorite[i]] = true;
    rows.forEach(function (entry) {
      var id = channelId(entry);
      entry.channelId = id;
      entry.hidden = !!hidden[id];
      entry.favorite = !!favorite[id];
    });
    var known = [];
    var rest = [];
    rows.forEach(function (entry) {
      if (rank[entry.channelId] == null) rest.push(entry);
      else known.push(entry);
    });
    known.sort(function (a, b) { return rank[a.channelId] - rank[b.channelId]; });
    return known.concat(rest);
  }

  function drawQr(canvas, text) {
    if (!canvas || !window.Qr || !text) return;
    var code = window.Qr.matrix(text);
    var size = canvas.width;
    var quiet = 4;
    var cells = code.size + quiet * 2;
    var scale = Math.floor(size / cells) || 1;
    var ctx = canvas.getContext("2d");
    ctx.fillStyle = "#101318";
    ctx.fillRect(0, 0, size, size);
    ctx.fillStyle = "#f2f4f7";
    var offset = Math.floor((size - scale * cells) / 2);
    var r;
    var c;
    for (r = 0; r < code.size; r++) {
      for (c = 0; c < code.size; c++) {
        if (!code.modules[r][c]) continue;
        ctx.fillRect(offset + (c + quiet) * scale, offset + (r + quiet) * scale, scale, scale);
      }
    }
  }

  function paintQr() {
    var url = SetupLink.pageUrl();
    setupUrl.textContent = url || "Connecting…";
    overlayUrl.textContent = url || "";
    drawQr(qrCanvas, url);
    drawQr(qrSmall, url);
  }

  function tvToast(text) {
    toastEl.hidden = false;
    toastEl.textContent = text;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { toastEl.hidden = true; }, 5000);
  }

  function pushSetup() {
    SetupLink.push({
      playlists: PlaylistStore.list(),
      prefs: PlaylistStore.prefs(),
      channels: knownChannels.map(function (entry) {
        return {
          key: entry.channelId,
          name: entry.name,
          number: entry.displayNumber,
          group: entry.group || "",
          playlistId: entry.playlistId,
          grid: !!entry.isGrid
        };
      }),
      grids: PlaylistStore.grids(),
      liveMax: gridLiveMax(),
      now: playingIndex >= 0 && flat[playingIndex] ? {
        key: flat[playingIndex].channelId,
        name: flat[playingIndex].name,
        number: flat[playingIndex].displayNumber
      } : null
    });
  }

  function playChannelId(id) {
    var i;
    for (i = 0; i < flat.length; i++) if (flat[i].channelId === id) {
      playIndex(i);
      return;
    }
  }

  function openSetup() {
    renderTvForm();
    show("setup");
    paintQr();
    var first = setupScreen.querySelector("input, button");
    if (first) first.focus();
  }

  function closeOverlay() {
    overlayOpen = false;
    overlay.classList.remove("show");
  }

  function toggleOverlay() {
    overlayOpen = !overlayOpen;
    overlay.classList.toggle("show", overlayOpen);
    if (overlayOpen) paintQr();
  }

  function tvFieldsFor() {
    return schema.filter(function (field) { return field.onTv && (!field.platforms || field.platforms.indexOf("webos") >= 0); });
  }

  function selectedPlaylist() {
    var all = PlaylistStore.list();
    var i;
    for (i = 0; i < all.length; i++) if (all[i].id === editingId) return all[i];
    return null;
  }

  function renderTvForm() {
    var all = PlaylistStore.list();
    if (!adding && !editingId && all[0]) editingId = all[0].id;
    tvPicks.innerHTML = "";
    all.forEach(function (playlist) {
      var button = document.createElement("button");
      button.type = "button";
      button.textContent = playlist.name || playlist.url;
      if (!adding && playlist.id === editingId) button.className = "on";
      button.addEventListener("click", function () {
        adding = false;
        editingId = playlist.id;
        renderTvForm();
      });
      tvPicks.appendChild(button);
    });
    var current = !adding && selectedPlaylist() ? selectedPlaylist() : { url: "", name: "", cache: false, user: "", password: "", headers: "" };
    tvFields.innerHTML = "";
    tvFieldsFor().forEach(function (field) {
      if (field.type === "bool") {
        var check = document.createElement("label");
        check.className = "check";
        var box = document.createElement("input");
        box.type = "checkbox";
        box.id = "tv-" + field.key;
        box.checked = !!current[field.key];
        check.appendChild(box);
        check.appendChild(document.createTextNode(" " + field.label));
        tvFields.appendChild(check);
        return;
      }
      var label = document.createElement("label");
      label.className = "field";
      label.htmlFor = "tv-" + field.key;
      label.textContent = field.label;
      var input = document.createElement("input");
      input.type = "text";
      input.id = "tv-" + field.key;
      input.autocomplete = "off";
      input.value = current[field.key] || "";
      if (field.hint) input.placeholder = field.hint;
      tvFields.appendChild(label);
      tvFields.appendChild(input);
    });
    tvStatus.textContent = "";
    document.getElementById("tv-delete").style.display = !adding && selectedPlaylist() ? "" : "none";
  }

  function saveTvForm() {
    var urlInput = document.getElementById("tv-url");
    var url = urlInput ? urlInput.value.trim() : "";
    if (url.indexOf("http://") !== 0 && url.indexOf("https://") !== 0) {
      tvStatus.textContent = "Playlist URL must start with http:// or https://.";
      return;
    }
    var existing = selectedPlaylist();
    var playlist = {
      id: existing ? existing.id : PlaylistStore.uid(),
      name: existing ? existing.name : "",
      url: url,
      cache: existing ? !!existing.cache : false,
      user: existing ? existing.user : "",
      password: existing ? existing.password : "",
      headers: existing ? existing.headers : ""
    };
    tvFieldsFor().forEach(function (field) {
      var input = document.getElementById("tv-" + field.key);
      if (!input) return;
      playlist[field.key] = field.type === "bool" ? input.checked : input.value.trim();
    });
    PlaylistStore.save(playlist);
    adding = false;
    editingId = playlist.id;
    tvToast("Saved");
    pushSetup();
    loadAll();
  }

  function loadAll() {
    var playlists = PlaylistStore.list();
    homeStatus.textContent = "Loading playlists…";
    if (!playlists.length) {
      sections = [];
      flat = [];
      knownChannels = [];
      renderHome();
      pushSetup();
      if (screen === "home") openSetup();
      return Promise.resolve();
    }
    return Promise.all(playlists.map(function (playlist) {
      return fetchPlaylist(playlist).then(function (text) {
        var entries = PlaylistM3u.assignNumbers(PlaylistM3u.parse(text, playlist.url));
        entries.forEach(function (entry) { entry.playlistId = playlist.id; });
        var host = "";
        try { host = new URL(playlist.url).host; } catch (e) { host = ""; }
        return { name: playlist.name, host: host, entries: entries, error: "" };
      }).catch(function (error) {
        return { name: playlist.name, host: "", entries: [], error: error.message || "Could not load the playlist." };
      });
    })).then(function (loaded) {
      var rows = [];
      loaded.forEach(function (section) {
        section.entries.forEach(function (entry) { rows.push(entry); });
      });
      var gridRows = gridEntries(rows);
      if (gridRows.length) loaded.push({ name: "Grids", host: "", entries: gridRows, error: "" });
      sections = loaded;
      rows = rows.concat(gridRows);
      knownChannels = arrange(rows);
      flat = [];
      knownChannels.forEach(function (entry) {
        if (entry.hidden) return;
        entry.flatIndex = flat.length;
        flat.push(entry);
      });
      loaded.forEach(function (section) {
        section.entries = section.entries.filter(function (entry) { return !entry.hidden; });
      });
      renderHome();
      pushSetup();
      if (pendingPlay) {
        var request = pendingPlay;
        pendingPlay = null;
        var index = 0;
        if (request.channel) {
          var found = -1;
          var i;
          for (i = 0; i < flat.length; i++) {
            if (flat[i].key === request.channel || flat[i].key.toLowerCase() === request.channel.toLowerCase()) found = i;
          }
          if (found >= 0) index = found;
        }
        if (flat.length) playIndex(index);
      }
    });
  }

  // Grid channels number on after the highest playlist number.
  function gridEntries(rows) {
    var used = {};
    var top = 0;
    rows.forEach(function (entry) {
      used[entry.displayNumber] = true;
      var n = parseInt(entry.displayNumber, 10);
      if (!isNaN(n) && n > top) top = n;
    });
    var next = top;
    return PlaylistStore.grids().map(function (grid) {
      do { next++; } while (used[String(next)]);
      return {
        isGrid: true,
        grid: grid,
        playlistId: "grid",
        key: grid.id,
        name: grid.name || "Grid",
        displayNumber: String(next),
        group: "Grids",
        url: ""
      };
    });
  }

  function gridStill(entry) {
    var remote = stillSource(entry);
    var stored = function () {
      return PlaylistFrames.get(entry.playlistId, entry.key).then(function (url) { return url || ""; });
    };
    if (!remote) return stored();
    var url = cacheBust(remote);
    return fetch(url, { headers: stillHeaders(entry, remote), cache: "no-store" }).then(function (response) {
      if (!response.ok) throw new Error("still");
      return response.blob();
    }).then(function (blob) {
      if (!blob.size) throw new Error("still");
      return URL.createObjectURL(blob);
    }).catch(stored);
  }

  function playGrid(index) {
    var entry = flat[index];
    var layout = PlaylistGrids.findLayout(layouts, entry.grid.layout) || PlaylistGrids.defaultLayout(layouts);
    if (!layout) return;
    playingIndex = index;
    generation++;
    pushSetup();
    stopTimers();
    engine.stop();
    show("player");
    playerScreen.classList.remove("mjpeg");
    playerScreen.classList.add("grid-mode");
    setStatus("");
    var byId = {};
    knownChannels.forEach(function (row) { if (!row.isGrid) byId[row.channelId] = row; });
    var entries = PlaylistGrids.fitCells(entry.grid.cells, layout.cells.length).map(function (key) {
      return byId[key] || null;
    });
    gridPlayer.open(entry.grid, layout, entries);
  }

  function closeGrid() {
    gridPlayer.close();
    playerScreen.classList.remove("grid-mode");
  }

  function showLabel() {
    label.classList.remove("gone");
    clearTimeout(labelTimer);
    labelTimer = setTimeout(function () { label.classList.add("gone"); }, LABEL_HIDE_MS);
  }

  function setStatus(text) {
    statusEl.textContent = text || "";
  }

  function currentPlaylist(entry) {
    var all = PlaylistStore.list();
    var i;
    for (i = 0; i < all.length; i++) if (all[i].id === entry.playlistId) return all[i];
    return null;
  }

  function stopTimers() {
    clearTimeout(retryTimer);
    clearTimeout(frameTimer);
    clearTimeout(frameRepeat);
    clearTimeout(stallTimer);
  }

  function scheduleFrame(entry) {
    clearTimeout(frameTimer);
    clearTimeout(frameRepeat);
    frameTimer = setTimeout(function () { refreshStill(entry, true); }, FRAME_FIRST_MS);
    frameRepeat = setTimeout(function repeat() {
      refreshStill(entry, true);
      frameRepeat = setTimeout(repeat, FRAME_EVERY_MS);
    }, FRAME_EVERY_MS);
  }

  function refreshStill(entry, bust) {
    var remote = stillSource(entry);
    if (!remote) return Promise.resolve(false);
    var url = bust ? cacheBust(remote) : remote;
    return fetch(url, { headers: stillHeaders(entry, remote), cache: "no-store" }).then(function (response) {
      if (!response.ok) throw new Error("still");
      return response.arrayBuffer();
    }).then(function (buf) {
      var bytes = new Uint8Array(buf);
      if (!PlaylistFrames.usableBytes(bytes)) return false;
      return createImageBitmap(new Blob([bytes])).then(function (bitmap) {
        var canvas = document.createElement("canvas");
        canvas.width = 32;
        canvas.height = 18;
        var ctx = canvas.getContext("2d");
        ctx.drawImage(bitmap, 0, 0, 32, 18);
        var samples = ctx.getImageData(0, 0, 32, 18).data;
        if (bitmap.close) bitmap.close();
        if (!PlaylistFrames.usableSamples(samples)) return false;
        var type = bytes[0] === 0x89 ? "image/png" : "image/jpeg";
        return PlaylistFrames.put(entry.playlistId, entry.key, new Blob([bytes], { type: type })).then(function (saved) {
          if (!saved) return false;
          var button = groups.querySelector("[data-index=\"" + entry.flatIndex + "\"]");
          return PlaylistFrames.get(entry.playlistId, entry.key).then(function (objectUrl) {
            if (button && objectUrl) paintTile(button, objectUrl);
            return true;
          });
        });
      });
    }).catch(function () {
      var button = groups.querySelector("[data-index=\"" + entry.flatIndex + "\"]");
      if (button) paintTile(button, url);
      return false;
    });
  }

  function armStall() {
    clearTimeout(stallTimer);
    stallTimer = setTimeout(function () { failPlayback("Reconnecting…"); }, 12000);
  }

  function playIndex(index) {
    if (index < 0 || index >= flat.length) return;
    var entry = flat[index];
    closeGrid();
    if (entry.isGrid) {
      playGrid(index);
      return;
    }
    var playlist = currentPlaylist(entry);
    if (!playlist) return;
    playingIndex = index;
    generation++;
    pushSetup();
    var gen = generation;
    stopTimers();
    engine.stop();
    show("player");
    label.textContent = entry.displayNumber + "  " + entry.name;
    showLabel();
    setStatus("Connecting…");
    playerScreen.classList.remove("mjpeg");
    var kind = PlaylistM3u.kindOf(entry.url);
    if (kind === "rtsp") {
      setStatus("RTSP is not supported on this TV.");
      return;
    }
    if (kind === "dash") {
      setStatus("DASH is not supported on this TV.");
      return;
    }
    resolveEntryUrl(playlist, entry, false).then(function (url) {
      if (gen !== generation) return;
      startUrl(gen, playlist, entry, url, false);
    }).catch(function (error) {
      if (gen !== generation) return;
      setStatus(error.message || "Could not open the channel.");
      scheduleRetry(gen, entry);
    });
  }

  function startUrl(gen, playlist, entry, url, refreshed) {
    var kind = PlaylistM3u.kindOf(url);
    if (kind === "rtsp") {
      setStatus("RTSP is not supported on this TV.");
      return;
    }
    if (kind === "dash") {
      setStatus("DASH is not supported on this TV.");
      return;
    }
    var headers = PlaylistPlayback.headerMap(playlist);
    var playable = PlaylistPlayback.applyBasic(playlist, url);
    if (kind === "mjpeg") playerScreen.classList.add("mjpeg");
    setStatus("Connecting…");
    Promise.resolve(engine.start(kind, playable, headers, kind === "hls" && PlaylistPlayback.hasCustomHeaders(headers))).then(function () {
      if (gen !== generation) return;
      retryMs = 1000;
      scheduleFrame(entry);
    }).catch(function (error) {
      if (gen !== generation) return;
      setStatus(error.message || "Could not play this stream.");
      if (!refreshed) scheduleRetry(gen, entry);
    });
  }

  function failPlayback(message) {
    if (playingIndex < 0 || gridPlayer.isOpen()) return;
    setStatus(message);
    var entry = flat[playingIndex];
    var gen = generation;
    scheduleRetry(gen, entry);
  }

  function scheduleRetry(gen, entry) {
    clearTimeout(retryTimer);
    var delay = retryMs;
    retryMs = Math.min(retryMs * 2, RETRY_MAX_MS);
    retryTimer = setTimeout(function () {
      if (gen !== generation || playingIndex < 0) return;
      var playlist = currentPlaylist(entry);
      if (!playlist) return;
      PlaylistStore.dropCachedUrl(playlist.id, entry.key);
      setStatus("Reconnecting…");
      resolveEntryUrl(playlist, entry, true).then(function (url) {
        if (gen !== generation) return;
        engine.stop();
        startUrl(gen, playlist, entry, url, true);
      }).catch(function () {
        if (gen !== generation) return;
        scheduleRetry(gen, entry);
      });
    }, delay);
  }

  function step(delta) {
    if (screen === "player") {
      if (!flat.length || playingIndex < 0) return;
      refreshStill(flat[playingIndex], true);
      var next = (playingIndex + delta + flat.length) % flat.length;
      playIndex(next);
      return;
    }
    if (screen === "home" && flat.length) {
      var current = document.activeElement;
      var index = current && current.getAttribute ? parseInt(current.getAttribute("data-index") || "-1", 10) : -1;
      if (isNaN(index) || index < 0) index = 0;
      else index = (index + delta + flat.length) % flat.length;
      var button = groups.querySelector("[data-index=\"" + index + "\"]");
      if (button) button.focus();
    }
  }

  function pushDigit(d) {
    digits += d;
    if (digits.length > 4) digits = digits.substring(digits.length - 4);
    digitsEl.textContent = digits;
    clearTimeout(digitTimer);
    digitTimer = setTimeout(tuneDigits, 1200);
  }

  function tuneDigits() {
    var number = String(parseInt(digits, 10));
    digits = "";
    digitsEl.textContent = "";
    var i;
    for (i = 0; i < flat.length; i++) {
      if (flat[i].displayNumber === number) {
        playIndex(i);
        return;
      }
    }
    if (screen === "player") setStatus("No channel " + number);
  }

  function closePlayer() {
    generation++;
    stopTimers();
    if (playingIndex >= 0 && flat[playingIndex] && !flat[playingIndex].isGrid) refreshStill(flat[playingIndex], true);
    closeGrid();
    engine.stop();
    playingIndex = -1;
    show("home");
    var button = groups.querySelector(".tile");
    if (button) button.focus();
  }

  function goBack() {
    if (screen === "player") {
      if (overlayOpen) {
        closeOverlay();
        return;
      }
      if (gridPlayer.isSolo()) {
        gridPlayer.key("back");
        return;
      }
      closePlayer();
      pushSetup();
      return;
    }
    if (screen === "setup") {
      if (PlaylistStore.list().length) {
        show("home");
        loadAll();
      }
      return;
    }
    if (window.PalmSystem && PalmSystem.platformBack) PalmSystem.platformBack();
  }

  document.getElementById("open-settings").addEventListener("click", function () { openSetup(); });
  document.getElementById("tv-form").addEventListener("submit", function (event) {
    event.preventDefault();
    saveTvForm();
  });
  document.getElementById("tv-add").addEventListener("click", function () {
    adding = true;
    editingId = null;
    renderTvForm();
    var url = document.getElementById("tv-url");
    if (url) {
      url.value = "";
      url.focus();
    }
    var name = document.getElementById("tv-name");
    if (name) name.value = "";
    var cache = document.getElementById("tv-cache");
    if (cache) cache.checked = false;
  });
  document.getElementById("tv-delete").addEventListener("click", function () {
    if (!editingId) return;
    var button = document.getElementById("tv-delete");
    if (button.getAttribute("data-armed") !== "1") {
      button.setAttribute("data-armed", "1");
      button.textContent = "Confirm delete";
      return;
    }
    PlaylistStore.remove(editingId);
    editingId = null;
    button.setAttribute("data-armed", "0");
    button.textContent = "Delete";
    tvToast("Deleted");
    pushSetup();
    loadAll();
  });
  document.getElementById("tv-channels").addEventListener("click", function () {
    if (!PlaylistStore.list().length) return;
    show("home");
    loadAll();
  });
  toastEl.addEventListener("click", function () {
    clearTimeout(toastTimer);
    toastEl.hidden = true;
  });
  overlay.addEventListener("click", function () { closeOverlay(); });

  video.addEventListener("playing", function () {
    clearTimeout(stallTimer);
    setStatus("");
    retryMs = 1000;
  });
  video.addEventListener("waiting", armStall);
  video.addEventListener("stalled", armStall);
  video.addEventListener("error", function () {
    if (screen !== "player" || playingIndex < 0) return;
    failPlayback("Reconnecting…");
  });
  video.addEventListener("ended", function () {
    if (screen !== "player" || playingIndex < 0 || video.dataset.live !== "1") return;
    failPlayback("Reconnecting…");
  });
  mjpeg.addEventListener("load", function () {
    if (!playerScreen.classList.contains("mjpeg") || playingIndex < 0) return;
    setStatus("");
    clearTimeout(stallTimer);
  });
  mjpeg.addEventListener("error", function () {
    if (!playerScreen.classList.contains("mjpeg")) return;
    failPlayback("Reconnecting…");
  });

  document.addEventListener("keydown", function (event) {
    var code = event.keyCode;
    var typing = document.activeElement && (document.activeElement.tagName === "INPUT" || document.activeElement.tagName === "TEXTAREA");
    if (code === 18 || code === 93 || event.key === "ContextMenu") {
      event.preventDefault();
      if (screen === "player") toggleOverlay();
      else openSetup();
      return;
    }
    if (code === 461 || (code === 27 && !typing)) {
      event.preventDefault();
      goBack();
      return;
    }
    if (typing && code !== 38 && code !== 40 && code !== 13) return;
    if (screen === "player" && gridPlayer.isOpen() && code >= 37 && code <= 40) {
      event.preventDefault();
      var moved = gridPlayer.key({ 37: "left", 38: "up", 39: "right", 40: "down" }[code]);
      if (moved === "up") step(1);
      else if (moved === "down") step(-1);
      return;
    }
    if (code === 38) { event.preventDefault(); moveFocus(0, -1); return; }
    if (code === 40) { event.preventDefault(); moveFocus(0, 1); return; }
    if (code === 37) { event.preventDefault(); moveFocus(-1, 0); return; }
    if (code === 39) { event.preventDefault(); moveFocus(1, 0); return; }
    if (code === 13) {
      if (screen === "player") {
        event.preventDefault();
        okDown = Date.now();
        return;
      }
      if (document.activeElement && document.activeElement.click && document.activeElement.tagName === "BUTTON") {
        event.preventDefault();
        document.activeElement.click();
      }
      return;
    }
    if (code === 33 || code === 427) { event.preventDefault(); step(1); return; }
    if (code === 34 || code === 428) { event.preventDefault(); step(-1); return; }
    if (code === 457 && screen === "player") {
      event.preventDefault();
      if (gridPlayer.isOpen()) gridPlayer.showChrome();
      else showLabel();
      return;
    }
    if (code >= 48 && code <= 57 && (screen === "home" || screen === "player")) {
      event.preventDefault();
      pushDigit(String(code - 48));
    }
  });

  document.addEventListener("keyup", function (event) {
    if (event.keyCode !== 13 || screen !== "player") return;
    // An OK press that started on Home (and opened the player) is not a long press here.
    if (!okDown) return;
    var held = Date.now() - okDown;
    okDown = 0;
    if (held >= 500) toggleOverlay();
    else if (overlayOpen) closeOverlay();
    else if (gridPlayer.isOpen()) gridPlayer.key("ok");
    else showLabel();
  });

  document.addEventListener("mousemove", function (event) {
    var node = event.target;
    while (node && node !== document.body) {
      if (node.classList && node.classList.contains("tile")) {
        node.focus();
        return;
      }
      node = node.parentNode;
    }
  });

  document.addEventListener("webOSRelaunch", function () {
    applyLaunch(launchParams());
    if (screen !== "player") loadAll();
  });

  SetupLink.onEvent(function (event) {
    if (event.event !== "subscribed") return;
    // The service remembers grids across a cleared app storage; take them back first.
    if (event.grids && event.grids.length && !PlaylistStore.grids().length) {
      PlaylistStore.saveGrids(event.grids);
      if (screen !== "player") loadAll();
    }
    pushSetup();
  });

  function sameList(a, b) {
    return JSON.stringify(a || []) === JSON.stringify(b || []);
  }

  SetupLink.onEvent(function (event) {
    if (event.url) {
      paintQr();
    }
    if (event.event === "connect") tvToast("Phone connected");
    if (event.event === "save") tvToast("Saved from phone");
    if ((event.event === "save" || event.event === "state") && event.playlists) {
      var local = PlaylistStore.list();
      if (!sameList(local, event.playlists)) {
        var keep = {};
        event.playlists.forEach(function (playlist) {
          if (!playlist.id || !playlist.url) return;
          keep[playlist.id] = true;
          PlaylistStore.save(playlist);
        });
        local.forEach(function (playlist) {
          if (!keep[playlist.id]) PlaylistStore.remove(playlist.id);
        });
        if (screen === "setup") renderTvForm();
        loadAll();
      }
    }
    if ((event.event === "save" || event.event === "state") && event.grids && !sameList(PlaylistStore.grids(), event.grids)) {
      var playing = playingIndex >= 0 && flat[playingIndex] && flat[playingIndex].isGrid ? flat[playingIndex].key : "";
      PlaylistStore.saveGrids(event.grids);
      loadAll().then(function () {
        if (!playing || screen !== "player") return;
        for (var g = 0; g < flat.length; g++) {
          if (flat[g].isGrid && flat[g].key === playing) {
            playIndex(g);
            return;
          }
        }
        closePlayer();
      });
    }
    if (event.prefs) {
      var currentPrefs = PlaylistStore.prefs();
      if (!sameList(currentPrefs.order, event.prefs.order) || !sameList(currentPrefs.hidden, event.prefs.hidden) || !sameList(currentPrefs.favorite, event.prefs.favorite)) {
        PlaylistStore.savePrefs(event.prefs);
        loadAll();
      }
    }
    if (event.remote && event.remote.action === "up") step(1);
    else if (event.remote && event.remote.action === "down") step(-1);
    else if (event.remote && event.remote.action === "play") playChannelId(event.remote.key);
    else if (event.event === "state" && event.now && event.now.key && (!flat[playingIndex] || flat[playingIndex].channelId !== event.now.key)) {
      playChannelId(event.now.key);
    }
  });

  fetch("layouts.json").then(function (res) { return res.json(); }).then(function (data) {
    layouts = data;
  }).catch(function () {});

  fetch("settings.json").then(function (res) { return res.json(); }).then(function (data) {
    schema = data.playlist || [];
    renderTvForm();
  }).catch(function () {});

  applyLaunch(launchParams());
  SetupLink.start();
  if (PlaylistStore.list().length) {
    show("home");
    loadAll();
  } else {
    openSetup();
  }
})();
