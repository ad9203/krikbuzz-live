package krikbuzz_backend.config;

import krikbuzz_backend.entity.Match;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.service.AuthService;
import krikbuzz_backend.service.MatchService;
import krikbuzz_backend.simulator.DemoSimulatorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.LocalDateTime;

@Configuration
public class DataInitializer {

    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);

    @Bean
    CommandLineRunner initializeMatches(
            MatchRepository matchRepository,
            MatchService matchService,
            AuthService authService,
            DemoSimulatorService simulatorService,
            @Qualifier(PersistedTimestampConfig.BEAN_NAME) Clock persistedTimestampClock,
            @Value("${app.admin.email:}") String adminEmail,
            @Value("${app.admin.password:}") String adminPassword,
            @Value("${app.admin.name:Admin}") String adminName,
            @Value("${app.simulator.enabled:true}") boolean simulatorEnabled,
            @Value("${app.simulator.auto-start:false}") boolean simulatorAutoStart) {

        return args -> {
            if (!matchRepository.existsById("demo")) {
                Match demoMatch = new Match("demo", "India", "Australia");
                demoMatch.setCreatedAt(LocalDateTime.now(persistedTimestampClock));
                matchRepository.save(demoMatch);
                log.info("Demo match created successfully.");
            } else {
                log.info("Demo match already exists.");
            }

            int reconciled = matchService.reconcileAllMatches();
            if (reconciled > 0) {
                log.info("Reconciled summary counters for {} match(es) from persisted ball events.", reconciled);
            }

            authService.provisionAdminIfConfigured(adminEmail, adminPassword, adminName);

            if (simulatorEnabled && simulatorAutoStart) {
                simulatorService.start();
            } else {
                log.info("Demo match simulator auto-start is disabled (SIMULATOR_AUTO_START={}).", simulatorAutoStart);
            }
        };
    }
}
