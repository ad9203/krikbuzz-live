package krikbuzz_backend.entity;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/**
 * Durable immutable result record for each completed match cycle.
 * Preserved across cycle rollovers and enforced unique per (match_id, cycle).
 */
@Entity
@Table(
    name = "match_cycle_results",
    uniqueConstraints = {
        @UniqueConstraint(
            name = "uk_match_cycle_result_match_cycle",
            columnNames = {"match_id", "cycle"}
        )
    },
    indexes = {
        @Index(
            name = "idx_match_cycle_result_match_cycle_desc",
            columnList = "match_id, cycle"
        ),
        @Index(
            name = "idx_match_cycle_result_match_completed",
            columnList = "match_id, completed_at"
        )
    }
)
public class MatchCycleResult {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "match_id", nullable = false, length = 50)
    private String matchId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
        name = "match_id",
        insertable = false,
        updatable = false,
        foreignKey = @ForeignKey(name = "fk_match_cycle_result_match")
    )
    private Match match;

    @Column(nullable = false)
    private Integer cycle;

    @Column(name = "team_a", nullable = false, length = 255)
    private String teamA;

    @Column(name = "team_b", nullable = false, length = 255)
    private String teamB;

    @Column(name = "innings_1_runs", nullable = false)
    private Integer innings1Runs;

    @Column(name = "innings_1_wickets", nullable = false)
    private Integer innings1Wickets;

    @Column(name = "innings_1_legal_balls", nullable = false)
    private Integer innings1LegalBalls;

    @Column(name = "innings_2_runs", nullable = false)
    private Integer innings2Runs;

    @Column(name = "innings_2_wickets", nullable = false)
    private Integer innings2Wickets;

    @Column(name = "innings_2_legal_balls", nullable = false)
    private Integer innings2LegalBalls;

    @Column(nullable = false)
    private Integer target;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MatchOutcome outcome;

    @Column(name = "winner_team", length = 255)
    private String winnerTeam;

    @Enumerated(EnumType.STRING)
    @Column(name = "margin_type", nullable = false, length = 20)
    private MarginType marginType;

    @Column(name = "margin_value", nullable = false)
    private Integer marginValue;

    @Column(name = "result_summary", nullable = false, length = 300)
    private String resultSummary;

    @Enumerated(EnumType.STRING)
    @Column(name = "end_reason", nullable = false, length = 30)
    private InningsEndReason endReason;

    @Column(name = "final_seq", nullable = false)
    private Long finalSeq;

    @Column(name = "completed_at", nullable = false)
    private LocalDateTime completedAt;

    public MatchCycleResult() {
    }

    public Long getId() { return id; }
    public String getMatchId() { return matchId; }
    public void setMatchId(String matchId) { this.matchId = matchId; }
    public Integer getCycle() { return cycle; }
    public void setCycle(Integer cycle) { this.cycle = cycle; }
    public String getTeamA() { return teamA; }
    public void setTeamA(String teamA) { this.teamA = teamA; }
    public String getTeamB() { return teamB; }
    public void setTeamB(String teamB) { this.teamB = teamB; }
    public Integer getInnings1Runs() { return innings1Runs; }
    public void setInnings1Runs(Integer innings1Runs) { this.innings1Runs = innings1Runs; }
    public Integer getInnings1Wickets() { return innings1Wickets; }
    public void setInnings1Wickets(Integer innings1Wickets) { this.innings1Wickets = innings1Wickets; }
    public Integer getInnings1LegalBalls() { return innings1LegalBalls; }
    public void setInnings1LegalBalls(Integer innings1LegalBalls) { this.innings1LegalBalls = innings1LegalBalls; }
    public Integer getInnings2Runs() { return innings2Runs; }
    public void setInnings2Runs(Integer innings2Runs) { this.innings2Runs = innings2Runs; }
    public Integer getInnings2Wickets() { return innings2Wickets; }
    public void setInnings2Wickets(Integer innings2Wickets) { this.innings2Wickets = innings2Wickets; }
    public Integer getInnings2LegalBalls() { return innings2LegalBalls; }
    public void setInnings2LegalBalls(Integer innings2LegalBalls) { this.innings2LegalBalls = innings2LegalBalls; }
    public Integer getTarget() { return target; }
    public void setTarget(Integer target) { this.target = target; }
    public MatchOutcome getOutcome() { return outcome; }
    public void setOutcome(MatchOutcome outcome) { this.outcome = outcome; }
    public String getWinnerTeam() { return winnerTeam; }
    public void setWinnerTeam(String winnerTeam) { this.winnerTeam = winnerTeam; }
    public MarginType getMarginType() { return marginType; }
    public void setMarginType(MarginType marginType) { this.marginType = marginType; }
    public Integer getMarginValue() { return marginValue; }
    public void setMarginValue(Integer marginValue) { this.marginValue = marginValue; }
    public String getResultSummary() { return resultSummary; }
    public void setResultSummary(String resultSummary) { this.resultSummary = resultSummary; }
    public InningsEndReason getEndReason() { return endReason; }
    public void setEndReason(InningsEndReason endReason) { this.endReason = endReason; }
    public Long getFinalSeq() { return finalSeq; }
    public void setFinalSeq(Long finalSeq) { this.finalSeq = finalSeq; }
    public LocalDateTime getCompletedAt() { return completedAt; }
    public void setCompletedAt(LocalDateTime completedAt) { this.completedAt = completedAt; }
}
