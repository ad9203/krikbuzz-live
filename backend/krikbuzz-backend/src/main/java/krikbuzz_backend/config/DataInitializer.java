package krikbuzz_backend.config;

import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.entity.Match;

import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class DataInitializer {

    @Bean
    CommandLineRunner initializeMatches(
            MatchRepository matchRepository) {

        return args -> {

            if (!matchRepository.existsById("demo")) {

                Match demoMatch = new Match(
                    "demo",
                    "India",
                    "Australia"
                );

                matchRepository.save(demoMatch);

                System.out.println(
                    "Demo match created successfully!"
                );
            } else {

                System.out.println(
                    "Demo match already exists!"
                );
            }
        };
    }
}