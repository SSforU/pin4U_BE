# pin4U_BE
멋쟁이사자처럼 해커톤 pin4U 백엔드 레포지토리입니다

## 추천이 한 번만 저장됐는지 확인하기

**같은 사람이 저장 버튼을 두 번 눌렀다면 첫 요청은 `saved`, 다음 요청은 `conflicts`로 응답합니다.** 두 응답 모두 HTTP 200일 수 있습니다. 이번 변경에서는 응답 내용과 PostgreSQL에 남은 추천 노트, 화면에 표시할 집계 수를 함께 검사합니다.

> 검토 기준은 `main`의 `72157ec`입니다. 추천 등록과 장소 요약은 서로 다른 경로입니다. 아래 실험은 로컬 서버와 임시 DB, 모의 AI 서버에서 수행했습니다.

[공통 보안 점검](#공통-보안-점검) · [주요 변경](#main에서-달라진-점) · [추천 규칙](#추천을-저장하는-순서) · [요약 상태와 복구](#요약이-실행되는-시점) · [홈과 검색](#홈과-검색에서-줄인-반복-작업) · [재현 방법](#로컬에서-검증하기) · [병합 전 검토](#병합-전-확인할-사항)

### 요청은 어디까지 공개되나요?

**내 지도 목록**과 **친구에게 보낸 공유 링크**는 접근 조건이 다릅니다. 로그인한 사용자가 목록을 열면 그 사용자가 만든 요청만 조회합니다. 공유받은 사람은 기존처럼 링크의 지도 상세를 볼 수 있습니다. 삭제는 요청을 만든 사람만 할 수 있습니다.

```mermaid
flowchart TD
    A["브라우저 요청"] --> B["출처와 본문 크기 확인"]
    B --> C{"어떤 기능인가요?"}
    C -->|"공유 링크"| D["요청 상세 조회"]
    C -->|"목록, 프로필, 추천, 생성, 삭제"| E{"서명한 쿠키가 유효한가요?"}
    E -->|"아니요"| F["401 로그인 필요"]
    E -->|"예"| G["로그인한 사용자 ID 확정"]
    G --> H["목록은 내 요청만 조회"]
    G --> I["삭제할 때 소유자 확인"]
    G --> J["추천 항목 검증과 중복 확인"]
    J --> K[("PostgreSQL에 노트와 집계 저장")]
    G --> L["요청 생성과 요약 작업 등록"]
    L --> M["커밋 후 요약할 장소 확인"]
    M -->|"대상 있음"| N["외부 호출과 결과 검증"]
    M -->|"대상 없음"| O["SKIPPED"]
```

### 공통 보안 점검

| 점검할 질문 | 적용한 기준 | 검토할 코드 |
| --- | --- | --- |
| 누가 접근하나요? | `GET /api/requests`는 로그인한 사람의 요청만 보여 줍니다. 예전 프로필 주소 `/api/user`와 `/api/user/1`도 쿠키의 사용자만 반환합니다. | [사용자 식별](src/main/java/io/github/ssforu/pin4u/common/resolver/LoginUserArgumentResolver.java), [요청 목록과 삭제](src/main/java/io/github/ssforu/pin4u/features/requests/api/RequestController.java) |
| 어떤 입력까지 처리하나요? | JSON 본문은 256 KiB까지 읽습니다. 크기 헤더가 없어도 같은 한도를 적용합니다. 추천은 한 번에 50개, 장소 ID는 100자, 요청 메모는 500자, 검색어는 100자까지 받습니다. | [본문 크기 확인](src/main/java/io/github/ssforu/pin4u/common/config/RequestBodyLimit.java), [추천 등록](src/main/java/io/github/ssforu/pin4u/features/recommendations/api/RecommendationController.java) |
| 비밀과 기록은 어떻게 관리하나요? | 공용 기본 서명 키를 제거했습니다. 외부 검색어, 외부 응답 원문, DB 예외 내용을 해당 오류 응답에 싣지 않고 진단에는 상태나 예외 종류를 사용합니다. | [서명 검증](src/main/java/io/github/ssforu/pin4u/common/auth/AuthTokenProvider.java), [오류 처리](src/main/java/io/github/ssforu/pin4u/common/exception/GlobalExceptionHandler.java) |
| 오류와 응답은 어떻게 처리하나요? | 잘못된 JSON은 400, 큰 본문은 413입니다. API 응답에 `no-store`, `nosniff`, `no-referrer`를 설정해 저장, 형식 추측, 이전 주소 전달을 제한합니다. 쿠키를 허용하는 브라우저 출처는 전체 주소로 등록합니다. | [응답 필터](src/main/java/io/github/ssforu/pin4u/common/config/ApiResponseFilter.java), [브라우저 출처](src/main/java/io/github/ssforu/pin4u/common/config/WebConfig.java) |
| 어디까지 자동 검증했나요? | 서로 다른 테스트 계정, 공개 링크, 입력 한도, 외부 오류 대역을 검사했습니다. 브라우저의 출처 검사만으로 인증을 대신할 수 없습니다. 운영 프록시, 실제 소셜 로그인과 쿠키 전달은 별도 확인 대상입니다. | [API 경계 테스트](src/test/java/io/github/ssforu/pin4u/features/ApiBoundaryTest.java) |

#### 설정과 호환성

- 서버를 직접 실행할 때는 `AUTH_HMAC_SECRET`에 32자 이상의 무작위 키를 주입하세요. 기존 서명 키가 바뀌면 이전 로그인 쿠키는 사용할 수 없습니다. 자동 테스트와 아래 k6 스크립트는 자체 키를 사용합니다.
- `APP_CORS_ALLOWED_ORIGINS`는 쉼표로 구분한 정확한 웹 주소 목록입니다. 설정하면 기본 목록을 대체합니다. 프리뷰 사이트도 필요한 주소만 추가하세요. 별표를 포함한 설정은 시작할 때 거부합니다.
- `/api/me`와 `/api/auth/me`는 비로그인 시 기존처럼 204를 반환합니다. 목록과 예전 프로필 주소의 비로그인 요청은 401이므로 프론트엔드의 로그인 안내를 확인하세요.
- [CI](.github/workflows/ci.yml)는 저장소 읽기 권한만 사용하며 체크아웃한 자격 증명을 남기지 않습니다. 기존 Gradle 9.0.0 래퍼의 JAR을 [공식 체크섬](https://gradle.org/release-checksums/)과 대조하고 [새 배포 파일 다운로드에 사용할 SHA-256](gradle/wrapper/gradle-wrapper.properties)을 고정했습니다. `.gitignore`는 로컬 키 파일 실수를 줄이는 장치이며 이미 추적되는 파일에는 적용되지 않습니다.

#### 보안 테스트에서 확인할 결과

```bash
./gradlew integrationTest --tests '*ApiBoundaryTest'
```

1. 로그인 전에는 목록이 401이고, 요청을 만들지 않은 두 번째 계정의 목록은 빈 배열입니다. 같은 계정으로 다른 사람의 요청을 삭제하면 403입니다. 공개 링크의 상세 조회는 200입니다.
2. 추천 51개를 보내면 400, 본문 262,145바이트는 413, 잘못된 JSON은 400입니다. 세 경우 모두 해당 요청의 집계 행은 0개입니다.
3. 등록된 주소에서는 본인 프로필이 200으로 응답합니다. 등록하지 않은 테스트 주소에는 403을 반환합니다. 외부 서비스의 503 응답에서는 내부 문구가 사라지고 오류 코드 `UPSTREAM_ERROR`만 분류에 사용됩니다.

JDK 17에서 기존 테스트를 포함해 단위 테스트 28건과 PostgreSQL 통합 테스트 32건이 통과했습니다. 처음 실행할 때는 의존성 다운로드와 Docker 준비 시간이 더 필요할 수 있습니다.

### main에서 달라진 점

| 검토 대상 | 기존 main | 이 브랜치 |
| --- | --- | --- |
| 첫 추천이 동시에 도착한 경우 | 집계 행을 조회한 뒤 생성하고 중복 예외가 나면 같은 트랜잭션에서 재조회 | PostgreSQL의 `ON CONFLICT DO NOTHING`으로 최초 행을 마련한 뒤 잠금 획득 |
| 같은 게스트가 재시도한 경우 | 중복 조회와 집계 증가 사이에 다른 쓰기가 들어올 수 있음 | 장소별 잠금을 보유한 동안 중복 검사, 노트 저장, 집계 증가를 처리 |
| 응답에 담는 추천 수 | 직접 SQL로 증가한 후 JPA에서 다시 조회 | 잠근 객체의 변경된 수를 그대로 응답에 반영 |
| 검증과 오류 처리 | 잘못된 UUID가 축약형으로 해석될 수 있고 저장 오류에 DB 예외 문구 포함 | 정규 UUID 형식 확인, 잘못된 항목은 따로 반환, 저장 실패는 고정 오류 문구로 응답 |
| 요약 작업 | 요청 저장 후 작업 행을 생성하고, 요약 결과가 비어도 정상 종료로 처리 | 요청과 작업을 함께 등록하고 생성 성공, 실패, 실행할 대상 없음 구분 |
| 외부 호출 | 같은 객체 안에서 호출하고 예외를 빈 결과로 바꿔 재시도 적용을 확인하기 어려움 | 별도 Spring 빈에서 호출하고 예외가 재시도와 회로 차단기를 거친 뒤 처리 |
| 부하 검증 | 임의 위치, 잘못된 게스트 ID와 태그로 요청하고 HTTP 상태만 확인 | 역과 같은 좌표, 실제 허용 태그와 UUID를 사용하고 결과별 건수와 DB를 대조 |

### 추천을 저장하는 순서

`POST /api/requests/{slug}/recommendations`에는 서명된 `uid` 쿠키가 필요합니다. `guest_id`는 클라이언트가 보내는 추천 중복 판별 값입니다. 사용자를 인증하는 수단은 쿠키이며, 게스트 ID를 바꾸면 다른 추천으로 처리되는 기존 정책은 유지합니다.

1. 요청과 역을 확인하고, 포함된 장소를 한 번에 조회합니다. 입력 오류는 `invalid`, 알 수 없는 장소는 `not_found`, 허용 반경 밖은 `out_of_radius`에 모읍니다.
2. 유효한 장소 ID를 오름차순으로 잠급니다. 두 요청이 각각 A → B, B → A 순서여도 같은 순서로 잠금을 잡아 서로 기다리는 상황을 줄입니다.
3. 같은 요청, 장소, 게스트 조합의 노트가 있으면 `conflicts`만 늘립니다. 새 노트라면 저장하고 집계 수를 1 올립니다. 각 결과 목록은 입력 순서를 따릅니다.
4. 항목 검증 오류가 있어도 정상 항목은 저장합니다. 저장 도중 예외가 발생하면 한 번에 제출한 변경 전체를 되돌립니다.

예를 들어 처음 등록하는 한 장소에 같은 게스트의 추천 두 개와 잘못된 UUID 한 개를 한 번에 보내면 응답의 `data.totals`는 다음과 같습니다.

```json
{ "saved": 1, "conflicts": 1, "out_of_radius": 0, "not_found": 0, "invalid": 1 }
```

관련 코드는 [추천 서비스](src/main/java/io/github/ssforu/pin4u/features/recommendations/application/RecommendationServiceImpl.java)와 [장소별 집계 저장소](src/main/java/io/github/ssforu/pin4u/features/requests/infra/RequestPlaceAggregateRepository.java)에 있습니다.

### 요약이 실행되는 시점

| 진입점 | 동작 |
| --- | --- |
| `POST /api/requests` | 요청 생성 이벤트를 발행합니다. 생성 직후 대상 장소가 없으면 외부 호출 없이 `SKIPPED`로 끝납니다. |
| 내부 서비스 `createRequestWithNotes` | 요청과 장소를 함께 등록합니다. 저장된 요약이 없는 장소만 조회해 외부 호출을 시도합니다. |
| `POST /api/requests/{slug}/recommendations` | 추천을 저장합니다. 요약 작업을 추가하거나 다시 실행하지 않습니다. |

[요청 이벤트 처리기](src/main/java/io/github/ssforu/pin4u/features/requests/event/RequestEventListener.java)는 요청 저장이 확정되기 전에 작업을 등록합니다. 요청을 취소하면 작업도 함께 사라집니다. 저장이 확정된 후 [작업 실행기](src/main/java/io/github/ssforu/pin4u/features/requests/application/AiSummaryWorker.java)가 `PENDING` 한 건을 `RUNNING`으로 변경한 경우에만 진행합니다.

- `GET /api/requests/{slug}/summary-status`로 상태를 확인합니다. 기록이 없으면 `NOT_STARTED`, 대상이 없거나 AI가 비활성이면 `SKIPPED`, 모두 저장하면 `SUCCEEDED`, 일부라도 실패하면 `FAILED`입니다.
- [외부 호출 코드](src/main/java/io/github/ssforu/pin4u/features/requests/application/SummaryClient.java)는 DB 트랜잭션 밖에서 실행됩니다. 연결 오류와 HTTP 5xx만 1초 후 한 번 더 요청합니다. HTTP 400, 잘못된 출력, 차단된 회로는 즉시 실패로 처리합니다.
- JSON 안의 `summary_text`가 비어 있거나 60자를 넘거나 제어 문자를 포함하면 저장하지 않습니다. 형식 검증만으로 문장의 사실성까지 판단할 수는 없습니다.
- 작업의 `attempts`는 실행을 시작한 횟수입니다. 한 작업에서 503 후 재시도에 성공하면 HTTP 호출은 두 번이고 작업 시도는 한 번입니다. 작업 오류 칸에는 고정된 원인 코드만 남깁니다.

**수동 복구**가 필요한 경우 대상과 재호출 비용을 확인한 뒤 AI가 활성화된 검증 환경에서 `APP_AI_RECOVERY_SLUG`에 한 요청의 slug만 지정하고 앱을 시작합니다. 기본값은 비어 있습니다. 한 번 실행한 뒤 설정을 해제하세요. `PENDING`, `FAILED`, 30분 이상 멈춘 `RUNNING`만 대상이고 최초 실행을 포함해 세 번까지 허용합니다. 성공한 장소는 건너뛰고 이전 작업이 늦게 끝나도 새 상태를 덮어쓸 수 없습니다. 실제 AI 키 없이 아래 통합 테스트로 복구 흐름을 확인할 수 있습니다.

#### 복구가 시작된 뒤 먼저 끝난 작업의 결과는 어떻게 되나요?

예를 들어 두 번째 요약 작업이 오래 걸려 세 번째 작업이 같은 요청을 이어받았다고 가정합니다. 두 번째 호출이 먼저 돌아와도 지금 요약할 권한은 세 번째 작업에 있습니다. 이전에는 마지막에 **작업 상태**를 바꿀 때만 시도 번호를 확인했습니다. 장소마다 첫 본문을 보존하는 구조라서, 두 번째 작업이 먼저 쓴 본문이 그대로 남을 수 있었습니다.

```mermaid
sequenceDiagram
    participant Old as 이전 작업 2
    participant DB as PostgreSQL
    participant New as 복구 작업 3
    New->>DB: 30분 이상 멈춘 요청 인수
    Old->>DB: 실행 2로 요약 저장 시도
    DB-->>Old: 현재 실행 번호 불일치로 저장 거절
    New->>DB: 실행 3 확인과 장소 요약 저장
    DB-->>New: 본문 한 건 확정
```

[작업 실행기](src/main/java/io/github/ssforu/pin4u/features/requests/application/AiSummaryWorker.java)가 인수한 번호를 [저장 단계](src/main/java/io/github/ssforu/pin4u/features/requests/application/AiSummaryTxHelper.java)까지 전달합니다. 저장할 때 요청, 실행 번호와 `RUNNING` 상태가 일치하는 작업 행만 잠급니다. 이 짧은 트랜잭션에서 장소 요약을 쓰므로 확인과 저장 사이에 다른 작업이 인수할 수 없습니다. 이전 실행이 저장을 거절당하면 남은 장소 호출도 그만둡니다.

| PostgreSQL에서 두 작업의 반환 순서 제어 | 이전 코드 | 변경 후 |
| --- | --- | --- |
| 이전 실행의 응답이 먼저 도착 | 복구 중 이전 본문 1건 저장 | 이전 본문 0건, 이후 현재 본문 1건 |
| 현재 실행의 응답이 먼저 도착 | 현재 본문 1건 | 현재 본문 1건 유지 |

[두 순서의 재현 검사](src/test/java/io/github/ssforu/pin4u/features/requests/SummaryPipelineTest.java)는 첫 실행을 실패시킨 뒤 두 번째 실행의 시각을 31분 전으로 조정합니다. 두 작업이 모두 외부 응답을 기다리는 시점에서 반환 순서를 바꿉니다. 변경 전 두 경우 중 한 경우가 실패했고 변경 후 두 경우 모두 저장된 문구와 작업 상태를 확인했습니다. JDK 17에서 단위 28건, PostgreSQL 통합 34건이 통과했습니다.

```bash
./gradlew integrationTest --tests '*SummaryPipelineTest.onlyCurrentAttemptMaySaveTheSummary'
```

저장할 장소마다 작업 행을 읽고 잠그는 비용이 생깁니다. 외부 응답을 기다릴 때는 잠금을 잡지 않습니다. 이미 요청한 외부 호출의 비용은 남고, 서로 다른 요청이 같은 장소를 요약하면 기존처럼 먼저 저장된 문구를 유지합니다.

### 홈과 검색에서 줄인 반복 작업

추천 저장과 별도로 홈, 그룹 지도, 역 검색, 카카오 장소 검색을 확인했습니다. 아래 수치는 동일한 PostgreSQL 테스트 데이터로 비교한 결과입니다. SQL을 준비한 횟수는 Hibernate 통계로 세었고, 응답 시간은 비교하지 않았습니다.

| 경로 | 재현한 동작 | 변경 후 검증 |
| --- | --- | --- |
| 개인 지도 20개, 모두 다른 역 | 홈에서 역마다 다시 조회해 SQL 24개 준비 | 역 코드를 모아 한 번에 읽어 총 5개 준비. 서로 다른 역 이름 20개 반환 |
| 그룹 대표 지도 | 요청 전체를 읽어 첫 항목만 사용 | 생성 시각과 ID 순으로 첫 요청 1개만 조회. 요청 20개 중 엔티티 1개 로드 |
| 같은 검색어로 역 1개 → 50개 → 2개 요청 | 첫 결과가 캐시돼 다음 50개 요청에도 1개 반환 | 후보 50개를 캐시하고 응답 때마다 자름. SQL 1개로 1개, 50개, 2개 반환. 캐시가 있어도 잘못된 한도 거절 |
| 장소 검색과 자동 추천 | 외부 검색 중에도 DB 트랜잭션이 열린 상태 | 모의 검색과 키워드 추출 시 트랜잭션이 비활성인지 검사. 장소 저장에만 별도 트랜잭션 사용 |
| 검색 결과 저장 | 외부 장소 ID별로 기존 정보 조회 후 저장 | 한 묶음 안의 중복 ID를 정리하고 JDBC 배치로 삽입 또는 갱신. 기존 장소의 내부 ID 유지 |

그룹의 첫 요청은 생성 시각이 가장 빠른 요청이며 동률이면 작은 ID를 선택합니다. 이전에는 정렬 기준이 없어 일부 그룹에서 대표 메모가 달라질 수 있습니다. 장소 저장은 개별 사전 조회를 제거했으며 DB 드라이버의 실제 네트워크 왕복 횟수는 별도로 측정하지 않았습니다.

[홈과 그룹 조회 테스트](src/test/java/io/github/ssforu/pin4u/features/home/HomeServiceQueryCountTest.java) · [역 캐시 테스트](src/test/java/io/github/ssforu/pin4u/features/stations/StationCacheLimitTest.java) · [장소 검색 테스트](src/test/java/io/github/ssforu/pin4u/features/places/PlaceSearchTransactionTest.java)

```bash
./gradlew integrationTest --tests '*HomeServiceQueryCountTest' --tests '*StationCacheLimitTest' --tests '*PlaceSearchTransactionTest'
```

### 로컬에서 검증하기

JDK 17과 Docker가 필요합니다. 통합 테스트는 Docker API 1.44를 기본값으로 사용하며 다른 버전이 필요하면 `DOCKER_API_VERSION`으로 지정합니다. 먼저 저장소 루트에서 CI와 같은 검사를 실행합니다.

```bash
./gradlew spotlessCheck build integrationTest jacocoTestReport
```

두 경로만 빠르게 확인하려면 아래 명령을 사용합니다. 테스트용 PostgreSQL은 Testcontainers가 준비하고, 외부 AI 요청은 별도의 로컬 모의 서버에서 받습니다.

```bash
./gradlew integrationTest --tests '*RecommendationIntegrityTest' --tests '*SummaryPipelineTest'
```

| 테스트 | 확인할 결과 |
| --- | --- |
| [추천 API](src/test/java/io/github/ssforu/pin4u/features/recommendations/RecommendationIntegrityTest.java) | 같은 게스트 8건 중 저장 1건과 중복 7건, 역순 묶음에서 두 장소 각각 8건, 인증 오류, 항목별 거절, 저장 실패 시 전체 롤백 |
| [요약 처리](src/test/java/io/github/ssforu/pin4u/features/requests/SummaryPipelineTest.java) | 공개 요청 생성 시 대상 없음, 503 후 성공, 400 후 누락분만 복구, 출력 검증, 회로 차단, 롤백, 오래된 작업 복구와 시도 상한 |

#### 실제 HTTP와 PostgreSQL 대조

k6와 OpenSSL을 추가로 준비하고 아래 명령을 실행합니다. [검증 스크립트](scripts/check-recommendations.sh)는 매번 새 PostgreSQL 컨테이너와 로컬 전용 서버를 띄웁니다. 매 실행마다 임시 인증 키를 만들고 AI와 카카오 연결을 끕니다. 종료 시 테스트 앱과 컨테이너를 정리합니다.

```bash
./scripts/check-recommendations.sh
```

| 로컬 실행 결과 | HTTP 요청 | 저장 / 중복 / 입력 오류 | DB 집계 / 노트 / 고유 게스트 / 요약 작업 |
| --- | ---: | --- | --- |
| [동시 등록과 재전송](k6/theme3-concurrency.js) | 150 | 50 / 50 / 50 | 50 / 50 / 50 / 0 |
| [지속 등록](k6/theme2-async.js) | 150 | 150 / 0 / 0 | 150 / 150 / 150 / 0 |

첫 실험은 가상 사용자 50명이 각각 최초 제출, 같은 UUID 재전송, 잘못된 UUID 제출을 순서대로 실행합니다. 두 번째 실험은 가상 사용자 5명이 각 30회 제출하고 매번 1초씩 쉽니다. 두 실험 모두 응답 검증 150건을 통과했습니다. 결과 분류, HTTP 요청 수, 실제 DB 수치 중 하나라도 기대와 다르면 스크립트는 실패합니다.

기존 `theme2-async.js` 파일명은 유지했습니다. 이 경로는 추천 쓰기를 측정합니다. [기존 동시성 결정](docs/adr/0001-concurrency-strategy.md)과 [기존 부하 조건](docs/adr/0004-perf-seed-and-k6.md)은 변경 전 기록이며, 과거 응답 시간과 이번 실험은 입력과 성공 기준이 달라 성능 향상률을 비교하지 않습니다.

### 병합 전 확인할 사항

- 같은 장소에 쓰기가 몰리면 잠금 대기 시간이 늘어날 수 있습니다. 검증 대상은 저장 정합성입니다. 운영 처리량, 실제 AI 품질과 비용은 측정하지 않았습니다.
- 과거 집계나 중복 기록은 변경하지 않습니다. 중복 방지는 이 저장 경로를 따르는 요청에 적용되며, 다른 서비스가 DB에 직접 쓰는 경우까지 보장하지 않습니다.
- 작업 등록 실패 시 요청 생성도 함께 취소됩니다. 30분을 초과하는 정상 작업을 복구하면 외부 호출이 중복될 수 있어 작업 진행 여부를 먼저 확인해야 합니다.
- DB 스키마 변경은 없지만 `SKIPPED` 상태가 추가됩니다. 클라이언트가 새 값을 처리하는지 확인하세요. 검토를 취소하려면 이 브랜치를 병합하지 않으면 됩니다. 배포 이후 구버전으로 복귀할 때는 기존 코드가 새 상태를 읽지 못하므로 작업을 멈추고 상태 호환 처리를 먼저 준비하세요.

## 커밋 컨벤션

feat	새로운 기능 추가

fix	버그 수정

docs	문서 수정

style	코드 스타일 변경 (코드 포매팅, 세미콜론 누락 등)
기능 수정이 없는 경우

design	사용자 UI 디자인 변경 (CSS 등)

test	테스트 코드, 리팩토링 테스트 코드 추가

refactor	코드 리팩토링

build	빌드 파일 수정

ci	CI 설정 파일 수정

perf	성능 개선
