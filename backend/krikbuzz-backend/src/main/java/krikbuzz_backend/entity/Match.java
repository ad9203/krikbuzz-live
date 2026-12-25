package krikbuzz_backend.entity;


import jakarta.persistence.*;
import krikbuzz_backend.config.PersistedTimestampConfig;

import java.time.LocalDateTime;

@Entity
@Table(name = "matches")
public class Match {

    @Id
    @Column(length = 50)
    private String id;

    @Column(name = "team_a", nullable = false)
    private String teamA;

    @Column(name = "team_b", nullable = false)
    private String teamB;

    @Column(nullable = false)
    private String status;

    @Column(name = "current_cycle", nullable = false, columnDefinition = "integer default 1")
    private Integer currentCycle = 1;

    @Column(name = "current_innings")
    private Integer currentInnings;

    @Column(name = "total_runs")
    private Integer totalRuns;

    @Column(name = "wickets")
    private Integer wickets;

    @Column(name = "legal_balls")
    private Integer legalBalls;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    public Match() {
    }

    public Match(String id, String teamA, String teamB) {
        this.id = id;
        this.teamA = teamA;
        this.teamB = teamB;
        this.status = "LIVE";
        this.currentCycle = 1;
        this.currentInnings = 1;
        this.totalRuns = 0;
        this.wickets = 0;
        this.legalBalls = 0;
        this.createdAt = PersistedTimestampConfig.nowIst();
    }

    // Getters and Setters

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getTeamA() {
        return teamA;
    }

    public void setTeamA(String teamA) {
        this.teamA = teamA;
    }

    public String getTeamB() {
        return teamB;
    }

    public void setTeamB(String teamB) {
        this.teamB = teamB;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Integer getCurrentCycle() {
        return currentCycle != null ? currentCycle : 1;
    }

    public void setCurrentCycle(Integer currentCycle) {
        this.currentCycle = currentCycle != null ? currentCycle : 1;
    }

    public Integer getCurrentInnings() {
        return currentInnings;
    }

    public void setCurrentInnings(Integer currentInnings) {
        this.currentInnings = currentInnings;
    }

    public Integer getTotalRuns() {
        return totalRuns;
    }

    public void setTotalRuns(Integer totalRuns) {
        this.totalRuns = totalRuns;
    }

    public Integer getWickets() {
        return wickets;
    }

    public void setWickets(Integer wickets) {
        this.wickets = wickets;
    }

    public Integer getLegalBalls() {
        return legalBalls;
    }

    public void setLegalBalls(Integer legalBalls) {
        this.legalBalls = legalBalls;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}