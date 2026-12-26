package krikbuzz_backend.service;

import krikbuzz_backend.dto.CreateBallRequest;
import krikbuzz_backend.entity.ExtraType;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;

/**
 * Pure cricket scoring and delivery validation rules used by BallService.
 */
public final class BallScoringRules {

    public static final int MAX_WICKETS_PER_INNINGS = 10;
    public static final int MAX_INNINGS = 2;
    public static final int BALLS_PER_OVER = 6;

    private BallScoringRules() {
    }

    public record ScoringOutcome(
            ExtraType extraType,
            int batterRuns,
            int extraRuns,
            int totalRuns,
            boolean wicket,
            boolean legalDelivery
    ) {
        public String extraTypeForPersistence() {
            return extraType == ExtraType.NONE ? null : extraType.name();
        }
    }

    public static ExtraType parseExtraType(String raw) {
        if (raw == null || raw.isBlank()) {
            return ExtraType.NONE;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        try {
            return ExtraType.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Unsupported extraType: " + raw + ". Allowed values: WIDE, NO_BALL, BYE, LEG_BYE, NONE"
            );
        }
    }

    public static ScoringOutcome evaluate(CreateBallRequest request) {
        if (request == null ||
                request.innings() == null || request.innings() < 1 || request.innings() > MAX_INNINGS ||
                request.overNumber() == null || request.overNumber() < 0 ||
                request.batterRuns() == null || request.batterRuns() < 0 ||
                request.extraRuns() == null || request.extraRuns() < 0 ||
                request.wicket() == null ||
                request.legalDelivery() == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid ball details"
            );
        }

        ExtraType extraType = parseExtraType(request.extraType());
        int batterRuns = request.batterRuns();
        int extraRuns = request.extraRuns();
        boolean legalDelivery = request.legalDelivery();
        boolean wicket = request.wicket();

        switch (extraType) {
            case NONE -> {
                if (!legalDelivery) {
                    throw badRequest("Normal delivery must have legalDelivery=true");
                }
                if (extraRuns != 0) {
                    throw badRequest("Normal delivery must have extraRuns=0");
                }
            }
            case WIDE -> {
                if (legalDelivery) {
                    throw badRequest("WIDE delivery must have legalDelivery=false");
                }
                if (batterRuns != 0) {
                    throw badRequest("WIDE delivery cannot award batterRuns");
                }
                if (extraRuns < 1) {
                    throw badRequest("WIDE delivery must have extraRuns >= 1");
                }
            }
            case NO_BALL -> {
                if (legalDelivery) {
                    throw badRequest("NO_BALL delivery must have legalDelivery=false");
                }
                if (extraRuns < 1) {
                    throw badRequest("NO_BALL delivery must have extraRuns >= 1");
                }
            }
            case BYE, LEG_BYE -> {
                if (!legalDelivery) {
                    throw badRequest(extraType.name() + " delivery must have legalDelivery=true");
                }
                if (batterRuns != 0) {
                    throw badRequest(extraType.name() + " delivery cannot award batterRuns");
                }
                if (extraRuns < 1) {
                    throw badRequest(extraType.name() + " delivery must have extraRuns >= 1");
                }
            }
        }

        int totalRuns = batterRuns + extraRuns;
        return new ScoringOutcome(extraType, batterRuns, extraRuns, totalRuns, wicket, legalDelivery);
    }

    public static String formatOvers(int legalBalls) {
        if (legalBalls < 0) {
            throw new IllegalArgumentException("legalBalls cannot be negative");
        }
        return (legalBalls / BALLS_PER_OVER) + "." + (legalBalls % BALLS_PER_OVER);
    }

    public static double calculateRunRate(int totalRuns, int legalBalls) {
        if (legalBalls <= 0) {
            return 0.0;
        }
        double raw = (totalRuns * (double) BALLS_PER_OVER) / legalBalls;
        return Math.round(raw * 100.0) / 100.0;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
