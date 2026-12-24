package krikbuzz_backend.moderation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
}
