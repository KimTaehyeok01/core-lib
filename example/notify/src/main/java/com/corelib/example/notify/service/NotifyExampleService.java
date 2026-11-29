package com.corelib.example.notify.service;

import com.corelib.example.notify.dto.NotifyExampleDto;
import com.corelib.lang.CollectionUtils;
import com.corelib.notify.NotifyDto;
import com.corelib.notify.NotifyUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class NotifyExampleService {

	public NotifyExampleDto.SendResponse send(NotifyExampleDto.SendRequest request) {
		boolean isSent = NotifyUtils.send(request.getChannel(), toMessage(request));
		return NotifyExampleDto.SendResponse.builder().isSent(isSent).build();
	}

	public NotifyExampleDto.SendResponse sendOrThrow(NotifyExampleDto.SendRequest request) {
		NotifyUtils.sendOrThrow(request.getChannel(), toMessage(request));
		return NotifyExampleDto.SendResponse.builder().isSent(true).build();
	}

	/** 요청 스레드는 결과를 기다리지 않고 바로 응답 - 결과는 로그로 */
	public NotifyExampleDto.SendResponse sendAsync(NotifyExampleDto.SendRequest request) {
		NotifyUtils.sendAsync(request.getChannel(), toMessage(request))
				   .subscribe(isSent -> log.info("비동기 알림 결과 - isSent={}", isSent));
		return NotifyExampleDto.SendResponse.builder().build();
	}

	/** 500 자동 알림 확인용 - CoreExceptionHandler 가 C500 으로 응답하고 core.notify.error-alert 가 알림을 보낸다 */
	public void raiseServerError() {
		throw new IllegalStateException("예제용 처리되지 않은 예외");
	}

	private static NotifyDto.Message toMessage(NotifyExampleDto.SendRequest request) {
		NotifyDto.Message.MessageBuilder builder = NotifyDto.Message.builder()
			.level(request.getLevel() == null ? NotifyDto.Level.INFO : request.getLevel())
			.title(request.getTitle())
			.text(request.getText());
		if (!CollectionUtils.isEmpty(request.getFields())) {
			builder.fields(request.getFields());
		}
		return builder.build();
	}
}
