// 7일 차: 답변 마크다운(허용 태그만, innerHTML 없음)과 "내 대화" 목록의 에이전트 표시.
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const jsPath = (file) => path.resolve(__dirname, '../../main/resources/static/js/agent-chat', file);
const { parse, render, ALLOWED_TAGS } = require(jsPath('markdown.js'));
const { conversationAgentLabel } = require(jsPath('chat.js'));

/** 아주 작은 가짜 DOM. innerHTML 속성은 쓰면 바로 실패하게 한다. */
function fakeDocument() {
    const created = [];
    const node = (tagName) => {
        const el = {
            tagName, children: [], attributes: {}, className: '', _text: '',
            get textContent() { return el.children.length ? el.children.map((c) => c.textContent).join('') : el._text; },
            set textContent(value) { el.children = []; el._text = String(value); },
            set innerHTML(value) { throw new Error('innerHTML을 쓰면 안 된다: ' + value); },
            append(...nodes) { el.children.push(...nodes); },
            replaceChildren(...nodes) { el.children = [...nodes]; },
            setAttribute(name, value) { el.attributes[name] = value; }
        };
        return el;
    };
    return {
        created,
        createElement(tag) { created.push(tag); return node(tag.toUpperCase()); },
        createTextNode(text) { return { tagName: '#text', textContent: text, children: [] }; }
    };
}

/** 렌더 결과를 비교하기 쉬운 문자열로: <ul><li>a</li></ul> 모양 (텍스트는 그대로, 이스케이프 없음). */
function shape(el) {
    if (el.tagName === '#text') return el.textContent;
    const inner = el.children.length ? el.children.map(shape).join('') : el._text;
    return `<${el.tagName.toLowerCase()}>${inner}</${el.tagName.toLowerCase()}>`;
}

function renderToShape(text) {
    const doc = fakeDocument();
    const root = doc.createElement('div');
    doc.created.length = 0;
    render(root, text, doc);
    return { html: root.children.map(shape).join(''), created: doc.created, root };
}

test('paragraphs, headings, bold and inline code', () => {
    const { html } = renderToShape('## 요약\n**Camden**은 `crimeRate`가 낮아요.\n둘째 줄\n\n다음 문단');
    assert.equal(html, '<h4>요약</h4><p><strong>Camden</strong>은 <code>crimeRate</code>가 낮아요.\n둘째 줄</p><p>다음 문단</p>');
});

test('bullet and numbered lists, keeping the first number and continuation lines', () => {
    const { html, root } = renderToShape('추천:\n- **Richmond** 공원 많음\n- Camden\n  역 가까움\n\n3. 셋째\n4. 넷째');
    assert.equal(html, '<p>추천:</p><ul><li><strong>Richmond</strong> 공원 많음</li><li>Camden\n역 가까움</li></ul><ol><li>셋째</li><li>넷째</li></ol>');
    assert.equal(root.children[2].attributes.start, '3');
    // "**굵게**"로 시작하는 줄은 목록이 아니다
    assert.equal(renderToShape('**주의** 확인 필요').html, '<p><strong>주의</strong> 확인 필요</p>');
});

test('tables need a separator row, pad short rows and live in a scroll wrapper', () => {
    const { html, root } = renderToShape('| 자치구 | 사건률 | 등급 |\n|---|:---:|---|\n| Camden | **12.3** |\n| Richmond | 4.1 | 1 |\n끝');
    assert.equal(html, '<div><table><thead><tr><th>자치구</th><th>사건률</th><th>등급</th></tr></thead>'
        + '<tbody><tr><td>Camden</td><td><strong>12.3</strong></td><td></td></tr><tr><td>Richmond</td><td>4.1</td><td>1</td></tr></tbody></table></div><p>끝</p>');
    assert.equal(root.children[0].className, 'agent-answer-table');
    assert.equal(renderToShape('| a | b |\n| c | d |').html, '<p>| a | b |\n| c | d |</p>', '구분 줄이 없으면 표가 아니다');
});

test('HTML, links and images stay as plain text and only allowed tags are created', () => {
    const attack = '<script>alert(1)</script>\n- <img src=x onerror=alert(1)>\n| <b>x</b> | y |\n|---|---|\n| [링크](javascript:alert(1)) | z |';
    const { html, created, root } = renderToShape(attack);
    assert.ok(created.every((tag) => ALLOWED_TAGS.includes(tag)), created.join(','));
    assert.ok(!created.includes('script') && !created.includes('img') && !created.includes('a') && !created.includes('b'));
    assert.equal(root.children[0].children[0].tagName, '#text', '스크립트 태그는 글자 노드');
    assert.match(html, /<p><script>alert\(1\)<\/script><\/p>/);
    assert.match(html, /<li><img src=x onerror=alert\(1\)><\/li>/);
    assert.match(html, /<td>\[링크\]\(javascript:alert\(1\)\)<\/td>/);
});

test('parse is pure data and empty input renders nothing', () => {
    assert.deepEqual(parse(''), []);
    assert.deepEqual(parse('- a'), [{ type: 'list', ordered: false, start: 1, items: [[{ type: 'text', text: 'a' }]] }]);
    assert.equal(renderToShape(null).html, '');
    assert.equal(renderToShape('a\r\n\r\nb').html, '<p>a</p><p>b</p>', 'Windows 줄바꿈');
});

test('conversation list shows the agent name except for the default orchestrator', () => {
    assert.equal(conversationAgentLabel('orchestrator'), '');
    assert.equal(conversationAgentLabel(undefined), '');
    assert.equal(conversationAgentLabel('geo-agent'), 'GeoAgent');
    assert.equal(conversationAgentLabel('safety-agent'), '치안 에이전트');
    assert.equal(conversationAgentLabel('new-agent'), 'new-agent');
});

test('chat.js renders the final answer with markdown.js when it is loaded', async () => {
    // agent-chat-agents 테스트와 같은 방식의 최소 가짜 DOM으로 chat.js + markdown.js를 함께 띄운다
    const doc = fakeDocument();
    const ids = new Map();
    const element = (tag = 'div') => {
        const el = doc.createElement(tag);
        const classes = new Set();
        Object.assign(el, {
            dataset: {}, hidden: false, disabled: false, value: '', title: '', listeners: {},
            classList: { contains: (c) => classes.has(c), toggle: (c, on) => { if (on ?? !classes.has(c)) classes.add(c); else classes.delete(c); } },
            addEventListener(name, cb) { el.listeners[name] = cb; }, scrollIntoView() {}, focus() {},
            querySelectorAll: () => [], ownerDocument: undefined
        });
        Object.defineProperty(el, 'className', { get: () => [...classes].join(' '), set: (v) => { classes.clear(); String(v).split(/\s+/).filter(Boolean).forEach((c) => classes.add(c)); } });
        return el;
    };
    const document = {
        getElementById(id) { if (!ids.has(id)) ids.set(id, element()); return ids.get(id); },
        createElement: element,
        createTextNode: doc.createTextNode
    };
    document.getElementById('agent-chat-panel').dataset.loggedIn = 'true';
    const events = [
        ['session', { session_id: 's1', agent: 'orchestrator' }],
        ['token', { text: '- a' }],
        ['done', { session_id: 's1', agent: 'orchestrator', answer: '추천\n- **Richmond**\n- Camden', lsoa_codes: [], boroughs: [], tool_calls: [] }]
    ];
    const window = {
        dispatchEvent() {}, matchMedia: () => ({ matches: false }), confirm: () => true, csrfHeaders: () => ({}),
        AgentChatStream: { async streamChat(request, handlers) { for (const [n, d] of events) handlers[n]?.(d); return 'done'; } }
    };
    const context = {
        window, document, console, AbortController,
        fetch: async () => ({ status: 200, ok: true, json: async () => ({ conversations: [], page: 0, size: 10, has_next: false }) }),
        sessionStorage: { getItem: () => null, setItem() {}, removeItem() {} },
        CustomEvent: class { constructor(type, options) { this.type = type; this.detail = options?.detail; } }
    };
    vm.createContext(context);
    for (const file of ['history.js', 'markdown.js', 'chat.js']) vm.runInContext(fs.readFileSync(jsPath(file), 'utf8'), context);
    const settle = async () => { for (let i = 0; i < 20; i += 1) await new Promise((r) => setImmediate(r)); };
    await settle();
    document.getElementById('agent-chat-input').value = '추천해줘';
    await document.getElementById('agent-chat-form').listeners.submit({ preventDefault() {} });
    await settle();
    const turn = document.getElementById('agent-chat-log').children.at(-1);
    const answer = turn.children[2];
    assert.equal(answer.children.map(shape).join(''), '<p>추천</p><ul><li><strong>Richmond</strong></li><li>Camden</li></ul>');
});
