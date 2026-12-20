"use strict";

var assert = require("assert");
var http = require("http");
var path = require("path");
var setup = require("../../shared/setup-server");
var channels = require("../../shared/channels");
var qr = require("../../shared/qr");

var root = path.join(__dirname, "..", "..");
var schema = setup.readJson(path.join(root, "shared", "settings.json"));
var theme = setup.readJson(path.join(root, "shared", "theme.json"));

function testSchema() {
  var phone = setup.fieldsFor(schema, "webos").map(function (field) { return field.key; });
  ["url", "name", "cache", "user", "password", "headers"].forEach(function (key) {
    assert.ok(phone.indexOf(key) >= 0, key);
  });
  assert.ok(phone.indexOf("showOnHome") < 0);
  var android = setup.fieldsFor(schema, "android").map(function (field) { return field.key; });
  assert.ok(android.indexOf("showOnHome") >= 0);
  assert.ok(android.indexOf("useLastFrame") >= 0);
  schema.playlist.forEach(function (field) {
    assert.ok(field.label, field.key);
    assert.ok(field.phone !== false, field.key);
  });
  assert.strictEqual(theme.accent.toLowerCase(), "#9040f0");
  assert.strictEqual(theme.onAccent.toLowerCase(), "#ffffff");
}

function testChannels() {
  var rows = [
    { key: "a", name: "A", number: "1" },
    { key: "b", name: "B", number: "2" },
    { key: "c", name: "C", number: "3" }
  ];
  var moved = channels.moveKey(channels.orderOf(rows, {}), "b", -1);
  assert.deepStrictEqual(moved, ["b", "a", "c"]);
  var prefs = { order: moved, hidden: ["a"], favorite: ["c"] };
  var shown = channels.decorate(rows, prefs);
  assert.strictEqual(shown[0].key, "b");
  assert.strictEqual(shown[1].hidden, true);
  assert.deepStrictEqual(channels.playback(rows, prefs).map(function (row) { return row.key; }), ["b", "c"]);
}

function testQr() {
  var url = "http://192.168.1.20:43210/s/" + "ab".repeat(16) + "/";
  var code = qr.matrix(url);
  assert.ok(code.size >= 21);
  assert.strictEqual(code.modules[0][0], 1);
  assert.strictEqual(code.modules.length, code.size);
  assert.throws(function () { qr.matrix("x".repeat(400)); });
}

function testLan() {
  assert.strictEqual(setup.isLan("192.168.1.20"), true);
  assert.strictEqual(setup.isLan("10.0.0.8"), true);
  assert.strictEqual(setup.isLan("172.16.0.1"), true);
  assert.strictEqual(setup.isLan("172.32.0.1"), false);
  assert.strictEqual(setup.isLan("8.8.8.8"), false);
  assert.strictEqual(setup.isLan("127.0.0.1"), true);
  assert.strictEqual(setup.isLan("::ffff:192.168.0.2"), true);
}

function request(url, method, body) {
  return new Promise(function (resolve, reject) {
    var target = new URL(url);
    var req = http.request({
      hostname: target.hostname,
      port: target.port,
      path: target.pathname,
      method: method || "GET",
      headers: body ? { "Content-Type": "application/json", "Content-Length": Buffer.byteLength(body) } : {}
    }, function (res) {
      var chunks = [];
      res.on("data", function (buf) { chunks.push(buf); });
      res.on("end", function () {
        resolve({ status: res.statusCode, body: Buffer.concat(chunks).toString("utf8") });
      });
    });
    req.on("error", reject);
    if (body) req.write(body);
    req.end();
  });
}

function testServer() {
  var events = [];
  var store = setup.memoryStore({
    playlists: [],
    channels: [
      { key: "door", name: "Front door", number: "1" },
      { key: "yard", name: "Yard", number: "2" }
    ]
  });
  var session = setup.createSetupServer({
    platform: "webos",
    schema: schema,
    theme: theme,
    phoneDir: path.join(root, "shared", "phone"),
    store: store,
    host: "127.0.0.1",
    token: "ab".repeat(16),
    onEvent: function (kind) { events.push(kind); }
  });
  return new Promise(function (resolve, reject) {
    session.listen(function (err, info) {
      if (err) return reject(err);
      var base = info.url;
      request(base.replace("/s/" + info.token + "/", "/nope")).then(function (denied) {
        assert.strictEqual(denied.status, 401);
        return request(base);
      }).then(function (page) {
        assert.strictEqual(page.status, 200);
        assert.ok(page.body.indexOf("Playlist TV") >= 0);
        return request(base + "api/hello", "POST", "{}");
      }).then(function (hello) {
        assert.strictEqual(hello.status, 200);
        assert.ok(events.indexOf("connect") >= 0);
        return request(base + "api/playlist", "POST", JSON.stringify({
          url: "https://example.com/channels.m3u",
          name: "Cameras",
          cache: false
        }));
      }).then(function (saved) {
        assert.strictEqual(saved.status, 200);
        var data = JSON.parse(saved.body);
        assert.strictEqual(data.playlists.length, 1);
        assert.strictEqual(data.playlists[0].name, "Cameras");
        assert.ok(data.schema.some(function (field) { return field.key === "headers"; }));
        return request(base + "api/channel", "POST", JSON.stringify({ key: "door", hidden: true }));
      }).then(function (hidden) {
        var data = JSON.parse(hidden.body);
        assert.strictEqual(data.channels[0].hidden, true);
        return request(base + "api/remote", "POST", JSON.stringify({ action: "up" }));
      }).then(function (remote) {
        var data = JSON.parse(remote.body);
        assert.strictEqual(data.now.key, "yard");
        return request(base + "api/playlist", "POST", JSON.stringify({ url: "ftp://nope" }));
      }).then(function (bad) {
        assert.strictEqual(bad.status, 400);
        session.close(function () { resolve(); });
      }).catch(function (error) {
        session.close(function () { reject(error); });
      });
    });
  });
}

function testPlaylistCount() {
  var server = http.createServer(function (req, res) {
    res.setHeader("Content-Type", "audio/mpegurl");
    res.end("#EXTM3U\n#EXTINF:-1 tvg-id=\"a\",Door\nhttp://example.com/a\n#EXTINF:-1,Yard\nhttp://example.com/b\n");
  });
  return new Promise(function (resolve, reject) {
    server.listen(0, "127.0.0.1", function () {
      var port = server.address().port;
      var store = setup.memoryStore();
      var session = setup.createSetupServer({
        platform: "android",
        schema: schema,
        theme: theme,
        phoneDir: path.join(root, "shared", "phone"),
        store: store,
        host: "127.0.0.1",
        token: "cd".repeat(16)
      });
      session.listen(function (err, info) {
        request(info.url + "api/validate", "POST", JSON.stringify({ url: "http://127.0.0.1:" + port + "/list.m3u" }))
          .then(function (res) {
            assert.strictEqual(res.status, 200);
            assert.strictEqual(JSON.parse(res.body).channels, 2);
            session.close(function () { server.close(function () { resolve(); }); });
          }).catch(function (error) {
            session.close(function () { server.close(function () { reject(error); }); });
          });
      });
    });
  });
}

testSchema();
testChannels();
testQr();
testLan();
testServer().then(testPlaylistCount).then(function () {
  console.log("setup ok");
}).catch(function (err) {
  console.error(err);
  process.exit(1);
});
