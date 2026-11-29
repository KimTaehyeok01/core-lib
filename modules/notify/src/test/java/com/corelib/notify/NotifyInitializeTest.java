package com.corelib.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.corelib.common.error.CommonErrorCode;
import com.corelib.common.exception.CoreException;
import com.corelib.common.startup.StartupReport;
import com.corelib.notify.NotifyDto.Message;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class NotifyInitializeTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withConfiguration(AutoConfigurations.of(NotifyInitialize.class, NotifyStartupReport.class));

	@Test
	@DisplayName("설정 없음 - 기동은 되고 기동 안내는 미초기화(넣을 설정 이름), 호출은 기본 채널 없음")
	void noChannels() {
		runner.run(context -> {
			assertThat(context).hasNotFailed();
			StartupReport report = context.getBean(NotifyStartupReport.class).report();
			assertThat(report.isReady()).isFalse();
			assertThat(report.getDetail()).contains("core.notify.channels");
			assertThat(NotifyUtils.send(Message.info("t", null))).isFalse();
		});
	}

	@Test
	@DisplayName("채널 설정 - 기동 안내에 채널=타입(scheme://host/***), 비활성, 기본 채널, error-alert, timeout. 웹훅 경로 없음")
	void ready() {
		runner.withPropertyValues(
				"core.notify.default-channel=ops",
				"core.notify.channels.ops.type=SLACK",
				"core.notify.channels.ops.webhook-url=https://hooks.slack.com/services/T000/B000/SECRET-PATH",
				"core.notify.channels.local.type=DISCORD",
				"core.notify.channels.local.webhook-url=http://localhost:8121/fake-webhook/discord",
				"core.notify.channels.dev.type=DISCORD")
			  .run(context -> {
				  StartupReport report = context.getBean(NotifyStartupReport.class).report();
				  assertThat(report.isReady()).isTrue();
				  assertThat(report.getDetail())
					  .contains("ops=SLACK(https://hooks.slack.com/***)", "local=DISCORD(http://localhost:8121/***)", "dev=DISCORD(비활성)",
						  "기본 채널=ops", "error-alert=off", "timeout=2s/5s")
					  .doesNotContain("SECRET-PATH", "/services/", "fake-webhook");
				  assertThatThrownBy(() -> NotifyUtils.sendOrThrow("dev", Message.info("t", null)))
					  .isInstanceOfSatisfying(CoreException.class,
						  e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.INTERNAL_SERVER))
					  .hasMessageContaining("비활성");
			  });
	}

	@Test
	@DisplayName("https 아닌 webhook-url - 기동 실패, 설정 키 이름만 담고 URL 은 미포함")
	void invalid() {
		runner.withPropertyValues(
				"core.notify.channels.ops.type=SLACK",
				"core.notify.channels.ops.webhook-url=http://hooks.example.com/services/SECRET-PATH")
			  .run(context -> assertThat(context).hasFailed()
												 .getFailure().rootCause()
												 .hasMessageContaining("core.notify.channels.ops.webhook-url")
												 .hasMessageNotContaining("SECRET-PATH"));
	}

	@Test
	@DisplayName("모든 채널이 비활성 - 기동은 되고 기동 안내는 미초기화")
	void allInactive() {
		runner.withPropertyValues("core.notify.channels.ops.type=SLACK", "core.notify.channels.ops.webhook-url=")
			  .run(context -> {
				  assertThat(context).hasNotFailed();
				  assertThat(context.getBean(NotifyStartupReport.class).report().isReady()).isFalse();
			  });
	}
}
