// 10일 차: 사용량 표시(usage.js)와 PDF 보고서(report.js)의 순수 함수, 그리고 패널(chat.js)의 사용량 띠·답변 토큰 줄·PDF 버튼.
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const file = (name) => path.resolve(__dirname, '../../main/resources/static/js/agent-chat', name);
const Usage = require(file('usage.js'));
const Report = require(file('report.js'));
const { pickFeatures } = require(file('highlight.js'));

const PRICING = { model: 'gpt-5-mini', input_per_1m: 0.25, cached_input_per_1m: 0.025, output_per_1m: 2.0 };
const USAGE = (overrides = {}) => ({
    questions: { used: 3, limit: 100, remaining: 97, resets_at: '2026-12-05T15:00:00Z', retry_after_seconds: 0 },
    per_minute: { limit: 10, remaining: 9, retry_after_seconds: 0 },
    tokens_today: { input_tokens: 9000, cached_input_tokens: 0, output_tokens: 1500, total_tokens: 10500, answers: 3, cost_usd: 0.00525 },
    daily_token_budget: null,
    pricing: PRICING,
    ...overrides
});

// ---- usage.js ----

test('tokens and dollars are formatted compactly', () => {
    assert.equal(Usage.formatTokens(12345), '12,345');
    assert.equal(Usage.formatTokens(1_250_000), '1.3M');
    assert.equal(Usage.formatTokens(undefined), '0');
    assert.equal(Usage.formatCost(0), '$0');
    assert.equal(Usage.formatCost(0.00004), '<$0.0001');
    assert.equal(Usage.formatCost(0.00525), '$0.0053');
    assert.equal(Usage.formatCost(0.125), '$0.125');
    assert.equal(Usage.formatCost(3.456), '$3.46');
});

test('answer cost uses the configured prices and bills cached input at the cached rate', () => {
    assert.equal(Usage.costOf({ input_tokens: 1_000_000, output_tokens: 1_000_000 }, PRICING), 2.25);
    assert.ok(Math.abs(Usage.costOf({ input_tokens: 1_000_000, cached_input_tokens: 400_000, output_tokens: 0 }, PRICING) - 0.16) < 1e-12);
    assert.equal(Usage.costOf({ input_tokens: 10 }, null), null);
    assert.equal(Usage.answerLine({ input_tokens: 2400, output_tokens: 170 }, PRICING), '토큰 입력 2,400 · 출력 170 · 약 $0.0009');
    assert.equal(Usage.answerLine({ input_tokens: 2400, output_tokens: 170 }, null), '토큰 입력 2,400 · 출력 170', '단가를 모르면 비용 없이');
    assert.equal(Usage.answerLine(null, PRICING), null, '9일 차 이전 답변·오류는 줄이 없다');
    assert.equal(Usage.answerLine({ input_tokens: 0, output_tokens: 0 }, PRICING), null);
});

test('strip shows remaining questions and today\'s tokens', () => {
    const model = Usage.stripModel(USAGE());
    assert.equal(model.questions, '오늘 남은 질문 97/100');
    assert.equal(model.tokens, '오늘 쓴 토큰 10,500 · 약 $0.0053');
    assert.equal(model.blocked, false);
    assert.equal(model.limitText, '');
    assert.equal(model.budget, null, '예산을 정하지 않으면 막대가 없다');
});

test('when the daily limit is used up the strip says when it comes back', () => {
    const now = new Date(2026, 11, 5, 21, 0, 0); // 보는 사람 시간 21:00
    const model = Usage.stripModel(USAGE({ questions: { used: 100, limit: 100, remaining: 0, retry_after_seconds: 3 * 3600 } }), now);
    assert.equal(model.questions, '오늘 남은 질문 0/100');
    assert.equal(model.blocked, true);
    assert.equal(model.limitText, '오늘 질문을 다 썼어요 · 내일 00:00에 다시 쓸 수 있어요');
});

test('when the per-minute limit is hit the strip says how many seconds to wait', () => {
    const model = Usage.stripModel(USAGE({ per_minute: { limit: 10, remaining: 0, retry_after_seconds: 23 } }));
    assert.equal(model.blocked, true);
    assert.equal(model.limitText, '1분에 10번까지예요 · 23초 뒤 다시 보낼 수 있어요');
    assert.equal(Usage.retryText(125), '3분 뒤');
    assert.equal(Usage.retryText(0), '');
    assert.equal(Usage.retryText(3600 * 2, new Date(2026, 11, 5, 9, 15)), '11:15');
});

test('budget bar compares today\'s tokens with GEOAGENT_DAILY_TOKEN_BUDGET and caps at 100%', () => {
    assert.deepEqual(Usage.stripModel(USAGE({ daily_token_budget: 42000 })).budget,
        { percent: 25, over: false, text: '오늘 예산 10,500 / 42,000 토큰 (25%)' });
    const over = Usage.stripModel(USAGE({ daily_token_budget: 5000 })).budget;
    assert.equal(over.percent, 100);
    assert.equal(over.over, true);
    assert.match(over.text, /\(210%\)/);
});

test('fetchUsage reads the usage API and reports HTTP errors with their status', async () => {
    const calls = [];
    const ok = async (url, options) => { calls.push({ url, options }); return { ok: true, status: 200, json: async () => USAGE() }; };
    assert.equal((await Usage.fetchUsage({ fetchImpl: ok })).questions.remaining, 97);
    assert.equal(calls[0].url, '/api/agent/usage');
    assert.equal(calls[0].options.credentials, 'same-origin');
    await assert.rejects(Usage.fetchUsage({ fetchImpl: async () => ({ ok: false, status: 401 }) }), (error) => error.status === 401);
});

// ---- report.js ----

const square = (code, borough, x, y, size = 0.01) => ({
    type: 'Feature',
    properties: { code, borough, name: `${borough} ${code.slice(-3)}` },
    geometry: { type: 'Polygon', coordinates: [[[x, y], [x + size, y], [x + size, y + size], [x, y + size], [x, y]]] }
});
const FEATURES = [
    square('E01000001', 'Camden', -0.15, 51.53),
    square('E01000002', 'Camden', -0.14, 51.53),
    square('E01000003', 'Islington', -0.11, 51.54),
    { type: 'Feature', properties: { code: 'E01000004', borough: 'Bromley' },
      geometry: { type: 'MultiPolygon', coordinates: [[[[0.05, 51.38], [0.06, 51.38], [0.06, 51.39], [0.05, 51.38]]]] } }
];

test('report URL carries the conversation ID and the turn (or all)', () => {
    assert.equal(Report.reportUrl('c 1', 2), '/agent-chat/report?id=c+1&turn=2');
    assert.equal(Report.reportUrl('c1', 'all'), '/agent-chat/report?id=c1&turn=all');
    assert.equal(Report.reportUrl('c1'), '/agent-chat/report?id=c1');
});

test('the panel finds which stored turn an answer is, falling back to the last good answer', () => {
    const turns = [
        { question: 'a', answer: { status: 'ok', content: '첫 답' } },
        { question: 'b', answer: { status: 'error', content: '오류' } },
        { question: 'c', answer: { status: 'ok', content: '둘째 답' } },
        { question: 'd', answer: null }
    ];
    assert.equal(Report.findTurnIndex(turns, '첫 답'), 0);
    assert.equal(Report.findTurnIndex(turns, ' 둘째 답\n'), 2, '앞뒤 공백은 무시');
    assert.equal(Report.findTurnIndex(turns, '모르는 답'), 2);
    assert.equal(Report.findTurnIndex([], 'x'), -1);
    assert.deepEqual(Report.selectTurns(turns, '0').map((e) => e.index), [0]);
    assert.deepEqual(Report.selectTurns(turns, 'all').map((e) => e.index), [0, 1, 2], '답이 있는 묶음만');
    assert.deepEqual(Report.selectTurns(turns, null).map((e) => e.index), [2], '번호가 없으면 마지막 정상 답변');
    assert.deepEqual(Report.selectTurns(turns, '9'), []);
    assert.deepEqual(Report.selectTurns(turns, 'x'), []);
});

test('map zooms to the highlighted LSOAs, keeps nearby context and draws highlighted ones separately', () => {
    const model = Report.buildMap(FEATURES, ['e01000001'], [], { width: 600, pick: pickFeatures });
    assert.equal(model.counts.lsoa, 1);
    assert.equal(model.lsoa.length, 1);
    assert.equal(model.whole, false);
    assert.equal(model.context.length, 1, '옆 Camden LSOA만 범위 안, 멀리 있는 Islington·Bromley는 빠진다');
    assert.ok(model.height >= 600 * 0.45 && model.height <= 600, '세로:가로 0.45~1.0');
    assert.match(model.lsoa[0], /^M[\d. L]+Z$/);
    assert.deepEqual(model.lsoaNames, ['Camden 001 (E01000001)']);
    // 모든 점이 그림 안에 있다
    const numbers = model.lsoa[0].match(/-?[\d.]+/g).map(Number);
    numbers.forEach((n, i) => assert.ok(n >= 0 && n <= (i % 2 ? model.height : 600), `점 ${n}`));
});

test('borough highlights, missing codes and the no-highlight case', () => {
    const borough = Report.buildMap(FEATURES, ['E09999999'], ['camden'], { pick: pickFeatures });
    assert.equal(borough.counts.borough, 2);
    assert.deepEqual(borough.boroughNames, ['Camden']);
    assert.deepEqual(borough.missingCodes, ['E09999999']);
    const none = Report.buildMap(FEATURES, [], [], { pick: pickFeatures });
    assert.equal(none.whole, true);
    assert.equal(none.context.length, 4, '강조가 없으면 런던 전체를 옅게');
    assert.equal(Report.buildMap([], ['E1'], [], { pick: pickFeatures }).height, 0);
});

test('mapSvg groups each kind into one path and never uses innerHTML', () => {
    const created = [];
    const node = (name) => {
        const el = { name, attributes: {}, children: [], setAttribute(k, v) { el.attributes[k] = v; }, append(...n) { el.children.push(...n); } };
        Object.defineProperty(el, 'innerHTML', { set() { throw new Error('innerHTML 사용'); } });
        return el;
    };
    const doc = { createElementNS(ns, name) { created.push(ns); return node(name); } };
    const svg = Report.mapSvg(Report.buildMap(FEATURES, ['E01000001'], ['Islington'], { width: 400, pick: pickFeatures }), doc);
    assert.equal(svg.attributes.viewBox.startsWith('0 0 400 '), true);
    assert.deepEqual(svg.children.map((p) => p.attributes.class), ['context', 'borough', 'lsoa']);
    assert.ok(created.every((ns) => ns === 'http://www.w3.org/2000/svg'));
    assert.match(svg.attributes['aria-label'], /동네 1곳/);
});

test('report times are shown as local YYYY-MM-DD HH:MM', () => {
    assert.equal(Report.formatDateTime(new Date(2026, 11, 5, 9, 7)), '2026-12-05 09:07');
    assert.equal(Report.formatDateTime('not a date'), '');
});

// ---- chat.js: 사용량 띠 · 답변 토큰 줄 · PDF 버튼 (가짜 DOM) ----

function element(tagName = 'div') {
    const listeners = {};
    const classes = new Set();
    const attributes = {};
    const el = {
        tagName: tagName.toUpperCase(), children: [], dataset: {}, hidden: false, disabled: false, value: '', title: '',
        textContent: '', style: {}, attributes, listeners,
        get className() { return [...classes].join(' '); },
        set className(value) { classes.clear(); String(value).split(/\s+/).filter(Boolean).forEach((c) => classes.add(c)); },
        classList: {
            contains: (c) => classes.has(c),
            toggle: (c, on) => { if (on ?? !classes.has(c)) classes.add(c); else classes.delete(c); },
            add: (c) => classes.add(c)
        },
        get lastElementChild() { return el.children[el.children.length - 1] || null; },
        append(...nodes) { el.children.push(...nodes); },
        replaceChildren(...nodes) { el.children = [...nodes]; },
        addEventListener(name, callback) { listeners[name] = callback; },
        setAttribute(k, v) { attributes[k] = v; }, removeAttribute(k) { delete attributes[k]; }, scrollIntoView() {}, focus() {},
        click() { return listeners.click && listeners.click({ preventDefault() {} }); },
        querySelectorAll(selector) {
            const found = [];
            const [cls, attr] = selector.replace(/^\./, '').split(/\[data-|\]/);
            const matches = (node) => node.classList?.contains(cls) && (!attr || node.dataset[attr.replace(/-(\w)/g, (_, c) => c.toUpperCase())] !== undefined);
            const walk = (node) => (node.children || []).forEach((child) => { if (matches(child)) found.push(child); walk(child); });
            walk(el);
            return found;
        }
    };
    return el;
}

function find(root, className) {
    if (root.classList?.contains(className)) return root;
    for (const child of root.children || []) {
        const hit = find(child, className);
        if (hit) return hit;
    }
    return null;
}

const STORED = [
    { role: 'user', status: 'ok', content: '공원 많은 동네', created_at: '2026-12-05T01:00:00Z' },
    { role: 'assistant', status: 'ok', content: 'Southwark 029B', lsoa_codes: ['E01004016'], boroughs: [], tool_calls: [],
      usage: { input_tokens: 2400, output_tokens: 170 }, created_at: '2026-12-05T01:00:20Z' },
    { role: 'user', status: 'ok', content: '옛 질문' },
    { role: 'assistant', status: 'ok', content: '9일 차 답', lsoa_codes: [], boroughs: [], tool_calls: [] }
];

function setup(usageRoute) {
    const ids = new Map();
    const document = {
        getElementById(id) { if (!ids.has(id)) ids.set(id, element(id === 'agent-chat-input' ? 'textarea' : 'div')); return ids.get(id); },
        createElement: element,
        createTextNode: (text) => ({ textContent: text })
    };
    document.getElementById('agent-chat-panel').dataset.loggedIn = 'true';
    const routes = {
        'GET /api/agent/conversations?page=0&size=10': [200, { conversations: [{ id: 'c1', agent: 'orchestrator', title: 't' }], has_next: false }],
        'GET /api/agent/conversations/c1': [200, { id: 'c1', title: 't', messages: STORED }],
        'GET /api/agent/usage': usageRoute
    };
    const opened = [];
    const window = {
        dispatchEvent() {}, matchMedia: () => ({ matches: true }), confirm: () => true, csrfHeaders: () => ({}),
        open(url) { const popup = { location: { href: url }, close() { popup.closed = true; } }; opened.push(popup); return popup; },
        location: { href: '/map' }
    };
    const context = {
        window, document, console, URLSearchParams,
        fetch: async (url, options = {}) => {
            const [status, body] = routes[`${options.method || 'GET'} ${url}`] || [404, {}];
            return { status, ok: status >= 200 && status < 300, json: async () => body };
        },
        sessionStorage: { getItem: () => 'c1', setItem() {}, removeItem() {} },
        CustomEvent: class { constructor(type, options) { this.type = type; this.detail = options?.detail; } },
        AbortController
    };
    vm.createContext(context);
    ['history.js', 'markdown.js', 'usage.js', 'report.js', 'chat.js'].forEach((name) => vm.runInContext(fs.readFileSync(file(name), 'utf8'), context));
    return { el: (id) => document.getElementById(id), opened };
}

const settle = async () => { for (let i = 0; i < 30; i += 1) await new Promise((resolve) => setImmediate(resolve)); };

test('panel shows the usage strip, token line on answers that have usage, and a PDF button on every answer', async () => {
    const env = setup([200, USAGE({ daily_token_budget: 42000 })]);
    await settle();
    const strip = env.el('agent-chat-usage');
    assert.equal(strip.hidden, false);
    assert.equal(find(strip, 'agent-usage-questions').textContent, '오늘 남은 질문 97/100');
    assert.equal(find(strip, 'agent-usage-bar').attributes['aria-valuenow'], '25');

    const [first, second] = env.el('agent-chat-log').children;
    assert.equal(find(first, 'agent-usage-answer').textContent, '토큰 입력 2,400 · 출력 170 · 약 $0.0009');
    assert.equal(find(second, 'agent-usage-answer'), null, 'usage 없는 옛 답변은 토큰 줄이 없다');
    assert.ok(find(second, 'agent-pdf-button'), '그래도 PDF 버튼은 있다');

    find(second, 'agent-pdf-button').click();
    await settle();
    assert.equal(env.opened.length, 1);
    assert.equal(env.opened[0].location.href, '/agent-chat/report?id=c1&turn=1', '복원한 답변은 그 번호로 연다');
});

test('a blocked user sees when they can ask again, and a failing usage API hides the strip', async () => {
    const blocked = setup([200, USAGE({ questions: { used: 100, limit: 100, remaining: 0, retry_after_seconds: 30 } })]);
    await settle();
    const strip = blocked.el('agent-chat-usage');
    assert.equal(strip.classList.contains('blocked'), true);
    assert.equal(find(strip, 'agent-usage-limit').textContent, '오늘 질문을 다 썼어요 · 30초 뒤에 다시 쓸 수 있어요');

    const failing = setup([500, {}]);
    await settle();
    assert.equal(failing.el('agent-chat-usage').hidden, true);
    const line = find(failing.el('agent-chat-log').children[0], 'agent-usage-answer');
    assert.equal(line.textContent, '토큰 입력 2,400 · 출력 170', '단가를 못 받으면 비용 없이 토큰만');
});
