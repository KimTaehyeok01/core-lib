package com.corelib.common.exception;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.corelib.common.error.CommonErrorCode;
import com.corelib.common.error.ErrorCode;
import com.corelib.common.response.ApiResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

class CoreExceptionHandlerTest {

	private final CoreExceptionHandler handler = new CoreExceptionHandler();
	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

	@BeforeEach
	void attachLog() {
		logs.start();
		handlerLogger().addAppender(logs);
	}

	@AfterEach
	void detachLog() {
		handlerLogger().detachAppender(logs);
	}

	@AfterEach
	void resetRequest() {
		RequestContextHolder.resetRequestAttributes();
	}

	private static Logger handlerLogger() {
		return (Logger) LoggerFactory.getLogger(CoreExceptionHandler.class);
	}

	private static CoreExceptionHandler handlerWith(ServerErrorListener... listeners) {
		DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
		for (int i = 0; i < listeners.length; i++) {
			beanFactory.registerSingleton("listener" + i, listeners[i]);
		}
		return new CoreExceptionHandler(beanFactory.getBeanProvider(ServerErrorListener.class));
	}

	private static void bindRequest(String method, String uri, String bestMatchingPattern) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
		if (bestMatchingPattern != null) {
			request.setAttribute("org.springframework.web.servlet.HandlerMapping.bestMatchingPattern", bestMatchingPattern);
		}
		RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
	}

	static class FailingListener implements ServerErrorListener {

		@Override
		public void onServerError(ServerError error) {
			throw new IllegalStateException("https://hooks.slack.com/services/T000/B000/secret");
		}
	}

	@Test
	@DisplayName("4xx CoreException - 상세 메시지를 그대로 응답, WARN 로그")
	void clientCoreException() {
		ResponseEntity<ApiResponse<Void>> response = handler.handleCore(new CoreException(CommonErrorCode.NOT_FOUND, "상품을 찾을 수 없습니다."));

		assertThat(response.getStatusCode().value()).isEqualTo(404);
		assertThat(response.getBody().getCode()).isEqualTo("C404");
		assertThat(response.getBody().getMessage()).isEqualTo("상품을 찾을 수 없습니다.");
		assertThat(logs.list).singleElement().satisfies(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.WARN);
			assertThat(event.getThrowableProxy()).isNull();
		});
	}

	@Test
	@DisplayName("5xx CoreException - 응답 메시지는 공통 INTERNAL_SERVER 로 고정(코드/상태 유지), 상세·원인 예외는 ERROR 로그로만")
	void serverCoreException() {
		ErrorCode upstream = ErrorCode.of("PAY_502", "결제사 응답 오류입니다.", 502);
		CoreException e = new CoreException(upstream, "payment.kspay.base-url 미설정 (internal-host:8443)", new IllegalStateException("connection reset"))
			.addErrorLogData("tid", "T-1");

		ResponseEntity<ApiResponse<Void>> response = handler.handleCore(e);

		assertThat(response.getStatusCode().value()).isEqualTo(502);
		assertThat(response.getBody().getCode()).isEqualTo("PAY_502");
		assertThat(response.getBody().getMessage()).isEqualTo(CommonErrorCode.INTERNAL_SERVER.message())
												   .doesNotContain("internal-host", "결제사");
		assertThat(logs.list).singleElement().satisfies(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.ERROR);
			assertThat(event.getFormattedMessage()).contains("PAY_502", "payment.kspay.base-url 미설정", "tid=T-1");
			assertThat(event.getThrowableProxy().getClassName()).isEqualTo(CoreException.class.getName());
			assertThat(event.getThrowableProxy().getCause().getMessage()).isEqualTo("connection reset");
		});
	}

	@Test
	@DisplayName("벤더 코드로 만든 500 ErrorCode - 응답 메시지에 벤더 원문·내부 문구 미노출, 코드는 유지")
	void vendorServerCoreException() {
		ErrorCode vendor = ErrorCode.of("TOSS_401", "토스 원문 - UNAUTHORIZED_KEY (secret=sk_...)", 500);

		ResponseEntity<ApiResponse<Void>> response = handler.handleCore(new CoreException(vendor));

		assertThat(response.getStatusCode().value()).isEqualTo(500);
		assertThat(response.getBody().getCode()).isEqualTo("TOSS_401");
		assertThat(response.getBody().getMessage()).isEqualTo(CommonErrorCode.INTERNAL_SERVER.message())
												   .doesNotContain("토스", "UNAUTHORIZED_KEY", "sk_");
	}

	@Test
	@DisplayName("errorLogData 값 - 개행·탭 등 제어문자를 치환하고 값마다 200자로 잘라 로그 위조 방지")
	void sanitizeLogData() {
		CoreException e = new CoreException(CommonErrorCode.BAD_REQUEST)
			.addErrorLogData("alg", "RS256\r\n2026-10-24 INFO forged\tline\u2028")
			.addErrorLogData("long", "a".repeat(500))
			.addErrorLogData("none", null);

		handler.handleCore(e);

		String logged = logs.list.get(0).getFormattedMessage();
		assertThat(logged).doesNotContain("\r", "\n", "\t", "\u2028")
						  .contains("alg=RS256__2026-10-24 INFO forged_line_", "none=null");
		assertThat(CoreExceptionHandler.logData(e).get("long")).isEqualTo("a".repeat(CoreExceptionHandler.LOG_VALUE_MAX_LENGTH) + "…");
		assertThat(e.getErrorLogData().get("alg")).asString().contains("\r\n");
	}

	@Test
	@DisplayName("깨진 JSON·파라미터 누락·타입 불일치 - C400")
	void badRequest() {
		List<Exception> errors = List.of(
			new HttpMessageNotReadableException("JSON parse error", new MockHttpInputMessage(new byte[0])),
			new MissingServletRequestParameterException("orderId", "String"),
			new TypeMismatchException("abc", Integer.class));

		for (Exception error : errors) {
			ResponseEntity<ApiResponse<Void>> response = handler.handleUnexpected(error);
			assertThat(response.getStatusCode().value()).isEqualTo(400);
			assertThat(response.getBody().getCode()).isEqualTo("C400");
		}
	}

	@Test
	@DisplayName("없는 정적 리소스 - C404, 지원하지 않는 메서드 - C405")
	void notFoundAndMethodNotAllowed() {
		ResponseEntity<ApiResponse<Void>> notFound = handler.handleUnexpected(new NoResourceFoundException(HttpMethod.GET, "/nope.html"));
		assertThat(notFound.getStatusCode().value()).isEqualTo(404);
		assertThat(notFound.getBody().getCode()).isEqualTo("C404");

		ResponseEntity<ApiResponse<Void>> notAllowed = handler.handleUnexpected(new HttpRequestMethodNotSupportedException("PUT"));
		assertThat(notAllowed.getStatusCode().value()).isEqualTo(405);
		assertThat(notAllowed.getBody().getCode()).isEqualTo("C405");
	}

	@Test
	@DisplayName("그 외 예외 - 내부 메시지 숨기고 C500")
	void unexpected() {
		ResponseEntity<ApiResponse<Void>> response = handler.handleUnexpected(new IllegalStateException("db password=secret"));
		assertThat(response.getStatusCode().value()).isEqualTo(500);
		assertThat(response.getBody().getCode()).isEqualTo("C500");
		assertThat(response.getBody().getMessage()).doesNotContain("secret");
	}

	@Test
	@DisplayName("깨진 multipart - C400, 업로드 크기 초과 - C413 (500 아님)")
	void multipart() {
		ResponseEntity<ApiResponse<Void>> broken = handler.handleUnexpected(new MultipartException("Failed to parse multipart servlet request"));
		assertThat(broken.getStatusCode().value()).isEqualTo(400);
		assertThat(broken.getBody().getCode()).isEqualTo("C400");

		ResponseEntity<ApiResponse<Void>> tooLarge = handler.handleUnexpected(new MaxUploadSizeExceededException(1024));
		assertThat(tooLarge.getStatusCode().value()).isEqualTo(413);
		assertThat(tooLarge.getBody().getCode()).isEqualTo("C413");
	}

	@Test
	@DisplayName("5xx CoreException - 리스너 1회 호출, 경로는 원본 URI 대신 매핑 패턴")
	void serverCoreExceptionNotifiesListener() {
		List<ServerError> received = new ArrayList<>();
		bindRequest("POST", "/api/orders/123", "/api/orders/{id}");
		CoreException e = new CoreException(ErrorCode.of("PAY_502", "결제사 응답 오류입니다.", 502));
		Instant before = Instant.now();

		handlerWith(received::add).handleCore(e);

		assertThat(received).singleElement().satisfies(error -> {
			assertThat(error.errorCode()).isEqualTo("PAY_502");
			assertThat(error.status()).isEqualTo(502);
			assertThat(error.exception()).isSameAs(e);
			assertThat(error.httpMethod()).isEqualTo("POST");
			assertThat(error.pathPattern()).isEqualTo("/api/orders/{id}");
			assertThat(error.occurredAt()).isBetween(before, Instant.now());
		});
	}

	@Test
	@DisplayName("처리되지 않은 예외(500) - 리스너 1회 호출, 코드 C500")
	void unexpectedNotifiesListener() {
		List<ServerError> received = new ArrayList<>();
		bindRequest("GET", "/api/items", "/api/items");
		IllegalStateException e = new IllegalStateException("db down");

		handlerWith(received::add).handleUnexpected(e);

		assertThat(received).singleElement().satisfies(error -> {
			assertThat(error.errorCode()).isEqualTo("C500");
			assertThat(error.status()).isEqualTo(500);
			assertThat(error.exception()).isSameAs(e);
			assertThat(error.httpMethod()).isEqualTo("GET");
			assertThat(error.pathPattern()).isEqualTo("/api/items");
		});
	}

	@Test
	@DisplayName("4xx CoreException, Spring 요청 오류 - 리스너 호출 안 함")
	void clientErrorsDoNotNotify() {
		List<ServerError> received = new ArrayList<>();
		CoreExceptionHandler notifying = handlerWith(received::add);

		notifying.handleCore(new CoreException(CommonErrorCode.NOT_FOUND, "상품을 찾을 수 없습니다."));
		notifying.handleUnexpected(new HttpMessageNotReadableException("JSON parse error", new MockHttpInputMessage(new byte[0])));
		notifying.handleUnexpected(new NoResourceFoundException(HttpMethod.GET, "/nope.html"));
		notifying.handleUnexpected(new MaxUploadSizeExceededException(1024));

		assertThat(received).isEmpty();
	}

	@Test
	@DisplayName("리스너가 예외를 던져도 응답 상태, 본문 동일 - 리스너 클래스명, 예외 단순명만 WARN, 다음 리스너는 계속 호출")
	void listenerFailureDoesNotAffectResponse() {
		List<ServerError> received = new ArrayList<>();
		CoreExceptionHandler notifying = handlerWith(new FailingListener(), received::add);
		CoreException e = new CoreException(CommonErrorCode.INTERNAL_SERVER, "내부 상세");

		ResponseEntity<ApiResponse<Void>> expected = handler.handleCore(e);
		logs.list.clear();
		ResponseEntity<ApiResponse<Void>> actual = notifying.handleCore(e);

		assertThat(actual.getStatusCode()).isEqualTo(expected.getStatusCode());
		assertThat(actual.getBody()).usingRecursiveComparison().isEqualTo(expected.getBody());
		assertThat(received).hasSize(1);
		assertThat(logs.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.ERROR, Level.WARN);
		assertThat(logs.list.get(1)).satisfies(warn -> {
			assertThat(warn.getFormattedMessage()).contains(FailingListener.class.getName(), "exception=IllegalStateException")
												  .doesNotContain("hooks.slack.com", "java.lang.IllegalStateException");
			assertThat(warn.getThrowableProxy()).isNull();
		});
	}

	@Test
	@DisplayName("리스너가 Error(LinkageError)를 던져도 응답 동일 - WARN 후 다음 리스너 계속 호출")
	void listenerErrorDoesNotAffectResponse() {
		List<ServerError> received = new ArrayList<>();
		CoreExceptionHandler notifying = handlerWith(error -> {
			throw new NoClassDefFoundError("com/example/Missing");
		}, received::add);
		CoreException e = new CoreException(CommonErrorCode.INTERNAL_SERVER, "내부 상세");

		ResponseEntity<ApiResponse<Void>> response = notifying.handleCore(e);

		assertThat(response.getStatusCode().value()).isEqualTo(500);
		assertThat(response.getBody().getCode()).isEqualTo("C500");
		assertThat(response.getBody().getMessage()).isEqualTo(CommonErrorCode.INTERNAL_SERVER.message());
		assertThat(received).hasSize(1);
		assertThat(logs.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.ERROR, Level.WARN);
		assertThat(logs.list.get(1).getFormattedMessage()).contains("exception=NoClassDefFoundError");
	}

	@Test
	@DisplayName("리스너 빈 생성이 실패(provider 조회 예외)해도 C500 응답 - WARN 1줄, 원인 메시지 미노출")
	void providerFailureDoesNotAffectResponse() {
		DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
		beanFactory.registerBeanDefinition("broken", new RootBeanDefinition(ServerErrorListener.class, () -> {
			throw new IllegalStateException("https://hooks.slack.com/services/T000/B000/secret");
		}));
		CoreExceptionHandler notifying = new CoreExceptionHandler(beanFactory.getBeanProvider(ServerErrorListener.class));

		ResponseEntity<ApiResponse<Void>> response = notifying.handleUnexpected(new IllegalStateException("db down"));

		assertThat(response.getStatusCode().value()).isEqualTo(500);
		assertThat(response.getBody().getCode()).isEqualTo("C500");
		assertThat(logs.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.ERROR, Level.WARN);
		assertThat(logs.list.get(1).getFormattedMessage()).contains("ServerErrorListener 조회 실패").doesNotContain("hooks.slack.com");
		assertThat(logs.list.get(1).getThrowableProxy()).isNull();
	}

	@Test
	@DisplayName("컴포넌트 스캔(@RestControllerAdvice)으로 등록돼도 ObjectProvider 생성자를 골라 리스너 호출")
	void scannedHandlerUsesListenerConstructor() {
		List<ServerError> received = new ArrayList<>();
		try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
			context.registerBean(ServerErrorListener.class, () -> received::add);
			context.register(CoreExceptionHandler.class);
			context.refresh();

			context.getBean(CoreExceptionHandler.class).handleUnexpected(new IllegalStateException("db down"));
		}

		assertThat(received).hasSize(1);
	}

	@Test
	@DisplayName("요청 컨텍스트가 없으면 method, pattern 모두 \"-\", 매핑 패턴만 없으면 pattern 만 \"-\"")
	void missingRequestInfo() {
		List<ServerError> received = new ArrayList<>();
		CoreExceptionHandler notifying = handlerWith(received::add);

		notifying.handleUnexpected(new IllegalStateException("no request"));
		bindRequest("DELETE", "/unmapped/123", null);
		notifying.handleUnexpected(new IllegalStateException("no pattern"));

		assertThat(received).extracting(ServerError::httpMethod).containsExactly("-", "DELETE");
		assertThat(received).extracting(ServerError::pathPattern).containsExactly("-", "-");
	}

	@Test
	@DisplayName("리스너 없음(no-arg 생성자, 빈 provider) - 응답, 로그 기존과 동일")
	void withoutListeners() {
		bindRequest("GET", "/api/items", "/api/items");

		for (CoreExceptionHandler quiet : List.of(new CoreExceptionHandler(), handlerWith())) {
			logs.list.clear();
			ResponseEntity<ApiResponse<Void>> response = quiet.handleUnexpected(new IllegalStateException("db down"));

			assertThat(response.getStatusCode().value()).isEqualTo(500);
			assertThat(response.getBody().getCode()).isEqualTo("C500");
			assertThat(logs.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.ERROR);
		}
	}
}
