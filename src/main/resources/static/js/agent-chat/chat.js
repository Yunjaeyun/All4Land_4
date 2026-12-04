/* AI 분석(GeoAgent) 채팅 패널. 질문을 Spring 중계(/api/agent/chat/stream)로 보내고
 * 단계(tool_start/tool_end) → 답변 조각(token) → 완료(done)를 차례로 그린다.
 * 지도 강조는 "agent-chat:highlight" 이벤트로 map.html에 맡긴다 (js/agent-chat/highlight.js).
 * 5일 차: 질문·답변은 Spring이 저장한다. "내 대화" 목록에서 고르면 메시지와 지도 강조를 복원하고,
 * 새로고침하면 마지막 대화(sessionStorage의 대화 ID)를 다시 불러온다 (js/agent-chat/history.js). */
(() => {
    const ENDPOINT = "/api/agent/chat/stream";
    const SESSION_KEY = "geoagent.sessionId";
    const INDICATOR_SOURCES = "data.police.uk 2024 범죄 · ONS 2024 인구 · OS Open Greenspace · Kaggle Airbnb";
    const TOOL_INFO = {
        get_indicator_definitions: { title: "지표 정의 확인", source: "지표 설명·등급 기준 (" + INDICATOR_SOURCES + ")" },
        search_lsoas: { title: "동네(LSOA) 조건 검색", source: INDICATOR_SOURCES },
        get_lsoa_detail: { title: "동네(LSOA) 상세 지표", source: INDICATOR_SOURCES },
        summarize_boroughs: { title: "자치구 비교", source: INDICATOR_SOURCES },
        search_accommodations: { title: "숙소 검색", source: "Kaggle London Airbnb 숙소 목록" }
    };

    /** 도구 인자를 "sort=crimeRate · limit=3"처럼 짧게 보여준다. */
    function formatArgs(args) {
        if (!args || typeof args !== "object") return "";
        return Object.entries(args)
            .filter(([, value]) => value !== null && value !== undefined && value !== "")
            .map(([key, value]) => `${key}=${Array.isArray(value) ? value.join(",") : typeof value === "object" ? JSON.stringify(value) : value}`)
            .join(" · ");
    }

    /**
     * 근거 목록을 만든다. 스트림에서 받은 단계(steps: tool_start/tool_end 짝)를 우선 쓰고,
     * 단계가 없으면 done.tool_calls만으로 만든다. 반환: [{ name, title, args, summary, ok, source }]
     */
    function buildEvidence(steps, toolCalls) {
        const base = steps && steps.length
            ? steps
            : (toolCalls || []).map((call) => ({ name: call.name, args: call.args, ok: true, summary: "" }));
        return base.map((step) => {
            const info = TOOL_INFO[step.name] || { title: step.name, source: "공간 데이터 API" };
            return {
                name: step.name,
                title: info.title,
                args: formatArgs(step.args),
                summary: step.summary || "",
                ok: step.ok !== false,
                source: info.source
            };
        });
    }

    /** **굵게**만 살리고 나머지는 글자 그대로 넣는다 (innerHTML을 쓰지 않아 답변 내용이 HTML로 해석되지 않는다). */
    function renderAnswer(element, text) {
        element.replaceChildren();
        String(text || "").split(/(\*\*[^*\n]+\*\*)/).forEach((part) => {
            if (!part) return;
            if (part.startsWith("**") && part.endsWith("**") && part.length > 4) {
                const strong = document.createElement("strong");
                strong.textContent = part.slice(2, -2);
                element.append(strong);
            } else {
                element.append(document.createTextNode(part));
            }
        });
    }

    const api = { formatArgs, buildEvidence, TOOL_INFO };
    if (typeof window !== "undefined") window.AgentChatView = api;
    if (typeof module !== "undefined" && module.exports) module.exports = api;

    const panel = typeof document !== "undefined" ? document.getElementById("agent-chat-panel") : null;
    if (!panel) return;

    const form = document.getElementById("agent-chat-form");
    const input = document.getElementById("agent-chat-input");
    const sendButton = document.getElementById("agent-chat-send");
    const stopButton = document.getElementById("agent-chat-stop");
    const resetButton = document.getElementById("agent-chat-reset");
    const clearMapButton = document.getElementById("agent-chat-clear-map");
    const log = document.getElementById("agent-chat-log");
    const loginNotice = document.getElementById("agent-chat-login");
    const examples = [...panel.querySelectorAll(".agent-chat-example")];
    const loggedIn = panel.dataset.loggedIn === "true";
    const historyBox = document.getElementById("agent-chat-history");
    const historyList = document.getElementById("agent-chat-conversations");
    const historyCount = document.getElementById("agent-chat-history-count");
    const historyStatus = document.getElementById("agent-chat-history-status");
    const History = window.AgentChatHistory;
    const RECENT_CONVERSATIONS = 10;
    let controller = null;
    let restoring = false;

    function readSession() {
        try { return sessionStorage.getItem(SESSION_KEY); } catch (ignored) { return null; }
    }
    function writeSession(value) {
        try {
            if (value) sessionStorage.setItem(SESSION_KEY, value);
            else sessionStorage.removeItem(SESSION_KEY);
        } catch (ignored) { /* 저장 못 해도 이번 화면에서는 변수로 이어간다 */ }
    }
    let sessionId = readSession();

    function setBusy(busy) {
        input.disabled = busy || !loggedIn;
        sendButton.disabled = busy || !loggedIn;
        resetButton.disabled = busy;
        examples.forEach((button) => { button.disabled = busy || !loggedIn; });
        historyList.querySelectorAll("button").forEach((button) => { button.disabled = busy; });
        stopButton.hidden = !busy;
    }

    function highlight(lsoaCodes, boroughs, fit = true) {
        window.dispatchEvent(new CustomEvent("agent-chat:highlight", { detail: { lsoaCodes, boroughs, fit } }));
        clearMapButton.hidden = !(lsoaCodes.length || boroughs.length);
    }

    function createTurn(question, { scroll = true } = {}) {
        const turn = document.createElement("div");
        turn.className = "agent-turn";
        const questionEl = document.createElement("p");
        questionEl.className = "agent-question";
        questionEl.textContent = question;
        const stepsEl = document.createElement("ol");
        stepsEl.className = "agent-steps";
        stepsEl.setAttribute("aria-label", "분석 단계");
        const answerEl = document.createElement("div");
        answerEl.className = "agent-answer pending";
        answerEl.textContent = "질문을 보내는 중…";
        turn.append(questionEl, stepsEl, answerEl);
        if (!question) questionEl.hidden = true;
        log.append(turn);
        if (scroll) turn.scrollIntoView({ block: "end", behavior: "smooth" });
        return { turn, stepsEl, answerEl, steps: new Map(), tokens: "" };
    }

    function stepFor(view, id) {
        let entry = view.steps.get(id);
        if (!entry) {
            const item = document.createElement("li");
            item.className = "agent-step running";
            const icon = document.createElement("span");
            icon.className = "agent-step-icon";
            icon.setAttribute("aria-hidden", "true");
            const text = document.createElement("span");
            item.append(icon, text);
            view.stepsEl.append(item);
            entry = { item, icon, text, data: { id } };
            view.steps.set(id, entry);
        }
        return entry;
    }

    function renderMapRow(view, done) {
        const lsoaCodes = done.lsoa_codes || [];
        const boroughs = done.boroughs || [];
        if (!lsoaCodes.length && !boroughs.length) return;
        const row = document.createElement("div");
        row.className = "agent-map-row";
        const swatch = document.createElement("span");
        swatch.className = "swatch";
        const text = document.createElement("span");
        const parts = [];
        if (lsoaCodes.length) parts.push(`동네 ${lsoaCodes.length}곳`);
        if (boroughs.length) parts.push(`자치구 ${boroughs.length}곳`);
        text.textContent = `지도에 ${parts.join(" · ")} 강조`;
        const button = document.createElement("button");
        button.type = "button";
        button.className = "agent-map-show";
        button.textContent = "지도에서 보기";
        button.addEventListener("click", () => highlight(lsoaCodes, boroughs, true));
        row.append(swatch, text, button);
        view.turn.append(row);
    }

    function renderEvidence(view, done) {
        const evidence = buildEvidence([...view.steps.values()].map((entry) => entry.data), done.tool_calls);
        if (!evidence.length) return;
        const details = document.createElement("details");
        details.className = "agent-evidence";
        const summary = document.createElement("summary");
        summary.textContent = `근거 · 도구 ${evidence.length}번 사용`;
        const list = document.createElement("ul");
        evidence.forEach((entry) => {
            const item = document.createElement("li");
            const title = document.createElement("span");
            title.className = "tool-title";
            title.textContent = `${entry.ok ? "✓" : "⚠"} ${entry.title}${entry.summary ? ` — ${entry.summary}` : ""}`;
            item.append(title);
            if (entry.args) {
                const args = document.createElement("span");
                args.className = "tool-args";
                args.textContent = `${entry.name}(${entry.args})`;
                item.append(args);
            }
            const source = document.createElement("span");
            source.className = "tool-source";
            source.textContent = `출처: ${entry.source}`;
            item.append(source);
            list.append(item);
        });
        details.append(summary, list);
        view.turn.append(details);
    }

    // ---- 5일 차: 내 대화 목록 · 복원 ----

    function markActive() {
        historyList.querySelectorAll(".agent-conversation").forEach((item) => {
            item.classList.toggle("active", item.dataset.id === sessionId);
        });
    }

    function showHistoryStatus(text) {
        historyStatus.textContent = text || "";
        historyStatus.hidden = !text;
    }

    function renderConversationList(page) {
        const conversations = page.conversations || [];
        historyList.replaceChildren();
        conversations.forEach((conversation) => {
            const item = document.createElement("li");
            item.className = "agent-conversation";
            item.dataset.id = conversation.id;
            const open = document.createElement("button");
            open.type = "button";
            open.className = "agent-conversation-open";
            const title = document.createElement("span");
            title.className = "agent-conversation-title";
            title.textContent = conversation.title || "제목 없는 대화";
            const when = document.createElement("span");
            when.className = "agent-conversation-when";
            when.textContent = History.formatWhen(conversation.updated_at);
            open.append(title, when);
            open.title = conversation.title || "";
            open.addEventListener("click", () => restore(conversation.id));
            const remove = document.createElement("button");
            remove.type = "button";
            remove.className = "agent-conversation-delete";
            remove.textContent = "×";
            remove.setAttribute("aria-label", `대화 삭제: ${conversation.title || ""}`);
            remove.addEventListener("click", () => removeConversation(conversation));
            item.append(open, remove);
            historyList.append(item);
        });
        historyCount.textContent = conversations.length ? `${conversations.length}${page.has_next ? "+" : ""}` : "";
        historyBox.hidden = false;
        showHistoryStatus(conversations.length ? "" : "아직 저장된 대화가 없어요. 질문하면 여기에 남아요.");
        markActive();
    }

    async function refreshConversations() {
        if (!loggedIn || !History) return;
        try {
            renderConversationList(await History.listConversations({ size: RECENT_CONVERSATIONS }));
        } catch (error) {
            historyBox.hidden = false;
            showHistoryStatus(error.message);
        }
    }

    function renderStoredTurn(stored) {
        const view = createTurn(stored.question, { scroll: false });
        const answer = stored.answer;
        if (!answer) {
            view.answerEl.className = "agent-answer error";
            view.answerEl.textContent = "답변이 저장되지 않았어요.";
            return;
        }
        if (answer.status === "error") {
            view.answerEl.className = "agent-answer error";
            view.answerEl.textContent = answer.content || "답변을 만들지 못했어요.";
            return;
        }
        view.answerEl.className = "agent-answer";
        renderAnswer(view.answerEl, answer.content || "답변이 비어 있어요.");
        renderMapRow(view, answer);
        renderEvidence(view, answer);
    }

    /** 저장된 대화를 불러와 기록·지도 강조를 다시 그린다. 없으면(지웠거나 남의 대화) 새 대화로 둔다. */
    async function restore(id, { quiet = false } = {}) {
        if (!loggedIn || !History || controller || restoring) return;
        restoring = true;
        setBusy(true);
        try {
            const conversation = await History.getConversation(id);
            if (!conversation) {
                if (id === sessionId) {
                    sessionId = null;
                    writeSession(null);
                }
                if (!quiet) showHistoryStatus("이 대화를 찾을 수 없어요. 지워졌을 수 있어요.");
                markActive();
                return;
            }
            sessionId = conversation.id;
            writeSession(sessionId);
            log.replaceChildren();
            const turns = History.toTurns(conversation.messages);
            turns.forEach(renderStoredTurn);
            const last = History.lastHighlight(turns);
            highlight(last.lsoaCodes, last.boroughs, !quiet);
            log.lastElementChild?.scrollIntoView({ block: "end" });
            markActive();
        } catch (error) {
            if (!quiet) showHistoryStatus(error.message);
        } finally {
            restoring = false;
            setBusy(false);
        }
    }

    function startNewConversation() {
        sessionId = null;
        writeSession(null);
        log.replaceChildren();
        highlight([], [], false);
        markActive();
    }

    async function removeConversation(conversation) {
        if (controller || !window.confirm(`"${conversation.title || "이 대화"}"를 지울까요? 되돌릴 수 없어요.`)) return;
        try {
            await History.deleteConversation(conversation.id, { headers: window.csrfHeaders ? window.csrfHeaders() : {} });
            if (conversation.id === sessionId) startNewConversation();
        } catch (error) {
            showHistoryStatus(error.status === 403 ? "보안 토큰이 만료됐어요. 새로고침해 주세요." : error.message);
            return;
        }
        refreshConversations();
    }

    async function ask(question) {
        const message = question.trim();
        if (!message || controller || !loggedIn) return;
        input.value = "";
        setBusy(true);
        const view = createTurn(message);
        controller = new AbortController();
        const handlers = {
            session(data) {
                sessionId = data.session_id;
                writeSession(sessionId);
                view.answerEl.textContent = "분석을 시작했어요…";
            },
            tool_start(data) {
                // 도구를 부르기 전에 모델이 쓴 문장이 토큰으로 섞였으면 지운다 (명세 4장)
                view.tokens = "";
                view.answerEl.className = "agent-answer pending";
                view.answerEl.textContent = "데이터를 찾는 중…";
                const entry = stepFor(view, data.id);
                Object.assign(entry.data, { name: data.name, args: data.args, label: data.label });
                entry.item.className = "agent-step running";
                entry.text.textContent = data.label || "도구 실행 중";
            },
            tool_end(data) {
                const entry = stepFor(view, data.id);
                Object.assign(entry.data, { name: data.name, ok: data.ok, summary: data.summary, error: data.error });
                entry.item.className = `agent-step ${data.ok ? "ok" : "fail"}`;
                entry.icon.textContent = data.ok ? "✓" : "⚠";
                entry.text.textContent = data.summary || entry.text.textContent;
            },
            token(data) {
                view.tokens += data.text || "";
                view.answerEl.className = "agent-answer";
                view.answerEl.textContent = view.tokens;
            },
            done(data) {
                view.answerEl.className = "agent-answer";
                renderAnswer(view.answerEl, data.answer || view.tokens || "답변이 비어 있어요.");
                if (data.session_id) {
                    sessionId = data.session_id;
                    writeSession(sessionId);
                }
                renderMapRow(view, data);
                renderEvidence(view, data);
                highlight(data.lsoa_codes || [], data.boroughs || [], true);
            },
            error(data) {
                view.answerEl.className = "agent-answer error";
                view.answerEl.textContent = data.message || "답변을 만들지 못했어요. 잠시 후 다시 시도해 주세요.";
                view.steps.forEach((entry) => {
                    if (entry.item.classList.contains("running")) entry.item.className = "agent-step fail";
                });
            }
        };
        try {
            await window.AgentChatStream.streamChat({
                url: ENDPOINT,
                body: { message, session_id: sessionId || undefined },
                headers: window.csrfHeaders ? window.csrfHeaders() : {},
                signal: controller.signal
            }, handlers);
        } finally {
            controller = null;
            setBusy(false);
            refreshConversations();
            view.turn.scrollIntoView({ block: "end", behavior: "smooth" });
            if (window.matchMedia("(min-width: 721px)").matches) input.focus();
        }
    }

    form.addEventListener("submit", (event) => {
        event.preventDefault();
        ask(input.value);
    });
    input.addEventListener("keydown", (event) => {
        // Enter는 보내기, Shift+Enter는 줄바꿈. 한글 조합 중 Enter는 무시한다
        if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
            event.preventDefault();
            ask(input.value);
        }
    });
    examples.forEach((button) => button.addEventListener("click", () => ask(button.textContent)));
    stopButton.addEventListener("click", () => { if (controller) controller.abort(); });
    resetButton.addEventListener("click", () => {
        startNewConversation();
        input.focus();
    });
    clearMapButton.addEventListener("click", () => highlight([], [], false));

    loginNotice.hidden = loggedIn;
    setBusy(false);
    if (loggedIn) {
        // 새로고침하면 마지막 대화를 다시 보여준다 (지도 이동은 하지 않고 강조만)
        refreshConversations().then(() => { if (sessionId) restore(sessionId, { quiet: true }); });
    }
})();
