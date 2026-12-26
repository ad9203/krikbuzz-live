package krikbuzz_backend.moderation;

import krikbuzz_backend.ai.ProviderCircuitBreaker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FallbackChatModerationServiceTest {

    private ModerationProvider primary;
    private ModerationProvider secondary;

    @BeforeEach
    void setUp() {
        primary = mock(ModerationProvider.class);
        secondary = mock(ModerationProvider.class);
        when(primary.providerName()).thenReturn("gemini");
        when(primary.isConfigured()).thenReturn(true);
        when(secondary.providerName()).thenReturn("groq");
        when(secondary.isConfigured()).thenReturn(true);
    }

    @Test
    void primaryAllowNeverCallsSecondary() {
        FallbackChatModerationService router = new FallbackChatModerationService(primary, secondary, true);
        when(primary.moderate("Great shot!")).thenReturn(ModerationResult.allow());

        ModerationResult result = router.moderate("Great shot!");

        assertEquals(ModerationDecision.ALLOW, result.decision());
        verify(primary, times(1)).moderate("Great shot!");
        verify(secondary, never()).moderate(anyString());
    }

    @Test
    void primaryBlockNeverCallsSecondaryAndCannotBeOverridden() {
        FallbackChatModerationService router = new FallbackChatModerationService(primary, secondary, true);
        when(primary.moderate("abusive text")).thenReturn(ModerationResult.block("Abusive language"));
        when(secondary.moderate(anyString())).thenReturn(ModerationResult.allow());

        ModerationResult result = router.moderate("abusive text");

        assertEquals(ModerationDecision.BLOCK, result.decision());
        assertEquals("Abusive language", result.reason());
        verify(primary, times(1)).moderate("abusive text");
        verify(secondary, never()).moderate(anyString());
    }

    @Test
    void primaryUnavailableFallsBackToGroqAllow() {
        FallbackChatModerationService router = new FallbackChatModerationService(primary, secondary, true);
        when(primary.moderate("What a six!")).thenThrow(new ModerationUnavailableException("503 UNAVAILABLE"));
        when(secondary.moderate("What a six!")).thenReturn(ModerationResult.allow());

        ModerationResult result = router.moderate("What a six!");

        assertEquals(ModerationDecision.ALLOW, result.decision());
        verify(primary, times(1)).moderate("What a six!");
        verify(secondary, times(1)).moderate("What a six!");
    }

    @Test
    void primaryUnavailableFallsBackToGroqBlock() {
        FallbackChatModerationService router = new FallbackChatModerationService(primary, secondary, true);
        when(primary.moderate("bad message")).thenThrow(new ModerationUnavailableException("503 UNAVAILABLE"));
        when(secondary.moderate("bad message")).thenReturn(ModerationResult.block("Policy violation"));

        ModerationResult result = router.moderate("bad message");

        assertEquals(ModerationDecision.BLOCK, result.decision());
        assertEquals("Policy violation", result.reason());
        verify(primary, times(1)).moderate("bad message");
        verify(secondary, times(1)).moderate("bad message");
    }

    @Test
    void bothProvidersUnavailableFailsClosedWithoutRetries() {
        FallbackChatModerationService router = new FallbackChatModerationService(primary, secondary, true);
        when(primary.moderate("hi")).thenThrow(new ModerationUnavailableException("gemini 503"));
        when(secondary.moderate("hi")).thenThrow(new ModerationUnavailableException("groq 503"));

        assertThrows(ModerationUnavailableException.class, () -> router.moderate("hi"));
        verify(primary, times(1)).moderate("hi");
        verify(secondary, times(1)).moderate("hi");
    }

    @Test
    void fallbackDisabledSkipsSecondaryAndFailsClosed() {
        FallbackChatModerationService router = new FallbackChatModerationService(primary, secondary, false);
        when(primary.moderate("hi")).thenThrow(new ModerationUnavailableException("gemini 503"));

        assertThrows(ModerationUnavailableException.class, () -> router.moderate("hi"));
        verify(primary, times(1)).moderate("hi");
        verify(secondary, never()).moderate(anyString());
    }

    @Test
    void fallbackUnconfiguredSkipsSecondaryAndFailsClosed() {
        when(secondary.isConfigured()).thenReturn(false);
        FallbackChatModerationService router = new FallbackChatModerationService(primary, secondary, true);
        when(primary.moderate("hi")).thenThrow(new ModerationUnavailableException("gemini 503"));

        assertThrows(ModerationUnavailableException.class, () -> router.moderate("hi"));
        verify(primary, times(1)).moderate("hi");
        verify(secondary, never()).moderate(anyString());
    }

    @Test
    void openGeminiBreakerSkipsGeminiAndCallsGroqImmediately() {
        Clock fixed = Clock.fixed(Instant.parse("2026-12-26T08:00:00Z"), ZoneOffset.UTC);
        ProviderCircuitBreaker primaryCb = new ProviderCircuitBreaker("gemini", "chat_moderation", 2, Duration.ofSeconds(30), fixed);
        ProviderCircuitBreaker secondaryCb = new ProviderCircuitBreaker("groq", "chat_moderation", 2, Duration.ofSeconds(30), fixed);
        FallbackChatModerationService router = new FallbackChatModerationService(primary, secondary, true, primaryCb, secondaryCb);

        when(primary.moderate(anyString())).thenThrow(new ModerationUnavailableException("gemini 503"));
        when(secondary.moderate(anyString())).thenReturn(ModerationResult.allow());

        assertEquals(ModerationDecision.ALLOW, router.moderate("msg1").decision());
        assertEquals(ModerationDecision.ALLOW, router.moderate("msg2").decision());
        assertEquals(ProviderCircuitBreaker.State.OPEN, primaryCb.getState());

        // 3rd call must skip Gemini completely and hit Groq immediately
        assertEquals(ModerationDecision.ALLOW, router.moderate("msg3").decision());
        verify(primary, times(2)).moderate(anyString());
        verify(secondary, times(3)).moderate(anyString());
    }

    @Test
    void openGroqBreakerFailsClosedWithoutCallingGroq() {
        Clock fixed = Clock.fixed(Instant.parse("2026-12-26T08:00:00Z"), ZoneOffset.UTC);
        ProviderCircuitBreaker primaryCb = new ProviderCircuitBreaker("gemini", "chat_moderation", 2, Duration.ofSeconds(30), fixed);
        ProviderCircuitBreaker secondaryCb = new ProviderCircuitBreaker("groq", "chat_moderation", 2, Duration.ofSeconds(30), fixed);
        FallbackChatModerationService router = new FallbackChatModerationService(primary, secondary, true, primaryCb, secondaryCb);

        when(primary.moderate(anyString())).thenThrow(new ModerationUnavailableException("gemini 503"));
        when(secondary.moderate(anyString())).thenThrow(new ModerationUnavailableException("groq 503"));

        assertThrows(ModerationUnavailableException.class, () -> router.moderate("msg1"));
        assertThrows(ModerationUnavailableException.class, () -> router.moderate("msg2"));
        assertEquals(ProviderCircuitBreaker.State.OPEN, primaryCb.getState());
        assertEquals(ProviderCircuitBreaker.State.OPEN, secondaryCb.getState());

        // 3rd call skips BOTH open circuits and fails closed immediately
        assertThrows(ModerationUnavailableException.class, () -> router.moderate("msg3"));
        verify(primary, times(2)).moderate(anyString());
        verify(secondary, times(2)).moderate(anyString());
    }

    @Test
    void validPrimaryBlockResetsFailureCounterAndNeverOpensBreaker() {
        FallbackChatModerationService router = new FallbackChatModerationService(primary, secondary, true);
        when(primary.moderate("bad1")).thenThrow(new ModerationUnavailableException("503"));
        when(secondary.moderate("bad1")).thenReturn(ModerationResult.allow());
        when(primary.moderate("bad2")).thenReturn(ModerationResult.block("Policy violation"));
        when(primary.moderate("bad3")).thenThrow(new ModerationUnavailableException("503"));
        when(secondary.moderate("bad3")).thenReturn(ModerationResult.block("Blocked"));

        assertEquals(ModerationDecision.ALLOW, router.moderate("bad1").decision());
        assertEquals(1, router.getPrimaryBreaker().getConsecutiveFailures());

        // Valid BLOCK proves Gemini is healthy and resets consecutive failures to 0
        assertEquals(ModerationDecision.BLOCK, router.moderate("bad2").decision());
        assertEquals(0, router.getPrimaryBreaker().getConsecutiveFailures());
        assertEquals(ProviderCircuitBreaker.State.CLOSED, router.getPrimaryBreaker().getState());

        // Subsequent failure only brings count to 1, NOT OPEN
        assertEquals(ModerationDecision.BLOCK, router.moderate("bad3").decision());
        assertEquals(ProviderCircuitBreaker.State.CLOSED, router.getPrimaryBreaker().getState());
        verify(secondary, never()).moderate("bad2");
    }
}
