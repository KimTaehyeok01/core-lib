package com.corelib.notify;

import com.corelib.common.exception.CoreExceptionHandler;
import com.corelib.common.exception.ServerErrorListener;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/** core.notify.error-alert.enabled=true 일 때만 - CoreExceptionHandler 가 5xx 마다 호출하는 리스너 등록 */
@Slf4j
@AutoConfiguration(after = NotifyInitialize.class)
@ConditionalOnProperty(prefix = "core.notify.error-alert", name = "enabled", havingValue = "true")
public class NotifyErrorAlertInitialize {

	@Bean
	public ServerErrorListener notifyErrorAlertListener(NotifyProperty property, Environment environment,
		ObjectProvider<CoreExceptionHandler> exceptionHandlers) {
		if (exceptionHandlers.stream().findAny().isEmpty()) {
			log.warn("core.notify.error-alert.enabled=true 인데 CoreExceptionHandler 빈이 없어 500 알림이 가지 않습니다 "
				+ "(서블릿 웹 앱 전용 - WebFlux 이거나 자동설정이 꺼진 경우)");
		}
		NotifyProperty.ErrorAlert errorAlert = property.getErrorAlert();
		return new NotifyErrorAlertListener(
			new ErrorAlertThrottle(errorAlert.getSuppressWindow(), errorAlert.getMaxPerMinute()),
			property.resolvedErrorAlertChannel(),
			environment.getProperty("spring.application.name", "-"),
			errorAlert.isIncludeMessage());
	}
}
