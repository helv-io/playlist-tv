"use strict";

var assert = require("assert");
var http = require("http");
var path = require("path");
var setup = require("../../shared/setup-server");
var grids = require("../../shared/grids");

var root = path.join(__dirname, "..", "..");
var layouts = setup.readJson(path.join(root, "shared", "layouts.json"));
var schema = setup.readJson(path.join(root, "shared", "settings.json"));
var theme = setup.readJson(path.join(root, "shared", "theme.json"));

function testLayouts() {
  var ids = layouts.layouts.map(function (layout) { return layout.id; });
  ["2x1", "2x2", "3x3", "4x3", "1+5"].forEach(function (id) { assert.ok(ids.indexOf(id) >= 0, id); });
  assert.ok(grids.findLayout(layouts, layouts["default"]));
  layouts.layouts.forEach(function (layout) {
    var seen = {};
    var area = 0;
    layout.cells.forEach(function (cell) {
      assert.strictEqual(cell.length, 4, layout.id);
      assert.ok(cell[0] + cell[2] <= layout.cols && cell[1] + cell[3] <= layout.rows, layout.id);
      var x;
      var y;
      for (x = cell[0]; x < cell[0] + cell[2]; x++) {
        for (y = cell[1]; y < cell[1] + cell[3]; y++) {
          assert.ok(!seen[x + "," + y], layout.id + " overlaps");
          seen[x + "," + y] = true;
          area++;
        }
      }
    });
    assert.strictEqual(area, layout.cols * layout.rows, layout.id + " has holes");
  });
}

function testNormalize() {
  var made = grids.normalizeGrid({ name: "  Cams ", layout: "2x2", cells: ["a", "", "b"] }, null, layouts);
  assert.ok(!made.error);
  assert.strictEqual(made.grid.name, "Cams");
  assert.deepStrictEqual(made.grid.cells, ["a", "", "b", ""]);
  assert.ok(/^[0-9a-f]{16}$/.test(made.grid.id));
  var shrunk = grids.normalizeGrid({ id: made.grid.id, layout: "2x1" }, made.grid, layouts);
  assert.deepStrictEqual(shrunk.grid.cells, ["a", ""]);
  assert.strictEqual(shrunk.grid.name, "Cams");
  assert.strictEqual(grids.normalizeGrid({ layout: "nope" }, null, layouts).error, "Pick a layout.");
  assert.strictEqual(grids.normalizeGrid({}, null, layouts).grid.layout, "2x2");
  assert.strictEqual(grids.normalizeGrid({ name: "" }, null, layouts).grid.name, "Grid");
  assert.ok(grids.normalizeGrid({ id: "../x" }, null, layouts).error);
}

function testLive() {
  assert.deepStrictEqual(grids.liveCells(["a", "b", "c", "d"], 4, -1), [true, true, true, true]);
  assert.deepStrictEqual(grids.liveCells(["a", "", "c", "d"], 2, -1), [true, false, true, false]);
  assert.deepStrictEqual(grids.liveCells(["a", "b", "c", "d"], 2, 3), [true, false, false, true]);
  assert.deepStrictEqual(grids.liveCells(["a", "b", "c", "d"], 2, 1), [true, true, false, false]);
  assert.deepStrictEqual(grids.liveCells(["a", "b"], 0, 1), [false, false]);
}

function request(base, method, pathname, body) {
  return new Promise(function (resolve, reject) {
    var url = new URL(pathname, base);
    var payload = body == null ? null : Buffer.from(JSON.stringify(body));
    var req = http.request(url, { method: method, headers: payload ? { "Content-Type": "application/json", "Content-Length": payload.length } : {} }, function (res) {
      var chunks = [];
      res.on("data", function (c) { chunks.push(c); });
      res.on("end", function () {
        resolve({ status: res.statusCode, body: JSON.parse(Buffer.concat(chunks).toString("utf8")) });
      });
    });
    req.on("error", reject);
    if (payload) req.write(payload);
    req.end();
  });
}

function testServer() {
  var store = setup.memoryStore();
  var events = [];
  var session = setup.createSetupServer({
    platform: "webos",
    schema: schema,
    theme: theme,
    layouts: layouts,
    liveMax: 3,
    phoneDir: path.join(root, "shared", "phone"),
    store: store,
    host: "127.0.0.1",
    onEvent: function (event) { events.push(event); }
  });
  return new Promise(function (resolve, reject) {
    session.listen(function (err, info) {
      if (err) return reject(err);
      var base = info.url;
      request(base, "GET", "api/state").then(function (res) {
        assert.deepStrictEqual(res.body.grids, []);
        assert.strictEqual(res.body.liveMax, 3);
        assert.ok(res.body.layouts.layouts.length >= 5);
        return request(base, "POST", "api/grid", { name: "Cams", layout: "2x2", cells: ["p:a", "p:b"] });
      }).then(function (res) {
        assert.strictEqual(res.status, 200);
        assert.strictEqual(res.body.grids.length, 1);
        assert.deepStrictEqual(res.body.grids[0].cells, ["p:a", "p:b", "", ""]);
        assert.deepStrictEqual(events, ["save"]);
        store.replace({ liveMax: 4 });
        return request(base, "POST", "api/grid", { id: res.body.grids[0].id, cells: ["p:b", "p:a", "p:c", ""] });
      }).then(function (res) {
        assert.strictEqual(res.body.grids.length, 1);
        assert.strictEqual(res.body.grids[0].name, "Cams");
        assert.strictEqual(res.body.grids[0].cells[2], "p:c");
        assert.strictEqual(res.body.liveMax, 4);
        return request(base, "POST", "api/grid", { layout: "5x5" });
      }).then(function (res) {
        assert.strictEqual(res.status, 400);
        assert.strictEqual(res.body.error, "Pick a layout.");
        return request(base, "POST", "api/grid-delete", { id: store.snapshot().grids[0].id });
      }).then(function (res) {
        assert.deepStrictEqual(res.body.grids, []);
        session.close(function () { resolve(); });
      }).catch(function (e) {
        session.close(function () { reject(e); });
      });
    });
  });
}

testLayouts();
testNormalize();
testLive();
testServer().then(function () {
  console.log("grids ok");
}).catch(function (err) {
  console.error(err);
  process.exit(1);
});
