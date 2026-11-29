package com.corelib.common.exception;

import java.time.Instant;

/**
 * ServerErrorListener 에 넘기는 5xx 정보 - 경로는 원본 URI, 쿼리 대신 매핑 패턴만 (경로 변수, 쿼리의 개인정보 차단).
 * @param httpMethod 요청 컨텍스트가 없으면 "-"
 * @param pathPattern 매핑 패턴 (예: /api/orders/{id}), 요청 컨텍스트나 매핑이 없으면 "-"
 */
public record ServerError(String errorCode, int status, Throwable exception, String httpMethod, String pathPattern, Instant occurredAt) {
}
