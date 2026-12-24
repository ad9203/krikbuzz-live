package krikbuzz_backend.service;

import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.entity.ExtraType;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class BallScoringRulesTest {

    @Test
    void normalLegalDeliveryComputesTotalRuns() {
        var req = new CreateBallRequest(1, 0, 4, 0, false, true, null, "FOUR");
        var out = BallScoringRules.evaluate(req);

        assertEquals(ExtraType.NONE, out.extraType());
        assertNull(out.extraTypeForPersistence());
        assertEquals(4, out.totalRuns());
        assertTrue(out.legalDelivery());
        assertFalse(out.wicket());
    }

    @Test
    void normalWicketDeliveryAllowed() {
        var req = new CreateBallRequest(1, 0, 0, 0, true, true, "NONE", "OUT!");
        var out = BallScoringRules.evaluate(req);

        assertEquals(ExtraType.NONE, out.extraType());
        assertEquals(0, out.totalRuns());
        assertTrue(out.wicket());
        assertTrue(out.legalDelivery());
    }

    @Test
    void wideDeliveryIsIllegalAndAddsExtraRunsOnly() {
        var req = new CreateBallRequest(1, 0, 0, 2, false, false, "wide", "Wide plus one");
        var out = BallScoringRules.evaluate(req);

        assertEquals(ExtraType.WIDE, out.extraType());
        assertEquals("WIDE", out.extraTypeForPersistence());
        assertEquals(0, out.batterRuns());
        assertEquals(2, out.extraRuns());
        assertEquals(2, out.totalRuns());
        assertFalse(out.legalDelivery());
    }

    @Test
    void noBallIsIllegalAndAllowsBatterRuns() {
        var req = new CreateBallRequest(1, 0, 4, 1, false, false, "NO_BALL", "No ball FOUR");
        var out = BallScoringRules.evaluate(req);

        assertEquals(ExtraType.NO_BALL, out.extraType());
        assertEquals(4, out.batterRuns());
        assertEquals(1, out.extraRuns());
        assertEquals(5, out.totalRuns());
        assertFalse(out.legalDelivery());
    }

    @Test
    void byeAndLegByeAreLegalWithExtraRunsOnly() {
        var bye = BallScoringRules.evaluate(new CreateBallRequest(1, 0, 0, 2, false, true, "BYE", "2 byes"));
        var legBye = BallScoringRules.evaluate(new CreateBallRequest(1, 0, 0, 1, false, true, "LEG_BYE", "1 lb"));

        assertEquals(ExtraType.BYE, bye.extraType());
        assertTrue(bye.legalDelivery());
        assertEquals(2, bye.totalRuns());

        assertEquals(ExtraType.LEG_BYE, legBye.extraType());
        assertTrue(legBye.legalDelivery());
        assertEquals(1, legBye.totalRuns());
    }

    @Test
    void rejectsInvalidExtraCombinations() {
        assertBadRequest(new CreateBallRequest(1, 0, 0, 0, false, false, null, "illegal normal"));
        assertBadRequest(new CreateBallRequest(1, 0, 1, 1, false, true, null, "normal with extra"));
        assertBadRequest(new CreateBallRequest(1, 0, 0, 1, false, true, "WIDE", "legal wide"));
        assertBadRequest(new CreateBallRequest(1, 0, 1, 1, false, false, "WIDE", "wide with bat runs"));
        assertBadRequest(new CreateBallRequest(1, 0, 0, 0, false, false, "WIDE", "wide zero extra"));
        assertBadRequest(new CreateBallRequest(1, 0, 0, 1, false, true, "NO_BALL", "legal no ball"));
        assertBadRequest(new CreateBallRequest(1, 0, 4, 0, false, false, "NO_BALL", "no ball zero extra"));
        assertBadRequest(new CreateBallRequest(1, 0, 1, 1, false, true, "BYE", "bye with bat runs"));
        assertBadRequest(new CreateBallRequest(1, 0, 0, 1, false, false, "LEG_BYE", "illegal leg bye"));
        assertBadRequest(new CreateBallRequest(1, 0, 0, 1, false, true, "BOUNCER", "unknown type"));
        assertBadRequest(new CreateBallRequest(1, 0, -1, 0, false, true, null, "negative runs"));
    }

    @Test
    void formatsOversAndRunRateCorrectly() {
        assertEquals("0.0", BallScoringRules.formatOvers(0));
        assertEquals("0.4", BallScoringRules.formatOvers(4));
        assertEquals("0.5", BallScoringRules.formatOvers(5));
        assertEquals("1.0", BallScoringRules.formatOvers(6));
        assertEquals("2.1", BallScoringRules.formatOvers(13));

        assertEquals(0.0, BallScoringRules.calculateRunRate(0, 0));
        assertEquals(0.0, BallScoringRules.calculateRunRate(5, 0));
        assertEquals(10.5, BallScoringRules.calculateRunRate(7, 4));
        assertEquals(10.0, BallScoringRules.calculateRunRate(10, 6));
        assertEquals(20.0, BallScoringRules.calculateRunRate(10, 3));
        assertEquals(8.57, BallScoringRules.calculateRunRate(10, 7));
    }

    private void assertBadRequest(CreateBallRequest req) {
        ResponseStatusException ex = assertThrows(
                ResponseStatusException.class,
                () -> BallScoringRules.evaluate(req)
        );
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }
}
