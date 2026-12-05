// 9일 차: 로딩 표시(progress.js) — 예상 시간 계산, 남은 시간 문구, 단계, 그리고 chat.js와 붙였을 때
// 첫 글자가 오면 사라지고 걸린 시간을 localStorage에 기록하는지. 가짜 DOM(vm)으로 실행한다.
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const jsPath = (file) => path.resolve(__dirname, '../../main/resources/static/js/agent-chat', file);
const Progress = require(jsPath('progress.js'));

function memoryStorage(initial = {}) {
    const data = { ...initial };
    return {
        data,
        getItem: (key) => (key in data ? data[key] : null),
        setItem: (key, value) => { data[key] = String(value); },
        removeItem: (key) => { delete data[key]; }
    };
}

test('estimate uses the median of my recent first-text times, per route, with defaults when empty', () => {
    const empty = Progress.readStore(memoryStorage());
    assert.equal(Progress.estimateMs(empty, null), Progress.DEFAULT_MS.any);
    assert.equal(Progress.estimateMs(empty, 'fast'), Progress.DEFAULT_MS.fast);
    assert.equal(Progress.estimateMs(empty, 'full'), Progress.DEFAULT_MS.full);

    const storage = memoryStorage();
    [20000, 30000, 25000].forEach((ms) => Progress.record(storage, 'fast', ms));
    Progress.record(storage, 'full', 90000);
    const store = Progress.readStore(storage);
    assert.deepEqual(store.fast, [20000, 30000, 25000]);
    assert.equal(Progress.estimateMs(store, 'fast'), 25000);
    assert.equal(Progress.estimateMs(store, 'full'), 90000);
    assert.equal(Progress.estimateMs(store, null), 27500, '경로를 모르면 전체 중앙값');
});

test('record keeps the last 10 samples and ignores bad values and broken storage', () => {
    const storage = memoryStorage();
    for (let i = 1; i <= 12; i += 1) Progress.record(storage, 'fast', i * 1000);
    assert.deepEqual(Progress.readStore(storage).fast, [3000, 4000, 5000, 6000, 7000, 8000, 9000, 10000, 11000, 12000]);
    Progress.record(storage, 'fast', -1);
    Progress.record(storage, 'fast', 700000);
    Progress.record(storage, 'other', 1000);
    assert.equal(Progress.readStore(storage).fast.length, 10);

    const garbage = memoryStorage({ [Progress.STORAGE_KEY]: '{not json' });
    assert.deepEqual(Progress.readStore(garbage), { fast: [], full: [] });
    const throwing = { getItem() { throw new Error('blocked'); }, setItem() { throw new Error('blocked'); } };
    assert.deepEqual(Progress.record(throwing, 'fast', 1000).fast, [1000], '저장 못 해도 오류 없이');
    assert.deepEqual(Progress.readStore(null), { fast: [], full: [] });
});

test('remaining text counts down, rounds to 5 seconds, and changes once the estimate is passed', () => {
    assert.equal(Progress.remainingText(0, 30000), '약 30초 남음');
    assert.equal(Progress.remainingText(3000, 30000), '약 30초 남음', '27초 → 5초 단위로 올림');
    assert.equal(Progress.remainingText(25000, 30000), '약 5초 남음');
    assert.equal(Progress.remainingText(0, 80000), '약 1분 20초 남음');
    assert.equal(Progress.remainingText(0, 120000), '약 2분 남음');
    assert.equal(Progress.remainingText(30000, 30000), '조금 더 걸리고 있어요');
    assert.equal(Progress.remainingText(45000, 30000), '조금 더 걸리고 있어요');
});

test('stage follows the delegations and the route comes from the agent_start id', () => {
    assert.equal(Progress.stageIndex(0, 0), 0);
    assert.equal(Progress.stageIndex(2, 1), 1);
    assert.equal(Progress.stageIndex(2, 0), 2);
    assert.equal(Progress.kindOfAgentStart('fast-1a2b'), 'fast');
    assert.equal(Progress.kindOfAgentStart('call_abc'), 'full');
    assert.deepEqual(Progress.STAGES, ['질문 이해', '숙소·치안 분석', '답변 작성']);
});

// ---- chat.js와 함께 -----------------------------------------------------------------

function element(tagName = 'div') {
    const classes = new Set();
    const attrs = {};
    const el = {
        tagName: tagName.toUpperCase(), children: [], dataset: {}, hidden: false, disabled: false, value: '', title: '',
        listeners: {}, attrs,
        get textContent() { return el._text ?? el.children.map((c) => c.textContent ?? '').join(''); },
        set textContent(value) { el._text = String(value); el.children = []; },
        get className() { return [...classes].join(' '); },
        set className(value) { classes.clear(); String(value).split(/\s+/).filter(Boolean).forEach((c) => classes.add(c)); },
        classList: {
            contains: (c) => classes.has(c),
            toggle: (c, on) => { if (on ?? !classes.has(c)) classes.add(c); else classes.delete(c); }
        },
        append(...nodes) { el._text = undefined; el.children.push(...nodes); },
        replaceChildren(...nodes) { el._text = undefined; el.children = [...nodes]; },
        addEventListener(name, callback) { el.listeners[name] = callback; },
        setAttribute(name, value) { attrs[name] = value; }, scrollIntoView() {}, focus() {},
        querySelectorAll() { return []; }
    };
    return el;
}

const find = (node, className) => {
    if (node.classList?.contains(className)) return node;
    for (const child of node.children || []) {
        const hit = find(child, className);
        if (hit) return hit;
    }
    return null;
};

/** chat.js + progress.js를 띄운다. events의 각 항목은 [이름, data] 또는 'check'(그 시점의 답변 칸을 snapshots에 남김). */
function setup(events, storage) {
    const ids = new Map();
    const document = {
        getElementById(id) { if (!ids.has(id)) ids.set(id, element(id === 'agent-chat-input' ? 'textarea' : 'div')); return ids.get(id); },
        createElement: element,
        createTextNode: (text) => ({ textContent: text })
    };
    document.getElementById('agent-chat-panel').dataset.loggedIn = 'true';
    let clock = 1000;
    const snapshots = [];
    const answer = () => document.getElementById('agent-chat-log').children.at(-1).children[2];
    const window = {
        localStorage: storage,
        dispatchEvent() {}, matchMedia: () => ({ matches: false }), confirm: () => true, csrfHeaders: () => ({}),
        AgentChatStream: {
            async streamChat(request, handlers) {
                for (const item of events) {
                    if (item === 'check') {
                        // 그 순간의 값을 복사해 둔다(요소는 계속 바뀌므로)
                        const loader = find(answer(), 'agent-progress');
                        const stages = loader ? find(loader, 'agent-progress-stages').children : [];
                        snapshots.push({
                            cls: answer().className, text: answer().textContent, loader,
                            thinking: loader ? find(loader, 'agent-mascot').classList.contains('thinking') : false,
                            stageText: stages.map((s) => s.textContent), stageClass: stages.map((s) => s.className)
                        });
                        continue;
                    }
                    clock += 5000;
                    handlers[item[0]]?.(item[1]);
                }
                return 'done';
            }
        }
    };
    const context = {
        window, document, console, AbortController, Date: { now: () => clock },
        fetch: async () => ({ status: 200, ok: true, json: async () => ({ conversations: [], page: 0, size: 10, has_next: false }) }),
        sessionStorage: { getItem: () => null, setItem() {}, removeItem() {} },
        CustomEvent: class { constructor(type, options) { this.type = type; this.detail = options?.detail; } }
    };
    vm.createContext(context);
    vm.runInContext(fs.readFileSync(jsPath('history.js'), 'utf8'), context);
    vm.runInContext(fs.readFileSync(jsPath('progress.js'), 'utf8'), context);
    vm.runInContext(fs.readFileSync(jsPath('chat.js'), 'utf8'), context);
    return {
        snapshots,
        async ask(question) {
            for (let i = 0; i < 20; i += 1) await new Promise((resolve) => setImmediate(resolve));
            document.getElementById('agent-chat-input').value = question;
            await document.getElementById('agent-chat-form').listeners.submit({ preventDefault() {} });
            for (let i = 0; i < 20; i += 1) await new Promise((resolve) => setImmediate(resolve));
            return answer();
        }
    };
}

test('the loader shows stages and time while waiting, then disappears at the first token and records the time', async () => {
    const storage = memoryStorage();
    Progress.record(storage, 'fast', 20000);
    const env = setup([
        'check',
        ['session', { session_id: 's1' }],
        ['agent_start', { id: 'fast-1', agent: 'safety-agent', display_name: '치안 에이전트', task: 'q' }],
        'check',
        ['tool_start', { id: 't1', name: 'summarize_boroughs', args: {}, label: '자치구 비교 중', agent: 'safety-agent' }],
        ['tool_end', { id: 't1', name: 'summarize_boroughs', ok: true, summary: '자치구 3곳 비교', agent: 'safety-agent' }],
        'check',
        ['token', { text: '답' }],
        'check',
        ['agent_end', { id: 'fast-1', agent: 'safety-agent', display_name: '치안 에이전트', ok: true, summary: '도구 1번 사용' }],
        ['done', { session_id: 's1', answer: '답', lsoa_codes: [], boroughs: [], tool_calls: [] }]
    ], storage);
    const answer = await env.ask('치안 좋은 곳');
    const [atSend, afterStart, afterTool, afterToken] = env.snapshots;

    assert.equal(atSend.cls, 'agent-answer pending');
    assert.ok(atSend.loader, '보내자마자 로딩 표시');
    assert.ok(atSend.thinking, '생각 중 캐릭터');
    assert.deepEqual(atSend.stageText, ['질문 이해', '숙소·치안 분석', '답변 작성']);
    assert.deepEqual(atSend.stageClass, ['current', '', '']);
    assert.match(atSend.text, /0초 지남 · 약 20초 남음/, '내 빠른 경로 기록(20초)이 있어도 경로를 모를 때는 전체 중앙값');
    assert.deepEqual(afterStart.stageClass, ['done', 'current', ''], 'agent_start 뒤에는 분석 단계');
    assert.ok(afterTool.loader, '도구 단계에서도 로딩 표시 유지');
    assert.match(afterTool.text, /15초 지남 · 약 5초 남음/);
    assert.equal(afterToken.loader, null, '첫 글자가 오면 사라짐');
    assert.equal(afterToken.cls, 'agent-answer');
    assert.equal(answer.className, 'agent-answer');

    const store = Progress.readStore(storage);
    assert.equal(store.fast.length, 2, '첫 글자까지 걸린 시간을 빠른 경로 기록에 더함');
    assert.ok(store.fast[1] > 0);
});

test('the loader is replaced by the error and nothing is recorded when the stream fails', async () => {
    const storage = memoryStorage();
    const env = setup([
        ['session', { session_id: 's2' }],
        ['agent_start', { id: 'call_1', agent: 'safety-agent', display_name: '치안 에이전트', task: 'q' }],
        ['error', { message: '중단' }]
    ], storage);
    const answer = await env.ask('q');
    assert.equal(answer.className, 'agent-answer error');
    assert.equal(answer.textContent, '중단');
    assert.equal(find(answer, 'agent-progress'), null);
    assert.deepEqual(Progress.readStore(storage), { fast: [], full: [] });
});
