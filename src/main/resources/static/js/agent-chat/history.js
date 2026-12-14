/* AI 분석 대화 기록 (5일 차). Spring /api/agent/conversations 호출과, 저장된 메시지를 화면용으로 바꾸는 순수 함수.
 * 화면 그리기는 chat.js가 한다. Node 테스트에서는 module.exports로 쓴다. */
(() => {
    const BASE = "/api/agent/conversations";

    function errorFor(response) {
        const error = new Error(response.status === 401 ? "로그인이 필요해요." : `대화 기록을 불러오지 못했어요 (HTTP ${response.status}).`);
        error.status = response.status;
        return error;
    }

    /** 내 대화 목록 (최근에 쓴 것부터). 반환: { conversations: [{id, agent, title, created_at, updated_at}], page, size, has_next } */
    async function listConversations({ page = 0, size = 10, fetchImpl } = {}) {
        const doFetch = fetchImpl || fetch;
        const response = await doFetch(`${BASE}?page=${page}&size=${size}`, { credentials: "same-origin", headers: { Accept: "application/json" } });
        if (!response.ok) throw errorFor(response);
        return response.json();
    }

    /** 대화 하나와 메시지. 없거나 남의 대화(404)면 null. */
    async function getConversation(id, { fetchImpl } = {}) {
        const doFetch = fetchImpl || fetch;
        const response = await doFetch(`${BASE}/${encodeURIComponent(id)}`, { credentials: "same-origin", headers: { Accept: "application/json" } });
        if (response.status === 404) return null;
        if (!response.ok) throw errorFor(response);
        return response.json();
    }

    /** 대화 삭제. 지웠거나 이미 없으면(404) true. headers에 CSRF 헤더(csrf.js)를 넣는다. */
    async function deleteConversation(id, { headers = {}, fetchImpl } = {}) {
        const doFetch = fetchImpl || fetch;
        const response = await doFetch(`${BASE}/${encodeURIComponent(id)}`, { method: "DELETE", credentials: "same-origin", headers });
        if (response.status === 204 || response.status === 404) return true;
        throw errorFor(response);
    }

    /**
     * 저장된 메시지(오래된 것부터)를 화면의 "질문 + 답" 묶음으로 바꾼다.
     * 반환: [{ question, question_at, answer: { status, content, lsoa_codes, boroughs, tool_calls, usage, created_at } | null }]
     * (10일 차) usage: 그 답변에 쓴 토큰(없으면 null), created_at/question_at: 저장 시각 — 사용량 표시·PDF 보고서에 쓴다.
     * 답이 없는 질문(답변 저장 전)은 answer=null, 질문 없이 온 답은 질문 칸을 비운다.
     */
    function toTurns(messages) {
        const turns = [];
        (messages || []).forEach((message) => {
            if (message.role === "user") {
                turns.push({ question: message.content || "", question_at: message.created_at || null, answer: null });
                return;
            }
            const answer = {
                status: message.status === "error" ? "error" : "ok",
                content: message.content || "",
                lsoa_codes: message.lsoa_codes || [],
                boroughs: message.boroughs || [],
                tool_calls: message.tool_calls || [],
                usage: message.usage || null,
                created_at: message.created_at || null
            };
            const last = turns[turns.length - 1];
            if (last && last.answer === null) last.answer = answer;
            else turns.push({ question: "", question_at: null, answer });
        });
        return turns;
    }

    /** 복원할 때 지도에 다시 그릴 강조: 강조가 있었던 마지막 정상 답변의 목록. */
    function lastHighlight(turns) {
        for (let i = turns.length - 1; i >= 0; i -= 1) {
            const answer = turns[i].answer;
            if (answer && answer.status === "ok" && (answer.lsoa_codes.length || answer.boroughs.length)) {
                return { lsoaCodes: answer.lsoa_codes, boroughs: answer.boroughs };
            }
        }
        return { lsoaCodes: [], boroughs: [] };
    }

    /** 목록의 시각 표시: 오늘이면 "14:05", 올해면 "12월 3일", 아니면 "2025. 12. 3." (보는 사람의 시간대). */
    function formatWhen(iso, now = new Date()) {
        const date = new Date(iso);
        if (Number.isNaN(date.getTime())) return "";
        const pad = (n) => String(n).padStart(2, "0");
        if (date.toDateString() === now.toDateString()) return `${pad(date.getHours())}:${pad(date.getMinutes())}`;
        if (date.getFullYear() === now.getFullYear()) return `${date.getMonth() + 1}월 ${date.getDate()}일`;
        return `${date.getFullYear()}. ${date.getMonth() + 1}. ${date.getDate()}.`;
    }

    const api = { listConversations, getConversation, deleteConversation, toTurns, lastHighlight, formatWhen };
    if (typeof window !== "undefined") window.AgentChatHistory = api;
    if (typeof module !== "undefined" && module.exports) module.exports = api;
})();
