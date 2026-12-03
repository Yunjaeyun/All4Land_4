const { test } = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const js = (file) => path.resolve(__dirname, '../../main/resources/static/js/agent-chat', file);
const { pickFeatures } = require(js('highlight.js'));
const { buildEvidence, formatArgs } = require(js('chat.js'));

const feature = (code, borough) => ({ type: 'Feature', properties: { code, borough }, geometry: { type: 'Polygon', coordinates: [[[0, 51], [0.1, 51], [0, 51.1], [0, 51]]] } });
const FEATURES = [
    feature('E01000001', 'City of London'),
    feature('E01003800', 'Richmond upon Thames'),
    feature('E01003801', 'Richmond upon Thames'),
    feature('E01000500', 'Camden')
];

test('pickFeatures highlights done.lsoa_codes by properties.code, ignoring case', () => {
    const picked = pickFeatures(FEATURES, ['e01003800', 'E01000500'], []);
    assert.deepEqual(picked.lsoa.map((f) => f.properties.code), ['E01003800', 'E01000500']);
    assert.deepEqual(picked.borough, []);
    assert.deepEqual(picked.missingCodes, []);
});

test('pickFeatures adds borough areas without repeating LSOAs already highlighted', () => {
    const picked = pickFeatures(FEATURES, ['E01003800'], ['Richmond upon Thames']);
    assert.deepEqual(picked.lsoa.map((f) => f.properties.code), ['E01003800']);
    assert.deepEqual(picked.borough.map((f) => f.properties.code), ['E01003801']);
});

test('pickFeatures reports codes the map does not have and handles empty input', () => {
    assert.deepEqual(pickFeatures(FEATURES, ['E09999999'], []).missingCodes, ['E09999999']);
    const empty = pickFeatures(FEATURES, undefined, null);
    assert.equal(empty.lsoa.length + empty.borough.length, 0);
});

test('buildEvidence lists each tool with its result summary and data source', () => {
    const evidence = buildEvidence([
        { id: 'call_1', name: 'summarize_boroughs', args: { sort: 'crimeRate', limit: 3 }, ok: true, summary: '자치구 3곳 비교' },
        { id: 'call_2', name: 'search_accommodations', args: { borough: ['Camden'] }, ok: false, summary: '공간 데이터 서버 연결 실패' }
    ], []);
    assert.equal(evidence.length, 2);
    assert.equal(evidence[0].title, '자치구 비교');
    assert.equal(evidence[0].args, 'sort=crimeRate · limit=3');
    assert.match(evidence[0].source, /data\.police\.uk 2024/);
    assert.equal(evidence[1].ok, false);
    assert.match(evidence[1].source, /Kaggle London Airbnb/);
});

test('buildEvidence falls back to done.tool_calls and unknown tools keep their name', () => {
    const evidence = buildEvidence([], [{ name: 'new_tool', args: {} }]);
    assert.deepEqual(evidence, [{ name: 'new_tool', title: 'new_tool', args: '', summary: '', ok: true, source: '공간 데이터 API' }]);
    assert.equal(formatArgs({ a: null, b: '', c: 0, d: { x: 1 } }), 'c=0 · d={"x":1}');
});
