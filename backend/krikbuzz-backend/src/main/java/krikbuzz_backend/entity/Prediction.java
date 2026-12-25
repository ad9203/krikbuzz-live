package krikbuzz_backend.entity;

import jakarta.persistence.*;
import krikbuzz_backend.config.PersistedTimestampConfig;

import java.time.LocalDateTime;

@Entity
@Table(
    name = "predictions",
    uniqueConstraints = {
        @UniqueConstraint(
            name = "uk_prediction_match_cycle_innings_over_user",
            columnNames = {"match_id", "cycle", "innings", "over_number", "user_id"}
        )
    },
    indexes = {
        @Index(
            name = "idx_predictions_settle_lookup",
            columnList = "match_id, cycle, innings, over_number, status"
        ),
        @Index(
            name = "idx_predictions_match_user",
            columnList = "match_id, user_id"
        ),
        @Index(
            name = "idx_predictions_match_status",
            columnList = "match_id, status"
        )
    }
)
public class Prediction {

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
        foreignKey = @ForeignKey(name = "fk_predictions_match")
    )
    private Match match;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
        name = "user_id",
        insertable = false,
        updatable = false,
        foreignKey = @ForeignKey(name = "fk_predictions_user")
    )
    private User user;

    @Column(nullable = false, columnDefinition = "integer default 1")
    private Integer cycle = 1;

    @Column(nullable = false)
    private Integer innings;

    @Column(name = "over_number", nullable = false)
    private Integer overNumber;

    @Column(nullable = false, length = 10)
    private String bucket;

    @Column(name = "actual_runs")
    private Integer actualRuns;

    @Column(name = "actual_bucket", length = 10)
    private String actualBucket;

    @Column(nullable = false)
    private Integer points = 0;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PredictionStatus status = PredictionStatus.PENDING;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "settled_at")
    private LocalDateTime settledAt;

    public Prediction() {
    }

    @PrePersist
    public void beforeSave() {
        if (createdAt == null) {
            createdAt = PersistedTimestampConfig.nowIst();
        }
        if (status == null) {
            status = PredictionStatus.PENDING;
        }
        if (points == null) {
            points = 0;
        }
        if (cycle == null) {
            cycle = 1;
        }
    }

    public Long getId() {
        return id;
    }

    public String getMatchId() {
        return matchId;
    }

    public void setMatchId(String matchId) {
        this.matchId = matchId;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public Integer getCycle() {
        return cycle;
    }

    public void setCycle(Integer cycle) {
        this.cycle = cycle;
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

    public String getBucket() {
        return bucket;
    }

    public void setBucket(String bucket) {
        this.bucket = bucket;
    }

    public Integer getActualRuns() {
        return actualRuns;
    }

    public void setActualRuns(Integer actualRuns) {
        this.actualRuns = actualRuns;
    }

    public String getActualBucket() {
        return actualBucket;
    }

    public void setActualBucket(String actualBucket) {
        this.actualBucket = actualBucket;
    }

    public Integer getPoints() {
        return points;
    }

    public void setPoints(Integer points) {
        this.points = points;
    }

    public PredictionStatus getStatus() {
        return status;
    }

    public void setStatus(PredictionStatus status) {
        this.status = status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getSettledAt() {
        return settledAt;
    }

    public void setSettledAt(LocalDateTime settledAt) {
        this.settledAt = settledAt;
    }
}
