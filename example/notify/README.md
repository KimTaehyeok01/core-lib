# example-notify

`modules/notify` 로 만든 **운영 알림** 예제 - Slack/Discord 웹훅 발송 3종과 500 자동 알림.

## 실행
```bash
./gradlew :example:notify:bootRun
```
- 화면: http://127.0.0.1:8121 (서버가 127.0.0.1 에만 열려 localhost 는 IPv6 로 풀리면 접속 안 될 수 있음) - 채널, 레벨, 제목, 본문, 필드를 넣고 발송 / 500 일으키기 / 가짜 수신함
- 기본 웹훅 URL 은 이 앱 안의 가짜 웹훅(`/fake-webhook/slack`, `/fake-webhook/discord`)이라 시크릿 없이 바로 돈다. 받은 요청은 화면의 "가짜 웹훅 수신함" 에 JSON 그대로 보인다.

실제 채널로 보내려면 환경변수로 바꾼다 - `NOTIFY_SLACK_WEBHOOK_URL`(Slack Incoming Webhook), `NOTIFY_DISCORD_WEBHOOK_URL`(Discord 채널 웹훅). URL 은 비밀번호와 같으니 yml 에 적지 않는다.
발송 API 에 인증이 없어서 `server.address: 127.0.0.1` 로 이 PC 에서만 열린다. 실제 URL 을 넣은 채로 외부에 열지 않는다 (누구나 실제 채널에 글을 쓸 수 있다).

## 확인할 것
| 동작 | API | 결과 |
|---|---|---|
| 동기 발송 | `POST /api/notify/send` | `isSent` true / 실패면 false (서버 WARN 로그) |
| 동기 발송(예외) | `POST /api/notify/send-or-throw` | 실패면 `NOTIFY-SEND` 502, 제목 없으면 C400 |
| 비동기 발송 | `POST /api/notify/send-async` | 바로 응답(`isSent` null), 결과는 서버 로그 |
| 500 자동 알림 | `POST /api/notify/error` | 응답은 C500 그대로, 기본 채널(ops)로 알림. 같은 에러는 1분(`suppress-window`) 동안 다시 안 보냄 |
| 가짜 수신함 | `GET /api/notify/received` | 최근 50건, 최신순 |

- Discord 로 보낸 `@everyone` 은 글자로만 보이고 알림이 가지 않는다(`allowed_mentions.parse=[]`). Slack 의 `<!channel>` 은 이스케이프된다.
- 500 알림 본문에는 예외 메시지, 스택, 요청 본문이 들어가지 않는다. 경로는 매핑 패턴(`POST /api/notify/error`)만.

## 소비 프로젝트에 옮길 것
- yml 의 `core.notify.*` 블록 - URL 기본값(가짜 웹훅)은 빼고 `${NOTIFY_SLACK_WEBHOOK_URL:}` 처럼 빈 기본값으로 둔다 (비면 채널 비활성, 기동은 된다). 단 `error-alert.enabled: true` 면 500 알림 채널 URL 이 비었을 때 기동 실패라, URL 없는 로컬에서는 `enabled: ${NOTIFY_ERROR_ALERT_ENABLED:false}` 처럼 환경별로 켠다
- 동기 `send` 는 트랜잭션 밖에서, 리액티브 앱은 `sendAsync`
- `controller/FakeWebhookExampleController` 는 예제 전용 - 옮기지 않는다
