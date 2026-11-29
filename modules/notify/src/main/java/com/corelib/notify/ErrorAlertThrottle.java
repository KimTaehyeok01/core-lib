package com.corelib.notify;

import com.corelib.common.exception.ServerError;
import com.corelib.lang.StringUtils;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 500 알림 폭주 방지 (인메모리, 인스턴스 로컬) - 같은 에러는 suppress-window 에 1번, 전체는 1분 고정창에 max-per-minute 번.
 * @implNote 억제, 미발송 건수는 다음 발송에 동봉 - 스케줄러가 없어 다시 발생하지 않으면 버려진다
 */
final class ErrorAlertThrottle {

	static final int MAX_KEYS = 1000;

	private static final int KEY_PART_MAX_LENGTH = 200;

	private final Duration suppressWindow;
	private final int maxPerMinute;
	private final Clock clock;
	private final Map<String, Entry> entries = new HashMap<>();
	private Instant minuteStart;
	private int sentInMinute;
	private long droppedCount;

	ErrorAlertThrottle(Duration suppressWindow, int maxPerMinute) {
		this(suppressWindow, maxPerMinute, Clock.systemUTC());
	}

	ErrorAlertThrottle(Duration suppressWindow, int maxPerMinute, Clock clock) {
		this.suppressWindow = suppressWindow;
		this.maxPerMinute = maxPerMinute;
		this.clock = clock;
	}

	/** @return 보내도 되면 직전까지 쌓인 억제/미발송 건수, 아니면 empty (NOTIFY- 코드는 항상 empty - 알림 실패의 재알림 루프 차단) */
	synchronized Optional<Permit> tryAcquire(ServerError error) {
		String code = String.valueOf(error.errorCode());
		if (code.startsWith("NOTIFY-")) {
			return Optional.empty();
		}
		Instant now = clock.instant();
		String key = key(error);

		Entry entry = entries.get(key);
		if (entry != null && now.isBefore(entry.suppressUntil)) {
			entry.suppressedCount++;
			return Optional.empty();
		}
		if (minuteStart == null || !now.isBefore(minuteStart.plus(Duration.ofMinutes(1)))) {
			minuteStart = now;
			sentInMinute = 0;
		}
		// 상한 초과는 키를 기록하지 않음 - 상한이 풀린 뒤 같은 에러가 다시 나면 바로 보낸다
		if (sentInMinute >= maxPerMinute) {
			droppedCount++;
			return Optional.empty();
		}
		sentInMinute++;
		Permit permit = new Permit(entry == null ? 0 : entry.suppressedCount, droppedCount, now);
		droppedCount = 0;
		if (entry != null) {
			entry.suppressUntil = now.plus(suppressWindow);
			entry.suppressedCount = 0;
			return Optional.of(permit);
		}
		if (entries.size() >= MAX_KEYS) {
			entries.values().removeIf(expired -> !now.isBefore(expired.suppressUntil));
		}
		// 정리 후에도 꽉 차면 이 키는 추적하지 않음 (전역 상한만 적용)
		if (entries.size() < MAX_KEYS) {
			entries.put(key, new Entry(now.plus(suppressWindow)));
		}
		return Optional.of(permit);
	}

	/**
	 * 발송 실패한 허가의 같은 에러 억제를 풀고 실어 보낸 억제/미발송 건수를 복구. 분당 슬롯은 되돌리지 않는다.
	 * @implNote 슬롯까지 되돌리면 빨리 실패하는 웹훅(연결 거부)에서 분당 상한이 무력화. 그새 다시 허가된 억제는 유지
	 */
	synchronized void release(ServerError error, Permit permit) {
		Entry entry = entries.get(key(error));
		if (entry != null) {
			entry.suppressedCount += permit.suppressedCount();
			if (entry.suppressUntil.equals(permit.acquiredAt().plus(suppressWindow))) {
				entry.suppressUntil = permit.acquiredAt();
			}
		}
		droppedCount += permit.droppedCount();
	}

	private static String key(ServerError error) {
		String code = String.valueOf(error.errorCode());
		String exceptionType = error.exception() == null ? "-" : error.exception().getClass().getName();
		return StringUtils.truncate(code, KEY_PART_MAX_LENGTH) + "|" + StringUtils.truncate(exceptionType, KEY_PART_MAX_LENGTH)
			+ "|" + location(error.exception());
	}

	/** @return 예외가 던져진 위치 "클래스.메서드:라인" (200자 절단), 스택이 없으면 "-" */
	static String location(Throwable exception) {
		StackTraceElement[] stackTrace = exception == null ? new StackTraceElement[0] : exception.getStackTrace();
		if (stackTrace.length == 0) {
			return "-";
		}
		StackTraceElement top = stackTrace[0];
		return StringUtils.truncate(top.getClassName() + "." + top.getMethodName() + ":" + top.getLineNumber(), KEY_PART_MAX_LENGTH);
	}

	/** 다음 알림에 실을 건수 - 직전 억제 시간 동안 같은 에러 억제 수, 분당 상한 초과로 못 보낸 수 / 허가 시각 (release 판단용) */
	record Permit(long suppressedCount, long droppedCount, Instant acquiredAt) {
	}

	private static final class Entry {

		private Instant suppressUntil;
		private long suppressedCount;

		private Entry(Instant suppressUntil) {
			this.suppressUntil = suppressUntil;
		}
	}
}
