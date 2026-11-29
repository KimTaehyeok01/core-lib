package com.corelib.notify;

import static org.assertj.core.api.Assertions.assertThat;

import com.corelib.common.exception.ServerError;
import com.corelib.notify.ErrorAlertThrottle.Permit;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ErrorAlertThrottleTest {

	private static final Duration WINDOW = Duration.ofMinutes(5);

	private final FakeClock clock = new FakeClock();

	static final class FakeClock extends Clock {

		private Instant now = Instant.parse("2026-11-29T00:00:00Z");

		void advance(Duration duration) {
			now = now.plus(duration);
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}
	}

	private static Throwable thrownAt(String className, int line) {
		IllegalStateException exception = new IllegalStateException("boom");
		exception.setStackTrace(new StackTraceElement[] {new StackTraceElement(className, "pay", "Order.java", line)});
		return exception;
	}

	private static ServerError error(String code, Throwable exception) {
		return new ServerError(code, 500, exception, "GET", "/api/orders/{id}", Instant.EPOCH);
	}

	@Test
	@DisplayName("같은 에러(코드, 예외 타입, 위치)는 억제 시간 안에 1번만, 시간이 지나면 억제 건수를 싣고 다시 보냄")
	void suppressSameError() {
		ErrorAlertThrottle throttle = new ErrorAlertThrottle(WINDOW, 10, clock);
		ServerError error = error("C500", thrownAt("com.example.OrderService", 42));

		assertThat(throttle.tryAcquire(error)).contains(new Permit(0, 0, clock.instant()));
		clock.advance(Duration.ofMinutes(1));
		assertThat(throttle.tryAcquire(error)).isEmpty();
		assertThat(throttle.tryAcquire(error)).isEmpty();
		assertThat(throttle.tryAcquire(error)).isEmpty();

		clock.advance(Duration.ofMinutes(4));
		assertThat(throttle.tryAcquire(error)).contains(new Permit(3, 0, clock.instant()));
		assertThat(throttle.tryAcquire(error)).isEmpty();
	}

	@Test
	@DisplayName("코드, 예외 타입, 위치 중 하나라도 다르면 다른 에러")
	void differentKeys() {
		ErrorAlertThrottle throttle = new ErrorAlertThrottle(WINDOW, 10, clock);

		assertThat(throttle.tryAcquire(error("C500", thrownAt("com.example.OrderService", 42)))).isPresent();
		assertThat(throttle.tryAcquire(error("PAY_502", thrownAt("com.example.OrderService", 42)))).isPresent();
		assertThat(throttle.tryAcquire(error("C500", thrownAt("com.example.OrderService", 43)))).isPresent();
		assertThat(throttle.tryAcquire(error("C500", new IllegalArgumentException()))).isPresent();
	}

	@Test
	@DisplayName("1분 전역 상한 초과는 미발송(키 미기록) - 다음 발송에 미발송 건수를 싣고, 상한이 풀리면 같은 에러도 바로 보냄")
	void globalLimit() {
		ErrorAlertThrottle throttle = new ErrorAlertThrottle(WINDOW, 2, clock);
		ServerError dropped = error("E3", thrownAt("com.example.A", 1));

		assertThat(throttle.tryAcquire(error("E1", thrownAt("com.example.A", 1)))).isPresent();
		assertThat(throttle.tryAcquire(error("E2", thrownAt("com.example.A", 1)))).isPresent();
		assertThat(throttle.tryAcquire(dropped)).isEmpty();
		assertThat(throttle.tryAcquire(error("E4", thrownAt("com.example.A", 1)))).isEmpty();

		clock.advance(Duration.ofMinutes(1));
		assertThat(throttle.tryAcquire(dropped)).contains(new Permit(0, 2, clock.instant()));
		assertThat(throttle.tryAcquire(error("E4", thrownAt("com.example.A", 1)))).contains(new Permit(0, 0, clock.instant()));
		assertThat(throttle.tryAcquire(error("E5", thrownAt("com.example.A", 1)))).isEmpty();
	}

	@Test
	@DisplayName("키 1000개가 차면 새 에러는 추적 없이 보내고, 만료 키가 생기면 정리 후 다시 추적")
	void keyCapacity() {
		ErrorAlertThrottle throttle = new ErrorAlertThrottle(WINDOW, Integer.MAX_VALUE, clock);
		Throwable exception = thrownAt("com.example.A", 1);
		for (int i = 0; i < ErrorAlertThrottle.MAX_KEYS; i++) {
			assertThat(throttle.tryAcquire(error("E" + i, exception))).isPresent();
		}

		ServerError overflow = error("OVERFLOW", exception);
		assertThat(throttle.tryAcquire(overflow)).isPresent();
		assertThat(throttle.tryAcquire(overflow)).as("추적하지 않아 억제도 없음").isPresent();
		assertThat(throttle.tryAcquire(error("E0", exception))).as("기존 키는 그대로 억제").isEmpty();

		clock.advance(WINDOW);
		ServerError afterCleanup = error("AFTER", exception);
		assertThat(throttle.tryAcquire(afterCleanup)).isPresent();
		assertThat(throttle.tryAcquire(afterCleanup)).as("만료 키 정리 후 추적").isEmpty();
	}

	@Test
	@DisplayName("NOTIFY- 코드(알림 실패 자체)는 항상 제외하고 전역 상한도 쓰지 않음")
	void excludeNotifyCodes() {
		ErrorAlertThrottle throttle = new ErrorAlertThrottle(WINDOW, 1, clock);

		assertThat(throttle.tryAcquire(error("NOTIFY-SEND", thrownAt("com.example.A", 1)))).isEmpty();
		assertThat(throttle.tryAcquire(error("C500", thrownAt("com.example.A", 1)))).contains(new Permit(0, 0, clock.instant()));
	}

	@Test
	@DisplayName("발송 실패로 release - 같은 에러의 억제를 풀고 실어 보낸 억제/미발송 건수를 되돌림, 상한 여유가 있으면 바로 재허가")
	void releaseAfterSendFailure() {
		ErrorAlertThrottle throttle = new ErrorAlertThrottle(WINDOW, 2, clock);
		ServerError error = error("C500", thrownAt("com.example.OrderService", 42));
		assertThat(throttle.tryAcquire(error("E0", thrownAt("com.example.A", 1)))).isPresent();
		assertThat(throttle.tryAcquire(error("E1", thrownAt("com.example.A", 1)))).isPresent();
		assertThat(throttle.tryAcquire(error)).as("분당 상한 2 초과 - 미발송 1").isEmpty();
		clock.advance(Duration.ofMinutes(1));

		Permit failed = throttle.tryAcquire(error).orElseThrow();
		assertThat(failed).isEqualTo(new Permit(0, 1, clock.instant()));
		assertThat(throttle.tryAcquire(error)).as("억제 1").isEmpty();
		throttle.release(error, failed);

		assertThat(throttle.tryAcquire(error)).contains(new Permit(1, 1, clock.instant()));
		assertThat(throttle.tryAcquire(error("E2", thrownAt("com.example.A", 1)))).as("실패한 발송도 분당 상한에 포함").isEmpty();
	}

	@Test
	@DisplayName("release 는 분당 슬롯을 되돌리지 않음 - 상한 1 이면 같은 에러 재시도는 다음 1분 창에서")
	void releaseKeepsMinuteLimit() {
		ErrorAlertThrottle throttle = new ErrorAlertThrottle(WINDOW, 1, clock);
		ServerError error = error("C500", thrownAt("com.example.OrderService", 42));
		Permit failed = throttle.tryAcquire(error).orElseThrow();

		throttle.release(error, failed);

		assertThat(throttle.tryAcquire(error)).as("상한 초과 - 미발송 1").isEmpty();
		assertThat(throttle.tryAcquire(error)).as("상한 초과 - 미발송 2").isEmpty();
		clock.advance(Duration.ofMinutes(1));
		assertThat(throttle.tryAcquire(error)).contains(new Permit(0, 2, clock.instant()));
	}

	@Test
	@DisplayName("키 요소는 200자에서 잘림 - 앞 200자가 같은 코드는 같은 에러")
	void truncateKeyParts() {
		ErrorAlertThrottle throttle = new ErrorAlertThrottle(WINDOW, 10, clock);
		Throwable exception = thrownAt("com.example.A", 1);
		String prefix = "X".repeat(200);

		assertThat(throttle.tryAcquire(error(prefix + "-first", exception))).isPresent();
		assertThat(throttle.tryAcquire(error(prefix + "-second", exception))).isEmpty();
	}

	@Test
	@DisplayName("위치 - 클래스.메서드:라인, 스택이 없거나 예외가 없으면 \"-\"")
	void location() {
		Throwable noStack = new IllegalStateException();
		noStack.setStackTrace(new StackTraceElement[0]);

		assertThat(ErrorAlertThrottle.location(thrownAt("com.example.OrderService", 42))).isEqualTo("com.example.OrderService.pay:42");
		assertThat(ErrorAlertThrottle.location(noStack)).isEqualTo("-");
		assertThat(ErrorAlertThrottle.location(null)).isEqualTo("-");
	}
}
