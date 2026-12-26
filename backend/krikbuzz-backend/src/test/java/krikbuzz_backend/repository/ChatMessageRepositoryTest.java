package krikbuzz_backend.repository;

import krikbuzz_backend.dto.ChatMessageResponse;
import krikbuzz_backend.entity.ChatMessage;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.entity.Role;
import krikbuzz_backend.entity.User;
import krikbuzz_backend.service.ChatPersistenceService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class ChatMessageRepositoryTest {

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private ChatPersistenceService chatPersistenceService;

    @Autowired
    private PredictionRepository predictionRepository;

    @Autowired
    private RoleChangeAuditRepository auditRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private MatchCycleResultRepository resultRepository;

    @Autowired
    private UserRepository userRepository;

    private User fan;

    @BeforeEach
    void setUp() {
        cleanDb();
        matchRepository.save(new Match("demo", "India", "Australia"));
        matchRepository.save(new Match("other", "England", "Pakistan"));
        fan = userRepository.save(new User("chat-fan@example.com", "hash", "Asha", Role.FAN));
    }

    @AfterEach
    void tearDown() {
        cleanDb();
    }

    private void cleanDb() {
        resultRepository.deleteAll();
        chatMessageRepository.deleteAll();
        predictionRepository.deleteAll();
        auditRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void returnsLatestFiftyMessagesInChronologicalOrderScopedToMatch() {
        LocalDateTime base = LocalDateTime.of(2026, 12, 24, 12, 0, 0);
        for (int i = 1; i <= 60; i++) {
            ChatMessage msg = new ChatMessage("demo", fan.getId(), fan.getName(), "Msg " + i);
            msg.setCreatedAt(base.plusSeconds(i));
            chatMessageRepository.save(msg);
        }
        chatMessageRepository.save(new ChatMessage("other", fan.getId(), fan.getName(), "Other match"));
        chatMessageRepository.flush();

        List<ChatMessageResponse> recent = chatPersistenceService.getRecentMessages("demo");
        assertEquals(50, recent.size());
        assertEquals("Msg 11", recent.get(0).text());
        assertEquals("Msg 60", recent.get(49).text());
        assertEquals("Asha", recent.get(0).displayName());
    }

    @Test
    void enforcesForeignKeysForMatchAndUser() {
        assertThrows(
                DataIntegrityViolationException.class,
                () -> chatMessageRepository.saveAndFlush(new ChatMessage("missing-match", fan.getId(), "Asha", "Hi"))
        );
        assertThrows(
                DataIntegrityViolationException.class,
                () -> chatMessageRepository.saveAndFlush(new ChatMessage("demo", 999999L, "Ghost", "Hi"))
        );
    }

    @Test
    void preservesPreviousCycleMessagesWhileScopingHistoryToCurrentCycle() {
        chatMessageRepository.saveAndFlush(new ChatMessage("demo", 1, fan.getId(), fan.getName(), "Old cycle"));
        Match match = matchRepository.findById("demo").orElseThrow();
        match.setCurrentCycle(2);
        matchRepository.saveAndFlush(match);
        chatMessageRepository.saveAndFlush(new ChatMessage("demo", 2, fan.getId(), fan.getName(), "New cycle"));

        List<ChatMessageResponse> activeHistory = chatPersistenceService.getRecentMessages("demo");
        assertEquals(1, activeHistory.size());
        assertEquals(2, activeHistory.get(0).cycle());
        assertEquals("New cycle", activeHistory.get(0).text());
        assertEquals(2, chatMessageRepository.count());
    }
}
