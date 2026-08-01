# 역할별 작업 범위

이 문서는 팀원이 자기 담당 파일과 PR 범위를 빠르게 확인하기 위한 요약입니다. 공식 route/API/DB owner 기준은 [ROUTE_OWNERSHIP.md](ROUTE_OWNERSHIP.md)를 따릅니다.

## 담당자별 범위

| 담당 | 주요 경로 | 책임 |
| --- | --- | --- |
| 1번 | `apps/web/src/features/quote`, `apps/web/src/features/auth`, `apps/api/src/main/java/com/buildgraph/prototype/user`, `apps/api/src/main/java/com/buildgraph/prototype/auth` | 소비자 견적 흐름, 추천 UI, 로그인/회원가입 화면/API |
| 2번 | `apps/api/src/main/java/com/buildgraph/prototype/part`, `apps/api/src/main/java/com/buildgraph/prototype/price`, `apps/web/src/features/parts` | 부품 DB, Tool check, 가격 알림 |
| 3번 | `apps/api/src/main/java/com/buildgraph/prototype/ai`, `apps/api/src/main/java/com/buildgraph/prototype/recommendation`, `apps/web/src/features/admin/pages/*Agent*`, `*Tool*`, `*Rag*` | LLM/RAG 오케스트레이션, AI Chat, 추천 엔진, Tool 근거와 관리자 검토 화면 |
| 4번 | `apps/pc-agent`, `apps/api/src/main/java/com/buildgraph/prototype/support`, `apps/web/src/features/support` | PC Agent API·진단·로그, 사용자 지원·AS 티켓 |
| 5번 | `infra`, `.github/workflows`, `tools`, `apps/api/src/main/java/com/buildgraph/prototype/admin`, `apps/api/src/main/java/com/buildgraph/prototype/common`, `apps/web/src/components`, `apps/web/src/features/admin/pages/AdminDashboardPage.tsx` | 인프라, 인증 공통 연동, 관리자 shell, CI |

## 첫 PR 목표

| 담당 | 첫 PR에서 할 일 | 같이 확인할 것 |
| --- | --- | --- |
| 1번 | 로그인/회원가입 form state와 Auth/User API 연결, 요구사항 입력과 추천 API 연결 | `quoteApi.ts`, `authApi.ts`, Auth/User controller test, route smoke test |
| 2번 | 부품/가격 DTO/service skeleton, Tool별 입력 구조 초안 | `partsApi.ts`, `docs/API_CONTRACT.md`, `docs/openapi.yaml` |
| 3번 | Agent 상태 전이 skeleton, RAG 근거 조회 경계 | 관리자 Agent/RAG/Tool 화면, `docs/API_CONTRACT.md`, `docs/DB_SCHEMA.md` |
| 4번 | JSONL export와 AS 업로드/티켓 생성 흐름 연결 | `supportApi.ts`, log/ticket controller |
| 5번 | admin shell/auth common guard 위치 정리, CI/Docker 유지 | GitHub Actions, `/api/health`, Docker Compose |

## 프론트엔드 소유권

| 경로 | 담당 | 규칙 |
| --- | --- | --- |
| `apps/web/src/features/quote/pages` | 1번 | 홈, 요구사항 입력, 추천 결과, 부품 변경, 내 견적 |
| `apps/web/src/features/quote/components` | 1번 | 견적 카드 등 quote 전용 컴포넌트 |
| `apps/web/src/features/auth` | 1번, 5번 | 1번은 화면 state와 Auth API 연동, 5번은 token helper와 admin guard 연동 정책 |
| `apps/web/src/features/parts` | 2번 | 셀프 견적, 부품 표, Tool check |
| `apps/web/src/features/support` | 4번 | AS 접수, 티켓 상세, 로그 업로드 정책 |
| `apps/web/src/components` | 5번 | 공통 layout/display/feedback만 배치 |

## 관리자 화면 소유권

`apps/web/src/features/admin`은 여러 담당자가 같이 사용하므로 아래 기준을 따릅니다.

| 파일 | 담당 | 책임 |
| --- | --- | --- |
| `AdminDashboardPage.tsx` | 5번 | 관리자 첫 화면, 운영 요약 |
| `AdminPartsPage.tsx` | 2번 | 부품 DB, 가격 데이터 기준 |
| `AdminPriceJobsPage.tsx` | 2번 | 가격 수집 Job 상태, 실행 정책, 실패 이력 |
| `AgentSessionAdminPage.tsx` | 3번 | Agent 세션 상태와 근거 |
| `ToolInvocationAdminPage.tsx` | 3번 | Tool 호출 상세 |
| `RagEvidenceAdminPage.tsx` | 3번 | RAG 근거 상세 |
| `AdminTicketsPage.tsx` | 4번 | AS 티켓 목록 |
| `AdminTicketDetailPage.tsx` | 4번 | AS 티켓 상세, 로그 정책, 원인 후보 |
| `AdminLoadTestsPage.tsx` | 5번 | k6 smoke/부하 테스트 계획과 리포트 상태 |
| `AdminShell` | 5번 | 관리자 layout과 navigation |

## 시드와 Mock 데이터

| 데이터 | 위치 | 규칙 |
| --- | --- | --- |
| 팀 공통 DB seed | `apps/api/src/main/resources/db/migration/V7__admin_audit_seed.sql` | 화면/API 연결 기준 데이터는 Flyway로 관리합니다. |
| 백엔드 임시 seed | 담당 domain의 `*Seed.java` | DB 연결 전 임시 응답이나 단위 테스트용으로만 사용합니다. domain 데이터는 `common/MockData.java`에 넣지 않습니다. |
| 프론트 mock | 담당 feature의 `mocks` 디렉터리 | `src/data/prototypeData.ts`는 호환용 barrel로만 유지합니다. |
| 공통 유틸 | `common/MockData.java` | `map()`, `now()` 같은 작은 helper만 유지합니다. |

## API 계약 규칙

- API 요청/응답 구조를 바꾸면 [API_CONTRACT.md](API_CONTRACT.md)와 [openapi.yaml](openapi.yaml)을 같은 PR에서 수정합니다.
- DB table/column/enum/status를 바꾸면 [DB_SCHEMA.md](DB_SCHEMA.md)을 같은 PR에서 수정합니다.
- route/API/file owner를 바꾸면 [ROUTE_OWNERSHIP.md](ROUTE_OWNERSHIP.md)를 같은 PR에서 수정합니다.
- 기능 API 호출은 page component에서 `api()`를 직접 호출하지 말고 담당 `*Api.ts`에 추가합니다.
- 오류 응답 세부 정책은 각 domain DTO/service가 구체화될 때 함께 확정합니다.
- 성공 요청 body, 인증 필요 여부, 핵심 response 필드명처럼 담당자 간 해석이 갈릴 수 있는 계약은 먼저 맞춥니다.
- 현재 Tool API는 `POST /api/tools/compatibility/check`, `power/check`, `size/check`, `performance/check`, `price/check`의 5개 개별 경로를 사용합니다.

## CI 책임

| 검사 | 담당 | 목적 |
| --- | --- | --- |
| `npm run build`, `npm run test` | 전체, 5번 유지 | 프론트 build와 17개 route smoke |
| `python tools/validate_openapi.py` | API 담당, 5번 유지 | OpenAPI YAML과 핵심 requestBody 확인 |
| `./gradlew bootJar --no-daemon` | 백엔드 담당, 5번 유지 | API compile/package 확인 |
| `docker compose config` | 5번 | Compose 구조 확인 |
| `/api/health` runtime smoke | 5번 | API jar 실행, DB 연결, health 응답 확인 |

CI는 배포, 브랜치 보호 설정, 300명/1000명 부하 테스트 완성본을 담당하지 않습니다. 해당 항목은 Sprint 중 별도 작업으로 확장합니다.
