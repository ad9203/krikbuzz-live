package krikbuzz_backend.simulator;

import krikbuzz_backend.dto.CreateBallRequest;
import org.springframework.stereotype.Component;

import java.util.Random;

/**
 * Generates realistic cricket delivery events conforming to BallScoringRules.
 */
@Component
public class BallEventGenerator {

    private final Random random;

    public BallEventGenerator() {
        this(new Random());
    }

    public BallEventGenerator(Random random) {
        this.random = random;
    }

    public CreateBallRequest nextDelivery(int innings, int overNumber) {
        int roll = random.nextInt(100);

        if (roll < 30) {
            return new CreateBallRequest(innings, overNumber, 0, 0, false, true, null, "Dot ball. Good length.");
        }
        if (roll < 56) {
            return new CreateBallRequest(innings, overNumber, 1, 0, false, true, null, "Single taken comfortably.");
        }
        if (roll < 66) {
            return new CreateBallRequest(innings, overNumber, 2, 0, false, true, null, "Two runs pushed into the gap.");
        }
        if (roll < 68) {
            return new CreateBallRequest(innings, overNumber, 3, 0, false, true, null, "Three runs! Good running between the wickets.");
        }
        if (roll < 78) {
            return new CreateBallRequest(innings, overNumber, 4, 0, false, true, null, "FOUR! Timed crisply to the boundary.");
        }
        if (roll < 83) {
            return new CreateBallRequest(innings, overNumber, 6, 0, false, true, null, "SIX! Launched cleanly over the rope.");
        }
        if (roll < 88) {
            return new CreateBallRequest(innings, overNumber, 0, 0, true, true, null, "WICKET! Breakthrough for the bowling side.");
        }
        if (roll < 92) {
            int extras = random.nextInt(10) < 8 ? 1 : 2;
            String text = extras == 1 ? "Wide ball. Extra run awarded." : "Wide ball! Runs away for two extras.";
            return new CreateBallRequest(innings, overNumber, 0, extras, false, false, "WIDE", text);
        }
        if (roll < 96) {
            int batRoll = random.nextInt(4);
            int batterRuns = switch (batRoll) {
                case 0 -> 0;
                case 1 -> 1;
                case 2 -> 4;
                default -> 6;
            };
            String text = batterRuns == 0
                    ? "No ball! Free hit coming up."
                    : "No ball and " + batterRuns + " off the bat!";
            return new CreateBallRequest(innings, overNumber, batterRuns, 1, false, false, "NO_BALL", text);
        }
        if (roll < 98) {
            int byes = random.nextInt(2) + 1;
            return new CreateBallRequest(innings, overNumber, 0, byes, false, true, "BYE", byes + " bye" + (byes > 1 ? "s" : "") + " sneaked through.");
        }
        int legByes = random.nextInt(2) + 1;
        return new CreateBallRequest(innings, overNumber, 0, legByes, false, true, "LEG_BYE", legByes + " leg bye" + (legByes > 1 ? "s" : "") + " off the pads.");
    }
}
