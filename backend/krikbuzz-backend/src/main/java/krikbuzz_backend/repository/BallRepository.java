
package krikbuzz_backend.repository;

import krikbuzz_backend.entity.Ball;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BallRepository extends JpaRepository<Ball, Long> {

    // Retrieve all ball events for a match in sequence order
    List<Ball> findByMatchIdOrderBySeqAsc(String matchId);

    // Retrieve events after a given sequence number
    List<Ball> findByMatchIdAndSeqGreaterThanOrderBySeqAsc(
            String matchId,
            Long seq
    );

    // Retrieve bounded replay range: since < seq <= snapshotSeq
    List<Ball> findByMatchIdAndSeqGreaterThanAndSeqLessThanEqualOrderBySeqAsc(
            String matchId,
            Long since,
            Long snapshotSeq
    );

    // Retrieve all ball events for a match and innings in sequence order
    List<Ball> findByMatchIdAndInningsOrderBySeqAsc(String matchId, Integer innings);

    // Retrieve all ball events for a match, cycle, and innings in sequence order
    List<Ball> findByMatchIdAndCycleAndInningsOrderBySeqAsc(String matchId, Integer cycle, Integer innings);

    // Retrieve all deliveries for a specific over (including extras) for prediction settlement
    List<Ball> findByMatchIdAndCycleAndInningsAndOverNumberOrderBySeqAsc(
            String matchId,
            Integer cycle,
            Integer innings,
            Integer overNumber
    );

    // Check if at least one delivery (legal or illegal) has started for an over
    boolean existsByMatchIdAndCycleAndInningsAndOverNumber(
            String matchId,
            Integer cycle,
            Integer innings,
            Integer overNumber
    );

    // Find the latest event for a match
    Optional<Ball> findTopByMatchIdOrderBySeqDesc(String matchId);

    // Bounded recent deliveries query for opt-in commentary recovery
    List<Ball> findByMatchIdOrderBySeqDesc(String matchId, Pageable pageable);
}
