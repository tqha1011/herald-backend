package io.github.tqha1011.herald_backend.realtime;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/** Feeds the hub from Redis pub/sub, so an event published by any instance reaches this one's clients. */
@Configuration
public class RealtimeConfig {

	/** One thread, so clients get events in the order they were published. */
	@Bean(destroyMethod = "shutdown")
	ExecutorService eventDispatcher() {
		return Executors.newSingleThreadExecutor(Thread.ofPlatform().name("sse-dispatch").factory());
	}

	@Bean
	RedisMessageListenerContainer notificationEventListener(RedisConnectionFactory connectionFactory, SseHub hub,
			ExecutorService eventDispatcher) {
		var container = new RedisMessageListenerContainer();
		container.setConnectionFactory(connectionFactory);
		container.setTaskExecutor(eventDispatcher);
		// Kept apart so that subscribing never occupies the dispatch thread.
		container.setSubscriptionExecutor(new SimpleAsyncTaskExecutor("sse-subscribe-"));
		container.addMessageListener(
				(message, pattern) -> hub.broadcast(new String(message.getBody(), StandardCharsets.UTF_8)),
				new ChannelTopic(NotificationPublisher.TOPIC));
		return container;
	}
}
