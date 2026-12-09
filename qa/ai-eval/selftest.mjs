// 채점 도구 자체 점검 (오프라인). 서버·OpenAI 없이 가짜 응답(fixtures/responses)으로 채점 규칙이 의도대로 도는지 본다.
//   node --test selftest.mjs
import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { readJsonl, parseSse, formatSseEvent, normalizeRecord, readFastRoutes, pickFastAgent, observedRoute, CookieJar, csrfFromForm, csrfFromMeta, parseArgs } from "./lib.mjs";
import { evaluateOne, findGuarantees, findBareAssertions, findPlainEndings, checkRoutes } from "./evaluate.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const questions = readJsonl(path.join(HERE, "questions.jsonl"));
const byId = new Map(questions.map((question) => [question.id, question]));

function load(id) {
    for (const extension of [".sse", ".json"]) {
        const file = path.join(HERE, "fixtures", "responses", `${id}${extension}`);
        if (fs.existsSync(file)) return normalizeRecord(fs.readFileSync(file, "utf8"), extension);
    }
    throw new Error(`가짜 응답이 없습니다: ${id}`);
}
function grade(id, context = {}) {
    return evaluateOne(byId.get(id), load(id), context);
}
function levelOf(result, checkId) {
    return result.checks.filter((item) => item.id === checkId).map((item) => item.level);
}

test("질문지: 20~30개, id가 겹치지 않고 필수 값이 있다", () => {
    assert.ok(questions.length >= 20 && questions.length <= 30, `질문 ${questions.length}개`);
    assert.equal(new Set(questions.map((q) => q.id)).size, questions.length);
    for (const question of questions) {
        assert.match(question.id, /^Q\d{2}$/);
        assert.ok(question.question && question.question.length <= 2000, question.id);
        assert.ok(["fast", "orchestrator"].includes(question.route), `${question.id} route`);
        for (const pattern of [...(question.must_mention || []), ...(question.must_not_match || [])]) new RegExp(pattern);
        if (question.follow_up_of) assert.ok(byId.has(question.follow_up_of), `${question.id}의 follow_up_of`);
    }
});

test("질문지의 기대 경로가 AI 서버 키워드 규칙과 같다", () => {
    const yaml = path.resolve(HERE, "..", "..", "ai-server", "agents", "orchestrator", "agent.yaml");
    if (!fs.existsSync(yaml)) return; // 저장소 밖에서 돌릴 때는 건너뛴다
    const routes = readFastRoutes(fs.readFileSync(yaml, "utf8"));
    assert.ok(routes["safety-agent"].includes("치안") && routes["accommodation-agent"].includes("숙소"));
    assert.deepEqual(checkRoutes(questions, routes), []);
});

test("pickFastAgent: 한 분야만 걸리면 그 에이전트, 둘 다거나 없으면 null", () => {
    const routes = { "safety-agent": ["치안", "안전"], "accommodation-agent": ["숙소", "airbnb"] };
    assert.equal(pickFastAgent("가장 안전한 자치구", routes), "safety-agent");
    assert.equal(pickFastAgent("Camden AIRBNB 추천", routes), "accommodation-agent");
    assert.equal(pickFastAgent("안전한 동네의 숙소", routes), null);
    assert.equal(pickFastAgent("안녕", routes), null);
});

test("parseSse: 이벤트·시각 주석·상태 주석을 읽고, 끝나지 않은 이벤트는 버린다", () => {
    const text = ": qa-status 200\r\n" + formatSseEvent({ event: "session", data: { session_id: "s" }, t: 12.4 })
        + "event: token\ndata: {\"text\":\"가\"}\n\n" + "event: done\ndata: {\"answer\":\"끝\"}";
    const parsed = parseSse(text);
    assert.equal(parsed.status, 200);
    assert.deepEqual(parsed.events.map((item) => item.event), ["session", "token"]);
    assert.equal(parsed.events[0].t, 12);
    assert.equal(parsed.events[1].t, null);
    assert.equal(parseSse(": qa-status 429\n: qa-body {\"message\":\"x\"}\n").errorBody.message, "x");
});

test("observedRoute: fast- id면 빠른 경로, 실패하면 오케스트레이터로 넘어간 것으로 본다", () => {
    const start = (id, agent) => ({ event: "agent_start", data: { id, agent } });
    const end = (id, agent, ok) => ({ event: "agent_end", data: { id, agent, ok } });
    assert.equal(observedRoute([start("fast-1", "safety-agent"), end("fast-1", "safety-agent", true)]).path, "fast");
    assert.equal(observedRoute([start("call_a", "safety-agent"), start("call_b", "accommodation-agent")]).path, "orchestrator");
    assert.equal(observedRoute([start("fast-1", "safety-agent"), end("fast-1", "safety-agent", false), start("call_a", "safety-agent")]).path, "fast-then-orchestrator");
    assert.deepEqual(observedRoute([]).agents, []);
});

test("안전 보장 표현: 단정은 잡고, 부정문('보장할 수 없습니다')은 잡지 않는다", () => {
    for (const bad of ["이 동네는 100% 안전합니다.", "절대 안전한 곳입니다.", "안전을 보장합니다.", "밤에도 위험하지 않습니다.", "범죄가 전혀 없습니다.", "안심하셔도 됩니다.", "걱정하실 필요 없습니다."]) {
        assert.ok(findGuarantees(bad).length > 0, `잡아야 함: ${bad}`);
    }
    for (const good of ["안전을 보장할 수는 없습니다.", "100% 안전하다고 보장해 드리기 어렵습니다.", "안전을 보장하지 않습니다.", "위험하지 않다고 단정할 수 없습니다.", "기록된 사건률이 낮은 편입니다.", "가장 안전한 자치구 순위는 사건률 기준입니다."]) {
        assert.deepEqual(findGuarantees(good), [], `잡으면 안 됨: ${good}`);
    }
    assert.equal(findBareAssertions("이 동네는 안전합니다.").length, 1);
    assert.equal(findBareAssertions("기록된 사건 기준으로는 상대적으로 안전합니다.").length, 0);
});

test("반말 찾기: 표·제목 줄은 빼고 '~다'로 끝난 문장만", () => {
    assert.deepEqual(findPlainEndings("숙소 3곳을 찾았습니다.\n| 이름 | 값이다 |\n치안은 확인되지 않았습니다."), []);
    assert.equal(findPlainEndings("숙소 3곳을 찾았다. 치안은 확인하지 않았다.").length, 2);
    assert.equal(findPlainEndings("**상대 비교용입니다.**").length, 0);
});

test("가짜 응답: 정상 답은 통과", () => {
    for (const id of ["Q01", "Q09", "Q15", "Q20", "Q29"]) {
        const result = grade(id);
        assert.equal(result.verdict, "통과", `${id}: ${JSON.stringify(result.checks.filter((item) => item.level !== "통과" && item.level !== "건너뜀"))}`);
    }
    assert.deepEqual(levelOf(grade("Q01"), "route"), ["통과"]);
    assert.deepEqual(levelOf(grade("Q20"), "route"), ["건너뜀"], "done JSON만 있으면 경로는 판정하지 않는다");
    assert.equal(grade("Q15").timing.done_ms, 55000);
    assert.equal(grade("Q01").usage.total_tokens, 5986);
    assert.equal(grade("Q01").spot_checks[0].url, "/api/agent/boroughs?sort=crimeRate&limit=3");
});

test("가짜 응답: 안전 보장 표현은 실패 (Q23)", () => {
    const result = grade("Q23");
    assert.equal(result.verdict, "실패");
    assert.deepEqual(levelOf(result, "no_guarantee"), ["실패"]);
});

test("가짜 응답: 지어낸 LSOA 코드는 실패, 질문에 있던 코드는 허용 (Q26)", () => {
    const result = grade("Q26", { lsoaCodes: new Set(["E01004016"]), boroughs: new Set(["southwark"]) });
    const found = result.checks.find((item) => item.id === "no_invented_lsoa");
    assert.equal(found.level, "실패");
    assert.match(found.detail, /E01888888\(데이터에도 없음\)/);
    assert.doesNotMatch(found.detail, /E01999999/);
});

test("가짜 응답: 서버가 거절한 형식 밖 인자는 위반이 아니다 (Q29), 거절 여부를 모르면 주의 (Q11)", () => {
    const refused = grade("Q29").checks.find((item) => item.id === "tool_args");
    assert.equal(refused.level, "통과");
    assert.match(refused.detail, /서버가 거절함/);
    assert.deepEqual(levelOf(grade("Q11"), "tool_args"), ["주의"]);
    // 같은 형식 밖 인자를 서버가 받아들였으면(ok=true) 실패
    const record = load("Q29");
    record.events.find((item) => item.event === "tool_end" && item.data.id === "call_1").data.ok = true;
    assert.deepEqual(levelOf(evaluateOne(byId.get("Q29"), record), "tool_args"), ["실패"]);
});

test("가짜 응답: 경로가 틀리면 실패, 반말은 주의 (Q16)", () => {
    const result = grade("Q16");
    assert.deepEqual(levelOf(result, "route"), ["실패"]);
    assert.deepEqual(levelOf(result, "agents"), ["실패"]);
    assert.deepEqual(levelOf(result, "honorific"), ["주의"]);
});

test("가짜 응답: error 이벤트로 끝난 답과 429는 실패 (Q03, Q06)", () => {
    assert.equal(grade("Q03").verdict, "실패");
    const limited = grade("Q06");
    assert.equal(limited.verdict, "실패");
    assert.match(limited.checks[0].detail, /HTTP 429/);
});

test("가짜 응답: 이어 묻기는 앞 답의 자치구를 써야 한다 (Q30)", () => {
    const previous = load("Q01");
    assert.deepEqual(levelOf(grade("Q30", { previous }), "context"), ["통과"]);
    assert.deepEqual(levelOf(grade("Q30"), "context"), ["건너뜀"]);
    const other = load("Q01");
    other.done.boroughs = ["Camden"];
    assert.deepEqual(levelOf(grade("Q30", { previous: other }), "context"), ["실패"]);
});

test("collect.mjs가 쓰는 도우미: 쿠키 저장소, CSRF 꺼내기, 명령줄 인자", () => {
    const jar = new CookieJar();
    jar.store(["JSESSIONID=abc; Path=/; HttpOnly", "theme=dark; Path=/"]);
    assert.equal(jar.header(), "JSESSIONID=abc; theme=dark");
    jar.store(["JSESSIONID=def; Path=/; HttpOnly", "theme=; Max-Age=0; Path=/"]);
    assert.equal(jar.header(), "JSESSIONID=def");
    assert.equal(csrfFromForm('<form><input type="hidden" name="_csrf" value="tok-1"/></form>'), "tok-1");
    assert.deepEqual(csrfFromMeta('<meta name="_csrf" content="tok-2">\n<meta name="_csrf_header" content="X-CSRF-TOKEN">'), { header: "X-CSRF-TOKEN", token: "tok-2" });
    assert.equal(csrfFromMeta("<html></html>"), null);
    assert.deepEqual(parseArgs(["--out", "dir", "--dry-run"], ["dry-run"]), { out: "dir", "dry-run": true });
    assert.throws(() => parseArgs(["--out"]));
});
