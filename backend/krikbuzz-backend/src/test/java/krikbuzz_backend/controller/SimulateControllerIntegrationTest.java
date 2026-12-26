package krikbuzz_backend.controller;

import krikbuzz_backend.entity.Match;
import krikbuzz_backend.entity.Role;
import krikbuzz_backend.entity.User;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.repository.RoleChangeAuditRepository;
import krikbuzz_backend.repository.UserRepository;
import krikbuzz_backend.security.JwtService;
import krikbuzz_backend.simulator.DemoSimulatorService;
import org.junit.jupiter.api.AfterEach;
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
class SimulateControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DemoSimulatorService simulatorService;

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

    private String fanToken;
    private String adminToken;

    @BeforeEach
    void setUp() {
        simulatorService.stop();
        auditRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        userRepository.deleteAll();

        matchRepository.save(new Match("demo", "India", "Australia"));
        matchRepository.save(new Match("other", "England", "New Zealand"));

        User fan = userRepository.save(new User("sim-fan@example.com", "hash", "Fan", Role.FAN));
        User admin = userRepository.save(new User("sim-admin@example.com", "hash", "Admin", Role.ADMIN));
        fanToken = jwtService.generateToken(fan);
        adminToken = jwtService.generateToken(admin);
    }

    @AfterEach
    void tearDown() {
        simulatorService.stop();
    }

    @Test
    void enforcesAuthAndSupportsStartStopStatusStepForAdmin() throws Exception {
        // Anonymous -> 401
        mockMvc.perform(post("/api/matches/demo/simulate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"start\"}"))
                .andExpect(status().isUnauthorized());

        // FAN -> 403 for all actions
        for (String action : new String[]{"status", "start", "stop", "step"}) {
            mockMvc.perform(post("/api/matches/demo/simulate")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + fanToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"action\":\"" + action + "\"}"))
                    .andExpect(status().isForbidden());
        }

        // ADMIN status (default when body omitted)
        mockMvc.perform(post("/api/matches/demo/simulate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matchId").value("demo"))
                .andExpect(jsonPath("$.action").value("status"))
                .andExpect(jsonPath("$.running").value(false))
                .andExpect(jsonPath("$.currentCycle").value(1));

        // ADMIN step generates exactly one ball and updates scoreboard
        mockMvc.perform(post("/api/matches/demo/simulate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"step\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.latestSeq").value(1))
                .andExpect(jsonPath("$.lastBall.seq").value(1));

        // Public ball history returns seq 1
        mockMvc.perform(get("/api/matches/demo/balls").param("since", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balls[0].seq").value(1));

        // ADMIN start and stop
        mockMvc.perform(post("/api/matches/demo/simulate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"start\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.running").value(true));

        mockMvc.perform(post("/api/matches/demo/simulate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"stop\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.running").value(false));

        // Non-demo match rejected for start/step (400); missing match (404); bad action (400)
        mockMvc.perform(post("/api/matches/other/simulate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"start\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/matches/missing/simulate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/matches/demo/simulate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"destroy\"}"))
                .andExpect(status().isBadRequest());
    }
}
