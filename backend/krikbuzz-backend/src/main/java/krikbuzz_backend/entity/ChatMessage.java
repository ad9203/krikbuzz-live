package krikbuzz_backend.entity;

import jakarta.persistence.*;
import krikbuzz_backend.config.PersistedTimestampConfig;

import java.time.LocalDateTime;

@Entity
@Table(
    name = "chat_messages",
    indexes = {
        @Index(
            name = "idx_chat_match_created",
            columnList = "match_id, created_at, id"
        ),
        @Index(
            name = "idx_chat_match_cycle_created",
            columnList = "match_id, cycle, created_at, id"
        )
    }
)
public class ChatMessage {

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
        foreignKey = @ForeignKey(name = "fk_chat_match")
    )
    private Match match;

    // Internal ownership reference only — never exposed in public chat DTOs or WebSocket events.
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
        name = "user_id",
        insertable = false,
        updatable = false,
        foreignKey = @ForeignKey(name = "fk_chat_user")
    )
    private User user;

    @Column(nullable = false, columnDefinition = "integer default 1")
    private Integer cycle = 1;

    @Column(name = "display_name", nullable = false, length = 120)
    private String displayName;

    @Column(nullable = false, length = 500)
    private String text;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    public ChatMessage() {
    }

    public ChatMessage(String matchId, Long userId, String displayName, String text) {
        this(matchId, 1, userId, displayName, text);
    }

    public ChatMessage(String matchId, Integer cycle, Long userId, String displayName, String text) {
        this.matchId = matchId;
        this.cycle = cycle != null ? cycle : 1;
        this.userId = userId;
        this.displayName = displayName;
        this.text = text;
    }

    @PrePersist
    public void beforeSave() {
        if (createdAt == null) {
            createdAt = PersistedTimestampConfig.nowIst();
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
        return cycle != null ? cycle : 1;
    }

    public void setCycle(Integer cycle) {
        this.cycle = cycle != null ? cycle : 1;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
