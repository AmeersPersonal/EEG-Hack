/* SIMULATED / MOCK DATA: no live credentials, network or fan records. */
package com.example.lavamock.sports.importer;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StringFetchTest {
    private static final String PAGE = "https://www.msg.com/madison-square-garden/venue-guide/";
    private static final String HTML = "<span>FreeMSGWIFI</span>";

    private static final class Stub extends SportsHttp {
        final List<HttpRequest> requests = new ArrayList<>();
        String robots = "User-agent: *\nAllow: /";
        String result = "{\"statusCode\":200,\"data\":\""+HTML+"\"}";
        boolean exhausted;

        Stub(String key, boolean direct) { super(key, direct); }

        @Override byte[] send(HttpRequest request) throws IOException {
            requests.add(request);
            if (request.uri().getPath().equals("/robots.txt")) return robots.getBytes(StandardCharsets.UTF_8);
            if ("POST".equals(request.method())) {
                if (exhausted) throw new KeylessQuotaExceeded();
                return result.getBytes(StandardCharsets.UTF_8);
            }
            return (request.uri().toString().equals(PAGE) ? HTML : "{}").getBytes(StandardCharsets.UTF_8);
        }
    }

    @Test void authenticatedPageContainsOnlyPublicUrlAndFormat() throws Exception {
        var http = new Stub("test-string",false);
        assertEquals("amenity", VenuePages.guide("us-nyc-msg",http.page(PAGE)).getFirst().get("kind"));
        var robots = http.requests.getFirst();
        assertEquals("www.msg.com",robots.uri().getHost());
        assertTrue(robots.headers().firstValue("Authorization").isEmpty());
        var post = http.requests.getLast();
        assertEquals("https://request.usestring.ai/v1/fetch",post.uri().toString());
        assertEquals("Bearer test-string",post.headers().firstValue("Authorization").orElseThrow());
        var body = HttpResponse.BodySubscribers.ofByteArray();
        post.bodyPublisher().orElseThrow().subscribe(new java.util.concurrent.Flow.Subscriber<>() {
            public void onSubscribe(java.util.concurrent.Flow.Subscription s) { body.onSubscribe(s); }
            public void onNext(java.nio.ByteBuffer b) { body.onNext(List.of(b)); }
            public void onComplete() { body.onComplete(); }
            public void onError(Throwable t) { body.onError(t); }
        });
        assertEquals(Map.of("url",PAGE,"format","json"),
                SportsImport.JSON.readValue(body.getBody().toCompletableFuture().join(),Map.class));
        http.json(Schedules.NBA,Map.of(),"nba-only");
        var api = http.requests.getLast();
        assertEquals("api.balldontlie.io",api.uri().getHost());
        assertEquals("nba-only",api.headers().firstValue("Authorization").orElseThrow());
    }

    @Test void keylessAndExplicitDirect() throws Exception {
        var anonymous = new Stub("",false);
        assertEquals(HTML,anonymous.page(PAGE));
        assertTrue(anonymous.requests.getLast().headers().firstValue("Authorization").isEmpty());
        var direct = new Stub("unused",true);
        assertEquals(HTML,direct.page(PAGE));
        assertTrue(direct.requests.stream().allMatch(r -> r.uri().getHost().equals("www.msg.com")
                && r.headers().firstValue("Authorization").isEmpty()));
    }

    @Test void keylessQuotaSwitchesOncePerRun() throws Exception {
        var http = new Stub("",false);
        http.exhausted = true;
        assertEquals(HTML,http.page(PAGE));
        assertEquals(HTML,http.page(PAGE));
        assertEquals(1,http.requests.stream().filter(r -> r.method().equals("POST")).count());
    }

    @Test void invalidResponsesAndDisallowedPagesCannotReplaceCache() {
        var http = new Stub("test-string",false);
        for (String result : List.of("{\"statusCode\":404,\"data\":\"error\"}",
                "{\"statusCode\":200,\"data\":{}}", "{\"statusCode\":200,\"data\":\"\"}")) {
            http.result = result;
            assertThrows(IOException.class, () -> http.page(PAGE));
        }
        http.robots = "User-agent: *\nDisallow: /";
        assertThrows(IOException.class, () -> http.page(PAGE));
        assertEquals(7,http.requests.size());
    }
}
