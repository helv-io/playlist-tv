/* PalmServiceBridge.call(uri, payload) is the form this TV accepts. */
(function (root, factory) {
  var api = factory();
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  if (root) root.LunaCall = api;
})(typeof window !== "undefined" ? window : null, function () {
  function lunaCall(serviceName, method, params, subscribe) {
    var body = {};
    var key;
    if (params) {
      for (key in params) {
        if (Object.prototype.hasOwnProperty.call(params, key)) body[key] = params[key];
      }
    }
    if (subscribe) body.subscribe = true;
    return {
      uri: "luna://" + serviceName + "/" + method,
      body: JSON.stringify(body)
    };
  }

  function applySessionMessage(state, data) {
    var previous = state && state.url ? state.url : "";
    var url = data && data.url ? data.url : previous;
    return { url: url, paint: !!url && url !== previous };
  }

  function shouldResubscribe(data) {
    if (!data) return true;
    if (data.returnValue === false) return true;
    return false;
  }

  return {
    lunaCall: lunaCall,
    applySessionMessage: applySessionMessage,
    shouldResubscribe: shouldResubscribe
  };
});
