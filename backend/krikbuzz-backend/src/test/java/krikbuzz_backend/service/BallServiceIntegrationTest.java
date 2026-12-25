package krikbuzz_backend.service;

import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.entity.Ball;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchCycleResultRepository;
import krikbuzz_backend.repository.MatchRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class BallServiceIntegrationTest {

    @Autowired
    private BallService ballService;

    @Autowired
    private MatchService matchService;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private MatchCycleResultRepository resultRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @BeforeEach
    void setUp() {
        resultRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        matchRepository.save(new Match("t1", "India", "Australia"));
    }

    @Test
    void persistsBallsAndUpdatesMatchSummaryAtomicallyAcrossExtrasAndOverRollover() {
        // Legal 1 (0.1)
        ballService.createBall("t1", new CreateBallRequest(1, 0, 1, 0, false, true, null, "1 run"));
        // Wide +1 (still 0.1, seq 2)
        ballService.createBall("t1", new CreateBallRequest(1, 0, 0, 1, false, false, "WIDE", "Wide"));
        // No-ball +4 off bat (still 0.1, seq 3, total +5)
        ballService.createBall("t1", new CreateBallRequest(1, 0, 4, 1, false, false, "NO_BALL", "NB FOUR"));
        // Bye 2 (0.2, seq 4)
        ballService.createBall("t1", new CreateBallRequest(1, 0, 0, 2, false, true, "BYE", "2 byes"));
        // Leg bye 1 (0.3, seq 5)
        ballService.createBall("t1", new CreateBallRequest(1, 0, 0, 1, false, true, "LEG_BYE", "1 lb"));
        // Wicket (0.4, seq 6)
        ballService.createBall("t1", new CreateBallRequest(1, 0, 0, 0, true, true, null, "WICKET"));
        // Four (0.5, seq 7)
        ballService.createBall("t1", new CreateBallRequest(1, 0, 4, 0, false, true, null, "FOUR"));
        // Dot (1.0, seq 8)
        ballService.createBall("t1", new CreateBallRequest(1, 0, 0, 0, false, true, null, "Dot"));

        // Over 0 is now complete; posting overNumber=0 must fail
        assertThrows(
                ResponseStatusException.class,
                () -> ballService.createBall("t1", new CreateBallRequest(1, 0, 1, 0, false, true, null, "Wrong over"))
        );

        // Over 1 starts cleanly (1.1, seq 9)
        var ball9 = ballService.createBall("t1", new CreateBallRequest(1, 1, 2, 0, false, true, null, "Two"));
        assertEquals(9L, ball9.seq());

        Match updated = matchRepository.findById("t1").orElseThrow();
        assertEquals(16, updated.getTotalRuns()); // 1+1+5+2+1+0+4+0+2
        assertEquals(1, updated.getWickets());
        assertEquals(7, updated.getLegalBalls());

        var response = MatchService.toResponse(updated);
        assertEquals("1.1", response.overs());
        assertEquals(13.71, response.runRate());
    }

    @Test
    void reconcilesExistingMismatchedDemoSummaryIdempotently() {
        // Simulate existing Neon state: matches at 0/0 (0 legal balls), 4 persisted balls totaling 7 runs
        saveRawBall("t1", 1L, 1, 0, 1, 0, false, true);
        saveRawBall("t1", 2L, 1, 0, 4, 0, false, true);
        saveRawBall("t1", 3L, 1, 0, 0, 0, false, true);
        saveRawBall("t1", 4L, 1, 0, 2, 0, false, true);

        assertTrue(matchService.reconcileMatchSummary("t1"));
        assertFalse(matchService.reconcileMatchSummary("t1")); // second run is a no-op

        Match reconciled = matchRepository.findById("t1").orElseThrow();
        assertEquals(7, reconciled.getTotalRuns());
        assertEquals(0, reconciled.getWickets());
        assertEquals(4, reconciled.getLegalBalls());
        assertEquals(4, ballRepository.findByMatchIdOrderBySeqAsc("t1").size());

        var response = MatchService.toResponse(reconciled);
        assertEquals("0.4", response.overs());
        assertEquals(10.5, response.runRate());
    }

    @Test
    void rejectsDeliveriesAfterTenWicketsAndSupportsNextInnings() {
        for (int i = 0; i < 10; i++) {
            int over = i / 6;
            ballService.createBall("t1", new CreateBallRequest(1, over, 0, 0, true, true, null, "W"));
        }

        // 11th wicket attempt in innings 1 rejected
        assertThrows(
                ResponseStatusException.class,
                () -> ballService.createBall("t1", new CreateBallRequest(1, 1, 0, 0, false, true, null, "Extra"))
        );

        // Skipping to innings 3 rejected
        assertThrows(
                ResponseStatusException.class,
                () -> ballService.createBall("t1", new CreateBallRequest(3, 0, 1, 0, false, true, null, "Skip"))
        );

        // Advancing to innings 2 resets current-innings summary
        var firstInningsTwo = ballService.createBall("t1", new CreateBallRequest(2, 0, 6, 0, false, true, null, "SIX"));
        assertEquals(11L, firstInningsTwo.seq());

        Match inningsTwo = matchRepository.findById("t1").orElseThrow();
        assertEquals(2, inningsTwo.getCurrentInnings());
        assertEquals(6, inningsTwo.getTotalRuns());
        assertEquals(0, inningsTwo.getWickets());
        assertEquals(1, inningsTwo.getLegalBalls());
    }

    @Test
    void transactionRollbackLeavesBallAndMatchUnchanged() {
        assertThrows(RuntimeException.class, () ->
                transactionTemplate.execute(status -> {
                    ballService.createBall("t1", new CreateBallRequest(1, 0, 4, 0, false, true, null, "FOUR"));
                    throw new RuntimeException("Simulated failure after ball write");
                })
        );

        assertTrue(ballRepository.findByMatchIdOrderBySeqAsc("t1").isEmpty());
        Match after = matchRepository.findById("t1").orElseThrow();
        assertEquals(0, after.getTotalRuns());
        assertEquals(0, after.getWickets());
        assertEquals(0, after.getLegalBalls());
    }

    @Test
    void concurrentCreateBallAllocatesUniqueSequentialSeqAndAccurateTotals() throws Exception {
        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Long>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                // Use WIDE so every concurrent call stays valid in over 0 regardless of order
                return ballService.createBall(
                        "t1",
                        new CreateBallRequest(1, 0, 0, 1, false, false, "WIDE", "Concurrent wide")
                ).seq();
            }));
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();

        List<Long> seqs = new ArrayList<>();
        for (Future<Long> f : futures) {
            seqs.add(f.get(10, TimeUnit.SECONDS));
        }
        pool.shutdownNow();

        Set<Long> uniqueSeqs = seqs.stream().collect(Collectors.toSet());
        assertEquals(threads, uniqueSeqs.size());
        assertEquals(1L, uniqueSeqs.stream().min(Long::compareTo).orElseThrow());
        assertEquals((long) threads, uniqueSeqs.stream().max(Long::compareTo).orElseThrow());

        Match match = matchRepository.findById("t1").orElseThrow();
        assertEquals(threads, match.getTotalRuns());
        assertEquals(0, match.getLegalBalls());
        assertEquals(0, match.getWickets());
    }

    private void saveRawBall(String matchId, long seq, int innings, int over, int batterRuns, int extraRuns, boolean wicket, boolean legal) {
        Ball b = new Ball();
        b.setMatchId(matchId);
        b.setSeq(seq);
        b.setInnings(innings);
        b.setOverNumber(over);
        b.setBatterRuns(batterRuns);
        b.setExtraRuns(extraRuns);
        b.setTotalRuns(batterRuns + extraRuns);
        b.setWicket(wicket);
        b.setLegalDelivery(legal);
        b.setCommentary("seed");
        ballRepository.save(b);
    }
}
