package com.corelib.notify;

import static org.assertj.core.api.Assertions.assertThat;

import com.corelib.notify.NotifyDto.Message;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class NotifyFormatterTest {

	private static String slackText(Message message) {
		return (String) NotifyFormatter.payload(NotifyChannelType.SLACK, message).get("text");
	}

	private static String discordContent(Message message) {
		return (String) NotifyFormatter.payload(NotifyChannelType.DISCORD, message).get("content");
	}

	@Test
	@DisplayName("Slack - text 하나, 레벨 접두 + 제목 / 본문 / 필드를 넣은 순서대로 한 줄씩")
	void slackPayload() {
		Message message = Message.builder()
			.level(NotifyDto.Level.ERROR)
			.title("결제 실패")
			.text("PG 응답 없음")
			.field("orderId", "O-1")
			.field("amount", "1000")
			.build();

		Map<String, Object> payload = NotifyFormatter.payload(NotifyChannelType.SLACK, message);

		assertThat(payload).containsOnlyKeys("text");
		assertThat(payload.get("text")).isEqualTo("[ERROR] 결제 실패\nPG 응답 없음\norderId: O-1\namount: 1000");
	}

	@Test
	@DisplayName("Slack - & < > 이스케이프로 <!channel>, <@U123>, 링크 문법 차단")
	void slackEscape() {
		Message message = Message.warn("<!channel> 점검", "a & b <@U123> <https://evil.example|click>");

		assertThat(slackText(message))
			.isEqualTo("[WARN] &lt;!channel&gt; 점검\na &amp; b &lt;@U123&gt; &lt;https://evil.example|click&gt;")
			.doesNotContain("<", ">");
	}

	@Test
	@DisplayName("Discord - content + allowed_mentions.parse=[] (멘션 알림 차단), 이스케이프 없음")
	void discordPayload() {
		Map<String, Object> payload = NotifyFormatter.payload(NotifyChannelType.DISCORD, Message.info("@everyone 배포", "<b>ok</b> & done"));

		assertThat(payload).containsOnlyKeys("content", "allowed_mentions");
		assertThat(payload.get("content")).isEqualTo("[INFO] @everyone 배포\n<b>ok</b> & done");
		assertThat(payload.get("allowed_mentions")).isEqualTo(Map.of("parse", List.of()));
	}

	@Test
	@DisplayName("본문이 null 이거나 공백이면 줄 생략")
	void blankTextOmitted() {
		assertThat(discordContent(Message.info("제목", null))).isEqualTo("[INFO] 제목");
		assertThat(discordContent(Message.error("제목", "  "))).isEqualTo("[ERROR] 제목");
	}

	@Test
	@DisplayName("title 200자 초과 - 197자 + ... 로 200자")
	void cutTitle() {
		assertThat(discordContent(Message.info("가".repeat(250), null))).isEqualTo("[INFO] " + "가".repeat(197) + "...");
		assertThat(discordContent(Message.info("가".repeat(200), null))).isEqualTo("[INFO] " + "가".repeat(200));
	}

	@Test
	@DisplayName("필드 10개 초과 - 앞 10개만 넣은 순서대로, 나머지는 외 N개")
	void cutFieldCount() {
		Message.MessageBuilder builder = Message.builder().title("t");
		for (int i = 1; i <= 12; i++) {
			builder.field("k" + i, "v" + i);
		}

		List<String> lines = discordContent(builder.build()).lines().toList();

		assertThat(lines).hasSize(12);
		assertThat(lines.subList(1, 11)).containsExactly(
			"k1: v1", "k2: v2", "k3: v3", "k4: v4", "k5: v5", "k6: v6", "k7: v7", "k8: v8", "k9: v9", "k10: v10");
		assertThat(lines.get(11)).isEqualTo("외 2개");
	}

	@Test
	@DisplayName("필드 키 50자, 값 200자 초과 절단")
	void cutFieldKeyAndValue() {
		Message message = Message.builder().title("t").field("k".repeat(60), "v".repeat(300)).build();

		assertThat(discordContent(message).lines().toList().get(1))
			.isEqualTo("k".repeat(47) + "...: " + "v".repeat(197) + "...");
	}

	@Test
	@DisplayName("전체 본문 - 채널 maxLength 로 절단 (Slack 4000, Discord 2000)")
	void cutWholeBody() {
		Message message = Message.info("제목", "x".repeat(5000));

		assertThat(slackText(message)).hasSize(4000).endsWith("x...");
		assertThat(discordContent(message)).hasSize(2000).endsWith("x...");
	}

	@Test
	@DisplayName("Slack 절단 지점이 엔티티 중간이면 반쪽 엔티티(&am 등)를 남기지 않음")
	void slackCutKeepsEntitiesWhole() {
		String text = slackText(Message.info("t", "&".repeat(1000)));

		assertThat(text).hasSizeLessThanOrEqualTo(4000).endsWith("&amp;...");
		assertThat(text.substring("[INFO] t\n".length(), text.length() - 3)).matches("(&amp;)+");
	}

	@Test
	@DisplayName("서로게이트 쌍(이모지)이 절단 경계에 걸리면 반쪽 없이 그 앞에서 자름")
	void cutKeepsSurrogatePairs() {
		String emoji = Character.toString(0x1F600);

		assertThat(discordContent(Message.info(emoji.repeat(150), null))).isEqualTo("[INFO] " + emoji.repeat(98) + "...");
	}
}
