package io.github.tqha1011.herald_backend.realtime;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@RequiredArgsConstructor
@Component
public class NotificationPublisher {
    private final StringRedisTemplate stringRedisTemplate;
    private final JsonMapper jsonMapper;

    public static final String TOPIC = "notification:events";


    public void publish(NotificationEvent event) {
        try {
            String json = jsonMapper.writeValueAsString(event);
            stringRedisTemplate.convertAndSend(TOPIC, json);
        } catch (Exception e) {
            log.error("Failed to publish notification event: {}", event, e);
        }
    }
}
