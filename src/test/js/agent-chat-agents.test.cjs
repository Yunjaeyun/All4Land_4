// 6일 차: 오케스트레이터 진행 표시 — agent_start/agent_end 위임 줄과 agent가 붙은 도구 줄 ("치안 에이전트: 자치구 비교 중").
// chat.js를 가짜 DOM(vm)으로 실행한다 (agent-chat-restore 테스트와 같은 방식, jsdom 없음).
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const jsPath = (file) => path.resolve(__dirname, '../../main/resources/static/js/agent-chat', file);
const { buildEvidence, agentName, stepText } = require(jsPath('chat.js'));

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
        append(...nodes) { el.children.push(...nodes); },
        replaceChildren(...nodes) { el.children = [...nodes]; },
        addEventListener(name, callback) { listeners[name] = callback; },
        setAttribute() {}, scrollIntoView() {}, focus() {},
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

const settle = async () => { for (let i = 0; i < 20; i += 1) await new Promise((resolve) => setImmediate(resolve)); };

/** chat.js를 띄우고, 질문을 보내면 events(이벤트 이름, data)를 차례로 흘려보내는 가짜 스트림을 붙인다. */
function setup(events) {
    const ids = new Map();
    const document = {
        getElementById(id) { if (!ids.has(id)) ids.set(id, element(id === 'agent-chat-input' ? 'textarea' : 'div')); return ids.get(id); },
        createElement: element,
        createTextNode: (text) => ({ textContent: text })
    };
    document.getElementById('agent-chat-panel').dataset.loggedIn = 'true';
    const snapshots = [];
    const window = {
        dispatchEvent() {},
        matchMedia: () => ({ matches: false }),
        confirm: () => true,
        csrfHeaders: () => ({}),
        AgentChatStream: {
            async streamChat(request, handlers) {
                for (const [name, data] of events) {
                    handlers[name]?.(data);
                    snapshots.push(name);
                }
                return events.at(-1)[0];
            }
        }
    };
    const context = {
        window, document, console, AbortController,
        fetch: async () => ({ status: 200, ok: true, json: async () => ({ conversations: [], page: 0, size: 10, has_next: false }) }),
        sessionStorage: { getItem: () => null, setItem() {}, removeItem() {} },
        CustomEvent: class { constructor(type, options) { this.type = type; this.detail = options?.detail; } }
    };
    vm.createContext(context);
    vm.runInContext(fs.readFileSync(jsPath('history.js'), 'utf8'), context);
    vm.runInContext(fs.readFileSync(jsPath('chat.js'), 'utf8'), context);
    const el = (id) => document.getElementById(id);
    return {
        el,
        async ask(question) {
            await settle(); // 로드 때의 목록 불러오기가 끝난 뒤 질문한다 (끝나기 전이면 복원이 끼어든다)
            el('agent-chat-input').value = question;
            await el('agent-chat-form').listeners.submit({ preventDefault() {} });
            await settle();
            const turn = el('agent-chat-log').children.at(-1);
            return { turn, steps: turn.children[1].children, answer: turn.children[2] };
        }
    };
}

const text = (row) => row.children[1].textContent;
const sub = (row) => row.children[2].children;

const ORCHESTRATOR_STREAM = [
    ['session', { session_id: 's1', agent: 'orchestrator' }],
    ['agent_start', { id: 'd1', agent: 'safety-agent', display_name: '치안 에이전트', task: 'Camden 치안' }],
    ['agent_start', { id: 'd2', agent: 'accommodation-agent', display_name: '숙소 에이전트', task: 'Camden 숙소' }],
    // 병렬 실행이라 두 에이전트의 도구 이벤트가 섞여 온다. 같은 ID(t1)를 써도 에이전트별로 따로 맞춘다
    ['tool_start', { id: 't1', name: 'summarize_boroughs', args: { limit: 3 }, label: '자치구 비교 중', agent: 'safety-agent' }],
    ['tool_start', { id: 't1', name: 'search_accommodations', args: { borough: 'Camden' }, label: '숙소 찾는 중', agent: 'accommodation-agent' }],
    ['tool_end', { id: 't1', name: 'search_accommodations', ok: false, error: 'connection_failed', summary: '공간 데이터 서버 연결 실패', agent: 'accommodation-agent' }],
    ['agent_end', { id: 'd2', agent: 'accommodation-agent', display_name: '숙소 에이전트', ok: false, error: 'agent_error', summary: '에이전트 실행 오류' }],
    ['tool_end', { id: 't1', name: 'summarize_boroughs', ok: true, summary: '자치구 3곳 비교', agent: 'safety-agent' }],
    ['agent_end', { id: 'd1', agent: 'safety-agent', display_name: '치안 에이전트', ok: true, summary: '도구 1번 사용 · 지도 강조 3곳' }],
    ['token', { text: '종합 답' }],
    ['done', { session_id: 's1', agent: 'orchestrator', answer: '종합 답', lsoa_codes: [], boroughs: ['Camden'],
        tool_calls: [{ name: 'summarize_boroughs', args: { limit: 3 }, agent: 'safety-agent' },
            { name: 'search_accommodations', args: { borough: 'Camden' }, agent: 'accommodation-agent' }] }]
];

test('agentName and stepText prefix the specialist name, and leave single-agent steps alone', () => {
    assert.equal(stepText('자치구 비교 중', 'safety-agent'), '치안 에이전트: 자치구 비교 중');
    assert.equal(stepText('동네 조건 비교 중', undefined), '동네 조건 비교 중');
    assert.equal(agentName('new-agent', { 'new-agent': '새 에이전트' }), '새 에이전트', '스트림에서 받은 display_name 우선');
    assert.equal(agentName('unknown-agent'), 'unknown-agent');
    assert.equal(agentName(undefined), '');
});

test('taskPreview keeps the delegation row to one short line (8일 차: 실제 task는 200자 넘게 옴)', () => {
    const { taskPreview } = require(jsPath('chat.js'));
    assert.equal(taskPreview('Camden 치안'), 'Camden 치안');
    assert.equal(taskPreview(''), '작업 중');
    assert.equal(taskPreview(undefined), '작업 중');
    const long = '런던 전체에서 치안(기록된 사건 기준)이\n 비교적 좋은 자치구 상위 3곳을 선정하고, 각 자치구별로 다음 정보를 표 형태로 정리해서 알려줘: 자치구 이름, 치안 순위';
    const preview = taskPreview(long);
    assert.ok(preview.length <= 60, preview);
    assert.ok(preview.endsWith('…'));
    assert.ok(!preview.includes('\n'));
});

test('buildEvidence marks which agent ran each tool, also from stored tool_calls', () => {
    const live = buildEvidence([{ id: 't1', name: 'summarize_boroughs', args: {}, ok: true, summary: '자치구 3곳 비교', agent: 'safety-agent' }], []);
    assert.equal(live[0].title, '치안 에이전트: 자치구 비교');
    assert.equal(live[0].agent, '치안 에이전트');
    const restored = buildEvidence([], [{ name: 'search_accommodations', args: {}, agent: 'accommodation-agent' }, { name: 'search_lsoas', args: {} }]);
    assert.equal(restored[0].title, '숙소 에이전트: 숙소 검색');
    assert.equal(restored[1].title, '동네(LSOA) 조건 검색');
    assert.equal('agent' in restored[1], false, '단일 에이전트 기록은 5일 차와 같은 모양');
});

test('orchestrator stream shows a row per specialist with its own tool steps underneath', async () => {
    const env = setup(ORCHESTRATOR_STREAM);
    const { turn, steps, answer } = await env.ask('Camden 치안과 숙소');

    assert.equal(steps.length, 2, '위임 줄 두 개 (도구 줄은 그 아래에)');
    const [safety, stay] = steps;
    assert.equal(safety.classList.contains('agent-delegate'), true);
    assert.equal(safety.className, 'agent-step agent-delegate ok');
    assert.equal(text(safety), '치안 에이전트 완료 — 도구 1번 사용 · 지도 강조 3곳');
    assert.equal(stay.className, 'agent-step agent-delegate fail');
    assert.equal(text(stay), '숙소 에이전트 — 에이전트 실행 오류');

    assert.equal(sub(safety).length, 1);
    assert.equal(sub(safety)[0].className, 'agent-step agent-substep ok');
    assert.equal(text(sub(safety)[0]), '치안 에이전트: 자치구 3곳 비교');
    assert.equal(sub(stay).length, 1);
    assert.equal(sub(stay)[0].className, 'agent-step agent-substep fail');
    assert.equal(text(sub(stay)[0]), '숙소 에이전트: 공간 데이터 서버 연결 실패');

    assert.equal(answer.className, 'agent-answer');
    const evidence = turn.children.find((child) => child.className === 'agent-evidence');
    const titles = evidence.children[1].children.map((item) => item.children[0].textContent);
    assert.deepEqual(titles, ['✓ 치안 에이전트: 자치구 비교 — 자치구 3곳 비교', '⚠ 숙소 에이전트: 숙소 검색 — 공간 데이터 서버 연결 실패']);
});

test('while running, the step says which agent is working', async () => {
    const env = setup(ORCHESTRATOR_STREAM.slice(0, 4).concat([['error', { message: '중단' }]]));
    const { steps, answer } = await env.ask('q');
    const [safety, stay] = steps;
    // 도구가 시작된 시점의 문구, 오류로 끝나면 돌던 줄은 실패 표시
    assert.equal(text(sub(safety)[0]), '치안 에이전트: 자치구 비교 중');
    assert.equal(text(safety), '치안 에이전트 · Camden 치안');
    assert.equal(safety.className, 'agent-step agent-delegate fail');
    assert.equal(sub(safety)[0].className, 'agent-step agent-substep fail');
    assert.equal(stay.className, 'agent-step agent-delegate fail');
    assert.equal(answer.className, 'agent-answer error');
});

test('single-agent stream (no agent field) renders flat steps as before', async () => {
    const env = setup([
        ['session', { session_id: 's2', agent: 'geo-agent' }],
        ['tool_start', { id: 'c1', name: 'search_lsoas', args: {}, label: '동네 조건 비교 중' }],
        ['tool_end', { id: 'c1', name: 'search_lsoas', ok: true, summary: 'LSOA 2곳 찾음' }],
        ['done', { session_id: 's2', agent: 'geo-agent', answer: '답', lsoa_codes: [], boroughs: [], tool_calls: [{ name: 'search_lsoas', args: {} }] }]
    ]);
    const { steps } = await env.ask('q');
    assert.equal(steps.length, 1);
    assert.equal(steps[0].className, 'agent-step ok');
    assert.equal(text(steps[0]), 'LSOA 2곳 찾음');
});
