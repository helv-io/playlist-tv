/* Talks to the setup service, or to the local dev server in a browser. */
(function (root) {
  var pageUrl = "";
  var listeners = [];

  function emit(event) {
    listeners.forEach(function (fn) {
      try { fn(event); } catch (e) { /* keep the TV up */ }
    });
  }

  function onEvent(fn) { listeners.push(fn); }

  var sessionState = { url: "" };
  var sessionBridge = null;
  var retryTimer = 0;
  var subscribed = false;

  function callService(serviceName, method, params, subscribe, onMessage) {
    var spec = root.LunaCall.lunaCall(serviceName, method, params, subscribe);
    var bridge = new root.PalmServiceBridge();
    bridge.onservicecallback = function (raw) {
      var data = {};
      try { data = JSON.parse(raw); } catch (e) { data = { returnValue: false }; }
      if (onMessage) onMessage(data);
    };
    bridge.call(spec.uri, spec.body);
    return bridge;
  }

  function resubscribe() {
    sessionBridge = null;
    subscribed = false;
    clearTimeout(retryTimer);
    retryTimer = setTimeout(function () { start(); }, 1000);
  }

  function onSession(data) {
    if (root.LunaCall.shouldResubscribe(data)) {
      resubscribe();
      return;
    }
    var next = root.LunaCall.applySessionMessage(sessionState, data);
    var urlChanged = next.paint;
    sessionState = next;
    pageUrl = sessionState.url;
    if (pageUrl) clearTimeout(retryTimer);
    if (urlChanged || (data && data.event && data.event !== "ready")) emit(data);
    // First reply of each (re)subscription: send the TV's current state so a
    // restarted service that lost its in-memory store gets it back.
    if (!subscribed && data && data.returnValue !== false) {
      subscribed = true;
      emit({ event: "subscribed", grids: data.grids });
    }
  }

  function start() {
    if (root.PalmServiceBridge) {
      if (sessionBridge) return;
      subscribed = false;
      sessionBridge = callService("io.helv.playlisttv.service", "session", {}, true, onSession);
      clearTimeout(retryTimer);
      retryTimer = setTimeout(function () {
        if (!pageUrl) resubscribe();
      }, 4000);
      return;
    }
    if (location.protocol !== "http:" && location.protocol !== "https:") return;
    fetch("/local-session").then(function (res) { return res.json(); }).then(function (data) {
      pageUrl = data.url || "";
      emit({ event: "ready", url: pageUrl });
      setInterval(pollLocal, 1000);
    }).catch(function () {});
  }

  function pollLocal() {
    fetch("/local-state").then(function (res) { return res.json(); }).then(function (data) {
      emit({ event: "state", playlists: data.playlists, prefs: data.prefs, grids: data.grids, now: data.now, remote: data.remote });
    }).catch(function () {});
  }

  function push(payload) {
    if (root.PalmServiceBridge) {
      callService("io.helv.playlisttv.service", "push", { payload: payload }, false, function () {});
      return;
    }
    if (location.protocol !== "http:" && location.protocol !== "https:") return;
    fetch("/local-push", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload)
    }).catch(function () {});
  }

  root.SetupLink = {
    start: start,
    push: push,
    onEvent: onEvent,
    pageUrl: function () { return pageUrl; }
  };
})(window);
