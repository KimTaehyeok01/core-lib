package com.corelib.notify;

import java.util.Map;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.Singular;

public class NotifyDto {

	// === 알림 메시지 ===
	@Getter
	@Builder
	@AllArgsConstructor(access = AccessLevel.PRIVATE)
	public static class Message {

		@Builder.Default
		private final Level level = Level.INFO;

		/** 필수 - 200자를 넘으면 잘라서 보낸다 */
		private final String title;

		/** 선택 - 비면 생략 */
		private final String text;

		/** 넣은 순서대로 "키: 값" 한 줄씩, 10개까지 표시 (키 50자, 값 200자) */
		@Singular("field")
		private final Map<String, String> fields;

		public static Message info(String title, String text) {
			return Message.builder().level(Level.INFO).title(title).text(text).build();
		}

		public static Message warn(String title, String text) {
			return Message.builder().level(Level.WARN).title(title).text(text).build();
		}

		public static Message error(String title, String text) {
			return Message.builder().level(Level.ERROR).title(title).text(text).build();
		}
	}

	/** 본문 첫 줄 접두 [INFO] / [WARN] / [ERROR] */
	public enum Level {
		INFO,
		WARN,
		ERROR
	}
}
