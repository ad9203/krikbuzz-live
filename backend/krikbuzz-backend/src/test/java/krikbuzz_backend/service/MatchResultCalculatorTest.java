package krikbuzz_backend.service;

import krikbuzz_backend.entity.InningsEndReason;
import krikbuzz_backend.entity.MarginType;
import krikbuzz_backend.entity.MatchOutcome;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MatchResultCalculatorTest {

    @Test
    void calculatesChaseWinByWicketsAndSingularLabel() {
        var win6 = MatchResultCalculator.calculate("India", "Australia", 165, 166, 4, InningsEndReason.TARGET_REACHED);
        assertEquals(166, win6.target());
        assertEquals(MatchOutcome.WIN, win6.outcome());
        assertEquals("Australia", win6.winnerTeam());
        assertEquals(MarginType.WICKETS, win6.marginType());
        assertEquals(6, win6.marginValue());
        assertEquals("Australia won by 6 wickets", win6.resultSummary());
        assertEquals(InningsEndReason.TARGET_REACHED, win6.endReason());

        var win1 = MatchResultCalculator.calculate("India", "Australia", 165, 169, 9, InningsEndReason.TARGET_REACHED);
        assertEquals(1, win1.marginValue());
        assertEquals("Australia won by 1 wicket", win1.resultSummary());
    }

    @Test
    void calculatesDefendingWinByRunsAndSingularLabel() {
        var win12 = MatchResultCalculator.calculate("India", "Australia", 165, 153, 10, InningsEndReason.ALL_OUT);
        assertEquals(MatchOutcome.WIN, win12.outcome());
        assertEquals("India", win12.winnerTeam());
        assertEquals(MarginType.RUNS, win12.marginType());
        assertEquals(12, win12.marginValue());
        assertEquals("India won by 12 runs", win12.resultSummary());
        assertEquals(InningsEndReason.ALL_OUT, win12.endReason());

        var win1 = MatchResultCalculator.calculate("India", "Australia", 165, 164, 7, InningsEndReason.OVERS_COMPLETED);
        assertEquals(1, win1.marginValue());
        assertEquals("India won by 1 run", win1.resultSummary());
        assertEquals(InningsEndReason.OVERS_COMPLETED, win1.endReason());
    }

    @Test
    void calculatesExactTieExplicitlyWithoutSuperOver() {
        var tie = MatchResultCalculator.calculate("India", "Australia", 165, 165, 10, InningsEndReason.ALL_OUT);
        assertEquals(166, tie.target());
        assertEquals(MatchOutcome.TIE, tie.outcome());
        assertNull(tie.winnerTeam());
        assertEquals(MarginType.NONE, tie.marginType());
        assertEquals(0, tie.marginValue());
        assertEquals("Match tied", tie.resultSummary());
        assertEquals(InningsEndReason.ALL_OUT, tie.endReason());
    }

    @Test
    void targetReachedTakesPrecedenceOverOversExhaustedAndAllOut() {
        var completion = MatchResultCalculator.evaluateCompletion(2, 166, 10, 120, 120, 166);
        assertTrue(completion.targetReached());
        assertTrue(completion.allOut());
        assertTrue(completion.oversExhausted());
        assertTrue(completion.inningsEnded());
        assertEquals(InningsEndReason.TARGET_REACHED, completion.endReason());

        // Innings 1 ignores target even if non-null
        var i1 = MatchResultCalculator.evaluateCompletion(1, 200, 3, 60, 120, 100);
        assertFalse(i1.targetReached());
        assertFalse(i1.inningsEnded());
        assertNull(i1.endReason());
    }

    @Test
    void rejectsWinByZeroWicketsWhenTargetReachedWithTenWickets() {
        assertThrows(
                IllegalArgumentException.class,
                () -> MatchResultCalculator.calculate("India", "Australia", 10, 11, 10, InningsEndReason.TARGET_REACHED)
        );
    }
}
