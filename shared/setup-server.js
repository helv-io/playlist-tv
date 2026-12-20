"use strict";

var http = require("http");
var fs = require("fs");
var path = require("path");
var crypto = require("crypto");
var os = require("os");
var channels = require("./channels");
var grids = require("./grids");

var HEADER_NAME = /^[!#$%&'*+.^_`|~0-9A-Za-z-]+$/;

function readJson(file) {
  return JSON.parse(fs.readFileSync(file, "utf8"));
}

function fieldsFor(schema, platform) {
  return (schema.playlist || []).filter(function (field) {
    if (!field.platforms || !field.platforms.length) return true;
    return field.platforms.indexOf(platform) !== -1;
  });
}

function isLan(ip) {
  if (!ip) return false;
  var host = String(ip).replace(/^::ffff:/, "");
  if (host === "127.0.0.1" || host === "::1") return true;
  if (host.indexOf("10.") === 0 || host.indexOf("192.168.") === 0 || host.indexOf("169.254.") === 0) return true;
  var match = /^172\.(\d+)\./.exec(host);
  if (match) {
    var n = Number(match[1]);
    return n >= 16 && n <= 31;
  }
  var low = host.toLowerCase();
  if (low.indexOf("fe80:") === 0) return true;
  if (low.indexOf("fc") === 0 || low.indexOf("fd") === 0) return true;
  return false;
}

function lanHost() {
  var ifaces = os.networkInterfaces();
  var fallback = null;
  var name;
  for (name in ifaces) {
    if (!Object.prototype.hasOwnProperty.call(ifaces, name)) continue;
    var list = ifaces[name] || [];
    var i;
    for (i = 0; i < list.length; i++) {
      var item = list[i];
      var family = item.family;
      if (item.internal) continue;
      if (family !== "IPv4" && family !== 4) continue;
      if (!isLan(item.address)) continue;
      if (/^(wlan|wifi|eth|en|usb)/i.test(name)) return item.address;
      if (!fallback) fallback = item.address;
    }
  }
  return fallback || "127.0.0.1";
}

function same(a, b) {
  var left = String(a);
  var right = String(b);
  var n = Math.max(left.length, right.length);
  var diff = left.length ^ right.length;
  var i;
  for (i = 0; i < n; i++) {
    diff |= (i < left.length ? left.charCodeAt(i) : 0) ^ (i < right.length ? right.charCodeAt(i) : 0);
  }
  return diff === 0;
}

function countEntries(text) {
  var n = 0;
  var pending = false;
  var lines = String(text || "").replace(/^\uFEFF/, "").split("\n");
  var i;
  for (i = 0; i < lines.length; i++) {
    var line = lines[i].replace(/\r$/, "").trim();
    if (!line) continue;
    if (line.toUpperCase().indexOf("#EXTINF:") === 0) {
      pending = true;
      continue;
    }
    if (line.charAt(0) === "#") continue;
    if (pending) {
      n++;
      pending = false;
    }
  }
  return n;
}

function checkHeaders(text) {
  var lines = String(text || "").split("\n");
  var count = 0;
  var i;
  for (i = 0; i < lines.length; i++) {
    var raw = lines[i];
    if (raw.indexOf("\r") >= 0) return "Headers must be one Name: value per line.";
    var line = raw.trim();
    if (!line) continue;
    var colon = line.indexOf(":");
    if (colon <= 0) return "Headers must be one Name: value per line.";
    var name = line.substring(0, colon).trim();
    var value = line.substring(colon + 1).trim();
    if (!HEADER_NAME.test(name) || name.length > 256 || value.length > 4096) {
      return "Headers must be one Name: value per line.";
    }
    count++;
    if (count > 20) return "Headers must be one Name: value per line.";
  }
  return "";
}

function normalizePlaylist(input, previous, schema) {
  var src = input || {};
  var prev = previous || {};
  var playlist = { id: String(src.id || prev.id || "") };
  var i;
  for (i = 0; i < schema.length; i++) {
    var field = schema[i];
    var raw = Object.prototype.hasOwnProperty.call(src, field.key) ? src[field.key] : prev[field.key];
    if (field.type === "bool") {
      playlist[field.key] = raw == null ? !!field["default"] : raw === true || raw === "true" || raw === 1 || raw === "1";
      continue;
    }
    var text = raw == null ? "" : String(raw);
    if (text.length > (field.maxLength || 4000)) return { error: "That value is too long." };
    if ((field.key === "user" || field.key === "password") && (text.indexOf("\n") >= 0 || text.indexOf("\r") >= 0)) {
      return { error: "Username and password cannot contain line breaks." };
    }
    if (field.key === "headers") {
      var headerError = checkHeaders(text);
      if (headerError) return { error: headerError };
    }
    playlist[field.key] = field.key === "name" || field.key === "url" ? text.trim() : text;
  }
  if (!playlist.url) return { error: "Playlist URL must start with http:// or https://." };
  if (playlist.url.indexOf("http://") !== 0 && playlist.url.indexOf("https://") !== 0) {
    return { error: "Playlist URL must start with http:// or https://." };
  }
  if (!playlist.id) playlist.id = crypto.randomBytes(8).toString("hex");
  if (!/^[A-Za-z0-9._-]{1,80}$/.test(playlist.id)) return { error: "That value is too long." };
  return { playlist: playlist };
}

function snapshotOf(store, schema, theme, layouts, liveMax) {
  var raw = store.snapshot();
  var prefs = raw.prefs || { order: [], hidden: [], favorite: [] };
  return {
    playlists: raw.playlists || [],
    channels: channels.decorate(raw.channels || [], prefs),
    grids: raw.grids || [],
    layouts: layouts,
    liveMax: raw.liveMax || liveMax,
    now: raw.now || null,
    schema: schema,
    theme: theme
  };
}

function headerMap(playlist) {
  var headers = { "Cache-Control": "no-cache" };
  var lines = String(playlist.headers || "").split("\n");
  var i;
  for (i = 0; i < lines.length; i++) {
    var line = lines[i].trim();
    if (!line) continue;
    var colon = line.indexOf(":");
    if (colon <= 0) continue;
    headers[line.substring(0, colon).trim()] = line.substring(colon + 1).trim();
  }
  if (playlist.user && !headers.Authorization && !headers.authorization) {
    headers.Authorization = "Basic " + Buffer.from(playlist.user + ":" + (playlist.password || ""), "utf8").toString("base64");
  }
  return headers;
}

function fetchText(url, headers) {
  var current = url;
  var guard = 0;
  function once() {
    if (guard++ > 3) return Promise.reject(new Error("Could not read that playlist"));
    var prev = new URL(current);
    var timer;
    var clear = function () { clearTimeout(timer); };
    return new Promise(function (resolve, reject) {
      timer = setTimeout(function () { reject(new Error("Could not read that playlist")); }, 8000);
      fetch(current, { headers: headers, redirect: "manual" }).then(function (res) {
        if (res.status >= 300 && res.status < 400) {
          var loc = res.headers.get("location");
          if (!loc) throw new Error("Could not read that playlist");
          var next = new URL(loc, current);
          if (next.host !== prev.host) throw new Error("Could not read that playlist");
          current = next.toString();
          return null;
        }
        if (!res.ok) throw new Error("Could not read that playlist");
        return res.arrayBuffer();
      }).then(function (buf) {
        clear();
        if (buf == null) {
          resolve(null);
          return;
        }
        if (buf.byteLength > 2 * 1024 * 1024) throw new Error("Playlist is too large");
        resolve(Buffer.from(buf).toString("utf8"));
      }).catch(function (err) {
        clear();
        reject(err instanceof Error && err.message ? err : new Error("Could not read that playlist"));
      });
    }).then(function (text) {
      if (text == null) return once();
      return text;
    });
  }
  return once();
}

function send(res, status, body, type) {
  var payload = Buffer.from(body);
  res.writeHead(status, {
    "Content-Type": type || "application/json; charset=utf-8",
    "Content-Length": payload.length,
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff"
  });
  res.end(payload);
}

function json(res, status, value) {
  send(res, status, JSON.stringify(value));
}

function createSetupServer(options) {
  var platform = options.platform || "webos";
  var schema = fieldsFor(options.schema, platform);
  var theme = options.theme;
  var layouts = options.layouts || { layouts: [] };
  var liveMax = options.liveMax || 0;
  var phoneDir = options.phoneDir;
  var store = options.store;
  var token = options.token || crypto.randomBytes(16).toString("hex");
  var files = {
    "/": "index.html",
    "/index.html": "index.html",
    "/phone.css": "phone.css",
    "/phone.js": "phone.js",
    "/theme.json": null
  };
  var types = {
    "index.html": "text/html; charset=utf-8",
    "phone.css": "text/css; charset=utf-8",
    "phone.js": "text/javascript; charset=utf-8"
  };

  function fail(res, status, message) {
    json(res, status, { error: message });
  }

  function okState(res, event) {
    if (event && options.onEvent) options.onEvent(event);
    json(res, 200, snapshotOf(store, schema, theme, layouts, liveMax));
  }

  function route(method, pathname, body, res) {
    if (method === "GET" && (pathname === "/" || pathname === "/index.html" || pathname === "/phone.css" || pathname === "/phone.js")) {
      var name = files[pathname];
      var file = path.join(phoneDir, name);
      fs.readFile(file, function (err, data) {
        if (err) return fail(res, 404, "Not found");
        send(res, 200, data, types[name]);
      });
      return;
    }
    if (method === "GET" && pathname === "/theme.json") {
      send(res, 200, JSON.stringify(theme), "application/json; charset=utf-8");
      return;
    }
    if (method === "GET" && pathname === "/api/state") return okState(res);
    if (method === "POST" && pathname === "/api/hello") return okState(res, "connect");
    var parsed;
    try { parsed = body ? JSON.parse(body) : {}; } catch (e) { return fail(res, 400, "Could not read that."); }
    if (method === "POST" && pathname === "/api/playlist") {
      var found = null;
      var list = (store.snapshot().playlists || []);
      var i;
      for (i = 0; i < list.length; i++) if (list[i].id === parsed.id) found = list[i];
      var normalized = normalizePlaylist(parsed, found, schema);
      if (normalized.error) return fail(res, 400, normalized.error);
      store.savePlaylist(normalized.playlist, function (err) {
        if (err) return fail(res, 400, err.message || "Could not save.");
        okState(res, "save");
      });
      return;
    }
    if (method === "POST" && pathname === "/api/delete") {
      if (!parsed.id) return fail(res, 400, "Could not save.");
      store.deletePlaylist(String(parsed.id), function (err) {
        if (err) return fail(res, 400, err.message || "Could not save.");
        okState(res, "save");
      });
      return;
    }
    if (method === "POST" && pathname === "/api/validate") {
      var check = normalizePlaylist(parsed, null, schema);
      if (check.error) return fail(res, 400, check.error);
      fetchText(check.playlist.url, headerMap(check.playlist)).then(function (text) {
        json(res, 200, { channels: countEntries(text) });
      }).catch(function (err) {
        fail(res, 400, err.message || "Could not read that playlist");
      });
      return;
    }
    if (method === "POST" && pathname === "/api/grid") {
      var before = null;
      var known = store.snapshot().grids || [];
      var g;
      for (g = 0; g < known.length; g++) if (known[g].id === parsed.id) before = known[g];
      var grid = grids.normalizeGrid(parsed, before, layouts);
      if (grid.error) return fail(res, 400, grid.error);
      store.saveGrid(grid.grid, function (err) {
        if (err) return fail(res, 400, err.message || "Could not save.");
        okState(res, "save");
      });
      return;
    }
    if (method === "POST" && pathname === "/api/grid-delete") {
      if (!parsed.id) return fail(res, 400, "Could not save.");
      store.deleteGrid(String(parsed.id), function (err) {
        if (err) return fail(res, 400, err.message || "Could not save.");
        okState(res, "save");
      });
      return;
    }
    if (method === "POST" && pathname === "/api/channel") {
      store.updateChannel(parsed, function (err) {
        if (err) return fail(res, 400, err.message || "Could not save.");
        okState(res, "save");
      });
      return;
    }
    if (method === "POST" && pathname === "/api/remote") {
      var action = parsed.action;
      if (action !== "up" && action !== "down" && action !== "play") return fail(res, 400, "Could not do that.");
      store.remote({ action: action, key: parsed.key ? String(parsed.key) : "" }, function (err) {
        if (err) return fail(res, 400, err.message || "Could not do that.");
        okState(res);
      });
      return;
    }
    fail(res, 404, "Not found");
  }

  var server = http.createServer(function (req, res) {
    var remote = req.socket.remoteAddress || "";
    if (!isLan(remote)) return fail(res, 403, "LAN only");
    var url = new URL(req.url, "http://127.0.0.1");
    var match = /^\/s\/([0-9a-f]+)(\/.*)?$/.exec(url.pathname);
    if (!match || !same(match[1], token)) return fail(res, 401, "This setup link has expired");
    var pathname = match[2] || "/";
    if (pathname.length > 1 && pathname.charAt(pathname.length - 1) === "/") pathname = pathname.slice(0, -1);
    if (pathname === "") pathname = "/";
    var chunks = [];
    var size = 0;
    req.on("data", function (buf) {
      size += buf.length;
      if (size > 65536) {
        fail(res, 400, "That value is too long.");
        req.destroy();
        return;
      }
      chunks.push(buf);
    });
    req.on("end", function () {
      if (res.writableEnded) return;
      route(req.method || "GET", pathname, Buffer.concat(chunks).toString("utf8"), res);
    });
  });

  function pageUrl(port) {
    var host = options.host || lanHost();
    return "http://" + host + ":" + port + "/s/" + token + "/";
  }

  return {
    server: server,
    token: token,
    isLan: isLan,
    pageUrl: pageUrl,
    listen: function (cb) {
      server.listen(0, "0.0.0.0", function () {
        var port = server.address().port;
        cb(null, { port: port, token: token, url: pageUrl(port) });
      });
    },
    close: function (cb) { server.close(cb); }
  };
}

function memoryStore(initial) {
  var state = {
    playlists: (initial && initial.playlists) || [],
    channels: (initial && initial.channels) || [],
    now: (initial && initial.now) || null,
    grids: (initial && initial.grids) || [],
    prefs: (initial && initial.prefs) || { order: [], hidden: [], favorite: [] }
  };
  function clone() {
    return JSON.parse(JSON.stringify(state));
  }
  return {
    snapshot: clone,
    replace: function (next) {
      if (!next) return;
      if (next.playlists) state.playlists = next.playlists;
      if (next.channels) state.channels = next.channels;
      if (Object.prototype.hasOwnProperty.call(next, "now")) state.now = next.now;
      if (next.prefs) state.prefs = next.prefs;
      if (next.grids) state.grids = next.grids;
      if (next.liveMax) state.liveMax = next.liveMax;
    },
    saveGrid: function (grid, cb) {
      var next = grids.upsert(state.grids, grid);
      if (!next) return cb(new Error("Delete a grid first. This TV keeps up to " + grids.MAX_GRIDS + "."));
      state.grids = next;
      cb(null);
    },
    deleteGrid: function (id, cb) {
      state.grids = state.grids.filter(function (item) { return item.id !== id; });
      cb(null);
    },
    savePlaylist: function (playlist, cb) {
      var next = [];
      var replaced = false;
      var i;
      for (i = 0; i < state.playlists.length; i++) {
        if (state.playlists[i].id === playlist.id) {
          next.push(playlist);
          replaced = true;
        } else next.push(state.playlists[i]);
      }
      if (!replaced) next.push(playlist);
      state.playlists = next;
      cb(null);
    },
    deletePlaylist: function (id, cb) {
      state.playlists = state.playlists.filter(function (item) { return item.id !== id; });
      cb(null);
    },
    updateChannel: function (body, cb) {
      var key = String(body.key || "");
      if (!key) return cb(new Error("Could not save."));
      var prefs = state.prefs;
      function toggle(listName, value) {
        var list = (prefs[listName] || []).filter(function (item) { return item !== key; });
        if (value) list.push(key);
        prefs[listName] = list;
      }
      if (Object.prototype.hasOwnProperty.call(body, "hidden")) toggle("hidden", !!body.hidden);
      if (Object.prototype.hasOwnProperty.call(body, "favorite")) toggle("favorite", !!body.favorite);
      if (body.move === "up" || body.move === "down") {
        var keys = channels.orderOf(state.channels, prefs);
        prefs.order = channels.moveKey(keys, key, body.move === "up" ? -1 : 1);
      }
      state.prefs = prefs;
      cb(null);
    },
    remote: function (body, cb) {
      if (body.action === "play") {
        var rows = channels.playback(state.channels, state.prefs);
        var i;
        for (i = 0; i < rows.length; i++) {
          if (rows[i].key === body.key) {
            state.now = { key: rows[i].key, name: rows[i].name, number: rows[i].number };
            return cb(null);
          }
        }
        return cb(new Error("No channel"));
      }
      var list = channels.playback(state.channels, state.prefs);
      if (!list.length) return cb(new Error("No channels yet."));
      var index = -1;
      for (var n = 0; n < list.length; n++) if (state.now && list[n].key === state.now.key) index = n;
      var delta = body.action === "up" ? 1 : -1;
      var nextIndex = index < 0 ? (delta > 0 ? 0 : list.length - 1) : (index + delta + list.length) % list.length;
      var next = list[nextIndex];
      state.now = { key: next.key, name: next.name, number: next.number };
      cb(null);
    }
  };
}

module.exports = {
  createSetupServer: createSetupServer,
  memoryStore: memoryStore,
  isLan: isLan,
  countEntries: countEntries,
  normalizePlaylist: normalizePlaylist,
  fieldsFor: fieldsFor,
  readJson: readJson,
  lanHost: lanHost
};
