package krikbuzz_backend.repository;

import krikbuzz_backend.entity.MatchCycleResult;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MatchCycleResultRepository extends JpaRepository<MatchCycleResult, Long> {

    boolean existsByMatchIdAndCycle(String matchId, Integer cycle);

    Optional<MatchCycleResult> findByMatchIdAndCycle(String matchId, Integer cycle);

    List<MatchCycleResult> findByMatchIdOrderByCycleDesc(String matchId, Pageable pageable);
}
