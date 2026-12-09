// SafeStay London 부하 테스트 (k6). 지도 페이지 · 주제도 GeoJSON · 숙소 검색 위주, 동시 사용자 5~10명.
// 지난 보고서의 P-1(일부), P-2, P-3에 해당한다. 작성만 했고 실행하지 않았다 (2026-12-09).
//
//   k6 run -e BASE_URL=http://<VM 외부 IP> map-load.js                 기본: 최대 10명, 약 5분
//   k6 run -e BASE_URL=... -e PROFILE=baseline map-load.js             1명, 1분 (기준값 재기. 먼저 이것부터)
//   k6 run -e BASE_URL=... -e PROFILE=light map-load.js                최대 5명, 약 3분
//   k6 run -e BASE_URL=... -e CHAT=1 -e QA_LOGIN_ID=.. -e QA_PASSWORD=.. -e CHAT_COUNT=3 map-load.js   AI 질문 포함(비용 발생)
//
// 환경변수
//   BASE_URL        필수. 끝의 / 없이
//   PROFILE         baseline | light | standard(기본)
//   GEOJSON_EVERY   한 사용자가 GeoJSON(5.4MB)을 몇 번째 방문마다 다시 받을지. 기본 0 = 사용자당 처음 한 번만(브라우저 캐시와 비슷)
//   CHAT            1이면 AI 질문 시나리오를 함께 돌린다. 기본 꺼짐 (OpenAI 비용)
//   CHAT_VUS        AI 질문을 동시에 보낼 사용자 수. 기본 1 (P-2는 5)
//   CHAT_COUNT      AI 질문 총개수. 기본 3 (P-3은 20)
//   QA_LOGIN_ID, QA_PASSWORD   CHAT=1일 때만 필요한 QA 계정
import http from "k6/http";
import { check, group, sleep, fail } from "k6";
import { Trend, Rate } from "k6/metrics";

const BASE_URL = (__ENV.BASE_URL || "").replace(/\/+$/, "");
const PROFILE = __ENV.PROFILE || "standard";
const GEOJSON_EVERY = Number(__ENV.GEOJSON_EVERY || 0);
const CHAT = __ENV.CHAT === "1";
const CHAT_VUS = Number(__ENV.CHAT_VUS || 1);
const CHAT_COUNT = Number(__ENV.CHAT_COUNT || 3);

const STAGES = {
    baseline: [{ duration: "1m", target: 1 }],
    light: [
        { duration: "30s", target: 3 },
        { duration: "1m", target: 5 },
        { duration: "1m", target: 5 },
        { duration: "20s", target: 0 }
    ],
    standard: [
        { duration: "30s", target: 5 },   // 천천히 5명까지
        { duration: "2m", target: 5 },    // 5명 유지
        { duration: "30s", target: 10 },  // 10명까지
        { duration: "1m", target: 10 },   // 10명 유지 (가장 센 구간은 1분만)
        { duration: "30s", target: 0 }
    ]
};
if (!STAGES[PROFILE]) throw new Error(`PROFILE은 ${Object.keys(STAGES).join(" | ")} 중 하나여야 합니다: ${PROFILE}`);

// 응답 시간을 종류별로 따로 본다 (지도 HTML / GeoJSON / 검색 API / 가벼운 API / AI 질문)
const tGeojson = new Trend("geojson_duration", true);
const tChatFirstByte = new Trend("chat_first_byte", true);
const tChatTotal = new Trend("chat_total", true);
const chatFailed = new Rate("chat_failed");

const scenarios = {
    browse: {
        executor: "ramping-vus",
        exec: "browse",
        // baseline은 1명으로 바로 시작한다. 0에서 시작하면 k6가 1분 동안 0→1로 올리느라 사용자가 끝에야 생겨 요청이 1개뿐이다 (2차 실행에서 확인)
        startVUs: PROFILE === "baseline" ? 1 : 0,
        stages: STAGES[PROFILE],
        gracefulRampDown: "10s",
        gracefulStop: "15s"
    }
};
if (CHAT) {
    scenarios.chat = {
        executor: "shared-iterations",
        exec: "chat",
        vus: CHAT_VUS,
        iterations: CHAT_COUNT,
        maxDuration: "30m",
        startTime: "10s"
    };
}

export const options = {
    scenarios,
    // 합격 기준 제안값. 근거는 README.md "합격 기준". 기준값(PROFILE=baseline)을 먼저 재고 조정한다.
    thresholds: {
        "http_req_failed{scenario:browse}": ["rate<0.01"],                        // 오류율 1% 미만
        // 안전장치: 전체 오류율이 5%를 넘으면 k6가 스스로 멈춘다 (운영 서버 보호. 처음 20초는 표본이 적어 보지 않는다)
        http_req_failed: [{ threshold: "rate<0.05", abortOnFail: true, delayAbortEval: "20s" }],
        "checks{scenario:browse}": ["rate>0.99"],
        "http_req_duration{kind:page}": ["p(95)<1500"],                           // 지도 HTML
        "http_req_duration{kind:search}": ["p(95)<2000", "p(99)<4000"],           // 숙소 검색 (PostGIS 조회)
        "http_req_duration{kind:api}": ["p(95)<1000"],                            // 자치구 목록·개수·맛집 목록
        "http_req_duration{kind:spatial}": ["p(95)<2000"],                        // AI 도구가 쓰는 공간 API
        geojson_duration: ["p(95)<8000"],                                         // 5.4MB(압축 전) 내려받기
        ...(CHAT ? { chat_failed: ["rate<0.10"], chat_total: ["p(95)<180000"] } : {})
    },
    summaryTrendStats: ["avg", "min", "med", "p(90)", "p(95)", "p(99)", "max"],
    userAgent: "SafeStay-QA-k6/1.0",
    // 응답 본문은 필요한 요청만 읽는다(k6 메모리 절약). 요청마다 responseType으로 다시 정한다
    discardResponseBodies: true
};

const BOROUGHS = ["Camden", "Westminster", "Hackney", "Tower Hamlets", "Southwark", "Islington", "Lambeth", "Greenwich", "Richmond upon Thames", "Newham"];
const SORTS = ["PRICE_ASC", "PRICE_DESC", "SATISFACTION_DESC", "CITY_CENTER_ASC", "METRO_ASC"];
// 빠른 경로(전문 에이전트 하나)로 가는 싼 질문 위주. 마지막 하나만 두 분야(오케스트레이터)
const CHAT_QUESTIONS = [
    "가장 안전한 자치구 3곳은 어디야?",
    "Camden 숙소 3개를 가격 낮은 순으로 보여줘",
    "녹지 비율이 높은 자치구 3곳 알려줘",
    "Hackney에서 침실 2개 이상인 숙소 3개 찾아줘",
    "Camden에서 치안 괜찮은 동네의 숙소 찾아줘"
];

function pick(list) {
    return list[Math.floor(Math.random() * list.length)];
}

function query(params) {
    return Object.keys(params)
        .filter((key) => params[key] !== undefined && params[key] !== null && params[key] !== "")
        .map((key) => `${encodeURIComponent(key)}=${encodeURIComponent(params[key])}`)
        .join("&");
}

export function setup() {
    if (!BASE_URL) fail("BASE_URL 환경변수가 필요합니다. 예: k6 run -e BASE_URL=http://<VM 외부 IP> map-load.js");
    const health = http.get(`${BASE_URL}/login`, { tags: { kind: "setup" } });
    if (health.status !== 200) fail(`시작 전 확인 실패: GET /login → ${health.status}. 서버가 떠 있는지, BASE_URL이 맞는지 확인하세요.`);
    if (CHAT && (!__ENV.QA_LOGIN_ID || !__ENV.QA_PASSWORD)) fail("CHAT=1이면 QA_LOGIN_ID와 QA_PASSWORD가 필요합니다.");
    return { startedAt: new Date().toISOString() };
}

/** 지도 화면을 여는 사용자 한 명의 한 번 방문. 브라우저가 보내는 요청 순서를 따른다 (map.html, accommodation.js, restaurant.js). */
export function browse() {
    const json = { headers: { Accept: "application/json" }, responseType: "text" };

    group("지도 페이지", () => {
        const page = http.get(`${BASE_URL}/map`, { tags: { kind: "page" }, responseType: "text" });
        check(page, {
            "지도 HTML 200": (r) => r.status === 200,
            "지도 HTML에 #map이 있다": (r) => typeof r.body === "string" && r.body.includes('id="map"')
        });
    });

    group("주제도 GeoJSON", () => {
        // 브라우저는 한 번 받은 뒤 조건부 요청(304)이나 캐시를 쓴다. 매번 받으면 실제보다 훨씬 세고 VM 전송량(월 1GB 무료)을 쓴다
        const first = __ITER === 0;
        const again = GEOJSON_EVERY > 0 && __ITER % GEOJSON_EVERY === 0;
        if (!first && !again) return;
        const res = http.get(`${BASE_URL}/data/london-lsoa-themes.json`, {
            tags: { kind: "geojson" },
            headers: { "Accept-Encoding": "gzip, deflate" },
            responseType: "none", // 본문은 버린다 (5.4MB × 사용자 수를 k6 메모리에 두지 않는다)
            timeout: "60s"
        });
        tGeojson.add(res.timings.duration);
        check(res, {
            "GeoJSON 200": (r) => r.status === 200,
            "GeoJSON이 압축돼 온다 (gzip)": (r) => String(r.headers["Content-Encoding"] || "").includes("gzip")
        });
    });

    group("지도 화면이 처음 부르는 API", () => {
        const responses = http.batch([
            ["GET", `${BASE_URL}/api/accommodations/boroughs`, null, { ...json, tags: { kind: "api", name: "boroughs" } }],
            ["GET", `${BASE_URL}/api/accommodations/borough-counts`, null, { ...json, tags: { kind: "api", name: "borough-counts" } }],
            ["GET", `${BASE_URL}/api/restaurants?scope=all`, null, { ...json, tags: { kind: "api", name: "restaurants" } }]
        ]);
        check(responses[0], { "자치구 목록 200": (r) => r.status === 200 });
        check(responses[1], { "자치구별 숙소 수 200": (r) => r.status === 200 });
        check(responses[2], { "맛집 목록 200": (r) => r.status === 200 });
    });
    sleep(1 + Math.random() * 2); // 화면을 보는 시간

    group("숙소 검색", () => {
        // 1) 자치구 칩을 누른다 (keyword=자치구, 30개)
        const borough = pick(BOROUGHS);
        const byBorough = http.get(`${BASE_URL}/api/accommodations/search?${query({ keyword: borough, size: 30, page: 0 })}`,
            { ...json, tags: { kind: "search", name: "search-borough" } });
        check(byBorough, {
            "자치구 검색 200": (r) => r.status === 200,
            "자치구 검색 결과가 배열": (r) => {
                try { return Array.isArray(JSON.parse(r.body).items); } catch (error) { return false; }
            }
        });
        sleep(1 + Math.random() * 2);

        // 2) 조건을 바꿔 다시 검색한다 (정렬·가격·인원 또는 '안전한 숙소부터')
        const safest = Math.random() < 0.3;
        const params = safest
            ? { keyword: borough, safestTop: true, size: 30, page: 0 }
            : { keyword: borough, sort: pick(SORTS), maxPrice: pick([150, 300, 600, ""]), guests: pick([1, 2, 4, ""]), size: 30, page: 0 };
        const filtered = http.get(`${BASE_URL}/api/accommodations/search?${query(params)}`,
            { ...json, tags: { kind: "search", name: safest ? "search-safest" : "search-filter" } });
        check(filtered, { "조건 검색 200": (r) => r.status === 200 });
    });
    sleep(1 + Math.random() * 2);

    // 다섯 번에 한 번은 AI 도구가 쓰는 공간 API도 부른다 (공개 GET, OpenAI 비용 없음)
    if (Math.random() < 0.2) {
        group("공간 API (AI 도구용)", () => {
            const boroughs = http.get(`${BASE_URL}/api/agent/boroughs?${query({ sort: "crimeRate", limit: 3 })}`,
                { ...json, tags: { kind: "spatial", name: "agent-boroughs" } });
            const lsoas = http.get(`${BASE_URL}/api/agent/lsoas?${query({ borough: pick(BOROUGHS), maxSafetyLevel: 2, sort: "greenspacePercent", order: "desc", limit: 5 })}`,
                { ...json, tags: { kind: "spatial", name: "agent-lsoas" } });
            check(boroughs, { "자치구 비교 200": (r) => r.status === 200 });
            check(lsoas, { "LSOA 검색 200": (r) => r.status === 200 });
        });
        sleep(1);
    }
}

/** HTML에서 CSRF 값을 꺼낸다. 로그인 폼은 hidden input(_csrf), 지도 화면은 meta(_csrf, _csrf_header). */
function csrfFromForm(html) {
    const match = /name="_csrf"[^>]*value="([^"]+)"/.exec(html) || /value="([^"]+)"[^>]*name="_csrf"/.exec(html);
    return match ? match[1] : null;
}
function csrfFromMeta(html) {
    const token = /<meta name="_csrf" content="([^"]+)"/.exec(html);
    const header = /<meta name="_csrf_header" content="([^"]+)"/.exec(html);
    return token && header ? { header: header[1], token: token[1] } : null;
}

let chatCsrf = null; // 사용자(VU)마다 한 번 로그인해 둔다

function loginForChat() {
    const loginPage = http.get(`${BASE_URL}/login`, { responseType: "text", tags: { kind: "auth" } });
    const formToken = csrfFromForm(loginPage.body || "");
    if (!formToken) fail("로그인 화면에서 CSRF 값을 찾지 못했습니다.");
    const res = http.post(`${BASE_URL}/login`,
        { username: __ENV.QA_LOGIN_ID, password: __ENV.QA_PASSWORD, _csrf: formToken },
        { responseType: "text", tags: { kind: "auth" } }); // 성공하면 /map으로 넘어간다 (k6가 따라간다)
    const meta = csrfFromMeta(res.body || "");
    if (res.status !== 200 || !res.url.includes("/map") || !meta) fail(`로그인 실패: ${res.status} ${res.url}. QA 계정을 확인하세요.`);
    return meta;
}

/** AI 질문 하나. k6는 SSE를 조각으로 읽지 못해 스트림이 끝날 때까지 기다린 뒤 본문 전체를 본다. */
export function chat() {
    if (!chatCsrf) chatCsrf = loginForChat();
    const question = CHAT_QUESTIONS[__ITER % CHAT_QUESTIONS.length];
    const res = http.post(`${BASE_URL}/api/agent/chat/stream`, JSON.stringify({ message: question }), {
        headers: { "Content-Type": "application/json", Accept: "text/event-stream", [chatCsrf.header]: chatCsrf.token },
        responseType: "text",
        timeout: "320s", // Spring 스트림 제한(기본 300초)보다 조금 길게
        tags: { kind: "chat" }
    });
    const body = typeof res.body === "string" ? res.body : "";
    const ok = res.status === 200 && body.includes("event: done");
    chatFailed.add(!ok);
    if (res.status === 200) {
        tChatFirstByte.add(res.timings.waiting);
        tChatTotal.add(res.timings.duration);
    }
    check(res, {
        "AI 질문 200": (r) => r.status === 200,
        "AI 답변이 done으로 끝남": () => body.includes("event: done"),
        "AI 답변에 error 이벤트 없음": () => !body.includes("event: error")
    });
    if (res.status === 429) {
        // 분당 10번 / 하루 100번 한도. Retry-After(초)만큼 쉰다
        const wait = Math.min(Number(res.headers["Retry-After"] || 10), 65);
        console.warn(`AI 질문 429: ${wait}초 쉽니다 (한도에 걸림)`);
        sleep(wait);
        return;
    }
    if (!ok) console.warn(`AI 질문 실패: ${res.status} ${body.slice(-300)}`);
    sleep(7); // 분당 10번 한도를 넘지 않게 (사용자 1명 기준 약 8번/분 이하)
}

export function handleSummary(data) {
    const value = (name, stat) => {
        const found = data.metrics[name];
        return found && found.values && found.values[stat] !== undefined ? found.values[stat] : null;
    };
    const ms = (name, stat) => {
        const found = value(name, stat);
        return found === null ? "-" : String(Math.round(found));
    };
    const percent = (name) => {
        const found = value(name, "rate");
        return found === null ? "-" : (found * 100).toFixed(2);
    };
    // 기준(thresholds) 결과를 직접 적는다. handleSummary를 쓰면 k6 기본 요약이 나오지 않기 때문이다
    const verdicts = [];
    Object.keys(data.metrics).sort().forEach((name) => {
        const thresholds = data.metrics[name].thresholds || {};
        Object.keys(thresholds).forEach((rule) => {
            verdicts.push(`  ${thresholds[rule].ok ? "통과" : "실패"}  ${name}  ${rule}`);
        });
    });
    const received = value("data_received", "count");
    const lines = [
        "",
        `SafeStay 부하 테스트 요약  (PROFILE=${PROFILE}, CHAT=${CHAT ? "켬" : "끔"})`,
        "────────────────────────────────────────────────────────",
        `요청 수                 ${ms("http_reqs", "count")}`,
        `오류율 (전체)           ${percent("http_req_failed")} %`,
        `검사 통과율             ${percent("checks")} %`,
        `지도 HTML p95           ${ms("http_req_duration{kind:page}", "p(95)")} ms`,
        `숙소 검색 p95 / p99     ${ms("http_req_duration{kind:search}", "p(95)")} / ${ms("http_req_duration{kind:search}", "p(99)")} ms`,
        `가벼운 API p95          ${ms("http_req_duration{kind:api}", "p(95)")} ms`,
        `공간 API p95            ${ms("http_req_duration{kind:spatial}", "p(95)")} ms`,
        `GeoJSON p95 / 최대      ${ms("geojson_duration", "p(95)")} / ${ms("geojson_duration", "max")} ms`,
        `받은 데이터 합계        ${received === null ? "-" : (received / 1048576).toFixed(1)} MB (VM이 내보낸 양. 무료 전송량 월 1GB에서 빠진다)`,
        ...(CHAT ? [
            `AI 질문 끝까지 p95      ${ms("chat_total", "p(95)")} ms`,
            `AI 질문 실패율          ${percent("chat_failed")} %`
        ] : []),
        "",
        "합격 기준 결과",
        ...(verdicts.length ? verdicts : ["  (기준 없음)"]),
        "",
        "자세한 값은 k6-summary.json. 결과는 docs/testing/qa-report-<MMDD>.md에 옮겨 적는다.",
        ""
    ];
    return {
        stdout: lines.join("\n"),
        "k6-summary.json": JSON.stringify(data, null, 2)
    };
}
