package com.corelib.notify;

public enum NotifyChannelType {

	SLACK(4000),
	DISCORD(2000);

	private final int maxLength;

	NotifyChannelType(int maxLength) {
		this.maxLength = maxLength;
	}

	/** 본문 최대 길이 (char 수) - 넘으면 잘라서 보낸다 */
	public int maxLength() {
		return maxLength;
	}
}
