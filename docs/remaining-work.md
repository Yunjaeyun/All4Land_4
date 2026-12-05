# 남은 작업 정리

- 작성: 2026-12-04
- 브랜치: `jaewon3640/geoagent-day1` (fork `jaewon3640/All4Land_4`, 마지막 push 커밋 `8c1fc66` — GeoAgent 7일 차)
- 기준: GeoAgent 1~7일 차 완료, 맛집·봇 테스트 보고서 완료(`docs/testing/`)

```
  지금까지                                  남은 것
  ─────────────────────────────            ──────────────────────────────────────────
  GeoAgent 1~7일 차   ✅ (push됨)
  맛집·봇 테스트 보고서 ✅ (미커밋)  ──▶  ① 결함 6개 수정          ✅ 완료 (미커밋)
                                           ② 테스트·보고서·수정 커밋·push   ⏳ 오너 결정
                                           ③ 마지막 일차: 서버 실행 확인     ⏳ 서버 환경 필요
                                           ④ 기타 (키 교체, 테스트 보강, PR) ⏳ 선택
```

---

## ① 테스트에서 찾은 결함 6개 수정 — ✅ 완료 (미커밋)

오너 결정(2026-12-04)으로 모두 수정했다. 서버 없이 코드 수정 + 테스트로만 확인했고, 커밋은 하지 않았다. 자세한 것은 `docs/testing/defect-fix-log.md`.

- 결과: 꺼 두었던 재현 테스트 6개를 켜서 통과, 전체 **381개 실행, 실패 0** (Spring 163(DB 필요 3개 건너뜀) · pytest 150 · JS 68)
- 제안과 다르게 한 점: 화면이 지도 클릭 좌표를 반올림 없이(소수 14~22자리) 보내므로, 위도·경도 소수 상한을 8이 아니라 **30자리**로 했다. 그래도 `1E-999999999` 같은 값은 막힌다.
- 서버 켤 때 확인할 것: 실제 지도 클릭으로 맛집 등록, 이모지가 든 대화 제목 (③에 포함)

| ID | 심각도 | 기능 | 내용 | 고치는 방향 |
| --- | --- | --- | --- | --- |
| R-2 | 중간 | 맛집 | 좌표·평점에 `1E-999999999` → 500 / CPU 소모 | 소수 자릿수 제한(`@Digits`) |
| B-3 | 중간 | 봇 화면 | 마크다운 제목 정규식 ReDoS → 탭 멈춤 | 정규식 대신 직접 잘라내기 |
| B-1 | 낮음 | 봇 AI 서버 | `lsoaCode` 경로 조작으로 다른 API 호출 | LSOA 코드 형식 검사 + 경로 인코딩 |
| B-2 | 낮음 | 봇 AI 서버 | 위임 작업 1000자 제한 미검사 | 위임 시 길이 검사 |
| R-1 | 낮음 | 맛집 | 보이지 않는 글자만 있는 이름 저장 | 보이는 글자 1개 이상 검사 |
| B-4 | 낮음 | 봇 Spring | 대화 제목·기록에서 이모지 반쪽 | 코드 포인트 기준 자르기 |

완료 기준: 꺼 둔 재현 테스트를 다시 켜서 통과, 전체 테스트 실패 0.

## ② 커밋·push — ⏳ 오너 결정 필요

아직 커밋하지 않은 것:

| 묶음 | 파일 |
| --- | --- |
| 테스트 | `RestaurantServiceCreateAndFindTests`, `RestaurantCreateRequestValidationTests`, `RestaurantApiIntegrationTests`, `AgentLsoaRepositorySqlTests`, `AgentChatReportTests`, `ai-server/tests/test_report_security.py`, `test_report_perf.py`, `src/test/js/restaurant-xss.test.cjs`, `agent-chat-report.test.cjs` |
| 문서 | `docs/testing/test-report.md`, `docs/testing/test-summary.md`, `docs/remaining-work.md`(이 문서) |
| 결함 수정 | `RestaurantCreateRequest.java`, `GlobalExceptionHandler.java`, `AgentChatTurn.java`, `markdown.js`, `ai-server/geoagent/tools.py`, `spatial_client.py`, `orchestrator.py`, `docs/testing/defect-fix-log.md` |

규칙: 커밋은 오너가 요청할 때, push는 fork(`jaewon3640/All4Land_4`)에만.

## ③ 마지막 일차: 서버를 켜서 하는 확인 — ⏳ 서버 환경 필요

오너 결정으로 서버·Docker 실행 확인은 맨 마지막에 몰아서 한다. **회사 PC는 성능이 낮아(작업 중 꺼진 적 있음) 이 PC에서는 하지 않는다.** 성능 좋은 PC 또는 GCP VM에서 진행.

| 체크리스트 | 위치 | 개수 |
| --- | --- | --- |
| GeoAgent 서버 확인 (실행·연동·배포) | `docs/geoagent/day7-work-log.md` "마지막 일차 서버 확인 체크리스트" | 20 |
| 서버가 필요한 테스트 케이스 (스모크·시스템·인수·보안·성능·부하·호환성·사용성·복구) | `docs/testing/test-report.md` 7장 | 26 |

준비할 것:
- `ai-server/.env`에 OpenAI 키, Spring·AI 서버에 같은 `GEOAGENT_INTERNAL_TOKEN`
- 운영 VM(e2-micro, RAM 1GB)은 메모리가 빠듯함 → 스왑 2GB 추가 또는 e2-small로 잠시 상향(VM을 멈추면 외부 IP가 바뀌어 `VM_HOST` 시크릿 갱신 필요). 자세한 것은 `docs/deploy.md`
- VM `.env`에 `OPENAI_API_KEY`가 있어야 배포 후 AI 서버가 동작

순서(권장): 스모크 → 시스템 → 인수 → 보안 → 성능·부하 → 호환성·사용성 → 복구

## ④ 기타 — ⏳ 선택

| 항목 | 설명 | 권장 |
| --- | --- | --- |
| OpenAI API 키 교체 | 대화창에 키를 붙여 넣은 적이 있음. 지금은 `ai-server/.env`(git 제외)에만 저장 | 새 키 발급 후 교체 권장 |
| 기존 기능 테스트 보강 | 로그인·회원가입·즐겨찾기 등은 테스트가 거의 없음 (맛집은 이번에 보강) | 필요 시 |
| 코드 리뷰 참고 사항 8건 | 맛집 목록 페이지 나눔 없음, 맛집 등록 횟수 제한 없음, 도구 오류에 내부 주소 노출 가능 등 (`docs/testing/test-report.md` 3-2) | 결함은 아니지만 검토 |
| 원본 저장소 PR | GeoAgent 브랜치는 fork에만 있음. 원본(Yunjaeyun/All4Land_4)으로 PR은 아직 안 함 | 마지막 일차 확인 뒤 결정 |
| CI 확인 | 테스트 → 이미지 빌드(Spring·ai-server) 워크플로는 작성만 했고, main push 때만 실행돼 아직 실제로 돌지 않음 | 병합 시점에 확인 |
