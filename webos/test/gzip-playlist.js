/* A gzipped #EXTM3U must be plain text before the parser or the player sees it. */
var assert = require("assert");
var fs = require("fs");
var http = require("http");
var path = require("path");
var vm = require("vm");
var zlib = require("zlib");

var source = fs.readFileSync(path.join(__dirname, "../js/http.js"), "utf8");
var context = {
  window: {},
  Blob: Blob,
  Response: Response,
  DecompressionStream: DecompressionStream,
  TextDecoder: TextDecoder,
  URL: URL,
  fetch: fetch,
  performance: performance
};
vm.runInNewContext(source, context);
var httpApi = context.window.PlaylistHttp;

var playlist = [
  "#EXTM3U",
  "#EXTINF:-1 tvg-id=\"front-door\" tvg-name=\"Front door\",Front door",
  "https://cdn.example.com/live/front.m3u8",
  ""
].join("\n");

function listen(handler) {
  return new Promise(function (resolve) {
    var server = http.createServer(handler);
    server.listen(0, "127.0.0.1", function () {
      resolve({ server: server, port: server.address().port });
    });
  });
}

async function main() {
  var plain = await httpApi.decodeBytes(new TextEncoder().encode(playlist), "");
  assert.ok(plain.indexOf("#EXTM3U") === 0, "plain playlist");

  var gzipped = zlib.gzipSync(Buffer.from(playlist));
  assert.strictEqual(httpApi.encodingOf(gzipped, ""), "gzip");
  var fromGzip = await httpApi.decodeBytes(gzipped, "identity");
  assert.ok(fromGzip.indexOf("#EXTM3U") === 0, "gzip magic");
  assert.ok(fromGzip.indexOf("tvg-id=\"front-door\"") > 0, "gzip body");

  var deflated = zlib.deflateSync(Buffer.from(playlist));
  assert.strictEqual(httpApi.encodingOf(deflated, ""), "deflate");
  var fromDeflate = await httpApi.decodeBytes(deflated, "");
  assert.ok(fromDeflate.indexOf("#EXTM3U") === 0, "deflate magic");

  var served = await listen(function (req, res) {
    res.writeHead(200, { "Content-Type": "application/vnd.apple.mpegurl" });
    res.end(gzipped);
  });
  try {
    var fetched = await httpApi.fetchText("http://127.0.0.1:" + served.port + "/master.m3u8", {
      Authorization: "Bearer test"
    });
    assert.ok(fetched.indexOf("#EXTM3U") === 0, "fetch without content-encoding");
    assert.ok(fetched.indexOf("Front door") > 0);
  } finally {
    served.server.close();
  }

  var master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nmedia.m3u8\n";
  assert.strictEqual(
    httpApi.mediaPlaylistUrl(master, "https://cdn.example.com/live/master.m3u8"),
    "https://cdn.example.com/live/media.m3u8"
  );
  var media = '#EXTM3U\n#EXT-X-MAP:URI="init.mp4"\nseg.m4s\n';
  var absolute = httpApi.absolutize(media, "https://cdn.example.com/live/media.m3u8");
  assert.ok(absolute.indexOf('URI="https://cdn.example.com/live/init.mp4"') > 0);
  assert.ok(absolute.indexOf("https://cdn.example.com/live/seg.m4s") > 0);
  assert.strictEqual(httpApi.mediaPlaylistUrl(media, "https://cdn.example.com/live/media.m3u8"), "");

  console.log("gzip playlist ok");
}

main().catch(function (error) {
  console.error(error);
  process.exit(1);
});
