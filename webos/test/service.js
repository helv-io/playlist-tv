"use strict";

var assert = require("assert");
var service = require("../services/io.helv.playlisttv.service/service.js");

var snap = { playlists: [{ id: "p1", name: "Cameras", url: "https://example.com/c.m3u" }] };
assert.deepStrictEqual(service.pushedSnapshot({ payload: snap }), snap);
assert.deepStrictEqual(service.pushedSnapshot(snap), snap);
assert.strictEqual(service.pushedSnapshot(null), null);
console.log("service ok");

var fs = require("fs");
var os = require("os");
var path = require("path");
var dir = fs.mkdtempSync(path.join(os.tmpdir(), "ptv-svc-"));
var file = service.snapshotFile(dir);
assert.strictEqual(service.loadSnapshot(file), null);
assert.ok(service.saveSnapshot(file, snap));
assert.deepStrictEqual(service.loadSnapshot(file), snap);
fs.writeFileSync(file, "{broken");
assert.strictEqual(service.loadSnapshot(file), null);
fs.rmSync(dir, { recursive: true, force: true });
console.log("snapshot ok");
