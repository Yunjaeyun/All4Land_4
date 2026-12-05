package com.example.AllForLand_SideProj.domain.agent.chat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 중계하는 SSE 바이트를 "옆에서" 읽어 이벤트 단위로 알려준다 (5일 차, 대화 저장용). 바이트는 바꾸지 않는다.
 *
 * <ul>
 *   <li>줄 단위로 자른다. UTF-8에서 '\n'(0x0A)은 다른 글자의 일부가 될 수 없으므로 바이트 단위로 잘라도 한글이 깨지지 않는다</li>
 *   <li>줄 끝의 '\r'은 버린다(\r\n 허용). '\r'만 쓰는 줄바꿈은 AI 서버가 쓰지 않아 지원하지 않는다</li>
 *   <li>data 여러 줄은 '\n'으로 잇고, ':' 주석 줄은 무시, event가 없으면 message (stream.js와 같은 규칙)</li>
 *   <li>한 줄이 {@link #MAX_LINE_BYTES}를 넘으면 그 이벤트는 버린다(메모리 보호). 중계 자체에는 영향이 없다</li>
 * </ul>
 */
final class SseEventTap {

    interface Listener {
        void onEvent(String event, String data);
    }

    static final int MAX_LINE_BYTES = 1024 * 1024;

    private final Listener listener;
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private boolean lineTooLong;
    private boolean eventBroken;
    private String event;
    private StringBuilder data;

    SseEventTap(Listener listener) {
        this.listener = listener;
    }

    void feed(byte[] bytes, int offset, int length) {
        for (int i = offset; i < offset + length; i++) {
            byte b = bytes[i];
            if (b == '\n') {
                endLine();
            } else if (line.size() < MAX_LINE_BYTES) {
                line.write(b);
            } else {
                lineTooLong = true;
            }
        }
    }

    private void endLine() {
        String text = line.toString(StandardCharsets.UTF_8);
        boolean broken = lineTooLong;
        line.reset();
        lineTooLong = false;
        if (text.endsWith("\r")) {
            text = text.substring(0, text.length() - 1);
        }
        if (broken) {
            eventBroken = true;
            return;
        }
        if (text.isEmpty()) {
            dispatch();
            return;
        }
        if (text.startsWith(":")) {
            return;
        }
        int colon = text.indexOf(':');
        String field = colon < 0 ? text : text.substring(0, colon);
        String value = colon < 0 ? "" : text.substring(colon + 1);
        if (value.startsWith(" ")) {
            value = value.substring(1);
        }
        if ("event".equals(field)) {
            event = value;
        } else if ("data".equals(field)) {
            if (data == null) {
                data = new StringBuilder(value);
            } else {
                data.append('\n').append(value);
            }
        }
    }

    private void dispatch() {
        if (data != null && !eventBroken) {
            listener.onEvent(event == null || event.isEmpty() ? "message" : event, data.toString());
        }
        event = null;
        data = null;
        eventBroken = false;
    }
}
