/* AI 분석 사용량 표시 (10일 차).
 * - 패널 위 띠: "오늘 남은 질문 N/M", 한도에 걸리면 언제 다시 되는지, 오늘 쓴 토큰·대략 비용, (설정 시) 오늘 예산 대비 막대
 * - 답변 아래 작은 글씨: 그 답변에 쓴 토큰(입력/출력)과 대략 비용
 * 값은 Spring GET /api/agent/usage(남은 질문·오늘 토큰·단가·예산)와 SSE done.usage(답변 하나의 토큰)에서 온다.
 * 비용은 설정한 단가(geoagent.usage.*)로 계산한 추정치다. Node 테스트에서는 module.exports로 쓴다. */
(() => {
    const ENDPOINT = "/api/agent/usage";

    function number(value) {
        const n = Number(value);
        return Number.isFinite(n) && n > 0 ? n : 0;
    }

    /** 12345 → "12,345". 100만 이상은 "1.2M". */
    function formatTokens(value) {
        const n = Math.round(number(value));
        if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(n >= 10_000_000 ? 0 : 1)}M`;
        return n.toLocaleString("en-US");
    }

    /** 달러 금액. 아주 작으면 "<$0.0001", 1센트 미만은 소수 4자리, 그 이상은 2~3자리. */
    function formatCost(usd) {
        const n = Number(usd);
        if (!Number.isFinite(n) || n <= 0) return "$0";
        if (n < 0.0001) return "<$0.0001";
        if (n < 0.01) return `$${n.toFixed(4)}`;
        if (n < 1) return `$${n.toFixed(3)}`;
        return `$${n.toFixed(2)}`;
    }

    /** 답변 하나의 대략 비용(달러). 캐시된 입력은 입력 토큰 안에 들어 있으므로 그만큼은 캐시 단가로 센다. pricing이 없으면 null. */
    function costOf(usage, pricing) {
        if (!usage || !pricing) return null;
        const input = number(usage.input_tokens);
        const cached = Math.min(number(usage.cached_input_tokens), input);
        const output = number(usage.output_tokens);
        return ((input - cached) * number(pricing.input_per_1m)
            + cached * number(pricing.cached_input_per_1m)
            + output * number(pricing.output_per_1m)) / 1_000_000;
    }

    /** 답변 아래 한 줄. usage가 없으면(9일 차 이전 답변·오류) null. */
    function answerLine(usage, pricing) {
        if (!usage || !(number(usage.input_tokens) || number(usage.output_tokens))) return null;
        const parts = [`토큰 입력 ${formatTokens(usage.input_tokens)} · 출력 ${formatTokens(usage.output_tokens)}`];
        const cost = costOf(usage, pricing);
        if (cost !== null) parts.push(`약 ${formatCost(cost)}`);
        return parts.join(" · ");
    }

    /** 다시 되는 시각 안내. 1분 이내면 "N초 뒤", 오늘 안이면 "HH:MM", 아니면 "내일 HH:MM". */
    function retryText(seconds, now = new Date()) {
        const s = Math.ceil(number(seconds));
        if (!s) return "";
        if (s < 60) return `${s}초 뒤`;
        if (s < 3600) return `${Math.ceil(s / 60)}분 뒤`;
        const at = new Date(now.getTime() + s * 1000);
        const pad = (n) => String(n).padStart(2, "0");
        const clock = `${pad(at.getHours())}:${pad(at.getMinutes())}`;
        return at.toDateString() === now.toDateString() ? `${clock}` : `내일 ${clock}`;
    }

    /**
     * /api/agent/usage 응답 → 띠에 쓸 글. 순수 함수(테스트 대상).
     * 반환: { questions, blocked, limitText, tokens, budget: { percent, text, over } | null }
     */
    function stripModel(data, now = new Date()) {
        const q = (data && data.questions) || {};
        const minute = (data && data.per_minute) || {};
        const tokens = (data && data.tokens_today) || {};
        const model = {
            questions: `오늘 남은 질문 ${number(q.remaining)}/${number(q.limit)}`,
            blocked: false,
            limitText: "",
            tokens: `오늘 쓴 토큰 ${formatTokens(tokens.total_tokens)} · 약 ${formatCost(tokens.cost_usd)}`,
            budget: null
        };
        if (number(q.limit) && !number(q.remaining)) {
            model.blocked = true;
            const when = retryText(q.retry_after_seconds, now);
            model.limitText = `오늘 질문을 다 썼어요${when ? ` · ${when}에 다시 쓸 수 있어요` : ""}`;
        } else if (number(minute.limit) && !number(minute.remaining)) {
            model.blocked = true;
            const when = retryText(minute.retry_after_seconds, now);
            model.limitText = `1분에 ${number(minute.limit)}번까지예요${when ? ` · ${when} 다시 보낼 수 있어요` : ""}`;
        }
        const budget = number(data && data.daily_token_budget);
        if (budget) {
            const used = number(tokens.total_tokens);
            const percent = Math.min(100, Math.round((used / budget) * 100));
            model.budget = { percent, over: used > budget, text: `오늘 예산 ${formatTokens(used)} / ${formatTokens(budget)} 토큰 (${Math.round((used / budget) * 100)}%)` };
        }
        return model;
    }

    async function fetchUsage({ fetchImpl } = {}) {
        const doFetch = fetchImpl || fetch;
        const response = await doFetch(ENDPOINT, { credentials: "same-origin", headers: { Accept: "application/json" } });
        if (!response.ok) {
            const error = new Error(`사용량을 불러오지 못했어요 (HTTP ${response.status}).`);
            error.status = response.status;
            throw error;
        }
        return response.json();
    }

    /** 띠(element) 안을 model로 다시 그린다. 예산 막대는 role=meter. */
    function renderStrip(element, model, doc = document) {
        const line = doc.createElement("p");
        line.className = "agent-usage-line";
        const questions = doc.createElement("strong");
        questions.className = "agent-usage-questions";
        questions.textContent = model.questions;
        const tokens = doc.createElement("span");
        tokens.className = "agent-usage-tokens";
        tokens.textContent = model.tokens;
        line.append(questions, tokens);
        const children = [line];
        if (model.limitText) {
            const limit = doc.createElement("p");
            limit.className = "agent-usage-limit";
            limit.setAttribute("role", "status");
            limit.textContent = model.limitText;
            children.push(limit);
        }
        if (model.budget) {
            const wrap = doc.createElement("div");
            wrap.className = `agent-usage-budget${model.budget.over ? " over" : ""}`;
            const bar = doc.createElement("div");
            bar.className = "agent-usage-bar";
            bar.setAttribute("role", "meter");
            bar.setAttribute("aria-valuemin", "0");
            bar.setAttribute("aria-valuemax", "100");
            bar.setAttribute("aria-valuenow", String(model.budget.percent));
            bar.setAttribute("aria-label", "오늘 토큰 예산 사용량");
            const fill = doc.createElement("span");
            fill.style.width = `${model.budget.percent}%`;
            bar.append(fill);
            const text = doc.createElement("span");
            text.className = "agent-usage-budget-text";
            text.textContent = model.budget.text;
            wrap.append(bar, text);
            children.push(wrap);
        }
        element.replaceChildren(...children);
        element.classList.toggle("blocked", model.blocked);
        element.hidden = false;
    }

    const api = { ENDPOINT, formatTokens, formatCost, costOf, answerLine, retryText, stripModel, fetchUsage, renderStrip };
    if (typeof window !== "undefined") window.AgentChatUsage = api;
    if (typeof module !== "undefined" && module.exports) module.exports = api;
})();
