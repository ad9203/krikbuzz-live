package krikbuzz_backend.repository;

import krikbuzz_backend.entity.BallCommentary;
import krikbuzz_backend.entity.CommentaryStatus;
import krikbuzz_backend.entity.Match;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@ActiveProfiles("test")
class BallCommentaryRepositoryTest {

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private BallCommentaryRepository commentaryRepository;

    @Test
    void enforcesUniqueMatchAndSeqAndSupportsBatchCompletedOverlay() {
        matchRepository.save(new Match("demo", "India", "Australia"));
        LocalDateTime now = LocalDateTime.of(2026, 12, 24, 23, 0);

        BallCommentary first = new BallCommentary("demo", 1L, 1, 1, 0, now);
        first.setStatus(CommentaryStatus.COMPLETED);
        first.setCommentary("Four runs added for India.");
        first.setProvider("gemini");
        commentaryRepository.saveAndFlush(first);

        BallCommentary second = new BallCommentary("demo", 2L, 1, 1, 0, now);
        commentaryRepository.saveAndFlush(second); // PENDING

        List<BallCommentary> completed = commentaryRepository.findByMatchIdAndStatusAndSeqIn(
                "demo",
                CommentaryStatus.COMPLETED,
                List.of(1L, 2L, 3L)
        );
        assertEquals(1, completed.size());
        assertEquals(1L, completed.get(0).getSeq());
        assertEquals("Four runs added for India.", completed.get(0).getCommentary());

        // Duplicate (match_id, seq) must fail at database level
        BallCommentary dup = new BallCommentary("demo", 1L, 1, 1, 0, now);
        assertThrows(DataIntegrityViolationException.class, () -> commentaryRepository.saveAndFlush(dup));
    }

    @Test
    void atomicReclaimOnlyReclaimsStalePendingOrFailedBelowMaxAttempts() {
        matchRepository.save(new Match("demo", "India", "Australia"));
        LocalDateTime t0 = LocalDateTime.of(2026, 12, 24, 23, 0);
        LocalDateTime tNow = t0.plusMinutes(2);
        LocalDateTime staleCutoff = tNow.minusSeconds(30);

        // Fresh PENDING lease (must NOT be reclaimed)
        commentaryRepository.saveAndFlush(new BallCommentary("demo", 10L, 1, 1, 1, tNow.minusSeconds(5)));
        // Stale PENDING lease (MUST be reclaimed)
        commentaryRepository.saveAndFlush(new BallCommentary("demo", 11L, 1, 1, 1, t0));
        // COMPLETED (must NOT be reclaimed)
        BallCommentary done = new BallCommentary("demo", 12L, 1, 1, 1, t0);
        done.setStatus(CommentaryStatus.COMPLETED);
        done.setCommentary("Dot ball.");
        commentaryRepository.saveAndFlush(done);
        // FAILED with attempts == 3 (at maxAttempts=3, must NOT be reclaimed)
        BallCommentary exhausted = new BallCommentary("demo", 13L, 1, 1, 1, t0);
        exhausted.setStatus(CommentaryStatus.FAILED);
        exhausted.setAttempts(3);
        commentaryRepository.saveAndFlush(exhausted);

        assertEquals(0, commentaryRepository.tryReclaimExisting("demo", 10L, CommentaryStatus.PENDING, CommentaryStatus.FAILED, 3, tNow, staleCutoff));
        assertEquals(1, commentaryRepository.tryReclaimExisting("demo", 11L, CommentaryStatus.PENDING, CommentaryStatus.FAILED, 3, tNow, staleCutoff));
        assertEquals(0, commentaryRepository.tryReclaimExisting("demo", 12L, CommentaryStatus.PENDING, CommentaryStatus.FAILED, 3, tNow, staleCutoff));
        assertEquals(0, commentaryRepository.tryReclaimExisting("demo", 13L, CommentaryStatus.PENDING, CommentaryStatus.FAILED, 3, tNow, staleCutoff));

        BallCommentary reclaimed = commentaryRepository.findByMatchIdAndSeq("demo", 11L).orElseThrow();
        assertEquals(CommentaryStatus.PENDING, reclaimed.getStatus());
        assertEquals(2, reclaimed.getAttempts());
        assertEquals(tNow, reclaimed.getClaimedAt());
    }
}
