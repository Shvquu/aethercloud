package cloud.aether.controller.api;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import java.util.Map;

@Configuration(proxyBeanMethods = false)
@EnableWebSocket
class WebConfiguration implements WebMvcConfigurer, WebSocketConfigurer {
    private final AccessInterceptor access;
    private final EventSocket socket;

    WebConfiguration(AccessInterceptor access, EventSocket socket) {
        this.access = access;
        this.socket = socket;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(access).addPathPatterns("/api/**");
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // Without allowed origins Spring only accepts same-origin browsers, which stops cross-site use of the cookie.
        registry.addHandler(socket, "/api/v1/ws").addInterceptors(socket);
    }

    /** Everything that is not an endpoint is a file of the dashboard. */
    @Bean
    SimpleUrlHandlerMapping dashboardMapping(DashboardFiles files) {
        return new SimpleUrlHandlerMapping(Map.of("/**", files), Ordered.LOWEST_PRECEDENCE - 1);
    }
}
