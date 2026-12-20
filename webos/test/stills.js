/* Blank video-plane JPEGs are not thumbnails. Real stills are kept per entry. */
var assert = require("assert");
var fs = require("fs");
var http = require("http");
var path = require("path");
var vm = require("vm");

var source = fs.readFileSync(path.join(__dirname, "../js/frames.js"), "utf8");
var context = { window: {}, URL: URL, Blob: Blob, atob: atob, indexedDB: null };
vm.runInNewContext(source, context);
var frames = context.window.PlaylistFrames;

var blank = new Uint8Array(2200);
assert.strictEqual(frames.usableBytes(blank), false, "blank canvas jpeg is too small");
assert.strictEqual(frames.usableBytes(new Uint8Array(12000)), true);

var flat = new Uint8Array(32 * 18 * 4);
assert.ok(frames.lumaVariance(flat) < 2);
assert.strictEqual(frames.usableSamples(flat), false);
var mixed = new Uint8Array(flat.length);
var i;
for (i = 0; i < mixed.length; i += 4) {
  var on = (i / 4) % 2 === 0;
  mixed[i] = on ? 240 : 10;
  mixed[i + 1] = on ? 230 : 20;
  mixed[i + 2] = on ? 220 : 30;
  mixed[i + 3] = 255;
}
assert.ok(frames.lumaVariance(mixed) > 2);
assert.strictEqual(frames.usableSamples(mixed), true);

function serve(root) {
  return new Promise(function (resolve) {
    var server = http.createServer(function (req, res) {
      var file = path.join(root, decodeURIComponent(req.url.split("?")[0]));
      fs.readFile(file, function (error, data) {
        if (error) {
          res.writeHead(404, { "Access-Control-Allow-Origin": "*" });
          res.end();
          return;
        }
        res.writeHead(200, { "Access-Control-Allow-Origin": "*" });
        res.end(data);
      });
    });
    server.listen(0, "127.0.0.1", function () {
      resolve({ server: server, port: server.address().port });
    });
  });
}

async function browserCheck() {
  var puppeteer;
  try {
    puppeteer = require("/tmp/puppeteer-run/node_modules/puppeteer-core");
  } catch (e) {
    console.log("stills bytes ok (browser skipped)");
    return;
  }
  var { execFileSync } = require("child_process");
  var dir = fs.mkdtempSync(path.join(require("os").tmpdir(), "stills-"));
  execFileSync("python3", ["-c", [
    "from PIL import Image, ImageDraw",
    "import os, sys",
    "root = sys.argv[1]",
    "def jpeg(name, color, noise):",
    "    img = Image.new('RGB', (640, 360), color)",
    "    d = ImageDraw.Draw(img)",
    "    for n in range(80):",
    "        x = (n * 37) % 600",
    "        y = (n * 19) % 320",
    "        d.rectangle((x, y, x + 40, y + 24), fill=noise)",
    "    img.save(os.path.join(root, name), quality=90)",
    "jpeg('a.jpg', (30, 80, 140), (220, 180, 40))",
    "jpeg('b.jpg', (140, 50, 40), (20, 180, 90))",
    "tiny = Image.new('RGB', (64, 36), (0, 0, 0))",
    "tiny.save(os.path.join(root, 'blank.jpg'), quality=30)"
  ].join("\n"), dir]);
  var a = fs.statSync(path.join(dir, "a.jpg")).size;
  var b = fs.statSync(path.join(dir, "b.jpg")).size;
  var tiny = fs.statSync(path.join(dir, "blank.jpg")).size;
  assert.ok(a > 8192 && b > 8192 && a !== b, "fixtures differ and are real pictures");
  assert.ok(tiny < 8192, "blank fixture stays small");
  fs.writeFileSync(path.join(dir, "channels.m3u"), [
    "#EXTM3U",
    "#EXTINF:-1 tvg-id=\"alpha\" tvg-chno=\"1\" tvg-logo=\"a.jpg\",Alpha",
    "https://cdn.example.com/alpha.m3u8",
    "#EXTINF:-1 tvg-id=\"beta\" tvg-chno=\"2\" tvg-snapshot=\"b.jpg\",Beta",
    "https://cdn.example.com/beta.m3u8",
    ""
  ].join("\n"));
  var app = await serve(path.join(__dirname, ".."));
  var files = await serve(dir);
  var browser = await puppeteer.launch({
    executablePath: "/usr/local/bin/google-chrome",
    headless: "new",
    args: ["--no-sandbox", "--disable-gpu"],
    defaultViewport: { width: 1920, height: 1080 }
  });
  try {
    var page = await browser.newPage();
    page.on("pageerror", function (err) { console.log("PAGE", err.message); });
    page.on("console", function (msg) { if (msg.type() === "error") console.log("CONSOLE", msg.text().slice(0, 200)); });
    var playlist = "http://127.0.0.1:" + files.port + "/channels.m3u";
    await page.goto("http://127.0.0.1:" + app.port + "/index.html?playlist=" + encodeURIComponent(playlist) + "&name=Test", {
      waitUntil: "domcontentloaded",
      timeout: 20000
    });
    try {
      await page.waitForFunction(function () {
        var images = document.querySelectorAll(".still");
        return images.length === 2 && images[0].naturalWidth > 0 && images[1].naturalWidth > 0;
      }, { timeout: 15000 });
    } catch (err) {
      console.log(await page.evaluate(function () {
        return {
          status: document.getElementById("home-status").textContent,
          tiles: document.querySelectorAll(".tile").length,
          stills: Array.prototype.map.call(document.querySelectorAll(".still"), function (img) {
            return { src: img.currentSrc || img.getAttribute("src") || "", w: img.naturalWidth, display: img.style.display };
          })
        };
      }));
      throw err;
    }
    var shown = await page.evaluate(function () {
      return Array.prototype.map.call(document.querySelectorAll(".tile"), function (tile) {
        var img = tile.querySelector(".still");
        var card = tile.querySelector(".card");
        return {
          src: img.currentSrc,
          width: img.naturalWidth,
          card: card.style.display
        };
      });
    });
    assert.strictEqual(shown.length, 2);
    assert.ok(shown[0].src.indexOf("blob:") === 0, "alpha uses a blob still");
    assert.ok(shown[1].src.indexOf("blob:") === 0, "beta snapshot uses a blob still");
    assert.notStrictEqual(shown[0].src, shown[1].src);
    assert.strictEqual(shown[0].card, "none");
    assert.strictEqual(shown[1].card, "none");
    var stored = await page.evaluate(function () {
      return new Promise(function (resolve) {
        var request = indexedDB.open("playlisttv", 1);
        request.onsuccess = function () {
          var tx = request.result.transaction("frames", "readonly");
          var store = tx.objectStore("frames");
          var all = store.getAll();
          all.onsuccess = function () {
            Promise.all(all.result.map(function (blob) { return blob.arrayBuffer(); })).then(function (buffers) {
              resolve(buffers.map(function (buf) { return buf.byteLength; }));
            });
          };
        };
      });
    });
    assert.strictEqual(stored.length, 2);
    assert.ok(stored[0] > 8192 && stored[1] > 8192);
    assert.notStrictEqual(stored[0], stored[1]);
    var rejected = await page.evaluate(function () {
      return fetch(arguments[0]).then(function (response) { return response.arrayBuffer(); }).then(function (buf) {
        return PlaylistFrames.usableBytes(new Uint8Array(buf));
      });
    }, "http://127.0.0.1:" + files.port + "/blank.jpg");
    assert.strictEqual(rejected, false, "blank jpeg must be rejected");
  } finally {
    await browser.close();
    app.server.close();
    files.server.close();
  }
}

browserCheck().then(function () {
  console.log("stills ok");
}).catch(function (error) {
  console.error(error);
  process.exit(1);
});
