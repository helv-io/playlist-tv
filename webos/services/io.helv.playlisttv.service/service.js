"use strict";

/*
 * Phone setup for Playlist TV.
 *
 * The web app cannot listen on a port. This Node service does. It is installed
 * at usr/palm/services/io.helv.playlisttv.service, and packageinfo.json lists
 * it next to the app so Luna registers the name. The app subscribes to
 * luna://io.helv.playlisttv.service/session and pushes state with /push.
 *
 * While a session subscription is open, the service holds a Luna activity so
 * the elevated runner does not exit. Closing Playlist TV drops that activity,
 * the cancel handler closes the port, and the runner exits after it goes idle.
 * Elevation is an install step, not something the app does on launch.
 */

var fs = require("fs");
var path = require("path");

function load(name) {
  var local = path.join(__dirname, name);
  if (fs.existsSync(local)) return require(local);
  return require(path.join(__dirname, "../../../shared", name));
}

function resolveSharedFile(name, base) {
  var root = base || __dirname;
  var local = path.join(root, name);
  if (fs.existsSync(local)) return local;
  var devCopy = path.join(root, "../../../shared", name);
  if (fs.existsSync(devCopy)) return devCopy;
  return local;
}

function resolvePhoneDir(base) {
  var root = base || __dirname;
  var local = path.join(root, "phone");
  if (fs.existsSync(path.join(local, "index.html"))) return local;
  var devCopy = path.join(root, "../../../shared/phone");
  if (fs.existsSync(path.join(devCopy, "index.html"))) return devCopy;
  return local;
}

function phoneDir() {
  return resolvePhoneDir(__dirname);
}

function sharedFile(name) {
  return resolveSharedFile(name, __dirname);
}

function usefulAddress(ip) {
  if (!ip || ip === "0.0.0.0") return false;
  if (ip === "127.0.0.1" || ip.indexOf("127.") === 0) return false;
  return setup.isLan(ip);
}

function pickLanAddress(status) {
  var wifi = status && status.wifi && status.wifi.ipAddress;
  var wired = status && status.wired && status.wired.ipAddress;
  if (usefulAddress(wifi)) return wifi;
  if (usefulAddress(wired)) return wired;
  return "";
}

function sessionEvent(info) {
  if (!info || !info.url) return null;
  return { event: "ready", url: info.url };
}

function guardListen(server, onError) {
  server.on("error", function (err) {
    if (onError) onError(err);
  });
}

// The app calls push with { payload: snapshot }. webos-service hands the whole
// call body over as message.payload, so the snapshot sits one level down.
function pushedSnapshot(body) {
  if (!body || typeof body !== "object") return null;
  if (body.payload && typeof body.payload === "object") return body.payload;
  return body;
}

// The last snapshot the app pushed, kept next to the service so a restarted
// service still knows the TV's playlists before the app pushes again.
function snapshotFile(base) {
  return path.join(base || __dirname, "last-snapshot.json");
}

function loadSnapshot(file) {
  try {
    var data = JSON.parse(fs.readFileSync(file, "utf8"));
    return data && typeof data === "object" ? data : null;
  } catch (err) {
    return null;
  }
}

function saveSnapshot(file, snap) {
  try {
    var tmp = file + ".tmp";
    fs.writeFileSync(tmp, JSON.stringify(snap));
    fs.renameSync(tmp, file);
    return true;
  } catch (err) {
    return false;
  }
}

function registerSession(target, onRequest, onCancel) {
  if (typeof onCancel !== "function") throw new Error("session requires a cancel handler");
  return target.register("session", onRequest, onCancel);
}

function createSessionLife(manager) {
  var subscribers = 0;
  var spec = null;
  var pending = false;
  function drop() {
    if (pending) return;
    if (!spec || !manager) return;
    var current = spec;
    spec = null;
    manager.complete(current, function () {});
  }
  function hold() {
    if (spec || pending || !manager) return;
    pending = true;
    manager.create("setup-session", function (created) {
      pending = false;
      if (created && created.activityId) spec = created;
      if (subscribers === 0) drop();
    });
  }
  return {
    subscribed: function () {
      subscribers += 1;
      if (subscribers === 1) hold();
    },
    unsubscribed: function () {
      if (subscribers > 0) subscribers -= 1;
      if (subscribers === 0) drop();
    },
    held: function () { return !!(spec || pending); },
    count: function () { return subscribers; }
  };
}

var setup = load("setup-server.js");
var Service = null;
try {
  Service = require("webos-service");
} catch (e) {
  Service = null;
}

if (Service) {
  var service = new Service("io.helv.playlisttv.service");
  if (service.activityManager) service.activityManager.idleTimeout = 20;
  var life = createSessionLife(service.activityManager);
  var stateFile = snapshotFile(__dirname);
  var store = setup.memoryStore(loadSnapshot(stateFile) || undefined);
  function persist() { saveSnapshot(stateFile, store.snapshot()); }
  var schema = setup.readJson(sharedFile("settings.json"));
  var theme = setup.readJson(sharedFile("theme.json"));
  var layouts = setup.readJson(sharedFile("layouts.json"));
  var session = null;
  var info = null;
  var starting = false;
  var subscribers = [];

  function notify(event, remote) {
    var snap = store.snapshot();
    subscribers.forEach(function (message) {
      try {
        message.respond({
          returnValue: true,
          subscribed: true,
          event: event,
          url: info ? info.url : "",
          port: info ? info.port : 0,
          playlists: snap.playlists,
          prefs: snap.prefs,
          grids: snap.grids,
          now: snap.now,
          remote: remote || null
        });
      } catch (err) {
        /* The app is already gone. */
      }
    });
  }

  function fallbackHost() {
    var host = setup.lanHost();
    if (usefulAddress(host)) return host;
    return "";
  }

  function askStatus(uri, cb) {
    var settled = false;
    function finish(status) {
      if (settled) return;
      settled = true;
      cb(status);
    }
    try {
      service.call(uri, {}, function (res) {
        var payload = res && res.payload ? res.payload : res;
        if (!payload || (payload.returnValue === false && !payload.wifi && !payload.wired)) finish(null);
        else finish(payload);
      });
    } catch (err) {
      finish(null);
    }
    setTimeout(function () { finish(null); }, 1500);
  }

  function chooseHost(cb) {
    askStatus("luna://com.webos.service.connectionmanager/getStatus", function (status) {
      var ip = pickLanAddress(status);
      if (ip) return cb(ip);
      askStatus("luna://com.palm.connectionmanager/getStatus", function (older) {
        cb(pickLanAddress(older) || fallbackHost());
      });
    });
  }

  function ensureServer() {
    if (session || starting) return;
    starting = true;
    chooseHost(function (host) {
      if (!subscribers.length) {
        // Everyone left while we looked up the address.
        starting = false;
        return;
      }
      var options = {
        platform: "webos",
        schema: schema,
        theme: theme,
        layouts: layouts,
        phoneDir: phoneDir(),
        store: store,
        onEvent: function (event) {
          if (event === "save") persist();
          notify(event, null);
        }
      };
      if (host) options.host = host;
      session = setup.createSetupServer(options);
      var originalRemote = store.remote;
      store.remote = function (body, cb) {
        originalRemote(body, function (err) {
          if (!err) notify("remote", body);
          cb(err);
        });
      };
      guardListen(session.server, function () {
        var failed = session;
        session = null;
        starting = false;
        info = null;
        if (failed) {
          try { failed.close(function () {}); } catch (err) { /* already closed */ }
        }
      });
      session.listen(function (err, started) {
        starting = false;
        if (!started || !started.url) return;
        info = started;
        notify("ready", null);
      });
    });
  }

  function stopServer() {
    if (!session) return;
    var current = session;
    session = null;
    info = null;
    current.close(function () {});
  }

  function onSessionRequest(message) {
    if (!message.isSubscription) {
      message.respond({ returnValue: false, errorText: "Subscribe from the app" });
      return;
    }
    subscribers.push(message);
    life.subscribed();
    ensureServer();
    var reply = { returnValue: true, subscribed: true };
    // Lets the app restore its grids if its own storage was cleared.
    var known = store.snapshot().grids;
    if (known && known.length) reply.grids = known;
    var ready = sessionEvent(info);
    if (ready) {
      reply.event = ready.event;
      reply.url = ready.url;
    }
    message.respond(reply);
  }

  function onSessionCancel(message) {
    subscribers = subscribers.filter(function (item) { return item !== message; });
    life.unsubscribed();
    if (!subscribers.length) stopServer();
  }

  registerSession(service, onSessionRequest, onSessionCancel);

  service.register("push", function (message) {
    store.replace(pushedSnapshot(message.payload));
    persist();
    message.respond({ returnValue: true });
  });
}

module.exports = {
  pickLanAddress: pickLanAddress,
  resolveSharedFile: resolveSharedFile,
  resolvePhoneDir: resolvePhoneDir,
  sessionEvent: sessionEvent,
  guardListen: guardListen,
  createSessionLife: createSessionLife,
  registerSession: registerSession,
  pushedSnapshot: pushedSnapshot,
  snapshotFile: snapshotFile,
  loadSnapshot: loadSnapshot,
  saveSnapshot: saveSnapshot
};
