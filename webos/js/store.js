/* Playlists live in localStorage. Stream URLs are stored only when caching is on. */
(function (root) {
  var KEY = "playlisttv.playlists";
  var STREAMS = "playlisttv.streamcache";
  var PREFS = "playlisttv.channelprefs";
  var GRIDS = "playlisttv.grids";

  function uid() {
    var s = "";
    var i;
    for (i = 0; i < 16; i++) s += Math.floor(Math.random() * 16).toString(16);
    return s;
  }

  function read() {
    try {
      var parsed = JSON.parse(localStorage.getItem(KEY) || "[]");
      return Array.isArray(parsed) ? parsed : [];
    } catch (e) {
      return [];
    }
  }

  function write(list) {
    localStorage.setItem(KEY, JSON.stringify(list));
  }

  function list() {
    return read();
  }

  function save(playlist) {
    var all = read();
    var i;
    for (i = 0; i < all.length; i++) {
      if (all[i].id === playlist.id) {
        all[i] = playlist;
        write(all);
        return playlist;
      }
    }
    all.push(playlist);
    write(all);
    return playlist;
  }

  function remove(id) {
    write(read().filter(function (item) { return item.id !== id; }));
    var cache = streamMap();
    var next = {};
    var key;
    for (key in cache) {
      if (cache.hasOwnProperty(key) && key.indexOf(id + "\u001f") !== 0) next[key] = cache[key];
    }
    localStorage.setItem(STREAMS, JSON.stringify(next));
  }

  function upsertFromParams(params) {
    if (!params || !params.playlist) return null;
    var url = String(params.playlist).trim();
    if (url.indexOf("http://") !== 0 && url.indexOf("https://") !== 0) return null;
    var all = read();
    var existing = null;
    var i;
    for (i = 0; i < all.length; i++) {
      if (all[i].url === url) existing = all[i];
    }
    var playlist = {
      id: existing ? existing.id : uid(),
      name: params.name != null ? String(params.name) : existing ? existing.name : "",
      url: url,
      cache: params.cache != null ? truthy(params.cache) : existing ? !!existing.cache : false,
      user: params.user != null ? String(params.user) : existing ? existing.user : "",
      password: params.password != null ? String(params.password) : existing ? existing.password : "",
      headers: params.headers != null ? String(params.headers) : existing ? existing.headers : ""
    };
    save(playlist);
    return playlist;
  }

  function truthy(value) {
    return value === true || value === 1 || value === "1" || value === "true";
  }

  function streamMap() {
    try {
      var parsed = JSON.parse(localStorage.getItem(STREAMS) || "{}");
      return parsed && typeof parsed === "object" ? parsed : {};
    } catch (e) {
      return {};
    }
  }

  function streamKey(playlistId, entryKey) {
    return playlistId + "\u001f" + entryKey;
  }

  function cachedUrl(playlistId, entryKey) {
    return streamMap()[streamKey(playlistId, entryKey)] || "";
  }

  function putCachedUrl(playlistId, entryKey, url) {
    var map = streamMap();
    map[streamKey(playlistId, entryKey)] = url;
    localStorage.setItem(STREAMS, JSON.stringify(map));
  }

  function dropCachedUrl(playlistId, entryKey) {
    var map = streamMap();
    delete map[streamKey(playlistId, entryKey)];
    localStorage.setItem(STREAMS, JSON.stringify(map));
  }

  function prefs() {
    try {
      var parsed = JSON.parse(localStorage.getItem(PREFS) || "{}");
      return {
        order: Array.isArray(parsed.order) ? parsed.order : [],
        hidden: Array.isArray(parsed.hidden) ? parsed.hidden : [],
        favorite: Array.isArray(parsed.favorite) ? parsed.favorite : []
      };
    } catch (e) {
      return { order: [], hidden: [], favorite: [] };
    }
  }

  function savePrefs(next) {
    localStorage.setItem(PREFS, JSON.stringify({
      order: next.order || [],
      hidden: next.hidden || [],
      favorite: next.favorite || []
    }));
  }

  function grids() {
    try {
      var parsed = JSON.parse(localStorage.getItem(GRIDS) || "[]");
      return Array.isArray(parsed) ? parsed.filter(function (grid) {
        return grid && grid.id && Array.isArray(grid.cells);
      }) : [];
    } catch (e) {
      return [];
    }
  }

  function saveGrids(list) {
    localStorage.setItem(GRIDS, JSON.stringify(list || []));
  }

  root.PlaylistStore = {
    list: list,
    save: save,
    remove: remove,
    upsertFromParams: upsertFromParams,
    cachedUrl: cachedUrl,
    putCachedUrl: putCachedUrl,
    dropCachedUrl: dropCachedUrl,
    uid: uid,
    prefs: prefs,
    savePrefs: savePrefs,
    grids: grids,
    saveGrids: saveGrids
  };
})(window);
