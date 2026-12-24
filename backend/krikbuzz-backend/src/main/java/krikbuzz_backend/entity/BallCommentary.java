package krikbuzz_backend.entity;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/**
 * Stores asynchronously generated AI commentary separately from the immutable Ball event row.
 * Preserves Ball.commentary as immediate static fallback and enforces one record per (match_id, seq).
 */
@Entity
@Table(
    name = "ball_commentary",
    uniqueConstraints = {
        @UniqueConstraint(
            name = "uk_ball_commentary_match_seq",
            columnNames = {"match_id", "seq"}
        )
    },
    indexes = {
        @Index(
            name = "idx_ball_commentary_match_status",
            columnList = "match_id, status"
        ),
        @Index(
            name = "idx_ball_commentary_status_claimed",
            columnList = "status, claimed_at"
        )
    }
)
public class BallCommentary {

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
        foreignKey = @ForeignKey(name = "fk_ball_commentary_match")
    )
    private Match match;

    @Column(nullable = false)
    private Long seq;

    @Column(nullable = false)
    private Integer cycle;

    @Column(nullable = false)
    private Integer innings;

    @Column(name = "over_number", nullable = false)
    private Integer overNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private CommentaryStatus status = CommentaryStatus.PENDING;

    @Column(length = 500)
    private String commentary;

    @Column(length = 30)
    private String provider;

    @Column(length = 100)
    private String model;

    @Column(nullable = false)
    private int attempts = 0;

    @Column(name = "claimed_at")
    private LocalDateTime claimedAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public BallCommentary() {
    }

    public BallCommentary(
            String matchId,
            Long seq,
            Integer cycle,
            Integer innings,
            Integer overNumber,
            LocalDateTime now) {
        this.matchId = matchId;
        this.seq = seq;
        this.cycle = cycle != null ? cycle : 1;
        this.innings = innings != null ? innings : 1;
        this.overNumber = overNumber != null ? overNumber : 0;
        this.status = CommentaryStatus.PENDING;
        this.attempts = 1;
        this.claimedAt = now;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public Long getId() {
        return id;
    }

    public String getMatchId() {
        return matchId;
    }

    public Long getSeq() {
        return seq;
    }

    public Integer getCycle() {
        return cycle;
    }

    public Integer getInnings() {
        return innings;
    }

    public Integer getOverNumber() {
        return overNumber;
    }

    public CommentaryStatus getStatus() {
        return status;
    }

    public void setStatus(CommentaryStatus status) {
        this.status = status;
    }

    public String getCommentary() {
        return commentary;
    }

    public void setCommentary(String commentary) {
        this.commentary = commentary;
    }

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public int getAttempts() {
        return attempts;
    }

    public void setAttempts(int attempts) {
        this.attempts = attempts;
    }

    public LocalDateTime getClaimedAt() {
        return claimedAt;
    }

    public void setClaimedAt(LocalDateTime claimedAt) {
        this.claimedAt = claimedAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
