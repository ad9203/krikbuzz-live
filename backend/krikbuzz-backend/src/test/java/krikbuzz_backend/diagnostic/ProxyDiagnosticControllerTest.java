package krikbuzz_backend.diagnostic;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ProxyDiagnosticControllerTest {

    @Test
    void classifiesIpv4Ipv6MappedAndMalformedAddressesSafely() {
        // Loopback
        assertEquals("LOOPBACK", ProxyDiagnosticController.classifyIp("127.0.0.1"));
        assertEquals("LOOPBACK", ProxyDiagnosticController.classifyIp("127.255.0.5"));
        assertEquals("LOOPBACK", ProxyDiagnosticController.classifyIp("::1"));
        assertEquals("LOOPBACK", ProxyDiagnosticController.classifyIp("0:0:0:0:0:0:0:1"));
        assertEquals("LOOPBACK", ProxyDiagnosticController.classifyIp("::ffff:127.0.0.1"));

        // RFC1918
        assertEquals("RFC1918", ProxyDiagnosticController.classifyIp("10.0.0.5"));
        assertEquals("RFC1918", ProxyDiagnosticController.classifyIp("172.16.0.1"));
        assertEquals("RFC1918", ProxyDiagnosticController.classifyIp("172.31.255.254"));
        assertEquals("RFC1918", ProxyDiagnosticController.classifyIp("192.168.1.42"));
        assertEquals("RFC1918", ProxyDiagnosticController.classifyIp("::ffff:10.1.2.3"));

        // Boundaries outside RFC1918 / CGNAT
        assertEquals("PUBLIC", ProxyDiagnosticController.classifyIp("172.15.255.255"));
        assertEquals("PUBLIC", ProxyDiagnosticController.classifyIp("172.32.0.1"));
        assertEquals("PUBLIC", ProxyDiagnosticController.classifyIp("100.63.255.255"));
        assertEquals("PUBLIC", ProxyDiagnosticController.classifyIp("100.128.0.1"));

        // CGNAT 100.64.0.0/10
        assertEquals("CGNAT_100_64", ProxyDiagnosticController.classifyIp("100.64.0.1"));
        assertEquals("CGNAT_100_64", ProxyDiagnosticController.classifyIp("100.127.255.254"));
        assertEquals("CGNAT_100_64", ProxyDiagnosticController.classifyIp("::ffff:100.64.10.20"));

        // Link-local
        assertEquals("LINK_LOCAL", ProxyDiagnosticController.classifyIp("169.254.1.1"));
        assertEquals("LINK_LOCAL", ProxyDiagnosticController.classifyIp("fe80::1"));
        assertEquals("LINK_LOCAL", ProxyDiagnosticController.classifyIp("fe80::1%eth0"));
        assertEquals("LINK_LOCAL", ProxyDiagnosticController.classifyIp("febf::1"));

        // IPv6 ULA (fc00::/7 including fd12::/16)
        assertEquals("IPV6_ULA", ProxyDiagnosticController.classifyIp("fc00::1"));
        assertEquals("IPV6_ULA", ProxyDiagnosticController.classifyIp("fd12:3456:789a::1"));

        // Public IPv4 / IPv6
        assertEquals("PUBLIC", ProxyDiagnosticController.classifyIp("203.0.113.10"));
        assertEquals("PUBLIC", ProxyDiagnosticController.classifyIp("2001:db8::1"));
        assertEquals("PUBLIC", ProxyDiagnosticController.classifyIp("::ffff:203.0.113.10"));

        // Malformed / unspecified / non-IP literal -> UNKNOWN (never throws or DNS-resolves)
        assertEquals("UNKNOWN", ProxyDiagnosticController.classifyIp(null));
        assertEquals("UNKNOWN", ProxyDiagnosticController.classifyIp(""));
        assertEquals("UNKNOWN", ProxyDiagnosticController.classifyIp("   "));
        assertEquals("UNKNOWN", ProxyDiagnosticController.classifyIp("0.0.0.0"));
        assertEquals("UNKNOWN", ProxyDiagnosticController.classifyIp("::"));
        assertEquals("UNKNOWN", ProxyDiagnosticController.classifyIp("example.com"));
        assertEquals("UNKNOWN", ProxyDiagnosticController.classifyIp("203.0.113.10:8080"));
        assertEquals("UNKNOWN", ProxyDiagnosticController.classifyIp("999.0.0.1"));
        assertEquals("UNKNOWN", ProxyDiagnosticController.classifyIp("2001:::1"));
        assertEquals("UNKNOWN", ProxyDiagnosticController.classifyIp("2001::1::2"));
        assertEquals("UNKNOWN", ProxyDiagnosticController.classifyIp("10.0.0.1%eth0"));
    }

    @Test
    void inspectsHeadersSpoofMarkersAndHashesConsistentlyWithoutLeakingValues() {
        ProxyDiagnosticController controller = new ProxyDiagnosticController("test-probe-token-123");

        MockHttpServletRequest req1 = new MockHttpServletRequest();
        req1.setRemoteAddr("100.64.5.10");
        req1.addHeader("X-Forwarded-For", "198.51.100.77, 203.0.113.9");
        req1.addHeader("X-Real-IP", "198.51.100.88");
        req1.addHeader("X-Railway-Edge", "iad");

        var resp1 = controller.inspect(req1, "test-probe-token-123");
        assertEquals(200, resp1.getStatusCode().value());
        Map<String, Object> body1 = resp1.getBody();
        assertNotNull(body1);
        assertEquals(Set.of(
                "peerClass", "xffPresent", "xffHopCount", "xffMatchesSentProbe",
                "xRealIpPresent", "xRealIpMatchesSentProbe",
                "xRailwayEdgePresent", "cfConnectingIpPresent", "clientHash8"
        ), body1.keySet());
        assertEquals("CGNAT_100_64", body1.get("peerClass"));
        assertEquals(true, body1.get("xffPresent"));
        assertEquals(2, body1.get("xffHopCount"));
        assertEquals(true, body1.get("xffMatchesSentProbe"));
        assertEquals(true, body1.get("xRealIpPresent"));
        assertEquals(true, body1.get("xRealIpMatchesSentProbe"));
        assertEquals(true, body1.get("xRailwayEdgePresent"));
        assertEquals(false, body1.get("cfConnectingIpPresent"));
        String hash1 = String.valueOf(body1.get("clientHash8"));
        assertTrue(hash1.matches("^[0-9a-f]{8}$"));

        // Never leak raw IPs, tokens, or edge markers anywhere in response payload
        String serialized = body1.toString();
        assertFalse(serialized.contains("100.64.5.10"));
        assertFalse(serialized.contains("198.51.100.77"));
        assertFalse(serialized.contains("198.51.100.88"));
        assertFalse(serialized.contains("203.0.113.9"));
        assertFalse(serialized.contains("iad"));
        assertFalse(serialized.contains("test-probe-token-123"));

        // Same client IP hashes identically within the same instance; different client IP differs
        var respSame = controller.inspect(req1, "test-probe-token-123");
        assertEquals(hash1, respSame.getBody().get("clientHash8"));

        MockHttpServletRequest req2 = new MockHttpServletRequest();
        req2.setRemoteAddr("100.64.5.10");
        req2.addHeader("X-Real-IP", "203.0.113.42");
        var respOther = controller.inspect(req2, "test-probe-token-123");
        assertEquals(false, respOther.getBody().get("xffPresent"));
        assertEquals(0, respOther.getBody().get("xffHopCount"));
        assertEquals(false, respOther.getBody().get("xRealIpMatchesSentProbe"));
        assertNotEquals(hash1, respOther.getBody().get("clientHash8"));

        // Missing configured token fails closed with 404 even when enabled
        ProxyDiagnosticController unconfigured = new ProxyDiagnosticController("   ");
        assertEquals(404, unconfigured.inspect(req1, "anything").getStatusCode().value());

        // Missing / invalid token fails with 403
        assertEquals(403, controller.inspect(req1, null).getStatusCode().value());
        assertEquals(403, controller.inspect(req1, "wrong-token").getStatusCode().value());
    }

    @Nested
    @SpringBootTest
    @AutoConfigureMockMvc
    @ActiveProfiles("test")
    class DisabledByDefaultIntegrationTest {
        @Autowired private MockMvc mockMvc;
        @Autowired private ApplicationContext context;

        @Test
        void beanIsAbsentAndEndpointIsNotExposedWhenDisabled() throws Exception {
            assertFalse(context.containsBean("proxyDiagnosticController"));
            mockMvc.perform(get(ProxyDiagnosticController.PATH))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    @SpringBootTest
    @AutoConfigureMockMvc
    @ActiveProfiles("test")
    class EnabledIntegrationTest {
        @Autowired private MockMvc mockMvc;

        @DynamicPropertySource
        static void enableProbe(DynamicPropertyRegistry registry) {
            registry.add("app.proxy-probe.enabled", () -> "true");
            registry.add("app.proxy-probe.token", () -> "staging-diagnostic-secret-token");
        }

        @Test
        void enforcesProbeTokenAndReturnsPrivacyPreservingReport() throws Exception {
            mockMvc.perform(get(ProxyDiagnosticController.PATH))
                    .andExpect(status().isForbidden());

            mockMvc.perform(get(ProxyDiagnosticController.PATH)
                            .header(ProxyDiagnosticController.TOKEN_HEADER, "invalid-token"))
                    .andExpect(status().isForbidden());

            MvcResult res = mockMvc.perform(get(ProxyDiagnosticController.PATH)
                            .header(ProxyDiagnosticController.TOKEN_HEADER, "staging-diagnostic-secret-token")
                            .header("X-Forwarded-For", "203.0.113.55")
                            .header("X-Real-IP", "203.0.113.55")
                            .header("CF-Connecting-IP", "203.0.113.55")
                            .with(req -> {
                                req.setRemoteAddr("fd12:1234::1");
                                return req;
                            }))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.peerClass").value("IPV6_ULA"))
                    .andExpect(jsonPath("$.xffPresent").value(true))
                    .andExpect(jsonPath("$.xffHopCount").value(1))
                    .andExpect(jsonPath("$.xffMatchesSentProbe").value(false))
                    .andExpect(jsonPath("$.xRealIpPresent").value(true))
                    .andExpect(jsonPath("$.xRealIpMatchesSentProbe").value(false))
                    .andExpect(jsonPath("$.xRailwayEdgePresent").value(false))
                    .andExpect(jsonPath("$.cfConnectingIpPresent").value(true))
                    .andExpect(jsonPath("$.clientHash8").isString())
                    .andReturn();

            String json = res.getResponse().getContentAsString();
            assertFalse(json.contains("203.0.113.55"));
            assertFalse(json.contains("fd12:1234::1"));
            assertFalse(json.contains("staging-diagnostic-secret-token"));
        }
    }
}
