package com.corelib.example.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.corelib.example.notify.service.FakeWebhookExampleService;
import com.corelib.webclient.fixture.MockHttpServer;
import com.corelib.webclient.fixture.MockHttpServer.MockResponse;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@AutoConfigureMockMvc
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@RequiredArgsConstructor
class NotifyExampleTest {

	static final MockHttpServer WEBHOOK = MockHttpServer.start();

	private final MockMvc mockMvc;
	private final FakeWebhookExampleService fakeWebhookExampleService;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("core.notify.channels.ops.webhook-url", () -> WEBHOOK.baseUrl() + "/slack");
		registry.add("core.notify.channels.dev.webhook-url", () -> WEBHOOK.baseUrl() + "/discord");
	}

	@AfterAll
	static void closeServer() {
		WEBHOOK.close();
	}

	private ResultActions postJson(String path, String json) throws Exception {
		return mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json));
	}

	/** 비동기 발송이 도착할 때까지 최대 5초 기다린다 */
	private static void awaitRequestCount(int expected) throws InterruptedException {
		for (int i = 0; i < 50 && WEBHOOK.requestCount() < expected; i++) {
			Thread.sleep(100);
		}
		assertThat(WEBHOOK.requestCount()).isEqualTo(expected);
	}

	@Test
	@DisplayName("send - dev(Discord) 채널로 발송, 필드는 넣은 순서대로 / 4xx 면 isSent=false")
	void send() throws Exception {
		int before = WEBHOOK.requestCount();
		WEBHOOK.enqueue(MockResponse.status(204, ""));

		postJson("/api/notify/send", "{\"channel\":\"dev\",\"level\":\"WARN\",\"title\":\"점검\",\"text\":\"본문\",\"fields\":{\"b\":\"2\",\"a\":\"1\"}}")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.isSent").value(true));

		assertThat(WEBHOOK.request(before).path()).isEqualTo("/discord");
		assertThat(WEBHOOK.request(before).body()).contains("\"content\":\"[WARN] 점검\\n본문\\nb: 2\\na: 1\"", "\"allowed_mentions\":{\"parse\":[]}");

		WEBHOOK.enqueue(MockResponse.status(404, "no_service"));
		postJson("/api/notify/send", "{\"title\":\"점검\"}")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.isSent").value(false));
		assertThat(WEBHOOK.request(before + 1).path()).isEqualTo("/slack");
	}

	@Test
	@DisplayName("sendOrThrow 4xx - 502 NOTIFY-SEND, 알림 실패 자체는 500 알림을 보내지 않음")
	void sendOrThrowRejected() throws Exception {
		int before = WEBHOOK.requestCount();
		WEBHOOK.enqueue(MockResponse.status(404, "no_service"));

		postJson("/api/notify/send-or-throw", "{\"channel\":\"ops\",\"title\":\"점검\"}")
			.andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("NOTIFY-SEND"));

		Thread.sleep(300);
		assertThat(WEBHOOK.requestCount()).isEqualTo(before + 1);
	}

	@Test
	@DisplayName("제목 없음 - sendOrThrow 는 C400, send 는 isSent=false, 요청 없음")
	void invalidMessage() throws Exception {
		int before = WEBHOOK.requestCount();

		postJson("/api/notify/send-or-throw", "{\"title\":\" \"}")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("C400"));
		postJson("/api/notify/send", "{}").andExpect(jsonPath("$.data.isSent").value(false));

		assertThat(WEBHOOK.requestCount()).isEqualTo(before);
	}

	@Test
	@DisplayName("sendAsync - 바로 응답(isSent=null)하고 웹훅 요청은 뒤이어 도착")
	void sendAsync() throws Exception {
		int before = WEBHOOK.requestCount();
		WEBHOOK.enqueue(MockResponse.ok("ok"));

		postJson("/api/notify/send-async", "{\"title\":\"비동기\"}")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.isSent").doesNotExist());

		awaitRequestCount(before + 1);
		assertThat(WEBHOOK.request(before).body()).contains("[INFO] 비동기");
	}

	@Test
	@DisplayName("500 일으키기 - 응답은 C500 그대로, 기본 채널로 알림 1건 / 억제 시간 안 재발생은 추가 요청 없음")
	void serverErrorAlert() throws Exception {
		int before = WEBHOOK.requestCount();
		WEBHOOK.enqueue(MockResponse.ok("ok"));

		postJson("/api/notify/error", "{}")
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("C500"))
			.andExpect(jsonPath("$.message").value("서버 오류가 발생했습니다."));

		awaitRequestCount(before + 1);
		assertThat(WEBHOOK.request(before).path()).isEqualTo("/slack");
		assertThat(WEBHOOK.request(before).body())
			.contains("서버 오류 C500 (500)", "앱: example-notify", "예외: IllegalStateException", "요청: POST /api/notify/error")
			.doesNotContain("예제용 처리되지 않은 예외");

		postJson("/api/notify/error", "{}").andExpect(status().isInternalServerError());
		Thread.sleep(300);
		assertThat(WEBHOOK.requestCount()).isEqualTo(before + 1);
	}

	@Test
	@DisplayName("가짜 웹훅 - Slack 200 ok, Discord 204, 수신함은 최신순 / 동시 수신 200건에도 최근 50건만")
	void fakeWebhook() throws Exception {
		mockMvc.perform(post("/fake-webhook/slack").contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"first\"}"))
			   .andExpect(status().isOk())
			   .andExpect(content().string("ok"));
		mockMvc.perform(post("/fake-webhook/discord").contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"second\"}"))
			   .andExpect(status().isNoContent());

		mockMvc.perform(get("/api/notify/received"))
			   .andExpect(jsonPath("$.data[0].type").value("discord"))
			   .andExpect(jsonPath("$.data[0].body").value("{\"content\":\"second\"}"))
			   .andExpect(jsonPath("$.data[1].type").value("slack"));

		IntStream.range(0, 200).parallel().forEach(i -> fakeWebhookExampleService.receive("slack", "{\"text\":\"" + i + "\"}"));
		assertThat(fakeWebhookExampleService.findAll()).hasSize(50);
	}
}
