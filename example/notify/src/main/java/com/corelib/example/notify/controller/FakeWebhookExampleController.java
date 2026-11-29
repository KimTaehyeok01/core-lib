package com.corelib.example.notify.controller;

import com.corelib.example.notify.service.FakeWebhookExampleService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 시크릿 없이 실행하기 위한 가짜 Slack/Discord 웹훅 - 실제 서비스처럼 응답하므로 ApiResponse 로 감싸지 않는다 */
@RestController
@RequestMapping("/fake-webhook")
@RequiredArgsConstructor
public class FakeWebhookExampleController {

	private final FakeWebhookExampleService fakeWebhookExampleService;

	/** Slack Incoming Webhook 은 200 "ok" */
	@PostMapping("/slack")
	public String slack(@RequestBody String body) {
		fakeWebhookExampleService.receive("slack", body);
		return "ok";
	}

	/** Discord Webhook 은 204 */
	@PostMapping("/discord")
	public ResponseEntity<Void> discord(@RequestBody String body) {
		fakeWebhookExampleService.receive("discord", body);
		return ResponseEntity.noContent().build();
	}
}
