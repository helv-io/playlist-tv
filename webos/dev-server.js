"use strict";

/* Serves the TV app and the phone setup server for a browser. */
var http = require("http");
var fs = require("fs");
var path = require("path");
var setup = require("../shared/setup-server");

var root = path.join(__dirname, "..");
var webos = __dirname;
var store = setup.memoryStore();
var schema = setup.readJson(path.join(root, "shared", "settings.json"));
var theme = setup.readJson(path.join(root, "shared", "theme.json"));
var layouts = setup.readJson(path.join(root, "shared", "layouts.json"));
var session = setup.createSetupServer({
  platform: "webos",
  schema: schema,
  theme: theme,
  layouts: layouts,
  phoneDir: path.join(root, "shared", "phone"),
  store: store,
  host: "127.0.0.1"
});

var types = {
  ".html": "text/html; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".png": "image/png",
  ".m3u": "audio/mpegurl",
  ".mp4": "video/mp4"
};

function sendFile(res, file) {
  fs.readFile(file, function (err, data) {
    if (err) {
      res.writeHead(404);
      res.end("Not found");
      return;
    }
    res.writeHead(200, { "Content-Type": types[path.extname(file)] || "application/octet-stream", "Cache-Control": "no-store" });
    res.end(data);
  });
}

function resolveStatic(urlPath) {
  if (urlPath === "/" || urlPath === "/index.html") return path.join(webos, "index.html");
  if (urlPath === "/settings.json") return path.join(root, "shared", "settings.json");
  if (urlPath === "/theme.json") return path.join(root, "shared", "theme.json");
  if (urlPath === "/layouts.json") return path.join(root, "shared", "layouts.json");
  if (urlPath === "/js/grids.js") return path.join(root, "shared", "grids.js");
  if (urlPath === "/js/qr.js") return path.join(root, "shared", "qr.js");
  var file = path.join(webos, urlPath);
  if (file.indexOf(webos) !== 0) return "";
  return file;
}

session.listen(function (err, info) {
  if (err) throw err;
  var tv = http.createServer(function (req, res) {
    var url = new URL(req.url, "http://127.0.0.1");
    if (url.pathname === "/local-session") {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ url: info.url }));
      return;
    }
    if (url.pathname === "/local-state") {
      res.writeHead(200, { "Content-Type": "application/json", "Cache-Control": "no-store" });
      res.end(JSON.stringify(store.snapshot()));
      return;
    }
    if (url.pathname === "/local-push" && req.method === "POST") {
      var chunks = [];
      req.on("data", function (buf) { chunks.push(buf); });
      req.on("end", function () {
        try { store.replace(JSON.parse(Buffer.concat(chunks).toString("utf8"))); } catch (e) { /* ignore */ }
        res.writeHead(204);
        res.end();
      });
      return;
    }
    if (url.pathname === "/clip.mp4") {
      sendFile(res, process.env.CLIP || "/tmp/playlist-clip.mp4");
      return;
    }
    if (url.pathname === "/sample.m3u") {
      res.writeHead(200, { "Content-Type": "audio/mpegurl" });
      res.end("#EXTM3U\n#EXTINF:-1 tvg-id=\"front-door\" tvg-chno=\"1\" group-title=\"Cameras\",Front door\nhttp://127.0.0.1:" + tv.address().port + "/clip.mp4\n#EXTINF:-1 tvg-id=\"yard\" tvg-chno=\"2\" group-title=\"Cameras\",Yard\nhttp://127.0.0.1:" + tv.address().port + "/clip.mp4\n");
      return;
    }
    var file = resolveStatic(url.pathname);
    if (!file) {
      res.writeHead(404);
      res.end("Not found");
      return;
    }
    sendFile(res, file);
  });
  var port = Number(process.env.PORT || 8741);
  tv.listen(port, "127.0.0.1", function () {
    console.log("tv http://127.0.0.1:" + port + "/");
    console.log("phone " + info.url);
  });
});
