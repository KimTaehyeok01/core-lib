# common

모든 모듈의 토대 — 공통 응답 포맷(`ApiResponse`), 예외(`CoreException`)·에러코드, 전역 예외 핸들러, 요청 검증, 기동 안내.
`lang` 을 함께 노출한다 (`api`).

## 의존성
```groovy
implementation 'com.corelib:common:0.2.0'   // 저장소 설정은 루트 README "설치"
implementation 'org.springframework.boot:spring-boot-starter-validation'   // ValidateUtils 를 쓸 때 (검증 구현체)
```

## 설정
```yaml
core:
  startup-log:
    enabled: true          # 기동 안내 (기본 true)
spring:
  output:
    ansi:
      enabled: always      # IntelliJ 일반 실행에서도 CORE 로고 노란색
```

## 사용법
```java
// 응답
return ApiResponse.success(data);          // {"success":true,"data":...}
return ApiResponse.success();              // 데이터 없는 성공

// 예외 — 전역 핸들러가 ApiResponse 로 바꾼다
throw new CoreException(CommonErrorCode.NOT_FOUND, "상품을 찾을 수 없습니다.")
    .addErrorLogData("itemId", itemId);    // 로그에만 남고 응답에는 안 나간다

// 도메인 에러코드 — 보통은 enum 으로 모아 ErrorCode 를 구현한다
ErrorCode SOLD_OUT = ErrorCode.of("ITEM_SOLD_OUT", "품절된 상품입니다.", 409);

// 요청 DTO 의 jakarta 어노테이션 검증 — 위반이면 C400
ValidateUtils.validate(request);

// 목록 응답 — {content, page, size, totalElements, totalPages, first, last}
return ApiResponse.success(PageResponse.of(items, page, size, total));
return ApiResponse.success(PageUtils.from(repository.findAll(PageUtils.pageable(page, size, Sort.by("id").descending()))).map(Dto::from));
```

## 자동으로 켜지는 것
| 기능 | 조건 | 내용 |
|---|---|---|
| 전역 예외 핸들러 `CoreExceptionHandler` | 서블릿 웹 앱 | `CoreException` → 담긴 코드·상태 (4xx 는 detail 메시지, 5xx 는 ErrorCode 기본 메시지 + 원인 ERROR 로그) / Spring MVC 요청 오류(깨진 JSON·파라미터 누락·타입 불일치·깨진 multipart·405·없는 경로) → C400·C404·C405, 업로드 크기 초과 → C413 / 그 외 → 내부 메시지를 숨기고 C500 |
| 5xx 통지 `ServerErrorListener` | 리스너 빈이 있을 때 | 5xx `CoreException`, 처리되지 않은 예외의 ERROR 로그 직후, 응답 전에 등록된 리스너를 순서대로 호출 (아래 "확장 지점") |
| 기동 안내 `StartupLogPrinter` | `core.startup-log.enabled=true` | 앱이 뜨면 CORE 로고, Local·Network 주소, 붙인 모듈의 초기화 결과(`[core] TossPayUtils 미초기화 — ...`)를 한 번 찍는다. 모듈 안내가 예외를 던지면 그 모듈만 `미초기화 — 안내 생성 실패` 로 찍고 기동은 계속한다 |

## 확장 지점 - 5xx 통지 (`ServerErrorListener`)
`ServerErrorListener` 빈을 등록하면 전역 핸들러가 500 계열 응답을 만들 때마다 호출한다. Sentry 전송, 사내 알림 등을 붙이는 자리다. `notify` 모듈의 500 자동 알림도 이 리스너로 동작한다.
```java
@Bean
ServerErrorListener sentryListener() {
    return error -> Sentry.captureException(error.exception());   // 즉시 반환하는 비동기 전송만
}
```
- 호출 대상: 5xx `CoreException`, 처리되지 않은 예외(C500). 4xx 와 Spring 요청 오류(C400, C404, C405, C413 등)는 호출하지 않는다.
- `ServerError` 필드: `errorCode`, `status`, `exception`, `httpMethod`, `pathPattern`, `occurredAt`. 경로는 원본 URI, 쿼리 대신 매핑 패턴(`/api/orders/{id}`)만 담는다 (경로 변수, 쿼리의 개인정보 차단). 요청 컨텍스트나 매핑이 없으면 `"-"`.
- 요청 스레드에서 동기로 호출된다 - 즉시 반환해야 하고, 블로킹 I/O(HTTP 호출 대기 등)는 비동기로 넘긴다.
- 리스너가 던진 예외(`LinkageError` 포함)는 리스너 클래스명과 예외 타입 단순명만 WARN 으로 남기고(메시지, 스택 제외) 무시한다 - 응답과 다음 리스너에 영향 없음. 리스너 빈 생성 실패도 WARN 후 응답은 그대로다. 여러 개면 `@Order` 순서대로 호출한다.
- `CoreExceptionHandler` 를 직접 빈으로 정의하면서 리스너를 쓰려면 `ObjectProvider` 생성자를 써야 한다. 기본 생성자(`new CoreExceptionHandler()`)는 리스너를 호출하지 않는다.
```java
@Bean
CoreExceptionHandler coreExceptionHandler(ObjectProvider<ServerErrorListener> serverErrorListeners) {
    return new CoreExceptionHandler(serverErrorListeners);
}
```

## API 요약
| 클래스 | 내용 |
|---|---|
| `ApiResponse<T>` | `success(data)` · `success()` · `error(code, message)` — JSON `success`·`data`·`code`·`message` |
| `CoreException` | `(ErrorCode)` · `(ErrorCode, detail)` · `(ErrorCode, detail, cause)` · `addErrorLogData(key, value)` |
| `ErrorCode` | `code()` · `message()` · `status()` · `ErrorCode.of(code, message, status)` |
| `ValidateUtils` | `validate(target)` |
| `PageResponse<T>` | `of(content, page, size, total)` · `slice(all, page, size)` (음수 page·1 미만 size 는 C400) · `map(mapper)` — page 는 0 부터, null 항목도 그대로 담는다 |
| `PageUtils` | `from(Page)` · `pageable(page, size, sort)` (size 1~100 검증, C400) — spring-data-commons 가 있는 앱에서 |
| `UrlUtils` | `isHttpsOrLoopback(url)` — 벤더 주소는 https, 로컬 테스트 서버만 http 허용 |
| `StartupReporter` / `StartupReport` | 모듈이 기동 안내에 자기 상태를 알리는 확장 지점 — `ready` · `notReady` · `link` |
| `ServerErrorListener` / `ServerError` | 5xx 통지 확장 지점 - `onServerError(ServerError)`, record `errorCode`, `status`, `exception`, `httpMethod`, `pathPattern`, `occurredAt` |

## 에러코드
| 코드 | 상태 | 메시지 |
|---|---|---|
| C400 | 400 | 잘못된 요청입니다. |
| C401 | 401 | 인증이 필요합니다. |
| C403 | 403 | 권한이 없습니다. |
| C404 | 404 | 대상을 찾을 수 없습니다. |
| C500 | 500 | 서버 오류가 발생했습니다. |

## 주의
- 4xx 예외 메시지(detail)는 그대로 응답에 나간다 — 개인정보·내부 정보는 `addErrorLogData` 로만. 5xx(status ≥ 500)는 detail 대신 ErrorCode 기본 메시지로 응답하고 detail·원인 예외는 ERROR 로그에만 남긴다.
- `addErrorLogData` 값은 로그에 찍을 때 제어문자(`\r` `\n` `\t` 등)를 `_` 로 바꾸고 값마다 200자에서 자른다 (로그 위조 방지).
- 직접 `CoreExceptionHandler` 빈을 만들면 core 것은 물러난다.
- 직접 만든 핸들러에서 `ServerErrorListener` 를 쓰려면 `new CoreExceptionHandler(ObjectProvider<ServerErrorListener>)` 로 만든다 (기본 생성자는 리스너 미호출).

## 예제
[`example/common`](../../example/common) — 상품 등록·조회·구매 (검증 400·품절 409·미처리 500)
