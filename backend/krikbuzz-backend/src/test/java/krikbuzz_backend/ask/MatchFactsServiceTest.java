package krikbuzz_backend.ask;

import krikbuzz_backend.entity.Ball;
import krikbuzz_backend.entity.BallCommentary;
import krikbuzz_backend.entity.CommentaryStatus;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.repository.BallCommentaryRepository;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class MatchFactsServiceTest {

    @Autowired
    private MatchFactsService matchFactsService;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private BallCommentaryRepository commentaryRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        commentaryRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
    }

    @Test
    void computesCurrentCycleFactsExtrasOversChaseAndCommentaryOverlayWithoutUnsupportedData() {
        Match match = new Match("demo", "India", "Australia");
        match.setCurrentCycle(2);
        match.setCurrentInnings(2);
        match.setTotalRuns(10);
        match.setWickets(1);
        match.setLegalBalls(2);
        matchRepository.save(match);

        // Old cycle 1 ball (MUST be excluded from cycle 2 facts!)
        saveBall("demo", 1L, 1, 1, 0, 6, 0, false, true, null, "Cycle 1 six");

        // Cycle 2, Innings 1: Over 0 (6 legal + 1 wide) -> 13 runs, 1 wicket, 1 wide, 1 four, 1 six
        saveBall("demo", 2L, 2, 1, 0, 4, 0, false, true, null, "Four");
        saveBall("demo", 3L, 2, 1, 0, 6, 0, false, true, null, "Six");
        saveBall("demo", 4L, 2, 1, 0, 0, 1, false, false, "WIDE", "Wide");
        saveBall("demo", 5L, 2, 1, 0, 1, 0, false, true, null, "Single");
        saveBall("demo", 6L, 2, 1, 0, 0, 0, false, true, null, "Dot");
        saveBall("demo", 7L, 2, 1, 0, 0, 0, true, true, null, "Wicket");
        saveBall("demo", 8L, 2, 1, 0, 1, 0, false, true, null, "Single");

        // Cycle 2, Innings 2: Over 0 completed (8 runs, 1 wicket) + Over 1 partial (2 runs, 1 legal)
        saveBall("demo", 9L, 2, 2, 0, 4, 0, false, true, null, "Static 9");
        saveBall("demo", 10L, 2, 2, 0, 0, 1, false, false, "NO_BALL", "No ball");
        saveBall("demo", 11L, 2, 2, 0, 0, 1, false, true, "BYE", "Bye");
        saveBall("demo", 12L, 2, 2, 0, 0, 1, false, true, "LEG_BYE", "Leg bye");
        saveBall("demo", 13L, 2, 2, 0, 1, 0, false, true, null, "Single");
        saveBall("demo", 14L, 2, 2, 0, 0, 0, true, true, null, "Wicket");
        saveBall("demo", 15L, 2, 2, 0, 0, 0, false, true, null, "Dot");
        saveBall("demo", 16L, 2, 2, 1, 2, 0, false, true, null, "Static 16");

        // Completed AI commentary overlay on seq=16
        BallCommentary ai = new BallCommentary("demo", 16L, 2, 2, 1, LocalDateTime.now());
        ai.setStatus(CommentaryStatus.COMPLETED);
        ai.setCommentary("Two runs taken by Australia.");
        commentaryRepository.save(ai);

        MatchContextSnapshot snap = matchFactsService.buildSnapshot("demo");

        // Cycle 2 Innings 1: 4 + 6 + 1 + 1 + 0 + 0 + 1 = 13/1 in 1.0 overs
        assertEquals(13, snap.innings1Summary().totalRuns());
        assertEquals(1, snap.innings1Summary().wickets());
        assertEquals("1.0", snap.innings1Summary().overs());
        assertEquals(1, snap.innings1Summary().fours());
        assertEquals(1, snap.innings1Summary().sixes());
        assertEquals(1, snap.innings1Summary().wideCount());

        // Cycle 2 Innings 2: 4 + 1 + 1 + 1 + 1 + 0 + 0 + 2 = 10/1 in 1.1 overs
        assertEquals("Australia", snap.battingTeam());
        assertEquals("India", snap.bowlingTeam());
        assertEquals(10, snap.currentInningsSummary().totalRuns());
        assertEquals(1, snap.currentInningsSummary().wickets());
        assertEquals("1.1", snap.currentInningsSummary().overs());
        assertEquals(1, snap.currentInningsSummary().noBallCount());
        assertEquals(1, snap.currentInningsSummary().byeCount());
        assertEquals(1, snap.currentInningsSummary().legByeCount());
        assertEquals(3, snap.currentInningsSummary().totalExtras());

        // Chase info derived accurately (target = 13 + 1 = 14, need 4)
        assertNotNull(snap.chase());
        assertEquals(14, snap.chase().target());
        assertEquals(4, snap.chase().runsRequired());

        // Last completed over (over 0: 8 runs, 1 wicket, 3 extras, 6 legal)
        assertNotNull(snap.lastCompletedOver());
        assertEquals(0, snap.lastCompletedOver().overNumber());
        assertEquals(8, snap.lastCompletedOver().runs());
        assertEquals(1, snap.lastCompletedOver().wickets());
        assertEquals(3, snap.lastCompletedOver().extras());
        assertTrue(snap.lastCompletedOver().completed());

        // Current over in progress (over 1: 2 runs, 1 legal)
        assertNotNull(snap.currentOver());
        assertEquals(1, snap.currentOver().overNumber());
        assertEquals(2, snap.currentOver().runs());
        assertFalse(snap.currentOver().completed());

        // Commentary overlay applied to seq=16
        var lastDelivery = snap.recentDeliveries().get(snap.recentDeliveries().size() - 1);
        assertEquals(16L, lastDelivery.seq());
        assertEquals("Two runs taken by Australia.", lastDelivery.commentary());

        // Serialized context stays bounded and omits unsupported fields
        String json = objectMapper.writeValueAsString(snap.toFactMap());
        assertTrue(json.length() < 4000, "Context exceeded budget: " + json.length());
        assertFalse(json.contains("leaderboard"));
        assertFalse(json.contains("batterName"));
        assertFalse(json.contains("bowlerName"));
        assertFalse(json.contains("venue"));
    }

    @Test
    void inningsOneAndEmptyMatchNeverFabricateChaseTarget() {
        matchRepository.save(new Match("demo", "India", "Australia"));
        MatchContextSnapshot emptySnap = matchFactsService.buildSnapshot("demo");

        assertEquals(0, emptySnap.currentInningsSummary().totalRuns());
        assertEquals("0.0", emptySnap.currentInningsSummary().overs());
        assertEquals(0.0, emptySnap.currentInningsSummary().runRate());
        assertNull(emptySnap.chase());
        assertNull(emptySnap.lastCompletedOver());
        assertTrue(emptySnap.recentDeliveries().isEmpty());

        assertThrows(ResponseStatusException.class, () -> matchFactsService.buildSnapshot("missing"));
    }

    @Test
    void recentDeliveriesAreCappedAtTwelve() {
        matchRepository.save(new Match("demo", "India", "Australia"));
        for (int i = 1; i <= 20; i++) {
            saveBall("demo", (long) i, 1, 1, (i - 1) / 6, 1, 0, false, true, null, "Ball " + i);
        }
        MatchContextSnapshot snap = matchFactsService.buildSnapshot("demo");
        assertEquals(12, snap.recentDeliveries().size());
        assertEquals(9L, snap.recentDeliveries().get(0).seq());
        assertEquals(20L, snap.recentDeliveries().get(11).seq());
    }

    private void saveBall(
            String matchId, long seq, int cycle, int innings, int over,
            int batterRuns, int extraRuns, boolean wicket, boolean legal,
            String extraType, String commentary) {
        Ball b = new Ball();
        b.setMatchId(matchId);
        b.setSeq(seq);
        b.setCycle(cycle);
        b.setInnings(innings);
        b.setOverNumber(over);
        b.setBatterRuns(batterRuns);
        b.setExtraRuns(extraRuns);
        b.setTotalRuns(batterRuns + extraRuns);
        b.setWicket(wicket);
        b.setLegalDelivery(legal);
        b.setExtraType(extraType);
        b.setCommentary(commentary);
        ballRepository.save(b);
    }
}
