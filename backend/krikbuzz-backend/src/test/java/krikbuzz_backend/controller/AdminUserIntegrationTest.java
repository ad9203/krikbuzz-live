package krikbuzz_backend.controller;

import krikbuzz_backend.entity.Match;
import krikbuzz_backend.entity.Role;
import krikbuzz_backend.entity.RoleChangeAudit;
import krikbuzz_backend.entity.User;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.repository.RoleChangeAuditRepository;
import krikbuzz_backend.repository.UserRepository;
import krikbuzz_backend.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminUserIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RoleChangeAuditRepository auditRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private AuthService authService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        auditRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        userRepository.deleteAll();
        matchRepository.save(new Match("demo", "India", "Australia"));
    }

    @Test
    void initialAdminProvisioningIsIdempotentAndDoesNotResetPassword() {
        authService.provisionAdminIfConfigured("root@example.com", "InitialPass123!", "Root Admin");
        User initial = userRepository.findByEmail("root@example.com").orElseThrow();
        String originalHash = initial.getPasswordHash();
        assertEquals(Role.ADMIN, initial.getRole());

        // Calling again with a different password must NOT overwrite or duplicate the account.
        authService.provisionAdminIfConfigured("ROOT@example.com", "DifferentPass999!", "Changed Name");

        assertEquals(1, userRepository.count());
        User after = userRepository.findByEmail("root@example.com").orElseThrow();
        assertEquals(originalHash, after.getPasswordHash());
        assertEquals("Root Admin", after.getName());
        assertTrue(passwordEncoder.matches("InitialPass123!", after.getPasswordHash()));
        assertFalse(passwordEncoder.matches("DifferentPass999!", after.getPasswordHash()));
    }

    @Test
    void promotesDemotesListsUsersRecordsAuditAndReflectsLiveDbRolesInOldJwt() throws Exception {
        // Provision initial admin
        authService.provisionAdminIfConfigured("admin1@example.com", "AdminOne123!", "Admin One");
        User admin1 = userRepository.findByEmail("admin1@example.com").orElseThrow();
        String admin1Token = login("admin1@example.com", "AdminOne123!");

        // Public signup always assigns FAN even when client sends role=ADMIN
        String fanSignupJson = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"fan1@example.com","password":"FanPass123!","name":"Fan One","role":"ADMIN"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.role").value("FAN"))
                .andReturn().getResponse().getContentAsString();
        JsonNode fanNode = objectMapper.readTree(fanSignupJson);
        Long fanId = fanNode.get("user").get("id").asLong();
        String oldFanToken = fanNode.get("token").asString();

        // Anonymous rejected (401)
        mockMvc.perform(get("/api/admin/users"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/admin/users/" + fanId + "/promote"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/admin/users/" + admin1.getId() + "/demote"))
                .andExpect(status().isUnauthorized());

        // FAN rejected (403)
        mockMvc.perform(get("/api/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldFanToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/admin/users/" + fanId + "/promote")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldFanToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/admin/users/" + admin1.getId() + "/demote")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldFanToken))
                .andExpect(status().isForbidden());

        // ADMIN lists users without exposing passwordHash
        mockMvc.perform(get("/api/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].passwordHash").doesNotExist())
                .andExpect(jsonPath("$[1].passwordHash").doesNotExist());

        // Last-admin protection blocks demoting sole admin (409)
        mockMvc.perform(post("/api/admin/users/" + admin1.getId() + "/demote")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token))
                .andExpect(status().isConflict());
        assertEquals(Role.ADMIN, userRepository.findById(admin1.getId()).orElseThrow().getRole());

        // Promote FAN -> ADMIN
        mockMvc.perform(post("/api/admin/users/" + fanId + "/promote")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("ADMIN"))
                .andExpect(jsonPath("$.previousRole").value("FAN"))
                .andExpect(jsonPath("$.newRole").value("ADMIN"))
                .andExpect(jsonPath("$.changedByUserId").value(admin1.getId()))
                .andExpect(jsonPath("$.changedAt").isNotEmpty());

        // Promoting an already-ADMIN returns 409
        mockMvc.perform(post("/api/admin/users/" + fanId + "/promote")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token))
                .andExpect(status().isConflict());

        // Old FAN JWT immediately gains ADMIN access because filter reads live DB role
        mockMvc.perform(get("/api/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldFanToken))
                .andExpect(status().isOk());

        // Now demote admin1 -> FAN using newly promoted admin (oldFanToken)
        mockMvc.perform(post("/api/admin/users/" + admin1.getId() + "/demote")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldFanToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("FAN"))
                .andExpect(jsonPath("$.previousRole").value("ADMIN"))
                .andExpect(jsonPath("$.newRole").value("FAN"))
                .andExpect(jsonPath("$.changedByUserId").value(fanId));

        // Demoted admin's OLD JWT immediately loses ADMIN privileges (403)
        mockMvc.perform(get("/api/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/matches/demo/simulate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token))
                .andExpect(status().isForbidden());

        // /api/auth/me reflects updated FAN role on demoted admin's old token
        mockMvc.perform(get("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("FAN"));

        // Demoting an already-FAN returns 409
        mockMvc.perform(post("/api/admin/users/" + admin1.getId() + "/demote")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldFanToken))
                .andExpect(status().isConflict());

        // Now fanId is the last remaining ADMIN — demoting self/last admin is blocked (409)
        mockMvc.perform(post("/api/admin/users/" + fanId + "/demote")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldFanToken))
                .andExpect(status().isConflict());

        // Unknown target returns 404
        mockMvc.perform(post("/api/admin/users/999999/promote")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldFanToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/admin/users/999999/demote")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldFanToken))
                .andExpect(status().isNotFound());

        // Verify persisted audit trail (2 successful transitions)
        List<RoleChangeAudit> audits = auditRepository.findAllByOrderByChangedAtDescIdDesc();
        assertEquals(2, audits.size());

        RoleChangeAudit latest = audits.get(0);
        assertEquals(fanId, latest.getActorUserId());
        assertEquals(admin1.getId(), latest.getTargetUserId());
        assertEquals(Role.ADMIN, latest.getPreviousRole());
        assertEquals(Role.FAN, latest.getNewRole());
        assertNotNull(latest.getChangedAt());

        RoleChangeAudit first = audits.get(1);
        assertEquals(admin1.getId(), first.getActorUserId());
        assertEquals(fanId, first.getTargetUserId());
        assertEquals(Role.FAN, first.getPreviousRole());
        assertEquals(Role.ADMIN, first.getNewRole());
        assertNotNull(first.getChangedAt());
    }

    private String login(String email, String password) throws Exception {
        String body = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).get("token").asString();
    }
}
