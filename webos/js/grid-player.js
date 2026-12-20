/*
 * Plays a grid channel: one cell per layout rect. Up to `liveMax` filled cells
 * play live, each with its own engine that reads its stream link on tune like
 * a normal channel. The rest show a still that refreshes every 10 seconds.
 * All cells are muted; a cell opened full screen plays its sound.
 */
(function (root) {
  var STILL_EVERY_MS = 10000;
  var STALL_MS = 12000;
  var RETRY_MAX_MS = 15000;

  function create(host, deps) {
    var cells = [];
    var grid = null;
    var focus = 0;
    var solo = -1;
    var chromeTimer = 0;
    var stillTimer = 0;
    var open = false;
    var budget = 0;

    function el(tag, className) {
      var node = document.createElement(tag);
      if (className) node.className = className;
      return node;
    }

    function pct(n, of) {
      return (n * 100 / of) + "%";
    }

    function build(layout, entries) {
      host.innerHTML = "";
      host.className = "grid" + (layout.cells.length > 4 ? " dense" : "");
      cells = layout.cells.map(function (rect, index) {
        var box = el("div", "gcell");
        box.style.left = pct(rect[0], layout.cols);
        box.style.top = pct(rect[1], layout.rows);
        box.style.width = pct(rect[2], layout.cols);
        box.style.height = pct(rect[3], layout.rows);
        var still = el("img", "gstill");
        still.alt = "";
        var video = el("video");
        video.muted = true;
        video.setAttribute("playsinline", "");
        var image = el("img", "gmjpeg");
        image.alt = "";
        var label = el("div", "glabel");
        var status = el("div", "gstatus");
        box.appendChild(still);
        box.appendChild(video);
        box.appendChild(image);
        box.appendChild(label);
        box.appendChild(status);
        host.appendChild(box);
        var entry = entries[index] || null;
        var cell = {
          index: index,
          rect: rect,
          entry: entry,
          missing: !entry && !!(grid.cells[index]),
          box: box,
          video: video,
          image: image,
          still: still,
          label: label,
          status: status,
          engine: PlaylistPlayback.create(video, image),
          gen: 0,
          retryMs: 1000,
          retryTimer: 0,
          stallTimer: 0,
          live: false,
          stillUrl: ""
        };
        label.textContent = entry ? entry.name : cell.missing ? "Missing" : "";
        if (!entry) box.classList.add("empty");
        wire(cell);
        return cell;
      });
    }

    function wire(cell) {
      var video = cell.video;
      video.addEventListener("playing", function () {
        if (!cell.live) return;
        clearTimeout(cell.stallTimer);
        cell.retryMs = 1000;
        setStatus(cell, "");
        cell.box.classList.add("playing");
      });
      function stall() {
        if (!cell.live) return;
        clearTimeout(cell.stallTimer);
        cell.stallTimer = setTimeout(function () { retry(cell); }, STALL_MS);
      }
      video.addEventListener("waiting", stall);
      video.addEventListener("stalled", stall);
      video.addEventListener("error", function () {
        if (!cell.live) return;
        // MEDIA_ERR_DECODE while other cells play: the TV is out of decoders.
        if (video.error && video.error.code === 3 && playingCount(cell) > 0) outOfDecoders(cell);
        else retry(cell);
      });
      video.addEventListener("ended", function () { if (cell.live && video.dataset.live === "1") retry(cell); });
      cell.image.addEventListener("load", function () {
        if (!cell.live || !cell.box.classList.contains("mjpeg")) return;
        clearTimeout(cell.stallTimer);
        setStatus(cell, "");
        cell.box.classList.add("playing");
      });
      cell.image.addEventListener("error", function () {
        if (cell.live && cell.box.classList.contains("mjpeg")) retry(cell);
      });
    }

    function setStatus(cell, text) {
      cell.status.textContent = text || "";
    }

    function unsupported(kind) {
      if (kind === "rtsp") return "RTSP is not supported on this TV.";
      if (kind === "dash") return "DASH is not supported on this TV.";
      return "";
    }

    function startCell(cell) {
      var gen = ++cell.gen;
      cell.live = true;
      cell.retryMs = 1000;
      var playlist = deps.playlistOf(cell.entry);
      if (!playlist) return;
      var early = unsupported(PlaylistM3u.kindOf(cell.entry.url));
      if (early) {
        setStatus(cell, early);
        return;
      }
      setStatus(cell, "Connecting…");
      deps.resolveUrl(playlist, cell.entry, false).then(function (url) {
        if (gen !== cell.gen) return;
        startUrl(cell, gen, playlist, url);
      }).catch(function (error) {
        if (gen !== cell.gen) return;
        setStatus(cell, error.message || "Could not open the channel.");
        retry(cell);
      });
    }

    function startUrl(cell, gen, playlist, url) {
      var kind = PlaylistM3u.kindOf(url);
      var bad = unsupported(kind);
      if (bad) {
        setStatus(cell, bad);
        return;
      }
      var headers = PlaylistPlayback.headerMap(playlist);
      var playable = PlaylistPlayback.applyBasic(playlist, url);
      cell.box.classList.toggle("mjpeg", kind === "mjpeg");
      cell.video.muted = !(solo === cell.index);
      Promise.resolve(cell.engine.start(kind, playable, headers)).catch(function (error) {
        if (gen !== cell.gen) return;
        setStatus(cell, error.message || "Could not play this stream.");
        retry(cell);
      });
    }

    function retry(cell) {
      if (!cell.live) return;
      clearTimeout(cell.retryTimer);
      clearTimeout(cell.stallTimer);
      var gen = cell.gen;
      var delay = cell.retryMs;
      cell.retryMs = Math.min(cell.retryMs * 2, RETRY_MAX_MS);
      setStatus(cell, "Reconnecting…");
      cell.retryTimer = setTimeout(function () {
        if (gen !== cell.gen || !cell.live) return;
        var playlist = deps.playlistOf(cell.entry);
        if (!playlist) return;
        PlaylistStore.dropCachedUrl(playlist.id, cell.entry.key);
        deps.resolveUrl(playlist, cell.entry, true).then(function (url) {
          if (gen !== cell.gen) return;
          cell.engine.stop();
          cell.box.classList.remove("playing");
          startUrl(cell, gen, playlist, url);
        }).catch(function () {
          if (gen !== cell.gen) return;
          retry(cell);
        });
      }, delay);
    }

    function stopCell(cell) {
      cell.gen++;
      cell.live = false;
      clearTimeout(cell.retryTimer);
      clearTimeout(cell.stallTimer);
      cell.engine.stop();
      cell.box.classList.remove("playing", "mjpeg");
      setStatus(cell, "");
    }

    function refreshStill(cell) {
      if (!cell.entry) return;
      deps.stillFor(cell.entry).then(function (url) {
        if (!open || !url) return;
        if (cell.stillUrl && cell.stillUrl !== url && cell.stillUrl.indexOf("blob:") === 0) URL.revokeObjectURL(cell.stillUrl);
        cell.stillUrl = url;
        cell.still.src = url;
      });
    }

    function refreshStills(all) {
      cells.forEach(function (cell) {
        if (all || !cell.live) refreshStill(cell);
      });
    }

    function playingCount(except) {
      return cells.filter(function (cell) {
        return cell !== except && cell.live && cell.box.classList.contains("playing");
      }).length;
    }

    // Keep the cells that play and show the rest as stills for this grid.
    function outOfDecoders(cell) {
      budget = Math.max(1, playingCount(cell));
      if (root.console) console.log("grid decoder limit reached at " + (budget + 1) + " live");
      assignLive();
      if (!cell.live) refreshStill(cell);
    }

    function assignLive() {
      var keys = cells.map(function (cell) { return cell.entry ? "1" : ""; });
      var live = PlaylistGrids.liveCells(keys, budget, solo);
      cells.forEach(function (cell, index) {
        if (live[index] && !cell.live) startCell(cell);
        else if (!live[index] && cell.live) stopCell(cell);
      });
    }

    function showChrome() {
      host.classList.add("chrome");
      clearTimeout(chromeTimer);
      chromeTimer = setTimeout(function () { host.classList.remove("chrome"); }, deps.labelMs);
    }

    function paintFocus() {
      cells.forEach(function (cell, index) {
        cell.box.classList.toggle("focus", index === focus);
        cell.box.classList.toggle("solo", index === solo);
        cell.video.muted = !(index === solo);
      });
      host.classList.toggle("full", solo >= 0);
    }

    function openGrid(next, layout, entries) {
      closeGrid();
      grid = next;
      open = true;
      focus = 0;
      solo = -1;
      budget = deps.liveMax();
      build(layout, entries);
      paintFocus();
      showChrome();
      refreshStills(true);
      assignLive();
      stillTimer = setInterval(function () { refreshStills(false); }, STILL_EVERY_MS);
    }

    function closeGrid() {
      open = false;
      clearTimeout(chromeTimer);
      clearInterval(stillTimer);
      cells.forEach(function (cell) {
        stopCell(cell);
        if (cell.stillUrl.indexOf("blob:") === 0) URL.revokeObjectURL(cell.stillUrl);
      });
      cells = [];
      grid = null;
      solo = -1;
      host.innerHTML = "";
      host.className = "grid";
    }

    // Nearest cell in a direction, by rect centers. Returns -1 at an edge.
    function neighbor(from, dx, dy) {
      var a = cells[from].rect;
      var ax = a[0] + a[2] / 2;
      var ay = a[1] + a[3] / 2;
      var best = -1;
      var bestScore = Infinity;
      cells.forEach(function (cell, index) {
        if (index === from) return;
        var r = cell.rect;
        var x = r[0] + r[2] / 2 - ax;
        var y = r[1] + r[3] / 2 - ay;
        if (dx > 0 && r[0] < a[0] + a[2]) return;
        if (dx < 0 && r[0] + r[2] > a[0]) return;
        if (dy > 0 && r[1] < a[1] + a[3]) return;
        if (dy < 0 && r[1] + r[3] > a[1]) return;
        // A cell that shares rows (or columns) with the current one wins over a diagonal one.
        var overlaps = dx ? r[1] < a[1] + a[3] && a[1] < r[1] + r[3] : r[0] < a[0] + a[2] && a[0] < r[0] + r[2];
        var score = (overlaps ? 0 : 1000) + (dx ? Math.abs(x) * 4 + Math.abs(y) : Math.abs(y) * 4 + Math.abs(x));
        if (score < bestScore) {
          bestScore = score;
          best = index;
        }
      });
      return best;
    }

    /*
     * Keys: arrows move between cells, OK opens the focused cell full screen,
     * Back returns to the grid. Up past the top row and Down past the bottom
     * row are channel up and down. Returns "handled", "up", "down", or "".
     */
    /** For measuring: how many cells are meant to be live and how many show video. */
    function stats() {
      return {
        budget: budget,
        live: cells.filter(function (cell) { return cell.live; }).length,
        playing: playingCount(null)
      };
    }

    function key(name) {
      if (!open) return "";
      if (solo >= 0) {
        if (name === "back") {
          solo = -1;
          paintFocus();
          assignLive();
          showChrome();
          return "handled";
        }
        if (name === "ok" || name === "left" || name === "right") {
          showChrome();
          return "handled";
        }
        return "";
      }
      if (name === "ok") {
        if (cells[focus] && cells[focus].entry) {
          solo = focus;
          paintFocus();
          assignLive();
        }
        showChrome();
        return "handled";
      }
      var dx = name === "left" ? -1 : name === "right" ? 1 : 0;
      var dy = name === "up" ? -1 : name === "down" ? 1 : 0;
      if (!dx && !dy) return "";
      var wasHidden = !host.classList.contains("chrome");
      showChrome();
      if (wasHidden) return "handled";
      var next = neighbor(focus, dx, dy);
      if (next < 0) {
        if (dy < 0) return "up";
        if (dy > 0) return "down";
        return "handled";
      }
      focus = next;
      paintFocus();
      return "handled";
    }

    return {
      open: openGrid,
      close: closeGrid,
      key: key,
      stats: stats,
      showChrome: showChrome,
      isOpen: function () { return open; },
      isSolo: function () { return solo >= 0; }
    };
  }

  root.PlaylistGridPlayer = { create: create, STILL_EVERY_MS: STILL_EVERY_MS };
})(window);
