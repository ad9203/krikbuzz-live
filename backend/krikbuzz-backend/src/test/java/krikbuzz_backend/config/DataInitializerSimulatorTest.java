package krikbuzz_backend.config;

import krikbuzz_backend.entity.Match;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.service.AuthService;
import krikbuzz_backend.service.MatchService;
import krikbuzz_backend.simulator.DemoSimulatorService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.CommandLineRunner;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DataInitializerSimulatorTest {

    @Test
    void startsSimulatorWhenEnabledAndAutoStartAreBothTrue() throws Exception {
        MatchRepository matchRepository = mock(MatchRepository.class);
        MatchService matchService = mock(MatchService.class);
        AuthService authService = mock(AuthService.class);
        DemoSimulatorService simulatorService = mock(DemoSimulatorService.class);

        when(matchRepository.existsById("demo")).thenReturn(false);
        when(matchService.reconcileAllMatches()).thenReturn(1);

        DataInitializer initializer = new DataInitializer();
        CommandLineRunner runner = initializer.initializeMatches(
                matchRepository,
                matchService,
                authService,
                simulatorService,
                "admin@example.com",
                "test-placeholder-password",
                "Admin",
                true,
                true
        );

        runner.run();

        verify(matchRepository, times(1)).existsById("demo");
        verify(matchRepository, times(1)).save(any(Match.class));
        verify(matchService, times(1)).reconcileAllMatches();
        verify(authService, times(1)).provisionAdminIfConfigured("admin@example.com", "test-placeholder-password", "Admin");
        verify(simulatorService, times(1)).start();
    }

    @Test
    void doesNotStartSimulatorWhenAutoStartIsFalse() throws Exception {
        MatchRepository matchRepository = mock(MatchRepository.class);
        MatchService matchService = mock(MatchService.class);
        AuthService authService = mock(AuthService.class);
        DemoSimulatorService simulatorService = mock(DemoSimulatorService.class);

        when(matchRepository.existsById("demo")).thenReturn(true);
        when(matchService.reconcileAllMatches()).thenReturn(0);

        DataInitializer initializer = new DataInitializer();
        CommandLineRunner runner = initializer.initializeMatches(
                matchRepository,
                matchService,
                authService,
                simulatorService,
                "",
                "",
                "Admin",
                true,
                false
        );

        runner.run();

        verify(matchRepository, times(1)).existsById("demo");
        verify(matchRepository, never()).save(any(Match.class));
        verify(matchService, times(1)).reconcileAllMatches();
        verify(authService, times(1)).provisionAdminIfConfigured("", "", "Admin");
        verify(simulatorService, never()).start();
    }

    @Test
    void doesNotStartSimulatorWhenSimulatorMasterSwitchIsDisabled() throws Exception {
        MatchRepository matchRepository = mock(MatchRepository.class);
        MatchService matchService = mock(MatchService.class);
        AuthService authService = mock(AuthService.class);
        DemoSimulatorService simulatorService = mock(DemoSimulatorService.class);

        when(matchRepository.existsById("demo")).thenReturn(true);
        when(matchService.reconcileAllMatches()).thenReturn(0);

        DataInitializer initializer = new DataInitializer();
        CommandLineRunner runner = initializer.initializeMatches(
                matchRepository,
                matchService,
                authService,
                simulatorService,
                "",
                "",
                "Admin",
                false,
                true
        );

        runner.run();

        verify(matchRepository, times(1)).existsById("demo");
        verify(matchRepository, never()).save(any(Match.class));
        verify(matchService, times(1)).reconcileAllMatches();
        verify(authService, times(1)).provisionAdminIfConfigured("", "", "Admin");
        verify(simulatorService, never()).start();
    }
}
