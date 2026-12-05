const { test } = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const History = require(path.resolve(__dirname, '../../main/resources/static/js/agent-chat/history.js'));

const jsonResponse = (status, body) => ({ status, ok: status >= 200 && status < 300, json: async () => body });

function fakeFetch(status, body) {
    const calls = [];
    const impl = async (url, options) => { calls.push({ url, options }); return jsonResponse(status, body); };
    return { impl, calls };
}

const STORED = [
    { role: 'user', status: 'ok', content: '공원 많은 동네', lsoa_codes: [], boroughs: [], tool_calls: null },
    { role: 'assistant', status: 'ok', content: '**Southwark 029B**를 추천해요', lsoa_codes: ['E01004016'], boroughs: ['Southwark'],
        tool_calls: [{ name: 'search_lsoas', args: { limit: 1 } }] },
    { role: 'user', status: 'ok', content: '그 동네 숙소는?', lsoa_codes: [], boroughs: [], tool_calls: null },
    { role: 'assistant', status: 'error', content: 'OpenAI 장애', lsoa_codes: [], boroughs: [], tool_calls: null },
    { role: 'user', status: 'ok', content: '답이 저장되기 전 질문', lsoa_codes: [], boroughs: [], tool_calls: null }
];

test('listConversations asks for the most recent page with the session cookie', async () => {
    const page = { conversations: [{ id: 'c1', title: 't' }], page: 0, size: 10, has_next: false };
    const fetch = fakeFetch(200, page);
    assert.deepEqual(await History.listConversations({ size: 10, fetchImpl: fetch.impl }), page);
    assert.equal(fetch.calls[0].url, '/api/agent/conversations?page=0&size=10');
    assert.equal(fetch.calls[0].options.credentials, 'same-origin');
});

test('listConversations turns HTTP errors into readable messages', async () => {
    await assert.rejects(History.listConversations({ fetchImpl: fakeFetch(401, {}).impl }), /로그인이 필요해요/);
    await assert.rejects(History.listConversations({ fetchImpl: fakeFetch(500, {}).impl }), (error) => error.status === 500);
});

test('getConversation returns null for a missing or someone else\'s conversation (404)', async () => {
    const fetch = fakeFetch(404, { message: '대화를 찾을 수 없습니다.' });
    assert.equal(await History.getConversation('a/b', { fetchImpl: fetch.impl }), null);
    assert.equal(fetch.calls[0].url, '/api/agent/conversations/a%2Fb', 'ID는 주소에 맞게 인코딩');
    const detail = { id: 'c1', messages: STORED };
    assert.deepEqual(await History.getConversation('c1', { fetchImpl: fakeFetch(200, detail).impl }), detail);
});

test('deleteConversation sends DELETE with the CSRF header and treats 404 as already gone', async () => {
    const fetch = fakeFetch(204, null);
    assert.equal(await History.deleteConversation('c1', { headers: { 'X-CSRF-TOKEN': 't' }, fetchImpl: fetch.impl }), true);
    assert.equal(fetch.calls[0].options.method, 'DELETE');
    assert.deepEqual(fetch.calls[0].options.headers, { 'X-CSRF-TOKEN': 't' });
    assert.equal(await History.deleteConversation('c1', { fetchImpl: fakeFetch(404, {}).impl }), true);
    await assert.rejects(History.deleteConversation('c1', { fetchImpl: fakeFetch(403, {}).impl }), (error) => error.status === 403);
});

test('toTurns pairs each question with its answer, keeping failures and unanswered questions', () => {
    const turns = History.toTurns(STORED);
    assert.equal(turns.length, 3);
    assert.equal(turns[0].question, '공원 많은 동네');
    assert.deepEqual(turns[0].answer, {
        status: 'ok', content: '**Southwark 029B**를 추천해요', lsoa_codes: ['E01004016'], boroughs: ['Southwark'],
        tool_calls: [{ name: 'search_lsoas', args: { limit: 1 } }], usage: null, created_at: STORED[1].created_at || null
    });
    assert.equal(turns[1].answer.status, 'error');
    assert.equal(turns[1].answer.content, 'OpenAI 장애');
    assert.equal(turns[2].answer, null);
    assert.deepEqual(History.toTurns(undefined), []);
    assert.equal(History.toTurns([{ role: 'assistant', content: 'a' }])[0].question, '', '질문 없이 온 답');
});

test('lastHighlight restores the map from the last successful answer that had highlights', () => {
    assert.deepEqual(History.lastHighlight(History.toTurns(STORED)), { lsoaCodes: ['E01004016'], boroughs: ['Southwark'] });
    assert.deepEqual(History.lastHighlight([]), { lsoaCodes: [], boroughs: [] });
});

test('formatWhen shows time for today, month/day this year, full date otherwise', () => {
    const now = new Date(2026, 11, 4, 18, 0);
    assert.equal(History.formatWhen(new Date(2026, 11, 4, 9, 5).toISOString(), now), '09:05');
    assert.equal(History.formatWhen(new Date(2026, 11, 3, 9, 5).toISOString(), now), '12월 3일');
    assert.equal(History.formatWhen(new Date(2025, 0, 2).toISOString(), now), '2025. 1. 2.');
    assert.equal(History.formatWhen('not a date', now), '');
});
