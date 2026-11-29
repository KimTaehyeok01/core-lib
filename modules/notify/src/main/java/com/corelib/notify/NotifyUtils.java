package com.corelib.notify;

import com.corelib.common.error.CommonErrorCode;
import com.corelib.common.exception.CoreException;
import com.corelib.lang.StringUtils;
import com.corelib.webclient.WebClientUtils;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Slack/Discord 웹훅 알림 - 재시도 없음 (결과불명 재전송은 중복 알림).
 * @implNote 웹훅 URL 은 시크릿 - 로그, 예외에는 채널 이름, 실패 분류, 상태, 예외 단순명만 (예외 메시지에 요청 URL 이 들어 있음)
 */
@Slf4j
public final class NotifyUtils {

	private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cc}\\u2028\\u2029]");

	/** 채널, 기본 채널, 전체 상한을 한 번에 바꾼다 - 발송 중인 스레드가 섞인 조합을 보지 않게 */
	private static volatile Config config;

	private NotifyUtils() {
	}

	/** 기동 시 {@link NotifyInitialize} 가 1회 호출 - 소비자가 직접 부르지 않는다 */
	static void initialize(Map<String, Channel> channels, String defaultChannel, Duration callTimeout) {
		config = new Config(Map.copyOf(channels), defaultChannel, callTimeout);
	}

	/** 기본 채널로 보낸다 - {@link #send(String, NotifyDto.Message)} 와 같은 계약 */
	public static boolean send(NotifyDto.Message message) {
		return send(null, message);
	}

	/**
	 * 동기 발송 (최대 connect + read + 1초). 실패는 WARN 후 false - 어떤 예외도 던지지 않는다.
	 * @param channel 비우면 기본 채널
	 */
	public static boolean send(String channel, NotifyDto.Message message) {
		try {
			sendOrThrow(channel, message);
			return true;
		} catch (RuntimeException e) {
			warnNotSent(e);
			return false;
		}
	}

	/** 기본 채널로 보낸다 - {@link #sendOrThrow(String, NotifyDto.Message)} 와 같은 계약 */
	public static void sendOrThrow(NotifyDto.Message message) {
		sendOrThrow(null, message);
	}

	/**
	 * 동기 발송 (최대 connect + read + 1초), 실패하면 예외.
	 * @param channel 비우면 기본 채널
	 * @throws CoreException BAD_REQUEST(title 공백, level null) / INTERNAL_SERVER(미초기화, 채널 없음/비활성, 이벤트 루프 호출) / NOTIFY-SEND
	 */
	public static void sendOrThrow(String channel, NotifyDto.Message message) {
		Config current = config();
		Channel target = resolve(current, channel, message);
		if (Schedulers.isInNonBlockingThread()) {
			throw new CoreException(CommonErrorCode.INTERNAL_SERVER, "리액티브 이벤트 루프 스레드에서는 동기 발송을 할 수 없습니다 - sendAsync 사용")
				.addErrorLogData("channel", target.name());
		}
		try {
			post(target, message).timeout(current.callTimeout()).block();
		} catch (RuntimeException e) {
			throw failure(target, e);
		}
	}

	/** 기본 채널로 보낸다 - {@link #sendAsync(String, NotifyDto.Message)} 와 같은 계약 */
	public static Mono<Boolean> sendAsync(NotifyDto.Message message) {
		return sendAsync(null, message);
	}

	/**
	 * 비동기 발송 - 콜드 Mono 라 구독(subscribe)해야 보낸다. 실패는 에러 신호 없이 WARN 후 false.
	 * @param channel 비우면 기본 채널
	 */
	public static Mono<Boolean> sendAsync(String channel, NotifyDto.Message message) {
		return Mono.defer(() -> {
			Config current = config();
			Channel target = resolve(current, channel, message);
			return post(target, message)
				.timeout(current.callTimeout())
				.onErrorMap(e -> failure(target, e))
				.thenReturn(true);
		}).onErrorResume(e -> {
			warnNotSent(e);
			return Mono.just(false);
		});
	}

	private static Channel resolve(Config current, String channel, NotifyDto.Message message) {
		if (message == null || message.getLevel() == null || StringUtils.isBlank(message.getTitle())) {
			throw new CoreException(CommonErrorCode.BAD_REQUEST, "알림 제목(title)과 레벨(level)이 필요합니다.");
		}
		String name = StringUtils.isBlank(channel) ? current.defaultChannel() : channel;
		if (name == null) {
			throw new CoreException(CommonErrorCode.INTERNAL_SERVER, "기본 알림 채널이 없습니다 - core.notify.default-channel 지정 또는 채널 이름을 넘겨 호출");
		}
		Channel target = current.channels().get(name);
		if (target == null) {
			throw new CoreException(CommonErrorCode.INTERNAL_SERVER, "없는 알림 채널입니다 - core.notify.channels 확인")
				.addErrorLogData("channel", name);
		}
		if (target.client() == null) {
			throw new CoreException(CommonErrorCode.INTERNAL_SERVER, "비활성 알림 채널입니다 - webhook-url 미설정")
				.addErrorLogData("channel", name);
		}
		return target;
	}

	private static Mono<String> post(Channel target, NotifyDto.Message message) {
		return WebClientUtils.post(target.client(), "", null, NotifyFormatter.payload(target.type(), message), String.class);
	}

	/** 원인 예외는 연결하지 않음 - WebClientResponseException 메시지와 스택에 웹훅 URL 이 들어 있음 */
	private static CoreException failure(Channel target, Throwable error) {
		Integer status = null;
		Throwable root = error;
		for (Throwable cause = error; cause != null; cause = cause.getCause()) {
			if (status == null && cause instanceof WebClientResponseException response) {
				status = response.getStatusCode().value();
			}
			root = cause;
		}
		return new CoreException(NotifyError.SEND_FAILED, "알림 발송에 실패했습니다.")
			.addErrorLogData("channel", target.name())
			.addErrorLogData("type", target.type())
			.addErrorLogData("failureType", WebClientUtils.classify(error))
			.addErrorLogData("status", status == null ? "-" : status)
			.addErrorLogData("exception", root.getClass().getSimpleName());
	}

	/** errorLogData 의 channel 은 호출자가 넘긴 값 - 제어문자를 '_' 로 바꾸고 값마다 200자에서 잘라 로그 위조를 막는다 */
	private static void warnNotSent(Throwable e) {
		if (e instanceof CoreException core) {
			Map<String, String> data = new LinkedHashMap<>();
			core.getErrorLogData().forEach((key, value) -> {
				String text = String.valueOf(value);
				String cut = StringUtils.truncate(text, 200);
				data.put(key, CONTROL_CHARS.matcher(cut).replaceAll("_") + (cut.length() < text.length() ? "..." : ""));
			});
			log.warn("알림 미발송 - code={}, message={}, data={}", core.getErrorCode().code(), core.getMessage(), data);
		} else {
			log.warn("알림 미발송 - exception={}", e.getClass().getSimpleName());
		}
	}

	private static Config config() {
		Config current = config;
		if (current == null) {
			throw new CoreException(CommonErrorCode.INTERNAL_SERVER, "NotifyUtils 미초기화 - notify 자동설정(NotifyInitialize) 확인");
		}
		return current;
	}

	/** 웹훅 URL 은 client 의 baseUrl 에만 - toString 에 client 를 넣지 않는다. client 가 null 이면 비활성 채널 */
	record Channel(String name, NotifyChannelType type, WebClient client) {

		@Override
		public String toString() {
			return "Channel[name=" + name + ", type=" + type + ", active=" + (client != null) + "]";
		}
	}

	/** 기동 시 정해지는 발송 설정 - 불변 */
	private record Config(Map<String, Channel> channels, String defaultChannel, Duration callTimeout) {
	}
}
