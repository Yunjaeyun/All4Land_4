package com.example.AllForLand_SideProj.customlayer.ranking;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 순위 요청 본문 크기 상한 (결함 L-2). 순위 API는 로그인 없이 부를 수 있는데 JSON 본문에는 크기 제한이 없어서,
 * 큰 본문은 검증에 닿기도 전에 읽고 객체로 바꾸는 데 메모리와 CPU를 쓴다.
 * 본문을 상한까지만 읽어 보고, 넘으면 JSON으로 바꾸기 전에 400으로 답한다.
 * 상한 4MB = 꼭짓점 상한 50,000개 × 좌표 하나 약 55바이트(2.75MB) + 항목 1,000개의 나머지 필드. 화면은 순위 요청에 사진을 넣지 않는다.
 */
@Component
public class RankingRequestSizeFilter extends OncePerRequestFilter {
    public static final int MAX_BODY_BYTES = 4 * 1024 * 1024;
    static final long MAX_DRAIN_BYTES = 8L * 1024 * 1024;
    static final String PATH = "/api/custom-layers/ranking";
    static final String TOO_LARGE_BODY = "{\"message\":\"순위 요청이 너무 큽니다. 도형 수나 꼭짓점 수를 줄여 주세요.\"}";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !"POST".equals(request.getMethod()) || !PATH.equals(path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            reject(request, response);
            return;
        }
        // Content-Length가 없거나(chunked) 틀려도 상한보다 1바이트만 더 읽고 멈춘다
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            reject(request, response);
            return;
        }
        chain.doFilter(new CachedBodyRequest(request, body), response);
    }

    private static void reject(HttpServletRequest request, HttpServletResponse response) throws IOException {
        // 남은 본문을 조금(최대 8MB) 읽어서 버린다. 읽지 않고 바로 답하면 서버가 연결을 끊어서
        // 브라우저가 400 대신 연결 오류를 본다. 버리기만 하므로 메모리·CPU는 거의 쓰지 않는다. 그보다 큰 본문은 연결이 끊긴다
        var in = request.getInputStream();
        byte[] buffer = new byte[8192];
        for (long drained = 0; drained < MAX_DRAIN_BYTES; ) {
            int read = in.read(buffer);
            if (read < 0) break;
            drained += read;
        }
        byte[] body = TOO_LARGE_BODY.getBytes(StandardCharsets.UTF_8);
        response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader("Cache-Control", "no-store");
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
        response.flushBuffer();
    }

    /** 이미 읽은 본문을 컨트롤러가 다시 읽을 수 있게 돌려준다. */
    private static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            var in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override public int read() { return in.read(); }
                @Override public int read(byte[] buffer, int offset, int length) { return in.read(buffer, offset, length); }
                @Override public boolean isFinished() { return in.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException(); }
            };
        }

        @Override
        public BufferedReader getReader() {
            String encoding = getCharacterEncoding();
            return new BufferedReader(new InputStreamReader(getInputStream(),
                    encoding == null ? StandardCharsets.UTF_8 : java.nio.charset.Charset.forName(encoding)));
        }

        @Override public int getContentLength() { return body.length; }
        @Override public long getContentLengthLong() { return body.length; }
    }
}
