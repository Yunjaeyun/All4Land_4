const { test } = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const { createSseParser, streamChat, httpErrorMessage } = require(path.resolve(__dirname, '../../main/resources/static/js/agent-chat/stream.js'));

function collect() {
    const events = [];
    return { events, parser: createSseParser((event) => events.push(event)) };
}

// AI 서버 명세(docs/geoagent/agent-stream-api.md)의 예시와 같은 모양
const SAMPLE = [
    'event: session\ndata: {"session_id": "s-1", "agent": "geo-agent"}\n\n',
    'event: tool_start\ndata: {"id": "call_1", "name": "search_lsoas", "args": {"limit": 2}, "label": "동네 조건 비교 중"}\n\n',
    'event: tool_end\ndata: {"id": "call_1", "name": "search_lsoas", "ok": true, "summary": "LSOA 2곳 찾음"}\n\n',
    'event: token\ndata: {"text": "Richmond"}\n\n',
    'event: token\ndata: {"text": " 추천"}\n\n',
    'event: done\ndata: {"session_id": "s-1", "agent": "geo-agent", "answer": "Richmond 추천", "lsoa_codes": ["E01003800"], "boroughs": [], "tool_calls": [{"name": "search_lsoas", "args": {"limit": 2}}]}\n\n'
].join('');

test('parser reads every event of the documented stream in order with JSON data', () => {
    const { events, parser } = collect();
    parser.push(SAMPLE);
    parser.end();
    assert.deepEqual(events.map((e) => e.event), ['session', 'tool_start', 'tool_end', 'token', 'token', 'done']);
    assert.equal(events[1].data.label, '동네 조건 비교 중');
    assert.deepEqual(events[5].data.lsoa_codes, ['E01003800']);
});

test('parser handles frames split at any byte position', () => {
    for (let size = 1; size <= 7; size++) {
        const { events, parser } = collect();
        for (let i = 0; i < SAMPLE.length; i += size) parser.push(SAMPLE.slice(i, i + size));
        parser.end();
        assert.equal(events.length, 6, `chunk size ${size}`);
        assert.equal(events.filter((e) => e.event === 'token').map((e) => e.data.text).join(''), 'Richmond 추천');
    }
});

test('parser accepts CRLF and CR line endings, including CRLF split across chunks', () => {
    const { events, parser } = collect();
    parser.push('event: token\r');
    parser.push('\ndata: {"text": "a"}\r\n\r\n');
    parser.push('event: token\rdata: {"text": "b"}\r\r');
    parser.end();
    assert.deepEqual(events.map((e) => e.data.text), ['a', 'b']);
});

test('parser joins multi-line data, ignores comments and defaults the event name', () => {
    const { events, parser } = collect();
    parser.push(': keep-alive\n\ndata: first\ndata: second\n\nevent: x\ndata:no-space\n\n');
    parser.end();
    assert.deepEqual(events, [
        { event: 'message', data: 'first\nsecond' },
        { event: 'x', data: 'no-space' }
    ]);
});

test('parser drops an unfinished event at end of stream and ignores blank-only frames', () => {
    const { events, parser } = collect();
    parser.push('event: session\n\n\n');
    parser.push('event: done\ndata: {"answer": "cut"}');
    parser.end();
    assert.deepEqual(events, []);
});

function streamResponse(chunks, init = { status: 200 }) {
    const encoder = new TextEncoder();
    const body = new ReadableStream({
        start(controller) {
            chunks.forEach((chunk) => controller.enqueue(encoder.encode(chunk)));
            controller.close();
        }
    });
    return new Response(body, { ...init, headers: { 'Content-Type': 'text/event-stream' } });
}

function recorder() {
    const calls = [];
    const handlers = {};
    for (const name of ['session', 'tool_start', 'tool_end', 'token', 'done', 'error']) {
        handlers[name] = (data) => calls.push([name, data]);
    }
    return { calls, handlers };
}

test('streamChat posts JSON with CSRF headers and dispatches events until done', async () => {
    let request;
    const fetchImpl = async (url, options) => {
        request = { url, options };
        // 한글이 바이트 중간에서 잘리는 경우도 함께 확인한다
        const bytes = new TextEncoder().encode(SAMPLE);
        const body = new ReadableStream({
            start(controller) {
                for (let i = 0; i < bytes.length; i += 5) controller.enqueue(bytes.slice(i, i + 5));
                controller.close();
            }
        });
        return new Response(body, { status: 200 });
    };
    const { calls, handlers } = recorder();
    const result = await streamChat({ url: '/api/agent/chat/stream', body: { message: '질문', session_id: 's-1' },
        headers: { 'X-CSRF-TOKEN': 't' }, fetchImpl }, handlers);
    assert.equal(result, 'done');
    assert.equal(request.url, '/api/agent/chat/stream');
    assert.equal(request.options.method, 'POST');
    assert.equal(request.options.headers['X-CSRF-TOKEN'], 't');
    assert.equal(request.options.headers['Content-Type'], 'application/json');
    assert.deepEqual(JSON.parse(request.options.body), { message: '질문', session_id: 's-1' });
    assert.deepEqual(calls.map(([name]) => name), ['session', 'tool_start', 'tool_end', 'token', 'token', 'done']);
    assert.equal(calls[1][1].label, '동네 조건 비교 중');
});

test('streamChat reports a disconnect when the stream ends without done or error', async () => {
    const fetchImpl = async () => streamResponse(['event: session\ndata: {"session_id": "s"}\n\n', 'event: token\ndata: {"text": "중간"}\n\n']);
    const { calls, handlers } = recorder();
    const result = await streamChat({ url: '/x', body: {}, fetchImpl }, handlers);
    assert.equal(result, 'error');
    assert.deepEqual(calls.at(-1), ['error', { message: '연결이 끊겼어요. 다시 시도해 주세요.' }]);
});

test('streamChat ends with exactly one terminal event and ignores anything after it', async () => {
    const fetchImpl = async () => streamResponse([
        'event: error\ndata: {"message": "답변을 만드는 중 오류가 발생했습니다"}\n\n',
        'event: done\ndata: {"answer": "늦게 온 값"}\n\n'
    ]);
    const { calls, handlers } = recorder();
    assert.equal(await streamChat({ url: '/x', body: {}, fetchImpl }, handlers), 'error');
    assert.deepEqual(calls, [['error', { message: '답변을 만드는 중 오류가 발생했습니다' }]]);
});

test('streamChat turns HTTP errors before the stream into one error event', async () => {
    const cases = [
        [401, null, '로그인한 사용자만 AI 분석을 쓸 수 있어요.'],
        [403, null, '보안 토큰이 만료됐어요. 페이지를 새로고침해 주세요.'],
        [429, { message: '질문이 너무 많아요. 30초 뒤에 다시 시도해 주세요.' }, '질문이 너무 많아요. 30초 뒤에 다시 시도해 주세요.'],
        [503, { detail: 'OPENAI_API_KEY가 설정되지 않았습니다' }, 'OPENAI_API_KEY가 설정되지 않았습니다'],
        [422, { detail: [{ msg: 'too long' }] }, '질문 형식을 확인해 주세요.'],
        [500, null, 'AI 분석 요청이 실패했어요 (HTTP 500).']
    ];
    for (const [status, body, expected] of cases) {
        const fetchImpl = async () => new Response(body ? JSON.stringify(body) : '', { status, headers: { 'Content-Type': 'application/json' } });
        const { calls, handlers } = recorder();
        assert.equal(await streamChat({ url: '/x', body: {}, fetchImpl }, handlers), 'error');
        assert.equal(calls.length, 1, `HTTP ${status}`);
        assert.equal(calls[0][1].message, expected);
        assert.equal(calls[0][1].status, status);
    }
    assert.equal(httpErrorMessage(400, { message: '질문을 입력해 주세요.' }), '질문을 입력해 주세요.');
});

test('streamChat reports network failure and user abort as errors', async () => {
    const offline = recorder();
    await streamChat({ url: '/x', body: {}, fetchImpl: async () => { throw new TypeError('Failed to fetch'); } }, offline.handlers);
    assert.deepEqual(offline.calls, [['error', { message: '연결이 끊겼어요. 다시 시도해 주세요.' }]]);

    const aborted = recorder();
    const abort = Object.assign(new Error('aborted'), { name: 'AbortError' });
    await streamChat({ url: '/x', body: {}, fetchImpl: async () => { throw abort; } }, aborted.handlers);
    assert.deepEqual(aborted.calls, [['error', { message: '요청을 취소했어요.' }]]);
});
