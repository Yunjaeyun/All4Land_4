// 화면 크기별 확인 (읽기 전용, 로그인 없음). 지난 보고서의 C-2(모바일 폭 375px)를 자동으로 볼 수 있는 부분만 다룬다.
// 실제 기기(iOS Safari의 PDF 저장 등)는 qa/ops/compatibility-checklist.md로 사람이 확인한다.
const { test, expect } = require("@playwright/test");
const { openMenu, waitForMapReady } = require("./helpers");

const SIZES = [
    { label: "모바일 375x667", width: 375, height: 667, mobile: true },
    { label: "모바일 가로 667x375", width: 667, height: 375, mobile: true },
    { label: "태블릿 768x1024", width: 768, height: 1024, mobile: false },
    { label: "노트북 1366x768", width: 1366, height: 768, mobile: false },
    { label: "데스크톱 1920x1080", width: 1920, height: 1080, mobile: false }
];

for (const size of SIZES) {
    test.describe(size.label, () => {
        test.use({ viewport: { width: size.width, height: size.height } });

        test("지도와 패널이 뜨고 가로로 넘치지 않는다", async ({ page }) => {
            await page.goto("/map");
            await waitForMapReady(page);

            // 페이지 전체가 가로로 스크롤되면 안 된다 (메뉴 줄만 안에서 가로 스크롤)
            const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
            expect(overflow, "문서 가로 넘침(px)").toBeLessThanOrEqual(1);

            // mobile.js: 720px 이하에서는 패널이 하단 시트가 되고 손잡이가 보인다
            const handle = page.locator("#accommodation-panel > .sheet-handle");
            await expect(handle).toHaveCount(1);
            if (size.mobile && size.width <= 720) await expect(handle).toBeVisible();
            else await expect(handle).toBeHidden();

            // 다섯 메뉴 모두 열린다 (모바일에서는 메뉴 줄이 가로 스크롤돼 뒤쪽 메뉴가 화면에 들어온다)
            for (const menu of ["map", "restaurant", "custom-layer", "agent-chat", "accommodation"]) {
                await openMenu(page, menu);
                const button = page.locator(`.app-nav [data-menu="${menu}"]`);
                await expect(button).toHaveAttribute("aria-pressed", "true");
                await expect(button).toBeInViewport();
            }

            // 패널이 화면 밖으로 나가지 않는다
            const box = await page.locator("#accommodation-panel").boundingBox();
            expect(box.x, "패널 왼쪽").toBeGreaterThanOrEqual(-1);
            expect(box.x + box.width, "패널 오른쪽").toBeLessThanOrEqual(size.width + 1);
        });
    });
}
