// chat.js의 "내 대화" 목록·복원·삭제를 가짜 DOM(vm)으로 확인한다 (custom-layer 테스트와 같은 방식, jsdom 없음).
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const js = (file) => fs.readFileSync(path.resolve(__dirname, '../../main/resources/static/js/agent-chat', file), 'utf8');

function element(tagName = 'div') {
    const listeners = {};
    const classes = new Set();
    const el = {
        tagName: tagName.toUpperCase(), children: [], dataset: {}, hidden: false, disabled: false, value: '', title: '',
        textContent: '', listeners,
        get className() { return [...classes].join(' '); },
        set className(value) { classes.clear(); String(value).split(/\s+/).filter(Boolean).forEach((c) => classes.add(c)); },
        classList: {
            contains: (c) => classes.has(c),
            toggle: (c, on) => { if (on ?? !classes.has(c)) classes.add(c); else classes.delete(c); }
        },
        get lastElementChild() { return el.children[el.children.length - 1] || null; },
        append(...nodes) { el.children.push(...nodes); },
        replaceChildren(...nodes) { el.children = [...nodes]; },
        addEventListener(name, callback) { listeners[name] = callback; },
        setAttribute() {}, scrollIntoView() {}, focus() {},
        click() { return listeners.click && listeners.click({ preventDefault() {} }); },
        querySelectorAll(selector) {
            const found = [];
            const matches = (node) => selector.startsWith('.') ? node.classList?.contains(selector.slice(1)) : node.tagName === selector.toUpperCase();
            const walk = (node) => (node.children || []).forEach((child) => { if (matches(child)) found.push(child); walk(child); });
            walk(el);
            return found;
        }
    };
    return el;
}

const STORED = [
    { role: 'user', status: 'ok', content: '공원 많은 동네', lsoa_codes: [], boroughs: [], tool_calls: null },
    { role: 'assistant', status: 'ok', content: 'Southwark 029B', lsoa_codes: ['E01004016'], boroughs: [], tool_calls: [{ name: 'search_lsoas', args: {} }] },
    { role: 'user', status: 'ok', content: '그 동네 숙소는?', lsoa_codes: [], boroughs: [], tool_calls: null },
    { role: 'assistant', status: 'error', content: 'OpenAI 장애', lsoa_codes: [], boroughs: [], tool_calls: null }
];

function setup({ stored = 'c1', routes }) {
    const ids = new Map();
    const document = {
        getElementById(id) { if (!ids.has(id)) ids.set(id, element(id === 'agent-chat-input' ? 'textarea' : 'div')); return ids.get(id); },
        createElement: element,
        createTextNode: (text) => ({ textContent: text })
    };
    const panel = document.getElementById('agent-chat-panel');
    panel.dataset.loggedIn = 'true';
    const storage = new Map(stored ? [['geoagent.sessionId', stored]] : []);
    const events = [];
    const calls = [];
    const fetch = async (url, options = {}) => {
        calls.push({ url, method: options.method || 'GET', headers: options.headers });
        const route = routes[`${options.method || 'GET'} ${url}`];
        const [status, body] = typeof route === 'function' ? route() : route || [404, {}];
        return { status, ok: status >= 200 && status < 300, json: async () => body };
    };
    const window = {
        dispatchEvent: (event) => events.push(event),
        matchMedia: () => ({ matches: true }),
        confirm: () => true,
        csrfHeaders: () => ({ 'X-CSRF-TOKEN': 'token' })
    };
    const context = {
        window, document, fetch, console,
        sessionStorage: { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, v), removeItem: (k) => storage.delete(k) },
        CustomEvent: class { constructor(type, options) { this.type = type; this.detail = options?.detail; } },
        AbortController
    };
    vm.createContext(context);
    vm.runInContext(js('history.js'), context);
    vm.runInContext(js('chat.js'), context);
    return { el: (id) => document.getElementById(id), storage, events, calls };
}

// vm 안에서 만든 객체는 프로토타입이 달라 deepStrictEqual에서 다르게 보이므로 평범한 객체로 바꿔 비교한다
const plain = (value) => JSON.parse(JSON.stringify(value));
const settle = async () => { for (let i = 0; i < 20; i += 1) await new Promise((resolve) => setImmediate(resolve)); };
const page = (...items) => [200, { conversations: items, page: 0, size: 10, has_next: false }];
const conv = (id, title) => ({ id, agent: 'geo-agent', title, created_at: '2026-12-04T00:00:00Z', updated_at: '2026-12-04T00:00:00Z' });

test('on load the recent conversations are listed and the last conversation is restored with its map highlight', async () => {
    const env = setup({ routes: {
        'GET /api/agent/conversations?page=0&size=10': page(conv('c1', '공원 많은 동네'), conv('c2', '둘째')),
        'GET /api/agent/conversations/c1': [200, { ...conv('c1', '공원 많은 동네'), messages: STORED }]
    } });
    await settle();

    const items = env.el('agent-chat-conversations').children;
    assert.equal(items.length, 2);
    assert.equal(env.el('agent-chat-history').hidden, false);
    assert.equal(items[0].classList.contains('active'), true, '복원한 대화가 목록에서 표시된다');
    assert.equal(items[1].classList.contains('active'), false);

    const turns = env.el('agent-chat-log').children;
    assert.equal(turns.length, 2, '질문·답 두 묶음');
    assert.equal(turns[0].children[0].textContent, '공원 많은 동네');
    assert.equal(turns[1].children[2].className, 'agent-answer error', '실패한 답은 오류로 보여준다');
    assert.equal(turns[1].children[2].textContent, 'OpenAI 장애');

    const highlight = env.events.filter((e) => e.type === 'agent-chat:highlight').at(-1);
    assert.deepEqual(plain(highlight.detail), { lsoaCodes: ['E01004016'], boroughs: [], fit: false }, '새로고침 복원은 지도를 움직이지 않고 강조만');
});

test('choosing another conversation restores it, and a missing one shows a notice', async () => {
    const env = setup({ stored: null, routes: {
        'GET /api/agent/conversations?page=0&size=10': page(conv('c1', '첫째'), conv('gone', '지워진 대화')),
        'GET /api/agent/conversations/c1': [200, { ...conv('c1', '첫째'), messages: STORED.slice(0, 2) }],
        'GET /api/agent/conversations/gone': [404, { message: '대화를 찾을 수 없습니다.' }]
    } });
    await settle();
    assert.equal(env.el('agent-chat-log').children.length, 0, '저장된 대화 ID가 없으면 빈 화면');

    const [first, gone] = env.el('agent-chat-conversations').children;
    first.children[0].click();
    await settle();
    assert.equal(env.storage.get('geoagent.sessionId'), 'c1', '고른 대화를 이어 쓴다');
    assert.equal(env.el('agent-chat-log').children.length, 1);
    assert.deepEqual(plain(env.events.at(-1).detail), { lsoaCodes: ['E01004016'], boroughs: [], fit: true }, '직접 고르면 지도도 맞춘다');

    gone.children[0].click();
    await settle();
    assert.match(env.el('agent-chat-history-status').textContent, /찾을 수 없어요/);
    assert.equal(env.storage.get('geoagent.sessionId'), 'c1', '보던 대화는 그대로');
});

test('a stored ID that no longer exists is forgotten quietly on load', async () => {
    const env = setup({ stored: 'deleted', routes: { 'GET /api/agent/conversations?page=0&size=10': page() } });
    await settle();
    assert.equal(env.storage.has('geoagent.sessionId'), false);
    assert.equal(env.el('agent-chat-history-status').hidden, false);
    assert.match(env.el('agent-chat-history-status').textContent, /아직 저장된 대화가 없어요/);
});

test('deleting the open conversation sends DELETE with CSRF, clears the screen and refreshes the list', async () => {
    let listed = page(conv('c1', '첫째'));
    const env = setup({ routes: {
        'GET /api/agent/conversations?page=0&size=10': () => listed,
        'GET /api/agent/conversations/c1': [200, { ...conv('c1', '첫째'), messages: STORED.slice(0, 2) }],
        'DELETE /api/agent/conversations/c1': () => { listed = page(); return [204, null]; }
    } });
    await settle();
    assert.equal(env.el('agent-chat-log').children.length, 1);

    env.el('agent-chat-conversations').children[0].children[1].click();
    await settle();
    const deleted = env.calls.find((call) => call.method === 'DELETE');
    assert.deepEqual(plain(deleted.headers), { 'X-CSRF-TOKEN': 'token' });
    assert.equal(env.storage.has('geoagent.sessionId'), false);
    assert.equal(env.el('agent-chat-log').children.length, 0);
    assert.equal(env.el('agent-chat-conversations').children.length, 0, '목록을 다시 불러온다');
});
