#!/usr/bin/env node
// 평가 질문을 실제 서버에 보내 응답(SSE)을 저장한다. **실제 OpenAI 비용이 든다.** 2026-12-09 기준 작성만 했고 실행하지 않았다.
// 화면과 같은 길로 보낸다: 로그인 → /map의 CSRF → POST /api/agent/chat/stream (Spring 중계).
//
//   node collect.mjs --dry-run                                   보낼 질문·순서·예상 시간만 출력 (요청 없음)
//   node collect.mjs --out responses --limit 3                   앞의 3개만 (처음에는 이것부터)
//   node collect.mjs --out responses --only Q15,Q16              고른 질문만
//   node collect.mjs --out responses                             전체 30개 (약 15~25분)
//
// 환경변수: BASE_URL, QA_LOGIN_ID, QA_PASSWORD  (QA 전용 계정. 하루 한도 100개에서 질문 수만큼 빠진다)
// 선택 인자: --delay <초> 질문 사이 쉬는 시간(기본 8초, 분당 10번 한도 때문), --timeout <초> 질문 하나 제한(기본 320초),
//            --keep 받은 대화를 지우지 않음(기본은 끝난 뒤 이번에 만든 대화를 지운다), --force 이미 있는 응답도 다시 받음
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { readJsonl, parseSse, formatSseEvent, CookieJar, csrfFromForm, csrfFromMeta, parseArgs } from "./lib.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function setCookies(response) {
    return typeof response.headers.getSetCookie === "function" ? response.headers.getSetCookie() : [];
}

/** 쿠키를 붙여 요청하고 받은 쿠키를 저장한다. 넘어가기(redirect)는 직접 따라가며 쿠키를 챙긴다. */
async function request(jar, baseUrl, pathOrUrl, init = {}, hops = 0) {
    const url = pathOrUrl.startsWith("http") ? pathOrUrl : `${baseUrl}${pathOrUrl}`;
    const headers = { "User-Agent": "SafeStay-QA-collect/1.0", ...(init.headers || {}) };
    const cookie = jar.header();
    if (cookie) headers.Cookie = cookie;
    const response = await fetch(url, { ...init, headers, redirect: "manual" });
    jar.store(setCookies(response));
    if ([301, 302, 303].includes(response.status) && hops < 5) {
        const next = new URL(response.headers.get("location"), url).toString();
        await response.arrayBuffer();
        return request(jar, baseUrl, next, { method: "GET" }, hops + 1);
    }
    return response;
}

async function login(jar, baseUrl, id, password) {
    const loginPage = await request(jar, baseUrl, "/login");
    const formToken = csrfFromForm(await loginPage.text());
    if (!formToken) throw new Error("로그인 화면에서 CSRF 값을 찾지 못했습니다.");
    const body = new URLSearchParams({ username: id, password, _csrf: formToken });
    const landed = await request(jar, baseUrl, "/login", { method: "POST", headers: { "Content-Type": "application/x-www-form-urlencoded" }, body });
    const html = await landed.text();
    const meta = csrfFromMeta(html);
    if (landed.status !== 200 || !new URL(landed.url).pathname.startsWith("/map") || !meta) {
        throw new Error(`로그인에 실패했습니다 (HTTP ${landed.status}, ${new URL(landed.url).pathname}). QA_LOGIN_ID/QA_PASSWORD를 확인하세요.`);
    }
    return meta;
}

/** 질문 하나를 보내고 이벤트마다 도착 시각을 붙여 SSE 글로 돌려준다. */
async function ask(jar, baseUrl, csrf, question, sessionId, timeoutMs) {
    const started = Date.now();
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    const head = [`: qa-question-id ${question.id}`, `: qa-sent-at ${new Date(started).toISOString()}`];
    try {
        const response = await request(jar, baseUrl, "/api/agent/chat/stream", {
            method: "POST",
            headers: { "Content-Type": "application/json", Accept: "text/event-stream", [csrf.header]: csrf.token },
            body: JSON.stringify({ message: question.question, session_id: sessionId || undefined }),
            signal: controller.signal
        });
        head.push(`: qa-status ${response.status}`);
        if (!response.ok) {
            const text = await response.text();
            let body = text.slice(0, 500);
            try { body = JSON.stringify(JSON.parse(text)); } catch (ignored) { body = JSON.stringify(body); }
            const retryAfter = Number(response.headers.get("retry-after") || 0);
            return { text: `${head.join("\n")}\n: qa-body ${body}\n`, status: response.status, done: null, retryAfter };
        }
        // 조각으로 읽으면서 이벤트가 끝날 때(빈 줄)마다 도착 시각을 적는다
        const decoder = new TextDecoder("utf-8");
        let buffer = "";
        let output = "";
        let done = null;
        const drain = (final) => {
            for (;;) {
                const match = /\r?\n\r?\n/.exec(buffer);
                if (!match) break;
                const frame = buffer.slice(0, match.index + match[0].length);
                buffer = buffer.slice(match.index + match[0].length);
                for (const event of parseSse(frame).events) {
                    output += formatSseEvent({ ...event, t: Date.now() - started });
                    if (event.event === "done") done = event.data;
                }
            }
            if (final && buffer.trim()) output += `: qa-incomplete ${JSON.stringify(buffer.slice(0, 200))}\n`;
        };
        for await (const chunk of response.body) {
            buffer += decoder.decode(chunk, { stream: true });
            drain(false);
        }
        buffer += decoder.decode();
        drain(true);
        return { text: `${head.join("\n")}\n: qa-total-ms ${Date.now() - started}\n${output}`, status: 200, done, retryAfter: 0 };
    } catch (error) {
        const reason = error.name === "AbortError" ? `${Math.round(timeoutMs / 1000)}초 안에 끝나지 않아 끊음` : `연결 실패: ${error.message}`;
        return { text: `${head.join("\n")}\n: qa-client-error ${reason}\n`, status: 0, done: null, retryAfter: 0 };
    } finally {
        clearTimeout(timer);
    }
}

async function main() {
    const options = parseArgs(process.argv.slice(2), ["dry-run", "keep", "force"]);
    const questions = readJsonl(path.resolve(options.questions || path.join(HERE, "questions.jsonl")));
    const only = options.only ? new Set(options.only.split(",").map((id) => id.trim())) : null;
    let selected = questions.filter((question) => !only || only.has(question.id));
    // 이어 묻는 질문은 앞 질문이 함께 있어야 한다
    for (const question of [...selected]) {
        if (question.follow_up_of && !selected.some((item) => item.id === question.follow_up_of)) {
            selected.unshift(questions.find((item) => item.id === question.follow_up_of));
        }
    }
    if (options.limit) selected = selected.slice(0, Number(options.limit));
    const delayMs = Number(options.delay || 8) * 1000;
    const timeoutMs = Number(options.timeout || 320) * 1000;

    if (options["dry-run"]) {
        console.log(`보낼 질문 ${selected.length}개 (요청은 보내지 않습니다):`);
        for (const question of selected) console.log(`  ${question.id} [${question.route}] ${question.question}${question.follow_up_of ? `  ← ${question.follow_up_of}에 이어서` : ""}`);
        const fast = selected.filter((question) => question.route === "fast").length;
        console.log(`예상 시간: 약 ${Math.round((fast * 25 + (selected.length - fast) * 60 + selected.length * delayMs / 1000) / 60)}분 (빠른 경로 25초, 그 밖 60초로 어림 + 사이 ${delayMs / 1000}초)`);
        console.log("하루 한도 100개에서 위 개수만큼 빠집니다. 토큰은 끝난 뒤 evaluate.mjs 요약에 나옵니다.");
        return;
    }

    const baseUrl = (process.env.BASE_URL || "").replace(/\/+$/, "");
    const id = process.env.QA_LOGIN_ID;
    const password = process.env.QA_PASSWORD;
    if (!baseUrl || !id || !password) throw new Error("BASE_URL, QA_LOGIN_ID, QA_PASSWORD 환경변수가 필요합니다.");
    if (!options.out) throw new Error("--out <폴더>가 필요합니다. 예: --out responses");
    const outDir = path.resolve(options.out);
    fs.mkdirSync(outDir, { recursive: true });

    const jar = new CookieJar();
    const csrf = await login(jar, baseUrl, id, password);
    console.log(`로그인했습니다. 질문 ${selected.length}개를 ${baseUrl}에 보냅니다.`);

    const sessions = new Map(); // 질문 id → session_id (이어 묻기용)
    const created = new Set();
    let sent = 0;
    for (const question of selected) {
        const file = path.join(outDir, `${question.id}.sse`);
        if (fs.existsSync(file) && !options.force && !questions.some((item) => item.follow_up_of === question.id)) {
            console.log(`${question.id} 이미 있어 건너뜁니다 (--force로 다시 받기)`);
            continue;
        }
        if (sent > 0) await sleep(delayMs);
        const sessionId = question.follow_up_of ? sessions.get(question.follow_up_of) : null;
        if (question.follow_up_of && !sessionId) console.warn(`${question.id}: 앞 질문(${question.follow_up_of})의 대화가 없어 새 대화로 보냅니다.`);
        let result = await ask(jar, baseUrl, csrf, question, sessionId, timeoutMs);
        if (result.status === 429 && result.retryAfter > 0 && result.retryAfter <= 90) {
            console.log(`${question.id} 429: ${result.retryAfter}초 뒤 한 번 다시 보냅니다.`);
            await sleep((result.retryAfter + 1) * 1000);
            result = await ask(jar, baseUrl, csrf, question, sessionId, timeoutMs);
        }
        sent += 1;
        fs.writeFileSync(file, result.text, "utf8");
        if (result.done && result.done.session_id) {
            sessions.set(question.id, result.done.session_id);
            created.add(result.done.session_id);
        }
        const usage = result.done && result.done.usage ? ` · 토큰 ${result.done.usage.total_tokens}` : "";
        console.log(`${question.id} ${result.status === 200 && result.done ? "받음" : `실패(${result.status || "연결"})`}${usage} → ${path.relative(process.cwd(), file)}`);
        if (result.status === 429) {
            console.error("한도(429)에 걸려 멈춥니다. 하루 한도면 내일, 분당 한도면 잠시 뒤 다시 실행하세요(받은 것은 건너뜁니다).");
            break;
        }
        if (result.status === 401 || result.status === 403) throw new Error(`인증이 풀렸습니다 (HTTP ${result.status}). 다시 실행하세요.`);
    }

    if (!options.keep) {
        let removed = 0;
        for (const sessionId of created) {
            const response = await request(jar, baseUrl, `/api/agent/conversations/${encodeURIComponent(sessionId)}`, { method: "DELETE", headers: { [csrf.header]: csrf.token } });
            await response.arrayBuffer();
            if (response.status === 204) removed += 1;
        }
        console.log(`이번에 만든 대화 ${removed}/${created.size}개를 지웠습니다 (하루 질문 수는 줄지 않습니다). 남기려면 --keep.`);
    }
    console.log(`끝. 채점: node evaluate.mjs --responses ${path.relative(process.cwd(), outDir)} --out reports`);
}

main().catch((error) => {
    console.error(`오류: ${error.message}`);
    process.exit(2);
});
