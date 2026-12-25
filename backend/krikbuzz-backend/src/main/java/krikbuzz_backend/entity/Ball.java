
package krikbuzz_backend.entity;

import jakarta.persistence.*;
import krikbuzz_backend.config.PersistedTimestampConfig;

import java.time.LocalDateTime;

@Entity
@Table(
    name = "balls",
    uniqueConstraints = {
        @UniqueConstraint(
            name = "uk_match_seq",
            columnNames = {"match_id", "seq"}
        )
    },
    indexes = {
        @Index(
            name = "idx_balls_match_innings",
            columnList = "match_id, innings"
        ),
        @Index(
            name = "idx_balls_match_cycle_innings",
            columnList = "match_id, cycle, innings"
        )
    }
)
public class Ball {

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
        foreignKey = @ForeignKey(name = "fk_balls_match")
    )
    private Match match;

    @Column(nullable = false)
    private Long seq;

    @Column(nullable = false, columnDefinition = "integer default 1")
    private Integer cycle = 1;

    @Column(nullable = false)
    private Integer innings;

    @Column(name = "over_number", nullable = false)
    private Integer overNumber;

    @Column(name = "batter_runs", nullable = false)
    private Integer batterRuns = 0;

    @Column(name = "extra_runs", nullable = false)
    private Integer extraRuns = 0;

    @Column(name = "total_runs", nullable = false)
    private Integer totalRuns = 0;

    @Column(nullable = false)
    private boolean wicket = false;

    @Column(name = "legal_delivery", nullable = false)
    private boolean legalDelivery = true;

    @Column(name = "extra_type")
    private String extraType;

    @Column(length = 500)
    private String commentary;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    public Ball() {
    }

    @PrePersist
    public void beforeSave() {
        if (createdAt == null) {
            createdAt = PersistedTimestampConfig.nowIst();
        }
    }

    // Getters and setters

    public Long getId() {
        return id;
    }

    public String getMatchId() {
        return matchId;
    }

    public void setMatchId(String matchId) {
        this.matchId = matchId;
    }

    public Long getSeq() {
        return seq;
    }

    public void setSeq(Long seq) {
        this.seq = seq;
    }

    public Integer getCycle() {
        return cycle != null ? cycle : 1;
    }

    public void setCycle(Integer cycle) {
        this.cycle = cycle != null ? cycle : 1;
    }

    public Integer getInnings() {
        return innings;
    }

    public void setInnings(Integer innings) {
        this.innings = innings;
    }

    public Integer getOverNumber() {
        return overNumber;
    }

    public void setOverNumber(Integer overNumber) {
        this.overNumber = overNumber;
    }

    public Integer getBatterRuns() {
        return batterRuns;
    }

    public void setBatterRuns(Integer batterRuns) {
        this.batterRuns = batterRuns;
    }

    public Integer getExtraRuns() {
        return extraRuns;
    }

    public void setExtraRuns(Integer extraRuns) {
        this.extraRuns = extraRuns;
    }

    public Integer getTotalRuns() {
        return totalRuns;
    }

    public void setTotalRuns(Integer totalRuns) {
        this.totalRuns = totalRuns;
    }

    public boolean isWicket() {
        return wicket;
    }

    public void setWicket(boolean wicket) {
        this.wicket = wicket;
    }

    public boolean isLegalDelivery() {
        return legalDelivery;
    }

    public void setLegalDelivery(boolean legalDelivery) {
        this.legalDelivery = legalDelivery;
    }

    public String getExtraType() {
        return extraType;
    }

    public void setExtraType(String extraType) {
        this.extraType = extraType;
    }

    public String getCommentary() {
        return commentary;
    }

    public void setCommentary(String commentary) {
        this.commentary = commentary;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
