package com.corelib.notify;

import com.corelib.common.error.CommonErrorCode;
import com.corelib.common.exception.CoreException;
import com.corelib.common.util.UrlUtils;
import com.corelib.lang.StringUtils;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** core.notify.* - webhook-url 은 시크릿: 리터럴 금지, {@code ${ENV}} 로만 주입. 로그, 예외, toString 출력 금지 */
@Getter
@Setter
@ConfigurationProperties("core.notify")
public class NotifyProperty {

	public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(2);
	public static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(5);
	public static final Duration DEFAULT_SUPPRESS_WINDOW = Duration.ofMinutes(5);
	public static final int DEFAULT_MAX_PER_MINUTE = 10;

	/** 비우면 채널이 1개일 때 그 채널, 2개 이상이면 기본 채널 없음 (채널 이름을 지정한 호출만 가능) */
	private String defaultChannel;

	private Duration connectTimeout = DEFAULT_CONNECT_TIMEOUT;

	private Duration readTimeout = DEFAULT_READ_TIMEOUT;

	/** core.notify.channels.{name}.* - 이름은 호출, default-channel, error-alert.channel 에서 쓰는 키 */
	private final Map<String, Channel> channels = new LinkedHashMap<>();

	private final ErrorAlert errorAlert = new ErrorAlert();

	/** core.notify.channels.{name}.* */
	@Getter
	@Setter
	public static class Channel {

		private NotifyChannelType type;

		/** https 만 허용 (로컬 테스트 서버만 http). 비우면 채널 비활성 - 기동은 되고 호출 시 미발송 */
		private String webhookUrl;
	}

	/** core.notify.error-alert.* - 500 자동 알림 */
	@Getter
	@Setter
	public static class ErrorAlert {

		private boolean enabled = false;

		/** 비우면 기본 채널 */
		private String channel;

		/** 같은 에러(코드, 예외 타입, 발생 위치)를 다시 알리지 않는 시간 */
		private Duration suppressWindow = DEFAULT_SUPPRESS_WINDOW;

		/** 인스턴스 전체 분당 알림 상한 */
		private int maxPerMinute = DEFAULT_MAX_PER_MINUTE;

		/** 예외 메시지 포함 여부 - 200자 절단, 제어문자 치환 */
		private boolean includeMessage = false;
	}

	/**
	 * 기동 시 설정 검사 - 예외 메시지에 webhook-url 값은 넣지 않는다.
	 * @throws CoreException INTERNAL_SERVER (type 누락, https 아닌 URL, 없는 채널 이름, timeout/억제 시간 1초 미만,
	 *         분당 상한 < 1, 500 알림 채널 없음/비활성)
	 */
	public void validate() {
		requireAtLeastOneSecond(connectTimeout, "core.notify.connect-timeout", "2s");
		requireAtLeastOneSecond(readTimeout, "core.notify.read-timeout", "5s");
		channels.forEach((name, channel) -> {
			if (channel.getType() == null) {
				throw new CoreException(CommonErrorCode.INTERNAL_SERVER, "core.notify.channels." + name + ".type 이 없습니다 (SLACK, DISCORD).");
			}
			if (StringUtils.isNotBlank(channel.getWebhookUrl()) && !UrlUtils.isHttpsOrLoopback(channel.getWebhookUrl())) {
				throw new CoreException(CommonErrorCode.INTERNAL_SERVER,
					"core.notify.channels." + name + ".webhook-url 은 https:// 여야 합니다 (로컬 테스트 서버만 http 허용).");
			}
		});
		if (StringUtils.isNotBlank(defaultChannel) && !channels.containsKey(defaultChannel)) {
			throw new CoreException(CommonErrorCode.INTERNAL_SERVER, "core.notify.default-channel 이 channels 에 없는 이름입니다: " + defaultChannel);
		}
		if (StringUtils.isNotBlank(errorAlert.getChannel()) && !channels.containsKey(errorAlert.getChannel())) {
			throw new CoreException(CommonErrorCode.INTERNAL_SERVER, "core.notify.error-alert.channel 이 channels 에 없는 이름입니다: " + errorAlert.getChannel());
		}
		requireAtLeastOneSecond(errorAlert.getSuppressWindow(), "core.notify.error-alert.suppress-window", "5m");
		if (errorAlert.getMaxPerMinute() < 1) {
			throw new CoreException(CommonErrorCode.INTERNAL_SERVER, "core.notify.error-alert.max-per-minute 는 1 이상이어야 합니다.");
		}
		if (!errorAlert.isEnabled()) {
			return;
		}
		String alertChannel = resolvedErrorAlertChannel();
		if (alertChannel == null) {
			throw new CoreException(CommonErrorCode.INTERNAL_SERVER,
				"core.notify.error-alert.enabled=true 인데 보낼 채널이 없습니다 (error-alert.channel 또는 default-channel 지정).");
		}
		if (StringUtils.isBlank(channels.get(alertChannel).getWebhookUrl())) {
			throw new CoreException(CommonErrorCode.INTERNAL_SERVER, "core.notify.error-alert.enabled=true 인데 500 알림 채널이 비활성입니다 "
				+ "(core.notify.channels." + alertChannel + ".webhook-url 미설정).");
		}
	}

	/** @return default-channel, 비었고 채널이 1개면 그 이름, 아니면 null */
	String resolvedDefaultChannel() {
		if (StringUtils.isNotBlank(defaultChannel)) {
			return defaultChannel;
		}
		return channels.size() == 1 ? channels.keySet().iterator().next() : null;
	}

	/** @return error-alert.channel, 비었으면 기본 채널 (없으면 null) */
	String resolvedErrorAlertChannel() {
		return StringUtils.isNotBlank(errorAlert.getChannel()) ? errorAlert.getChannel() : resolvedDefaultChannel();
	}

	/** 동기 호출 .block() 전체 상한 = 연결 + 읽기 + 여유 1초 (읽기 timeout 은 read 마다 다시 걸려 느린 응답이 이어지면 끝나지 않음) */
	Duration callTimeout() {
		return connectTimeout.plus(readTimeout).plus(Duration.ofSeconds(1));
	}

	private static void requireAtLeastOneSecond(Duration value, String key, String example) {
		if (value == null || value.compareTo(Duration.ofSeconds(1)) < 0) {
			throw new CoreException(CommonErrorCode.INTERNAL_SERVER,
				key + " 는 1초 이상이어야 합니다 - 단위 없는 숫자는 밀리초, " + example + " 처럼 단위를 붙입니다.");
		}
	}
}
