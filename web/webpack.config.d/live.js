// The dev server proxies `/api` to the server; the live Explore socket (`/api/explore/live`, ADR 0029) is a
// WebSocket, which http-proxy-middleware passes on only when told to. The Kotlin plugin's proxy settings have no
// such option.
;(function () {
    ((config.devServer && config.devServer.proxy) || []).forEach(function (proxy) { proxy.ws = true; });
})();
