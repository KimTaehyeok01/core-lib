package com.corelib.notify;

import com.corelib.common.startup.StartupReport;
import com.corelib.common.startup.StartupReporter;
import com.corelib.lang.StringUtils;
import java.net.URI;
import java.util.Map;
import java.util.StringJoiner;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;

/** 웹훅 URL 은 scheme://host/*** 로만 표시 (경로가 시크릿) */
@AutoConfiguration
public class NotifyStartupReport implements StartupReporter {

	private static final String NAME = "NotifyUtils";

	private final ObjectProvider<NotifyProperty> property;

	public NotifyStartupReport(ObjectProvider<NotifyProperty> property) {
		this.property = property;
	}

	@Override
	public StartupReport report() {
		NotifyProperty value = property.getIfAvailable();
		if (value == null) {
			return StartupReport.notReady(NAME, "NotifyInitialize 자동설정이 꺼져 있음 - 호출 시 '미초기화' 오류");
		}
		StringJoiner channels = new StringJoiner(", ");
		int activeCount = 0;
		for (Map.Entry<String, NotifyProperty.Channel> entry : value.getChannels().entrySet()) {
			String webhookUrl = entry.getValue().getWebhookUrl();
			String target = "비활성";
			if (StringUtils.isNotBlank(webhookUrl)) {
				URI uri = URI.create(webhookUrl.trim());
				target = uri.getScheme() + "://" + uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort()) + "/***";
				activeCount++;
			}
			channels.add(entry.getKey() + "=" + entry.getValue().getType() + "(" + target + ")");
		}
		if (activeCount == 0) {
			return StartupReport.notReady(NAME, "활성 채널 없음 - core.notify.channels.{name}.type, webhook-url 설정 (호출 시 미발송)");
		}
		return StartupReport.ready(NAME, channels + ", 기본 채널=" + StringUtils.defaultIfBlank(value.resolvedDefaultChannel(), "없음")
			+ ", error-alert=" + (value.getErrorAlert().isEnabled() ? "on" : "off")
			+ ", " + StartupReport.timeout(value.getConnectTimeout(), value.getReadTimeout()));
	}
}
