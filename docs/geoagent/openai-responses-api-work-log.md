# AI 서버 OpenAI 새 모델 대응 작업 기록 (Responses API + gpt-5.4-mini)

- 날짜: 2026-12-14
- 브랜치: `jaewon3640/openai-model-fix` (팀 저장소 main `c9fbb7f`에서 시작). **커밋·push·PR 안 함**: 변경은 작업 트리에만 있다.
- 실행 환경: 실제 OpenAI 호출, 서버·Docker 실행 없음. `.env`는 열지 않았다. 테스트는 모두 오프라인이다(가짜 모델, 가짜 HTTP transport).
- 테스트: ai-server `pytest` **191개 통과, 실패 0** (182 → +9, `tests/test_responses_api.py`).
  ruff는 새 오류 0개. 기준 커밋 `c9fbb7f`에도 있던 19건(import 정렬, 안 쓰는 noqa 등, 이번에 손대지 않은 파일)은 그대로다.

## 0. 배경 (운영에서 확인한 사실)

1. OpenAI가 `gpt-5-mini`를 폐기했다: `404 - The model 'gpt-5-mini' has been deprecated`.
2. 새 모델(`gpt-5.4-mini`, `gpt-5.4-nano`, `gpt-5.4`, `gpt-5.5`)은 `/v1/chat/completions`에서 **함수 도구 + `reasoning_effort`** 를 같이 보내면 400을 낸다:
   `Function tools with reasoning_effort are not supported for gpt-5.4-mini in /v1/chat/completions. To use function tools, use /v1/responses or set reasoning_effort to 'none'.`
3. 에이전트 3개(orchestrator, safety-agent, accommodation-agent)는 `reasoning_effort: low`로 속도를 맞춰 두었고, 이 설정은 유지한다.
   운영은 임시로 `OPENAI_MODEL=gpt-5.1`(Chat Completions에서도 이 조합을 받아 주는 모델)로 버티는 중이었다.

결론: ChatOpenAI를 **Responses API(`/v1/responses`)** 로 바꾸고 기본 모델을 `gpt-5.4-mini`로 올린다.

## 1. 요청 흐름 (텍스트 구조도)

```
브라우저 (AI 분석 패널)
   │  POST /api/agent/chat/stream  (로그인 세션, 호출 제한)
   ▼
Spring Boot backend ───────────────────────────────────────────────┐
   │  POST {ai-server}/chat/stream                                  │ 공간 API
   │  X-Internal-Token, {message, session_id, agent, history}       │ /api/agent/** (도구가 부름)
   ▼                                                                │
ai-server (FastAPI + LangGraph)                                     │
   │  streaming.chat_events                                         │
   │    ├─ UsageCollector (콜백: 모든 LLM 호출의 usage 합계)        │
   │    └─ AnswerTokenFilter (답 텍스트 조각만 token 이벤트로)      │
   │  graph.astream(stream_mode=[custom, messages, values])         │
   │    orchestrator ─(delegate_task)─▶ safety/accommodation agent ─┤ tools 노드 → httpx → Spring
   │                  (빠른 경로: direct → 전문 에이전트 바로)       │
   ▼                                                                │
ChatOpenAI  (runtime.chat_model_options)  ◀─────────────────────────┘
   │  use_responses_api=True, output_version="responses/v1"
   │  model = agent.yaml model 또는 OPENAI_MODEL(기본 gpt-5.4-mini)
   │  reasoning = {"effort": "low"}   ← agent.yaml reasoning_effort
   │  tools = [{"type": "function", "name": ..., "parameters": ...}]
   ▼
OpenAI  POST /v1/responses  (stream=true)
   │  SSE: response.created → output_item.added(reasoning/message/function_call)
   │       → output_text.delta* / function_call_arguments.delta* → response.completed(usage)
   ▼
ai-server → Spring → 브라우저:  session → tool_start/tool_end* → token* → done{answer, usage, tool_calls, ...}
```

## 2. 바꾼 코드

### 2-1. `ai-server/geoagent/runtime.py`: Responses API로 호출

- `chat_model_options(spec, settings)`를 새로 만들었다. `ChatOpenAI`에 넘길 인자(키 제외)를 돌려준다. 키 없이 테스트하려고 뺐다.
  - `use_responses_api=True`: `/v1/responses`로 보낸다. 새 모델이 함수 도구와 추론 강도를 같이 받는 경로다.
  - `reasoning={"effort": effort}`: Responses API 형식이다. effort는 예전처럼 `agent.yaml`의 `reasoning_effort`, 없으면
    `OPENAI_REASONING_EFFORT`이고, 둘 다 없으면 보내지 않는다. 설치된 langchain-openai 1.8.5는 `reasoning_effort`도 Responses용으로
    바꿔 주지만(`_construct_responses_api_payload`), 그 변환에 기대지 않고 처음부터 Responses 형식으로 넘긴다.
  - `output_version="responses/v1"`: `AIMessage.content` 형식을 블록 리스트로 고정한다. langchain-openai 1.x의 기본값이지만
    환경변수 `LC_OUTPUT_VERSION`이 바꾸지 못하게 명시했다. `v0`(옛 문자열 형식 흉내)은 일부러 쓰지 않았다. 앞으로 langchain이 지원할
    형식은 `responses/v1`이고, 블록 리스트는 아래 2-2에서 처리한다.
  - `stream_usage=True`는 남겼다. Responses API 경로에서는 쓰이지 않는다(usage는 `response.completed`에 항상 온다). 다만 Chat Completions로
    되돌려도 usage가 끊기지 않게 하려고 둔다. `stream_options`는 Responses 요청에 붙지 않는 것을 라이브러리 코드에서 확인했다.
- `llm_for`는 `ChatOpenAI(api_key=..., **chat_model_options(spec, settings))` 한 줄이 되었다.

### 2-2. `ai-server/geoagent/schemas.py`: 블록 리스트에서 텍스트 꺼내기

Responses API(`responses/v1`)의 AIMessage 모양:

```python
AIMessage(content=[
    {"type": "reasoning", "id": "rs_..", "summary": [], "index": 0},
    {"type": "text", "text": "자치구 자료를 찾아볼게요.", "phase": "commentary", "id": "msg_..", "index": 1},
    {"type": "function_call", "call_id": "call_..", "name": "summarize_boroughs", "arguments": "{...}", "index": 2},
], tool_calls=[...])
```

- `_text_blocks(content)`: 문자열이나 블록 리스트에서 텍스트 블록만 고른다. 문자열 항목도 텍스트 블록으로 본다.
  `reasoning`·`function_call` 블록은 버린다.
- `message_text(message)`: 최종 답 텍스트. 원래도 블록 리스트를 읽었지만, gpt-5.4 계열이 도구를 부르기 전에 쓰는 짧은 안내
  (`phase="commentary"`)를 답에서 뺀다. commentary밖에 없으면 빈 답보다 나으니 그것이라도 돌려준다.
  이 함수는 `chat_response`(`/chat` 응답·SSE `done.answer`), 오케스트레이터의 전문 에이전트 답, 빠른 경로 답,
  `recent_dialogue`(이전 대화를 문자열 AIMessage로 다시 만듦)가 모두 쓴다.
- `AnswerTokenFilter`(새로 만듦): 스트리밍 조각에서 화면에 보낼 텍스트만 고른다.
  - 도구 호출 조각(`tool_call_chunks`)은 버린다(예전과 같다).
  - langchain-openai는 텍스트 블록을 처음 여는 조각(`response.output_item.added`)에만 `phase`를 붙이고, 그 뒤 delta 조각에는 `index`만 붙인다.
    그래서 commentary로 열린 `(메시지 id, index)`를 기억하고 그 뒤 조각도 버린다. 한 LLM 호출의 조각은 메시지 id가 같다(langchain-core가
    첫 조각의 `resp_...` id를 뒤 조각에도 붙인다). 마지막 조각(`chunk_position="last"`)에서 그 id의 기억을 지운다.
  - 이것이 없으면 "자치구 자료를 찾아볼게요." 같은 안내가 답 앞에 그대로 흘러나간다. 테스트로 확인했다(3장).

### 2-3. `streaming.py`, `orchestrator.py`: 토큰 추출

- `streaming._answer_token(answer_filter, message, metadata)`: agent/orchestrator 노드 조각만 받고 나머지 판단은 `AnswerTokenFilter`에 맡긴다.
  `chat_events` 한 번(질문 하나)에 필터 하나를 쓴다.
- `orchestrator._answer_chunk(answer_filter, ...)`: 빠른 경로에서 전문 에이전트의 답 토큰을 흘릴 때도 같은 필터를 쓴다.
  `run_specialist` 한 번에 필터 하나를 쓴다. 안 쓰게 된 `AIMessageChunk` import는 지웠다.

### 2-4. `usage.py`, `timing.py`: 토큰 사용량

- langchain-openai가 Responses usage(`input_tokens`, `output_tokens_details.reasoning_tokens`, `input_tokens_details.cached_tokens`)를
  Chat Completions 때와 같은 `usage_metadata` 키(`output_token_details.reasoning`, `input_token_details.cache_read`)로 바꿔 주므로
  집계 구조는 그대로 맞는다. 테스트로 확인했다.
- 다만 service_tier가 `flex`/`priority`면 키 앞에 접두어가 붙는다(`flex_reasoning`, `priority_cache_read`). 이것도 세도록
  `usage.token_detail(details, name)`을 만들어 `UsageCollector`와 `timing.usage_of`가 같이 쓴다.
- `model`은 예전처럼 `response_metadata["model_name"]`(OpenAI가 돌려준 스냅샷 이름. 테스트의 `gpt-5.4-mini-2026-03-17`은 지어낸 값)이다.

### 2-5. 도구 호출 메시지 처리 (코드 변경 없음, 확인만)

- `tool_calls[].id`는 Responses의 `call_id`(`call_...`)이고, 그래프가 만드는 `ToolMessage(tool_call_id=...)`는 다음 요청에서
  `{"type": "function_call_output", "call_id": ...}`로 바뀐다. 테스트로 요청 본문을 확인했다.
- 이전 응답의 `reasoning`·`function_call` 블록은 다음 요청 `input`에 그대로 이어서 들어간다(`store` 기본값이라 id 참조).
- `llm_retry.py`: 이 브랜치(`c9fbb7f`)에는 없는 파일이다. 재시도는 `ChatOpenAI(max_retries=2)` 그대로다.

### 2-6. 모델 기본값·문서

| 파일 | 변경 |
|---|---|
| `ai-server/geoagent/config.py` | `openai_model` 기본값 `gpt-5-mini` → `gpt-5.4-mini`, 주석 |
| `ai-server/geoagent/agent_spec.py` | 허용 `reasoning_effort`에 `none`, `xhigh` 추가(gpt-5.1 이후 계열 값). 모델이 받지 않는 값이면 OpenAI가 400을 낸다는 주석 |
| `ai-server/agents/geo-agent/agent.yaml` | 주석 예시 `model: gpt-5.4-mini` |
| `ai-server/geoagent/usage.py` | docstring 예시 모델, Responses usage 설명 |
| `ai-server/README.md` | `OPENAI_MODEL` 기본값 표, agent.yaml 예시 |
| `.env.example` | `OPENAI_MODEL` 주석 |
| `docs/deploy.md` | VM `.env`의 `OPENAI_MODEL` 안내 추가(임시 `gpt-5.1` 지우기) |
| `docs/architecture/system-architecture.md` | 구성도의 OpenAI 상자 `gpt-5.4-mini, Responses API` |
| `docs/geoagent/agent-stream-api.md` | `/health` 예시 모델 |
| `ai-server/tests/test_api.py` | 기본 모델 기대값 |

바꾸지 않은 것:
- `docs/geoagent/day*-work-log.md`: 과거 기록이다.
- `agent-stream-api.md`의 `done.usage` 예시(`gpt-5-mini-2025-08-07`): 10일 차 실제 응답을 옮긴 기록이다.
- 기존 테스트의 `"gpt-5-mini"` 문자열(`test_usage.py`): 아무 이름이어도 되는 값이다.
- **Spring 단가 설정** `application.yml`의 `geoagent.usage.model: gpt-5-mini`와 단가(0.25 / 0.025 / 2.00 USD per 1M), `AgentUsageProperties` 기본값:
  화면에 표시하는 이름과 대략적인 비용 계산이다. 이름만 바꾸면 단가가 틀린 채 남으므로, `gpt-5.4-mini`의 실제 단가를 확인한 뒤 함께 바꿔야 한다(남은 일).

## 3. 테스트 (`ai-server/tests/test_responses_api.py`, 9개)

**실제 `ChatOpenAI`**(langchain-openai 1.8.5)를 서버와 같은 인자(`chat_model_options`)로 만들고, HTTP만 가짜로 바꾼다.
openai SDK 3.x는 `httpx`가 아니라 `httpx2`로 통신해서 respx가 가로채지 못한다. 그래서 `httpx2.MockTransport`를 `http_client`·`http_async_client`로 꽂았다.
주소도 `https://api.openai.test/v1`(가짜)이고 키도 더미라 실제 OpenAI로는 나갈 수 없다. 가짜 서버는 OpenAI와 같은 모양의
Responses SSE 이벤트(`response.created` → `output_item.added` → `output_text.delta`… → `response.completed`(usage))를 돌려준다.
그래서 블록 리스트 변환과 사용량 변환은 langchain 자신의 코드가 한다.

| 테스트 | 확인하는 것 |
|---|---|
| `test_default_model_is_gpt_5_4_mini_on_responses_api` | 기본 모델, `use_responses_api`, `output_version`, `reasoning={"effort":"low"}` |
| `test_model_and_effort_overrides` | `OPENAI_MODEL`/agent.yaml `model`, `OPENAI_REASONING_EFFORT` 대체, effort 없으면 안 보냄 |
| `test_request_payload_uses_reasoning_object_with_function_tools` | 운영 400 조합(함수 도구 + 추론 강도)이 `input`/`reasoning`/Responses 도구 형식으로 만들어짐 |
| `test_stream_answer_usage_and_tool_loop[safety-agent]` | 단일 에이전트: 추론 → commentary → 도구 호출 → 도구 실행 → 추론 → 최종 답. `token`을 이어 붙이면 최종 답과 같고 commentary는 없음. `done.answer`, `done.usage`(입력 2500, 출력 200, 추론 100, 캐시 1024, 호출 2번, 모델 스냅샷 이름), 두 요청 모두 `/v1/responses`·`reasoning.effort=low`, 두 번째 요청에 `function_call`+`function_call_output` |
| `test_stream_answer_usage_and_tool_loop[orchestrator]` | 같은 시나리오를 오케스트레이터 빠른 경로(`_answer_chunk`)로 |
| `test_answer_without_tools_streams_plain_text` | 도구 없이 바로 답 |
| `test_message_text_reads_responses_blocks` | 추론·commentary·function_call 블록 섞인 content → 답 텍스트 |
| `test_answer_token_filter_tracks_commentary_by_index_and_resets` | phase가 없는 뒤 조각도 commentary면 버림, 다음 호출(다른 id)에는 영향 없음 |
| `test_usage_counts_service_tier_prefixed_details` | `flex_`/`priority_` 접두어 usage 키 |

검증: `AnswerTokenFilter`의 commentary 처리를 끈 상태로 돌리면 스트림 테스트 2개가 실패한다. 테스트가 실제로 이 경로를 지키는지 확인한 것이다.

실행: `ai-server`에서 `python -m pytest` → **191 passed**. `ruff check .` → 이번 변경에서 생긴 오류 0개(기준 커밋의 19건은 그대로).

## 4. 배포할 때

- VM `.env`의 `OPENAI_MODEL=gpt-5.1`(임시값)은 **이 변경을 배포한 뒤 지운다**. 비우거나 없으면 기본값 `gpt-5.4-mini`를 쓴다.
  `gpt-5.4-mini`라고 직접 써도 된다. 순서를 지켜야 한다: 예전 이미지(Chat Completions)에서 먼저 `gpt-5.4-mini`로 바꾸면 위 400이 난다.
- `gpt-5.1`을 그대로 두어도 Responses API에서 동작할 것으로 보지만, 실제 키로 확인하지는 않았다.

## 5. 실제 키로 꼭 확인할 것 (남은 위험)

1. **`gpt-5.4-mini` + 함수 도구 + `reasoning.effort=low`가 `/v1/responses`에서 실제로 200인지.** 오프라인으로는 요청 모양만 확인했다.
2. **두 번째 질문(같은 세션)**: 이전 응답의 `reasoning`(`rs_...`)·`msg_...` id를 `input`에 다시 보낸다(store 기본값 = OpenAI 저장).
   조직이 데이터 보존 0(ZDR)이거나 store가 꺼져 있으면 "item not found" 류의 400이 날 수 있다. 그때는
   `store=False` + `include=["reasoning.encrypted_content"]`로 바꿔야 한다.
3. **commentary(phase)가 실제로 오는 모양**: 이번 필터는 langchain-openai 1.8.5가 `output_item.added`의 `phase`를 블록에 옮기는 코드를 보고 만들었다.
   실제 스트림에서 안내 문구가 답 앞에 섞이지 않는지 화면에서 한 번 확인한다.
4. **속도·비용**: `low` 추론의 응답 시간, `done.usage`의 추론·캐시 토큰 값이 0이 아닌지, timing 로그(`reasoning=`)를 본다.
5. **Spring 단가 표시**: `application.yml`의 `geoagent.usage`가 아직 `gpt-5-mini` 이름·단가다. 실제 단가를 확인한 뒤 바꾼다.
