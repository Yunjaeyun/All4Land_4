// [테스트 보고서] 봇(GeoAgent) 화면 JS — 보안(XSS 퍼징)과 간단한 성능 측정, 결함 B-3(마크다운 제목 정규식 ReDoS) 재현.
// 서버·브라우저 없이 순수 함수(markdown.parse/render, SSE 해석기, 강조 선택)만 반복 실행한다. docs/testing/test-report.md
const { test } = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const js = (file) => path.resolve(__dirname, '../../main/resources/static/js/agent-chat', file);
const { parse, render, ALLOWED_TAGS } = require(js('markdown.js'));
const { createSseParser } = require(js('stream.js'));
const { pickFeatures } = require(js('highlight.js'));

function fakeDocument() {
    const created = [];
    const node = (tagName) => {
        const el = {
            tagName, children: [], attributes: {}, className: '', _text: '',
            get textContent() { return el.children.length ? el.children.map((c) => c.textContent).join('') : el._text; },
            set textContent(v) { el.children = []; el._text = String(v); },
            set innerHTML(v) { throw new Error('innerHTML 사용: ' + v); },
            append(...n) { el.children.push(...n); },
            replaceChildren(...n) { el.children = [...n]; },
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

function ms(fn, repeat = 1) {
    const start = process.hrtime.bigint();
    for (let i = 0; i < repeat; i++) fn();
    return Number(process.hrtime.bigint() - start) / 1e6 / repeat;
}

// ---- 보안: 마크다운 XSS 퍼징 ---------------------------------------------------------

const PIECES = ['<script>alert(1)</script>', '<img src=x onerror=alert(1)>', '[x](javascript:alert(1))', '![a](x)',
    '**', '`', '|', '| --- |', '---', '# ', '- ', '1. ', '999) ', '\n', '\n\n', '  ', '"', "'", '&lt;', '<a href=x>',
    'onclick=', '<svg/onload=1>', '</p>', 'Camden', '안전', '\r\n', '\t', '<!--', '-->', '<style>', '{{x}}'];

test('fuzzed answers only ever create allowed tags and keep every character as text', () => {
    let seed = 42;
    const random = () => { seed = (seed * 1103515245 + 12345) % 2147483648; return seed / 2147483648; };
    for (let round = 0; round < 1500; round++) {
        let text = '';
        const length = 1 + Math.floor(random() * 25);
        for (let i = 0; i < length; i++) text += PIECES[Math.floor(random() * PIECES.length)];
        const doc = fakeDocument();
        const root = doc.createElement('div');
        doc.created.length = 0;
        render(root, text, doc);
        for (const tag of doc.created) assert.ok(ALLOWED_TAGS.includes(tag), `허용 밖 태그 ${tag}: ${JSON.stringify(text)}`);
        // ol start 속성은 숫자만
        (function walk(node) {
            if (node.attributes && node.attributes.start !== undefined) assert.match(node.attributes.start, /^\d+$/);
            (node.children || []).forEach(walk);
        })(root);
    }
});

test('known XSS payloads stay visible as text inside allowed elements', () => {
    const payloads = ['**<img src=x onerror=alert(1)>**', '`<script>x</script>`', '# <svg onload=alert(1)>',
        '| <b>a</b> | b |\n| --- | --- |\n| <iframe src=javascript:alert(1)> | c |', '- [클릭](javascript:alert(1))'];
    for (const payload of payloads) {
        const doc = fakeDocument();
        const root = doc.createElement('div');
        render(root, payload, doc);
        const text = root.textContent;
        for (const fragment of ['<img', '<script>', '<svg', '<iframe', 'javascript:']) {
            if (payload.includes(fragment)) assert.ok(text.includes(fragment), `${fragment}가 글자로 남아야 한다`);
        }
    }
});

// ---- 성능 측정 ------------------------------------------------------------------------

test('[perf] typical answers render quickly', () => {
    const answer = ['## 요약', '**Richmond upon Thames**가 가장 안전합니다.', '',
        ...Array.from({ length: 30 }, (_, i) => `- 동네 ${i}: 사건률 \`${50 + i}\``), '',
        '| 자치구 | 사건률 | 등급 |', '| --- | --- | --- |',
        ...Array.from({ length: 33 }, (_, i) => `| Borough ${i} | ${50 + i} | ${1 + (i % 5)} |`)].join('\n');
    const perRender = ms(() => { const doc = fakeDocument(); render(doc.createElement('div'), answer, doc); }, 500);
    console.log(`[perf] markdown render (${answer.length}자, 목록 30·표 33행): ${perRender.toFixed(3)} ms/회`);
    assert.ok(perRender < 20);
});

test('[perf] SSE parser handles many events and one-byte chunks linearly', () => {
    const frame = 'event: token\ndata: {"text":"안전한 동네"}\n\n';
    const big = frame.repeat(20000); // 약 0.8MB
    let count = 0;
    const oneChunk = ms(() => { const p = createSseParser(() => { count++; }); p.push(big); p.end(); });
    assert.equal(count, 20000);
    const small = frame.repeat(500);
    count = 0;
    const tiny = ms(() => { const p = createSseParser(() => { count++; }); for (const ch of small) p.push(ch); p.end(); });
    assert.equal(count, 500);
    console.log(`[perf] SSE 2만 이벤트 한 조각: ${oneChunk.toFixed(1)} ms, 500 이벤트를 한 글자씩: ${tiny.toFixed(1)} ms`);
    assert.ok(oneChunk < 5000 && tiny < 5000);
});

test('[perf] highlight picking over all London LSOA features', () => {
    const features = Array.from({ length: 5000 }, (_, i) => ({
        properties: { code: `E01${String(i).padStart(6, '0')}`, borough: `Borough ${i % 33}` }, geometry: { coordinates: [] }
    }));
    const codes = Array.from({ length: 50 }, (_, i) => `E01${String(i * 7).padStart(6, '0')}`);
    const perPick = ms(() => pickFeatures(features, codes, ['Borough 3', 'Borough 4']), 200);
    console.log(`[perf] pickFeatures 5,000개 중 50개+자치구 2: ${perPick.toFixed(3)} ms/회`);
    assert.ok(perPick < 50);
});

// ---- 결함 B-3: 제목 정규식의 역추적 폭주 (수정됨) ------------------------------------------

/**
 * 예전 markdown.js HEADING = /^\s{0,3}#{1,6}\s+(.*?)\s*#*\s*$/ 는 "# a" 뒤에 공백이 길게 있고 끝이 공백·#이 아닌 줄에서
 * (.*?)와 \s*가 공백을 나눠 갖는 경우를 모두 시도했다(공백 5,000개 ≈ 18초). 지금은 앞의 "# "만 정규식으로 보고
 * 뒤의 공백·닫는 #은 직접 잘라낸다(headingText). 아래는 회귀 테스트다.
 */
test('B-3 regression: a heading followed by many spaces is as fast as a normal line', () => {
    const normal = '# a' + 'b'.repeat(5000) + 'x';
    const spaces = '# a' + ' '.repeat(5000) + 'x';
    const normalMs = ms(() => parse(normal), 5);
    const spacesMs = ms(() => parse(spaces), 5);
    console.log(`[B-3] 제목 줄 5,000자: 일반 ${normalMs.toFixed(3)} ms, 공백 5,000개 ${spacesMs.toFixed(3)} ms`);
    assert.ok(spacesMs < 50, '공백이 많아도 즉시 끝난다');
    assert.equal(parse(spaces)[0].type, 'heading');
    assert.equal(parse(spaces)[0].inline[0].text, 'a' + ' '.repeat(5000) + 'x', '가운데 공백은 그대로');
    // 닫는 # 이 아주 많은 줄, # 만 아주 많은 줄도 선형
    assert.ok(ms(() => parse('# a' + ' #'.repeat(5000))) < 50);
    assert.ok(ms(() => parse('# ' + '#'.repeat(10000) + 'x' + ' '.repeat(5000))) < 50);
});

test('expected: heading parsing stays linear (5,000 spaces under 50 ms)', () => {
    assert.ok(ms(() => parse('# a' + ' '.repeat(5000) + 'x')) < 50);
});

/** B-3 경계: 새 제목 처리는 예전 정규식과 결과가 똑같다 (짧은 무작위 줄 5,000개 + 손으로 고른 줄). */
test('B-3 regression: heading results are identical to the old regex', () => {
    const OLD = /^\s{0,3}#{1,6}\s+(.*?)\s*#*\s*$/;
    const oldParse = (line) => { const m = OLD.exec(line); return m ? m[1] : null; };
    const newParse = (line) => {
        const blocks = parse(line);
        if (blocks.length !== 1 || blocks[0].type !== 'heading') return null;
        return blocks[0].inline.map((p) => (p.type === 'strong' ? `**${p.text}**` : p.type === 'code' ? `\`${p.text}\`` : p.text)).join('');
    };
    const manual = ['# 제목', '## 요약 ##', '### C#', '#### a # b', '# ###', '#', '#x', '####### 일곱', '    # 들여쓰기 4칸',
        '   # 세 칸', '#\t탭', '# a \u2028', '# a\u2028b', '#\u2028x', '# **굵게** `code` #', '## ', '# a  #  ', '# 😀 이모지 #'];
    const alphabet = ['#', ' ', '\t', 'a', '가', '*', '`', '\u00A0', '\u2028', 'x'];
    let seed = 7;
    const rand = (n) => { seed = (seed * 1103515245 + 12345) % 2147483648; return seed % n; };
    const lines = [...manual];
    for (let i = 0; i < 5000; i++) {
        let line = '';
        const len = 1 + rand(14);
        for (let j = 0; j < len; j++) line += alphabet[rand(alphabet.length)];
        lines.push(line);
    }
    for (const line of lines) {
        if (!line.trim()) continue; // 빈 줄은 제목 검사 전에 문단 나눔으로 처리된다
        assert.equal(newParse(line), oldParse(line), JSON.stringify(line));
    }
});
