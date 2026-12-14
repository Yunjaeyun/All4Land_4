/* AI 분석 로딩 표시 (9일 차): 단계(질문 이해 → 숙소·치안 분석 → 답변 작성)와 예상 남은 시간.
 *
 * 예상 시간은 이 브라우저에서 최근에 받은 실제 응답의 "첫 글자까지 걸린 시간"으로 정한다(localStorage, 최근 10번).
 * - 경로별로 따로 모은다: fast(전문 에이전트 하나가 바로 답함, agent_start id가 "fast-"로 시작) / full(오케스트레이터가 나눠 맡기고 합침).
 * - 경로를 모를 때(첫 agent_start 전)는 두 경로 기록을 합친 중앙값, 기록이 없으면 기본값(8·9일 차 실측 기준).
 * - 예상을 넘기면 "조금 더 걸리고 있어요". 첫 글자가 오면 로딩 표시는 사라진다(chat.js가 답변 칸을 글로 바꿈).
 * 저장소를 쓸 수 없으면(사생활 보호 모드 등) 기본값으로 동작한다. */
(() => {
    const STORAGE_KEY = "geoagent.recentDurations";
    const MAX_SAMPLES = 10;
    // 기록이 없을 때 쓰는 값(ms). 9일 차 개선 뒤 첫 글자까지 실측(빠른 경로 5~31초, 보통 경로 59초)을 넉넉히 올렸다
    const DEFAULT_MS = { fast: 15000, full: 60000, any: 20000 };
    const STAGES = ["질문 이해", "숙소·치안 분석", "답변 작성"];
    const MASCOT = "/images/agent-chat/mascot.svg";

    function emptyStore() { return { fast: [], full: [] }; }

    function readStore(storage) {
        try {
            const raw = storage && storage.getItem(STORAGE_KEY);
            const parsed = raw ? JSON.parse(raw) : null;
            const store = emptyStore();
            if (parsed && typeof parsed === "object") {
                ["fast", "full"].forEach((kind) => {
                    if (Array.isArray(parsed[kind])) store[kind] = parsed[kind].filter((ms) => Number.isFinite(ms) && ms > 0).slice(-MAX_SAMPLES);
                });
            }
            return store;
        } catch (ignored) {
            return emptyStore();
        }
    }

    /** 첫 글자까지 걸린 시간 하나를 기록한다. 너무 짧거나(0) 긴(10분 넘음) 값은 버린다. 돌려주는 값: 갱신된 기록. */
    function record(storage, kind, ms) {
        const store = readStore(storage);
        if (!(kind in store) || !Number.isFinite(ms) || ms <= 0 || ms > 600000) return store;
        store[kind] = [...store[kind], Math.round(ms)].slice(-MAX_SAMPLES);
        try { if (storage) storage.setItem(STORAGE_KEY, JSON.stringify(store)); } catch (ignored) { /* 저장 못 하면 이번만 기본값 */ }
        return store;
    }

    function median(values) {
        if (!values.length) return null;
        const sorted = [...values].sort((a, b) => a - b);
        const mid = Math.floor(sorted.length / 2);
        return sorted.length % 2 ? sorted[mid] : Math.round((sorted[mid - 1] + sorted[mid]) / 2);
    }

    /** kind: "fast" | "full" | null(모름). 그 경로 기록의 중앙값 → (모르면) 전체 중앙값 → 기본값. */
    function estimateMs(store, kind) {
        const own = kind && store[kind] ? median(store[kind]) : null;
        if (own) return own;
        if (!kind) {
            const all = median([...store.fast, ...store.full]);
            if (all) return all;
        }
        return DEFAULT_MS[kind || "any"];
    }

    /** agent_start의 id로 경로를 안다: 빠른 경로는 서버가 "fast-…" id를 쓴다. */
    function kindOfAgentStart(id) {
        return String(id || "").startsWith("fast-") ? "fast" : "full";
    }

    /** "약 25초 남음" / "약 1분 10초 남음" / 넘으면 "조금 더 걸리고 있어요". 10초 이상은 5초 단위로 올려 숫자가 덜 떨린다. */
    function remainingText(elapsedMs, estimate) {
        const left = Math.ceil((estimate - elapsedMs) / 1000);
        if (left <= 0) return "조금 더 걸리고 있어요";
        const seconds = left >= 10 ? Math.ceil(left / 5) * 5 : left;
        if (seconds < 60) return `약 ${seconds}초 남음`;
        const rest = seconds % 60;
        return rest ? `약 ${Math.floor(seconds / 60)}분 ${rest}초 남음` : `약 ${seconds / 60}분 남음`;
    }

    /** 지금 단계(0~2). started: 시작한 위임 수, running: 아직 안 끝난 위임 수. */
    function stageIndex(started, running) {
        if (!started) return 0;
        return running > 0 ? 1 : 2;
    }

    /**
     * 답변 칸(answerEl) 안에 로딩 표시를 그린다. 반환: { update(state), stop() }.
     * state: { started, running, kind }. 1초마다 남은 시간을 다시 쓴다(setInterval이 없으면 처음 한 번만).
     */
    function mount(answerEl, { storage, now = () => Date.now(), doc = document } = {}) {
        const startedAt = now();
        const store = readStore(storage);
        const state = { started: 0, running: 0, kind: null };

        const box = doc.createElement("div");
        box.className = "agent-progress";
        const mascot = doc.createElement("img");
        mascot.className = "agent-mascot thinking";
        mascot.src = MASCOT;
        mascot.alt = "";
        mascot.width = 40;
        mascot.height = 40;
        const body = doc.createElement("div");
        body.className = "agent-progress-body";
        const stages = doc.createElement("ol");
        stages.className = "agent-progress-stages";
        stages.setAttribute("aria-label", "진행 단계");
        const items = STAGES.map((label) => {
            const item = doc.createElement("li");
            item.textContent = label;
            stages.append(item);
            return item;
        });
        const time = doc.createElement("p");
        time.className = "agent-progress-time";
        time.setAttribute("aria-live", "off"); // 1초마다 바뀌므로 화면 읽기 프로그램이 매번 읽지 않게
        const dots = doc.createElement("span");
        dots.className = "agent-thinking-dots";
        dots.setAttribute("aria-hidden", "true");
        dots.append(doc.createElement("i"), doc.createElement("i"), doc.createElement("i"));
        body.append(stages, time);
        box.append(mascot, dots, body);
        answerEl.replaceChildren(box);

        function render() {
            const stage = stageIndex(state.started, state.running);
            items.forEach((item, index) => {
                item.className = index < stage ? "done" : index === stage ? "current" : "";
            });
            const elapsed = now() - startedAt;
            time.textContent = `${Math.floor(elapsed / 1000)}초 지남 · ${remainingText(elapsed, estimateMs(store, state.kind))}`;
        }
        render();
        const timer = typeof setInterval === "function" ? setInterval(render, 1000) : null;

        return {
            update(change) { Object.assign(state, change); render(); },
            elapsed() { return now() - startedAt; },
            kind() { return state.kind; },
            stop() { if (timer !== null) clearInterval(timer); }
        };
    }

    const api = { STORAGE_KEY, DEFAULT_MS, STAGES, readStore, record, estimateMs, kindOfAgentStart, remainingText, stageIndex, mount };
    if (typeof window !== "undefined") window.AgentChatProgress = api;
    if (typeof module !== "undefined" && module.exports) module.exports = api;
})();
