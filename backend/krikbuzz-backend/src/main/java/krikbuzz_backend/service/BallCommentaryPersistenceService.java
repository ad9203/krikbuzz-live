package krikbuzz_backend.service;

import krikbuzz_backend.commentary.CommentaryContext;
import krikbuzz_backend.commentary.CommentaryResult;
import krikbuzz_backend.config.PersistedTimestampConfig;
import krikbuzz_backend.dto.CommentaryEventMessage;
import krikbuzz_backend.entity.BallCommentary;
import krikbuzz_backend.entity.CommentaryStatus;
import krikbuzz_backend.realtime.CommentaryCommittedEvent;
import krikbuzz_backend.repository.BallCommentaryRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Short-transaction persistence and idempotent claiming for ball_commentary.
 * Uses REQUIRES_NEW transactions so unique-constraint races never mark an outer TX rollback-only.
 */
@Service
public class BallCommentaryPersistenceService {

    private final BallCommentaryRepository commentaryRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate requiresNewTx;
    private final Clock persistedTimestampClock;

    public BallCommentaryPersistenceService(
            BallCommentaryRepository commentaryRepository,
            ApplicationEventPublisher eventPublisher,
            PlatformTransactionManager transactionManager,
            @Qualifier(PersistedTimestampConfig.BEAN_NAME) Clock persistedTimestampClock) {
        this.commentaryRepository = commentaryRepository;
        this.eventPublisher = eventPublisher;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.persistedTimestampClock = persistedTimestampClock;
    }

    /**
     * Atomically claims (matchId, seq) for generation.
     * - First caller inserts a PENDING row and wins.
     * - Concurrent duplicates catch DataIntegrityViolationException outside the inner TX and try
     *   reclaim only if the row is FAILED or a stale PENDING lease below maxAttempts.
     * - Never claims COMPLETED rows or active PENDING leases.
     */
    public boolean claimForGeneration(CommentaryContext context, int maxAttempts, Duration staleLease) {
        LocalDateTime now = LocalDateTime.now(persistedTimestampClock);
        try {
            Boolean inserted = requiresNewTx.execute(status -> {
                BallCommentary row = new BallCommentary(
                        context.matchId(),
                        context.seq(),
                        context.cycle(),
                        context.innings(),
                        context.overNumber(),
                        now
                );
                commentaryRepository.saveAndFlush(row);
                return Boolean.TRUE;
            });
            return Boolean.TRUE.equals(inserted);
        } catch (DataIntegrityViolationException race) {
            LocalDateTime staleCutoff = now.minus(staleLease);
            Integer reclaimed = requiresNewTx.execute(status -> commentaryRepository.tryReclaimExisting(
                    context.matchId(),
                    context.seq(),
                    CommentaryStatus.PENDING,
                    CommentaryStatus.FAILED,
                    maxAttempts,
                    now,
                    staleCutoff
            ));
            return reclaimed != null && reclaimed == 1;
        }
    }

    public void markCompleted(String matchId, long seq, CommentaryResult result) {
        requiresNewTx.executeWithoutResult(status -> {
            BallCommentary row = commentaryRepository.findByMatchIdAndSeq(matchId, seq).orElse(null);
            if (row == null) {
                return;
            }
            if (row.getStatus() == CommentaryStatus.COMPLETED) {
                return;
            }
            row.setStatus(CommentaryStatus.COMPLETED);
            row.setCommentary(result.commentary());
            row.setProvider(result.provider());
            row.setModel(result.model());
            row.setUpdatedAt(LocalDateTime.now(persistedTimestampClock));
            BallCommentary saved = commentaryRepository.save(row);

            eventPublisher.publishEvent(new CommentaryCommittedEvent(
                    CommentaryEventMessage.fromEntity(saved)
            ));
        });
    }

    public void markFailed(String matchId, long seq) {
        requiresNewTx.executeWithoutResult(status -> {
            BallCommentary row = commentaryRepository.findByMatchIdAndSeq(matchId, seq).orElse(null);
            if (row == null || row.getStatus() == CommentaryStatus.COMPLETED) {
                return;
            }
            row.setStatus(CommentaryStatus.FAILED);
            row.setUpdatedAt(LocalDateTime.now(persistedTimestampClock));
            commentaryRepository.save(row);
        });
    }

    /**
     * Single batch lookup for overlaying completed AI commentary onto BallResponse / replay lists.
     */
    @Transactional(readOnly = true)
    public Map<Long, String> getCompletedCommentaryBySeq(String matchId, Collection<Long> seqs) {
        if (matchId == null || seqs == null || seqs.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, String> map = new HashMap<>();
        for (BallCommentary row : commentaryRepository.findByMatchIdAndStatusAndSeqIn(
                matchId, CommentaryStatus.COMPLETED, seqs)) {
            if (row.getCommentary() != null && !row.getCommentary().isBlank()) {
                map.put(row.getSeq(), row.getCommentary());
            }
        }
        return map;
    }
}
