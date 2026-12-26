package krikbuzz_backend.config;

import krikbuzz_backend.commentary.CommentaryContext;
import krikbuzz_backend.commentary.CommentaryResult;
import krikbuzz_backend.dto.BallResponse;
import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.dto.CreatePredictionRequest;
import krikbuzz_backend.dto.PredictionResponse;
import krikbuzz_backend.dto.PredictionUpdateMessage;
import krikbuzz_backend.dto.RoleChangeResponse;
import krikbuzz_backend.dto.SignupRequest;
import krikbuzz_backend.entity.Ball;
import krikbuzz_backend.entity.BallCommentary;
import krikbuzz_backend.entity.ChatMessage;
import krikbuzz_backend.entity.CommentaryStatus;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.entity.MatchCycleResult;
import krikbuzz_backend.entity.Prediction;
import krikbuzz_backend.entity.PredictionStatus;
import krikbuzz_backend.entity.Role;
import krikbuzz_backend.entity.RoleChangeAudit;
import krikbuzz_backend.entity.User;
import krikbuzz_backend.repository.BallCommentaryRepository;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.ChatMessageRepository;
import krikbuzz_backend.repository.MatchCycleResultRepository;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.repository.PredictionRepository;
import krikbuzz_backend.repository.RoleChangeAuditRepository;
import krikbuzz_backend.repository.UserRepository;
import krikbuzz_backend.security.AuthenticatedUser;
import krikbuzz_backend.security.JwtService;
import krikbuzz_backend.service.AdminUserService;
import krikbuzz_backend.service.AuthService;
import krikbuzz_backend.service.BallCommentaryPersistenceService;
import krikbuzz_backend.service.BallService;
import krikbuzz_backend.service.ChatPersistenceService;
import krikbuzz_backend.service.PredictionService;
import krikbuzz_backend.simulator.BallEventGenerator;
import krikbuzz_backend.simulator.DemoSimulatorService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TimeZone;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PersistedTimestampHardeningTest {

    // 2026-12-25T14:30:00Z == 2026-12-25T20:00:00 in Asia/Kolkata (IST, UTC+05:30)
    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-25T14:30:00Z");
    private static final LocalDateTime EXPECTED_IST = LocalDateTime.of(2026, 12, 25, 20, 0, 0);
    private static final Clock FIXED_IST_CLOCK = Clock.fixed(FIXED_INSTANT, PersistedTimestampConfig.PERSISTED_ZONE);

    @Test
    void persistedTimestampClockBeanUsesAsiaKolkata() {
        PersistedTimestampConfig config = new PersistedTimestampConfig();
        Clock bean = config.persistedTimestampClock();
        assertEquals(ZoneId.of("Asia/Kolkata"), bean.getZone());
        assertEquals(FIXED_INSTANT, PersistedTimestampConfig.toInstant(EXPECTED_IST));
    }

    @Test
    void authAndAdminUserServicesStampUsersAndAuditsWithInjectedIstClock() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtService jwt = mock(JwtService.class);
        RoleChangeAuditRepository auditRepo = mock(RoleChangeAuditRepository.class);

        when(userRepo.existsByEmail(any())).thenReturn(false);
        when(encoder.encode(any())).thenReturn("hashed");
        when(jwt.generateToken(any(User.class))).thenReturn("token");
        when(userRepo.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(auditRepo.saveAndFlush(any(RoleChangeAudit.class))).thenAnswer(inv -> inv.getArgument(0));

        AuthService authService = new AuthService(userRepo, encoder, jwt, FIXED_IST_CLOCK);
        authService.signup(new SignupRequest("Fan", "fan@example.com", "Strong@123"));
        ArgumentCaptor<User> fanCaptor = ArgumentCaptor.forClass(User.class);
        verify(userRepo).saveAndFlush(fanCaptor.capture());
        assertEquals(EXPECTED_IST, fanCaptor.getValue().getCreatedAt());

        authService.provisionAdminIfConfigured("admin@example.com", "Strong@123", "Admin");
        ArgumentCaptor<User> adminCaptor = ArgumentCaptor.forClass(User.class);
        verify(userRepo).save(adminCaptor.capture());
        assertEquals(EXPECTED_IST, adminCaptor.getValue().getCreatedAt());

        User existingFan = new User("fan@example.com", "hashed", "Fan", Role.FAN);
        User existingAdmin = new User("admin@example.com", "hashed", "Admin", Role.ADMIN);
        AuthenticatedUser actor = new AuthenticatedUser(1L, "admin@example.com", "Admin", Role.ADMIN);
        when(userRepo.findById(2L)).thenReturn(Optional.of(existingFan));
        when(userRepo.findById(1L)).thenReturn(Optional.of(existingAdmin));
        when(userRepo.findByRoleForUpdate(Role.ADMIN)).thenReturn(List.of(existingAdmin, existingFan));

        AdminUserService adminService = new AdminUserService(userRepo, auditRepo, FIXED_IST_CLOCK);
        RoleChangeResponse promoted = adminService.promoteToAdmin(2L, actor);
        assertEquals(EXPECTED_IST, promoted.changedAt());

        RoleChangeResponse demoted = adminService.demoteToFan(1L, actor);
        assertEquals(EXPECTED_IST, demoted.changedAt());
    }

    @Test
    void chatPersistenceUsesInjectedIstClock() {
        ChatMessageRepository chatRepo = mock(ChatMessageRepository.class);
        MatchRepository matchRepo = mock(MatchRepository.class);
        MatchCycleResultRepository resultRepo = mock(MatchCycleResultRepository.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);

        Match match = new Match("demo", "India", "Australia");
        when(matchRepo.findByIdForUpdate("demo")).thenReturn(Optional.of(match));
        when(resultRepo.existsByMatchIdAndCycle("demo", 1)).thenReturn(false);
        when(chatRepo.saveAndFlush(any(ChatMessage.class))).thenAnswer(inv -> inv.getArgument(0));

        ChatPersistenceService service = new ChatPersistenceService(
                chatRepo, matchRepo, resultRepo, publisher, FIXED_IST_CLOCK
        );
        ChatMessage saved = service.saveApprovedMessage("demo", 1, 10L, "Fan", "Great shot!");
        assertEquals(EXPECTED_IST, saved.getCreatedAt());
    }

    @Test
    void commentaryPersistenceUsesInjectedIstClockForClaimCompleteAndFail() {
        BallCommentaryRepository commentaryRepo = mock(BallCommentaryRepository.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());

        BallCommentary[] stored = new BallCommentary[1];
        when(commentaryRepo.saveAndFlush(any(BallCommentary.class))).thenAnswer(inv -> {
            stored[0] = inv.getArgument(0);
            return stored[0];
        });
        when(commentaryRepo.findByMatchIdAndSeq("demo", 7L)).thenAnswer(inv -> Optional.ofNullable(stored[0]));
        when(commentaryRepo.save(any(BallCommentary.class))).thenAnswer(inv -> inv.getArgument(0));

        BallCommentaryPersistenceService service = new BallCommentaryPersistenceService(
                commentaryRepo, publisher, txManager, FIXED_IST_CLOCK
        );
        boolean claimed = service.claimForGeneration(
                new CommentaryContext(
                        "demo", 7L, 1, 1, "India", "Australia",
                        0, 1, 4, 0, 4, null, false, true,
                        4, 0, "0.1", 24.0
                ),
                2,
                Duration.ofSeconds(30)
        );
        assertTrue(claimed);
        assertEquals(EXPECTED_IST, stored[0].getClaimedAt());
        assertEquals(EXPECTED_IST, stored[0].getCreatedAt());
        assertEquals(EXPECTED_IST, stored[0].getUpdatedAt());

        Clock laterClock = Clock.fixed(FIXED_INSTANT.plusSeconds(12), PersistedTimestampConfig.PERSISTED_ZONE);
        BallCommentaryPersistenceService laterService = new BallCommentaryPersistenceService(
                commentaryRepo, publisher, txManager, laterClock
        );
        laterService.markFailed("demo", 7L);
        assertEquals(EXPECTED_IST.plusSeconds(12), stored[0].getUpdatedAt());
        assertEquals(CommentaryStatus.FAILED, stored[0].getStatus());

        Clock completedClock = Clock.fixed(FIXED_INSTANT.plusSeconds(25), PersistedTimestampConfig.PERSISTED_ZONE);
        BallCommentaryPersistenceService completedService = new BallCommentaryPersistenceService(
                commentaryRepo, publisher, txManager, completedClock
        );
        completedService.markCompleted("demo", 7L, new CommentaryResult("Crisp cover drive!", "gemini", "flash"));
        assertEquals(EXPECTED_IST.plusSeconds(25), stored[0].getUpdatedAt());
        assertEquals(CommentaryStatus.COMPLETED, stored[0].getStatus());
    }

    @Test
    void predictionServiceUsesInjectedIstClockForCreateSettleAndVoid() {
        PredictionRepository predRepo = mock(PredictionRepository.class);
        MatchRepository matchRepo = mock(MatchRepository.class);
        MatchCycleResultRepository resultRepo = mock(MatchCycleResultRepository.class);
        BallRepository ballRepo = mock(BallRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);

        Match match = new Match("demo", "India", "Australia");
        when(matchRepo.findByIdForUpdate("demo")).thenReturn(Optional.of(match));
        when(resultRepo.existsByMatchIdAndCycle("demo", 1)).thenReturn(false);
        when(ballRepo.existsByMatchIdAndCycleAndInningsAndOverNumber("demo", 1, 1, 0)).thenReturn(false);
        when(predRepo.existsByMatchIdAndCycleAndInningsAndOverNumberAndUserId("demo", 1, 1, 0, 99L)).thenReturn(false);
        when(predRepo.saveAndFlush(any(Prediction.class))).thenAnswer(inv -> inv.getArgument(0));

        PredictionService service = new PredictionService(
                predRepo, matchRepo, resultRepo, ballRepo, userRepo, publisher, FIXED_IST_CLOCK, 20
        );
        AuthenticatedUser fan = new AuthenticatedUser(99L, "fan@example.com", "Fan", Role.FAN);
        PredictionResponse created = service.submitPrediction("demo", new CreatePredictionRequest(1, 0, "6-10"), fan);
        assertEquals(EXPECTED_IST, created.createdAt());
        assertNull(created.settledAt());

        Prediction pending = new Prediction();
        pending.setBucket("6-10");
        pending.setStatus(PredictionStatus.PENDING);
        Ball ball = new Ball();
        ball.setTotalRuns(4);
        when(predRepo.findByMatchIdAndCycleAndInningsAndOverNumberAndStatus("demo", 1, 1, 0, PredictionStatus.PENDING))
                .thenReturn(List.of(pending));
        when(ballRepo.findByMatchIdAndCycleAndInningsAndOverNumberOrderBySeqAsc("demo", 1, 1, 0))
                .thenReturn(List.of(ball));
        assertEquals(1, service.settleOver("demo", 1, 1, 0));
        assertEquals(EXPECTED_IST, pending.getSettledAt());
        assertEquals(PredictionStatus.SETTLED, pending.getStatus());

        Prediction future = new Prediction();
        future.setStatus(PredictionStatus.PENDING);
        when(predRepo.findByMatchIdAndCycleAndInningsAndOverNumberGreaterThanAndStatus("demo", 1, 1, 0, PredictionStatus.PENDING))
                .thenReturn(List.of(future));
        assertEquals(1, service.voidUnplayedOvers("demo", 1, 1, 0));
        assertEquals(EXPECTED_IST, future.getSettledAt());
        assertEquals(PredictionStatus.VOID, future.getStatus());
    }

    @Test
    void ballServiceUsesInjectedIstClockForBallsAndMatchCycleResults() {
        BallRepository ballRepo = mock(BallRepository.class);
        MatchRepository matchRepo = mock(MatchRepository.class);
        MatchCycleResultRepository resultRepo = mock(MatchCycleResultRepository.class);
        PredictionService predictionService = mock(PredictionService.class);
        BallCommentaryPersistenceService commentaryService = mock(BallCommentaryPersistenceService.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);

        Match match = new Match("demo", "India", "Australia");
        match.setCurrentCycle(1);
        match.setCurrentInnings(2);
        match.setTotalRuns(0);
        match.setWickets(0);
        match.setLegalBalls(0);

        when(matchRepo.findByIdForUpdate("demo")).thenReturn(Optional.of(match));
        when(matchRepo.save(any(Match.class))).thenAnswer(inv -> inv.getArgument(0));
        when(resultRepo.existsByMatchIdAndCycle("demo", 1)).thenReturn(false);
        when(ballRepo.summarizeInnings("demo", 1, 1)).thenReturn(new BallRepository.InningsAggregate(3L, 3L, 0L, 6L));
        when(ballRepo.findTopByMatchIdOrderBySeqDesc("demo")).thenReturn(Optional.empty());
        when(ballRepo.save(any(Ball.class))).thenAnswer(inv -> inv.getArgument(0));
        when(resultRepo.saveAndFlush(any(MatchCycleResult.class))).thenAnswer(inv -> inv.getArgument(0));

        BallService ballService = new BallService(
                ballRepo, matchRepo, resultRepo, predictionService, commentaryService, publisher, FIXED_IST_CLOCK, 20
        );
        BallResponse winningBall = ballService.createBall("demo", new CreateBallRequest(2, 0, 4, 0, false, true, null, "FOUR"));
        assertEquals(EXPECTED_IST, winningBall.createdAt());

        ArgumentCaptor<MatchCycleResult> resultCaptor = ArgumentCaptor.forClass(MatchCycleResult.class);
        verify(resultRepo).saveAndFlush(resultCaptor.capture());
        assertEquals(EXPECTED_IST, resultCaptor.getValue().getCompletedAt());
    }

    @Test
    void ballServiceLegacyBackfillUsesInjectedIstClock() {
        BallRepository ballRepo = mock(BallRepository.class);
        MatchRepository matchRepo = mock(MatchRepository.class);
        MatchCycleResultRepository resultRepo = mock(MatchCycleResultRepository.class);
        PredictionService predictionService = mock(PredictionService.class);
        BallCommentaryPersistenceService commentaryService = mock(BallCommentaryPersistenceService.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);

        Match match = new Match("demo", "India", "Australia");
        match.setCurrentCycle(1);
        match.setCurrentInnings(2);
        match.setTotalRuns(10);
        match.setWickets(0);
        match.setLegalBalls(1);

        when(matchRepo.findByIdForUpdate("demo")).thenReturn(Optional.of(match));
        when(matchRepo.save(any(Match.class))).thenAnswer(inv -> inv.getArgument(0));
        when(resultRepo.existsByMatchIdAndCycle("demo", 1)).thenReturn(false);
        when(ballRepo.summarizeInnings("demo", 1, 1)).thenReturn(new BallRepository.InningsAggregate(5L, 10L, 6L, 6L));
        when(ballRepo.findTopByMatchIdOrderBySeqDesc("demo")).thenReturn(Optional.empty());
        when(ballRepo.save(any(Ball.class))).thenAnswer(inv -> inv.getArgument(0));
        when(resultRepo.saveAndFlush(any(MatchCycleResult.class))).thenAnswer(inv -> inv.getArgument(0));

        BallService ballService = new BallService(
                ballRepo, matchRepo, resultRepo, predictionService, commentaryService, publisher, FIXED_IST_CLOCK, 20
        );
        ballService.createSimulatedBall("demo", 20, state -> new CreateBallRequest(state.innings(), state.overNumber(), 1, 0, false, true, null, "1"));

        ArgumentCaptor<MatchCycleResult> resultCaptor = ArgumentCaptor.forClass(MatchCycleResult.class);
        verify(resultRepo).saveAndFlush(resultCaptor.capture());
        assertEquals(EXPECTED_IST, resultCaptor.getValue().getCompletedAt());
    }

    @Test
    void simulatorRestartRecoveryIsIndependentOfJvmDefaultTimezone() throws Exception {
        TimeZone original = TimeZone.getDefault();
        try {
            // IST 20:00:00 == UTC 14:30:00. With UTC clock at 14:30:02, exactly 2s elapsed -> 3s remaining.
            assertRestartHold("UTC", EXPECTED_IST, FIXED_INSTANT.plusSeconds(2), true, FIXED_INSTANT.plusSeconds(5));
            assertRestartHold("America/New_York", EXPECTED_IST, FIXED_INSTANT.plusSeconds(2), true, FIXED_INSTANT.plusSeconds(5));
            // Future completion timestamp (20:00:05 IST while clock is 20:00:00 IST) clamps elapsed to 0 -> full 5s hold.
            assertRestartHold("UTC", EXPECTED_IST.plusSeconds(5), FIXED_INSTANT, true, FIXED_INSTANT.plusSeconds(5));
            // Expired transition timestamp (19:59:54 IST while clock is 20:00:00 IST -> 6s elapsed) -> does not hold.
            assertRestartHold("UTC", EXPECTED_IST.minusSeconds(6), FIXED_INSTANT, false, null);
            assertRestartHold("Asia/Kolkata", EXPECTED_IST.minusSeconds(6), FIXED_INSTANT, false, null);
        } finally {
            TimeZone.setDefault(original);
        }
    }

    private void assertRestartHold(
            String jvmTzId,
            LocalDateTime completedAtIst,
            Instant currentUtcInstant,
            boolean expectedPending,
            Instant expectedNextCycleAt) throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone(jvmTzId));

        BallService ballService = mock(BallService.class);
        MatchRepository matchRepo = mock(MatchRepository.class);
        MatchCycleResultRepository resultRepo = mock(MatchCycleResultRepository.class);
        BallEventGenerator generator = mock(BallEventGenerator.class);

        Match match = new Match("demo", "India", "Australia");
        match.setCurrentCycle(1);
        MatchCycleResult result = new MatchCycleResult();
        result.setMatchId("demo");
        result.setCycle(1);
        result.setCompletedAt(completedAtIst);

        when(matchRepo.findById("demo")).thenReturn(Optional.of(match));
        when(resultRepo.findByMatchIdAndCycle("demo", 1)).thenReturn(Optional.of(result));

        DemoSimulatorService simulator = new DemoSimulatorService(
                ballService, matchRepo, resultRepo, generator, "demo", 2500L, 20, true, 5000L
        );
        try {
            Method setClock = DemoSimulatorService.class.getDeclaredMethod("setClockForTests", Clock.class);
            setClock.setAccessible(true);
            setClock.invoke(simulator, Clock.fixed(currentUtcInstant, ZoneId.of("UTC")));

            Method shouldHold = DemoSimulatorService.class.getDeclaredMethod("shouldHoldForCycleTransition");
            shouldHold.setAccessible(true);
            boolean holding = (boolean) shouldHold.invoke(simulator);
            assertEquals(expectedPending, holding, "jvmTz=" + jvmTzId);

            if (expectedPending) {
                var status = simulator.buildStatus("demo", "status", null);
                assertEquals(Boolean.TRUE, status.get("transitionPending"));
                assertEquals(expectedNextCycleAt.toString(), status.get("nextCycleAt"));
            }
        } finally {
            simulator.shutdown();
        }
    }

    @Test
    void dtoJsonPreservesOffsetLessLocalDateTimeAndUtcInstantFormats() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        BallResponse ball = new BallResponse(1L, 1, 0, 4, 0, 4, false, true, null, "FOUR", EXPECTED_IST, 1);
        String ballJson = mapper.writeValueAsString(ball);
        assertTrue(ballJson.contains("\"createdAt\":\"2026-12-25T20:00:00\""), ballJson);
        assertFalse(ballJson.contains("2026-12-25T20:00:00Z"), ballJson);

        PredictionUpdateMessage update = new PredictionUpdateMessage(
                "prediction_update", "demo", 1, 1, 0, 8, "6-10", 1, FIXED_INSTANT
        );
        String updateJson = mapper.writeValueAsString(update);
        assertTrue(updateJson.contains("\"timestamp\":\"2026-12-25T14:30:00Z\""), updateJson);
    }

    @Test
    void noProductionSourceUsesImplicitLocalDateTimeNowOrSystemDefaultZone() throws IOException {
        Path mainSrc = Path.of("src/main/java");
        List<String> violations = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(mainSrc)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String content = Files.readString(path);
                if (content.contains("LocalDateTime.now()")) {
                    violations.add(path + ": LocalDateTime.now()");
                }
                if (content.contains("ZoneId.systemDefault()")) {
                    violations.add(path + ": ZoneId.systemDefault()");
                }
            }
        }
        assertTrue(violations.isEmpty(), "Implicit timezone calls remain: " + violations);
    }
}
