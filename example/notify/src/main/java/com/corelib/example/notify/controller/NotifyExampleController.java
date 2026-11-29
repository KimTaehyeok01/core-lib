package com.corelib.example.notify.controller;

import com.corelib.common.response.ApiResponse;
import com.corelib.example.notify.dto.NotifyExampleDto;
import com.corelib.example.notify.service.FakeWebhookExampleService;
import com.corelib.example.notify.service.NotifyExampleService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 알림 발송 API - 화면은 static/index.html */
@RestController
@RequestMapping("/api/notify")
@RequiredArgsConstructor
public class NotifyExampleController {

	private final NotifyExampleService notifyExampleService;
	private final FakeWebhookExampleService fakeWebhookExampleService;

	@PostMapping("/send")
	public ApiResponse<NotifyExampleDto.SendResponse> send(@RequestBody NotifyExampleDto.SendRequest request) {
		return ApiResponse.success(notifyExampleService.send(request));
	}

	@PostMapping("/send-or-throw")
	public ApiResponse<NotifyExampleDto.SendResponse> sendOrThrow(@RequestBody NotifyExampleDto.SendRequest request) {
		return ApiResponse.success(notifyExampleService.sendOrThrow(request));
	}

	@PostMapping("/send-async")
	public ApiResponse<NotifyExampleDto.SendResponse> sendAsync(@RequestBody NotifyExampleDto.SendRequest request) {
		return ApiResponse.success(notifyExampleService.sendAsync(request));
	}

	@PostMapping("/error")
	public ApiResponse<Void> error() {
		notifyExampleService.raiseServerError();
		return ApiResponse.success();
	}

	@GetMapping("/received")
	public ApiResponse<List<NotifyExampleDto.ReceivedResponse>> received() {
		return ApiResponse.success(fakeWebhookExampleService.findAll());
	}
}
