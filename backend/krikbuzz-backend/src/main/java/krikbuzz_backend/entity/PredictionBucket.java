package krikbuzz_backend.entity;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Arrays;

public enum PredictionBucket {
    ZERO_TO_FIVE("0-5", 0),
    SIX_TO_TEN("6-10", 1),
    ELEVEN_PLUS("11+", 2);

    private final String code;
    private final int order;

    PredictionBucket(String code, int order) {
        this.code = code;
        this.order = order;
    }

    public String getCode() {
        return code;
    }

    public int getOrder() {
        return order;
    }

    public static PredictionBucket fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "bucket is required. Allowed values: 0-5, 6-10, 11+"
            );
        }
        String trimmed = raw.trim();
        return Arrays.stream(values())
                .filter(b -> b.code.equals(trimmed))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Invalid bucket '" + raw + "'. Allowed values: 0-5, 6-10, 11+"
                ));
    }

    public static PredictionBucket fromRuns(int runs) {
        if (runs <= 5) {
            return ZERO_TO_FIVE;
        }
        if (runs <= 10) {
            return SIX_TO_TEN;
        }
        return ELEVEN_PLUS;
    }

    public static int calculatePoints(PredictionBucket selected, PredictionBucket actual) {
        int diff = Math.abs(selected.order - actual.order);
        if (diff == 0) {
            return 10;
        }
        if (diff == 1) {
            return 3;
        }
        return 0;
    }
}
