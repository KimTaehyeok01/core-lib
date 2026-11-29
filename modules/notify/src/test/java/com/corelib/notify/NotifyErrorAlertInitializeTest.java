package com.corelib.notify;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.corelib.common.CommonAutoConfiguration;
import com.corelib.common.exception.CoreExceptionHandler;
import com.corelib.common.exception.ServerErrorListener;
import com.corelib.webclient.fixture.MockHttpServer;
import com.corelib.webclient.fixture.MockHttpServer.MockResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

class NotifyErrorAlertInitializeTest {

	private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
		.withConfiguration(AutoConfigurations.of(CommonAutoConfiguration.class, NotifyInitialize.class, NotifyErrorAlertInitialize.class));
	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

	@BeforeEach
	void attachLog() {
		logs.start();
		logger().addAppender(logs);
	}

	@AfterEach
	void detachLog() {
		logger().detachAppender(logs);
	}

	private static Logger logger() {
		return (Logger) LoggerFactory.getLogger(NotifyErrorAlertInitialize.class);
	}

	@Test
	@DisplayName("error-alert.enabled 기본(false) - 리스너 빈 없음")
	void disabledByDefault() {
		runner.withPropertyValues("core.notify.channels.ops.type=SLACK")
			  .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(ServerErrorListener.class));
	}

	@Test
	@DisplayName("enabled=true - 리스너 빈 등록, CoreExceptionHandler 의 500 처리에서 웹훅 요청 1건 (응답은 그대로 500)")
	void wiredToExceptionHandler() throws Exception {
		try (MockHttpServer server = MockHttpServer.start()) {
			server.enqueue(MockResponse.ok("ok"));
			runner.withPropertyValues(
					"spring.application.name=order-api",
					"core.notify.channels.ops.type=SLACK",
					"core.notify.channels.ops.webhook-url=" + server.baseUrl() + "/services/T000/B000/SECRET",
					"core.notify.error-alert.enabled=true")
				  .run(context -> {
					  assertThat(context).hasSingleBean(ServerErrorListener.class);

					  int status = context.getBean(CoreExceptionHandler.class)
										  .handleUnexpected(new IllegalStateException("boom"))
										  .getStatusCode().value();

					  assertThat(status).isEqualTo(500);
					  for (int i = 0; i < 50 && server.requestCount() == 0; i++) {
						  Thread.sleep(100);
					  }
					  assertThat(server.requestCount()).isEqualTo(1);
					  assertThat(server.request(0).path()).isEqualTo("/services/T000/B000/SECRET");
					  assertThat(server.request(0).body()).contains("서버 오류 C500 (500)", "앱: order-api", "예외: IllegalStateException");
				  });
		}
		assertThat(logs.list).as("CoreExceptionHandler 가 있으면 WARN 없음").isEmpty();
	}

	@Test
	@DisplayName("enabled=true 인데 보낼 채널이 없음 - 기동 실패")
	void enabledWithoutChannel() {
		runner.withPropertyValues("core.notify.error-alert.enabled=true")
			  .run(context -> assertThat(context).hasFailed()
												 .getFailure().rootCause().hasMessageContaining("error-alert.enabled=true"));
	}

	@Test
	@DisplayName("enabled=true 인데 500 알림 채널의 webhook-url 이 비어 있음(비활성) - 기동 실패")
	void enabledWithInactiveChannel() {
		runner.withPropertyValues("core.notify.channels.ops.type=SLACK", "core.notify.error-alert.enabled=true")
			  .run(context -> assertThat(context).hasFailed()
												 .getFailure().rootCause().hasMessageContaining("core.notify.channels.ops.webhook-url"));
	}

	@Test
	@DisplayName("enabled=true 인데 CoreExceptionHandler 빈이 없음(WebFlux 등) - 기동은 되고 WARN 1줄, 웹훅 URL 미노출")
	void warnWithoutExceptionHandler() {
		new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(NotifyInitialize.class, NotifyErrorAlertInitialize.class))
			.withPropertyValues(
				"core.notify.channels.ops.type=SLACK",
				"core.notify.channels.ops.webhook-url=https://hooks.slack.com/services/T000/B000/SECRET",
				"core.notify.error-alert.enabled=true")
			.run(context -> assertThat(context).hasNotFailed().hasSingleBean(ServerErrorListener.class));

		assertThat(logs.list).singleElement().satisfies(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.WARN);
			assertThat(event.getFormattedMessage()).contains("CoreExceptionHandler").doesNotContain("SECRET", "hooks.slack.com");
		});
	}
}
