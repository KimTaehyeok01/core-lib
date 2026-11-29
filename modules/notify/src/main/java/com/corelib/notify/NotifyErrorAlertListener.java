package com.corelib.notify;

import com.corelib.common.exception.ServerError;
import com.corelib.common.exception.ServerErrorListener;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;

/** 500 자동 알림 - 본문에 스택, errorLogData, 요청 본문/쿼리/헤더는 넣지 않는다. 예외 메시지는 include-message 일 때만 */
@Slf4j
final class NotifyErrorAlertListener implements ServerErrorListener {

	private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cc}\\u2028\\u2029]");

	private final ErrorAlertThrottle throttle;
	private final String channel;
	private final String applicationName;
	private final boolean isIncludeMessage;

	NotifyErrorAlertListener(ErrorAlertThrottle throttle, String channel, String applicationName, boolean isIncludeMessage) {
		this.throttle = throttle;
		this.channel = channel;
		this.applicationName = applicationName;
		this.isIncludeMessage = isIncludeMessage;
	}

	@Override
	public void onServerError(ServerError error) {
		try {
			Optional<ErrorAlertThrottle.Permit> permit = throttle.tryAcquire(error);
			if (permit.isEmpty()) {
				return;
			}
			Throwable exception = error.exception();
			NotifyDto.Message.MessageBuilder message = NotifyDto.Message.builder()
				.level(NotifyDto.Level.ERROR)
				.title("서버 오류 " + error.errorCode() + " (" + error.status() + ")")
				.field("앱", applicationName)
				.field("예외", exception == null ? "-" : exception.getClass().getSimpleName())
				.field("위치", ErrorAlertThrottle.location(exception))
				.field("요청", "-".equals(error.httpMethod()) ? "-" : error.httpMethod() + " " + error.pathPattern())
				.field("시각", error.occurredAt().truncatedTo(ChronoUnit.SECONDS).atZone(ZoneId.systemDefault()).toOffsetDateTime().toString());
			if (isIncludeMessage) {
				String text = exception == null ? null : exception.getMessage();
				// 200자 절단은 NotifyFormatter 의 필드 값 상한이 맡는다
				message.field("메시지", text == null ? "-" : CONTROL_CHARS.matcher(text).replaceAll(" "));
			}
			if (permit.get().suppressedCount() > 0) {
				message.field("억제", "같은 에러 " + permit.get().suppressedCount() + "건");
			}
			if (permit.get().droppedCount() > 0) {
				message.field("미발송", "분당 상한 초과 " + permit.get().droppedCount() + "건");
			}
			NotifyUtils.sendAsync(channel, message.build())
				.doOnNext(isSent -> {
					if (!isSent) {
						throttle.release(error, permit.get());
					}
				})
				.subscribe();
		} catch (RuntimeException e) {
			log.warn("500 알림 처리 실패 - exception={}", e.getClass().getSimpleName());
		}
	}
}
