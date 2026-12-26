package krikbuzz_backend.controller;

import krikbuzz_backend.entity.Match;
import krikbuzz_backend.entity.Role;
import krikbuzz_backend.entity.User;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.repository.RoleChangeAuditRepository;
import krikbuzz_backend.repository.UserRepository;
import krikbuzz_backend.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApiContractMockMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RoleChangeAuditRepository auditRepository;

    @Autowired
    private JwtService jwtService;

    private String adminToken;

    @BeforeEach
    void setUp() {
        auditRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        userRepository.deleteAll();
        matchRepository.save(new Match("demo", "India", "Australia"));
        User admin = userRepository.save(new User("admin-contract@example.com", "unused-hash", "Admin", Role.ADMIN));
        adminToken = jwtService.generateToken(admin);
    }

    @Test
    void healthReturnsOk() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"));
    }

    @Test
    void readinessIsPubliclyAccessibleAndReturnsReady() throws Exception {
        mockMvc.perform(get("/api/health/ready"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ready"));
    }

    @Test
    void matchesIncludesExistingAndPhaseOneFields() throws Exception {
        mockMvc.perform(get("/api/matches"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("demo"))
                .andExpect(jsonPath("$[0].teamA").value("India"))
                .andExpect(jsonPath("$[0].teamB").value("Australia"))
                .andExpect(jsonPath("$[0].status").value("LIVE"))
                .andExpect(jsonPath("$[0].currentInnings").value(1))
                .andExpect(jsonPath("$[0].totalRuns").value(0))
                .andExpect(jsonPath("$[0].wickets").value(0))
                .andExpect(jsonPath("$[0].legalBalls").value(0))
                .andExpect(jsonPath("$[0].overs").value("0.0"))
                .andExpect(jsonPath("$[0].runRate").value(0.0))
                .andExpect(jsonPath("$[0].currentCycle").value(1));
    }

    @Test
    void postBallUpdatesMatchAndBallHistory() throws Exception {
        mockMvc.perform(post("/api/matches/demo/balls")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "innings": 1,
                                  "overNumber": 0,
                                  "batterRuns": 4,
                                  "extraRuns": 0,
                                  "wicket": false,
                                  "legalDelivery": true,
                                  "extraType": null,
                                  "commentary": "FOUR!"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.seq").value(1))
                .andExpect(jsonPath("$.totalRuns").value(4));

        mockMvc.perform(get("/api/matches"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].totalRuns").value(4))
                .andExpect(jsonPath("$[0].legalBalls").value(1))
                .andExpect(jsonPath("$[0].overs").value("0.1"))
                .andExpect(jsonPath("$[0].runRate").value(24.0));

        mockMvc.perform(get("/api/matches/demo/balls").param("since", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balls[0].seq").value(1))
                .andExpect(jsonPath("$.balls[0].cycle").value(1));
    }

    @Test
    void errorPathsPreserveExpectedStatusCodes() throws Exception {
        mockMvc.perform(get("/api/matches/missing/balls").param("since", "0"))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/matches/demo/balls").param("since", "-1"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/matches/demo/balls")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "innings": 1,
                                  "overNumber": 0,
                                  "batterRuns": -2,
                                  "extraRuns": 0,
                                  "wicket": false,
                                  "legalDelivery": true
                                }
                                """))
                .andExpect(status().isBadRequest());
    }
}
