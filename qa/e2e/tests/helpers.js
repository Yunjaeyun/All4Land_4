// E2E 공통 도우미. 선택자는 src/main/resources/templates/**, static/js/** 기준 (2026-12-09).
const { expect } = require("@playwright/test");

const QA_PREFIX = "QA-E2E";

function env(name) {
    const value = process.env[name];
    return value && value.trim() ? value.trim() : null;
}

/** 쓰기(찜·맛집 등록)를 허용했는가. 운영 DB에 흔적이 남을 수 있어 직접 켜야 한다. */
function writeAllowed() {
    return env("QA_ALLOW_WRITE") === "1";
}

/** AI 질문(OpenAI 비용 발생)을 보낼 것인가. QA_SKIP_AI=1이면 건너뛴다. */
function aiAllowed() {
    return env("QA_SKIP_AI") !== "1";
}

function credentials(suffix = "") {
    const id = env(`QA_LOGIN_ID${suffix}`);
    const password = env(`QA_PASSWORD${suffix}`);
    return id && password ? { id, password } : null;
}

/** 로그인 화면(auth/login.html)으로 로그인한다. 성공하면 /map으로 간다(SecurityConfig defaultSuccessUrl). */
async function login(page, { id, password }) {
    await page.goto("/login");
    await page.locator("#username").fill(id);
    await page.locator("#password").fill(password);
    await Promise.all([
        page.waitForURL(/\/map(\?.*)?$/),
        page.locator("button.auth-submit").click()
    ]);
    await expect(page.locator(".app-account form[action$='/logout'] button")).toBeVisible();
}

/** 상단 메뉴(fragments/navigation.html)의 data-menu 버튼을 누르고 그 패널이 보일 때까지 기다린다. */
async function openMenu(page, menu) {
    const panelId = { map: "map-panel", accommodation: "accommodation-panel", restaurant: "restaurant-panel",
        "custom-layer": "custom-layer-panel", "agent-chat": "agent-chat-panel" }[menu];
    await page.locator(`.app-nav [data-menu="${menu}"]`).click();
    await expect(page.locator("body")).toHaveAttribute("data-active-menu", menu);
    await expect(page.locator(`#${panelId}`)).toBeVisible();
}

/**
 * 지도와 주제도 데이터가 준비될 때까지 기다린다.
 * map.html: GeoJSON(/data/london-lsoa-themes.json, 약 5.4MB)을 읽은 뒤에야 주제 체크박스의 disabled가 풀린다.
 * Google Maps 키가 이 주소를 허용하지 않으면 #status에 "Google Maps API 키를 확인해 주세요."가 뜬다.
 */
async function waitForMapReady(page) {
    await expect(page.locator("#map")).toBeVisible();
    await page.waitForFunction(() => Boolean(window.google && window.google.maps && window.google.maps.Map), null, { timeout: 45_000 });
    await expect(page.locator("#theme-safety")).toBeEnabled({ timeout: 60_000 });
    const status = page.locator("#status");
    await expect(status, "주제도 데이터 또는 Google Maps 키 오류 문구가 떠 있으면 안 된다").toBeHidden();
}

/** 페이지 안에서 CSRF 헤더(csrf.js)를 붙여 fetch한다. 정리(삭제) 요청에 쓴다. */
async function apiInPage(page, method, path) {
    return page.evaluate(async ({ method, path }) => {
        const headers = { Accept: "application/json", ...(window.csrfHeaders ? window.csrfHeaders() : {}) };
        const response = await fetch(path, { method, headers, credentials: "same-origin" });
        let body = null;
        try { body = await response.json(); } catch (ignored) { /* 본문 없음 */ }
        return { status: response.status, body };
    }, { method, path });
}

/** 이 테스트가 만든 맛집(이름이 QA-E2E로 시작)을 모두 지운다. 실패해도 테스트 결과는 바꾸지 않는다. */
async function cleanupRestaurants(page) {
    const removed = [];
    try {
        const mine = await apiInPage(page, "GET", "/api/restaurants?scope=mine");
        if (mine.status !== 200 || !Array.isArray(mine.body)) return removed;
        for (const restaurant of mine.body) {
            if (typeof restaurant.name === "string" && restaurant.name.startsWith(QA_PREFIX)) {
                const result = await apiInPage(page, "DELETE", `/api/restaurants/${restaurant.id}`);
                removed.push({ id: restaurant.id, name: restaurant.name, status: result.status });
            }
        }
    } catch (error) {
        console.warn("[정리] 맛집 정리 실패:", error.message);
    }
    return removed;
}

/** SSE 본문(text/event-stream)을 [{event, data}]로 바꾼다. 화면의 stream.js와 같은 규칙의 간단판. */
function parseSse(text) {
    const events = [];
    let name = "";
    let lines = [];
    const flush = () => {
        if (lines.length) {
            const raw = lines.join("\n");
            let data = raw;
            try { data = JSON.parse(raw); } catch (ignored) { /* 문자열 그대로 */ }
            events.push({ event: name || "message", data });
        }
        name = "";
        lines = [];
    };
    String(text || "").split(/\r\n|\r|\n/).forEach((line) => {
        if (line === "") return flush();
        if (line.startsWith(":")) return;
        const colon = line.indexOf(":");
        const field = colon < 0 ? line : line.slice(0, colon);
        let value = colon < 0 ? "" : line.slice(colon + 1);
        if (value.startsWith(" ")) value = value.slice(1);
        if (field === "event") name = value;
        else if (field === "data") lines.push(value);
    });
    return events;
}

/**
 * 두 번째 QA 계정(B)으로 따로 로그인해 fn(pageB)를 돌린다. 계정 B가 없으면 null을 돌려준다.
 * 스모크가 만든 찜·맛집이 살아 있는 동안 "남의 데이터" 검사를 하려고 쓴다 (쓰기 횟수를 늘리지 않는다).
 */
async function withAccountB(browser, fn) {
    const accountB = credentials("_B");
    if (!accountB) return null;
    const context = await browser.newContext();
    try {
        const pageB = await context.newPage();
        await login(pageB, accountB);
        return await fn(pageB);
    } finally {
        await context.close();
    }
}

module.exports = { withAccountB, QA_PREFIX, env, writeAllowed, aiAllowed, credentials, login, openMenu, waitForMapReady, apiInPage, cleanupRestaurants, parseSse };
