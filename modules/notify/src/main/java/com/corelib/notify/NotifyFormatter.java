package com.corelib.notify;

import com.corelib.lang.StringUtils;
import java.util.List;
import java.util.Map;

/** 채널별 웹훅 payload - 절단: title 200, 필드 10개, 키 50, 값 200, 전체는 채널 maxLength (잘리면 끝에 "...") */
final class NotifyFormatter {

	private static final String ELLIPSIS = "...";

	private NotifyFormatter() {
	}

	/** message 는 검증된 값 (title 필수, level not null) */
	static Map<String, Object> payload(NotifyChannelType type, NotifyDto.Message message) {
		StringBuilder body = new StringBuilder()
			.append('[').append(message.getLevel().name()).append("] ")
			.append(cut(message.getTitle(), 200));
		if (StringUtils.isNotBlank(message.getText())) {
			body.append('\n').append(message.getText());
		}
		int shown = 0;
		for (Map.Entry<String, String> field : message.getFields().entrySet()) {
			if (shown == 10) {
				break;
			}
			body.append('\n')
				.append(cut(String.valueOf(field.getKey()), 50))
				.append(": ")
				.append(cut(String.valueOf(field.getValue()), 200));
			shown++;
		}
		int hidden = message.getFields().size() - shown;
		if (hidden > 0) {
			body.append("\n외 ").append(hidden).append("개");
		}

		return switch (type) {
			case SLACK -> {
				// <!channel>, <@U123> 같은 멘션, 링크 문법 차단
				String escaped = body.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
				String text = cut(escaped, type.maxLength());
				// 절단 지점이 엔티티(&amp; 등) 중간이면 반쪽 엔티티 제거 (이스케이프 결과의 & 뒤에는 항상 ;)
				int amp = text.lastIndexOf('&');
				if (amp >= 0 && text.indexOf(';', amp) < 0) {
					text = text.substring(0, amp) + ELLIPSIS;
				}
				yield Map.of("text", text);
			}
			// parse 빈 목록 = @everyone, @here, 사용자, 역할 멘션 모두 알림 없음
			case DISCORD -> Map.of("content", cut(body.toString(), type.maxLength()), "allowed_mentions", Map.of("parse", List.of()));
		};
	}

	private static String cut(String value, int maxLength) {
		if (value.length() <= maxLength) {
			return value;
		}
		return StringUtils.truncate(value, maxLength - ELLIPSIS.length()) + ELLIPSIS;
	}
}
