package krikbuzz_backend.repository;

import krikbuzz_backend.entity.Ball;
import krikbuzz_backend.entity.Match;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class BallRepositoryTest {

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private BallRepository ballRepository;

    @BeforeEach
    void setUp() {
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        matchRepository.save(new Match("m1", "India", "England"));
    }

    @Test
    void ordersReplayAfterSeqAndFindsLatest() {
        ballRepository.saveAndFlush(newBall("m1", 1L, 1, 0, 1, true));
        ballRepository.saveAndFlush(newBall("m1", 2L, 1, 0, 4, true));
        ballRepository.saveAndFlush(newBall("m1", 3L, 1, 0, 1, false));

        List<Ball> afterOne = ballRepository.findByMatchIdAndSeqGreaterThanOrderBySeqAsc("m1", 1L);
        assertEquals(List.of(2L, 3L), afterOne.stream().map(Ball::getSeq).toList());

        assertEquals(3L, ballRepository.findTopByMatchIdOrderBySeqDesc("m1").orElseThrow().getSeq());
    }

    @Test
    void rejectsDuplicateMatchSeqConstraint() {
        ballRepository.saveAndFlush(newBall("m1", 1L, 1, 0, 1, true));

        assertThrows(
                DataIntegrityViolationException.class,
                () -> ballRepository.saveAndFlush(newBall("m1", 1L, 1, 0, 4, true))
        );
    }

    @Test
    void rejectsOrphanBallViaForeignKey() {
        assertThrows(
                DataIntegrityViolationException.class,
                () -> ballRepository.saveAndFlush(newBall("missing-match", 1L, 1, 0, 1, true))
        );
    }

    private Ball newBall(String matchId, Long seq, int innings, int over, int runs, boolean legal) {
        Ball b = new Ball();
        b.setMatchId(matchId);
        b.setSeq(seq);
        b.setInnings(innings);
        b.setOverNumber(over);
        b.setBatterRuns(legal ? runs : 0);
        b.setExtraRuns(legal ? 0 : runs);
        b.setTotalRuns(runs);
        b.setWicket(false);
        b.setLegalDelivery(legal);
        b.setExtraType(legal ? null : "WIDE");
        b.setCommentary("test");
        return b;
    }
}
