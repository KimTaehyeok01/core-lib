package com.corelib.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.corelib.common.error.CommonErrorCode;
import com.corelib.common.error.ErrorCode;
import com.corelib.common.exception.CoreException;
import com.corelib.notify.NotifyDto.Message;
import com.corelib.webclient.FailureType;
import com.corelib.webclient.fixture.MockHttpServer;
import com.corelib.webclient.fixture.MockHttpServer.MockResponse;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

class NotifyUtilsTest {

	private static final String SLACK_PATH = "/services/T000/B000/SLACK-SECRET";
	private static final String DISCORD_PATH = "/api/webhooks/1/DISCORD-SECRET";

	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
	private MockHttpServer server;

	@BeforeEach
	void setUp() {
		server = MockHttpServer.start();
		initialize(server.baseUrl() + SLACK_PATH, "slack");
		logs.start();
		logger().addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		logger().detachAppender(logs);
		server.close();
	}

	private static Logger logger() {
		return (Logger) LoggerFactory.getLogger(NotifyUtils.class);
	}

	/** slack, discord(활성), off(webhook-url 비어 비활성) 3채널 - 읽기 timeout 1s (설정 하한) */
	private void initialize(String slackUrl, String defaultChannel) {
		NotifyProperty property = new NotifyProperty();
		property.setConnectTimeout(Duration.ofSeconds(1));
		property.setReadTimeout(Duration.ofSeconds(1));
		property.setDefaultChannel(defaultChannel);
		property.getChannels().put("slack", channel(NotifyChannelType.SLACK, slackUrl));
		property.getChannels().put("discord", channel(NotifyChannelType.DISCORD, server.baseUrl() + DISCORD_PATH));
		property.getChannels().put("off", channel(NotifyChannelType.SLACK, ""));
		new NotifyInitialize(property);
	}

	private static NotifyProperty.Channel channel(NotifyChannelType type, String webhookUrl) {
		NotifyProperty.Channel channel = new NotifyProperty.Channel();
		channel.setType(type);
		channel.setWebhookUrl(webhookUrl);
		return channel;
	}

	private static Consumer<CoreException> errorCode(ErrorCode expected) {
		return e -> assertThat(e.getErrorCode()).isEqualTo(expected);
	}

	private static CoreException sendFailure(String channel) {
		try {
			NotifyUtils.sendOrThrow(channel, Message.error("장애", "db down"));
		} catch (CoreException e) {
			return e;
		}
		throw new AssertionError("CoreException 이 나야 한다");
	}

	@Test
	@DisplayName("Slack - 웹훅 URL 경로 그대로 POST, JSON {text}")
	void slackRequest() {
		server.enqueue(MockResponse.bytes(200, "ok".getBytes(StandardCharsets.UTF_8), "text/html"));

		boolean isSent = NotifyUtils.send(Message.info("배포 완료", "v1.2"));

		assertThat(isSent).isTrue();
		assertThat(server.request(0).method()).isEqualTo("POST");
		assertThat(server.request(0).path()).isEqualTo(SLACK_PATH);
		assertThat(server.request(0).header("Content-Type")).startsWith("application/json");
		assertThat(server.request(0).body()).isEqualTo("{\"text\":\"[INFO] 배포 완료\\nv1.2\"}");
	}

	@Test
	@DisplayName("Discord - 204 응답도 성공, JSON {content, allowed_mentions.parse=[]}")
	void discordRequest() {
		server.enqueue(MockResponse.status(204, ""));

		boolean isSent = NotifyUtils.send("discord", Message.warn("@everyone 점검", null));

		assertThat(isSent).isTrue();
		assertThat(server.request(0).path()).isEqualTo(DISCORD_PATH);
		assertThat(server.request(0).body()).contains("\"content\":\"[WARN] @everyone 점검\"", "\"allowed_mentions\":{\"parse\":[]}");
	}

	@Test
	@DisplayName("4xx - send 는 false, sendOrThrow 는 NOTIFY-SEND (cause 없음, failureType=REJECTED, status=404)")
	void rejected() {
		server.enqueue(MockResponse.status(404, "no_service"));
		assertThat(NotifyUtils.send(Message.info("t", null))).isFalse();

		server.enqueue(MockResponse.status(404, "no_service"));
		CoreException e = sendFailure("slack");

		assertThat(e.getErrorCode()).isEqualTo(NotifyError.SEND_FAILED);
		assertThat(e.getCause()).isNull();
		assertThat(e.getErrorLogData()).containsEntry("channel", "slack")
										.containsEntry("type", NotifyChannelType.SLACK)
										.containsEntry("failureType", FailureType.REJECTED)
										.containsEntry("status", 404)
										.containsKey("exception");
	}

	@Test
	@DisplayName("연결 거부 - NOT_SENT, status 없음")
	void notSent() {
		initialize(MockHttpServer.closedPortUrl() + SLACK_PATH, "slack");

		assertThat(sendFailure("slack").getErrorLogData()).containsEntry("failureType", FailureType.NOT_SENT)
														  .containsEntry("status", "-");
	}

	@Test
	@DisplayName("응답 지연(읽기 timeout), 5xx - UNKNOWN")
	void unknown() {
		server.enqueue(MockResponse.ok("ok").delayed(Duration.ofSeconds(2)));
		assertThat(sendFailure("slack").getErrorLogData()).containsEntry("failureType", FailureType.UNKNOWN);

		server.enqueue(MockResponse.status(500, "boom"));
		assertThat(sendFailure("slack").getErrorLogData()).containsEntry("failureType", FailureType.UNKNOWN)
														  .containsEntry("status", 500);
	}

	@Test
	@DisplayName("로그, 예외, 채널 toString 에 웹훅 경로 없음 - WARN 에 스택 미첨부")
	void webhookPathNeverExposed() {
		server.enqueue(MockResponse.status(404, "no_service"));
		NotifyUtils.send(Message.info("t", null));
		server.enqueue(MockResponse.status(500, "boom"));
		NotifyUtils.sendAsync(Message.info("t", null)).block();
		server.enqueue(MockResponse.status(404, "no_service"));
		CoreException e = sendFailure("slack");

		assertThat(logs.list).hasSize(2).allSatisfy(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.WARN);
			assertThat(event.getFormattedMessage()).contains("NOTIFY-SEND", "channel=slack").doesNotContain("SECRET", "/services/");
			assertThat(event.getThrowableProxy()).isNull();
		});
		assertThat(e.getMessage()).doesNotContain("SECRET");
		assertThat(e.getErrorLogData().toString()).doesNotContain("SECRET", "/services/");
		WebClient client = WebClient.builder().baseUrl(server.baseUrl() + SLACK_PATH).build();
		assertThat(new NotifyUtils.Channel("slack", NotifyChannelType.SLACK, client).toString()).doesNotContain("SECRET");
	}

	@Test
	@DisplayName("호출자가 넘긴 채널 이름 - WARN 의 제어문자는 '_' 로 바꾸고 200자에서 잘라 한 줄 유지")
	void sanitizeChannelInWarn() {
		NotifyUtils.send("nope\r\n2026-11-29 INFO forged\tline ", Message.info("t", null));
		NotifyUtils.send("x".repeat(300), Message.info("t", null));

		assertThat(logs.list).hasSize(2);
		assertThat(logs.list.get(0).getFormattedMessage()).doesNotContain("\r", "\n", "\t", " ")
														  .contains("channel=nope__2026-11-29 INFO forged_line_");
		assertThat(logs.list.get(1).getFormattedMessage()).contains("channel=" + "x".repeat(200) + "...")
														  .doesNotContain("x".repeat(201));
		assertThat(server.requestCount()).isZero();
	}

	@Test
	@DisplayName("sendAsync - 구독 전에는 요청 없음(콜드), 구독하면 true")
	void sendAsyncIsCold() throws InterruptedException {
		server.enqueue(MockResponse.ok("ok"));

		Mono<Boolean> pending = NotifyUtils.sendAsync("slack", Message.info("t", null));
		Thread.sleep(200);
		assertThat(server.requestCount()).isZero();

		assertThat(pending.block()).isTrue();
		assertThat(server.requestCount()).isEqualTo(1);
	}

	@Test
	@DisplayName("sendAsync 실패 - 에러 신호 없이 false (4xx, 없는 채널, 제목 누락)")
	void sendAsyncFailureIsFalse() {
		server.enqueue(MockResponse.status(404, "no_service"));

		assertThat(NotifyUtils.sendAsync(Message.info("t", null)).block()).isFalse();
		assertThat(NotifyUtils.sendAsync("nope", Message.info("t", null)).block()).isFalse();
		assertThat(NotifyUtils.sendAsync(Message.info(" ", null)).block()).isFalse();
		assertThat(logs.list).hasSize(3).allSatisfy(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN));
	}

	@Test
	@DisplayName("없는 채널, 비활성 채널, 기본 채널 없음 - send 는 false, sendOrThrow 는 INTERNAL_SERVER, 요청 없음")
	void unavailableChannel() {
		assertThat(NotifyUtils.send("nope", Message.info("t", null))).isFalse();
		assertThatThrownBy(() -> NotifyUtils.sendOrThrow("nope", Message.info("t", null)))
			.isInstanceOfSatisfying(CoreException.class, errorCode(CommonErrorCode.INTERNAL_SERVER));

		assertThat(NotifyUtils.send("off", Message.info("t", null))).isFalse();
		assertThatThrownBy(() -> NotifyUtils.sendOrThrow("off", Message.info("t", null)))
			.isInstanceOfSatisfying(CoreException.class, errorCode(CommonErrorCode.INTERNAL_SERVER))
			.hasMessageContaining("webhook-url");

		initialize(server.baseUrl() + SLACK_PATH, null);
		assertThat(NotifyUtils.send(Message.info("t", null))).isFalse();
		assertThatThrownBy(() -> NotifyUtils.sendOrThrow(Message.info("t", null)))
			.isInstanceOfSatisfying(CoreException.class, errorCode(CommonErrorCode.INTERNAL_SERVER))
			.hasMessageContaining("core.notify.default-channel");

		assertThat(server.requestCount()).isZero();
	}

	@Test
	@DisplayName("미초기화 - send 는 false, sendOrThrow 는 INTERNAL_SERVER, sendAsync 는 false")
	void notInitialized() throws ReflectiveOperationException {
		Field config = NotifyUtils.class.getDeclaredField("config");
		config.setAccessible(true);
		config.set(null, null);

		assertThat(NotifyUtils.send(Message.info("t", null))).isFalse();
		assertThatThrownBy(() -> NotifyUtils.sendOrThrow(Message.info("t", null)))
			.isInstanceOfSatisfying(CoreException.class, errorCode(CommonErrorCode.INTERNAL_SERVER))
			.hasMessageContaining("미초기화");
		assertThat(NotifyUtils.sendAsync(Message.info("t", null)).block()).isFalse();
	}

	@Test
	@DisplayName("title 공백, level null - send 는 false, sendOrThrow 는 BAD_REQUEST, 요청 없음")
	void invalidMessage() {
		Message blankTitle = Message.info("  ", "본문");
		Message noLevel = Message.builder().level(null).title("t").build();

		for (Message message : new Message[] {blankTitle, noLevel, null}) {
			assertThat(NotifyUtils.send(message)).isFalse();
			assertThatThrownBy(() -> NotifyUtils.sendOrThrow(message))
				.isInstanceOfSatisfying(CoreException.class, errorCode(CommonErrorCode.BAD_REQUEST));
		}
		assertThat(server.requestCount()).isZero();
	}

	@Test
	@DisplayName("이벤트 루프(논블로킹) 스레드 - send 는 false, sendOrThrow 는 INTERNAL_SERVER, 요청 없음")
	void nonBlockingThread() {
		Boolean isSent = Mono.fromCallable(() -> NotifyUtils.send(Message.info("t", null)))
							 .subscribeOn(Schedulers.parallel())
							 .block();
		assertThat(isSent).isFalse();

		assertThatThrownBy(() -> Mono.fromRunnable(() -> NotifyUtils.sendOrThrow(Message.info("t", null)))
									 .subscribeOn(Schedulers.parallel())
									 .block())
			.isInstanceOfSatisfying(CoreException.class, errorCode(CommonErrorCode.INTERNAL_SERVER))
			.hasMessageContaining("sendAsync");
		assertThat(server.requestCount()).isZero();
	}
}
