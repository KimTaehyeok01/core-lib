package com.corelib.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.corelib.common.error.CommonErrorCode;
import com.corelib.common.exception.CoreException;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class NotifyPropertyTest {

	private static NotifyProperty.Channel channel(NotifyChannelType type, String webhookUrl) {
		NotifyProperty.Channel channel = new NotifyProperty.Channel();
		channel.setType(type);
		channel.setWebhookUrl(webhookUrl);
		return channel;
	}

	private static NotifyProperty withChannels(String... names) {
		NotifyProperty property = new NotifyProperty();
		for (String name : names) {
			property.getChannels().put(name, channel(NotifyChannelType.SLACK, "https://hooks.slack.com/services/" + name));
		}
		return property;
	}

	private static void assertInvalid(NotifyProperty property, String messagePart) {
		assertThatThrownBy(property::validate)
			.isInstanceOfSatisfying(CoreException.class, e -> {
				assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.INTERNAL_SERVER);
				assertThat(e.getMessage()).contains(messagePart);
			});
	}

	private static NotifyProperty bind(Map<String, String> yml) {
		return new Binder(new MapConfigurationPropertySource(yml)).bind("core.notify", NotifyProperty.class).get();
	}

	@Test
	@DisplayName("기본값 - timeout 2s/5s, error-alert 꺼짐, 억제 5m, 분당 10, 메시지 미포함, 채널 없음도 validate 통과")
	void defaults() {
		NotifyProperty property = new NotifyProperty();

		assertThat(property.getConnectTimeout()).isEqualTo(Duration.ofSeconds(2));
		assertThat(property.getReadTimeout()).isEqualTo(Duration.ofSeconds(5));
		assertThat(property.getChannels()).isEmpty();
		assertThat(property.getErrorAlert().isEnabled()).isFalse();
		assertThat(property.getErrorAlert().getSuppressWindow()).isEqualTo(Duration.ofMinutes(5));
		assertThat(property.getErrorAlert().getMaxPerMinute()).isEqualTo(10);
		assertThat(property.getErrorAlert().isIncludeMessage()).isFalse();
		assertThatCode(property::validate).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("yml 키(kebab-case) 바인딩")
	void binding() {
		Map<String, String> yml = Map.of(
			"core.notify.default-channel", "ops",
			"core.notify.connect-timeout", "1s",
			"core.notify.channels.ops.type", "SLACK",
			"core.notify.channels.ops.webhook-url", "https://hooks.slack.com/services/T/B/X",
			"core.notify.channels.dev.type", "DISCORD",
			"core.notify.error-alert.enabled", "true",
			"core.notify.error-alert.channel", "ops",
			"core.notify.error-alert.suppress-window", "1m",
			"core.notify.error-alert.max-per-minute", "3",
			"core.notify.error-alert.include-message", "true");

		NotifyProperty property = new Binder(new MapConfigurationPropertySource(yml)).bind("core.notify", NotifyProperty.class).get();

		assertThat(property.getDefaultChannel()).isEqualTo("ops");
		assertThat(property.getConnectTimeout()).isEqualTo(Duration.ofSeconds(1));
		assertThat(property.getChannels()).containsOnlyKeys("ops", "dev");
		assertThat(property.getChannels().get("ops").getType()).isEqualTo(NotifyChannelType.SLACK);
		assertThat(property.getChannels().get("ops").getWebhookUrl()).isEqualTo("https://hooks.slack.com/services/T/B/X");
		assertThat(property.getChannels().get("dev").getType()).isEqualTo(NotifyChannelType.DISCORD);
		assertThat(property.getChannels().get("dev").getWebhookUrl()).isNull();
		assertThat(property.getErrorAlert().isEnabled()).isTrue();
		assertThat(property.getErrorAlert().getChannel()).isEqualTo("ops");
		assertThat(property.getErrorAlert().getSuppressWindow()).isEqualTo(Duration.ofMinutes(1));
		assertThat(property.getErrorAlert().getMaxPerMinute()).isEqualTo(3);
		assertThat(property.getErrorAlert().isIncludeMessage()).isTrue();
		assertThatCode(property::validate).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("채널 type 누락 - 기동 실패")
	void missingType() {
		NotifyProperty property = new NotifyProperty();
		property.getChannels().put("ops", channel(null, "https://hooks.slack.com/services/T/B/X"));

		assertInvalid(property, "core.notify.channels.ops.type");
	}

	@Test
	@DisplayName("https 가 아닌 webhook-url - 기동 실패, 예외 메시지에 URL 미포함")
	void rejectNonHttpsUrl() {
		NotifyProperty property = new NotifyProperty();
		property.getChannels().put("ops", channel(NotifyChannelType.SLACK, "http://hooks.example.com/services/SECRET-PATH"));

		assertInvalid(property, "core.notify.channels.ops.webhook-url");
		assertThatThrownBy(property::validate).message().doesNotContain("hooks.example.com", "SECRET-PATH");
	}

	@Test
	@DisplayName("https, 루프백 http, 빈 값(채널 비활성)은 통과")
	void acceptUrls() {
		NotifyProperty property = new NotifyProperty();
		property.getChannels().put("https", channel(NotifyChannelType.SLACK, "https://hooks.slack.com/services/T/B/X"));
		property.getChannels().put("loopback", channel(NotifyChannelType.DISCORD, "http://localhost:8121/fake-webhook/discord"));
		property.getChannels().put("blank", channel(NotifyChannelType.SLACK, ""));
		property.getChannels().put("missing", channel(NotifyChannelType.DISCORD, null));
		property.setDefaultChannel("https");

		assertThatCode(property::validate).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("default-channel, error-alert.channel 이 없는 이름 - 기동 실패")
	void unknownChannelName() {
		NotifyProperty unknownDefault = withChannels("ops");
		unknownDefault.setDefaultChannel("opz");
		assertInvalid(unknownDefault, "core.notify.default-channel");

		NotifyProperty unknownAlert = withChannels("ops");
		unknownAlert.getErrorAlert().setChannel("alerts");
		assertInvalid(unknownAlert, "core.notify.error-alert.channel");
	}

	@Test
	@DisplayName("suppress-window <= 0 또는 null, max-per-minute < 1 - 기동 실패")
	void invalidThrottle() {
		for (Duration window : new Duration[] {Duration.ZERO, Duration.ofSeconds(-1), null}) {
			NotifyProperty property = new NotifyProperty();
			property.getErrorAlert().setSuppressWindow(window);
			assertInvalid(property, "suppress-window");
		}

		NotifyProperty property = new NotifyProperty();
		property.getErrorAlert().setMaxPerMinute(0);
		assertInvalid(property, "max-per-minute");
	}

	@Test
	@DisplayName("connect-timeout, read-timeout 이 null 또는 0 이하 - 기동 실패 / callTimeout = 연결 + 읽기 + 1초")
	void timeouts() {
		NotifyProperty zeroConnect = new NotifyProperty();
		zeroConnect.setConnectTimeout(Duration.ZERO);
		assertInvalid(zeroConnect, "core.notify.connect-timeout");

		NotifyProperty nullRead = new NotifyProperty();
		nullRead.setReadTimeout(null);
		assertInvalid(nullRead, "core.notify.read-timeout");

		assertThat(new NotifyProperty().callTimeout()).isEqualTo(Duration.ofSeconds(8));
	}

	@Test
	@DisplayName("error-alert 켰는데 보낼 채널이 없음 - 기동 실패, 기본 채널이 있으면 통과")
	void errorAlertNeedsChannel() {
		NotifyProperty noTarget = withChannels("ops", "dev");
		noTarget.getErrorAlert().setEnabled(true);
		assertInvalid(noTarget, "error-alert.enabled=true");

		NotifyProperty singleChannel = withChannels("ops");
		singleChannel.getErrorAlert().setEnabled(true);
		assertThatCode(singleChannel::validate).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("error-alert 켰는데 500 알림 채널의 webhook-url 이 비어 있음(비활성) - 기동 실패, 메시지에 채널 이름과 키만")
	void errorAlertChannelInactive() {
		NotifyProperty property = withChannels("ops");
		property.getChannels().put("dev", channel(NotifyChannelType.DISCORD, " "));
		property.setDefaultChannel("ops");
		property.getErrorAlert().setEnabled(true);
		property.getErrorAlert().setChannel("dev");

		assertInvalid(property, "core.notify.channels.dev.webhook-url");
		assertThatThrownBy(property::validate).message().doesNotContain("hooks.slack.com", "https://");

		property.getErrorAlert().setEnabled(false);
		assertThatCode(property::validate).as("error-alert 꺼짐 - 비활성 채널 허용").doesNotThrowAnyException();
	}

	@Test
	@DisplayName("suppress-window, connect-timeout, read-timeout 이 1초 미만(단위 없는 숫자는 밀리초) - 기동 실패, 메시지에 단위 예시")
	void subSecondDurations() {
		NotifyProperty suppress = bind(Map.of("core.notify.error-alert.suppress-window", "300"));
		assertThat(suppress.getErrorAlert().getSuppressWindow()).isEqualTo(Duration.ofMillis(300));
		assertInvalid(suppress, "core.notify.error-alert.suppress-window");
		assertInvalid(suppress, "5m");

		NotifyProperty connect = bind(Map.of("core.notify.connect-timeout", "500"));
		assertInvalid(connect, "core.notify.connect-timeout");
		assertInvalid(connect, "2s");

		NotifyProperty read = bind(Map.of("core.notify.read-timeout", "999ms"));
		assertInvalid(read, "core.notify.read-timeout");
		assertInvalid(read, "5s");

		NotifyProperty oneSecond = new NotifyProperty();
		oneSecond.setConnectTimeout(Duration.ofSeconds(1));
		oneSecond.setReadTimeout(Duration.ofSeconds(1));
		oneSecond.getErrorAlert().setSuppressWindow(Duration.ofSeconds(1));
		assertThatCode(oneSecond::validate).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("기본 채널 - 지정값 > 채널 1개면 그 채널 > 없음(null)")
	void resolvedDefaultChannel() {
		NotifyProperty explicit = withChannels("ops", "dev");
		explicit.setDefaultChannel("dev");
		assertThat(explicit.resolvedDefaultChannel()).isEqualTo("dev");

		assertThat(withChannels("ops").resolvedDefaultChannel()).isEqualTo("ops");
		assertThat(withChannels("ops", "dev").resolvedDefaultChannel()).isNull();
		assertThat(withChannels().resolvedDefaultChannel()).isNull();
	}

	@Test
	@DisplayName("500 알림 채널 - error-alert.channel > 기본 채널")
	void resolvedErrorAlertChannel() {
		NotifyProperty explicit = withChannels("ops", "dev");
		explicit.setDefaultChannel("ops");
		explicit.getErrorAlert().setChannel("dev");
		assertThat(explicit.resolvedErrorAlertChannel()).isEqualTo("dev");

		NotifyProperty fallback = withChannels("ops", "dev");
		fallback.setDefaultChannel("ops");
		assertThat(fallback.resolvedErrorAlertChannel()).isEqualTo("ops");
	}
}
