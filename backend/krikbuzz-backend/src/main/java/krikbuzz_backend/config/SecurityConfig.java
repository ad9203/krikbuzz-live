package krikbuzz_backend.config;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import krikbuzz_backend.security.JwtAuthenticationFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final ObjectMapper objectMapper;
    private final String allowedOrigins;
    private final boolean proxyProbeEnabled;

    public SecurityConfig(
            JwtAuthenticationFilter jwtAuthenticationFilter,
            ObjectMapper objectMapper,
            @Value("${app.cors.allowed-origins:http://localhost:5173}") String allowedOrigins,
            @Value("${app.proxy-probe.enabled:false}") boolean proxyProbeEnabled) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.objectMapper = objectMapper;
        this.allowedOrigins = allowedOrigins;
        this.proxyProbeEnabled = proxyProbeEnabled;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .csrf(csrf -> csrf.disable())
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((request, response, authException) -> {
                    if (isChatPost(request.getMethod(), request.getRequestURI())) {
                        log.info("Chat request: auth=anonymous httpResult=401_unauthorized");
                    } else if (isAskPost(request.getMethod(), request.getRequestURI())) {
                        log.info("Ask request: auth=anonymous httpResult=401_unauthorized");
                    }
                    writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized",
                        "Authentication required", request.getRequestURI());
                })
                .accessDeniedHandler((request, response, accessDeniedException) -> {
                    if (isChatPost(request.getMethod(), request.getRequestURI())) {
                        log.info("Chat request: auth=authenticated_non_fan httpResult=403_forbidden");
                    } else if (isAskPost(request.getMethod(), request.getRequestURI())) {
                        log.info("Ask request: auth=authenticated_non_fan httpResult=403_forbidden");
                    }
                    writeError(response, HttpServletResponse.SC_FORBIDDEN, "Forbidden",
                        "Access denied", request.getRequestURI());
                })
            )
            .authorizeHttpRequests(auth -> {
                auth.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
                auth.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll();
                auth.requestMatchers(HttpMethod.GET, "/api/health", "/api/health/ready").permitAll();
                if (proxyProbeEnabled) {
                    auth.requestMatchers(HttpMethod.GET, "/api/health/proxy-diagnostic").permitAll();
                }
                auth.requestMatchers("/ws", "/ws/**").permitAll();
                auth.requestMatchers(HttpMethod.POST, "/api/auth/signup", "/api/auth/login").permitAll();
                auth.requestMatchers(HttpMethod.GET, "/api/matches", "/api/matches/*/balls", "/api/matches/*/leaderboard", "/api/matches/*/chat", "/api/matches/*/results").permitAll();
                auth.requestMatchers("/api/admin/**").hasRole("ADMIN");
                auth.requestMatchers(HttpMethod.POST, "/api/matches/*/predictions").hasRole("FAN");
                auth.requestMatchers(HttpMethod.GET, "/api/matches/*/predictions/me").hasRole("FAN");
                auth.requestMatchers(HttpMethod.POST, "/api/matches/*/chat").hasRole("FAN");
                auth.requestMatchers(HttpMethod.POST, "/api/matches/*/ask").hasRole("FAN");
                auth.requestMatchers(HttpMethod.POST, "/api/matches/*/simulate").hasRole("ADMIN");
                auth.requestMatchers(HttpMethod.POST, "/api/matches/*/balls").hasRole("ADMIN");
                auth.anyRequest().authenticated();
            })
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();

        List<String> origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();

        configuration.setAllowedOrigins(origins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("*"));
        configuration.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    private static boolean isChatPost(String method, String uri) {
        return HttpMethod.POST.matches(method)
                && uri != null
                && uri.startsWith("/api/matches/")
                && uri.endsWith("/chat");
    }

    private static boolean isAskPost(String method, String uri) {
        return HttpMethod.POST.matches(method)
                && uri != null
                && uri.startsWith("/api/matches/")
                && uri.endsWith("/ask");
    }

    private void writeError(
            HttpServletResponse response,
            int status,
            String error,
            String message,
            String path) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", status);
        body.put("error", error);
        body.put("message", message);
        body.put("path", path);
        objectMapper.writeValue(response.getOutputStream(), body);
    }
}
