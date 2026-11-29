package com.corelib.common.exception;

/**
 * 5xx 응답 직전 CoreExceptionHandler 가 통지하는 확장 지점 - 빈으로 등록하면 Sentry, 알림 등 연결 가능.
 * @implNote 요청 스레드에서 호출 - 즉시 반환, 블로킹 I/O 금지 (느린 작업은 비동기로 넘길 것)
 * @implNote 던진 RuntimeException 은 WARN 후 무시, 응답에 영향 없음
 */
@FunctionalInterface
public interface ServerErrorListener {

	void onServerError(ServerError error);
}
