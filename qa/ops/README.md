# 운영 확인 (절차서와 점검표)

스크립트가 아니라 **사람이 따라 하는 문서**다. 2026-12-09에 작성만 했고 VM에는 접속하지 않았다.

| 파일 | 내용 | 서비스 영향 |
| --- | --- | --- |
| [`vm-runbook.md`](vm-runbook.md) 1부 | 운영 VM 확인 C-14~C-20: 명령, 기대 결과, 결과 칸 | C-20만 빼고 읽기만 한다 |
| [`vm-runbook.md`](vm-runbook.md) 2부 | 복구 테스트 R-1~R-8: AI 서버 중지, 재시작 뒤 데이터, 답변 도중 종료, 토큰 불일치, 롤백 | **잠깐 멈춘다** (R-4·R-7은 전체) |
| [`compatibility-checklist.md`](compatibility-checklist.md) | 브라우저 6종 × 시나리오 8개, 화면 크기 7종, 모바일 실기기 | AI 질문 몇 개 |
| [`manual-scenarios.md`](manual-scenarios.md) | 맛집 위치 판정(S-1·S-3·S-4), 인수(A-1·A-2), 사용성(U-1·U-2) | QA 맛집 몇 개를 만들었다 지운다 |

## 순서

1. `vm-runbook.md` 0번(이미지 태그 고정) → 1부 C-14~C-19. 10~15분, 서비스 영향 없음.
2. `qa/e2e`, `qa/security`, `qa/ai-eval`, `qa/load` (각 폴더 README).
3. `compatibility-checklist.md`, `manual-scenarios.md`.
4. `vm-runbook.md` 2부. **맨 마지막에, 오너가 정한 시간대에.** R-1 → R-5 → R-6 → R-3 → R-2 → R-7 → R-4 순서를 권한다(가벼운 것부터, 전체가 멈추는 것을 뒤로).

## 가장 조심할 것

VM에서 `docker compose up -d`를 그냥 치면 이미지 태그가 `latest`로 풀려 **다른 버전으로 바뀔 수 있다**(자동 배포는 커밋 SHA 태그를 그 명령에서만 넣는다). `vm-runbook.md` 0-2대로 지금 태그를 먼저 고정한다.
