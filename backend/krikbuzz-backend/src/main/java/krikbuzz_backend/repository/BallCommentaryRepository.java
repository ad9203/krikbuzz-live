package krikbuzz_backend.repository;

import krikbuzz_backend.entity.BallCommentary;
import krikbuzz_backend.entity.CommentaryStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface BallCommentaryRepository extends JpaRepository<BallCommentary, Long> {

    Optional<BallCommentary> findByMatchIdAndSeq(String matchId, Long seq);

    List<BallCommentary> findByMatchIdAndStatusAndSeqIn(
            String matchId,
            CommentaryStatus status,
            Collection<Long> seqs
    );

    /**
     * Atomically reclaims a FAILED row or a stale PENDING row (whose lease expired)
     * without ever reclaiming an active PENDING lease or a COMPLETED record.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE BallCommentary c
            SET c.status = :pending,
                c.attempts = c.attempts + 1,
                c.claimedAt = :now,
                c.updatedAt = :now
            WHERE c.matchId = :matchId
              AND c.seq = :seq
              AND c.attempts < :maxAttempts
              AND (
                  c.status = :failed
                  OR (c.status = :pending AND c.claimedAt < :staleCutoff)
              )
            """)
    int tryReclaimExisting(
            @Param("matchId") String matchId,
            @Param("seq") Long seq,
            @Param("pending") CommentaryStatus pending,
            @Param("failed") CommentaryStatus failed,
            @Param("maxAttempts") int maxAttempts,
            @Param("now") LocalDateTime now,
            @Param("staleCutoff") LocalDateTime staleCutoff
    );
}
