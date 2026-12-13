/* Public sports retrieval only. No SIMULATED / MOCK DATA leaves this module. */
package com.example.lavamock.sports.importer;

import crawlercommons.robots.SimpleRobotRulesParser;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;
import tools.jackson.databind.JsonNode;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One serial client per import. Redirects are disabled, including authenticated requests. */
class SportsHttp {
    private static final String AGENT = "EEGSportsResearch";
    private static final URI STRING = URI.create("https://request.usestring.ai/v1/fetch");
    private final String stringKey;
    private boolean direct;
    private boolean fellBack;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final Map<String,Long> next = new HashMap<>();

    SportsHttp(String stringKey, boolean direct) {
        this.stringKey = stringKey;
        this.direct = direct;
    }

    JsonNode json(String endpoint, Map<String,String> parameters, String token) throws Exception {
        String query = parameters.entrySet().stream().map(e -> URLEncoder.encode(e.getKey(), UTF_8)
                + "=" + URLEncoder.encode(e.getValue(), UTF_8)).collect(Collectors.joining("&"));
        return SportsImport.JSON.readTree(send(get(URI.create(endpoint + "?" + query), token)));
    }

    String page(String url) throws Exception {
        URI uri = URI.create(url);
        if (!"https".equals(uri.getScheme()) || uri.getUserInfo() != null || uri.getQuery() != null)
            throw new IOException("Expected a public HTTPS page");
        URI robots = uri.resolve("/robots.txt");
        var rules = new SimpleRobotRulesParser().parseContent(robots.toString(), send(get(robots, "")),
                "text/plain", List.of(AGENT));
        if (!rules.isAllowed(url)) throw new IOException("Crawl disallowed");
        if (rules.getCrawlDelay() > 0) Thread.sleep(rules.getCrawlDelay());
        if (!direct) {
            try {
                var envelope = SportsImport.JSON.readTree(send(stringRequest(uri)));
                var html = envelope.path("data");
                if (envelope.path("statusCode").asInt(0) != 200 || !html.isString() || html.asString().isBlank())
                    throw new IOException("String returned no usable HTML");
                System.err.println("String fetched " + uri.getHost());
                return html.asString();
            } catch (KeylessQuotaExceeded exhausted) {
                System.err.println("String keyless quota exhausted. Using direct page requests for this run.");
                direct = true;
                fellBack = true;
            }
        }
        return new String(send(get(uri, "")), UTF_8);
    }

    /** True once a keyless quota error switched this run to direct requests. */
    boolean fellBack() {
        return fellBack;
    }

    // Only public directory and guide URLs go in the body. Provider headers stay on direct GETs.
    private HttpRequest stringRequest(URI page) {
        var request = HttpRequest.newBuilder(STRING).timeout(Duration.ofSeconds(90))
                .header("Content-Type", "application/json").header("Accept-Encoding","gzip");
        if (!stringKey.isBlank()) request.header("Authorization", "Bearer " + stringKey);
        byte[] body = SportsImport.JSON.writeValueAsBytes(Map.of("url",page.toString(),"format","json"));
        return request.POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
    }

    private HttpRequest get(URI uri, String token) throws IOException {
        if (!"https".equals(uri.getScheme())) throw new IOException("HTTPS required");
        var builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(25))
                .header("User-Agent", AGENT + "/1.0").header("Accept-Encoding","gzip");
        if (!token.isBlank()) builder.header("Authorization", token);
        return builder.build();
    }

    static final class KeylessQuotaExceeded extends IOException {}

    byte[] send(HttpRequest request) throws Exception {
        String host = request.uri().getHost();
        boolean string = STRING.equals(request.uri());
        for (int attempt = 0; ; attempt++) {
            long wait = next.getOrDefault(host, 0L) - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            next.put(host, System.currentTimeMillis() + (host.equals("api.balldontlie.io") ? 13000 : 1000));
            var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            try (InputStream body = response.body()) {
                if (status == 200 || (string && status == 429 && stringKey.isBlank())) {
                    boolean gzip = response.headers().firstValue("Content-Encoding").orElse("").equalsIgnoreCase("gzip");
                    try (var stream = gzip ? new GZIPInputStream(body) : body) {
                        byte[] data = stream.readNBytes(12_000_001);
                        if (data.length > 12_000_000) throw new IOException("Oversized response");
                        if (status == 200) return data;
                        var error = SportsImport.JSON.readTree(data);
                        if ("keyless_quota_exhausted".equals(error.path("code").asString("")))
                            throw new KeylessQuotaExceeded();
                    }
                }
            }
            String retry = response.headers().firstValue("Retry-After").orElse(String.valueOf(1 << attempt));
            if (string || attempt >= 2 || !Set.of(429,500,502,503,504).contains(status)
                    || !retry.matches("[0-9]{1,2}") || Integer.parseInt(retry) > 60) {
                System.err.println(host + " HTTP " + status);
                throw new IOException("Request failed");
            }
            Thread.sleep(1000L * Integer.parseInt(retry));
        }
    }
}
