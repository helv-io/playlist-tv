(function () {
  var view = document.getElementById("view");
  var nowEl = document.getElementById("now");
  var toastEl = document.getElementById("toast");
  var toastTimer = 0;
  var state = null;
  var screen = "setup";
  var saidHello = false;

  function toast(text) {
    if (!text) return;
    toastEl.hidden = false;
    toastEl.textContent = text;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { toastEl.hidden = true; }, 5000);
  }

  toastEl.addEventListener("click", function () {
    clearTimeout(toastTimer);
    toastEl.hidden = true;
  });

  function api(path, body) {
    var opts = { headers: { "Content-Type": "application/json" } };
    if (body != null) {
      opts.method = "POST";
      opts.body = JSON.stringify(body);
    }
    return fetch("api/" + path, opts).then(function (res) {
      return res.json().then(function (data) {
        if (!res.ok) throw new Error((data && data.error) || "Could not reach the TV");
        return data;
      });
    });
  }

  function applyTheme(theme) {
    if (!theme) return;
    var root = document.documentElement;
    ["bg", "surface", "text", "muted", "accent", "ink", "line"].forEach(function (key) {
      if (theme[key]) root.style.setProperty("--" + key, theme[key]);
    });
    if (theme.onAccent) root.style.setProperty("--on-accent", theme.onAccent);
  }

  function showNow() {
    var now = state && state.now;
    nowEl.textContent = now && now.name ? (now.number ? now.number + "  " + now.name : now.name) : "Nothing playing";
  }

  function fieldValue(playlist, field) {
    if (!playlist || playlist[field.key] == null || playlist[field.key] === "") {
      if (field.type === "bool") return !!field["default"];
      return "";
    }
    return playlist[field.key];
  }

  function readCard(card) {
    var playlist = { id: card.getAttribute("data-id") || "" };
    var fields = state.schema || [];
    fields.forEach(function (field) {
      var input = card.querySelector("[data-key=\"" + field.key + "\"]");
      if (!input) return;
      playlist[field.key] = field.type === "bool" ? input.checked : input.value;
    });
    return playlist;
  }

  function buildCard(playlist) {
    var card = document.createElement("section");
    card.className = "card";
    card.setAttribute("data-id", playlist.id || "");
    card.setAttribute("data-card", cardKey(playlist));
    if (playlist.localKey) card.setAttribute("data-local", "1");
    (state.schema || []).forEach(function (field) {
      if (field.type === "bool") {
        var check = document.createElement("label");
        check.className = "check";
        var box = document.createElement("input");
        box.type = "checkbox";
        box.setAttribute("data-key", field.key);
        box.checked = isDirty(card, field.key) ? !!draftValue(card, field.key) : !!fieldValue(playlist, field);
        check.appendChild(box);
        check.appendChild(document.createTextNode(field.label));
        card.appendChild(check);
        return;
      }
      var label = document.createElement("label");
      label.textContent = field.label;
      var input = field.multiline ? document.createElement("textarea") : document.createElement("input");
      if (!field.multiline) input.type = field.type === "password" ? "password" : "text";
      input.setAttribute("data-key", field.key);
      input.autocomplete = "off";
      input.value = isDirty(card, field.key) ? draftValue(card, field.key) : fieldValue(playlist, field);
      if (field.hint) input.placeholder = field.hint;
      card.appendChild(label);
      card.appendChild(input);
    });
    var row = document.createElement("div");
    row.className = "row";
    var checkBtn = document.createElement("button");
    checkBtn.type = "button";
    checkBtn.className = "ghost";
    checkBtn.textContent = "Check";
    checkBtn.addEventListener("click", function () {
      var body = readCard(card);
      api("validate", body).then(function (data) {
        var n = data.channels || 0;
        toast(n + (n === 1 ? " channel" : " channels"));
      }).catch(function (err) { toast(err.message); });
    });
    var save = document.createElement("button");
    save.type = "button";
    save.className = "act";
    save.textContent = "Save";
    save.addEventListener("click", function () {
      api("playlist", readCard(card)).then(function (data) {
        state = data;
        clearDirty(card);
        var localKey = card.getAttribute("data-card") || "";
        localDrafts = localDrafts.filter(function (item) { return item.localKey !== localKey; });
        toast("Saved");
        render();
      }).catch(function (err) { toast(err.message); });
    });
    row.appendChild(checkBtn);
    row.appendChild(save);
    if (playlist.id || (playlist.localKey && playlist.localKey !== "blank")) {
      var del = document.createElement("button");
      del.type = "button";
      del.className = "ghost";
      del.textContent = "Delete";
      del.addEventListener("click", function () {
        if (!playlist.id) {
          localDrafts = localDrafts.filter(function (item) { return item.localKey !== playlist.localKey; });
          clearDirty(card);
          render();
          return;
        }
        if (del.getAttribute("data-armed") !== "1") {
          del.setAttribute("data-armed", "1");
          del.textContent = "Confirm";
          return;
        }
        api("delete", { id: playlist.id }).then(function (data) {
          state = data;
          clearDirty(card);
          toast("Deleted");
          render();
        }).catch(function (err) { toast(err.message); });
      });
      row.appendChild(del);
    }
    card.appendChild(row);
    return card;
  }

  function renderSetup() {
    view.innerHTML = "";
    playlistCards().forEach(function (playlist) {
      view.appendChild(buildCard(playlist));
    });
    var add = document.createElement("button");
    add.type = "button";
    add.className = "ghost add-playlist";
    add.textContent = "Add playlist";
    add.addEventListener("click", function () {
      localSeq += 1;
      localDrafts.push({ localKey: "new-" + localSeq });
      render();
    });
    view.appendChild(add);
    renderGrids();
    renderedScreen = "setup";
  }

  function renderChannels() {
    view.innerHTML = "";
    var channels = (state && state.channels) || [];
    if (!channels.length) {
      var empty = document.createElement("p");
      empty.className = "empty";
      empty.textContent = "No channels yet.";
      view.appendChild(empty);
      return;
    }
    channels.forEach(function (channel) {
      var row = document.createElement("div");
      row.className = "channel" + (channel.hidden ? " hidden" : "");
      var num = document.createElement("span");
      num.className = "num";
      num.textContent = channel.number || "";
      var name = document.createElement("button");
      name.type = "button";
      name.className = "name";
      name.textContent = channel.name || "Channel";
      name.style.background = "transparent";
      name.style.border = "0";
      name.style.color = "inherit";
      name.style.textAlign = "left";
      name.style.minHeight = "44px";
      name.addEventListener("click", function () {
        api("remote", { action: "play", key: channel.key }).then(refresh).catch(function (err) { toast(err.message); });
      });
      function icon(label, on, path) {
        var button = document.createElement("button");
        button.type = "button";
        button.className = "icon" + (on ? " on" : "");
        button.textContent = label;
        button.addEventListener("click", function () {
          api("channel", path).then(function (data) {
            state = data;
            render();
          }).catch(function (err) { toast(err.message); });
        });
        return button;
      }
      row.appendChild(num);
      row.appendChild(name);
      row.appendChild(icon("★", channel.favorite, { key: channel.key, favorite: !channel.favorite }));
      row.appendChild(icon(channel.hidden ? "+" : "×", channel.hidden, { key: channel.key, hidden: !channel.hidden }));
      row.appendChild(icon("↑", false, { key: channel.key, move: "up" }));
      row.appendChild(icon("↓", false, { key: channel.key, move: "down" }));
      view.appendChild(row);
    });
  }

  function renderRemote() {
    view.innerHTML = "";
    var hint = document.createElement("p");
    hint.className = "hint";
    hint.textContent = "Tap a channel to play it.";
    var pad = document.createElement("div");
    pad.className = "remote";
    ["up", "down"].forEach(function (action) {
      var button = document.createElement("button");
      button.type = "button";
      button.textContent = action === "up" ? "CH+" : "CH−";
      button.addEventListener("click", function () {
        api("remote", { action: action }).then(refresh).catch(function (err) { toast(err.message); });
      });
      pad.appendChild(button);
    });
    view.appendChild(hint);
    view.appendChild(pad);
    var channels = (state && state.channels) || [];
    channels.forEach(function (channel) {
      if (channel.hidden) return;
      var button = document.createElement("button");
      button.type = "button";
      button.className = "remote-play";
      button.textContent = (channel.number ? channel.number + "  " : "") + (channel.name || "Channel");
      button.addEventListener("click", function () {
        api("remote", { action: "play", key: channel.key }).then(refresh).catch(function (err) { toast(err.message); });
      });
      view.appendChild(button);
    });
  }

  function setNav() {
    document.getElementById("nav-setup").className = screen === "setup" ? "on" : "";
    document.getElementById("nav-channels").className = screen === "channels" ? "on" : "";
    document.getElementById("nav-remote").className = screen === "remote" ? "on" : "";
  }

  function render() {
    showNow();
    setNav();
    if (screen === "channels") renderChannels();
    else if (screen === "remote") renderRemote();
    else renderSetup();
    renderedScreen = screen;
  }

  /*
   * Live updates. The page polls api/state every 2 seconds. It must never
   * rebuild the setup form out from under someone who is editing it: a poll
   * patches the existing fields in place, and a field that is focused or has
   * unsaved typing keeps its value, focus, and caret. Nothing reloads the page.
   */
  var dirty = {};
  var localSeq = 0;
  var localDrafts = [];
  var renderedScreen = "";
  var listSignature = "";

  function isField(el) {
    return !!el && (el.tagName === "INPUT" || el.tagName === "TEXTAREA" || el.tagName === "SELECT");
  }

  function cardOf(el) {
    return el && el.closest ? el.closest("section.card") : null;
  }

  function dirtyKey(card, fieldKey) {
    return (card.getAttribute("data-card") || "") + "\u0000" + fieldKey;
  }

  function markDirty(el) {
    if (!isField(el) || !el.getAttribute("data-key")) return;
    var card = cardOf(el);
    if (!card) return;
    var key = el.getAttribute("data-key");
    dirty[dirtyKey(card, key)] = el.type === "checkbox" ? el.checked : el.value;
  }

  function isDirty(card, fieldKey) {
    return Object.prototype.hasOwnProperty.call(dirty, dirtyKey(card, fieldKey));
  }

  function draftValue(card, fieldKey) {
    return dirty[dirtyKey(card, fieldKey)];
  }

  function clearDirty(card) {
    var prefix = (card.getAttribute("data-card") || "") + "\u0000";
    Object.keys(dirty).forEach(function (key) {
      if (key.indexOf(prefix) === 0) delete dirty[key];
    });
  }

  function editingSetup() {
    if (screen !== "setup") return false;
    if (Object.keys(dirty).length) return true;
    var active = document.activeElement;
    return isField(active) && !!cardOf(active);
  }

  view.addEventListener("input", function (event) { markDirty(event.target); });
  view.addEventListener("change", function (event) { markDirty(event.target); });

  function playlistCards() {
    var playlists = ((state && state.playlists) || []).slice();
    var drafts = localDrafts.slice();
    if (!playlists.length && !drafts.length) drafts = [{ localKey: "blank" }];
    else if (editedPlaceholder()) drafts = [{ localKey: "blank" }].concat(drafts);
    return playlists.concat(drafts);
  }

  // The empty "blank" card stands in for "no playlists yet". If playlists or
  // added drafts exist, keep that placeholder only while it holds typing.
  function editedPlaceholder() {
    var blank = view.querySelector('section.card[data-card="blank"]');
    if (!blank) return false;
    if (blank.contains(document.activeElement) && document.activeElement !== document.body) return true;
    var prefix = "blank\u0000";
    return Object.keys(dirty).some(function (key) { return key.indexOf(prefix) === 0; });
  }

  function cardKey(playlist) {
    if (playlist.localKey) return playlist.localKey;
    if (playlist.id) return "id:" + playlist.id;
    return "blank";
  }

  function setupSignature() {
    return playlistCards().map(cardKey).join("|") + "#" + ((state && state.schema) || []).map(function (f) { return f.key; }).join(",");
  }

  function domSignature() {
    return Array.prototype.map.call(view.querySelectorAll("section.card[data-card]"), function (card) {
      return card.getAttribute("data-card") || "";
    }).join("|") + "#" + ((state && state.schema) || []).map(function (f) { return f.key; }).join(",");
  }

  function captureFocus() {
    var active = document.activeElement;
    if (!isField(active) || !cardOf(active)) return null;
    var card = cardOf(active);
    var snap = {
      card: card.getAttribute("data-card") || "",
      key: active.getAttribute("data-key") || ""
    };
    try {
      snap.start = active.selectionStart;
      snap.end = active.selectionEnd;
    } catch (e) { /* checkbox / unsupported */ }
    return snap;
  }

  function restoreFocus(snap) {
    if (!snap) return;
    var card = view.querySelector('section.card[data-card="' + snap.card + '"]');
    if (!card) return;
    var input = card.querySelector('[data-key="' + snap.key + '"]');
    if (!input) return;
    try { input.focus({ preventScroll: true }); } catch (e) { input.focus(); }
    if (snap.start != null && input.setSelectionRange) {
      try { input.setSelectionRange(snap.start, snap.end); } catch (e) { /* not a text field */ }
    }
  }

  function syncSetup() {
    showNow();
    setNav();
    var want = setupSignature();
    var have = renderedScreen === "setup" ? domSignature() : "";
    if (renderedScreen === "setup" && have === want && view.querySelector("section.card[data-card]")) {
      patchSetup();
      syncGrids();
      return;
    }
    if (renderedScreen === "setup" && editingSetup()) {
      // Keep edited cards on screen; add or drop the others.
      reconcileCards();
      patchSetup();
      syncGrids();
      return;
    }
    var focus = captureFocus();
    renderSetup();
    restoreFocus(focus);
  }

  function patchSetup() {
    var byKey = {};
    playlistCards().forEach(function (playlist) { byKey[cardKey(playlist)] = playlist; });
    Array.prototype.forEach.call(view.querySelectorAll("section.card[data-card]"), function (card) {
      var playlist = byKey[card.getAttribute("data-card") || ""];
      if (!playlist) return;
      ((state && state.schema) || []).forEach(function (field) {
        var input = card.querySelector('[data-key="' + field.key + '"]');
        if (!input) return;
        if (input === document.activeElement || isDirty(card, field.key)) return;
        var next = fieldValue(playlist, field);
        if (field.type === "bool") {
          if (input.checked !== !!next) input.checked = !!next;
        } else if (input.value !== String(next)) {
          input.value = next;
        }
      });
    });
  }

  function cardIsEdited(card) {
    if (card.contains(document.activeElement) && document.activeElement !== document.body) return true;
    var prefix = (card.getAttribute("data-card") || "") + "\u0000";
    return Object.keys(dirty).some(function (key) { return key.indexOf(prefix) === 0; });
  }

  // Reconcile the cards on screen with the server list without touching a card
  // that is focused or holds unsaved typing. Cards the server dropped are
  // removed only when nobody is editing them.
  function reconcileCards() {
    var wanted = {};
    var order = playlistCards();
    order.forEach(function (playlist) { wanted[cardKey(playlist)] = true; });
    Array.prototype.slice.call(view.querySelectorAll("section.card[data-card]")).forEach(function (card) {
      var key = card.getAttribute("data-card") || "";
      if (wanted[key] || cardIsEdited(card)) return;
      view.removeChild(card);
    });
    var have = {};
    Array.prototype.forEach.call(view.querySelectorAll("section.card[data-card]"), function (card) {
      have[card.getAttribute("data-card") || ""] = true;
    });
    var addBtn = view.querySelector("button.add-playlist");
    order.forEach(function (playlist) {
      if (have[cardKey(playlist)]) return;
      var card = buildCard(playlist);
      if (addBtn) view.insertBefore(card, addBtn);
      else view.appendChild(card);
    });
  }

  /*
   * Grids. A grid card keeps its own working copy once it is touched, so a
   * poll never resets a layout or a cell someone is picking. `pool` remembers
   * cells beyond the current layout, so a smaller layout and back loses nothing.
   */
  var gridEdits = {};
  var gridSeq = 0;
  var gridDrafts = [];

  function layoutList() {
    return ((state && state.layouts && state.layouts.layouts) || []);
  }

  function layoutById(id) {
    var list = layoutList();
    for (var i = 0; i < list.length; i++) if (list[i].id === id) return list[i];
    return null;
  }

  function feedChannels() {
    return ((state && state.channels) || []).filter(function (channel) { return !channel.grid; });
  }

  function channelLabel(key) {
    var list = feedChannels();
    for (var i = 0; i < list.length; i++) {
      if (list[i].key === key) return list[i].name || list[i].number || "Channel";
    }
    return key ? "Missing" : "Empty";
  }

  function gridKeyOf(grid) {
    return grid.localKey || "grid:" + grid.id;
  }

  // The smallest layout that holds every visible feed.
  function fitLayout(count) {
    var list = layoutList().filter(function (layout) { return /^\d+x\d+$/.test(layout.id); });
    list.sort(function (a, b) { return a.cells.length - b.cells.length; });
    for (var i = 0; i < list.length; i++) if (list[i].cells.length >= count) return list[i];
    return list[list.length - 1] || layoutList()[0] || null;
  }

  function fillPool(pool, count) {
    var next = pool.slice();
    var used = {};
    next.forEach(function (key) { if (key) used[key] = true; });
    var spare = feedChannels().filter(function (channel) { return !channel.hidden && !used[channel.key]; });
    while (next.length < count) {
      var pick = spare.shift();
      next.push(pick ? pick.key : "");
    }
    return next;
  }

  function newGrid(localKey) {
    var visible = feedChannels().filter(function (channel) { return !channel.hidden; });
    var layout = fitLayout(Math.max(visible.length, 1));
    var groups = {};
    visible.forEach(function (channel) { groups[channel.group || ""] = true; });
    var names = Object.keys(groups);
    return {
      localKey: localKey,
      id: "",
      name: names.length === 1 && names[0] ? names[0] : "",
      layout: layout ? layout.id : "",
      pool: fillPool([], layout ? layout.cells.length : 0)
    };
  }

  function gridWorking(grid) {
    var key = gridKeyOf(grid);
    if (gridEdits[key]) return gridEdits[key];
    return { localKey: grid.localKey, id: grid.id || "", name: grid.name || "", layout: grid.layout, pool: (grid.cells || []).slice() };
  }

  function touchGrid(card, working) {
    gridEdits[card.getAttribute("data-gcard")] = working;
  }

  function gridCardList() {
    var saved = ((state && state.grids) || []).slice();
    return saved.concat(gridDrafts);
  }

  function gridSignature(grid) {
    return JSON.stringify({ grid: grid.localKey ? grid.localKey : grid, channels: feedChannels(), live: state && state.liveMax, layouts: layoutList().length });
  }

  function miniLayout(layout, className) {
    var box = document.createElement("span");
    box.className = className;
    box.style.gridTemplateColumns = "repeat(" + layout.cols + ", 1fr)";
    box.style.gridTemplateRows = "repeat(" + layout.rows + ", 1fr)";
    layout.cells.forEach(function (cell) {
      var part = document.createElement("span");
      part.style.gridColumn = (cell[0] + 1) + " / span " + cell[2];
      part.style.gridRow = (cell[1] + 1) + " / span " + cell[3];
      box.appendChild(part);
    });
    return box;
  }

  function buildGridCard(grid) {
    var working = gridWorking(grid);
    var card = document.createElement("section");
    card.className = "card grid";
    card.setAttribute("data-gcard", gridKeyOf(grid));
    card.setAttribute("data-sig", gridSignature(grid));

    var nameLabel = document.createElement("label");
    nameLabel.textContent = "Name";
    var nameInput = document.createElement("input");
    nameInput.type = "text";
    nameInput.autocomplete = "off";
    nameInput.placeholder = "Cameras";
    nameInput.maxLength = 80;
    nameInput.value = working.name;
    nameInput.addEventListener("input", function () {
      working.name = nameInput.value;
      touchGrid(card, working);
    });
    card.appendChild(nameLabel);
    card.appendChild(nameInput);

    var layoutLabel = document.createElement("label");
    layoutLabel.textContent = "Layout";
    card.appendChild(layoutLabel);
    var picks = document.createElement("div");
    picks.className = "layouts";
    layoutList().forEach(function (layout) {
      var button = document.createElement("button");
      button.type = "button";
      button.className = "layout" + (layout.id === working.layout ? " on" : "");
      button.setAttribute("aria-pressed", layout.id === working.layout ? "true" : "false");
      button.appendChild(miniLayout(layout, "mini"));
      var text = document.createElement("span");
      text.textContent = layout.label;
      button.appendChild(text);
      button.addEventListener("click", function () {
        working.layout = layout.id;
        working.pool = fillPool(working.pool, layout.cells.length);
        touchGrid(card, working);
        replaceGridCard(card, grid);
      });
      picks.appendChild(button);
    });
    card.appendChild(picks);

    var layout = layoutById(working.layout) || layoutList()[0];
    if (layout) {
      var cellsLabel = document.createElement("label");
      cellsLabel.textContent = "Feeds";
      card.appendChild(cellsLabel);
      var board = miniLayout(layout, "cells");
      var parts = board.children;
      var options = feedChannels();
      layout.cells.forEach(function (cell, index) {
        var part = parts[index];
        var key = working.pool[index] || "";
        part.className = "cell" + (key ? "" : " empty");
        var text = document.createElement("span");
        text.textContent = channelLabel(key);
        var select = document.createElement("select");
        select.setAttribute("aria-label", "Cell " + (index + 1));
        var none = document.createElement("option");
        none.value = "";
        none.textContent = "Empty";
        select.appendChild(none);
        options.forEach(function (channel) {
          var option = document.createElement("option");
          option.value = channel.key;
          option.textContent = (channel.number ? channel.number + "  " : "") + (channel.name || "Channel");
          select.appendChild(option);
        });
        if (key && !options.some(function (channel) { return channel.key === key; })) {
          var missing = document.createElement("option");
          missing.value = key;
          missing.textContent = "Missing";
          select.appendChild(missing);
        }
        select.value = key;
        select.addEventListener("change", function () {
          working.pool[index] = select.value;
          touchGrid(card, working);
          text.textContent = channelLabel(select.value);
          part.className = "cell" + (select.value ? "" : " empty");
          showLiveNote(card, working);
        });
        part.appendChild(text);
        part.appendChild(select);
      });
      card.appendChild(board);
      var note = document.createElement("p");
      note.className = "hint live-note";
      card.appendChild(note);
      showLiveNote(card, working);
    }

    var row = document.createElement("div");
    row.className = "row";
    var save = document.createElement("button");
    save.type = "button";
    save.className = "act";
    save.textContent = "Save";
    save.addEventListener("click", function () {
      var current = layoutById(working.layout);
      var count = current ? current.cells.length : 0;
      api("grid", {
        id: working.id || undefined,
        name: working.name,
        layout: working.layout,
        cells: working.pool.slice(0, count)
      }).then(function (data) {
        state = data;
        delete gridEdits[card.getAttribute("data-gcard")];
        gridDrafts = gridDrafts.filter(function (item) { return item.localKey !== grid.localKey; });
        if (grid.localKey) delete gridEdits[grid.localKey];
        toast("Saved");
        render();
      }).catch(function (err) { toast(err.message); });
    });
    var del = document.createElement("button");
    del.type = "button";
    del.className = "ghost";
    del.textContent = "Delete";
    del.addEventListener("click", function () {
      if (!grid.id) {
        gridDrafts = gridDrafts.filter(function (item) { return item.localKey !== grid.localKey; });
        delete gridEdits[grid.localKey];
        render();
        return;
      }
      if (del.getAttribute("data-armed") !== "1") {
        del.setAttribute("data-armed", "1");
        del.textContent = "Confirm";
        return;
      }
      api("grid-delete", { id: grid.id }).then(function (data) {
        state = data;
        delete gridEdits[gridKeyOf(grid)];
        toast("Deleted");
        render();
      }).catch(function (err) { toast(err.message); });
    });
    row.appendChild(save);
    row.appendChild(del);
    card.appendChild(row);
    return card;
  }

  function showLiveNote(card, working) {
    var note = card.querySelector(".live-note");
    if (!note) return;
    var layout = layoutById(working.layout);
    var count = layout ? layout.cells.length : 0;
    var filled = working.pool.slice(0, count).filter(function (key) { return !!key; }).length;
    var max = (state && state.liveMax) || 0;
    if (max && filled > max) {
      note.hidden = false;
      note.textContent = "This TV plays " + max + " live. The rest show a still every 10 seconds.";
    } else {
      note.hidden = true;
      note.textContent = "";
    }
  }

  function replaceGridCard(card, grid) {
    var next = buildGridCard(grid);
    card.parentNode.replaceChild(next, card);
    return next;
  }

  function renderGrids() {
    var title = document.createElement("h2");
    title.className = "section-title";
    title.textContent = "Grids";
    view.appendChild(title);
    var box = document.createElement("div");
    box.className = "grids";
    gridCardList().forEach(function (grid) { box.appendChild(buildGridCard(grid)); });
    view.appendChild(box);
    var add = document.createElement("button");
    add.type = "button";
    add.className = "ghost add-grid";
    add.textContent = "Add grid";
    add.addEventListener("click", function () {
      gridSeq += 1;
      var draft = newGrid("gnew-" + gridSeq);
      gridDrafts.push(draft);
      gridEdits[draft.localKey] = draft;
      var card = buildGridCard(draft);
      box.appendChild(card);
      var input = card.querySelector("input");
      if (input) input.focus();
    });
    view.appendChild(add);
  }

  function gridIsEdited(card) {
    if (gridEdits[card.getAttribute("data-gcard")]) return true;
    return card.contains(document.activeElement) && document.activeElement !== document.body;
  }

  // Poll path: rebuild only grid cards nobody is editing and whose data changed.
  function syncGrids() {
    var box = view.querySelector("div.grids");
    if (!box) return;
    var wanted = {};
    var list = gridCardList();
    list.forEach(function (grid) { wanted[gridKeyOf(grid)] = grid; });
    Array.prototype.slice.call(box.querySelectorAll("section.card.grid")).forEach(function (card) {
      var key = card.getAttribute("data-gcard");
      var grid = wanted[key];
      if (!grid) {
        if (!gridIsEdited(card)) box.removeChild(card);
        return;
      }
      if (gridIsEdited(card)) return;
      if (card.getAttribute("data-sig") !== gridSignature(grid)) replaceGridCard(card, grid);
    });
    var have = {};
    Array.prototype.forEach.call(box.querySelectorAll("section.card.grid"), function (card) {
      have[card.getAttribute("data-gcard")] = true;
    });
    list.forEach(function (grid) {
      if (!have[gridKeyOf(grid)]) box.appendChild(buildGridCard(grid));
    });
  }

  function refresh() {
    return api("state").then(function (data) {
      state = data;
      if (data.theme) applyTheme(data.theme);
      if (screen === "setup") syncSetup();
      else {
        var sig = JSON.stringify({ channels: data.channels, now: data.now, prefs: data.prefs });
        if (renderedScreen === screen && sig === listSignature) showNow();
        else {
          listSignature = sig;
          render();
        }
      }
    }).catch(function () { /* A missed poll is retried in 2 seconds. Do not toast over the form. */ });
  }

  document.querySelectorAll("nav button").forEach(function (button) {
    button.addEventListener("click", function () {
      screen = button.getAttribute("data-view");
      render();
    });
  });

  fetch("theme.json").then(function (res) { return res.json(); }).then(applyTheme).catch(function () {});
  api("hello", {}).then(function () { saidHello = true; }).catch(function () {});
  refresh();
  setInterval(function () {
    if (!saidHello) return;
    refresh();
  }, 2000);
})();
