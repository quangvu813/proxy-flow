package com.example.network;

import com.example.model.IpDetails;
import com.example.model.ProxyConfig;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Pure Java network inspector resolving both:
 * 1) Direct/Original device IPv4, IPv6, and country (bypassing VPN via app disallow list).
 * 2) Active Proxy exit IPv4, IPv6, and country (tunneled through upstream proxy with auth).
 *
 * Uses strictly free, keyless, unlimited HTTPS endpoints:
 * - Cloudflare Trace (https://1.1.1.1/cdn-cgi/trace, https://cloudflare.com/cdn-cgi/trace)
 * - GeoJS Country API (https://get.geojs.io/v1/ip/country/{ip}.json)
 * - ipify / icanhazip / AWS checkip for IP-only fallbacks
 */
public final class IpLookupService {

    private static final int TIMEOUT_MS = 7500;
    private static final int IP_ONLY_TIMEOUT_MS = 5000;
    private static final Pattern IPV4_PATTERN = Pattern.compile(
            "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$");

    private IpLookupService() {}

    public static IpDetails.IpComparisonResult inspectBoth(ProxyConfig activeProxyIfVpnRunning) {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<IpDetails> originFuture = pool.submit(IpLookupService::lookupDirectOriginIp);
            Future<IpDetails> currentFuture = activeProxyIfVpnRunning != null
                    ? pool.submit(() -> lookupViaProxy(activeProxyIfVpnRunning))
                    : null;

            IpDetails origin = safeGet(originFuture, new IpDetails("", "", "", "", "", "", "", 0, 0, false, false, "Timeout"));
            IpDetails current = currentFuture != null
                    ? safeGet(currentFuture, new IpDetails("", "", "", "", "", "", "", 0, 0, false, true, "Không thể truy vấn qua Proxy"))
                    : origin.copyWithRouted(false);

            return new IpDetails.IpComparisonResult(current, origin, System.currentTimeMillis());
        } finally {
            pool.shutdownNow();
        }
    }

    public static IpDetails lookupDirectOriginIp() {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            // Step 1: Resolve exact IPv4 (and Cloudflare trace country when available) + IPv6
            Future<Ipv4TraceResult> v4Future = pool.submit(IpLookupService::fetchDirectIpv4WithFallback);
            Future<String> v6Future = pool.submit(() -> fetchDirectIpText("https://api6.ipify.org?format=json"));

            Ipv4TraceResult v4Trace = safeTraceResult(v4Future);
            String ipv4 = v4Trace.ipv4;
            String ipv6 = safeString(v6Future);

            // Step 2: Query country explicitly for the resolved IPv4 (or IPv6 if v4 unavailable)
            String geoTargetIp = !ipv4.isEmpty() ? ipv4 : ipv6;
            GeoInfo geo = queryDirectCountry(pool, geoTargetIp, v4Trace.traceGeo);

            if (ipv4.isEmpty() && isValidIpv4(geo.queryIp)) {
                ipv4 = geo.queryIp;
            }

            String err = (ipv4.isEmpty() && ipv6.isEmpty()) ? "Không có kết nối mạng trực tiếp" : "";
            return buildCountryIpDetails(ipv4, ipv6, geo, false, err);
        } finally {
            pool.shutdownNow();
        }
    }

    public static IpDetails lookupViaProxy(ProxyConfig proxy) {
        if (proxy != null && proxy.getProtocol().isAutoDetect()) {
            ProxyTester.TestResult detected = ProxyTester.testProxy(proxy, TIMEOUT_MS);
            if (!detected.isSuccess() || detected.getDetectedProtocol() == null) {
                String err = !detected.getErrorMessage().isEmpty()
                        ? detected.getErrorMessage()
                        : "Proxy không phản hồi hoặc lỗi xác thực";
                return new IpDetails("", "", "", "", "", "", "", 0, 0, false, true, err);
            }
            ProxyConfig resolved = proxy.copy();
            resolved.setProtocol(detected.getDetectedProtocol());
            proxy = resolved;
        }
        final ProxyConfig targetProxy = proxy;
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            // Step 1: Resolve exit IPv4 (and Cloudflare trace country when available) + IPv6 through proxy
            Future<Ipv4TraceResult> v4Future = pool.submit(() -> fetchProxyIpv4WithFallback(targetProxy));
            Future<String> v6Future = pool.submit(() -> fetchProxyHttpsIp(targetProxy, "api6.ipify.org", "/?format=json", IP_ONLY_TIMEOUT_MS));

            Ipv4TraceResult v4Trace = safeTraceResult(v4Future);
            String ipv4 = v4Trace.ipv4;
            String ipv6 = safeString(v6Future);

            // Step 2: Query country explicitly for the resolved exit IPv4 (or IPv6 / auto)
            String geoTargetIp = !ipv4.isEmpty() ? ipv4 : ipv6;
            GeoInfo geo = queryProxyCountry(pool, targetProxy, geoTargetIp, v4Trace.traceGeo);

            if (ipv4.isEmpty() && isValidIpv4(geo.queryIp)) {
                ipv4 = geo.queryIp;
            }

            String err = (ipv4.isEmpty() && !geo.hasGeo) ? "Proxy không phản hồi hoặc lỗi xác thực" : "";
            return buildCountryIpDetails(ipv4, ipv6, geo, true, err);
        } finally {
            pool.shutdownNow();
        }
    }

    private static GeoInfo queryDirectCountry(ExecutorService pool, String targetIp, GeoInfo initialTrace) {
        String ipSuffix = targetIp != null ? targetIp.trim() : "";
        GeoInfo usableTrace = isGeoMatchingTarget(initialTrace, ipSuffix) ? initialTrace : new GeoInfo();

        Future<GeoInfo> geoJsFuture = pool.submit(() -> fetchDirectGeoJsCountry(ipSuffix));
        Future<GeoInfo> cfBackupFuture = !usableTrace.hasGeo
                ? pool.submit(() -> fetchDirectCloudflareTrace("https://cloudflare.com/cdn-cgi/trace"))
                : null;

        GeoInfo geoJs = safeGeo(geoJsFuture);
        GeoInfo cfBackup = cfBackupFuture != null ? safeGeo(cfBackupFuture) : new GeoInfo();
        GeoInfo cfMatched = isGeoMatchingTarget(cfBackup, ipSuffix) ? cfBackup : new GeoInfo();

        return mergeGeoInfo(geoJs, mergeGeoInfo(usableTrace, cfMatched));
    }

    private static GeoInfo queryProxyCountry(ExecutorService pool, ProxyConfig proxy,
                                             String targetIp, GeoInfo initialTrace) {
        String ipSuffix = targetIp != null ? targetIp.trim() : "";
        GeoInfo usableTrace = isGeoMatchingTarget(initialTrace, ipSuffix) ? initialTrace : new GeoInfo();

        Future<GeoInfo> geoJsFuture = pool.submit(() -> fetchProxyGeoJsCountry(proxy, ipSuffix));
        Future<GeoInfo> cfBackupFuture = !usableTrace.hasGeo
                ? pool.submit(() -> fetchProxyCloudflareTrace(proxy, "cloudflare.com"))
                : null;

        GeoInfo geoJs = safeGeo(geoJsFuture);
        GeoInfo cfBackup = cfBackupFuture != null ? safeGeo(cfBackupFuture) : new GeoInfo();
        GeoInfo cfMatched = isGeoMatchingTarget(cfBackup, ipSuffix) ? cfBackup : new GeoInfo();

        return mergeGeoInfo(geoJs, mergeGeoInfo(usableTrace, cfMatched));
    }

    private static boolean isGeoMatchingTarget(GeoInfo geo, String targetIp) {
        if (geo == null || !geo.hasGeo) return false;
        if (targetIp == null || targetIp.isEmpty() || geo.queryIp.isEmpty()) return true;
        return targetIp.equals(geo.queryIp);
    }

    private static Ipv4TraceResult fetchDirectIpv4WithFallback() {
        GeoInfo trace = fetchDirectCloudflareTrace("https://1.1.1.1/cdn-cgi/trace");
        if (isValidIpv4(trace.queryIp)) {
            return new Ipv4TraceResult(trace.queryIp, trace);
        }

        String ip = fetchDirectIpText("https://api4.ipify.org?format=json");
        if (isValidIpv4(ip)) return new Ipv4TraceResult(ip, new GeoInfo());

        ip = fetchDirectIpText("https://ipv4.icanhazip.com/");
        if (isValidIpv4(ip)) return new Ipv4TraceResult(ip, new GeoInfo());

        ip = fetchDirectIpText("https://checkip.amazonaws.com/");
        if (isValidIpv4(ip)) return new Ipv4TraceResult(ip, new GeoInfo());

        return new Ipv4TraceResult("", new GeoInfo());
    }

    private static Ipv4TraceResult fetchProxyIpv4WithFallback(ProxyConfig proxy) {
        GeoInfo trace = fetchProxyCloudflareTrace(proxy, "1.1.1.1");
        if (isValidIpv4(trace.queryIp)) {
            return new Ipv4TraceResult(trace.queryIp, trace);
        }

        String ip = fetchProxyHttpsIp(proxy, "api4.ipify.org", "/?format=json", IP_ONLY_TIMEOUT_MS);
        if (isValidIpv4(ip)) return new Ipv4TraceResult(ip, new GeoInfo());

        ip = fetchProxyHttpsIp(proxy, "ipv4.icanhazip.com", "/", IP_ONLY_TIMEOUT_MS);
        if (isValidIpv4(ip)) return new Ipv4TraceResult(ip, new GeoInfo());

        ip = fetchProxyHttpsIp(proxy, "checkip.amazonaws.com", "/", IP_ONLY_TIMEOUT_MS);
        if (isValidIpv4(ip)) return new Ipv4TraceResult(ip, new GeoInfo());

        return new Ipv4TraceResult("", new GeoInfo());
    }

    private static String fetchDirectIpText(String endpoint) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
            conn.setConnectTimeout(IP_ONLY_TIMEOUT_MS);
            conn.setReadTimeout(IP_ONLY_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "ProxyFlow/1.1");
            conn.setRequestProperty("Accept", "application/json, text/plain");
            if (conn.getResponseCode() == 200) {
                String body = readStream(conn).trim();
                JSONObject json = parseFirstJsonObject(body);
                if (json != null) {
                    return json.optString("ip", "").trim();
                }
                return extractFirstLineIp(body);
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return "";
    }

    private static GeoInfo fetchDirectCloudflareTrace(String endpoint) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(endpoint).openConnection(Proxy.NO_PROXY);
            conn.setConnectTimeout(IP_ONLY_TIMEOUT_MS);
            conn.setReadTimeout(IP_ONLY_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "ProxyFlow/1.1");
            conn.setRequestProperty("Accept", "text/plain");
            if (conn.getResponseCode() == 200) {
                return GeoInfo.fromCloudflareTrace(readStream(conn));
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return new GeoInfo();
    }

    private static GeoInfo fetchDirectGeoJsCountry(String targetIp) {
        String urlStr = targetIp.isEmpty()
                ? "https://get.geojs.io/v1/ip/country.json"
                : "https://get.geojs.io/v1/ip/country/" + targetIp + ".json";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection(Proxy.NO_PROXY);
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "ProxyFlow/1.1");
            conn.setRequestProperty("Accept", "application/json");
            if (conn.getResponseCode() == 200) {
                JSONObject json = parseFirstJsonObject(readStream(conn));
                if (json != null) {
                    return GeoInfo.fromGeoJsCountry(json);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return new GeoInfo();
    }

    private static GeoInfo fetchProxyCloudflareTrace(ProxyConfig proxy, String host) {
        String body = executeHttpsGetViaProxy(proxy, host, "/cdn-cgi/trace", IP_ONLY_TIMEOUT_MS);
        return GeoInfo.fromCloudflareTrace(body);
    }

    private static GeoInfo fetchProxyGeoJsCountry(ProxyConfig proxy, String targetIp) {
        String path = targetIp.isEmpty()
                ? "/v1/ip/country.json"
                : ("/v1/ip/country/" + targetIp + ".json");
        String body = executeHttpsGetViaProxy(proxy, "get.geojs.io", path, TIMEOUT_MS);
        JSONObject json = parseFirstJsonObject(body);
        if (json != null) {
            return GeoInfo.fromGeoJsCountry(json);
        }
        return new GeoInfo();
    }

    private static String fetchProxyHttpsIp(ProxyConfig proxy, String host, String path, int timeoutMs) {
        String body = executeHttpsGetViaProxy(proxy, host, path, timeoutMs);
        JSONObject json = parseFirstJsonObject(body);
        if (json != null) {
            return json.optString("ip", "").trim();
        }
        return extractFirstLineIp(body);
    }

    private static String executeHttpsGetViaProxy(ProxyConfig proxy, String targetHost, String path, int timeoutMs) {
        try (Socket tunnel = UpstreamProxyConnector.openTunnel(proxy, targetHost, 443, timeoutMs)) {
            tunnel.setSoTimeout(timeoutMs);
            SSLSocketFactory sslFactory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            try (SSLSocket sslSocket = (SSLSocket) sslFactory.createSocket(tunnel, targetHost, 443, true)) {
                sslSocket.setSoTimeout(timeoutMs);
                sslSocket.startHandshake();

                String httpReq = "GET " + path + " HTTP/1.1\r\n"
                        + "Host: " + targetHost + "\r\n"
                        + "User-Agent: ProxyFlow/1.1\r\n"
                        + "Accept: application/json, text/plain\r\n"
                        + "Accept-Encoding: identity\r\n"
                        + "Connection: close\r\n\r\n";
                OutputStream sslOut = sslSocket.getOutputStream();
                sslOut.write(httpReq.getBytes(StandardCharsets.UTF_8));
                sslOut.flush();

                String rawResp = readSocketText(sslSocket);
                return decodeHttpResponseBody(rawResp);
            }
        } catch (Exception ignored) {
            return "";
        }
    }

    /**
     * Merges a primary GeoInfo with a secondary provider so missing fields (country name
     * or country code) are filled accurately without overwriting already resolved values.
     */
    static GeoInfo mergeGeoInfo(GeoInfo primary, GeoInfo secondary) {
        if (primary == null && secondary == null) return new GeoInfo();
        if (primary == null || !primary.hasGeo) return secondary != null ? secondary : new GeoInfo();
        if (secondary == null || !secondary.hasGeo) return primary;

        GeoInfo out = new GeoInfo();
        out.queryIp = !primary.queryIp.isEmpty() ? primary.queryIp : secondary.queryIp;
        out.country = !primary.country.isEmpty() ? primary.country : secondary.country;
        out.countryCode = !primary.countryCode.isEmpty() ? primary.countryCode : secondary.countryCode;
        if (out.country.isEmpty() && !out.countryCode.isEmpty()) {
            out.country = resolveCountryNameFromCode(out.countryCode);
        }
        out.hasGeo = !out.country.isEmpty() || !out.countryCode.isEmpty();
        return out;
    }

    public static String decodeHttpResponseBody(String rawResponse) {
        if (rawResponse == null || rawResponse.isEmpty()) return "";
        int sep = rawResponse.indexOf("\r\n\r\n");
        int sepLen = 4;
        if (sep < 0) {
            sep = rawResponse.indexOf("\n\n");
            sepLen = 2;
        }
        if (sep < 0) {
            return rawResponse.trim();
        }
        String headers = rawResponse.substring(0, sep).toLowerCase(Locale.ROOT);
        String body = rawResponse.substring(sep + sepLen);
        if (!headers.contains("transfer-encoding: chunked")) {
            return body.trim();
        }
        // Decode HTTP/1.1 chunked encoding
        StringBuilder decoded = new StringBuilder();
        int pos = 0;
        while (pos < body.length()) {
            int lineEnd = body.indexOf("\r\n", pos);
            int nlLen = 2;
            if (lineEnd < 0) {
                lineEnd = body.indexOf('\n', pos);
                nlLen = 1;
            }
            if (lineEnd < 0) break;
            String sizeToken = body.substring(pos, lineEnd).trim();
            int semi = sizeToken.indexOf(';');
            if (semi >= 0) sizeToken = sizeToken.substring(0, semi).trim();
            int chunkSize;
            try {
                chunkSize = Integer.parseInt(sizeToken, 16);
            } catch (NumberFormatException e) {
                // Not valid chunk header; return raw body as-is
                return body.trim();
            }
            pos = lineEnd + nlLen;
            if (chunkSize == 0) break;
            int end = Math.min(body.length(), pos + chunkSize);
            decoded.append(body, pos, end);
            pos = end;
            if (pos + 1 < body.length() && body.charAt(pos) == '\r' && body.charAt(pos + 1) == '\n') {
                pos += 2;
            } else if (pos < body.length() && body.charAt(pos) == '\n') {
                pos += 1;
            }
        }
        return decoded.toString().trim();
    }

    public static IpDetails parseGeoJsCountryToDetails(JSONObject json, boolean routedViaProxy) {
        GeoInfo g = GeoInfo.fromGeoJsCountry(json);
        return buildCountryIpDetails(g.queryIp, "", g, routedViaProxy, "");
    }

    public static IpDetails parseCloudflareTraceToDetails(String traceText, boolean routedViaProxy) {
        GeoInfo g = GeoInfo.fromCloudflareTrace(traceText);
        return buildCountryIpDetails(g.queryIp, "", g, routedViaProxy, "");
    }

    private static IpDetails buildCountryIpDetails(String ipv4, String ipv6, GeoInfo g,
                                                   boolean routedViaProxy, String error) {
        CountryCoordinates.Coordinates coords = CountryCoordinates.findByCode(g.countryCode);
        double lat = coords != null ? coords.latitude : 0.0;
        double lon = coords != null ? coords.longitude : 0.0;
        boolean hasCoords = coords != null;
        return new IpDetails(ipv4, ipv6, "", "", g.country, g.countryCode, "",
                lat, lon, hasCoords, routedViaProxy, error);
    }

    private static String extractFirstLineIp(String text) {
        if (text == null || text.isEmpty()) return "";
        String[] lines = text.trim().split("\\r?\\n");
        for (String line : lines) {
            String candidate = line.trim();
            if (isValidIpv4(candidate)) {
                return candidate;
            }
        }
        return "";
    }

    public static boolean isValidIpv4(String ip) {
        return ip != null && IPV4_PATTERN.matcher(ip.trim()).matches();
    }

    private static String readStream(HttpURLConnection conn) throws IOException {
        try (InputStream is = conn.getInputStream()) {
            return readInputStreamLimited(is);
        }
    }

    private static String readSocketText(Socket socket) throws IOException {
        return readInputStreamLimited(socket.getInputStream());
    }

    private static String readInputStreamLimited(InputStream is) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[2048];
        int total = 0;
        int read;
        while ((read = is.read(chunk)) != -1) {
            buffer.write(chunk, 0, read);
            total += read;
            if (total >= 32768) break;
        }
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }

    public static JSONObject parseFirstJsonObject(String text) {
        if (text == null || text.isEmpty()) return null;
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start >= 0 && end > start) {
            try {
                return new JSONObject(text.substring(start, end + 1));
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    static String resolveCountryNameFromCode(String code) {
        if (code == null || code.trim().isEmpty()) return "";
        try {
            String upper = code.trim().toUpperCase(Locale.ROOT);
            Locale loc = new Locale("", upper);
            String display = loc.getDisplayCountry(Locale.getDefault());
            return display != null && !display.isEmpty() ? display : upper;
        } catch (Exception e) {
            return code;
        }
    }

    private static IpDetails safeGet(Future<IpDetails> f, IpDetails fallback) {
        try {
            return f.get();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static Ipv4TraceResult safeTraceResult(Future<Ipv4TraceResult> f) {
        try {
            Ipv4TraceResult r = f.get();
            return r != null ? r : new Ipv4TraceResult("", new GeoInfo());
        } catch (Exception e) {
            return new Ipv4TraceResult("", new GeoInfo());
        }
    }

    private static String safeString(Future<String> f) {
        try {
            String s = f.get();
            return s != null ? s.trim() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static GeoInfo safeGeo(Future<GeoInfo> f) {
        try {
            GeoInfo g = f.get();
            return g != null ? g : new GeoInfo();
        } catch (Exception e) {
            return new GeoInfo();
        }
    }

    private static final class Ipv4TraceResult {
        final String ipv4;
        final GeoInfo traceGeo;

        Ipv4TraceResult(String ipv4, GeoInfo traceGeo) {
            this.ipv4 = ipv4 != null ? ipv4 : "";
            this.traceGeo = traceGeo != null ? traceGeo : new GeoInfo();
        }
    }

    static class GeoInfo {
        String queryIp = "";
        String country = "";
        String countryCode = "";
        boolean hasGeo = false;

        static GeoInfo fromGeoJsCountry(JSONObject json) {
            GeoInfo g = new GeoInfo();
            if (json == null || json.has("error")) return g;
            g.queryIp = json.optString("ip", "").trim();
            String rawCode = json.optString("country", "").trim();
            String explicitCode = json.optString("country_code", "").trim();
            String rawName = json.optString("name", "").trim();

            if (!explicitCode.isEmpty()) {
                g.countryCode = explicitCode.toUpperCase(Locale.ROOT);
            } else if (rawCode.length() == 2) {
                g.countryCode = rawCode.toUpperCase(Locale.ROOT);
            }

            if (!rawName.isEmpty()) {
                g.country = rawName;
            } else if (rawCode.length() > 2) {
                g.country = rawCode;
            } else if (!g.countryCode.isEmpty()) {
                g.country = resolveCountryNameFromCode(g.countryCode);
            }
            g.hasGeo = !g.country.isEmpty() || !g.countryCode.isEmpty();
            return g;
        }

        static GeoInfo fromCloudflareTrace(String traceText) {
            GeoInfo g = new GeoInfo();
            if (traceText == null || traceText.isEmpty()) return g;
            String[] lines = traceText.split("\\r?\\n");
            for (String line : lines) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq).trim();
                String val = line.substring(eq + 1).trim();
                if ("ip".equals(key)) {
                    g.queryIp = val;
                } else if ("loc".equals(key) && !"XX".equalsIgnoreCase(val) && !"T1".equalsIgnoreCase(val)) {
                    g.countryCode = val.toUpperCase(Locale.ROOT);
                    g.country = resolveCountryNameFromCode(g.countryCode);
                }
            }
            g.hasGeo = !g.country.isEmpty() || !g.countryCode.isEmpty();
            return g;
        }
    }
}
