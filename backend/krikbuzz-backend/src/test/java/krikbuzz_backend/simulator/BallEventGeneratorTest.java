package krikbuzz_backend.simulator;

import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.service.BallScoringRules;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BallEventGeneratorTest {

    @Test
    void generatesAllDeliveryTypesAndEveryEventPassesScoringRules() {
        BallEventGenerator generator = new BallEventGenerator(new Random(42L));
        Set<String> extraTypes = new HashSet<>();
        Set<Integer> batterRunsSeen = new HashSet<>();
        boolean sawWicket = false;

        for (int i = 0; i < 2000; i++) {
            CreateBallRequest req = generator.nextDelivery(1, 0);
            BallScoringRules.ScoringOutcome outcome = BallScoringRules.evaluate(req);

            if (outcome.wicket()) {
                sawWicket = true;
            }
            extraTypes.add(outcome.extraType().name());
            batterRunsSeen.add(outcome.batterRuns());

            switch (outcome.extraType()) {
                case WIDE, NO_BALL -> assertFalse(outcome.legalDelivery());
                case BYE, LEG_BYE, NONE -> assertTrue(outcome.legalDelivery());
            }
        }

        assertTrue(sawWicket, "Expected at least one wicket");
        assertTrue(extraTypes.containsAll(Set.of("NONE", "WIDE", "NO_BALL", "BYE", "LEG_BYE")));
        assertTrue(batterRunsSeen.containsAll(Set.of(0, 1, 2, 3, 4, 6)));
    }
}
