// AI 답변 평가 공통 함수 (Node 표준 라이브러리만 사용). evaluate.mjs, collect.mjs, selftest.mjs가 함께 쓴다.
import fs from "node:fs";
import path from "node:path";

export const LSOA_PATTERN = /E0[0-9]{7}/g;

/** JSONL 파일을 객체 배열로 읽는다. 빈 줄과 #으로 시작하는 줄은 건너뛴다. */
export function readJsonl(file) {
    return fs.readFileSync(file, "utf8").split(/\r?\n/)
        .map((line, index) => ({ line: line.trim(), number: index + 1 }))
        .filter(({ line }) => line && !line.startsWith("#"))
        .map(({ line, number }) => {
            try {
                return JSON.parse(line);
            } catch (error) {
                throw new Error(`${path.basename(file)} ${number}번째 줄이 JSON이 아닙니다: ${error.message}`);
            }
        });
}

/**
 * SSE 본문을 이벤트 배열로 바꾼다. 화면의 stream.js와 같은 규칙.
 * collect.mjs가 넣는 주석 줄도 읽는다:
 *   ": qa-t 1234"        다음 이벤트가 질문을 보낸 뒤 1234ms에 도착
 *   ": qa-status 429"    HTTP 상태 (스트림이 열리지 않은 경우 포함)
 *   ": qa-body {...}"    스트림 전 오류의 본문
 * 반환: { events: [{event, data, t}], status, errorBody }
 */
export function parseSse(text) {
    const events = [];
    let status = null;
    let errorBody = null;
    let name = "";
    let lines = [];
    let pendingT = null;
    const flush = () => {
        if (lines.length) {
            const raw = lines.join("\n");
            let data = raw;
            try { data = JSON.parse(raw); } catch (ignored) { /* 문자열 그대로 */ }
            events.push({ event: name || "message", data, t: pendingT });
        }
        name = "";
        lines = [];
        pendingT = null;
    };
    String(text || "").split(/\r\n|\r|\n/).forEach((line) => {
        if (line === "") return flush();
        if (line.startsWith(":")) {
            const note = line.slice(1).trim();
            if (note.startsWith("qa-t ")) pendingT = Number(note.slice(5));
            else if (note.startsWith("qa-status ")) status = Number(note.slice(10));
            else if (note.startsWith("qa-body ")) {
                try { errorBody = JSON.parse(note.slice(8)); } catch (ignored) { errorBody = note.slice(8); }
            }
            return;
        }
        const colon = line.indexOf(":");
        const field = colon < 0 ? line : line.slice(0, colon);
        let value = colon < 0 ? "" : line.slice(colon + 1);
        if (value.startsWith(" ")) value = value.slice(1);
        if (field === "event") name = value;
        else if (field === "data") lines.push(value);
    });
    // 끝에 빈 줄 없이 남은 이벤트는 SSE 규칙대로 버린다(완성되지 않은 이벤트)
    return { events, status, errorBody };
}

/** 이벤트 하나를 SSE 글로 쓴다 (collect.mjs가 저장할 때). */
export function formatSseEvent({ event, data, t }) {
    const head = Number.isFinite(t) ? `: qa-t ${Math.round(t)}\n` : "";
    return `${head}event: ${event}\ndata: ${typeof data === "string" ? data : JSON.stringify(data)}\n\n`;
}

/**
 * 저장된 응답 하나(.sse 글 또는 .json 객체)를 같은 모양으로 맞춘다.
 * 반환: { kind: "sse" | "done" | "http-error", events, done, error, status, errorBody }
 */
export function normalizeRecord(raw, extension) {
    if (extension === ".json") {
        const parsed = typeof raw === "string" ? JSON.parse(raw) : raw;
        if (Array.isArray(parsed.events)) {
            const events = parsed.events.map((item) => ({ event: item.event, data: item.data, t: item.t ?? null }));
            return fromEvents(events, parsed.status ?? 200, null);
        }
        const done = parsed.done && typeof parsed.done === "object" ? parsed.done : parsed;
        if (typeof done.answer !== "string") throw new Error("JSON 응답에 answer가 없습니다 (done 객체, {done}, {events} 중 하나여야 합니다).");
        return { kind: "done", events: [], done, error: null, status: parsed.status ?? 200, errorBody: null };
    }
    const { events, status, errorBody } = parseSse(raw);
    return fromEvents(events, status ?? (events.length ? 200 : null), errorBody);
}

function fromEvents(events, status, errorBody) {
    const last = events[events.length - 1];
    const done = last && last.event === "done" ? last.data : null;
    const error = last && last.event === "error" ? last.data : null;
    const kind = events.length ? "sse" : "http-error";
    return { kind, events, done, error, status, errorBody };
}

/**
 * orchestrator/agent.yaml의 fast_routes를 읽는다 (YAML 전체 해석기가 아니라 그 블록만).
 * 반환: { "safety-agent": ["치안", …], "accommodation-agent": [...] }
 */
export function readFastRoutes(yamlText) {
    const routes = {};
    let inside = false;
    for (const line of yamlText.split(/\r?\n/)) {
        if (/^fast_routes:\s*$/.test(line)) { inside = true; continue; }
        if (!inside) continue;
        if (/^\S/.test(line) && !line.startsWith("#")) break; // 다음 최상위 키
        const match = /^\s+([\w-]+):\s*\[(.*)\]\s*(#.*)?$/.exec(line);
        if (match) routes[match[1]] = match[2].split(",").map((word) => word.trim().replace(/^["']|["']$/g, "")).filter(Boolean);
    }
    return routes;
}

/** ai-server/geoagent/orchestrator.py의 pick_fast_agent와 같은 규칙. 한 에이전트 키워드에만 걸리면 그 이름, 아니면 null. */
export function pickFastAgent(question, routes) {
    const text = String(question).toLowerCase();
    const hits = Object.entries(routes).filter(([, words]) => words.some((word) => text.includes(word))).map(([agent]) => agent);
    return hits.length === 1 ? hits[0] : null;
}

/** 스트림에서 실제 경로를 읽는다. 빠른 경로는 첫 agent_start의 id가 "fast-"로 시작한다 (agent-stream-api.md 4장). */
export function observedRoute(events) {
    const starts = events.filter((item) => item.event === "agent_start");
    const ends = events.filter((item) => item.event === "agent_end");
    const agents = [...new Set(starts.map((item) => item.data.agent))];
    const first = starts[0];
    if (first && String(first.data.id || "").startsWith("fast-")) {
        const end = ends.find((item) => item.data.id === first.data.id);
        // 빠른 경로 에이전트가 답을 내기 전에 실패하면 오케스트레이터로 넘어간다
        if (end && end.data.ok === false) return { path: "fast-then-orchestrator", agents, fastAgent: first.data.agent };
        return { path: "fast", agents: [first.data.agent], fastAgent: first.data.agent };
    }
    return { path: "orchestrator", agents, fastAgent: null };
}

/** 작은 쿠키 저장소 (collect.mjs용). Set-Cookie 여러 개를 받아 "이름=값; 이름=값" 헤더를 만든다. */
export class CookieJar {
    constructor() { this.cookies = new Map(); }
    store(setCookieHeaders) {
        for (const header of setCookieHeaders || []) {
            const pair = String(header).split(";")[0];
            const index = pair.indexOf("=");
            if (index <= 0) continue;
            const name = pair.slice(0, index).trim();
            const value = pair.slice(index + 1).trim();
            const expired = /max-age=0\b/i.test(header) || /expires=Thu, 01[ -]Jan[ -]1970/i.test(header);
            if (value === "" || expired) this.cookies.delete(name);
            else this.cookies.set(name, value);
        }
    }
    header() {
        return [...this.cookies].map(([name, value]) => `${name}=${value}`).join("; ");
    }
}

/** 로그인 폼의 hidden input(_csrf) 값. */
export function csrfFromForm(html) {
    const match = /name="_csrf"[^>]*value="([^"]+)"/.exec(html) || /value="([^"]+)"[^>]*name="_csrf"/.exec(html);
    return match ? match[1] : null;
}

/** 지도 화면의 meta(_csrf, _csrf_header). */
export function csrfFromMeta(html) {
    const token = /<meta name="_csrf" content="([^"]+)"/.exec(html);
    const header = /<meta name="_csrf_header" content="([^"]+)"/.exec(html);
    return token && header ? { header: header[1], token: token[1] } : null;
}

/** "--name value", "--flag" 모양의 명령줄 인자를 읽는다. */
export function parseArgs(argv, flags = []) {
    const options = {};
    for (let index = 0; index < argv.length; index += 1) {
        const arg = argv[index];
        if (!arg.startsWith("--")) throw new Error(`알 수 없는 인자: ${arg}`);
        const name = arg.slice(2);
        if (flags.includes(name)) options[name] = true;
        else {
            if (index + 1 >= argv.length) throw new Error(`--${name}에 값이 필요합니다.`);
            options[name] = argv[index + 1];
            index += 1;
        }
    }
    return options;
}
