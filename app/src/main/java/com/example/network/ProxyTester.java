package com.example.network;

import androidx.annotation.Nullable;

import com.example.model.ProxyConfig;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Pure Java proxy tester that connects directly to an upstream proxy,
 * verifies optional authentication, measures round-trip latency, auto-detects
 * compatible protocols when Protocol.ALL is selected, and resolves real exit IP & country.
 */
public final class ProxyTester {

    private ProxyTester() {}

    public enum FailureReason {
        NONE,
        INVALID_CONFIG,
        AUTH_REQUIRED,
        AUTH_FAILED,
        AUTH_SCHEME_MISMATCH,
        TIMEOUT,
        CONNECTION_REFUSED,
        HOST_UNREACHABLE,
        TLS_FAILED,
        HTTP_STATUS_ERROR,
        PROTOCOL_OR_RESPONSE_ERROR
    }

    public static class TestResult {
        private final boolean success;
        private final long latencyMs;
        private final String exitIp;
        private final String country;
        private final String errorMessage;
        @Nullable
        private final ProxyConfig.Protocol detectedProtocol;
        private final FailureReason failureReason;
        private final int httpStatusCode;

        public TestResult(boolean success, long latencyMs, String exitIp, String country, String errorMessage) {
            this(success, latencyMs, exitIp, country, errorMessage, null);
        }

        public TestResult(boolean success, long latencyMs, String exitIp, String country,
                          String errorMessage, @Nullable ProxyConfig.Protocol detectedProtocol) {
            this(success, latencyMs, exitIp, country, errorMessage, detectedProtocol,
                    success ? FailureReason.NONE : inferFailureReasonFromMessage(errorMessage), -1);
        }

        public TestResult(boolean success, long latencyMs, String exitIp, String country,
                          String errorMessage, @Nullable ProxyConfig.Protocol detectedProtocol,
                          @Nullable FailureReason failureReason, int httpStatusCode) {
            this.success = success;
            this.latencyMs = latencyMs;
            this.exitIp = exitIp != null ? exitIp : "";
            this.country = country != null ? country : "";
            this.errorMessage = errorMessage != null ? errorMessage : "";
            this.detectedProtocol = detectedProtocol;
            this.failureReason = failureReason != null
                    ? failureReason
                    : (success ? FailureReason.NONE : FailureReason.PROTOCOL_OR_RESPONSE_ERROR);
            this.httpStatusCode = httpStatusCode;
        }

        public boolean isSuccess() { return success; }
        public long getLatencyMs() { return latencyMs; }
        public String getExitIp() { return exitIp; }
        public String getCountry() { return country; }
        public String getErrorMessage() { return errorMessage; }
        @Nullable
        public ProxyConfig.Protocol getDetectedProtocol() { return detectedProtocol; }
        public FailureReason getFailureReason() { return failureReason; }
        public int getHttpStatusCode() { return httpStatusCode; }
    }

    private static TestResult failure(FailureReason reason, String errorMessage) {
        return new TestResult(false, -1, "", "", errorMessage, null, reason, -1);
    }

    private static TestResult failure(FailureReason reason, int httpStatusCode, String errorMessage) {
        return new TestResult(false, -1, "", "", errorMessage, null, reason, httpStatusCode);
    }

    public static TestResult testProxy(ProxyConfig proxy, int timeoutMs) {
        if (proxy == null || proxy.getHost().isEmpty() || proxy.getPort() <= 0 || proxy.getPort() > 65535) {
            return failure(FailureReason.INVALID_CONFIG, "Cấu hình Proxy không hợp lệ");
        }

        if (proxy.getProtocol().isAutoDetect()) {
            return testAutoProtocol(proxy, timeoutMs);
        }

        return testSingleProtocol(proxy, timeoutMs);
    }

    private static TestResult testAutoProtocol(ProxyConfig proxy, int timeoutMs) {
        List<ProxyConfig.Protocol> candidates = getCandidateProtocolsForPort(proxy.getPort());
        int perProbeTimeout = Math.min(Math.max(timeoutMs, 1500), 4000);
        ExecutorService pool = Executors.newFixedThreadPool(candidates.size(), runnable -> {
            Thread t = new Thread(runnable, "ProxyFlow-ProtoProbe");
            t.setDaemon(true);
            return t;
        });
        CompletionService<TestResult> ecs = new ExecutorCompletionService<>(pool);
        List<Future<TestResult>> futures = new ArrayList<>(candidates.size());
        List<TestResult> failures = new ArrayList<>();
        try {
            for (int i = 0; i < candidates.size(); i++) {
                final ProxyConfig.Protocol candidate = candidates.get(i);
                final int staggerMs = i * 25;
                futures.add(ecs.submit(() -> {
                    if (staggerMs > 0) {
                        Thread.sleep(staggerMs);
                    }
                    ProxyConfig probe = proxy.copy();
                    probe.setProtocol(candidate);
                    TestResult r = testSingleProtocol(probe, perProbeTimeout);
                    if (r.isSuccess()) {
                        return new TestResult(true, r.getLatencyMs(), r.getExitIp(), r.getCountry(), "",
                                candidate, FailureReason.NONE, -1);
                    }
                    return r;
                }));
            }

            long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(timeoutMs, perProbeTimeout) + 500L);
            for (int i = 0; i < candidates.size(); i++) {
                long remainingNs = deadlineNs - System.nanoTime();
                if (remainingNs <= 0L) {
                    break;
                }
                Future<TestResult> completed = ecs.poll(remainingNs, TimeUnit.NANOSECONDS);
                if (completed == null) {
                    break;
                }
                try {
                    TestResult res = completed.get();
                    if (res != null) {
                        if (res.isSuccess()) {
                            return res;
                        }
                        failures.add(res);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            for (Future<TestResult> f : futures) {
                f.cancel(true);
            }
            pool.shutdownNow();
        }

        return selectBestProbeFailure(failures);
    }

    private static List<ProxyConfig.Protocol> getCandidateProtocolsForPort(int port) {
        if (port == 1080 || port == 1081) {
            return Arrays.asList(
                    ProxyConfig.Protocol.SOCKS5,
                    ProxyConfig.Protocol.HTTP,
                    ProxyConfig.Protocol.SOCKS5_TLS,
                    ProxyConfig.Protocol.HTTP_TLS
            );
        }
        if (port == 443 || port == 8443) {
            return Arrays.asList(
                    ProxyConfig.Protocol.HTTP_TLS,
                    ProxyConfig.Protocol.SOCKS5_TLS,
                    ProxyConfig.Protocol.HTTP,
                    ProxyConfig.Protocol.SOCKS5
            );
        }
        return Arrays.asList(
                ProxyConfig.Protocol.HTTP,
                ProxyConfig.Protocol.SOCKS5,
                ProxyConfig.Protocol.HTTP_TLS,
                ProxyConfig.Protocol.SOCKS5_TLS
        );
    }

    private static TestResult selectBestProbeFailure(List<TestResult> failures) {
        TestResult best = null;
        int bestScore = -1;
        for (TestResult r : failures) {
            if (r == null) continue;
            String msg = r.getErrorMessage();
            if (msg == null || msg.trim().isEmpty()) continue;
            int score = scoreFailureReason(r.getFailureReason());
            if (score > bestScore) {
                bestScore = score;
                best = r;
            }
        }
        if (best != null) {
            return failure(best.getFailureReason(), best.getHttpStatusCode(), best.getErrorMessage());
        }
        return failure(FailureReason.PROTOCOL_OR_RESPONSE_ERROR,
                "Không tìm thấy giao thức phù hợp hoặc Proxy không phản hồi");
    }

    private static int scoreFailureReason(@Nullable FailureReason reason) {
        if (reason == null) return 1;
        switch (reason) {
            case AUTH_REQUIRED:
                return 10;
            case AUTH_SCHEME_MISMATCH:
                return 9;
            case AUTH_FAILED:
                return 8;
            case HTTP_STATUS_ERROR:
                return 7;
            case CONNECTION_REFUSED:
                return 6;
            case HOST_UNREACHABLE:
                return 5;
            case TIMEOUT:
                return 4;
            case PROTOCOL_OR_RESPONSE_ERROR:
                return 3;
            case TLS_FAILED:
            default:
                return 2;
        }
    }

    private static TestResult testSingleProtocol(ProxyConfig proxy, int timeoutMs) {
        if (proxy.isSocks5Protocol()) {
            return testSocks5Proxy(proxy, timeoutMs);
        }

        long startNs = System.nanoTime();

        try (Socket tunnel = UpstreamProxyConnector.openTunnel(proxy, "1.1.1.1", 443, timeoutMs)) {
            tunnel.setSoTimeout(timeoutMs);
            TestResult httpsResult = executeHttpsExitProbe(tunnel, proxy, "1.1.1.1", "/cdn-cgi/trace", timeoutMs, startNs);
            if (httpsResult != null) {
                return httpsResult;
            }
            // Fallback to plain CONNECT check to 1.1.1.1:443 if HTTPS trace probe did not return exit IP
            return testConnectTunnel(proxy, timeoutMs);
        } catch (UpstreamProxyConnector.ProxyAuthException authErr) {
            return classifyExceptionFailure(authErr, proxy);
        } catch (IOException e) {
            TestResult classified = classifyExceptionFailure(e, proxy);
            FailureReason r = classified.getFailureReason();
            if (r == FailureReason.AUTH_REQUIRED
                    || r == FailureReason.AUTH_FAILED
                    || r == FailureReason.AUTH_SCHEME_MISMATCH
                    || r == FailureReason.HTTP_STATUS_ERROR
                    || r == FailureReason.TIMEOUT
                    || r == FailureReason.CONNECTION_REFUSED
                    || r == FailureReason.HOST_UNREACHABLE
                    || r == FailureReason.TLS_FAILED) {
                return classified;
            }
            return testConnectTunnel(proxy, timeoutMs);
        }
    }

    private static TestResult testSocks5Proxy(ProxyConfig proxy, int timeoutMs) {
        long startNs = System.nanoTime();

        try (Socket tunnel = UpstreamProxyConnector.openTunnel(proxy, "1.1.1.1", 443, timeoutMs)) {
            tunnel.setSoTimeout(timeoutMs);
            TestResult httpsResult = executeHttpsExitProbe(tunnel, proxy, "1.1.1.1", "/cdn-cgi/trace", timeoutMs, startNs);
            if (httpsResult != null) {
                return httpsResult;
            }
            long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
            return new TestResult(true, elapsedMs, proxy.getHost(), "", "",
                    proxy.getProtocol(), FailureReason.NONE, 200);
        } catch (UpstreamProxyConnector.ProxyAuthException authErr) {
            return classifyExceptionFailure(authErr, proxy);
        } catch (IOException e) {
            TestResult initialClassified = classifyExceptionFailure(e, proxy);
            FailureReason r = initialClassified.getFailureReason();
            if (r == FailureReason.TIMEOUT
                    || r == FailureReason.CONNECTION_REFUSED
                    || r == FailureReason.HOST_UNREACHABLE
                    || r == FailureReason.TLS_FAILED) {
                return initialClassified;
            }
            // Fallback CONNECT check to 1.1.1.1:443 in case HTTPS trace probe failed
            long fallbackStart = System.nanoTime();
            try (Socket ignored = UpstreamProxyConnector.openTunnel(proxy, "1.1.1.1", 443, timeoutMs)) {
                long elapsedMs = Math.max(1L, (System.nanoTime() - fallbackStart) / 1_000_000L);
                return new TestResult(true, elapsedMs, proxy.getHost(), "", "",
                        proxy.getProtocol(), FailureReason.NONE, 200);
            } catch (IOException fallbackErr) {
                return classifyExceptionFailure(fallbackErr, proxy);
            }
        }
    }

    @Nullable
    private static TestResult executeHttpsExitProbe(Socket tunnel, ProxyConfig proxy,
                                                    String targetHost, String path,
                                                    int timeoutMs, long startNs) {
        try {
            SSLSocketFactory sslFactory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            try (SSLSocket sslSocket = (SSLSocket) sslFactory.createSocket(tunnel, targetHost, 443, true)) {
                sslSocket.setSoTimeout(timeoutMs);
                sslSocket.startHandshake();

                String req = "GET " + path + " HTTP/1.1\r\n"
                        + "Host: " + targetHost + "\r\n"
                        + "User-Agent: ProxyFlow/1.1\r\n"
                        + "Accept: application/json, text/plain\r\n"
                        + "Accept-Encoding: identity\r\n"
                        + "Connection: close\r\n\r\n";
                OutputStream sslOut = sslSocket.getOutputStream();
                sslOut.write(req.getBytes(StandardCharsets.UTF_8));
                sslOut.flush();

                String rawResp = readSocketTextLimited(sslSocket.getInputStream());
                long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
                int statusCode = extractFirstLineStatusCode(rawResp);
                if (statusCode >= 200 && statusCode < 300) {
                    String body = IpLookupService.decodeHttpResponseBody(rawResp);
                    String[] fields = extractProbeFields(body);
                    String exitIp = fields[0];
                    String country = fields[1];
                    if (!exitIp.isEmpty()) {
                        return new TestResult(true, elapsedMs, exitIp, country, "",
                                proxy.getProtocol(), FailureReason.NONE, statusCode);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static int extractFirstLineStatusCode(String rawResp) {
        if (rawResp == null || rawResp.isEmpty()) return -1;
        int nl = rawResp.indexOf('\n');
        String firstLine = nl >= 0 ? rawResp.substring(0, nl) : rawResp;
        return parseHttpStatusCode(firstLine);
    }

    private static String readSocketTextLimited(InputStream is) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[2048];
        int total = 0;
        int read;
        while ((read = is.read(chunk)) != -1) {
            buffer.write(chunk, 0, read);
            total += read;
            if (total >= 16384) break;
        }
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }

    private static TestResult testConnectTunnel(ProxyConfig proxy, int timeoutMs) {
        long startNs = System.nanoTime();
        try {
            ProxyAuthHelper.TunnelAttemptResult attempt = ProxyAuthHelper.sendHttpConnectWithAuthRetry(
                    proxy, "1.1.1.1", 443, timeoutMs);
            try (Socket ignored = attempt.socket) {
                long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
                int code = attempt.responseHead.getStatusCode();
                if (code >= 200 && code < 300) {
                    return new TestResult(true, elapsedMs, proxy.getHost(), "", "",
                            proxy.getProtocol(), FailureReason.NONE, code);
                }
                return failure(FailureReason.HTTP_STATUS_ERROR, code, "Mã lỗi HTTP: " + code);
            }
        } catch (IOException e) {
            return classifyExceptionFailure(e, proxy);
        }
    }

    public static TestResult build407Failure(ProxyConfig proxy, @Nullable List<String> authHeaders) {
        String message = ProxyAuthHelper.describe407Failure(proxy, authHeaders);
        if (proxy == null || !proxy.hasAuth()) {
            return failure(FailureReason.AUTH_REQUIRED, 407, message);
        }
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("hãy đổi sang")) {
            return failure(FailureReason.AUTH_SCHEME_MISMATCH, 407, message);
        }
        return failure(FailureReason.AUTH_FAILED, 407, message);
    }

    public static TestResult classifyExceptionFailure(IOException e, @Nullable ProxyConfig proxy) {
        String host = proxy != null ? proxy.getHost() : "";
        int port = proxy != null ? proxy.getPort() : 0;
        String endpoint = (!host.isEmpty() && port > 0) ? (host + ":" + port) : host;
        String rawMsg = e.getMessage() != null ? e.getMessage().trim() : "";

        if (e instanceof UpstreamProxyConnector.ProxyAuthRequiredException) {
            return failure(FailureReason.AUTH_REQUIRED,
                    !rawMsg.isEmpty() ? rawMsg : "Proxy yêu cầu xác thực (vui lòng nhập tài khoản / mật khẩu)");
        }
        if (e instanceof UpstreamProxyConnector.ProxyAuthException) {
            if (proxy == null || !proxy.hasAuth()) {
                return failure(FailureReason.AUTH_REQUIRED,
                        !rawMsg.isEmpty() ? rawMsg : "Proxy yêu cầu xác thực (vui lòng nhập tài khoản / mật khẩu)");
            }
            String lower = rawMsg.toLowerCase(Locale.ROOT);
            if (lower.contains("hãy đổi sang") || lower.contains("phương thức")) {
                return failure(FailureReason.AUTH_SCHEME_MISMATCH, rawMsg);
            }
            return failure(FailureReason.AUTH_FAILED,
                    !rawMsg.isEmpty() ? rawMsg : "Sai tài khoản hoặc mật khẩu Proxy");
        }
        if (e instanceof java.net.SocketTimeoutException) {
            return failure(FailureReason.TIMEOUT,
                    "Quá thời gian kết nối tới " + endpoint);
        }
        if (e instanceof java.net.UnknownHostException) {
            return failure(FailureReason.HOST_UNREACHABLE,
                    "Không tìm thấy hoặc không phân giải được máy chủ " + host);
        }
        if (e instanceof java.net.NoRouteToHostException) {
            return failure(FailureReason.HOST_UNREACHABLE,
                    "Không có đường mạng tới máy chủ " + endpoint);
        }
        if (e instanceof javax.net.ssl.SSLException) {
            return failure(FailureReason.TLS_FAILED,
                    "Lỗi bắt tay SSL/TLS với " + endpoint);
        }
        if (e instanceof java.net.ConnectException) {
            String lower = rawMsg.toLowerCase(Locale.ROOT);
            if (lower.contains("refused") || lower.contains("econnrefused")) {
                return failure(FailureReason.CONNECTION_REFUSED,
                        "Máy chủ từ chối kết nối tại " + endpoint);
            }
            if (lower.contains("timed out") || lower.contains("etimedout")) {
                return failure(FailureReason.TIMEOUT,
                        "Quá thời gian kết nối tới " + endpoint);
            }
            return failure(FailureReason.HOST_UNREACHABLE,
                    !rawMsg.isEmpty() ? rawMsg : ("Không thể kết nối tới " + endpoint));
        }

        if (rawMsg.startsWith("Proxy CONNECT returned HTTP ")) {
            String codeStr = rawMsg.substring("Proxy CONNECT returned HTTP ".length()).trim();
            try {
                int code = Integer.parseInt(codeStr);
                return failure(FailureReason.HTTP_STATUS_ERROR, code, "Mã lỗi HTTP: " + code);
            } catch (NumberFormatException ignored) {
            }
        }

        FailureReason inferred = inferFailureReasonFromMessage(rawMsg);
        String msg = !rawMsg.isEmpty() ? rawMsg : "Không thể kết nối Proxy";
        return failure(inferred, msg);
    }

    public static FailureReason inferFailureReasonFromMessage(@Nullable String message) {
        if (message == null || message.trim().isEmpty()) {
            return FailureReason.PROTOCOL_OR_RESPONSE_ERROR;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("hãy đổi sang") || lower.contains("từ chối phương thức")
                || lower.contains("scheme mismatch")) {
            return FailureReason.AUTH_SCHEME_MISMATCH;
        }
        if (lower.contains("yêu cầu xác thực") || lower.contains("vui lòng nhập tài khoản")
                || lower.contains("requires auth")) {
            return FailureReason.AUTH_REQUIRED;
        }
        if (lower.contains("sai tài khoản") || lower.contains("mật khẩu")
                || lower.contains("token") || lower.contains("407")
                || lower.contains("xác thực")) {
            return FailureReason.AUTH_FAILED;
        }
        if (lower.contains("refused") || lower.contains("econnrefused") || lower.contains("từ chối kết nối")) {
            return FailureReason.CONNECTION_REFUSED;
        }
        if (lower.contains("timeout") || lower.contains("timed out") || lower.contains("quá thời gian")) {
            return FailureReason.TIMEOUT;
        }
        if (lower.contains("unknown host") || lower.contains("unable to resolve")
                || lower.contains("no route to host") || lower.contains("unreachable")
                || lower.contains("không tìm thấy") || lower.contains("không phân giải")) {
            return FailureReason.HOST_UNREACHABLE;
        }
        if (lower.contains("ssl") || lower.contains("tls") || lower.contains("handshake")
                || lower.contains("certificate")) {
            return FailureReason.TLS_FAILED;
        }
        if (lower.contains("mã lỗi http") || lower.contains("http ")) {
            return FailureReason.HTTP_STATUS_ERROR;
        }
        return FailureReason.PROTOCOL_OR_RESPONSE_ERROR;
    }

    private static void closeQuietly(@Nullable Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    public static int parseHttpStatusCode(String statusLine) {
        if (statusLine == null) return -1;
        String[] parts = statusLine.trim().split("\\s+");
        if (parts.length < 2) return -1;
        try {
            return Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static String[] extractProbeFields(String responseBody) {
        if (responseBody == null || responseBody.isEmpty()) {
            return new String[]{"", ""};
        }
        String trimmed = responseBody.trim();
        if (!trimmed.startsWith("{")) {
            // Support Cloudflare /cdn-cgi/trace plain-text key=value format (ip=... & loc=...)
            String traceIp = "";
            String traceLoc = "";
            String[] lines = trimmed.split("\\r?\\n");
            for (String line : lines) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if ("ip".equals(k)) {
                    traceIp = v;
                } else if ("loc".equals(k) && !"XX".equalsIgnoreCase(v) && !"T1".equalsIgnoreCase(v)) {
                    traceLoc = v;
                }
            }
            if (!traceIp.isEmpty()) {
                return new String[]{traceIp, resolveDisplayCountry("", traceLoc)};
            }
        }

        try {
            JSONObject json = new JSONObject(trimmed);
            String ip = json.optString("ip", "").trim();
            if (ip.isEmpty()) {
                ip = json.optString("query", "").trim();
            }
            String name = json.optString("name", "").trim();
            if (name.isEmpty()) {
                name = json.optString("country_name", "").trim();
            }
            String country = json.optString("country", "").trim();
            String countryCode = json.optString("country_code", "").trim();
            String displayCountry = !name.isEmpty() ? name : resolveDisplayCountry(country, countryCode);
            return new String[]{ip, displayCountry};
        } catch (Throwable ignored) {
            // Pure-JVM fallback when org.json.JSONObject is the un-instrumented Android stub
            String ip = extractJsonStringField(trimmed, "ip");
            if (ip.isEmpty()) {
                ip = extractJsonStringField(trimmed, "query");
            }
            String name = extractJsonStringField(trimmed, "name");
            if (name.isEmpty()) {
                name = extractJsonStringField(trimmed, "country_name");
            }
            String country = extractJsonStringField(trimmed, "country");
            String countryCode = extractJsonStringField(trimmed, "country_code");
            String displayCountry = !name.isEmpty() ? name : resolveDisplayCountry(country, countryCode);
            return new String[]{ip, displayCountry};
        }
    }

    private static String resolveDisplayCountry(String country, String countryCode) {
        if (!country.isEmpty()) {
            if (country.length() == 2) {
                return countryCodeToName(country);
            }
            return country;
        }
        if (!countryCode.isEmpty()) {
            return countryCodeToName(countryCode);
        }
        return "";
    }

    private static String countryCodeToName(String code) {
        try {
            Locale loc = new Locale("", code.trim().toUpperCase(Locale.ROOT));
            String display = loc.getDisplayCountry(Locale.getDefault());
            return display != null && !display.isEmpty() ? display : code;
        } catch (Exception e) {
            return code;
        }
    }

    private static String extractJsonStringField(String jsonText, String key) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
        Matcher m = p.matcher(jsonText);
        if (m.find()) {
            String raw = m.group(1);
            return raw != null ? raw.replace("\\\"", "\"").replace("\\\\", "\\") : "";
        }
        return "";
    }
}
