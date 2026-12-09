// 권한 검사 (읽기 전용, OpenAI 비용 없음). 지난 보고서의 S-2(일부), S-7, SEC-5(안 함)와 보안 점검 목록 M-4에 해당한다.
// - 비로그인: 로그인 전용 API가 401, 쓰기 요청이 막히는지
// - CSRF: 로그인했어도 CSRF 헤더가 없으면 403인지
// - 남의 데이터: 계정 B가 계정 A의 대화를 볼 수 없는지 (QA_LOGIN_ID_B, QA_PASSWORD_B가 있을 때만)
// 이 파일은 서버에 데이터를 만들지 않는다. (거절되는 요청만 보낸다)
const { test, expect } = require("@playwright/test");
const { credentials, login, apiInPage } = require("./helpers");

const accountA = credentials();
const accountB = credentials("_B");
const UUID_LIKE = "00000000-0000-4000-8000-000000000000";

test.describe("비로그인 사용자", () => {
    test("공개 화면과 공개 API는 열린다", async ({ request }) => {
        for (const path of ["/", "/login", "/signup", "/map"]) {
            const response = await request.get(path);
            expect(response.status(), path).toBe(200);
        }
        const boroughs = await request.get("/api/accommodations/boroughs");
        expect(boroughs.status()).toBe(200);
        expect((await boroughs.json()).length, "자치구 목록").toBeGreaterThan(0);
        const restaurants = await request.get("/api/restaurants?scope=all");
        expect(restaurants.status()).toBe(200);
    });

    test("로그인 전용 조회는 401", async ({ request }) => {
        const paths = [
            "/api/accommodations/favorites",
            "/api/agent/conversations",
            `/api/agent/conversations/${UUID_LIKE}`,
            "/api/agent/usage",
            "/api/custom-layers"
        ];
        for (const path of paths) {
            const response = await request.get(path, { maxRedirects: 0 });
            expect(response.status(), path).toBe(401);
        }
    });

    test("쓰기 요청은 401 또는 403 (CSRF·로그인 없음)", async ({ request }) => {
        const attempts = [
            ["post", "/api/restaurants", { name: "x", address: "x", latitude: 51.5, longitude: -0.12 }],
            ["post", "/api/agent/chat/stream", { message: "안녕" }],
            ["post", "/api/accommodations/1/favorite", undefined],
            ["delete", "/api/accommodations/1/favorite", undefined],
            ["delete", "/api/restaurants/1", undefined],
            ["delete", `/api/agent/conversations/${UUID_LIKE}`, undefined]
        ];
        for (const [method, path, data] of attempts) {
            const response = await request[method](path, { data, maxRedirects: 0 });
            expect([401, 403], `${method.toUpperCase()} ${path} → ${response.status()}`).toContain(response.status());
        }
    });

    test("AI 공간 API는 GET만 열려 있다", async ({ request }) => {
        const read = await request.get("/api/agent/boroughs?sort=crimeRate&limit=3");
        expect(read.status()).toBe(200);
        for (const method of ["post", "put", "delete"]) {
            const response = await request[method]("/api/agent/lsoas", { maxRedirects: 0 });
            expect([401, 403, 405], `${method.toUpperCase()} /api/agent/lsoas → ${response.status()}`).toContain(response.status());
        }
    });

    test("PDF 보고서 페이지는 로그인 화면으로 보낸다", async ({ page }) => {
        const response = await page.goto(`/agent-chat/report?id=${UUID_LIKE}&turn=all`);
        // 로그인 화면으로 넘어가거나(redirect) 401. 어느 쪽이든 보고서 내용이 보이면 안 된다
        const blocked = /\/login/.test(page.url()) || (response && response.status() === 401);
        expect(blocked, `보고서 페이지 접근 결과: ${page.url()} (${response ? response.status() : "응답 없음"})`).toBeTruthy();
    });
});

test.describe("로그인 사용자", () => {
    test.skip(!accountA, "QA_LOGIN_ID와 QA_PASSWORD 환경변수가 필요합니다.");

    test("CSRF 헤더 없이 보내면 403", async ({ page }) => {
        await login(page, accountA);
        const statuses = await page.evaluate(async (id) => {
            const send = async (method, path, body) => {
                const response = await fetch(path, {
                    method,
                    headers: body ? { "Content-Type": "application/json" } : {},
                    body: body ? JSON.stringify(body) : undefined,
                    credentials: "same-origin"
                });
                return response.status;
            };
            return {
                chat: await send("POST", "/api/agent/chat/stream", { message: "안녕" }),
                restaurant: await send("POST", "/api/restaurants", { name: "x", address: "x", latitude: 51.5, longitude: -0.12 }),
                conversation: await send("DELETE", `/api/agent/conversations/${id}`)
            };
        }, UUID_LIKE);
        expect(statuses, "CSRF 헤더가 없으면 서버까지 가지 않고 403").toEqual({ chat: 403, restaurant: 403, conversation: 403 });
    });

    test("없는 대화·형식이 틀린 대화 ID는 404", async ({ page }) => {
        await login(page, accountA);
        for (const id of [UUID_LIKE, "not-a-real-id", "1"]) {
            const result = await apiInPage(page, "GET", `/api/agent/conversations/${encodeURIComponent(id)}`);
            expect(result.status, `대화 ID ${id}`).toBe(404);
        }
    });

    test("없는 숙소는 찜할 수 없다", async ({ page }) => {
        await login(page, accountA);
        const result = await apiInPage(page, "POST", "/api/accommodations/999999999/favorite");
        expect([400, 404], `없는 숙소 찜 → ${result.status}`).toContain(result.status);
    });
});

test.describe("남의 데이터 접근 (계정 두 개)", () => {
    test.skip(!accountA || !accountB, "QA_LOGIN_ID_B와 QA_PASSWORD_B까지 있어야 실행합니다.");

    test("B는 A의 대화를 볼 수도 지울 수도 없고, A의 맛집을 지울 수 없다", async ({ browser }) => {
        const contextA = await browser.newContext();
        const contextB = await browser.newContext();
        const pageA = await contextA.newPage();
        const pageB = await contextB.newPage();
        try {
            await login(pageA, accountA);
            await login(pageB, accountB);

            // A의 대화 (없으면 이 부분은 건너뛴다: 대화를 만들려면 OpenAI 비용이 든다)
            const listA = await apiInPage(pageA, "GET", "/api/agent/conversations?page=0&size=5");
            expect(listA.status).toBe(200);
            const conversation = (listA.body.conversations || [])[0];
            if (conversation) {
                const readByB = await apiInPage(pageB, "GET", `/api/agent/conversations/${conversation.id}`);
                expect(readByB.status, "B가 A의 대화를 읽으면 404").toBe(404);
                const deleteByB = await apiInPage(pageB, "DELETE", `/api/agent/conversations/${conversation.id}`);
                expect(deleteByB.status, "B가 A의 대화를 지우면 404").toBe(404);
                const stillThere = await apiInPage(pageA, "GET", `/api/agent/conversations/${conversation.id}`);
                expect(stillThere.status, "A의 대화는 그대로").toBe(200);
                const reportByB = await pageB.request.get(`/api/agent/conversations/${conversation.id}`);
                expect(reportByB.status()).toBe(404);
            } else {
                console.log("[참고] 계정 A에 저장된 대화가 없어 대화 접근 검사는 건너뜁니다. 스모크(7번)를 QA_KEEP_CONVERSATION=1로 먼저 돌리면 됩니다.");
            }

            // A의 맛집 (있을 때만). B가 지우면 403, B의 '내 맛집'에는 없다
            const mineA = await apiInPage(pageA, "GET", "/api/restaurants?scope=mine");
            expect(mineA.status).toBe(200);
            const restaurant = (mineA.body || [])[0];
            if (restaurant) {
                const deleteByB = await apiInPage(pageB, "DELETE", `/api/restaurants/${restaurant.id}`);
                expect(deleteByB.status, "B가 A의 맛집을 지우면 403").toBe(403);
                const mineB = await apiInPage(pageB, "GET", "/api/restaurants?scope=mine");
                expect((mineB.body || []).some((item) => item.id === restaurant.id), "B의 '내 맛집'에 A의 맛집이 없다").toBeFalsy();
                const allForB = await apiInPage(pageB, "GET", "/api/restaurants?scope=all");
                const seenByB = (allForB.body || []).find((item) => item.id === restaurant.id);
                expect(seenByB && seenByB.mine, "전체 목록에서 A의 맛집은 B에게 mine=false").toBeFalsy();
            } else {
                console.log("[참고] 계정 A가 등록한 맛집이 없어 맛집 접근 검사는 건너뜁니다.");
            }

            // A의 찜은 B의 찜 목록에 섞이지 않는다 (목록 조회만)
            const favoritesB = await apiInPage(pageB, "GET", "/api/accommodations/favorites");
            expect(favoritesB.status).toBe(200);
        } finally {
            await contextA.close();
            await contextB.close();
        }
    });
});
