/* GeoAgent 답변용 작은 마크다운 렌더러 (7일 차).
 *
 * 안전 규칙: innerHTML을 쓰지 않는다. 글자를 먼저 블록·인라인 구조(AST)로 나눈 뒤 허용한 태그만 createElement로 만들고
 * 모든 글자는 textContent/텍스트 노드로 넣는다. 그래서 답변에 <script>, <img onerror>, 링크가 있어도 글자 그대로 보인다.
 *
 * 허용 태그: p, h4, ul, ol, li, strong, code, table, thead, tbody, tr, th, td (+ 표를 감싸는 div)
 * 지원 문법 (모델 답변에 자주 나오는 것만):
 *   # 제목 / ## / ###        → h4 (패널이 좁아 크기는 하나로)
 *   - 항목 / * 항목 / • 항목  → ul > li
 *   1. 항목 / 1) 항목        → ol > li (첫 번호 유지)
 *   | a | b | + | --- | --- | → table (구분 줄이 있어야 표로 본다)
 *   **굵게**, `코드`          → strong, code
 *   빈 줄                    → 문단 나눔. 문단 안의 줄바꿈은 그대로(패널 CSS pre-wrap)
 * 링크·이미지·HTML은 지원하지 않는다(글자 그대로). 중첩 목록은 한 단계로 펼친다.
 * Node 테스트에서는 module.exports로 parse/render를 쓴다. */
(() => {
    const ALLOWED_TAGS = ["p", "h4", "ul", "ol", "li", "strong", "code", "table", "thead", "tbody", "tr", "th", "td", "div"];
    const BULLET = /^\s*[-*•]\s+(.*)$/;
    const ORDERED = /^\s*(\d{1,3})[.)]\s+(.*)$/;
    const HEADING_START = /^\s{0,3}#{1,6}\s+/;
    const TABLE_ROW = /^\s*\|.*\|\s*$/;
    const TABLE_SEPARATOR = /^\s*\|?\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)*\|?\s*$/;
    const MAX_TABLE_COLUMNS = 12;

    /**
     * 제목 줄이면 제목 글자, 아니면 null. 앞의 "# "은 정규식으로, 뒤의 공백·닫는 #은 직접 잘라낸다.
     * (예전 정규식 /^\s{0,3}#{1,6}\s+(.*?)\s*#*\s*$/ 은 공백이 긴 줄에서 역추적이 폭주했다 — 결함 B-3. 결과는 예전과 같다.)
     */
    function headingText(line) {
        const start = HEADING_START.exec(line);
        if (!start) return null;
        let end = line.trimEnd().length;
        while (end > start[0].length && line[end - 1] === "#") end--;
        const text = line.slice(start[0].length, end).trimEnd();
        // 예전 정규식의 (.*?)는 줄 구분 문자를 못 넘었다: 제목 글자 안에 U+2028·U+2029가 있으면 제목으로 보지 않는다
        return /[\u2028\u2029]/.test(text) ? null : text;
    }

    /** "**굵게** 와 `코드`" → [{type:'text'|'strong'|'code', text}] */
    function parseInline(text) {
        const parts = [];
        const pattern = /(\*\*[^*\n]+\*\*|`[^`\n]+`)/g;
        let last = 0;
        let match;
        const source = String(text || "");
        while ((match = pattern.exec(source)) !== null) {
            if (match.index > last) parts.push({ type: "text", text: source.slice(last, match.index) });
            const token = match[0];
            if (token.startsWith("**")) parts.push({ type: "strong", text: token.slice(2, -2) });
            else parts.push({ type: "code", text: token.slice(1, -1) });
            last = match.index + token.length;
        }
        if (last < source.length) parts.push({ type: "text", text: source.slice(last) });
        return parts;
    }

    function splitRow(line) {
        let row = line.trim();
        if (row.startsWith("|")) row = row.slice(1);
        if (row.endsWith("|")) row = row.slice(0, -1);
        return row.split("|").map((cell) => cell.trim()).slice(0, MAX_TABLE_COLUMNS);
    }

    /** 글자 → 블록 목록. [{type:'paragraph'|'heading', inline}, {type:'list', ordered, start, items:[inline]}, {type:'table', header, rows}] */
    function parse(text) {
        const lines = String(text || "").replace(/\r\n?/g, "\n").split("\n");
        const blocks = [];
        let paragraph = [];
        const flush = () => {
            if (paragraph.length) {
                blocks.push({ type: "paragraph", inline: parseInline(paragraph.join("\n")) });
                paragraph = [];
            }
        };
        for (let i = 0; i < lines.length; i++) {
            const line = lines[i];
            if (!line.trim()) {
                flush();
                continue;
            }
            const heading = headingText(line);
            if (heading !== null) {
                flush();
                blocks.push({ type: "heading", inline: parseInline(heading) });
                continue;
            }
            if (TABLE_ROW.test(line) && i + 1 < lines.length && TABLE_SEPARATOR.test(lines[i + 1]) && lines[i + 1].includes("|")) {
                flush();
                const header = splitRow(line);
                const rows = [];
                i += 2;
                while (i < lines.length && TABLE_ROW.test(lines[i])) {
                    const cells = splitRow(lines[i]);
                    while (cells.length < header.length) cells.push("");
                    rows.push(cells.slice(0, header.length));
                    i++;
                }
                i--;
                blocks.push({ type: "table", header: header.map(parseInline), rows: rows.map((r) => r.map(parseInline)) });
                continue;
            }
            const bullet = BULLET.exec(line);
            const ordered = bullet ? null : ORDERED.exec(line);
            if (bullet || ordered) {
                flush();
                const isOrdered = Boolean(ordered);
                const previous = blocks[blocks.length - 1];
                const item = parseInline(isOrdered ? ordered[2] : bullet[1]);
                // 바로 앞이 같은 종류의 목록이면 이어 붙인다 (목록 사이 빈 줄 하나는 같은 목록으로 본다)
                if (previous && previous.type === "list" && previous.ordered === isOrdered && previous.open) {
                    previous.items.push(item);
                } else {
                    blocks.push({ type: "list", ordered: isOrdered, start: isOrdered ? Number(ordered[1]) : 1, items: [item], open: true });
                }
                continue;
            }
            // 목록 바로 아래 들여쓴 줄은 마지막 항목에 이어 붙인다
            const previous = blocks[blocks.length - 1];
            if (!paragraph.length && previous && previous.type === "list" && previous.open && /^\s{2,}\S/.test(line)) {
                previous.items[previous.items.length - 1].push({ type: "text", text: "\n" }, ...parseInline(line.trim()));
                continue;
            }
            paragraph.push(line);
            if (previous && previous.type === "list") previous.open = false;
        }
        flush();
        blocks.forEach((block) => { delete block.open; });
        return blocks;
    }

    function make(doc, tag) {
        if (!ALLOWED_TAGS.includes(tag)) throw new Error(`허용하지 않은 태그: ${tag}`);
        return doc.createElement(tag);
    }

    function appendInline(doc, parent, inline) {
        inline.forEach((part) => {
            if (!part.text) return;
            if (part.type === "text") {
                parent.append(doc.createTextNode(part.text));
            } else {
                const element = make(doc, part.type === "strong" ? "strong" : "code");
                element.textContent = part.text;
                parent.append(element);
            }
        });
    }

    /** element 안을 비우고 text를 마크다운으로 그린다. doc은 테스트용 가짜 document를 받을 수 있다. */
    function render(element, text, doc = typeof document !== "undefined" ? document : null) {
        element.replaceChildren();
        parse(text).forEach((block) => {
            if (block.type === "paragraph" || block.type === "heading") {
                const node = make(doc, block.type === "heading" ? "h4" : "p");
                appendInline(doc, node, block.inline);
                element.append(node);
            } else if (block.type === "list") {
                const list = make(doc, block.ordered ? "ol" : "ul");
                if (block.ordered && block.start !== 1) list.setAttribute("start", String(block.start));
                block.items.forEach((inline) => {
                    const li = make(doc, "li");
                    appendInline(doc, li, inline);
                    list.append(li);
                });
                element.append(list);
            } else if (block.type === "table") {
                // 좁은 패널에서 넓은 표는 가로로 스크롤한다
                const wrap = make(doc, "div");
                wrap.className = "agent-answer-table";
                const table = make(doc, "table");
                const thead = make(doc, "thead");
                const headRow = make(doc, "tr");
                block.header.forEach((inline) => {
                    const th = make(doc, "th");
                    appendInline(doc, th, inline);
                    headRow.append(th);
                });
                thead.append(headRow);
                const tbody = make(doc, "tbody");
                block.rows.forEach((row) => {
                    const tr = make(doc, "tr");
                    row.forEach((inline) => {
                        const td = make(doc, "td");
                        appendInline(doc, td, inline);
                        tr.append(td);
                    });
                    tbody.append(tr);
                });
                table.append(thead, tbody);
                wrap.append(table);
                element.append(wrap);
            }
        });
    }

    const api = { parse, parseInline, render, ALLOWED_TAGS };
    if (typeof window !== "undefined") window.AgentChatMarkdown = api;
    if (typeof module !== "undefined" && module.exports) module.exports = api;
})();
