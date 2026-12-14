// [테스트 보고서] 보안 테스트(코드 수준) — 맛집 화면(restaurant.js)의 XSS.
// 서버는 이름·주소·음식 종류를 거르지 않고 그대로 돌려준다(RestaurantApiIntegrationTests).
// 그래서 화면이 사용자 입력을 HTML로 해석하지 않는지(textContent만 쓰는지)를 가짜 DOM·가짜 Google Maps로 확인한다.
// innerHTML·outerHTML·insertAdjacentHTML을 쓰면 바로 실패하는 가짜 DOM이다. docs/testing/test-report.md
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

const SOURCE = fs.readFileSync(path.resolve(__dirname, '../../main/resources/static/js/restaurant/restaurant.js'), 'utf8');
const PAYLOAD = '<img src=x onerror="window.__xss=1"><script>window.__xss=2</script>';

function fakeEnvironment({ restaurants, postResponse, loggedIn = true }) {
    const created = [];
    const htmlWrites = [];
    const listeners = {};

    function element(tag) {
        const el = {
            src: '',
            tagName: tag.toUpperCase(), children: [], dataset: {}, attributes: {}, className: '', hidden: false, disabled: false,
            checked: true, _text: '', _listeners: {}, parent: null, style: {},
            classList: { toggle() {}, add() {}, remove() {} },
            get textContent() { return el.children.length ? el.children.map((c) => c.textContent).join('') : el._text; },
            set textContent(v) { el.children = []; el._text = String(v); },
            set innerHTML(v) { htmlWrites.push(v); throw new Error('innerHTML 사용: ' + v); },
            set outerHTML(v) { htmlWrites.push(v); throw new Error('outerHTML 사용: ' + v); },
            insertAdjacentHTML(_, v) { htmlWrites.push(v); throw new Error('insertAdjacentHTML 사용: ' + v); },
            append(...nodes) { nodes.forEach((n) => { n.parent = el; }); el.children.push(...nodes); },
            prepend(...nodes) { nodes.forEach((n) => { n.parent = el; }); el.children.unshift(...nodes); },
            remove() { if (el.parent) el.parent.children = el.parent.children.filter((c) => c !== el); },
            setAttribute(name, value) { el.attributes[name] = String(value); },
            addEventListener(type, fn) { (el._listeners[type] ||= []).push(fn); },
            click() { (el._listeners.click || []).forEach((fn) => fn({ preventDefault() {} })); },
            focus() {},
            reset() {},
            removeAttribute() {},
            elements: { name: { focus() {} }, photo: { addEventListener() {}, files: [] } }
        };
        return el;
    }

    const byId = {};
    const scopeBox = element('div');
    scopeBox.dataset.loggedIn = String(loggedIn);
    const document = {
        body: { dataset: { activeMenu: 'restaurant' } },
        getElementById(id) { return (byId[id] ||= element('div')); },
        querySelector(selector) { return selector === '.restaurant-scope' ? scopeBox : null; },
        createElement(tag) { created.push(tag.toLowerCase()); return element(tag); },
        createTextNode(text) { return { tagName: '#text', textContent: String(text), children: [] }; }
    };

    const markers = [];
    const infoWindows = [];
    const google = {
        maps: {
            InfoWindow: class { constructor() { this.content = null; infoWindows.push(this); } setContent(c) { this.content = c; } open() {} close() {} },
            Marker: class {
                constructor(options = {}) { this.options = options; this.position = options.position; markers.push(this); }
                setMap() {} addListener() {} getPosition() { return this.position; } setPosition(p) { this.position = p; }
            },
            Size: class {}, Point: class {}
        }
    };
    const map = {
        get() { return []; }, setOptions() {}, panTo() {}, getZoom() { return 12; }, setZoom() {},
        addListener(type, fn) { listeners[`map:${type}`] = fn; }
    };
    const fetch = async (url, options = {}) => {
        if ((options.method || 'GET') === 'GET') {
            return { ok: true, status: 200, headers: { get: () => 'application/json' }, json: async () => restaurants, text: async () => '' };
        }
        return { ok: true, status: 201, json: async () => postResponse };
    };
    const window = { addEventListener(type, fn) { listeners[`window:${type}`] = fn; }, __xss: 0 };
    const context = vm.createContext({
        document, google, window, fetch, console: { error() {}, log() {} },
        confirm: () => true, csrfHeaders: () => ({ 'X-CSRF-TOKEN': 't' }), FormData: class {
            constructor() { this.values = { name: PAYLOAD, address: PAYLOAD, cuisineType: PAYLOAD, rating: '4.5' }; }
            get(key) { return this.values[key]; }
        }
    });
    vm.runInContext(SOURCE, context);
    return { context, document, byId, created, htmlWrites, markers, infoWindows, map, listeners, window };
}

const evil = (id) => ({
    id, name: PAYLOAD, address: PAYLOAD, cuisineType: PAYLOAD, rating: 4.5, latitude: 51.5, longitude: -0.1,
    lsoaName: PAYLOAD, safetyLevel: 2, authorNickname: PAYLOAD, mine: true
});

test('list items, delete button label and markers show restaurant text as plain text', async () => {
    const env = fakeEnvironment({ restaurants: [evil(1)] });
    await env.context.initRestaurants(env.map);

    const list = env.byId['restaurant-list'];
    assert.equal(list.children.length, 1);
    const item = list.children[0];
    const [focusButton, deleteButton] = item.children;
    assert.ok(focusButton.children[0].textContent.startsWith(PAYLOAD), '이름은 글자 그대로');
    assert.match(deleteButton.attributes['aria-label'], /<img src=x/, 'aria-label 속성 값(HTML로 해석되지 않음)');
    assert.equal(env.markers[0].options.title, PAYLOAD, '마커 title은 Maps가 속성으로 넣는다');
    assert.deepEqual(env.htmlWrites, []);
    assert.ok(!env.created.includes('script') && !env.created.includes('img'), '사용자 글자로 태그가 만들어지지 않는다');
    assert.equal(env.window.__xss, 0);
});

test('info window content is built with createElement + textContent only', async () => {
    const env = fakeEnvironment({ restaurants: [evil(7)] });
    await env.context.initRestaurants(env.map);

    env.byId['restaurant-list'].children[0].children[0].click();
    const content = env.infoWindows[0].content;
    assert.equal(typeof content, 'object', '정보창에 HTML 문자열이 아닌 DOM 노드를 넘긴다');
    const texts = [];
    (function walk(node) { if (node._text) texts.push(node._text); (node.children || []).forEach(walk); })(content);
    assert.ok(texts.includes(PAYLOAD), '이름·주소·지역이 글자로 들어 있다');
    assert.ok(texts.includes(`작성자 ${PAYLOAD}`));
    assert.deepEqual(env.htmlWrites, []);
});

test('registering a restaurant with a script name shows the success message as text', async () => {
    const env = fakeEnvironment({ restaurants: [], postResponse: evil(9) });
    await env.context.initRestaurants(env.map);

    // 추가 버튼 → 지도 클릭(위치 선택) → 저장
    env.byId['restaurant-add'].click();
    env.byId['restaurant-form'].hidden = true;
    env.listeners['map:click']({ latLng: { lat: () => 51.5, lng: () => -0.1 } });
    const submit = env.byId['restaurant-form']._listeners.submit[0];
    await submit({ preventDefault() {} });

    assert.equal(env.byId['restaurant-message'].textContent, `'${PAYLOAD}'을(를) 등록했습니다.`);
    assert.equal(env.byId['restaurant-list'].children.length, 1);
    assert.deepEqual(env.htmlWrites, []);
    assert.equal(env.window.__xss, 0);
});

test('only restaurants marked mine get a delete button; logged-out users cannot pick the mine scope', async () => {
    const env = fakeEnvironment({ restaurants: [{ ...evil(1), mine: false }], loggedIn: false });
    await env.context.initRestaurants(env.map);
    assert.equal(env.byId['restaurant-list'].children[0].children.length, 1, '남의 맛집에는 삭제 버튼이 없다');
    assert.equal(env.byId['restaurant-scope-mine'].disabled, true);
    assert.equal(env.byId['restaurant-scope-hint'].hidden, false);
});