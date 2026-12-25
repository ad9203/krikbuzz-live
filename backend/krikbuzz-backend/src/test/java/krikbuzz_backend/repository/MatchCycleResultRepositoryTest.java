package krikbuzz_backend.repository;

import krikbuzz_backend.entity.InningsEndReason;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.entity.MatchCycleResult;
import krikbuzz_backend.service.MatchResultCalculator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@ActiveProfiles("test")
class MatchCycleResultRepositoryTest {

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private MatchCycleResultRepository resultRepository;

    @Test
    void ordersResultsDescendingAndEnforcesUniqueMatchAndCycle() {
        Match match = matchRepository.save(new Match("demo", "India", "Australia"));
        LocalDateTime now = LocalDateTime.of(2026, 12, 25, 16, 0);

        MatchCycleResult c1 = MatchResultCalculator.buildEntity(
                match, 1, 150, 5, 120, 151, 4, 108, InningsEndReason.TARGET_REACHED, 230L, now
        );
        MatchCycleResult c2 = MatchResultCalculator.buildEntity(
                match, 2, 140, 10, 110, 140, 8, 120, InningsEndReason.OVERS_COMPLETED, 465L, now.plusMinutes(10)
        );
        resultRepository.saveAndFlush(c1);
        resultRepository.saveAndFlush(c2);

        List<MatchCycleResult> desc = resultRepository.findByMatchIdOrderByCycleDesc("demo", PageRequest.of(0, 20));
        assertEquals(2, desc.size());
        assertEquals(2, desc.get(0).getCycle());
        assertEquals(1, desc.get(1).getCycle());
        assertTrue(resultRepository.existsByMatchIdAndCycle("demo", 1));
        assertFalse(resultRepository.existsByMatchIdAndCycle("demo", 3));

        // Duplicate (match_id, cycle) rejected at DB level
        MatchCycleResult dup = MatchResultCalculator.buildEntity(
                match, 1, 150, 5, 120, 151, 4, 108, InningsEndReason.TARGET_REACHED, 230L, now
        );
        assertThrows(DataIntegrityViolationException.class, () -> resultRepository.saveAndFlush(dup));
    }

    @Test
    void persistsResultSummaryLongerThan200CharactersForMaxLengthTeamNames() {
        String longTeamA = "A".repeat(255);
        String longTeamB = "B".repeat(255);
        Match longMatch = matchRepository.save(new Match("long-team", longTeamA, longTeamB));
        MatchCycleResult saved = resultRepository.saveAndFlush(MatchResultCalculator.buildEntity(
                longMatch, 1, 150, 5, 120, 151, 4, 108,
                InningsEndReason.TARGET_REACHED, 230L, LocalDateTime.of(2026, 12, 25, 16, 30)
        ));
        assertTrue(saved.getResultSummary().length() > 200);
        assertTrue(saved.getResultSummary().length() <= 300);
        assertEquals(saved.getResultSummary(),
                resultRepository.findByMatchIdAndCycle("long-team", 1).orElseThrow().getResultSummary());
    }
}
