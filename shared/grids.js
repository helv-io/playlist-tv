"use strict";

/*
 * Grid channels. A grid is { id, name, layout, cells }. `cells` holds one
 * channel key per layout cell; "" is an empty cell. Layouts come from
 * layouts.json: each cell is [x, y, w, h] in grid units of cols x rows.
 */

var MAX_GRIDS = 20;
var MAX_KEY = 400;

function findLayout(layouts, id) {
  var list = (layouts && layouts.layouts) || [];
  var i;
  for (i = 0; i < list.length; i++) if (list[i].id === id) return list[i];
  return null;
}

function defaultLayout(layouts) {
  return findLayout(layouts, layouts && layouts["default"]) || ((layouts && layouts.layouts) || [])[0] || null;
}

function fitCells(cells, count) {
  var out = [];
  var i;
  for (i = 0; i < count; i++) {
    var value = cells && cells[i] != null ? String(cells[i]) : "";
    out.push(value);
  }
  return out;
}

function normalizeGrid(input, previous, layouts) {
  var src = input || {};
  var prev = previous || {};
  var id = String(src.id || prev.id || "");
  var name = String(src.name != null ? src.name : prev.name || "").trim();
  if (name.length > 80) return { error: "That value is too long." };
  var layoutId = String(src.layout || prev.layout || "");
  var layout = findLayout(layouts, layoutId) || (layoutId ? null : defaultLayout(layouts));
  if (!layout) return { error: "Pick a layout." };
  var raw = Array.isArray(src.cells) ? src.cells : prev.cells || [];
  var cells = fitCells(raw, layout.cells.length);
  var i;
  for (i = 0; i < cells.length; i++) {
    if (cells[i].length > MAX_KEY) return { error: "That value is too long." };
  }
  if (!id) id = randomId();
  if (!/^[A-Za-z0-9._-]{1,80}$/.test(id)) return { error: "That value is too long." };
  return { grid: { id: id, name: name || "Grid", layout: layout.id, cells: cells } };
}

function randomId() {
  var s = "";
  var i;
  for (i = 0; i < 16; i++) s += Math.floor(Math.random() * 16).toString(16);
  return s;
}

/*
 * Which cells get a live decoder. Filled cells go live in order until the
 * budget runs out; the rest show stills. A focused cell that is filled always
 * plays, taking the slot of the last live cell when the budget is full.
 */
function liveCells(cells, budget, focus) {
  var live = [];
  var used = 0;
  var last = -1;
  var i;
  for (i = 0; i < cells.length; i++) {
    var on = !!cells[i] && used < budget;
    live.push(on);
    if (on) {
      used++;
      last = i;
    }
  }
  if (focus != null && focus >= 0 && focus < cells.length && cells[focus] && !live[focus] && budget > 0) {
    if (last >= 0) live[last] = false;
    live[focus] = true;
  }
  return live;
}

function upsert(list, grid) {
  var next = [];
  var replaced = false;
  var i;
  for (i = 0; i < (list || []).length; i++) {
    if (list[i].id === grid.id) {
      next.push(grid);
      replaced = true;
    } else next.push(list[i]);
  }
  if (!replaced) {
    if (next.length >= MAX_GRIDS) return null;
    next.push(grid);
  }
  return next;
}

var api = {
  MAX_GRIDS: MAX_GRIDS,
  findLayout: findLayout,
  defaultLayout: defaultLayout,
  fitCells: fitCells,
  normalizeGrid: normalizeGrid,
  liveCells: liveCells,
  upsert: upsert
};

if (typeof module !== "undefined" && module.exports) module.exports = api;
else if (typeof window !== "undefined") window.PlaylistGrids = api;
