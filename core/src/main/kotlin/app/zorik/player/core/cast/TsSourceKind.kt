package app.zorik.player.core.cast

/**
 * What kind of content a stream turned out to be, as far as Cast delivery routing cares - see
 * `data/cast/ProxyRouteSelector` for how this gets determined, from the response the proxy is
 * already serving, and `CastDeliveryStrategy.onDiagnosticResult` for how it drives routing. An HLS-vs-raw-TS origin
 * can't be told apart from the URL alone (tokenized/extensionless IPTV URLs are the norm), so this
 * always comes from actually sniffing the response bytes.
 */
enum class TsSourceKind { Hls, RawTs, Unknown }
