/* GeoAgent 채팅 스트림 읽기. EventSource는 GET만 되므로 POST 응답을 fetch + ReadableStream으로 읽어 SSE로 해석한다.
 * 형식: docs/geoagent/agent-stream-api.md (session → tool_start/tool_end → token → done | error) */
(() => {
    const DISCONNECTED = "연결이 끊겼어요. 다시 시도해 주세요.";

    /**
     * 조각난 텍스트를 받아 SSE 이벤트 단위로 onEvent({ event, data })를 부르는 해석기.
     * - 이벤트는 빈 줄로 끝난다. 줄바꿈은 \n, \r\n, \r 모두 허용한다.
     * - data 줄이 여러 개면 \n으로 잇는다. ":"로 시작하는 줄(주석)은 무시한다.
     * - data는 JSON이면 객체로, 아니면 문자열 그대로 넘긴다.
     * - 끝(end)에 빈 줄 없이 남은 이벤트는 SSE 규칙대로 버린다 (완성되지 않은 이벤트).
     */
    function createSseParser(onEvent) {
        let buffer = "";
        let eventName = "";
        let dataLines = [];

        function dispatch() {
            if (dataLines.length === 0) {
                eventName = "";
                return;
            }
            const raw = dataLines.join("\n");
            let data = raw;
            try { data = JSON.parse(raw); } catch (ignored) { /* 문자열 그대로 */ }
            const event = eventName || "message";
            eventName = "";
            dataLines = [];
            onEvent({ event, data });
        }

        function processLine(line) {
            if (line === "") {
                dispatch();
                return;
            }
            if (line.startsWith(":")) return;
            const colon = line.indexOf(":");
            const field = colon < 0 ? line : line.slice(0, colon);
            let value = colon < 0 ? "" : line.slice(colon + 1);
            if (value.startsWith(" ")) value = value.slice(1);
            if (field === "event") eventName = value;
            else if (field === "data") dataLines.push(value);
        }

        return {
            push(chunk) {
                buffer += chunk;
                for (;;) {
                    const match = /\r\n|\r|\n/.exec(buffer);
                    if (!match) break;
                    // 조각 끝이 \r이면 다음 조각이 \n으로 시작할 수 있으므로 기다린다
                    if (match[0] === "\r" && match.index === buffer.length - 1) break;
                    processLine(buffer.slice(0, match.index));
                    buffer = buffer.slice(match.index + match[0].length);
                }
            },
            end() {
                if (buffer.endsWith("\r")) {
                    processLine(buffer.slice(0, -1));
                    buffer = "";
                }
                buffer = "";
                eventName = "";
                dataLines = [];
            }
        };
    }

    /** 스트림 시작 전 오류(HTTP 상태)를 사용자 문구로 바꾼다. Spring 오류는 {message}, AI 서버 오류는 {detail}. */
    function httpErrorMessage(status, body) {
        if (status === 401) return "로그인한 사용자만 AI 분석을 쓸 수 있어요.";
        if (status === 403) return "보안 토큰이 만료됐어요. 페이지를 새로고침해 주세요.";
        if (body && typeof body.message === "string" && body.message) return body.message;
        if (body && typeof body.detail === "string" && body.detail) return body.detail;
        if (status === 422 || status === 400) return "질문 형식을 확인해 주세요.";
        return `AI 분석 요청이 실패했어요 (HTTP ${status}).`;
    }

    /**
     * POST로 질문을 보내고 이벤트마다 handlers[이벤트 이름](data)를 부른다.
     * 반드시 done 또는 error 중 하나로 끝난다 (둘 다 없이 끊기면 error를 만들어 부른다).
     * 반환값: 마지막 이벤트 이름 ("done" | "error").
     */
    async function streamChat({ url, body, headers = {}, signal, fetchImpl }, handlers) {
        const doFetch = fetchImpl || fetch;
        let terminal = null;
        const emit = (event, data) => {
            if (terminal) return;
            if (event === "done" || event === "error") terminal = event;
            const handler = handlers[event];
            if (handler) handler(data);
        };

        let response;
        try {
            response = await doFetch(url, {
                method: "POST",
                headers: { "Content-Type": "application/json", Accept: "text/event-stream", ...headers },
                body: JSON.stringify(body),
                credentials: "same-origin",
                signal
            });
        } catch (error) {
            emit("error", { message: error && error.name === "AbortError" ? "요청을 취소했어요." : DISCONNECTED });
            return terminal;
        }

        if (!response.ok) {
            let errorBody = null;
            try { errorBody = await response.json(); } catch (ignored) { /* 본문 없음 */ }
            emit("error", { message: httpErrorMessage(response.status, errorBody), status: response.status });
            return terminal;
        }

        const parser = createSseParser(({ event, data }) => emit(event, data));
        const reader = response.body.getReader();
        const decoder = new TextDecoder("utf-8");
        try {
            for (;;) {
                const { value, done } = await reader.read();
                if (done) break;
                parser.push(decoder.decode(value, { stream: true }));
                if (terminal) break;
            }
            parser.push(decoder.decode());
            parser.end();
        } catch (error) {
            emit("error", { message: error && error.name === "AbortError" ? "요청을 취소했어요." : DISCONNECTED });
        } finally {
            if (terminal) {
                Promise.resolve().then(() => reader.cancel()).catch(() => { /* 이미 닫힘 */ });
            }
        }
        emit("error", { message: DISCONNECTED });
        return terminal;
    }

    const api = { createSseParser, streamChat, httpErrorMessage };
    if (typeof window !== "undefined") window.AgentChatStream = api;
    if (typeof module !== "undefined" && module.exports) module.exports = api;
})();
