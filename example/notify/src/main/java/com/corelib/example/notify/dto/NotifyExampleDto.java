package com.corelib.example.notify.dto;

import com.corelib.notify.NotifyDto;
import java.time.LocalDateTime;
import java.util.Map;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

public class NotifyExampleDto {

	// === 발송 요청 ===
	@Getter
	@Setter
	@NoArgsConstructor
	public static class SendRequest {

		/** 비우면 기본 채널(core.notify.default-channel) */
		private String channel;

		/** 비우면 INFO */
		private NotifyDto.Level level;

		private String title;

		private String text;

		/** 넣은 순서대로 "키: 값" 한 줄씩 */
		private Map<String, String> fields;
	}

	// === 발송 결과 ===
	@Getter
	@Builder
	@AllArgsConstructor(access = AccessLevel.PRIVATE)
	public static class SendResponse {

		/** send-async 는 결과를 기다리지 않아 null */
		private final Boolean isSent;
	}

	// === 가짜 웹훅이 받은 요청 ===
	@Getter
	@Builder
	@AllArgsConstructor(access = AccessLevel.PRIVATE)
	public static class ReceivedResponse {

		/** slack / discord */
		private final String type;

		/** 받은 JSON 본문 그대로 */
		private final String body;

		private final LocalDateTime receivedAt;
	}
}
