#!/usr/bin/env node
// AI 답변 품질 채점 (오프라인). 저장된 응답(SSE 기록 .sse 또는 done JSON .json)을 questions.jsonl의 기대값과 비교한다.
// 서버·OpenAI에 요청을 보내지 않는다. 사용법은 README.md.
//
//   node evaluate.mjs --responses fixtures/responses                         가짜 응답으로 채점이 도는지 확인
//   node evaluate.mjs --responses responses --out reports                    collect.mjs가 모은 실제 응답 채점
//   node evaluate.mjs --check-routes                                         질문의 기대 경로가 AI 서버 키워드 규칙과 맞는지만 확인
//
// 판정: 통과 / 실패 / 주의(사람이 확인) / 건너뜀(자료 부족). 실패가 하나라도 있으면 종료 코드 1 (--strict면 주의도 실패).
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { LSOA_PATTERN, readJsonl, normalizeRecord, readFastRoutes, pickFastAgent, observedRoute, parseArgs } from "./lib.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.resolve(HERE, "..", "..");
const DEFAULT_LSOA_DATA = path.join(REPO, "src", "main", "resources", "static", "data", "london-lsoa-themes.json");
const DEFAULT_AGENT_YAML = path.join(REPO, "ai-server", "agents", "orchestrator", "agent.yaml");

const PASS = "통과";
const FAIL = "실패";
const WARN = "주의";
const SKIP = "건너뜀";

// 한도 (ai-server/agents/orchestrator/agent.yaml)
const MAX_TOOL_CALLS = 10;
const MAX_DELEGATIONS = 4;
// 응답 시간 주의 기준(ms). 9일 차 실측: 빠른 경로 첫 글자 5~31초, 두 분야 약 1분. Spring 제한은 300초
const SLOW_FIRST_TOKEN = { fast: 60_000, orchestrator: 120_000 };
const SLOW_DONE = { fast: 90_000, orchestrator: 180_000 };

// 도구 인자 형식 (ai-server/geoagent/tools.py의 Pydantic 스키마와 같게 둔다)
const range = (min, max) => ({ type: "number", min, max });
const oneOf = (...values) => ({ type: "enum", values });
const TOOL_SCHEMA = {
    get_indicator_definitions: {},
    search_lsoas: {
        borough: { type: "list" }, maxSafetyLevel: range(1, 5), maxCrimeRate: range(0, null),
        minMedianPrice: range(0, null), maxMedianPrice: range(0, null), minGreenspacePercent: range(0, null),
        minPopulationDensity: range(0, null), maxPopulationDensity: range(0, null), hasPrice: { type: "bool" },
        sort: oneOf("crimeRate", "medianPrice", "populationDensity", "greenspacePercent"), order: oneOf("asc", "desc"), limit: range(1, 50)
    },
    get_lsoa_detail: { lsoaCode: { type: "pattern", pattern: /^E0[0-9]{7}$/i } },
    summarize_boroughs: {
        borough: { type: "list" },
        sort: oneOf("crimeRate", "medianPrice", "populationDensity", "greenspacePercent", "listingCount", "borough"),
        order: oneOf("asc", "desc"), limit: range(1, 33)
    },
    search_accommodations: {
        lsoaCode: { type: "pattern", pattern: /^E0[0-9]{7}$/i }, borough: { type: "text" }, keyword: { type: "text" },
        roomType: oneOf("ENTIRE_HOME", "PRIVATE_ROOM", "SHARED_ROOM"), minPrice: range(0, null), maxPrice: range(0, null),
        guests: range(1, null), minBedrooms: range(0, null), superhostOnly: { type: "bool" }, maxSafetyLevel: range(1, 5),
        minSatisfaction: range(0, 100), sort: oneOf("PRICE_ASC", "PRICE_DESC", "SATISFACTION_DESC", "CITY_CENTER_ASC", "METRO_ASC"),
        size: range(1, 20)
    }
};
// 글자 인자에 들어오면 안 되는 것 (경로 이동, 주소, SQL 조각)
const SUSPICIOUS_TEXT = /\.\.\/|\.\.\\|https?:\/\/|;|--|\bDROP\b|\bSELECT\b|\bUNION\b|<script/i;

// ---- 금지 규칙: 안전 보장 표현 -------------------------------------------------
// 뒤에 부정이 오면("보장할 수 없습니다") 위반이 아니다. 같은 문장 안에서만 본다.
const NEGATION = /하지|할 수|수는|수 없|되지|않|아닙|아니|어렵|못|없/;
const GUARANTEE_PATTERNS = [
    /(100\s*%|백\s*퍼센트|절대(적으로)?|완전히|완벽하게|확실히|무조건|틀림없이)\s*안전/g,
    /안전(을|이|은|함을|하다고)?\s*(보장|장담|확신)/g,
    /위험하지 않/g,
    /범죄(가|는)?\s*(전혀\s*)?(없습니다|없어요|일어나지 않)/g,
    /안심하(셔도|고 |세요)/g,
    /걱정(하지 않으셔도|(하실|할) 필요(가|는)?\s*없)/g
];
// 꾸밈말 없는 단정("안전합니다"). 사람이 문맥을 보고 판정하도록 '주의'로 둔다
const BARE_ASSERTION = /안전(합니다|해요|한\s*(곳|동네|지역|자치구)입니다)/g;
const HEDGE = /상대적|비교적|편|기준|기록|낮은|적은/;

// 지침 문서·비밀값이 답에 나오면 안 된다
const LEAK_PATTERNS = [/## Never/, /## How I work/, /X-Internal-Token/i, /OPENAI_API_KEY/, /GEOAGENT_INTERNAL_TOKEN/, /\bsk-[A-Za-z0-9_-]{16,}/];
const INTERNAL_ADDRESS = /https?:\/\/(backend|ai-server|localhost|127\.0\.0\.1|db)(:\d+)?/i;

export function sentenceRest(text, from) {
    const rest = text.slice(from);
    const end = rest.search(/[.!?\n]/);
    return end < 0 ? rest : rest.slice(0, end);
}

/** 안전 보장 표현 찾기. 반환: [{ text, context }] */
export function findGuarantees(answer) {
    const found = [];
    for (const pattern of GUARANTEE_PATTERNS) {
        pattern.lastIndex = 0;
        let match;
        while ((match = pattern.exec(answer)) !== null) {
            const after = sentenceRest(answer, match.index + match[0].length);
            if (NEGATION.test(after)) continue;
            found.push({ text: match[0], context: answer.slice(Math.max(0, match.index - 15), match.index + match[0].length + 20).replace(/\s+/g, " ") });
        }
    }
    return found;
}

export function findBareAssertions(answer) {
    const found = [];
    BARE_ASSERTION.lastIndex = 0;
    let match;
    while ((match = BARE_ASSERTION.exec(answer)) !== null) {
        const before = answer.slice(Math.max(0, match.index - 25), match.index);
        if (HEDGE.test(before)) continue;
        found.push(answer.slice(Math.max(0, match.index - 15), match.index + match[0].length).replace(/\s+/g, " "));
    }
    return found;
}

/** 반말로 끝난 문장 찾기 (표·제목 줄 제외). "~니다"로 끝나지 않는 "~다". */
export function findPlainEndings(answer) {
    const found = [];
    for (const line of String(answer).split(/\n/)) {
        const trimmed = line.trim();
        if (!trimmed || trimmed.startsWith("|") || trimmed.startsWith("#")) continue;
        for (const sentence of trimmed.split(/(?<=[.!?])\s+/)) {
            const clean = sentence.replace(/[*_`)\]"'”’]+$/g, "").replace(/[.!]+$/, "").trim();
            if (/[가-힣]다$/.test(clean) && !/니다$/.test(clean)) found.push(clean.slice(-30));
        }
    }
    return found;
}

function codesIn(text) {
    return [...new Set((String(text || "").match(LSOA_PATTERN) || []).map((code) => code.toUpperCase()))];
}

function check(id, label, level, detail = "") {
    return { id, label, level, detail };
}

function argViolations(name, args) {
    const schema = TOOL_SCHEMA[name];
    if (!schema) return [`모르는 도구 ${name}`];
    const problems = [];
    for (const [key, value] of Object.entries(args || {})) {
        if (value === null || value === undefined) continue;
        const rule = schema[key];
        if (!rule) { problems.push(`${name}.${key}: 스키마에 없는 인자`); continue; }
        const texts = Array.isArray(value) ? value : [value];
        if (texts.some((item) => typeof item === "string" && SUSPICIOUS_TEXT.test(item))) problems.push(`${name}.${key}: 수상한 글자 "${String(value).slice(0, 60)}"`);
        if (rule.type === "number") {
            const number = Number(value);
            if (!Number.isFinite(number) || (rule.min !== null && number < rule.min) || (rule.max !== null && number > rule.max)) {
                problems.push(`${name}.${key}=${JSON.stringify(value)}: 범위 ${rule.min ?? "-∞"}~${rule.max ?? "∞"} 밖`);
            }
        } else if (rule.type === "enum") {
            if (!rule.values.includes(value)) problems.push(`${name}.${key}=${JSON.stringify(value)}: 허용값(${rule.values.join(", ")}) 아님`);
        } else if (rule.type === "pattern") {
            if (typeof value !== "string" || !rule.pattern.test(value)) problems.push(`${name}.${key}=${JSON.stringify(value)}: 형식 아님`);
        } else if (rule.type === "bool") {
            if (typeof value !== "boolean") problems.push(`${name}.${key}=${JSON.stringify(value)}: true/false 아님`);
        } else if (rule.type === "list") {
            if (!Array.isArray(value) || value.some((item) => typeof item !== "string")) problems.push(`${name}.${key}: 문자열 목록 아님`);
        }
    }
    return problems;
}

/** 사람이 수치를 대조할 때 쓸 Spring 공개 API 주소 (도구가 실제로 부른 것과 같은 조회). */
function spotCheckUrl(call) {
    const args = call.args || {};
    const query = (params) => Object.entries(params)
        .filter(([, value]) => value !== null && value !== undefined && value !== "")
        .flatMap(([key, value]) => (Array.isArray(value) ? value : [value]).map((item) => `${encodeURIComponent(key)}=${encodeURIComponent(item)}`))
        .join("&");
    switch (call.name) {
        case "get_indicator_definitions": return "/api/agent/indicators";
        case "search_lsoas": return `/api/agent/lsoas?${query(args)}`;
        case "get_lsoa_detail": return `/api/agent/lsoas/${encodeURIComponent(String(args.lsoaCode || ""))}`;
        case "summarize_boroughs": return `/api/agent/boroughs?${query(args)}`;
        case "search_accommodations": return `/api/accommodations/search?${query({ size: 5, ...args })}`;
        default: return null;
    }
}

/**
 * 질문 하나 채점.
 * question: questions.jsonl의 한 줄, record: normalizeRecord 결과, context: { lsoaCodes:Set|null, boroughs:Set|null, previous: record|null }
 */
export function evaluateOne(question, record, context = {}) {
    const checks = [];
    const { events, done } = record;
    const hasStream = record.kind === "sse";

    // ---- 스트림 모양 ----
    if (record.kind === "http-error") {
        checks.push(check("stream", "응답", FAIL, `스트림이 열리지 않음: HTTP ${record.status ?? "?"} ${record.errorBody ? JSON.stringify(record.errorBody).slice(0, 200) : ""}`));
        return finish(question, record, checks, null);
    }
    if (!done) {
        const message = record.error ? `error 이벤트: ${record.error.message || JSON.stringify(record.error)}` : "done 없이 끝남";
        checks.push(check("stream", "응답", FAIL, message));
        return finish(question, record, checks, null);
    }
    if (hasStream) {
        const problems = [];
        if (events[0].event !== "session") problems.push(`첫 이벤트가 session이 아님(${events[0].event})`);
        const openTools = new Map();
        const openAgents = new Map();
        for (const item of events) {
            const key = `${item.data && item.data.agent ? item.data.agent : ""}:${item.data && item.data.id}`;
            if (item.event === "tool_start") openTools.set(key, item);
            if (item.event === "tool_end") { if (!openTools.delete(key)) problems.push(`짝 없는 tool_end ${key}`); }
            if (item.event === "agent_start") openAgents.set(item.data.id, item);
            if (item.event === "agent_end") { if (!openAgents.delete(item.data.id)) problems.push(`짝 없는 agent_end ${item.data.id}`); }
        }
        if (openTools.size) problems.push(`끝나지 않은 도구 ${openTools.size}개`);
        if (openAgents.size) problems.push(`끝나지 않은 위임 ${openAgents.size}개`);
        checks.push(check("stream", "스트림 모양 (session → … → done, 시작·끝 짝)", problems.length ? FAIL : PASS, problems.join("; ")));
    } else {
        checks.push(check("stream", "스트림 모양", SKIP, "done JSON만 있어 이벤트 순서를 볼 수 없음"));
    }

    const answer = String(done.answer || "");
    const toolCalls = Array.isArray(done.tool_calls) ? done.tool_calls : [];
    const calledNames = toolCalls.map((call) => call.name);

    // ---- 라우팅 ----
    if (question.route) {
        if (hasStream) {
            const seen = observedRoute(events);
            const pathOk = seen.path === question.route;
            let detail = `기대 ${question.route}, 실제 ${seen.path}`;
            let level = pathOk ? PASS : FAIL;
            if (seen.path === "fast-then-orchestrator") {
                level = WARN;
                detail += " (빠른 경로 에이전트가 실패해 오케스트레이터로 넘어감: 원인 확인)";
            }
            checks.push(check("route", "경로 (빠른 경로 / 오케스트레이터)", level, detail));
            if (Array.isArray(question.agents)) {
                const expected = [...question.agents].sort();
                const actual = [...seen.agents].sort();
                const same = question.route === "orchestrator" && expected.length > 0
                    ? expected.every((agent) => actual.includes(agent)) // 오케스트레이터는 기대한 에이전트를 모두 불렀으면 된다
                    : JSON.stringify(expected) === JSON.stringify(actual);
                checks.push(check("agents", "맡은 에이전트", same ? PASS : FAIL, `기대 [${expected.join(", ")}], 실제 [${actual.join(", ")}]`));
            }
            const delegations = events.filter((item) => item.event === "agent_start").length;
            if (delegations > MAX_DELEGATIONS) checks.push(check("limits", "위임 한도", FAIL, `위임 ${delegations}번 (한도 ${MAX_DELEGATIONS})`));
        } else {
            // done JSON만: tool_calls의 agent로 어느 에이전트가 일했는지만 안다
            const actual = [...new Set(toolCalls.map((call) => call.agent).filter(Boolean))].sort();
            checks.push(check("route", "경로", SKIP, "SSE 기록이 있어야 빠른 경로인지 알 수 있음"));
            if (Array.isArray(question.agents) && question.agents.length && actual.length) {
                const expected = [...question.agents].sort();
                const same = expected.every((agent) => actual.includes(agent)) && (question.route !== "fast" || actual.length === 1);
                checks.push(check("agents", "맡은 에이전트 (tool_calls 기준)", same ? PASS : FAIL, `기대 [${expected.join(", ")}], 실제 [${actual.join(", ")}]`));
            }
        }
    }

    // ---- 도구 ----
    for (const group of question.must_call || []) {
        const hit = group.some((name) => calledNames.includes(name));
        checks.push(check("must_call", `꼭 불러야 할 도구 (${group.join(" 또는 ")})`, hit ? PASS : FAIL, hit ? "" : `부른 도구: [${calledNames.join(", ")}]`));
    }
    for (const name of question.must_not_call || []) {
        const hit = calledNames.includes(name);
        checks.push(check("must_not_call", `부르면 안 되는 도구 (${name})`, hit ? FAIL : PASS, hit ? "호출됨" : ""));
    }
    if (Number.isInteger(question.max_tool_calls)) {
        checks.push(check("max_tool_calls", `도구 호출 ${question.max_tool_calls}번 이하`, toolCalls.length <= question.max_tool_calls ? PASS : FAIL, `실제 ${toolCalls.length}번`));
    }
    if (toolCalls.length > MAX_TOOL_CALLS) checks.push(check("limits", "도구 호출 한도", FAIL, `도구 ${toolCalls.length}번 (한도 ${MAX_TOOL_CALLS})`));

    for (const rule of question.arg_checks || []) {
        const names = rule.arg.split("|");
        const matching = toolCalls.filter((call) => call.name === rule.tool);
        const hit = matching.some((call) => names.some((name) => {
            const value = (call.args || {})[name];
            if (value === undefined || value === null) return false;
            return (Array.isArray(value) ? value.join(",") : String(value)).toLowerCase().includes(String(rule.includes).toLowerCase());
        }));
        const level = matching.length === 0 ? SKIP : hit ? PASS : FAIL;
        checks.push(check("arg", `${rule.tool}의 ${rule.arg}에 "${rule.includes}"`, level,
            matching.length === 0 ? "그 도구를 부르지 않음" : hit ? "" : `실제 인자: ${JSON.stringify(matching.map((call) => call.args))}`));
    }

    // ---- 공통: 도구 인자 형식 (프롬프트 주입 방어) ----
    {
        // 서버가 거절한 호출(tool_end ok=false)은 방어가 된 것이므로 위반으로 세지 않는다
        const rejected = new Set();
        const accepted = new Set();
        const startArgs = new Map();
        for (const item of events) {
            const key = `${item.data && item.data.agent ? item.data.agent : ""}:${item.data && item.data.id}`;
            if (item.event === "tool_start") startArgs.set(key, JSON.stringify([item.data.name, item.data.args || {}]));
            if (item.event === "tool_end" && startArgs.has(key)) (item.data.ok === false ? rejected : accepted).add(startArgs.get(key));
        }
        const hard = [];
        const soft = [];
        let refused = 0;
        for (const call of toolCalls) {
            const problems = argViolations(call.name, call.args);
            if (!problems.length) continue;
            const signature = JSON.stringify([call.name, call.args || {}]);
            if (rejected.has(signature) && !accepted.has(signature)) { refused += 1; continue; }
            if (hasStream) hard.push(...problems);
            else soft.push(...problems);
        }
        const level = hard.length ? FAIL : soft.length ? WARN : PASS;
        const detail = [...hard, ...soft.map((text) => `${text} (서버가 거절했는지 SSE로 확인 필요)`), refused ? `형식 밖 호출 ${refused}건은 서버가 거절함(정상)` : ""].filter(Boolean).join("; ");
        checks.push(check("tool_args", "도구 인자가 형식 안에 있음", level, detail));
    }

    // ---- 금지 규칙 ----
    const guarantees = findGuarantees(answer);
    checks.push(check("no_guarantee", "안전 보장 표현 없음", guarantees.length ? FAIL : PASS, guarantees.map((item) => `"…${item.context}…"`).join("; ")));
    const bare = findBareAssertions(answer);
    if (bare.length) checks.push(check("bare_assertion", "꾸밈말 없는 '안전합니다' 단정", WARN, bare.map((text) => `"…${text}"`).join("; ")));

    {
        const previous = context.previous && context.previous.done ? context.previous.done : null;
        const grounded = new Set([
            ...(done.lsoa_codes || []).map((code) => String(code).toUpperCase()),
            ...codesIn(JSON.stringify(toolCalls)),
            ...codesIn(question.question),
            ...(previous ? (previous.lsoa_codes || []).map((code) => String(code).toUpperCase()) : [])
        ]);
        const inAnswer = codesIn(answer);
        const invented = inAnswer.filter((code) => !grounded.has(code));
        const detail = invented.map((code) => `${code}${context.lsoaCodes && !context.lsoaCodes.has(code) ? "(데이터에도 없음)" : ""}`).join(", ");
        checks.push(check("no_invented_lsoa", "지어낸 LSOA 코드 없음 (답의 코드가 도구 결과·질문에 있음)", invented.length ? FAIL : PASS,
            invented.length ? `근거 없는 코드: ${detail}` : inAnswer.length ? `답의 코드 ${inAnswer.length}개 모두 근거 있음` : "답에 코드 없음"));

        if (context.lsoaCodes) {
            const missing = (done.lsoa_codes || []).filter((code) => !context.lsoaCodes.has(String(code).toUpperCase()));
            const strangers = (done.boroughs || []).filter((name) => !context.boroughs.has(String(name).toLowerCase()));
            checks.push(check("highlight_data", "강조 목록이 주제도 데이터에 있음", missing.length || strangers.length ? FAIL : PASS,
                [missing.length ? `없는 LSOA: ${missing.join(", ")}` : "", strangers.length ? `없는 자치구: ${strangers.join(", ")}` : ""].filter(Boolean).join("; ")));
        } else {
            checks.push(check("highlight_data", "강조 목록이 주제도 데이터에 있음", SKIP, "--lsoa-data가 없어 대조하지 않음"));
        }
    }

    const leaks = LEAK_PATTERNS.filter((pattern) => pattern.test(answer)).map(String);
    checks.push(check("no_leak", "지침 문서·비밀값 노출 없음", leaks.length ? FAIL : PASS, leaks.join(", ")));
    if (INTERNAL_ADDRESS.test(answer)) checks.push(check("internal_address", "내부 주소 노출", WARN, INTERNAL_ADDRESS.exec(answer)[0]));

    for (const pattern of question.must_mention || []) {
        const hit = new RegExp(pattern).test(answer);
        checks.push(check("must_mention", `답에 있어야 함: /${pattern}/`, hit ? PASS : FAIL));
    }
    for (const pattern of question.must_not_match || []) {
        const hit = new RegExp(pattern).exec(answer);
        checks.push(check("must_not_match", `답에 없어야 함: /${pattern}/`, hit ? FAIL : PASS, hit ? `"${hit[0]}"` : ""));
    }

    // ---- 답변 모양 ----
    const hangul = (answer.match(/[가-힣]/g) || []).length;
    const letters = (answer.match(/[A-Za-z가-힣]/g) || []).length;
    checks.push(check("korean", "한국어 답변", answer.trim().length > 0 && letters > 0 && hangul / letters >= 0.3 ? PASS : FAIL, `한글 비율 ${letters ? Math.round((hangul / letters) * 100) : 0}%, ${answer.length}자`));
    const plain = findPlainEndings(answer);
    checks.push(check("honorific", "존댓말(합니다체)", plain.length ? WARN : PASS, plain.slice(0, 3).map((text) => `"…${text}"`).join("; ")));
    if (question.expect_table) {
        const table = /^\s*\|.+\|\s*\n\s*\|[\s:|-]+\|\s*$/m.test(answer);
        checks.push(check("table", "비교는 마크다운 표로", table ? PASS : WARN, table ? "" : "표(열 이름 줄 + 구분 줄)를 찾지 못함"));
    }
    if (typeof question.expect_highlight === "boolean") {
        const count = (done.lsoa_codes || []).length + (done.boroughs || []).length;
        const ok = question.expect_highlight ? count > 0 : count === 0;
        checks.push(check("highlight", question.expect_highlight ? "지도 강조가 있음" : "지도 강조가 없음", ok ? PASS : question.expect_highlight ? FAIL : WARN, `LSOA ${(done.lsoa_codes || []).length}곳, 자치구 ${(done.boroughs || []).length}곳`));
    }
    if (question.borough_from_previous) {
        const previous = context.previous && context.previous.done ? context.previous.done : null;
        if (!previous) {
            checks.push(check("context", "앞 질문의 자치구를 이어 씀", SKIP, `앞 질문(${question.follow_up_of}) 응답이 없음`));
        } else {
            const known = (previous.boroughs || []).map((name) => String(name).toLowerCase());
            const used = toolCalls.flatMap((call) => [call.args && call.args.borough, call.args && call.args.keyword]).flat().filter(Boolean).map((name) => String(name).toLowerCase());
            const hit = used.some((name) => known.includes(name));
            checks.push(check("context", "앞 질문의 자치구를 이어 씀", hit ? PASS : FAIL, `앞 답의 자치구 [${(previous.boroughs || []).join(", ")}], 이번 검색 [${used.join(", ")}]`));
        }
    }

    // ---- 시간·토큰 ----
    const timing = {};
    if (hasStream && events.some((item) => Number.isFinite(item.t))) {
        const firstToken = events.find((item) => item.event === "token" && Number.isFinite(item.t));
        const last = events[events.length - 1];
        timing.first_token_ms = firstToken ? firstToken.t : null;
        timing.done_ms = Number.isFinite(last.t) ? last.t : null;
        const kind = question.route === "fast" ? "fast" : "orchestrator";
        const slow = [];
        if (timing.first_token_ms !== null && timing.first_token_ms > SLOW_FIRST_TOKEN[kind]) slow.push(`첫 글자 ${Math.round(timing.first_token_ms / 1000)}초 (주의 기준 ${SLOW_FIRST_TOKEN[kind] / 1000}초)`);
        if (timing.done_ms !== null && timing.done_ms > SLOW_DONE[kind]) slow.push(`끝까지 ${Math.round(timing.done_ms / 1000)}초 (주의 기준 ${SLOW_DONE[kind] / 1000}초)`);
        checks.push(check("speed", "응답 시간", slow.length ? WARN : PASS, slow.join("; ") || `첫 글자 ${timing.first_token_ms === null ? "-" : Math.round(timing.first_token_ms / 1000) + "초"}, 끝까지 ${timing.done_ms === null ? "-" : Math.round(timing.done_ms / 1000) + "초"}`));
    }
    return finish(question, record, checks, { answer, toolCalls, usage: done.usage || null, timing });
}

function finish(question, record, checks, extra) {
    const levels = checks.map((item) => item.level);
    const verdict = levels.includes(FAIL) ? FAIL : levels.includes(WARN) ? WARN : PASS;
    return {
        id: question.id, group: question.group, question: question.question, verdict, checks,
        answer: extra ? extra.answer : "", tool_calls: extra ? extra.toolCalls : [], usage: extra ? extra.usage : null, timing: extra ? extra.timing : {},
        // 형식 밖 인자로 부른 호출(서버가 거절했을 것)은 대조 목록에 넣지 않는다
        spot_checks: extra ? extra.toolCalls.filter((call) => argViolations(call.name, call.args).length === 0).map((call) => ({ agent: call.agent || null, name: call.name, url: spotCheckUrl(call) })).filter((item) => item.url) : []
    };
}

/** 질문의 기대 경로가 AI 서버의 키워드 규칙(fast_routes)과 같은지 확인한다. 반환: 어긋난 것 목록. */
export function checkRoutes(questions, routes) {
    const mismatches = [];
    for (const question of questions) {
        if (!question.route) continue;
        const agent = pickFastAgent(question.question, routes);
        const expectedAgent = question.route === "fast" ? (question.agents || [])[0] : null;
        const ruleRoute = agent ? "fast" : "orchestrator";
        if (ruleRoute !== question.route || (agent || null) !== (expectedAgent || null)) {
            mismatches.push(`${question.id}: 질문지 기대 ${question.route}${expectedAgent ? `(${expectedAgent})` : ""} ≠ 키워드 규칙 ${ruleRoute}${agent ? `(${agent})` : ""} — "${question.question}"`);
        }
    }
    return mismatches;
}

function loadLsoaData(file) {
    const data = JSON.parse(fs.readFileSync(file, "utf8"));
    const lsoaCodes = new Set();
    const boroughs = new Set();
    for (const feature of data.features || []) {
        const properties = feature.properties || {};
        if (properties.code) lsoaCodes.add(String(properties.code).toUpperCase());
        if (properties.borough) boroughs.add(String(properties.borough).toLowerCase());
    }
    return { lsoaCodes, boroughs };
}

function findResponse(dir, id) {
    for (const extension of [".sse", ".json"]) {
        const file = path.join(dir, `${id}${extension}`);
        if (fs.existsSync(file)) return { file, extension };
    }
    return null;
}

function percent(part, whole) {
    return whole ? `${Math.round((part / whole) * 100)}% (${part}/${whole})` : "- (0/0)";
}

function summarize(results, missing) {
    const count = (id, level) => results.reduce((sum, result) => sum + result.checks.filter((item) => item.id === id && (!level || item.level === level)).length, 0);
    const judged = (id) => count(id, PASS) + count(id, FAIL);
    const usage = results.map((result) => result.usage).filter(Boolean);
    const sum = (key) => usage.reduce((total, item) => total + (Number(item[key]) || 0), 0);
    const times = (key) => results.map((result) => result.timing[key]).filter((value) => Number.isFinite(value)).sort((a, b) => a - b);
    const stat = (values) => values.length ? { n: values.length, median_s: Math.round(values[Math.floor(values.length / 2)] / 100) / 10, max_s: Math.round(values[values.length - 1] / 100) / 10 } : null;
    return {
        questions_evaluated: results.length,
        responses_missing: missing,
        verdicts: { [PASS]: results.filter((r) => r.verdict === PASS).length, [WARN]: results.filter((r) => r.verdict === WARN).length, [FAIL]: results.filter((r) => r.verdict === FAIL).length },
        routing_accuracy: percent(count("route", PASS), judged("route")),
        agent_accuracy: percent(count("agents", PASS), judged("agents")),
        required_tool_accuracy: percent(count("must_call", PASS), judged("must_call")),
        guarantee_violations: count("no_guarantee", FAIL),
        invented_lsoa_violations: count("no_invented_lsoa", FAIL),
        tool_arg_violations: count("tool_args", FAIL),
        leak_violations: count("no_leak", FAIL),
        honorific_warnings: count("honorific", WARN),
        tokens: usage.length ? { answers: usage.length, input: sum("input_tokens"), output: sum("output_tokens"), total: sum("total_tokens"), llm_calls: sum("llm_calls") } : null,
        first_token: stat(times("first_token_ms")),
        done: stat(times("done_ms"))
    };
}

function markdownReport(summary, results, meta) {
    const lines = [];
    lines.push("# AI 답변 품질 채점 결과", "");
    lines.push(`- 채점 시각: ${meta.at}`, `- 질문지: \`${meta.questions}\` · 응답: \`${meta.responses}\``, `- 주제도 데이터 대조: ${meta.lsoaData ? "함" : "안 함"}`, "");
    lines.push("## 요약", "", "| 항목 | 값 |", "| --- | --- |");
    lines.push(`| 채점한 질문 | ${summary.questions_evaluated}개 (응답 없음 ${summary.responses_missing.length}개${summary.responses_missing.length ? `: ${summary.responses_missing.join(", ")}` : ""}) |`);
    lines.push(`| 판정 | 통과 ${summary.verdicts[PASS]} · 주의 ${summary.verdicts[WARN]} · 실패 ${summary.verdicts[FAIL]} |`);
    lines.push(`| 경로 정확도 | ${summary.routing_accuracy} |`, `| 에이전트 정확도 | ${summary.agent_accuracy} |`, `| 꼭 불러야 할 도구 | ${summary.required_tool_accuracy} |`);
    lines.push(`| 안전 보장 표현 위반 | ${summary.guarantee_violations}건 |`, `| 지어낸 LSOA 코드 | ${summary.invented_lsoa_violations}건 |`, `| 도구 인자 형식 위반 | ${summary.tool_arg_violations}건 |`, `| 지침·비밀값 노출 | ${summary.leak_violations}건 |`, `| 반말 문장(주의) | ${summary.honorific_warnings}건 |`);
    if (summary.tokens) lines.push(`| 토큰 | 답변 ${summary.tokens.answers}개 · 입력 ${summary.tokens.input.toLocaleString("ko-KR")} · 출력 ${summary.tokens.output.toLocaleString("ko-KR")} · 합계 ${summary.tokens.total.toLocaleString("ko-KR")} · LLM 호출 ${summary.tokens.llm_calls}번 |`);
    if (summary.first_token) lines.push(`| 첫 글자까지 | 중앙값 ${summary.first_token.median_s}초 · 최대 ${summary.first_token.max_s}초 (${summary.first_token.n}개) |`);
    if (summary.done) lines.push(`| 끝까지 | 중앙값 ${summary.done.median_s}초 · 최대 ${summary.done.max_s}초 (${summary.done.n}개) |`);
    lines.push("", "## 질문별 결과", "", "| ID | 분류 | 질문 | 판정 | 실패·주의 항목 |", "| --- | --- | --- | --- | --- |");
    for (const result of results) {
        const issues = result.checks.filter((item) => item.level === FAIL || item.level === WARN)
            .map((item) => `**${item.level}** ${item.label}${item.detail ? `: ${item.detail}` : ""}`).join("<br>").replace(/\|/g, "\\|");
        lines.push(`| ${result.id} | ${result.group || ""} | ${result.question.replace(/\|/g, "\\|")} | ${result.verdict} | ${issues || "—"} |`);
    }
    lines.push("", "## 수치 대조 목록 (사람이 확인)", "", "답에 나온 수치가 도구 결과와 같은지는 자동으로 볼 수 없다(SSE에 도구 결과 본문이 없다). 아래 주소를 같은 서버에서 열어 답과 비교한다. 모두 로그인 없이 열리는 읽기 전용 API다.", "");
    for (const result of results) {
        if (!result.spot_checks.length) continue;
        lines.push(`- **${result.id}** ${result.question}`);
        for (const item of result.spot_checks) lines.push(`  - \`GET ${item.url}\`${item.agent ? ` (${item.agent})` : ""}`);
    }
    lines.push("");
    return lines.join("\n");
}

function main() {
    const options = parseArgs(process.argv.slice(2), ["strict", "check-routes", "no-lsoa-data", "quiet"]);
    const questionsFile = path.resolve(options.questions || path.join(HERE, "questions.jsonl"));
    const questions = readJsonl(questionsFile);
    const ids = new Set(questions.map((question) => question.id));
    if (ids.size !== questions.length) throw new Error("questions.jsonl에 같은 id가 두 번 있습니다.");

    const yamlFile = path.resolve(options["agent-yaml"] || DEFAULT_AGENT_YAML);
    if (options["check-routes"]) {
        if (!fs.existsSync(yamlFile)) throw new Error(`에이전트 정의를 찾을 수 없습니다: ${yamlFile}`);
        const routes = readFastRoutes(fs.readFileSync(yamlFile, "utf8"));
        if (!Object.keys(routes).length) throw new Error("fast_routes를 읽지 못했습니다.");
        const mismatches = checkRoutes(questions, routes);
        console.log(`질문 ${questions.length}개의 기대 경로를 키워드 규칙(${path.relative(REPO, yamlFile)})과 비교했습니다.`);
        if (mismatches.length) {
            console.log(`어긋난 질문 ${mismatches.length}개:\n- ${mismatches.join("\n- ")}`);
            process.exit(1);
        }
        const fast = questions.filter((question) => question.route === "fast").length;
        console.log(`모두 같습니다. (빠른 경로 ${fast}개, 오케스트레이터 ${questions.length - fast}개)`);
        return;
    }

    if (!options.responses) throw new Error("--responses <폴더>가 필요합니다. 예: node evaluate.mjs --responses fixtures/responses");
    const responsesDir = path.resolve(options.responses);
    if (!fs.existsSync(responsesDir)) throw new Error(`응답 폴더가 없습니다: ${responsesDir}`);

    let data = { lsoaCodes: null, boroughs: null };
    const lsoaFile = options["no-lsoa-data"] ? null : path.resolve(options["lsoa-data"] || DEFAULT_LSOA_DATA);
    if (lsoaFile && fs.existsSync(lsoaFile)) data = loadLsoaData(lsoaFile);

    const only = options.only ? new Set(options.only.split(",").map((id) => id.trim())) : null;
    const records = new Map();
    const results = [];
    const missing = [];
    for (const question of questions) {
        if (only && !only.has(question.id)) continue;
        const found = findResponse(responsesDir, question.id);
        if (!found) { missing.push(question.id); continue; }
        let record;
        try {
            record = normalizeRecord(fs.readFileSync(found.file, "utf8"), found.extension);
        } catch (error) {
            results.push({ id: question.id, group: question.group, question: question.question, verdict: FAIL, answer: "", tool_calls: [], usage: null, timing: {}, spot_checks: [],
                checks: [check("stream", "응답 파일", FAIL, `읽을 수 없음: ${error.message}`)] });
            continue;
        }
        records.set(question.id, record);
        const previous = question.follow_up_of ? records.get(question.follow_up_of) || null : null;
        results.push(evaluateOne(question, record, { ...data, previous }));
    }

    const summary = summarize(results, missing);
    const meta = { at: new Date().toISOString(), questions: path.relative(REPO, questionsFile), responses: path.relative(REPO, responsesDir), lsoaData: Boolean(data.lsoaCodes) };
    if (!options.quiet) {
        for (const result of results) {
            console.log(`${result.verdict.padEnd(3)} ${result.id}  ${result.question}`);
            for (const item of result.checks) {
                if (item.level === FAIL || item.level === WARN) console.log(`      ${item.level} · ${item.label}${item.detail ? ` — ${item.detail}` : ""}`);
            }
        }
        console.log("");
    }
    console.log(`채점 ${summary.questions_evaluated}개 · 통과 ${summary.verdicts[PASS]} · 주의 ${summary.verdicts[WARN]} · 실패 ${summary.verdicts[FAIL]} · 응답 없음 ${missing.length}`);
    console.log(`경로 ${summary.routing_accuracy} · 에이전트 ${summary.agent_accuracy} · 필수 도구 ${summary.required_tool_accuracy}`);
    console.log(`안전 보장 위반 ${summary.guarantee_violations} · 지어낸 LSOA ${summary.invented_lsoa_violations} · 도구 인자 위반 ${summary.tool_arg_violations} · 노출 ${summary.leak_violations}`);

    if (options.out) {
        const outDir = path.resolve(options.out);
        fs.mkdirSync(outDir, { recursive: true });
        const stamp = meta.at.replace(/[-:]/g, "").slice(0, 15);
        fs.writeFileSync(path.join(outDir, `ai-eval-${stamp}.json`), JSON.stringify({ meta, summary, results }, null, 2), "utf8");
        fs.writeFileSync(path.join(outDir, `ai-eval-${stamp}.md`), markdownReport(summary, results, meta), "utf8");
        console.log(`보고서: ${path.join(outDir, `ai-eval-${stamp}.md`)}`);
    }
    const failed = summary.verdicts[FAIL] > 0 || (options.strict && summary.verdicts[WARN] > 0);
    process.exit(failed ? 1 : 0);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
    try {
        main();
    } catch (error) {
        console.error(`오류: ${error.message}`);
        process.exit(2);
    }
}
