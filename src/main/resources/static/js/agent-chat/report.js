/* AI 분석 답변 PDF 보고서 (10일 차). /agent-chat/report?id=<대화 ID>&turn=<번호|all>
 *
 * 저장된 대화(GET /api/agent/conversations/{id})를 불러와 인쇄용 페이지로 그린다:
 * 질문 · 답변(markdown.js, 표 포함) · 강조 지역 지도 · 근거(도구·출처) · 토큰 사용량 · 답변 시각/보고서 생성 시각.
 * 사용자는 "PDF로 저장"(브라우저 인쇄 → PDF로 저장)을 누른다. 글자는 브라우저가 시스템 한글 글꼴로 PDF에 넣으므로 깨지지 않는다.
 *
 * 지도는 Google 지도 캡처 대신 강조 지역 GeoJSON(/data/london-lsoa-themes.json)을 SVG로 직접 그린다.
 * Google 지도 타일은 교차 출처라 캔버스로 캡처할 수 없고, Static Maps API는 키에 별도 활성화가 필요하기 때문이다.
 * 순수 함수(reportUrl, findTurnIndex, selectTurns, buildMap)는 Node 테스트에서 module.exports로 쓴다. */
(() => {
    const PAGE = "/agent-chat/report";
    const GEOJSON_URL = "/data/london-lsoa-themes.json";
    const SVG_NS = "http://www.w3.org/2000/svg";

    /** 패널의 "PDF로 받기" 링크 주소. turn: 0부터의 번호 또는 "all"(대화 전체). */
    function reportUrl(id, turn) {
        const params = new URLSearchParams({ id: String(id) });
        if (turn !== undefined && turn !== null) params.set("turn", String(turn));
        return `${PAGE}?${params.toString()}`;
    }

    /**
     * 저장된 묶음(history.toTurns) 중 화면의 답변과 같은 것의 번호. 같은 답이 여러 번이면 마지막 것.
     * 못 찾으면 마지막 정상 답변, 그것도 없으면 -1.
     */
    function findTurnIndex(turns, answerText) {
        const wanted = String(answerText || "").trim();
        let lastOk = -1;
        for (let i = turns.length - 1; i >= 0; i -= 1) {
            const answer = turns[i].answer;
            if (!answer || answer.status !== "ok") continue;
            if (lastOk < 0) lastOk = i;
            if (wanted && String(answer.content || "").trim() === wanted) return i;
        }
        return lastOk;
    }

    /** turn 매개변수 → 보고서에 넣을 묶음. "all"이면 답이 있는 묶음 전부, 숫자면 그 하나, 잘못된 값이면 빈 목록. */
    function selectTurns(turns, turnParam) {
        if (turnParam === "all") return turns.map((turn, index) => ({ turn, index })).filter((entry) => entry.turn.answer);
        const index = turnParam === null || turnParam === undefined || turnParam === "" ? findTurnIndex(turns, "") : Number(turnParam);
        if (!Number.isInteger(index) || index < 0 || index >= turns.length) return [];
        return [{ turn: turns[index], index }];
    }

    function ringsOf(geometry) {
        if (!geometry) return [];
        if (geometry.type === "Polygon") return geometry.coordinates;
        if (geometry.type === "MultiPolygon") return geometry.coordinates.flat();
        return [];
    }

    function bboxOf(features) {
        const box = { minLon: Infinity, minLat: Infinity, maxLon: -Infinity, maxLat: -Infinity };
        features.forEach((feature) => ringsOf(feature.geometry).forEach((ring) => ring.forEach(([lon, lat]) => {
            if (lon < box.minLon) box.minLon = lon;
            if (lon > box.maxLon) box.maxLon = lon;
            if (lat < box.minLat) box.minLat = lat;
            if (lat > box.maxLat) box.maxLat = lat;
        })));
        return Number.isFinite(box.minLon) ? box : null;
    }

    function overlaps(a, b) {
        return a.minLon <= b.maxLon && a.maxLon >= b.minLon && a.minLat <= b.maxLat && a.maxLat >= b.minLat;
    }

    /**
     * 강조 지역 지도를 SVG 경로로 만든다 (순수 함수).
     * - 보는 범위: 강조한 LSOA(없으면 강조한 자치구)를 감싸는 범위 + 여백. 강조가 없으면 런던 전체.
     * - context: 범위 안의 다른 LSOA(옅은 회색), borough: 강조 자치구의 LSOA(옅은 보라), lsoa: 강조 동네(진한 보라)
     * - 투영: 위도 중심의 cos(위도)로 경도를 줄인 등장방형(런던 범위에서는 왜곡이 작다)
     * 반환: { width, height, context: [d], borough: [d], lsoa: [d], counts, missingCodes, whole }
     */
    function buildMap(features, lsoaCodes, boroughs, { width = 640, pick } = {}) {
        const all = features || [];
        const picked = (pick || window.AgentChatHighlight.pickFeatures)(all, lsoaCodes, boroughs);
        const focus = picked.lsoa.length ? picked.lsoa : picked.borough;
        const whole = !focus.length;
        const base = bboxOf(whole ? all : focus);
        if (!base) return { width, height: 0, context: [], borough: [], lsoa: [], counts: { lsoa: 0, borough: 0 }, missingCodes: picked.missingCodes, whole };
        const midLat = (base.minLat + base.maxLat) / 2;
        const kx = Math.cos((midLat * Math.PI) / 180);
        // 여백: 범위의 15%(너무 작은 범위는 최소 약 600m)
        const padLon = Math.max((base.maxLon - base.minLon) * 0.15, 0.009);
        const padLat = Math.max((base.maxLat - base.minLat) * 0.15, 0.0055);
        const view = whole ? base : { minLon: base.minLon - padLon, maxLon: base.maxLon + padLon, minLat: base.minLat - padLat, maxLat: base.maxLat + padLat };
        const spanX = (view.maxLon - view.minLon) * kx;
        const spanY = view.maxLat - view.minLat;
        // 너무 길쭉하지 않게 세로:가로를 0.45~1.0으로 맞춘다(모자라는 쪽 범위를 넓힌다)
        let ratio = spanY / spanX;
        if (ratio < 0.45) { const extra = (spanX * 0.45 - spanY) / 2; view.minLat -= extra; view.maxLat += extra; ratio = 0.45; }
        if (ratio > 1.0) { const extra = (spanY / 1.0 - spanX) / 2 / kx; view.minLon -= extra; view.maxLon += extra; ratio = 1.0; }
        const scale = width / ((view.maxLon - view.minLon) * kx);
        const height = Math.round(width * ratio);
        const pt = ([lon, lat]) => `${((lon - view.minLon) * kx * scale).toFixed(1)} ${((view.maxLat - lat) * scale).toFixed(1)}`;
        const pathOf = (feature) => ringsOf(feature.geometry).map((ring) => `M${ring.map(pt).join("L")}Z`).join("");
        const highlighted = new Set([...picked.lsoa, ...picked.borough]);
        const context = all.filter((feature) => !highlighted.has(feature) && (whole || overlaps(bboxOf([feature]) || view, view)));
        return {
            width,
            height,
            context: context.map(pathOf),
            borough: picked.borough.map(pathOf),
            lsoa: picked.lsoa.map(pathOf),
            counts: { lsoa: picked.lsoa.length, borough: picked.borough.length },
            boroughNames: [...new Set(picked.borough.map((f) => (f.properties || {}).borough).filter(Boolean))],
            lsoaNames: picked.lsoa.map((f) => `${(f.properties || {}).name || ""} (${(f.properties || {}).code || ""})`),
            missingCodes: picked.missingCodes,
            whole
        };
    }

    /** buildMap 결과 → <svg>. 경로 하나에 같은 종류를 모아 그려 파일이 가볍다. */
    function mapSvg(model, doc = document) {
        const svg = doc.createElementNS(SVG_NS, "svg");
        svg.setAttribute("viewBox", `0 0 ${model.width} ${model.height}`);
        svg.setAttribute("class", "report-map-svg");
        svg.setAttribute("role", "img");
        svg.setAttribute("aria-label", model.whole ? "런던 LSOA 지도 (강조 없음)" : `강조 지역 지도: 동네 ${model.counts.lsoa}곳, 자치구 구역 ${model.counts.borough}곳`);
        const layer = (paths, className) => {
            if (!paths.length) return;
            const path = doc.createElementNS(SVG_NS, "path");
            path.setAttribute("class", className);
            path.setAttribute("d", paths.join(""));
            svg.append(path);
        };
        layer(model.context, "context");
        layer(model.borough, "borough");
        layer(model.lsoa, "lsoa");
        return svg;
    }

    function formatDateTime(value) {
        const date = value instanceof Date ? value : new Date(value);
        if (Number.isNaN(date.getTime())) return "";
        const pad = (n) => String(n).padStart(2, "0");
        return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
    }

    const api = { PAGE, reportUrl, findTurnIndex, selectTurns, buildMap, mapSvg, bboxOf, formatDateTime };
    if (typeof window !== "undefined") window.AgentChatReport = api;
    if (typeof module !== "undefined" && module.exports) module.exports = api;

    // ---- 보고서 페이지에서만 실행 ----
    const root = typeof document !== "undefined" ? document.getElementById("report") : null;
    if (!root) return;

    const params = new URLSearchParams(window.location.search);
    const id = params.get("id");
    const turnParam = params.get("turn");
    const statusEl = document.getElementById("report-status");
    const printButton = document.getElementById("report-print");
    const scopeLink = document.getElementById("report-scope");

    function el(tag, className, text) {
        const node = document.createElement(tag);
        if (className) node.className = className;
        if (text !== undefined) node.textContent = text;
        return node;
    }

    function fail(message) {
        statusEl.textContent = message;
        statusEl.hidden = false;
        printButton.disabled = true;
    }

    function turnSection(entry, number, total, geojson, pricing) {
        const { turn } = entry;
        const answer = turn.answer;
        const section = el("section", "report-turn");
        section.append(el("h2", "report-turn-title", total > 1 ? `질문 ${number}` : "질문"));
        section.append(el("p", "report-question", turn.question || "(질문 없음)"));
        if (turn.question_at) section.append(el("p", "report-meta", `질문 시각 ${formatDateTime(turn.question_at)}`));

        section.append(el("h3", null, "답변"));
        const body = el("div", "report-answer agent-answer");
        if (answer.status === "error") {
            body.classList.add("error");
            body.textContent = answer.content || "답변을 만들지 못했습니다.";
        } else if (window.AgentChatMarkdown) {
            window.AgentChatMarkdown.render(body, answer.content || "");
        } else {
            body.textContent = answer.content || "";
        }
        section.append(body);
        const meta = [];
        if (answer.created_at) meta.push(`답변 시각 ${formatDateTime(answer.created_at)}`);
        const usageLine = window.AgentChatUsage ? window.AgentChatUsage.answerLine(answer.usage, pricing) : null;
        if (usageLine) meta.push(usageLine);
        if (meta.length) section.append(el("p", "report-meta", meta.join(" · ")));

        const lsoaCodes = answer.lsoa_codes || [];
        const boroughs = answer.boroughs || [];
        if (answer.status === "ok" && geojson && (lsoaCodes.length || boroughs.length)) {
            const model = buildMap(geojson.features, lsoaCodes, boroughs);
            const figure = el("figure", "report-map");
            figure.append(mapSvg(model));
            const parts = [];
            if (model.counts.lsoa) parts.push(`강조한 동네(LSOA) ${model.counts.lsoa}곳`);
            if (model.boroughNames.length) parts.push(`강조한 자치구 ${model.boroughNames.join(", ")}`);
            const caption = el("figcaption", null, `${parts.join(" · ") || "강조 지역"} — 진한 보라: 동네, 옅은 보라: 자치구, 회색: 주변 LSOA. 경계: ONS LSOA 2021`);
            figure.append(caption);
            if (model.lsoaNames.length) figure.append(el("p", "report-map-names", model.lsoaNames.join(" · ")));
            if (model.missingCodes.length) figure.append(el("p", "report-meta", `지도 경계를 찾지 못한 코드: ${model.missingCodes.join(", ")}`));
            section.append(el("h3", null, "강조 지역 지도"), figure);
        }

        const View = window.AgentChatView;
        const evidence = View ? View.buildEvidence([], answer.tool_calls || [], {}) : [];
        if (evidence.length) {
            section.append(el("h3", null, `근거 · 도구 ${evidence.length}번 사용`));
            const list = el("ul", "report-evidence");
            evidence.forEach((item) => {
                const li = el("li");
                li.append(el("span", "tool-title", item.title));
                if (item.args) li.append(el("span", "tool-args", `${item.name}(${item.args})`));
                li.append(el("span", "tool-source", `출처: ${item.source}`));
                list.append(li);
            });
            section.append(list);
        }
        return section;
    }

    async function loadJson(url) {
        const response = await fetch(url, { credentials: "same-origin", headers: { Accept: "application/json" } });
        if (!response.ok) {
            const error = new Error(`HTTP ${response.status}`);
            error.status = response.status;
            throw error;
        }
        return response.json();
    }

    async function main() {
        if (!id) return fail("어떤 대화의 보고서인지 알 수 없어요. AI 분석 패널의 \"PDF로 받기\"로 열어 주세요.");
        document.getElementById("report-generated").textContent = formatDateTime(new Date());
        let conversation;
        try {
            conversation = await window.AgentChatHistory.getConversation(id);
        } catch (error) {
            return fail(error.status === 401 ? "로그인이 필요해요. 로그인한 뒤 다시 열어 주세요." : error.message);
        }
        if (!conversation) return fail("이 대화를 찾을 수 없어요. 지워졌거나 다른 사용자의 대화예요.");

        const turns = window.AgentChatHistory.toTurns(conversation.messages);
        const selected = selectTurns(turns, turnParam);
        if (!selected.length) return fail("보고서에 넣을 답변이 없어요.");
        document.getElementById("report-title").textContent = conversation.title || "AI 분석";
        document.title = `GeoAgent 보고서 · ${conversation.title || "AI 분석"}`;
        const answered = turns.filter((t) => t.answer).length;
        if (turnParam === "all") {
            scopeLink.href = reportUrl(id, findTurnIndex(turns, ""));
            scopeLink.textContent = "마지막 답변만";
            scopeLink.hidden = false;
        } else {
            scopeLink.href = reportUrl(id, "all");
            scopeLink.textContent = `대화 전체 (${answered}개 답변)`;
            scopeLink.hidden = answered < 2;
        }

        statusEl.textContent = "지도를 그리는 중…";
        statusEl.hidden = false;
        const [geojson, usage] = await Promise.all([
            loadJson(GEOJSON_URL).catch(() => null),
            window.AgentChatUsage ? window.AgentChatUsage.fetchUsage().catch(() => null) : null
        ]);
        const pricing = usage ? usage.pricing : null;
        const sections = selected.map((entry, i) => turnSection(entry, i + 1, selected.length, geojson, pricing));
        document.getElementById("report-body").replaceChildren(...sections);
        statusEl.hidden = Boolean(geojson);
        statusEl.textContent = geojson ? "" : "지도 데이터를 불러오지 못해 지도 없이 만들었어요.";
        if (pricing) document.getElementById("report-pricing").textContent = `비용은 ${pricing.model} 단가(입력 $${pricing.input_per_1m}, 출력 $${pricing.output_per_1m} / 100만 토큰)로 계산한 추정치예요.`;
        root.dataset.ready = "true";
        if (params.get("print") === "1") window.print();
    }

    printButton.addEventListener("click", () => window.print());
    main();
})();
