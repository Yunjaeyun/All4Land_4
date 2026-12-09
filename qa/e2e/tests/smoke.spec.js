// E2E 스모크: 로그인 → 지도 로드 → 주제도 전환 → 숙소 검색 → 찜/해제 → 맛집 등록·삭제 → AI 질문 1개 → 로그아웃
// 지난 보고서의 SM-1, SM-2, S-1(일부), S-5(일부)에 해당한다 (docs/testing/qa-phase2-prep.md 대응표).
//
// 필요한 환경변수: BASE_URL, QA_LOGIN_ID, QA_PASSWORD
// 선택: QA_ALLOW_WRITE=1 (찜·맛집 등록까지 한다), QA_SKIP_AI=1 (AI 질문을 건너뛴다), QA_AI_QUESTION
const fs = require("node:fs");
const path = require("node:path");
const { test, expect } = require("@playwright/test");
const { QA_PREFIX, env, writeAllowed, aiAllowed, credentials, login, openMenu, waitForMapReady, cleanupRestaurants, parseSse, apiInPage, withAccountB } = require("./helpers");

const account = credentials();
// 빠른 경로(치안 에이전트 하나)로 가는 질문이라 싸고 빠르다. 자치구 3곳이 지도에 강조된다.
const AI_QUESTION = env("QA_AI_QUESTION") || "가장 안전한 자치구 3곳은 어디야?";
const AI_TIMEOUT = 310_000; // Spring 스트림 제한(기본 300초)보다 조금 길게

test.describe.serial("스모크: 주요 기능 한 바퀴", () => {
    test.skip(!account, "QA_LOGIN_ID와 QA_PASSWORD 환경변수가 필요합니다.");

    /** @type {import('@playwright/test').Page} */
    let page;
    const consoleErrors = [];

    test.beforeAll(async ({ browser }) => {
        page = await browser.newPage();
        page.on("console", (message) => {
            if (message.type() === "error") consoleErrors.push(message.text());
        });
        page.on("pageerror", (error) => consoleErrors.push(`pageerror: ${error.message}`));
    });

    test.afterAll(async () => {
        if (!page) return;
        // 중간에 실패해도 만든 맛집이 남지 않게 한 번 더 정리한다 (로그아웃 뒤면 401이라 아무 일도 없다)
        if (writeAllowed() && !page.isClosed() && /\/map/.test(page.url())) {
            const removed = await cleanupRestaurants(page);
            if (removed.length) console.log("[정리] 남아 있던 QA 맛집 삭제:", JSON.stringify(removed));
        }
        if (consoleErrors.length) console.log(`[참고] 브라우저 콘솔 오류 ${consoleErrors.length}건:\n- ${consoleErrors.slice(0, 20).join("\n- ")}`);
        await page.close();
    });

    test("1. 로그인하면 지도 화면으로 간다", async () => {
        await login(page, account);
        await expect(page).toHaveTitle(/SafeStay London/);
        await expect(page.locator(".app-account span").first()).toContainText("님");
    });

    test("2. 지도와 주제도 데이터가 뜬다", async () => {
        await waitForMapReady(page);
        await openMenu(page, "map");
        // 기본 주제는 치안사건률. 범례 5칸과 자치구 순위(33곳)가 채워진다
        await expect(page.locator("#theme-safety")).toBeChecked();
        await expect(page.locator("#legend-heading")).toHaveText("인구 1,000명당 연간 범죄 발생");
        await expect(page.locator("#legend-items .legend-item")).toHaveCount(5);
        await expect(page.locator("#rank-heading")).toContainText("안전한 곳부터");
        await expect(page.locator("#borough-rank li")).toHaveCount(33);
    });

    test("3. 주제도를 바꾸면 범례와 순위가 바뀐다", async () => {
        const themes = [
            { id: "theme-accommodation", heading: "Airbnb 숙소 중위 총가격", rank: "저렴한 곳부터" },
            { id: "theme-population", heading: "인구밀도", rank: "인구 많은 곳부터" },
            { id: "theme-greenspace", heading: "공개녹지 면적비율", rank: "녹지 많은 곳부터" },
            { id: "theme-safety", heading: "인구 1,000명당 연간 범죄 발생", rank: "안전한 곳부터" }
        ];
        for (const theme of themes) {
            await page.locator(`#${theme.id}`).check();
            await expect(page.locator("#legend-heading")).toHaveText(theme.heading);
            await expect(page.locator("#rank-heading")).toContainText(theme.rank);
            await expect(page.locator("#legend-items .legend-item")).toHaveCount(5);
            // 한 번에 하나만 켜진다
            await expect(page.locator(".theme-list input[data-theme]:checked")).toHaveCount(1);
            await expect(page.locator("#borough-rank li").first()).toBeVisible();
        }
        // 켜진 주제를 끄면 범례와 순위가 사라진다
        await page.locator("#theme-safety").uncheck();
        await expect(page.locator("#legend")).toBeHidden();
        await expect(page.locator("#rank-section")).toBeHidden();
        await page.locator("#theme-safety").check();
        await expect(page.locator("#legend")).toBeVisible();
    });

    test("4. 숙소를 자치구로 검색한다", async () => {
        await openMenu(page, "accommodation");
        await expect(page.locator("#accommodation-results")).toBeVisible();
        // 자치구 칩은 /api/accommodations/boroughs 로 채워진다 ("전체" + 자치구들)
        const camden = page.locator('#accommodation-boroughs button[data-borough="Camden"]');
        await expect(camden).toBeVisible();
        const [response] = await Promise.all([
            page.waitForResponse((res) => res.url().includes("/api/accommodations/search") && res.url().includes("keyword=Camden")),
            camden.click()
        ]);
        expect(response.status(), "숙소 검색 응답").toBe(200);
        const body = await response.json();
        expect(Array.isArray(body.items) && body.items.length > 0, "Camden 숙소가 1개 이상").toBeTruthy();
        await expect(camden).toHaveAttribute("aria-pressed", "true");
        await expect(page.locator("#accommodation-list li.acc-card").first()).toBeVisible();
        await expect(page.locator("#accommodation-count")).toHaveText(/\d+곳/);
        await expect(page.locator("#accommodation-empty")).toBeHidden();
        await expect(page.locator("#accommodation-message")).toBeHidden();
        // 카드에 가격(£)과 치안 표시(●)가 있다
        const first = page.locator("#accommodation-list li.acc-card").first();
        await expect(first.locator(".acc-price strong")).toContainText("£");
        await expect(first.locator(".acc-dots")).toContainText("●");
    });

    test("5. 숙소를 찜하고 해제한다", async ({ browser }) => {
        test.skip(!writeAllowed(), "QA_ALLOW_WRITE=1일 때만 찜을 바꿉니다 (DB에 기록이 남는 동작).");
        const scopeFavorites = page.locator("#accommodation-scope-favorites");
        await expect(scopeFavorites, "로그인 상태면 '찜한 숙소' 버튼이 켜져 있다").toBeEnabled();

        const card = page.locator("#accommodation-list li.acc-card").first();
        const heart = card.locator("button.acc-fav");
        const name = (await card.locator(".acc-body strong").textContent()).trim();
        // 이전 실행이 남긴 찜이 있으면 먼저 푼다
        if ((await heart.getAttribute("aria-pressed")) === "true") {
            await heart.click();
            await expect(heart).toHaveAttribute("aria-pressed", "false");
        }
        await heart.click();
        await expect(heart).toHaveAttribute("aria-pressed", "true");
        await expect(heart).toHaveAttribute("aria-label", `${name} 찜 해제`);
        await expect(page.locator("#accommodation-message")).toBeHidden();

        // 계정 B가 있으면: A의 찜이 B의 찜 목록에 섞이지 않는다 (보안 M-4-8)
        const mineA = await apiInPage(page, "GET", "/api/accommodations/favorites");
        expect(mineA.status).toBe(200);
        const favoriteIdsA = (Array.isArray(mineA.body) ? mineA.body : (mineA.body.items || [])).map((item) => item.id);
        expect(favoriteIdsA.length, "A의 찜 목록에 방금 찜한 숙소가 있다").toBeGreaterThan(0);
        const favoritesB = await withAccountB(browser, (pageB) => apiInPage(pageB, "GET", "/api/accommodations/favorites"));
        if (favoritesB) {
            expect(favoritesB.status).toBe(200);
            const idsB = (Array.isArray(favoritesB.body) ? favoritesB.body : (favoritesB.body.items || [])).map((item) => item.id);
            expect(idsB.filter((id) => favoriteIdsA.includes(id)), "B의 찜 목록에 A의 찜이 없다").toEqual([]);
            console.log(`[찜] A의 찜 ${JSON.stringify(favoriteIdsA)} · B의 찜 ${JSON.stringify(idsB)}`);
        }

        // '찜한 숙소' 범위에 나타난다
        await Promise.all([
            page.waitForResponse((res) => res.url().endsWith("/api/accommodations/favorites") && res.request().method() === "GET"),
            scopeFavorites.click()
        ]);
        await expect(page.locator("#accommodation-count")).toHaveText(/찜한 숙소 \d+곳/);
        const favoriteHeart = page.locator(`#accommodation-list button.acc-fav[aria-label="${name} 찜 해제"]`).first();
        await expect(favoriteHeart).toBeVisible();
        const before = await page.locator("#accommodation-list li.acc-card").count();

        // 해제하면 목록에서 바로 빠진다
        await favoriteHeart.click();
        await expect(page.locator("#accommodation-list li.acc-card")).toHaveCount(before - 1);

        // 전체 숙소로 돌아가면 하트가 꺼져 있다
        await page.locator("#accommodation-scope-all").click();
        await expect(page.locator("#accommodation-list li.acc-card").first()).toBeVisible();
        await expect(page.locator(`#accommodation-list button.acc-fav[aria-label="${name} 찜하기"]`).first()).toBeVisible();
    });

    test("6. 맛집을 등록하고 삭제한다", async ({ browser }) => {
        test.skip(!writeAllowed(), "QA_ALLOW_WRITE=1일 때만 맛집을 등록합니다 (운영 DB에 쓰는 동작).");
        // QA_XSS_NAME=1이면 이름에 HTML을 넣어 글자 그대로 보이는지 함께 본다 (보안 M-5-1, 지난 보고서 SEC-2). 실행되면 window.__qaXss가 생긴다
        const name = `${QA_PREFIX} ${new Date().toISOString().replace(/[-:.TZ]/g, "").slice(0, 14)}${env("QA_XSS_NAME") === "1" ? " <img src=x onerror=window.__qaXss=1>" : ""}`;
        await openMenu(page, "restaurant");
        const addButton = page.locator("#restaurant-add");
        await expect(addButton).toBeEnabled({ timeout: 30_000 });

        const form = page.locator("#restaurant-form");
        const message = page.locator("#restaurant-message");
        const mapBox = await page.locator("#map").boundingBox();
        // 왼쪽 패널(폭 340px)을 피해 지도 오른쪽을 누른다. 4번 검색 뒤라 지도는 Camden 근처다.
        // 기존 마커를 누르면 지도 클릭이 아니라 정보창이 열리므로, 폼이 안 뜨면 자리를 바꿔 다시 누른다.
        const spots = [[0.62, 0.50], [0.70, 0.42], [0.58, 0.62], [0.76, 0.56], [0.66, 0.34]];
        let saved = false;
        for (const [fx, fy] of spots) {
            if (await form.isHidden()) {
                if (await addButton.isEnabled()) await addButton.click();
                await expect(page.locator("#restaurant-hint")).toBeVisible();
            }
            await page.mouse.click(mapBox.x + mapBox.width * fx, mapBox.y + mapBox.height * fy);
            try {
                await expect(form).toBeVisible({ timeout: 4_000 });
            } catch (error) {
                continue; // 마커나 컨트롤을 눌렀다: 다음 자리로
            }
            await expect(page.locator("#restaurant-coords")).toContainText("위치");
            await form.locator('[name="name"]').fill(name);
            await form.locator('[name="address"]').fill("QA 자동 테스트 (곧 삭제됨)");
            await form.locator('[name="cuisineType"]').fill("QA");
            await form.locator('[name="rating"]').fill("4.5");
            const [response] = await Promise.all([
                page.waitForResponse((res) => res.url().endsWith("/api/restaurants") && res.request().method() === "POST"),
                page.locator("#restaurant-submit").click()
            ]);
            if (response.status() === 200 || response.status() === 201) {
                saved = true;
                break;
            }
            // 런던 LSOA 밖(강·경계 밖)이면 서버가 거절한다: 문구를 확인하고 다른 자리로
            await expect(message).toBeVisible();
            console.log(`[맛집] ${response.status()} 응답으로 저장 안 됨: ${await message.textContent()}`);
        }
        expect(saved, "지도 5곳 중 한 곳에는 맛집이 저장돼야 한다").toBeTruthy();

        await expect(message).toHaveText(`'${name}'을(를) 등록했습니다.`);
        await expect(form).toBeHidden();
        const firstItem = page.locator("#restaurant-list li").first();
        await expect(firstItem.locator("button.restaurant-item strong")).toHaveText(name);

        // 정보창: 치안 등급과 등록자가 보인다
        await firstItem.locator("button.restaurant-item").click();
        const info = page.locator(".restaurant-info");
        await expect(info.locator(".ri-safety")).toContainText(/치안 [1-5]등급/);
        await expect(info.locator(".ri-author")).toContainText("등록자");

        // 계정 B가 있으면: B는 A의 맛집을 지울 수 없고 B의 '내 맛집'에 없다 (S-2, 보안 M-4-5)
        const created = (await apiInPage(page, "GET", "/api/restaurants?scope=mine")).body.find((item) => item.name === name);
        expect(created, "방금 만든 맛집이 A의 '내 맛집' API에 있다").toBeTruthy();
        const other = await withAccountB(browser, async (pageB) => ({
            remove: await apiInPage(pageB, "DELETE", `/api/restaurants/${created.id}`),
            mine: await apiInPage(pageB, "GET", "/api/restaurants?scope=mine"),
            all: await apiInPage(pageB, "GET", "/api/restaurants?scope=all")
        }));
        if (other) {
            expect(other.remove.status, "B가 A의 맛집을 지우면 403").toBe(403);
            expect((other.mine.body || []).some((item) => item.id === created.id), "B의 '내 맛집'에 A의 맛집이 없다").toBeFalsy();
            const seen = (other.all.body || []).find((item) => item.id === created.id);
            expect(seen, "B의 전체 목록에는 A의 맛집이 보인다").toBeTruthy();
            expect(seen.mine, "B에게는 mine=false").toBeFalsy();
            console.log(`[맛집] id ${created.id}: B의 삭제 → ${other.remove.status}, B의 전체 목록 mine=${seen.mine}`);
        }
        // HTML이 든 이름이 실행되지 않았다 (목록·정보창을 그린 뒤)
        expect(await page.evaluate(() => window.__qaXss), "맛집 이름의 HTML이 실행되면 안 된다").toBeUndefined();
        await expect(page.locator("#restaurant-list img[src='x'], .restaurant-info img[src='x']")).toHaveCount(0);

        // '내 맛집'에도 나온다
        await page.locator("#restaurant-scope-mine").click();
        await expect(page.locator("#restaurant-list button.restaurant-item strong", { hasText: name })).toBeVisible();

        // 삭제 (확인 창은 수락)
        page.once("dialog", (dialog) => dialog.accept());
        const [deleteResponse] = await Promise.all([
            page.waitForResponse((res) => /\/api\/restaurants\/\d+$/.test(res.url()) && res.request().method() === "DELETE"),
            page.locator(`#restaurant-list button[aria-label="${name} 삭제"]`).click()
        ]);
        expect([200, 204]).toContain(deleteResponse.status());
        await expect(message).toHaveText(`'${name}'을(를) 삭제했습니다.`);
        await expect(page.locator("#restaurant-list button.restaurant-item strong", { hasText: name })).toHaveCount(0);
        await page.locator("#restaurant-scope-all").click();
    });

    test("7. AI 분석에 질문하면 단계 → 답 → 지도 강조가 나온다", async () => {
        test.skip(!aiAllowed(), "QA_SKIP_AI=1이라 AI 질문을 건너뜁니다.");
        test.setTimeout(AI_TIMEOUT + 60_000);
        await openMenu(page, "agent-chat");
        const input = page.locator("#agent-chat-input");
        await expect(input, "로그인 상태면 입력창이 켜져 있다").toBeEnabled();
        await expect(page.locator("#agent-chat-login")).toBeHidden();
        // 새 대화로 시작한다 (이전 대화가 복원돼 있을 수 있다)
        await page.locator("#agent-chat-reset").click();
        await expect(page.locator("#agent-chat-log .agent-turn")).toHaveCount(0);

        await input.fill(AI_QUESTION);
        const responsePromise = page.waitForResponse((res) => res.url().endsWith("/api/agent/chat/stream"));
        await page.locator("#agent-chat-send").click();

        const turn = page.locator("#agent-chat-log .agent-turn").last();
        await expect(turn.locator(".agent-question")).toHaveText(AI_QUESTION);
        // 진행 단계(질문 이해 → 숙소·치안 분석 → 답변 작성)와 멈추기 버튼
        await expect(turn.locator(".agent-progress-stages li")).toHaveCount(3);
        await expect(page.locator("#agent-chat-stop")).toBeVisible();

        const response = await responsePromise;
        expect(response.status(), "스트림 시작 응답 (429면 분당/하루 한도, 502/503이면 AI 서버 문제)").toBe(200);
        expect(response.headers()["content-type"] || "").toContain("text/event-stream");

        // 위임 줄 또는 도구 줄이 한 개 이상 생긴다
        await expect(turn.locator(".agent-steps li.agent-step").first()).toBeVisible({ timeout: 120_000 });

        // 끝날 때까지 기다린다: 멈추기 버튼이 사라지고 답변 칸이 pending이 아니다
        await expect(page.locator("#agent-chat-stop")).toBeHidden({ timeout: AI_TIMEOUT });
        const answer = turn.locator(".agent-answer");
        await expect(answer).not.toHaveClass(/pending/);
        await expect(answer, "답변이 오류 문구로 끝나면 안 된다").not.toHaveClass(/error/);
        const answerText = (await answer.innerText()).trim();
        expect(answerText.length, "답변 길이").toBeGreaterThan(20);
        expect(answerText, "한국어 답변").toMatch(/[가-힣]/);

        // 진행 줄이 모두 끝났다(running 없음), 근거 목록이 있다
        await expect(turn.locator(".agent-steps li.agent-step.running")).toHaveCount(0);
        await expect(turn.locator("details.agent-evidence summary")).toContainText(/근거 · 도구 \d+번 사용/);

        // 지도 강조: 지도 폴리곤은 캔버스라 DOM으로 볼 수 없다. 대신 강조 줄·'강조 지우기' 버튼·done 이벤트 값으로 확인한다
        await expect(turn.locator(".agent-map-row")).toContainText(/지도에 .*강조/);
        await expect(page.locator("#agent-chat-clear-map")).toBeVisible();

        // SSE 본문을 저장해 두면 qa/ai-eval/evaluate.mjs로 채점할 수 있다
        let events = [];
        try {
            const raw = await response.text();
            events = parseSse(raw);
            const outDir = path.join(__dirname, "..", "test-results");
            fs.mkdirSync(outDir, { recursive: true });
            fs.writeFileSync(path.join(outDir, "ai-smoke.sse"), raw, "utf8");
        } catch (error) {
            console.warn("[참고] SSE 본문을 읽지 못했습니다(브라우저에 따라 스트림 본문을 다시 읽을 수 없음):", error.message);
        }
        if (events.length) {
            const names = events.map((item) => item.event);
            expect(names[0], "첫 이벤트").toBe("session");
            expect(names[names.length - 1], "마지막 이벤트").toBe("done");
            const done = events[events.length - 1].data;
            expect((done.lsoa_codes || []).length + (done.boroughs || []).length, "강조할 구역 수").toBeGreaterThan(0);
            expect((done.tool_calls || []).length, "실행된 도구 수").toBeGreaterThan(0);
            console.log(`[AI] 이벤트 ${events.length}개, 도구 ${done.tool_calls.length}번, 토큰 ${done.usage ? done.usage.total_tokens : "기록 없음"}`);
        }

        // 사용량 띠가 갱신된다 (10일 차)
        await expect(page.locator("#agent-chat-usage")).toBeVisible();

        // 강조 지우기
        await page.locator("#agent-chat-clear-map").click();
        await expect(page.locator("#agent-chat-clear-map")).toBeHidden();

        // 만든 대화를 지운다 (하루 질문 수는 줄지 않는다). 남기려면 QA_KEEP_CONVERSATION=1
        if (env("QA_KEEP_CONVERSATION") !== "1") {
            await page.locator("#agent-chat-history summary").click();
            const active = page.locator("#agent-chat-conversations li.agent-conversation.active");
            await expect(active).toHaveCount(1);
            page.once("dialog", (dialog) => dialog.accept());
            await Promise.all([
                page.waitForResponse((res) => res.url().includes("/api/agent/conversations/") && res.request().method() === "DELETE"),
                active.locator("button.agent-conversation-delete").click()
            ]);
            await expect(page.locator("#agent-chat-log .agent-turn")).toHaveCount(0);
        }
    });

    test("8. 로그아웃하면 로그인 전 화면으로 돌아간다", async () => {
        await Promise.all([
            page.waitForURL((url) => url.pathname === "/"),
            page.locator(".app-account form[action$='/logout'] button").click()
        ]);
        await page.goto("/map");
        await expect(page.locator(".app-account a[href$='/login']")).toBeVisible();
        // 로그인 전용 API는 401
        const favorites = await page.request.get("/api/accommodations/favorites");
        expect(favorites.status()).toBe(401);
        // AI 분석 패널은 로그인 안내를 보여주고 입력창이 꺼져 있다
        await openMenu(page, "agent-chat");
        await expect(page.locator("#agent-chat-login")).toBeVisible();
        await expect(page.locator("#agent-chat-input")).toBeDisabled();
    });
});
