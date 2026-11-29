package com.corelib.notify;

import com.corelib.lang.StringUtils;
import com.corelib.webclient.WebClientUtils;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.web.reactive.function.client.WebClient;

/** 설정이 없어도 등록 - 채널이 없으면 NotifyUtils 호출이 "채널 없음" 으로 드러난다 */
@AutoConfiguration
@EnableConfigurationProperties(NotifyProperty.class)
public class NotifyInitialize {

	public NotifyInitialize(NotifyProperty property) {
		property.validate();

		Map<String, NotifyUtils.Channel> channels = new LinkedHashMap<>();
		property.getChannels().forEach((name, channel) -> {
			WebClient client = StringUtils.isBlank(channel.getWebhookUrl())
				? null
				: WebClientUtils.builder(channel.getWebhookUrl(), property.getConnectTimeout(), property.getReadTimeout()).build();
			channels.put(name, new NotifyUtils.Channel(name, channel.getType(), client));
		});
		NotifyUtils.initialize(channels, property.resolvedDefaultChannel(), property.callTimeout());
	}
}
