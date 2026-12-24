package krikbuzz_backend.service;



import krikbuzz_backend.dto.BallHistoryResponse;
import krikbuzz_backend.dto.BallResponse;
import krikbuzz_backend.entity.Ball;
import krikbuzz_backend.entity.Match;
import krikbuzz_backend.repository.BallRepository;
import krikbuzz_backend.repository.MatchRepository;
import krikbuzz_backend.dto.CreateBallRequest;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
public class BallService {

    private final BallRepository ballRepository;
    private final MatchRepository matchRepository;

    public BallService(
            BallRepository ballRepository,
            MatchRepository matchRepository) {

        this.ballRepository = ballRepository;
        this.matchRepository = matchRepository;
    }

    @Transactional(readOnly = true)
    public BallHistoryResponse getBallsAfter(
            String matchId,
            Long since) {
    	
    	System.out.println("BallService reached: " + matchId);

        if (since < 0) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Sequence number cannot be negative"
            );
        }

        boolean matchExists = matchRepository.existsById(matchId);


        if (!matchExists) {
            throw new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "Match not found"
            );
        }
        
//        if (!matchExists) {
//            return new BallHistoryResponse(List.of());
//        }

        List<Ball> balls =
            ballRepository
                .findByMatchIdAndSeqGreaterThanOrderBySeqAsc(
                    matchId,
                    since
                );

        List<BallResponse> responses = balls.stream()
            .map(ball -> new BallResponse(
                ball.getSeq(),
                ball.getInnings(),
                ball.getOverNumber(),
                ball.getBatterRuns(),
                ball.getExtraRuns(),
                ball.getTotalRuns(),
                ball.isWicket(),
                ball.isLegalDelivery(),
                ball.getExtraType(),
                ball.getCommentary(),
                ball.getCreatedAt()
            ))
            .toList();

        return new BallHistoryResponse(responses);
    }
    
    @Transactional
    public BallResponse createBall(String matchId, CreateBallRequest request) {

        // 1. Lock the match row
        Match match = matchRepository.findByIdForUpdate(matchId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Match not found"
                ));

        // 2. Validate request fields
        if (request.innings() == null || request.innings() < 1 ||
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

        // 3. Find the latest ball for this match
        Long latestSeq = ballRepository
                .findTopByMatchIdOrderBySeqDesc(matchId)
                .map(Ball::getSeq)
                .orElse(0L);

        // 4. Generate the next sequence number
        Long nextSeq = latestSeq + 1;

        // 5. Calculate total runs on the backend
        Integer totalRuns = request.batterRuns() + request.extraRuns();

        // 6. Create the Ball entity
        Ball ball = new Ball();

        ball.setMatchId(matchId);
        ball.setSeq(nextSeq);
        ball.setInnings(request.innings());
        ball.setOverNumber(request.overNumber());
        ball.setBatterRuns(request.batterRuns());
        ball.setExtraRuns(request.extraRuns());
        ball.setTotalRuns(totalRuns);
        ball.setWicket(request.wicket());
        ball.setLegalDelivery(request.legalDelivery());
        ball.setExtraType(request.extraType());
        ball.setCommentary(request.commentary());

        // 7. Save the ball in PostgreSQL
        Ball savedBall = ballRepository.save(ball);

        // 8. Convert the saved entity into a response DTO
        return new BallResponse(
                savedBall.getSeq(),
                savedBall.getInnings(),
                savedBall.getOverNumber(),
                savedBall.getBatterRuns(),
                savedBall.getExtraRuns(),
                savedBall.getTotalRuns(),
                savedBall.isWicket(),
                savedBall.isLegalDelivery(),
                savedBall.getExtraType(),
                savedBall.getCommentary(),
                savedBall.getCreatedAt()
        );
    }
}
