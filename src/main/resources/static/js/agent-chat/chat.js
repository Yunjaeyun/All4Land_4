/* AI 분석(GeoAgent) 채팅 패널. 질문을 Spring 중계(/api/agent/chat/stream)로 보내고
 * 단계(tool_start/tool_end) → 답변 조각(token) → 완료(done)를 차례로 그린다.
 * 지도 강조는 "agent-chat:highlight" 이벤트로 map.html에 맡긴다 (js/agent-chat/highlight.js).
 * 5일 차: 질문·답변은 Spring이 저장한다. "내 대화" 목록에서 고르면 메시지와 지도 강조를 복원하고,
 * 새로고침하면 마지막 대화(sessionStorage의 대화 ID)를 다시 불러온다 (js/agent-chat/history.js).
 * 6일 차: 기본 에이전트가 오케스트레이터다. agent_start/agent_end로 "치안 에이전트 · 맡은 일" 위임 줄을 만들고,
 * agent 필드가 붙은 tool_start/tool_end는 그 위임 줄 아래에 "치안 에이전트: 자치구 비교 중"으로 보여준다.
 * 7일 차: 답변을 안전한 마크다운(목록·표·굵게·코드, js/agent-chat/markdown.js)으로 그리고, "내 대화" 목록에 에이전트 이름을 보여준다.
 * 9일 차: 첫 글자가 오기 전까지 답변 칸에 로딩 표시(캐릭터 "핀이" + 단계 + 예상 남은 시간, js/agent-chat/progress.js)를 둔다.
 * 10일 차: 위쪽 띠에 오늘 남은 질문·오늘 쓴 토큰·예산 막대, 답변마다 쓴 토큰과 대략 비용(js/agent-chat/usage.js),
 *          답변마다 "PDF로 받기"(인쇄용 보고서 페이지 /agent-chat/report, js/agent-chat/report.js). */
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
    /** 저장된 기록(tool_calls의 agent)처럼 agent_start를 받지 못했을 때 쓰는 표시 이름. 스트림에서는 agent_start의 display_name을 쓴다. */
    const AGENT_NAMES = {
        "safety-agent": "치안 에이전트",
        "accommodation-agent": "숙소 에이전트",
        "geo-agent": "GeoAgent",
        orchestrator: "GeoAgent 오케스트레이터"
    };

    /** 에이전트 이름 → 화면 이름. names(스트림에서 받은 display_name) → AGENT_NAMES → 이름 그대로. 없으면 "". */
    function agentName(agent, names) {
        if (!agent) return "";
        return (names && names[agent]) || AGENT_NAMES[agent] || agent;
    }

    /** 진행 줄 문구. 전문 에이전트가 부른 도구면 "치안 에이전트: 자치구 비교 중"처럼 앞에 에이전트 이름을 붙인다. */
    function stepText(text, agent, names) {
        const who = agentName(agent, names);
        return who ? `${who}: ${text}` : text;
    }

    /**
     * (8일 차) 위임 줄에 보일 맡긴 일. 오케스트레이터는 전문 에이전트가 이전 대화를 못 보므로 task에 맥락을 길게 쓴다
     * (실제 질문에서 200자 넘게 옴). 진행 줄이 패널을 가득 채우지 않게 한 줄 요약만 보이고, 전체는 title(마우스 오버)로 둔다.
     */
    const TASK_PREVIEW = 60;
    function taskPreview(task) {
        const flat = String(task || "").replace(/\s+/g, " ").trim();
        if (!flat) return "작업 중";
        return flat.length > TASK_PREVIEW ? `${flat.slice(0, TASK_PREVIEW - 1).trimEnd()}…` : flat;
    }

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
     * 6일 차: 전문 에이전트가 부른 도구는 title 앞에 에이전트 이름이 붙고 agent(화면 이름) 필드가 생긴다.
     */
    function buildEvidence(steps, toolCalls, names) {
        const base = steps && steps.length
            ? steps
            : (toolCalls || []).map((call) => ({ name: call.name, args: call.args, ok: true, summary: "", agent: call.agent }));
        return base.map((step) => {
            const info = TOOL_INFO[step.name] || { title: step.name, source: "공간 데이터 API" };
            const entry = {
                name: step.name,
                title: stepText(info.title, step.agent, names),
                args: formatArgs(step.args),
                summary: step.summary || "",
                ok: step.ok !== false,
                source: info.source
            };
            if (step.agent) entry.agent = agentName(step.agent, names);
            return entry;
        });
    }

    /**
     * 답변 그리기. 7일 차: markdown.js가 있으면 목록·표·굵게·코드까지 허용 태그로만 그린다(innerHTML 없음).
     * 없으면(스크립트를 못 불러온 경우) 5일 차처럼 **굵게**만 살리고 나머지는 글자 그대로 넣는다.
     */
    function renderAnswer(element, text) {
        const markdown = typeof window !== "undefined" ? window.AgentChatMarkdown : null;
        if (markdown) {
            markdown.render(element, String(text || ""), element.ownerDocument || document);
            return;
        }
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

    /** "내 대화" 목록의 에이전트 표시. 기본 에이전트(오케스트레이터)는 표시하지 않아 목록을 짧게 둔다. 7일 차. */
    const DEFAULT_AGENT = "orchestrator";
    function conversationAgentLabel(agent) {
        if (!agent || agent === DEFAULT_AGENT) return "";
        return agentName(agent);
    }

    const api = { formatArgs, buildEvidence, agentName, stepText, taskPreview, conversationAgentLabel, TOOL_INFO, AGENT_NAMES };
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
    const Usage = window.AgentChatUsage;
    const Report = window.AgentChatReport;
    const usageStrip = document.getElementById("agent-chat-usage");
    const RECENT_CONVERSATIONS = 10;
    let pricing = null; // /api/agent/usage의 단가. 답변별 대략 비용에 쓴다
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
        // steps: 도구 줄(근거 목록에도 씀), agents: 위임 줄(6일 차), names: 에이전트 이름 → display_name
        return { turn, stepsEl, answerEl, steps: new Map(), agents: new Map(), names: {}, tokens: "" };
    }

    function stepItem(parent, extraClass = "") {
        const item = document.createElement("li");
        item.className = `agent-step running${extraClass}`;
        const icon = document.createElement("span");
        icon.className = "agent-step-icon";
        icon.setAttribute("aria-hidden", "true");
        const text = document.createElement("span");
        item.append(icon, text);
        parent.append(item);
        return { item, icon, text };
    }

    /** 줄 상태를 running → ok/fail로 바꾼다. agent-delegate·agent-substep 같은 모양 클래스는 남긴다. */
    function setState(item, state) {
        ["running", "ok", "fail"].forEach((name) => item.classList.toggle(name, name === state));
    }

    /** 도구 줄. 전문 에이전트의 도구는 그 에이전트 위임 줄 아래 목록에 넣는다(병렬로 섞여 와도 에이전트별로 모인다). */
    function stepFor(view, data) {
        const key = data.agent ? `${data.agent}:${data.id}` : data.id;
        let entry = view.steps.get(key);
        if (!entry) {
            const owner = data.agent ? [...view.agents.values()].reverse().find((a) => a.data.agent === data.agent) : null;
            entry = { ...stepItem(owner ? owner.sub : view.stepsEl, owner ? " agent-substep" : ""), data: { id: data.id, agent: data.agent } };
            view.steps.set(key, entry);
        }
        return entry;
    }

    /** 위임 줄 ("치안 에이전트 · 맡은 일"). 아래에 그 에이전트의 도구 줄 목록(sub)이 붙는다. */
    function agentStepFor(view, id) {
        let entry = view.agents.get(id);
        if (!entry) {
            const row = stepItem(view.stepsEl, " agent-delegate");
            const sub = document.createElement("ol");
            sub.className = "agent-substeps";
            row.item.append(sub);
            entry = { ...row, sub, data: { id } };
            view.agents.set(id, entry);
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

    // ---- 10일 차: 사용량 · PDF ----

    async function refreshUsage() {
        if (!loggedIn || !Usage || !usageStrip) return;
        try {
            const data = await Usage.fetchUsage();
            pricing = data.pricing || pricing;
            Usage.renderStrip(usageStrip, Usage.stripModel(data));
            log.querySelectorAll(".agent-usage-answer[data-pending-cost]").forEach((line) => {
                // 단가를 늦게 받았으면 이미 그린 답변 줄에 비용을 채운다
                line.textContent = Usage.answerLine(JSON.parse(line.dataset.usage), pricing) || line.textContent;
                line.removeAttribute("data-pending-cost");
            });
        } catch (ignored) {
            usageStrip.hidden = true; // 사용량을 못 불러와도 질문은 그대로 할 수 있다
        }
    }

    /** 답변 아래 작은 줄: "토큰 입력 2,400 · 출력 170 · 약 $0.0009" + "PDF로 받기". */
    function renderAnswerFooter(view, answer) {
        const footer = document.createElement("div");
        footer.className = "agent-answer-footer";
        const line = Usage ? Usage.answerLine(answer.usage, pricing) : null;
        if (line) {
            const usage = document.createElement("span");
            usage.className = "agent-usage-answer";
            usage.textContent = line;
            usage.title = "이 답변에 쓴 OpenAI 토큰(모든 단계 합계)과 설정한 단가로 계산한 대략 비용";
            if (!pricing) {
                usage.dataset.pendingCost = "true";
                usage.dataset.usage = JSON.stringify(answer.usage);
            }
            footer.append(usage);
        }
        if (Report && loggedIn) {
            const pdf = document.createElement("button");
            pdf.type = "button";
            pdf.className = "agent-pdf-button";
            pdf.textContent = "PDF로 받기";
            pdf.setAttribute("aria-label", "이 답변을 PDF로 받기 (인쇄용 페이지가 새 창으로 열려요)");
            pdf.addEventListener("click", () => openReport(view, answer, pdf));
            footer.append(pdf);
        }
        if (footer.children.length) view.turn.append(footer);
    }

    /**
     * 인쇄용 보고서를 새 창으로 연다. 번호는 저장된 대화에서 이 답변을 찾아 정한다(스트림 중 화면 순서와 저장 순서가 다를 수 있어서).
     * 팝업 차단을 피하려고 창은 클릭 즉시 열고 주소는 찾은 뒤에 넣는다.
     */
    async function openReport(view, answer, button) {
        const id = view.conversationId || sessionId;
        if (!id) return;
        const popup = window.open("about:blank", "_blank");
        button.disabled = true;
        try {
            let index = view.turnIndex;
            if (index === undefined) {
                const conversation = await History.getConversation(id);
                index = conversation ? Report.findTurnIndex(History.toTurns(conversation.messages), answer.content) : -1;
            }
            const url = Report.reportUrl(id, index >= 0 ? index : undefined);
            if (popup) popup.location.href = url;
            else window.location.href = url;
        } catch (error) {
            if (popup) popup.close();
            showHistoryStatus(error.message);
        } finally {
            button.disabled = false;
        }
    }

    function renderEvidence(view, done) {
        const evidence = buildEvidence([...view.steps.values()].map((entry) => entry.data), done.tool_calls, view.names);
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
            const agentLabel = conversationAgentLabel(conversation.agent);
            if (agentLabel) {
                // 오케스트레이터가 아닌 대화(6일 차 이전의 geo-agent 대화 등)만 작은 표시를 붙인다
                const badge = document.createElement("span");
                badge.className = "agent-conversation-agent";
                badge.textContent = agentLabel;
                open.append(title, badge, when);
            } else {
                open.append(title, when);
            }
            open.title = [conversation.title || "", agentName(conversation.agent)].filter(Boolean).join(" · ");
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

    function renderStoredTurn(stored, index, conversationId) {
        const view = createTurn(stored.question, { scroll: false });
        view.turnIndex = index;
        view.conversationId = conversationId;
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
        renderAnswerFooter(view, answer);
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
            turns.forEach((turn, index) => renderStoredTurn(turn, index, conversation.id));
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

    function localStore() {
        try { return window.localStorage; } catch (ignored) { return null; }
    }

    async function ask(question) {
        const message = question.trim();
        if (!message || controller || !loggedIn) return;
        input.value = "";
        setBusy(true);
        const view = createTurn(message);
        controller = new AbortController();
        // 9일 차: 로딩 표시. 첫 글자(token)가 오면 걸린 시간을 기록하고 사라진다
        const Progress = window.AgentChatProgress;
        const storage = localStore();
        const delegation = { started: 0, running: 0, kind: null };
        let progress = null;
        const startProgress = () => {
            if (!Progress || progress) return;
            view.answerEl.className = "agent-answer pending";
            progress = Progress.mount(view.answerEl, { storage });
            progress.update(delegation);
        };
        const endProgress = (recordIt) => {
            if (!progress) return;
            progress.stop();
            if (recordIt) Progress.record(storage, delegation.kind || "fast", progress.elapsed());
            progress = null;
        };
        /** 로딩 표시가 있으면 단계만 바꾸고, 없으면(스크립트를 못 불러옴) 예전처럼 안내 문구를 쓴다. */
        const showPending = (text) => {
            if (Progress) {
                startProgress();
                progress.update(delegation);
                return;
            }
            view.answerEl.className = "agent-answer pending";
            view.answerEl.textContent = text;
        };
        startProgress();
        const handlers = {
            session(data) {
                sessionId = data.session_id;
                writeSession(sessionId);
                if (!Progress) view.answerEl.textContent = "분석을 시작했어요…";
            },
            agent_start(data) {
                // 오케스트레이터가 전문 에이전트에게 일을 맡겼다 (6일 차). 앞서 섞인 토큰은 지운다
                view.tokens = "";
                delegation.started += 1;
                delegation.running += 1;
                if (!delegation.kind && Progress) delegation.kind = Progress.kindOfAgentStart(data.id);
                showPending("전문 에이전트가 분석하는 중…");
                if (data.agent && data.display_name) view.names[data.agent] = data.display_name;
                const entry = agentStepFor(view, data.id);
                Object.assign(entry.data, { agent: data.agent, task: data.task });
                entry.text.textContent = `${agentName(data.agent, view.names)} · ${taskPreview(data.task)}`;
                if (data.task) entry.text.title = String(data.task);
            },
            agent_end(data) {
                delegation.running = Math.max(0, delegation.running - 1);
                if (progress) progress.update(delegation);
                const entry = agentStepFor(view, data.id);
                Object.assign(entry.data, { ok: data.ok, summary: data.summary, error: data.error });
                setState(entry.item, data.ok ? "ok" : "fail");
                entry.icon.textContent = data.ok ? "✓" : "⚠";
                const who = agentName(data.agent, view.names);
                entry.text.textContent = data.ok ? `${who} 완료 — ${data.summary || ""}` : `${who} — ${data.summary || "실패"}`;
            },
            tool_start(data) {
                // 도구를 부르기 전에 모델이 쓴 문장이 토큰으로 섞였으면 지운다 (명세 4장)
                view.tokens = "";
                if (!data.agent && !delegation.started) delegation.started = delegation.running = 1; // 단일 에이전트(geo-agent)
                showPending("데이터를 찾는 중…");
                const entry = stepFor(view, data);
                Object.assign(entry.data, { name: data.name, args: data.args, label: data.label });
                setState(entry.item, "running");
                entry.text.textContent = stepText(data.label || "도구 실행 중", data.agent, view.names);
            },
            tool_end(data) {
                const entry = stepFor(view, data);
                Object.assign(entry.data, { name: data.name, ok: data.ok, summary: data.summary, error: data.error });
                setState(entry.item, data.ok ? "ok" : "fail");
                entry.icon.textContent = data.ok ? "✓" : "⚠";
                if (data.summary) entry.text.textContent = stepText(data.summary, data.agent, view.names);
            },
            token(data) {
                endProgress(true);
                view.tokens += data.text || "";
                view.answerEl.className = "agent-answer";
                view.answerEl.textContent = view.tokens;
            },
            done(data) {
                endProgress(true); // 토큰 없이 done만 온 경우(짧은 답)도 기록
                view.answerEl.className = "agent-answer";
                renderAnswer(view.answerEl, data.answer || view.tokens || "답변이 비어 있어요.");
                if (data.session_id) {
                    sessionId = data.session_id;
                    writeSession(sessionId);
                }
                renderMapRow(view, data);
                renderEvidence(view, data);
                view.conversationId = data.session_id || sessionId;
                renderAnswerFooter(view, { content: data.answer || view.tokens, usage: data.usage || null });
                highlight(data.lsoa_codes || [], data.boroughs || [], true);
            },
            error(data) {
                endProgress(false);
                view.answerEl.className = "agent-answer error";
                view.answerEl.textContent = data.message || "답변을 만들지 못했어요. 잠시 후 다시 시도해 주세요.";
                [...view.steps.values(), ...view.agents.values()].forEach((entry) => {
                    if (entry.item.classList.contains("running")) setState(entry.item, "fail");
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
            endProgress(false);
            if (view.answerEl.classList.contains("pending") && !view.tokens) {
                // 멈추기(abort) 등으로 답 없이 끝났다: 로딩 표시를 남겨 두지 않는다
                view.answerEl.className = "agent-answer error";
                view.answerEl.textContent = "답변을 멈췄어요.";
            }
            controller = null;
            setBusy(false);
            refreshConversations();
            refreshUsage(); // 답변(또는 429 등 실패) 뒤 남은 질문·오늘 토큰을 다시 받는다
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
        refreshUsage();
        refreshConversations().then(() => { if (sessionId) restore(sessionId, { quiet: true }); });
    }
})();
