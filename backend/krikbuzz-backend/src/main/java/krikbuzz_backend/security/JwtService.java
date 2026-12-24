package krikbuzz_backend.security;

import krikbuzz_backend.entity.Role;
import krikbuzz_backend.entity.User;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@Service
public class JwtService {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String EXPECTED_ALG = "HS256";
    private static final int MIN_SECRET_BYTES = 32;
    private static final Base64.Encoder BASE64_URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder BASE64_URL_DECODER = Base64.getUrlDecoder();

    private final byte[] secretBytes;
    private final long expirationMs;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public JwtService(
            @Value("${app.jwt.secret:}") String secret,
            @Value("${app.jwt.expiration-ms:86400000}") long expirationMs,
            ObjectMapper objectMapper) {
        this(secret, expirationMs, objectMapper, Clock.systemUTC());
    }

    JwtService(String secret, long expirationMs, ObjectMapper objectMapper, Clock clock) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("JWT_SECRET environment variable must be configured");
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("JWT_SECRET must be at least " + MIN_SECRET_BYTES + " bytes long");
        }
        if (expirationMs <= 0) {
            throw new IllegalStateException("app.jwt.expiration-ms must be positive");
        }
        this.secretBytes = bytes;
        this.expirationMs = expirationMs;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public record JwtClaims(
            Long userId,
            String email,
            String name,
            Role role,
            Instant issuedAt,
            Instant expiresAt
    ) {}

    public String generateToken(User user) {
        Instant now = clock.instant();
        Instant expiresAt = now.plusMillis(expirationMs);

        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", EXPECTED_ALG);
        header.put("typ", "JWT");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sub", String.valueOf(user.getId()));
        payload.put("email", user.getEmail());
        payload.put("name", user.getName());
        payload.put("role", user.getRole().name());
        payload.put("iat", now.getEpochSecond());
        payload.put("exp", expiresAt.getEpochSecond());

        String encodedHeader = encodeJson(header);
        String encodedPayload = encodeJson(payload);
        String signingInput = encodedHeader + "." + encodedPayload;
        String signature = BASE64_URL_ENCODER.encodeToString(sign(signingInput));
        return signingInput + "." + signature;
    }

    public Optional<JwtClaims> parseAndValidate(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }

        try {
            // 1. Validate header strictly (blocks alg:none and algorithm confusion)
            Map<String, Object> header = decodeJson(parts[0]);
            if (!EXPECTED_ALG.equals(header.get("alg"))) {
                return Optional.empty();
            }

            // 2. Verify HMAC-SHA256 signature in constant time
            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = sign(signingInput);
            byte[] providedSig = BASE64_URL_DECODER.decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, providedSig)) {
                return Optional.empty();
            }

            // 3. Parse claims and enforce expiration
            Map<String, Object> claims = decodeJson(parts[1]);
            Object subObj = claims.get("sub");
            Object emailObj = claims.get("email");
            Object nameObj = claims.get("name");
            Object roleObj = claims.get("role");
            Object iatObj = claims.get("iat");
            Object expObj = claims.get("exp");

            if (subObj == null || emailObj == null || roleObj == null || expObj == null) {
                return Optional.empty();
            }

            long expEpoch = toLong(expObj);
            Instant expiresAt = Instant.ofEpochSecond(expEpoch);
            if (!clock.instant().isBefore(expiresAt)) {
                return Optional.empty();
            }

            long iatEpoch = iatObj != null ? toLong(iatObj) : 0L;
            Long userId = Long.parseLong(String.valueOf(subObj));
            Role role = Role.valueOf(String.valueOf(roleObj));
            String email = String.valueOf(emailObj);
            String name = nameObj != null ? String.valueOf(nameObj) : email;

            return Optional.of(new JwtClaims(
                    userId,
                    email,
                    name,
                    role,
                    Instant.ofEpochSecond(iatEpoch),
                    expiresAt
            ));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private String encodeJson(Map<String, Object> data) {
        byte[] json = objectMapper.writeValueAsBytes(data);
        return BASE64_URL_ENCODER.encodeToString(json);
    }

    private Map<String, Object> decodeJson(String encoded) {
        byte[] json = BASE64_URL_DECODER.decode(encoded);
        return objectMapper.readValue(json, new TypeReference<>() {});
    }

    private byte[] sign(String signingInput) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secretBytes, HMAC_ALGORITHM));
            return mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to sign JWT", ex);
        }
    }

    private static long toLong(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }
}
