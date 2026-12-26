package krikbuzz_backend.entity;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class PredictionBucketTest {

    @Test
    void parsesValidBucketsAndRejectsInvalidOnes() {
        assertEquals(PredictionBucket.ZERO_TO_FIVE, PredictionBucket.fromCode("0-5"));
        assertEquals(PredictionBucket.SIX_TO_TEN, PredictionBucket.fromCode(" 6-10 "));
        assertEquals(PredictionBucket.ELEVEN_PLUS, PredictionBucket.fromCode("11+"));

        assertThrows(ResponseStatusException.class, () -> PredictionBucket.fromCode("5-10"));
        assertThrows(ResponseStatusException.class, () -> PredictionBucket.fromCode(""));
        assertThrows(ResponseStatusException.class, () -> PredictionBucket.fromCode(null));
    }

    @Test
    void mapsRunTotalsAtBoundaries() {
        assertEquals(PredictionBucket.ZERO_TO_FIVE, PredictionBucket.fromRuns(0));
        assertEquals(PredictionBucket.ZERO_TO_FIVE, PredictionBucket.fromRuns(5));
        assertEquals(PredictionBucket.SIX_TO_TEN, PredictionBucket.fromRuns(6));
        assertEquals(PredictionBucket.SIX_TO_TEN, PredictionBucket.fromRuns(10));
        assertEquals(PredictionBucket.ELEVEN_PLUS, PredictionBucket.fromRuns(11));
        assertEquals(PredictionBucket.ELEVEN_PLUS, PredictionBucket.fromRuns(24));
    }

    @Test
    void scoresExactAdjacentAndIncorrectBuckets() {
        assertEquals(10, PredictionBucket.calculatePoints(PredictionBucket.ZERO_TO_FIVE, PredictionBucket.ZERO_TO_FIVE));
        assertEquals(10, PredictionBucket.calculatePoints(PredictionBucket.SIX_TO_TEN, PredictionBucket.SIX_TO_TEN));
        assertEquals(10, PredictionBucket.calculatePoints(PredictionBucket.ELEVEN_PLUS, PredictionBucket.ELEVEN_PLUS));

        assertEquals(3, PredictionBucket.calculatePoints(PredictionBucket.ZERO_TO_FIVE, PredictionBucket.SIX_TO_TEN));
        assertEquals(3, PredictionBucket.calculatePoints(PredictionBucket.SIX_TO_TEN, PredictionBucket.ZERO_TO_FIVE));
        assertEquals(3, PredictionBucket.calculatePoints(PredictionBucket.SIX_TO_TEN, PredictionBucket.ELEVEN_PLUS));
        assertEquals(3, PredictionBucket.calculatePoints(PredictionBucket.ELEVEN_PLUS, PredictionBucket.SIX_TO_TEN));

        assertEquals(0, PredictionBucket.calculatePoints(PredictionBucket.ZERO_TO_FIVE, PredictionBucket.ELEVEN_PLUS));
        assertEquals(0, PredictionBucket.calculatePoints(PredictionBucket.ELEVEN_PLUS, PredictionBucket.ZERO_TO_FIVE));
    }
}
