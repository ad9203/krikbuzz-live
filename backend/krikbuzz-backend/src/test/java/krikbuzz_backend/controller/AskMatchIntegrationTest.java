package krikbuzz_backend.controller;

import krikbuzz_backend.ask.AskAnswerProvider;
import krikbuzz_backend.ask.AskUnavailableException;
import krikbuzz_backend.ask.FallbackAskService;
import krikbuzz_backend.ask.MatchContextSnapshot;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.entity.Role;
import krikbuzz_backend.entity.User;
import krikbuzz_backend.repository.*;
import krikbuzz_backend.security.JwtService;
import krikbuzz_backend.service.AskRateLimiter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(AskMatchIntegrationTest.TestAskClockConfig.class)
class AskMatchIntegrationTest {

    private static final Instant BASE_TIME = Instant.parse("2026-12-25T14:00:00Z");

    @TestConfiguration
    static class TestAskClockConfig {
        @Bean
        MutableClock testAskClock() {
            return new MutableClock(BASE_TIME);
        }

        @Bean
        @Primary
        AskRateLimiter testAskRateLimiter(MutableClock testAskClock) {
            return new AskRateLimiter(5, Duration.ofSeconds(60), testAskClock);
        }
    }

    static class MutableClock extends Clock {
        private volatile Instant instant;
        MutableClock(Instant instant) { this.instant = instant; }
        void set(Instant instant) { this.instant = instant; }
        void advance(Duration d) { this.instant = this.instant.plus(d); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private MatchRepository matchRepository;
    @Autowired private BallRepository ballRepository;
    @Autowired private BallCommentaryRepository commentaryRepository;
    @Autowired private ChatMessageRepository chatMessageRepository;
    @Autowired private PredictionRepository predictionRepository;
    @Autowired private RoleChangeAuditRepository auditRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtService jwtService;
    @Autowired private AskRateLimiter askRateLimiter;
    @Autowired private FallbackAskService fallbackAskService;
    @Autowired private MutableClock testAskClock;

    @MockitoBean @Qualifier("geminiAskProvider")
    private AskAnswerProvider geminiAskProvider;

    @MockitoBean @Qualifier("groqAskProvider")
    private AskAnswerProvider groqAskProvider;

    private String fanToken;
    private String adminToken;

    @DynamicPropertySource
    static void enableAsk(DynamicPropertyRegistry registry) {
        registry.add("app.ask.enabled", () -> "true");
        registry.add("app.ask.fallback-enabled", () -> "true");
    }

    @BeforeEach
    void setUp() {
        cleanDb();
        testAskClock.set(BASE_TIME);
        askRateLimiter.reset();
        fallbackAskService.resetBreakers();
        reset(geminiAskProvider, groqAskProvider);

        when(geminiAskProvider.providerName()).thenReturn("gemini");
        when(geminiAskProvider.isConfigured()).thenReturn(true);
        when(groqAskProvider.providerName()).thenReturn("groq");
        when(groqAskProvider.isConfigured()).thenReturn(true);
        when(geminiAskProvider.answer(any(MatchContextSnapshot.class), anyString()))
                .thenReturn("India has scored 0 runs.");

        matchRepository.save(new Match("demo", "India", "Australia"));
        User fan = userRepository.save(new User("ask-fan@example.com", "hash", "Asha", Role.FAN));
        User admin = userRepository.save(new User("ask-admin@example.com", "hash", "Admin", Role.ADMIN));
        fanToken = jwtService.generateToken(fan);
        adminToken = jwtService.generateToken(admin);
    }

    @AfterEach
    void tearDown() {
        cleanDb();
        askRateLimiter.reset();
        fallbackAskService.resetBreakers();
    }

    private void cleanDb() {
        commentaryRepository.deleteAll();
        chatMessageRepository.deleteAll();
        predictionRepository.deleteAll();
        auditRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void enforcesAuthValidationContractFallbackAnd503() throws Exception {
        // Anonymous -> 401
        mockMvc.perform(post("/api/matches/demo/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Score?\"}"))
                .andExpect(status().isUnauthorized());

        // ADMIN -> 403
        mockMvc.perform(post("/api/matches/demo/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Score?\"}"))
                .andExpect(status().isForbidden());

        // Blank question -> 400 (no provider call)
        mockMvc.perform(post("/api/matches/demo/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"   \"}"))
                .andExpect(status().isBadRequest());

        // Oversized question (>300 chars) -> 400 (no provider call)
        String longQ = "a".repeat(301);
        mockMvc.perform(post("/api/matches/demo/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"" + longQ + "\"}"))
                .andExpect(status().isBadRequest());

        // Missing match -> 404 (no provider call)
        mockMvc.perform(post("/api/matches/missing/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Score?\"}"))
                .andExpect(status().isNotFound());

        verify(geminiAskProvider, never()).answer(any(), anyString());

        // Valid FAN question -> exact contract {"answer":"..."}
        mockMvc.perform(post("/api/matches/demo/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"How many runs has India scored?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("India has scored 0 runs."));

        // Gemini fails -> Groq succeeds
        when(geminiAskProvider.answer(any(), anyString())).thenThrow(new AskUnavailableException("503"));
        when(groqAskProvider.answer(any(), anyString())).thenReturn("That information is not available in the match data.");
        mockMvc.perform(post("/api/matches/demo/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Who is the top scorer?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("That information is not available in the match data."));

        // Both fail -> 503
        when(groqAskProvider.answer(any(), anyString())).thenThrow(new AskUnavailableException("503"));
        mockMvc.perform(post("/api/matches/demo/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Run rate?\"}"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void enforcesFiveQuestionsPerSixtySecondsBeforeCallingProviders() throws Exception {
        for (int i = 1; i <= 5; i++) {
            mockMvc.perform(post("/api/matches/demo/ask")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"question\":\"Question " + i + "\"}"))
                    .andExpect(status().isOk());
        }

        // 6th immediately -> 429 WITHOUT invoking Gemini a 6th time
        mockMvc.perform(post("/api/matches/demo/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Question 6\"}"))
                .andExpect(status().isTooManyRequests());

        verify(geminiAskProvider, times(5)).answer(any(), anyString());

        // Advance past 60s rolling window -> allowed again
        testAskClock.advance(Duration.ofSeconds(61));
        mockMvc.perform(post("/api/matches/demo/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Question after window\"}"))
                .andExpect(status().isOk());

        verify(geminiAskProvider, times(6)).answer(any(), anyString());
    }
}
