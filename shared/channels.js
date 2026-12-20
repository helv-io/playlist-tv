"use strict";

/* Playback order for the phone channel list. Hidden rows stay visible there. */

function orderOf(channels, prefs) {
  var keys = [];
  var i;
  for (i = 0; i < channels.length; i++) keys.push(channels[i].key);
  var rank = {};
  var order = (prefs && prefs.order) || [];
  for (i = 0; i < order.length; i++) {
    if (rank[order[i]] == null) rank[order[i]] = i;
  }
  var known = [];
  var rest = [];
  for (i = 0; i < keys.length; i++) {
    if (rank[keys[i]] == null) rest.push(keys[i]);
    else known.push(keys[i]);
  }
  known.sort(function (a, b) { return rank[a] - rank[b]; });
  return known.concat(rest);
}

function moveKey(keys, key, dir) {
  var list = keys.slice();
  var index = list.indexOf(key);
  if (index < 0) return list;
  var next = index + dir;
  if (next < 0 || next >= list.length) return list;
  var swap = list[index];
  list[index] = list[next];
  list[next] = swap;
  return list;
}

function decorate(channels, prefs) {
  var hidden = {};
  var favorite = {};
  var i;
  var list = (prefs && prefs.hidden) || [];
  for (i = 0; i < list.length; i++) hidden[list[i]] = true;
  list = (prefs && prefs.favorite) || [];
  for (i = 0; i < list.length; i++) favorite[list[i]] = true;
  var byKey = {};
  for (i = 0; i < channels.length; i++) byKey[channels[i].key] = channels[i];
  var ordered = orderOf(channels, prefs);
  var out = [];
  for (i = 0; i < ordered.length; i++) {
    var row = byKey[ordered[i]];
    if (!row) continue;
    out.push({
      key: row.key,
      name: row.name || "",
      number: row.number || "",
      group: row.group || "",
      playlistId: row.playlistId || "",
      grid: !!row.grid,
      hidden: !!hidden[row.key],
      favorite: !!favorite[row.key]
    });
  }
  return out;
}

function playback(channels, prefs) {
  return decorate(channels, prefs).filter(function (row) { return !row.hidden; });
}

var api = {
  orderOf: orderOf,
  moveKey: moveKey,
  decorate: decorate,
  playback: playback
};

if (typeof module !== "undefined" && module.exports) module.exports = api;
