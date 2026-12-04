package com.example.AllForLand_SideProj;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * 브라우저처럼 세션 쿠키를 유지하는 테스트용 HTTP 클라이언트.
 * 실제 화면(map.html → csrf.js)과 같이 지도 페이지의 meta 태그에서 CSRF 토큰을 읽어 쓰기 요청 헤더에 넣는다.
 */
final class BrowserSession implements AutoCloseable {

    private static final Pattern TOKEN = Pattern.compile("<meta name=\"_csrf\" content=\"([^\"]+)\"");
    private static final Pattern HEADER = Pattern.compile("<meta name=\"_csrf_header\" content=\"([^\"]+)\"");

    private final String base;
    private final HttpClient client = HttpClient.newBuilder()
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .build();
    private String csrfHeader;
    private String csrfToken;

    BrowserSession(int port) {
        this.base = "http://localhost:" + port;
    }

    HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    /** CSRF 헤더를 붙여 JSON 본문으로 보낸다. 토큰이 없으면 지도 페이지에서 먼저 받아 온다. */
    HttpResponse<String> sendJson(String method, String path, String body) throws Exception {
        if (csrfToken == null) refreshCsrf();
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .header(csrfHeader, csrfToken)
                .method(method, HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** sendJson과 같지만 본문을 스트림으로 받는다 (SSE를 도착하는 대로 읽을 때). */
    HttpResponse<java.io.InputStream> streamJson(String path, String body) throws Exception {
        if (csrfToken == null) refreshCsrf();
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .header(csrfHeader, csrfToken)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofInputStream());
    }

    /** CSRF 헤더 없이 JSON을 POST한다 (CSRF 검사가 걸리는지 확인용). */
    HttpResponse<String> postJsonWithoutCsrf(String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** CSRF 헤더 없이 보낸다 (DELETE 등 CSRF 검사가 걸리는지 확인용). */
    HttpResponse<String> sendWithoutCsrf(String method, String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** 폼 로그인. 성공하면 세션이 바뀌므로 CSRF 토큰도 새로 받는다. */
    void login(String username, String password) throws Exception {
        refreshCsrf();
        String form = "username=" + encode(username) + "&password=" + encode(password) + "&_csrf=" + encode(csrfToken);
        var request = HttpRequest.newBuilder(URI.create(base + "/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        String location = response.headers().firstValue("location").orElse("");
        if (response.statusCode() != 302 || !location.endsWith("/map")) {
            throw new IllegalStateException("로그인 실패: " + response.statusCode() + " " + location);
        }
        refreshCsrf();
    }

    private void refreshCsrf() throws Exception {
        String html = get("/map").body();
        var token = TOKEN.matcher(html);
        var header = HEADER.matcher(html);
        if (!token.find() || !header.find()) throw new IllegalStateException("지도 페이지에 CSRF meta 태그가 없습니다.");
        csrfToken = token.group(1);
        csrfHeader = header.group(1);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @Override
    public void close() {
        client.close();
    }
}
