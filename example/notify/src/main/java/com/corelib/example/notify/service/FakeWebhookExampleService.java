package com.corelib.example.notify.service;

import com.corelib.example.notify.dto.NotifyExampleDto;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import org.springframework.stereotype.Service;

/** 가짜 웹훅 수신함 - 최근 50건만 메모리에 (동시 요청이 와도 섞이지 않게 synchronized) */
@Service
public class FakeWebhookExampleService {

	private final Deque<NotifyExampleDto.ReceivedResponse> received = new ArrayDeque<>();

	public synchronized void receive(String type, String body) {
		if (received.size() >= 50) {
			received.removeLast();
		}
		received.addFirst(NotifyExampleDto.ReceivedResponse.builder()
															 .type(type)
															 .body(body)
															 .receivedAt(LocalDateTime.now())
															 .build());
	}

	/** @return 최신순 */
	public synchronized List<NotifyExampleDto.ReceivedResponse> findAll() {
		return List.copyOf(received);
	}
}
