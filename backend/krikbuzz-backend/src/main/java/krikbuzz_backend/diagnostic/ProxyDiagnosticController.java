package krikbuzz_backend.diagnostic;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * TEMPORARY STAGING-ONLY diagnostic endpoint to observe Railway's public ingress proxy behavior.
 *
 * Removal checklist after verification:
 * 1. Delete this class and ProxyDiagnosticControllerTest.
 * 2. Revert the conditional permitAll() lines in SecurityConfig.java.
 * 3. Remove app.proxy-probe.* lines from application.properties.
 * 4. Remove PROXY_PROBE_ENABLED and PROXY_PROBE_TOKEN from Railway staging variables.
 *
 * Privacy & security guarantees:
 * - Bean is NOT registered unless PROXY_PROBE_ENABLED=true (disabled by default).
 * - Requires a constant-time match against PROXY_PROBE_TOKEN via X-Proxy-Probe-Token header.
 * - Never accesses the database, auth rate limiter, JWT layer, or simulator.
 * - Never logs or returns raw IP addresses, header values, tokens, or credentials.
 */
@RestController
@ConditionalOnProperty(name = "app.proxy-probe.enabled", havingValue = "true")
public class ProxyDiagnosticController {

    private static final Logger log = LoggerFactory.getLogger(ProxyDiagnosticController.class);

    public static final String PATH = "/api/health/proxy-diagnostic";
    public static final String TOKEN_HEADER = "X-Proxy-Probe-Token";

    // Fixed RFC 5737 synthetic documentation addresses used only for in-memory spoof-overwrite checks.
    static final String SYNTHETIC_XFF_PROBE = "198.51.100.77";
    static final String SYNTHETIC_XREAL_PROBE = "198.51.100.88";

    private static final Pattern IPV4_LITERAL = Pattern.compile(
            "^(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(?:\\.(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$"
    );
    private static final Pattern IPV6_CHARS = Pattern.compile("^[0-9a-fA-F:.]+$");

    private final byte[] expectedTokenBytes;
    private final boolean tokenConfigured;
    private final String bootSalt;

    public ProxyDiagnosticController(
            @Value("${app.proxy-probe.token:}") String token) {
        String trimmed = token != null ? token.trim() : "";
        this.tokenConfigured = !trimmed.isEmpty();
        this.expectedTokenBytes = trimmed.getBytes(StandardCharsets.UTF_8);

        byte[] saltBytes = new byte[32];
        new SecureRandom().nextBytes(saltBytes);
        this.bootSalt = Base64.getEncoder().encodeToString(saltBytes);
    }

    @GetMapping(PATH)
    public ResponseEntity<Map<String, Object>> inspect(
            HttpServletRequest request,
            @RequestHeader(value = TOKEN_HEADER, required = false) String suppliedToken) {
        if (!tokenConfigured) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        if (suppliedToken == null || suppliedToken.isBlank()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "forbidden"));
        }
        byte[] suppliedBytes = suppliedToken.trim().getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expectedTokenBytes, suppliedBytes)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "forbidden"));
        }

        List<String> xffValues = readHeaderList(request, "X-Forwarded-For");
        String xRealIpRaw = request.getHeader("X-Real-IP");
        String xRailwayEdgeRaw = request.getHeader("X-Railway-Edge");
        String cfConnectingRaw = request.getHeader("CF-Connecting-IP");

        boolean xffPresent = !xffValues.isEmpty();
        int xffHopCount = xffValues.size();
        boolean xffMatchesSentProbe = xffValues.stream().anyMatch(v -> matchesIpLiteral(v, SYNTHETIC_XFF_PROBE));

        boolean xRealIpPresent = xRealIpRaw != null && !xRealIpRaw.isBlank();
        boolean xRealIpMatchesSentProbe = xRealIpPresent && matchesIpLiteral(xRealIpRaw, SYNTHETIC_XREAL_PROBE);

        boolean xRailwayEdgePresent = xRailwayEdgeRaw != null && !xRailwayEdgeRaw.isBlank();
        boolean cfConnectingIpPresent = cfConnectingRaw != null && !cfConnectingRaw.isBlank();

        String peerRaw = request.getRemoteAddr();
        String peerClass = classifyIp(peerRaw);

        // Hash candidate client IP using per-boot salt solely to compare Network A vs Network B
        // after overwrite checks confirm edge headers are not client-spoofed.
        String candidateIp = selectCandidateIpForHash(xRealIpRaw, xffValues, peerRaw);
        String clientHash8 = hashClientId(candidateIp);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("peerClass", peerClass);
        body.put("xffPresent", xffPresent);
        body.put("xffHopCount", xffHopCount);
        body.put("xffMatchesSentProbe", xffMatchesSentProbe);
        body.put("xRealIpPresent", xRealIpPresent);
        body.put("xRealIpMatchesSentProbe", xRealIpMatchesSentProbe);
        body.put("xRailwayEdgePresent", xRailwayEdgePresent);
        body.put("cfConnectingIpPresent", cfConnectingIpPresent);
        body.put("clientHash8", clientHash8);

        log.info("Proxy diagnostic: peerClass={} xffPresent={} xffHopCount={} xffMatchesSentProbe={} xRealIpPresent={} xRealIpMatchesSentProbe={} xRailwayEdgePresent={} cfConnectingIpPresent={} clientHash8={}",
                peerClass, xffPresent, xffHopCount, xffMatchesSentProbe,
                xRealIpPresent, xRealIpMatchesSentProbe,
                xRailwayEdgePresent, cfConnectingIpPresent, clientHash8);

        return ResponseEntity.ok(body);
    }

    static String classifyIp(String raw) {
        byte[] ipv4OrIpv6 = parseNumericIpBytes(raw);
        if (ipv4OrIpv6 == null) {
            return "UNKNOWN";
        }
        if (ipv4OrIpv6.length == 4) {
            int b0 = ipv4OrIpv6[0] & 0xFF;
            int b1 = ipv4OrIpv6[1] & 0xFF;
            if (b0 == 0 && b1 == 0 && (ipv4OrIpv6[2] & 0xFF) == 0 && (ipv4OrIpv6[3] & 0xFF) == 0) {
                return "UNKNOWN";
            }
            if (b0 == 127) {
                return "LOOPBACK";
            }
            if (b0 == 10
                    || (b0 == 172 && b1 >= 16 && b1 <= 31)
                    || (b0 == 192 && b1 == 168)) {
                return "RFC1918";
            }
            if (b0 == 100 && b1 >= 64 && b1 <= 127) {
                return "CGNAT_100_64";
            }
            if (b0 == 169 && b1 == 254) {
                return "LINK_LOCAL";
            }
            return "PUBLIC";
        }
        // IPv6 (16 bytes, non-IPv4-mapped)
        if (isAllZero(ipv4OrIpv6)) {
            return "UNKNOWN";
        }
        if (isIpv6Loopback(ipv4OrIpv6)) {
            return "LOOPBACK";
        }
        int b0 = ipv4OrIpv6[0] & 0xFF;
        int b1 = ipv4OrIpv6[1] & 0xFF;
        // fe80::/10 link-local
        if (b0 == 0xFE && (b1 & 0xC0) == 0x80) {
            return "LINK_LOCAL";
        }
        // fc00::/7 unique local address (includes fd12::/16)
        if ((b0 & 0xFE) == 0xFC) {
            return "IPV6_ULA";
        }
        return "PUBLIC";
    }

    /**
     * Parses strictly numeric IPv4 or IPv6 literals WITHOUT performing any DNS lookup.
     * Unwraps IPv4-mapped IPv6 (::ffff:a.b.c.d) to 4 bytes. Returns null on malformed input.
     */
    static byte[] parseNumericIpBytes(String raw) {
        if (raw == null) {
            return null;
        }
        String candidate = raw.trim();
        if (candidate.isEmpty()) {
            return null;
        }
        // Strip IPv6 zone index (e.g. fe80::1%eth0) before validating numeric characters.
        int zoneIdx = candidate.indexOf('%');
        if (zoneIdx >= 0) {
            if (!candidate.contains(":")) {
                return null;
            }
            candidate = candidate.substring(0, zoneIdx);
        }
        if (candidate.isEmpty()) {
            return null;
        }

        if (IPV4_LITERAL.matcher(candidate).matches()) {
            return safeGetAddress(candidate);
        }
        if (candidate.contains(":") && IPV6_CHARS.matcher(candidate).matches() && isValidIpv6Shape(candidate)) {
            byte[] bytes = safeGetAddress(candidate);
            if (bytes != null && bytes.length == 16 && isIpv4MappedIpv6(bytes)) {
                return new byte[]{ bytes[12], bytes[13], bytes[14], bytes[15] };
            }
            return bytes;
        }
        return null;
    }

    private static boolean isValidIpv6Shape(String s) {
        // Reject leading/trailing single colons and triple+ colons; at most one "::".
        if (s.contains(":::")) {
            return false;
        }
        int doubleColonCount = 0;
        int idx = 0;
        while ((idx = s.indexOf("::", idx)) >= 0) {
            doubleColonCount++;
            idx += 2;
        }
        if (doubleColonCount > 1) {
            return false;
        }
        if (s.startsWith(":") && !s.startsWith("::")) {
            return false;
        }
        if (s.endsWith(":") && !s.endsWith("::")) {
            return false;
        }
        return true;
    }

    private static byte[] safeGetAddress(String numericLiteral) {
        try {
            return InetAddress.getByName(numericLiteral).getAddress();
        } catch (Exception ex) {
            return null;
        }
    }

    private static boolean matchesIpLiteral(String candidate, String targetLiteral) {
        byte[] a = parseNumericIpBytes(candidate);
        byte[] b = parseNumericIpBytes(targetLiteral);
        return a != null && b != null && MessageDigest.isEqual(a, b);
    }

    private static boolean isAllZero(byte[] bytes) {
        for (byte b : bytes) {
            if (b != 0) return false;
        }
        return true;
    }

    private static boolean isIpv6Loopback(byte[] bytes) {
        for (int i = 0; i < 15; i++) {
            if (bytes[i] != 0) return false;
        }
        return bytes[15] == 1;
    }

    private static boolean isIpv4MappedIpv6(byte[] bytes) {
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) return false;
        }
        return (bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF;
    }

    private static List<String> readHeaderList(HttpServletRequest request, String name) {
        Enumeration<String> headers = request.getHeaders(name);
        if (headers == null) {
            return Collections.emptyList();
        }
        List<String> values = new ArrayList<>();
        while (headers.hasMoreElements()) {
            String raw = headers.nextElement();
            if (raw == null || raw.isBlank()) {
                continue;
            }
            for (String part : raw.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    values.add(trimmed);
                }
            }
        }
        return values;
    }

    private static String selectCandidateIpForHash(String xRealIpRaw, List<String> xffValues, String peerRaw) {
        byte[] real = parseNumericIpBytes(xRealIpRaw);
        if (real != null) {
            return canonicalHex(real);
        }
        for (String v : xffValues) {
            byte[] parsed = parseNumericIpBytes(v);
            if (parsed != null) {
                return canonicalHex(parsed);
            }
        }
        byte[] peer = parseNumericIpBytes(peerRaw);
        return peer != null ? canonicalHex(peer) : "UNKNOWN";
    }

    private static String canonicalHex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }

    String hashClientId(String canonicalKey) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((bootSalt + ":" + canonicalKey).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 8);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
