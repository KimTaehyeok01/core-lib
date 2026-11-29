# notify

Slack/Discord Incoming Webhook 으로 운영 알림을 보낸다. 발송은 `NotifyUtils` 한 줄로 한다.
HTTP 는 `webclient` 모듈(`WebClientUtils`)을 쓰고, 새 스레드풀은 만들지 않는다.

## 의존성
```groovy
implementation 'com.corelib:notify:0.2.0'   // 저장소 설정은 루트 README "설치"
```
`common`, `webclient`(spring-boot-starter-webflux) 가 함께 들어온다.

## 설정
```yaml
core:
  notify:
    default-channel: ops          # 비우면 채널이 1개일 때 그 채널
    connect-timeout: 2s           # 기본값
    read-timeout: 5s              # 기본값
    channels:
      ops:
        type: SLACK
        webhook-url: ${NOTIFY_SLACK_WEBHOOK_URL:}       # 시크릿 - 리터럴 금지, 비우면 이 채널은 비활성
      dev:
        type: DISCORD
        webhook-url: ${NOTIFY_DISCORD_WEBHOOK_URL:}
```
| 키 | 기본값 | 설명 |
|---|---|---|
| `core.notify.default-channel` | - | 채널 이름 없이 호출할 때 쓰는 채널. 비우면 채널이 1개일 때 그 채널, 2개 이상이면 기본 채널 없음 |
| `core.notify.connect-timeout` | 2s | 연결 timeout (초과는 미전송). 1초 이상 |
| `core.notify.read-timeout` | 5s | 응답 timeout (초과는 결과불명). 1초 이상 |
| `core.notify.channels.{name}.type` | - | `SLACK` / `DISCORD` (필수) |
| `core.notify.channels.{name}.webhook-url` | - | 웹훅 URL. `${ENV}` 로만 넣는다. https 만 허용(로컬 테스트 서버만 http). 비우면 채널 비활성 |
| `core.notify.error-alert.*` | - | 500 자동 알림 (아래 "500 자동 알림") |

- 웹훅 URL 은 URL 자체가 비밀번호다. 코드, yml 리터럴, 로그에 남기지 않는다. 기동 안내에는 `https://hooks.slack.com/***` 처럼 호스트까지만 보인다.
- 기동 시 type 누락, https 아닌 URL, `default-channel`/`error-alert.channel` 이 없는 이름, timeout/`suppress-window` 1초 미만, `max-per-minute` 1 미만, 500 알림을 켰는데 알림 채널이 없거나 비활성인 경우를 검사하고 틀리면 앱이 뜨지 않는다.
- 시간 값은 `2s`, `5m` 처럼 단위를 붙인다. 단위 없는 숫자는 밀리초라(`suppress-window: 5` = 5ms) 1초 미만은 기동 실패로 막는다.
- webhook-url 이 빈 채널은 기동 실패가 아니라 비활성이다. 로컬에서 시크릿 없이 앱을 띄울 수 있고, 그 채널로 보내면 미발송(WARN)이 된다. 단 500 자동 알림 채널은 비어 있으면 기동 실패다.

## 사용법
```java
// 동기 - 실패해도 예외 없이 false (WARN 로그)
NotifyUtils.send(NotifyDto.Message.error("결제 실패 급증", "최근 5분 실패율 12%"));
NotifyUtils.send("dev", NotifyDto.Message.info("배포 완료", "v1.4.2"));

// 필드 - 넣은 순서대로 "키: 값" 한 줄씩
NotifyDto.Message message = NotifyDto.Message.builder()
    .level(NotifyDto.Level.WARN)
    .title("주문 지연")
    .text("PG 응답이 느립니다")
    .field("orderId", orderId)
    .field("elapsed", "4.2s")
    .build();

// 동기 - 실패하면 CoreException (반드시 보내야 하는 알림)
NotifyUtils.sendOrThrow("ops", message);

// 비동기 - subscribe() 해야 보낸다 (콜드 Mono). 실패해도 에러 신호 없이 false
NotifyUtils.sendAsync(message).subscribe();
```

## 실패 동작
| 메서드 | 성공 | 실패 |
|---|---|---|
| `send` | `true` | WARN 로그 후 `false`. 어떤 예외도 던지지 않는다 |
| `sendOrThrow` | 반환 없음 | `CoreException` (아래 에러코드) |
| `sendAsync` | `Mono` 가 `true` | WARN 로그 후 `Mono` 가 `false`. 에러 신호 없음 |

실패는 `WebClientUtils.classify` 로 나눠 로그(`failureType`)에 남긴다. **재시도는 하지 않는다** (결과불명 재전송은 같은 알림이 두 번 갈 수 있다).
| failureType | 언제 |
|---|---|
| REJECTED | 4xx - 웹훅 URL 폐기(404/410), 페이로드 오류(400), 레이트리밋(429) |
| NOT_SENT | 연결 실패, 커넥션 풀 대기 초과 - 요청이 나가지 않음 |
| UNKNOWN | 5xx, 응답 timeout - 상대가 받았는지 알 수 없음 |

## 메시지 형식
- 첫 줄 `[INFO]` / `[WARN]` / `[ERROR]` + 제목, 다음 줄 본문, 그다음 필드.
- 길이 제한: 제목 200자, 필드 10개(넘으면 `외 N개`), 필드 키 50자, 값 200자, 전체 Slack 4000자 / Discord 2000자. 넘으면 잘라서 끝에 `...` 를 붙인다.
- 멘션 차단: Slack 은 `& < >` 를 이스케이프해 `<!channel>`, `<@U123>` 이 동작하지 않는다. Discord 는 `allowed_mentions.parse=[]` 로 `@everyone`, `@here` 알림을 막는다.

## 500 자동 알림
`common` 의 전역 예외 핸들러(`CoreExceptionHandler`)가 500 계열로 응답할 때마다 알림을 보낸다. 기본은 꺼져 있다.
```yaml
spring:
  application:
    name: order-api              # 알림 본문의 "앱" (없으면 "-")
core:
  notify:
    error-alert:
      enabled: true              # 기본 false
      channel: ops               # 비우면 기본 채널. 둘 다 없거나 그 채널 webhook-url 이 비면 기동 실패
      suppress-window: 5m        # 같은 에러를 다시 알리지 않는 시간 (기본 5m, 1초 이상)
      max-per-minute: 10         # 인스턴스 전체 분당 상한 (기본 10)
      include-message: false     # 예외 메시지 포함 (기본 false)
```
- 서블릿 웹 앱 전용: `common` 의 `CoreExceptionHandler` 빈이 호출한다. WebFlux 앱이거나 핸들러 빈이 없으면 기동 시 WARN 1줄을 남기고 알림은 가지 않는다. `CoreExceptionHandler` 를 직접 빈으로 정의하면 `new CoreExceptionHandler(ObjectProvider<ServerErrorListener>)` 생성자로 만든다 (기본 생성자는 리스너를 부르지 않는다).
- 대상: 5xx `CoreException`, 처리되지 않은 예외(C500). 4xx 와 Spring 요청 오류는 보내지 않는다. `NOTIFY-` 코드(알림 실패 자체)도 보내지 않는다 (고장 난 웹훅으로 재알림이 도는 것을 막는다).
- 응답과 무관: `sendAsync().subscribe()` 로 보내고 바로 돌아온다. 웹훅이 느리거나 실패해도 500 응답은 그대로 나가고, 요청 스레드를 붙잡지 않는다.
- 본문에 넣는 것: 앱 이름, 에러 코드와 상태, 예외 타입 단순명, 발생 위치(`클래스.메서드:라인`), `METHOD 매핑패턴`(예: `POST /api/orders/{id}`), 발생 시각, 억제/미발송 건수.
- 본문에 넣지 않는 것: 스택 트레이스, `addErrorLogData` 값, 요청 본문, 쿼리, 헤더, 사용자 식별자, 원본 URI(경로 변수에 개인정보가 있을 수 있어 매핑 패턴만 쓴다).
- `include-message: true` 면 예외 메시지를 제어문자를 공백으로 바꾸고 200자까지 넣는다. **예외 메시지에는 주문번호, 이메일, SQL 같은 개인정보, 내부 정보가 들어갈 수 있다** - 메시지 문구를 통제하는 앱에서만 켠다.

### 억제 규칙
- 같은 에러(에러 코드 + 예외 타입 + 발생 위치)는 `suppress-window` 동안 1번만 보낸다. 그 사이 발생 건수는 창이 지난 뒤 같은 에러가 다시 날 때 `억제: 같은 에러 N건` 으로 함께 싣는다.
- 전체는 1분 고정창에 `max-per-minute` 건까지. 넘은 건은 보내지 않고, 다음 알림에 `미발송: 분당 상한 초과 N건` 으로 싣는다.
- 발송이 실패(웹훅 4xx/5xx, timeout, 연결 실패)하면 같은 에러의 억제를 풀고 실어 보낸 억제/미발송 건수를 되돌린다. 같은 에러가 다시 나면 억제 시간을 기다리지 않고 다시 시도하지만, 실패한 발송도 분당 상한에 들어가 `max-per-minute` 는 그대로 지켜진다.
- 별도 스케줄러가 없어서, 억제된 뒤 같은 에러가 다시 나지 않으면 그 건수는 알림으로 나가지 않는다.
- 같은 에러를 최대 1000종류까지 기억한다. 꽉 차면 억제 시간이 지난 것부터 지우고, 그래도 꽉 차면 새 에러는 분당 상한만 적용한다.
- **억제는 인스턴스마다 따로 한다** (메모리 기반). 서버가 N대면 같은 에러 알림이 최대 N건 갈 수 있다.

### 직접 리스너 붙이기
알림과 별개로 Sentry 등에 보내고 싶으면 `common` 의 `ServerErrorListener` 빈을 직접 등록한다 (common README "확장 지점"). notify 의 500 알림 리스너와 함께 호출된다.

## API 요약
| 클래스 | 내용 |
|---|---|
| `NotifyUtils` | `send(message)`, `send(channel, message)`, `sendOrThrow(...)`, `sendAsync(...)` - channel 을 비우면 기본 채널 |
| `NotifyDto.Message` | `level`(기본 INFO), `title`(필수), `text`, `fields` / `info(title, text)`, `warn(...)`, `error(...)`, `builder().field(key, value)` |
| `NotifyDto.Level` | `INFO`, `WARN`, `ERROR` |
| `NotifyChannelType` | `SLACK`, `DISCORD` |

## 에러코드 (`sendOrThrow`)
| 코드 | 상태 | 언제 |
|---|---|---|
| C400 | 400 | 제목 공백, level null |
| C500 | 500 | 미초기화, 없는 채널, 비활성 채널, 기본 채널 없음, 이벤트 루프 스레드에서 호출 |
| NOTIFY-SEND | 502 | 웹훅 호출 실패 - 로그 데이터 `channel`, `type`, `failureType`, `status`, `exception`(예외 단순명) |

## 주의
- `send`, `sendOrThrow` 는 호출 스레드에서 최대 `connect-timeout + read-timeout + 1초`(기본 8초) 기다린다. **`@Transactional` 안에서 부르면 그동안 DB 커넥션을 잡는다** - 커밋 후(트랜잭션 밖)에 부른다.
- WebFlux 등 리액티브 앱의 이벤트 루프 스레드에서는 `send` 가 `false`, `sendOrThrow` 가 C500 이다. 리액티브 앱은 `sendAsync` 를 쓴다.
- `sendAsync` 는 콜드 `Mono` - 반환값을 버리면 아무것도 보내지 않는다. `.subscribe()` 하거나 리액티브 체인에 이어 붙인다.
- 실패 로그와 `NOTIFY-SEND` 예외에는 원인 예외(cause)를 연결하지 않는다. WebClient 예외 메시지에 웹훅 URL 이 들어 있어서다. 예외 타입 단순명만 남긴다.
- `org.springframework.web.reactive.function.client` DEBUG 로그를 켜면 Spring 이 요청 URL 을 찍는다. 운영에서는 켜지 않는다.
- Slack, Discord 웹훅에는 레이트리밋이 있어 넘으면 429(REJECTED)다. 대량 발송용이 아니다.

## 예제
[`example/notify`](../../example/notify) - 발송 3종, 500 자동 알림, 앱 안의 가짜 웹훅 수신함 (시크릿 없이 실행)
