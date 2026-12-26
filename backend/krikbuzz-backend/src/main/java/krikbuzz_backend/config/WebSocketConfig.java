package krikbuzz_backend.config;

import krikbuzz_backend.realtime.LiveBallWebSocketHandler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import java.util.Arrays;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final LiveBallWebSocketHandler liveBallWebSocketHandler;
    private final String allowedOrigins;

    public WebSocketConfig(
            LiveBallWebSocketHandler liveBallWebSocketHandler,
            @Value("${app.cors.allowed-origins:http://localhost:5173}") String allowedOrigins) {
        this.liveBallWebSocketHandler = liveBallWebSocketHandler;
        this.allowedOrigins = allowedOrigins;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        String[] origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);

        registry.addHandler(liveBallWebSocketHandler, "/ws")
                .setAllowedOrigins(origins);
    }
}
