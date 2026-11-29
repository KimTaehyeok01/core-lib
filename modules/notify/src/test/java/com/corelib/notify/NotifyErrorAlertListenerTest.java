package com.corelib.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.corelib.common.error.CommonErrorCode;
import com.corelib.common.exception.CoreException;
import com.corelib.common.exception.ServerError;
import com.corelib.webclient.fixture.MockHttpServer;
import com.corelib.webclient.fixture.MockHttpServer.MockResponse;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class NotifyErrorAlertListenerTest {

	private MockHttpServer server;

	@BeforeEach
	void setUp() {
		server = MockHttpServer.start();
		initialize(server.baseUrl() + "/services/T000/B000/SECRET");
	}

	@AfterEach
	void tearDown() {
		server.close();
	}

	private static void initialize(String webhookUrl) {
		NotifyProperty property = new NotifyProperty();
		NotifyProperty.Channel channel = new NotifyProperty.Channel();
		channel.setType(NotifyChannelType.SLACK);
		channel.setWebhookUrl(webhookUrl);
		property.getChannels().put("ops", channel);
		new NotifyInitialize(property);
	}

	private static NotifyErrorAlertListener listener(boolean isIncludeMessage) {
		return new NotifyErrorAlertListener(new ErrorAlertThrottle(Duration.ofMinutes(5), 10), "ops", "order-api", isIncludeMessage);
	}

	private static Throwable thrownAt(Throwable exception) {
		exception.setStackTrace(new StackTraceElement[] {new StackTraceElement("com.example.OrderService", "pay", "OrderService.java", 42)});
		return exception;
	}

	private static ServerError error(Throwable exception) {
		return new ServerError("C500", 500, exception, "POST", "/api/orders/{id}", Instant.parse("2026-11-29T01:02:03.456Z"));
	}

	private String awaitRequestBody() throws InterruptedException {
		for (int i = 0; i < 50 && server.requestCount() == 0; i++) {
			Thread.sleep(100);
		}
		assertThat(server.requestCount()).as("5초 안에 웹훅 요청 1건").isEqualTo(1);
		return server.request(0).body();
	}

	@Test
	@DisplayName("웹훅 응답이 3초 늦어도 onServerError 는 즉시 반환 (요청 스레드 미차단)")
	void returnsImmediately() throws InterruptedException {
		server.enqueue(MockResponse.ok("ok").delayed(Duration.ofSeconds(3)));

		long started = System.nanoTime();
		listener(false).onServerError(error(thrownAt(new IllegalStateException("db down"))));
		long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

		assertThat(elapsedMillis).isLessThan(1000);
		awaitRequestBody();
	}

	@Test
	@DisplayName("본문 - 앱, 코드, 예외 단순명, 위치, METHOD 패턴, 시각 포함 / 예외 메시지, errorLogData, 스택은 기본 제외")
	void bodyScope() throws InterruptedException {
		server.enqueue(MockResponse.ok("ok"));
		CoreException exception = new CoreException(CommonErrorCode.INTERNAL_SERVER, "db password=secret", new IllegalStateException("cause"));
		exception.addErrorLogData("tid", "T-SECRET");

		listener(false).onServerError(error(thrownAt(exception)));

		assertThat(awaitRequestBody())
			.contains("[ERROR] 서버 오류 C500 (500)", "앱: order-api", "예외: CoreException", "위치: com.example.OrderService.pay:42",
				"요청: POST /api/orders/{id}", "시각: ")
			.doesNotContain("password", "secret", "T-SECRET", "tid", "cause", "\tat ", "메시지");
	}

	@Test
	@DisplayName("include-message=true - 예외 메시지를 제어문자 치환, 200자 절단해 포함")
	void includeMessage() throws InterruptedException {
		server.enqueue(MockResponse.ok("ok"));
		String message = "line1\r\nline2\t" + "x".repeat(300);

		listener(true).onServerError(error(thrownAt(new IllegalStateException(message))));

		String body = awaitRequestBody();
		assertThat(body).contains("메시지: line1  line2 " + "x".repeat(200 - "line1  line2 ".length() - 3) + "...")
						.doesNotContain("x".repeat(200));
	}

	@Test
	@DisplayName("같은 에러가 억제 시간 안에 다시 나면 보내지 않음")
	void throttled() throws InterruptedException {
		server.enqueue(MockResponse.ok("ok"));
		NotifyErrorAlertListener listener = listener(false);
		Throwable exception = thrownAt(new IllegalStateException("db down"));

		listener.onServerError(error(exception));
		listener.onServerError(error(exception));

		awaitRequestBody();
		Thread.sleep(300);
		assertThat(server.requestCount()).isEqualTo(1);
	}

	@Test
	@DisplayName("발송 실패(4xx)면 같은 에러의 억제를 풀어, 분당 상한 여유(10)가 있으면 같은 에러 재발생 시 바로 재발송")
	void retriedAfterSendFailure() throws InterruptedException {
		server.enqueue(MockResponse.status(404, "no_service"));
		server.enqueue(MockResponse.ok("ok"));
		NotifyErrorAlertListener listener = listener(false);
		Throwable exception = thrownAt(new IllegalStateException("db down"));

		listener.onServerError(error(exception));
		awaitRequestBody();
		for (int i = 0; i < 50 && server.requestCount() < 2; i++) {
			listener.onServerError(error(exception));
			Thread.sleep(100);
		}

		assertThat(server.requestCount()).isEqualTo(2);
		assertThat(server.request(1).body()).contains("서버 오류 C500 (500)");
	}

	@Test
	@DisplayName("웹훅이 바로 실패(닫힌 포트)해도 분당 상한 1 이면 같은 500 을 여러 번 일으켜도 1분 안 외부 호출 1회")
	void failedSendKeepsMinuteLimit() throws InterruptedException {
		initialize(MockHttpServer.closedPortUrl() + "/services/T000/B000/SECRET");
		NotifyErrorAlertListener listener = new NotifyErrorAlertListener(new ErrorAlertThrottle(Duration.ofMinutes(5), 1), "ops", "order-api", false);
		Throwable exception = thrownAt(new IllegalStateException("db down"));
		ListAppender<ILoggingEvent> notSent = new ListAppender<>();
		notSent.start();
		Logger logger = (Logger) LoggerFactory.getLogger(NotifyUtils.class);
		logger.addAppender(notSent);
		try {
			long started = System.nanoTime();
			listener.onServerError(error(exception));
			for (int i = 0; i < 50 && notSent.list.isEmpty(); i++) {
				Thread.sleep(100);
			}
			assertThat(notSent.list).as("첫 발송은 연결 실패로 미발송 WARN 1줄").hasSize(1);
			long firstFailureMillis = (System.nanoTime() - started) / 1_000_000;

			for (int i = 0; i < 5; i++) {
				listener.onServerError(error(exception));
			}
			Thread.sleep(firstFailureMillis * 2 + 500);
		} finally {
			logger.detachAppender(notSent);
		}

		assertThat(notSent.list).as("발송 시도마다 미발송 WARN 1줄 - 외부 호출 1회").hasSize(1);
	}

	@Test
	@DisplayName("요청 컨텍스트가 없는 에러 - 요청은 \"-\"")
	void noRequest() throws InterruptedException {
		server.enqueue(MockResponse.ok("ok"));

		listener(false).onServerError(new ServerError("C500", 500, thrownAt(new IllegalStateException()), "-", "-", Instant.now()));

		assertThat(awaitRequestBody()).contains("요청: -");
	}

	@Test
	@DisplayName("리스너 내부 예외도 밖으로 던지지 않음")
	void neverThrows() {
		assertThatCode(() -> listener(false).onServerError(null)).doesNotThrowAnyException();
	}
}
