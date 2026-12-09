// SafeStay London E2E 설정. 비밀값은 환경변수로만 받는다 (README.md).
//   BASE_URL        대상 주소. 기본 http://localhost:8080 (운영이면 http://<VM 외부 IP>)
//   QA_BROWSERS     쉼표로 나눈 브라우저: chromium(기본), msedge, webkit, firefox
//   QA_SLOWMO       동작 사이 지연(ms). 눈으로 볼 때만
const { defineConfig, devices } = require("@playwright/test");

const BASE_URL = (process.env.BASE_URL || "http://localhost:8080").replace(/\/+$/, "");

const BROWSERS = {
    chromium: { name: "chromium", use: { ...devices["Desktop Chrome"] } },
    msedge: { name: "msedge", use: { ...devices["Desktop Edge"], channel: "msedge" } },
    webkit: { name: "webkit", use: { ...devices["Desktop Safari"] } },
    firefox: { name: "firefox", use: { ...devices["Desktop Firefox"] } }
};

const wanted = (process.env.QA_BROWSERS || "chromium").split(",").map((name) => name.trim()).filter(Boolean);
const projects = wanted.map((name) => {
    if (!BROWSERS[name]) throw new Error(`QA_BROWSERS에 모르는 값: ${name} (가능: ${Object.keys(BROWSERS).join(", ")})`);
    return BROWSERS[name];
});

module.exports = defineConfig({
    testDir: "./tests",
    // 운영 서버(e2-micro)에 부담을 주지 않게 한 번에 하나씩만 돌린다. 계정·데이터도 하나를 같이 쓴다
    workers: 1,
    fullyParallel: false,
    retries: 0,
    forbidOnly: true,
    timeout: 120_000,
    expect: { timeout: 15_000 },
    reporter: [["list"], ["html", { open: "never", outputFolder: "playwright-report" }]],
    outputDir: "test-results",
    use: {
        baseURL: BASE_URL,
        locale: "ko-KR",
        timezoneId: "Asia/Seoul",
        viewport: { width: 1366, height: 820 },
        actionTimeout: 15_000,
        navigationTimeout: 45_000,
        trace: "retain-on-failure",
        screenshot: "only-on-failure",
        video: "off",
        launchOptions: { slowMo: Number(process.env.QA_SLOWMO || 0) }
    },
    projects
});
