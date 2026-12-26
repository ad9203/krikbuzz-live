package krikbuzz_backend.repository;

import krikbuzz_backend.entity.ChatMessage;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ChatMessageRepository extends JpaRepository<ChatMessage, Long> {

    List<ChatMessage> findTop50ByMatchIdOrderByCreatedAtDescIdDesc(String matchId);

    List<ChatMessage> findTop50ByMatchIdAndCycleOrderByCreatedAtDescIdDesc(String matchId, Integer cycle);
}
