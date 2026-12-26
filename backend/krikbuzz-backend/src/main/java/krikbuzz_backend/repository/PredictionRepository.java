package krikbuzz_backend.repository;

import krikbuzz_backend.entity.Prediction;
import krikbuzz_backend.entity.PredictionStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PredictionRepository extends JpaRepository<Prediction, Long> {

    boolean existsByMatchIdAndCycleAndInningsAndOverNumberAndUserId(
            String matchId,
            Integer cycle,
            Integer innings,
            Integer overNumber,
            Long userId
    );

    List<Prediction> findByMatchIdAndCycleAndInningsAndOverNumberAndStatus(
            String matchId,
            Integer cycle,
            Integer innings,
            Integer overNumber,
            PredictionStatus status
    );

    List<Prediction> findByMatchIdAndCycleAndInningsAndOverNumberGreaterThanAndStatus(
            String matchId,
            Integer cycle,
            Integer innings,
            Integer overNumber,
            PredictionStatus status
    );

    List<Prediction> findByMatchIdAndUserIdOrderByCreatedAtDescIdDesc(
            String matchId,
            Long userId
    );

    List<Prediction> findByMatchId(String matchId);
}
