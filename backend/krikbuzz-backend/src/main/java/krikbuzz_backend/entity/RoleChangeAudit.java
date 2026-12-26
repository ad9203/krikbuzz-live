package krikbuzz_backend.entity;

import jakarta.persistence.*;
import krikbuzz_backend.config.PersistedTimestampConfig;

import java.time.LocalDateTime;

@Entity
@Table(
    name = "role_change_audits",
    indexes = {
        @Index(name = "idx_role_audit_target", columnList = "target_user_id"),
        @Index(name = "idx_role_audit_changed_at", columnList = "changed_at")
    }
)
public class RoleChangeAudit {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "actor_user_id", nullable = false)
    private Long actorUserId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
        name = "actor_user_id",
        insertable = false,
        updatable = false,
        foreignKey = @ForeignKey(name = "fk_role_audit_actor")
    )
    private User actorUser;

    @Column(name = "actor_email", nullable = false, length = 255)
    private String actorEmail;

    @Column(name = "target_user_id", nullable = false)
    private Long targetUserId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
        name = "target_user_id",
        insertable = false,
        updatable = false,
        foreignKey = @ForeignKey(name = "fk_role_audit_target")
    )
    private User targetUser;

    @Column(name = "target_email", nullable = false, length = 255)
    private String targetEmail;

    @Enumerated(EnumType.STRING)
    @Column(name = "previous_role", nullable = false, length = 20)
    private Role previousRole;

    @Enumerated(EnumType.STRING)
    @Column(name = "new_role", nullable = false, length = 20)
    private Role newRole;

    @Column(name = "changed_at", nullable = false)
    private LocalDateTime changedAt;

    public RoleChangeAudit() {
    }

    public RoleChangeAudit(
            Long actorUserId,
            String actorEmail,
            Long targetUserId,
            String targetEmail,
            Role previousRole,
            Role newRole) {
        this.actorUserId = actorUserId;
        this.actorEmail = actorEmail;
        this.targetUserId = targetUserId;
        this.targetEmail = targetEmail;
        this.previousRole = previousRole;
        this.newRole = newRole;
    }

    @PrePersist
    public void beforeSave() {
        if (changedAt == null) {
            changedAt = PersistedTimestampConfig.nowIst();
        }
    }

    public Long getId() {
        return id;
    }

    public Long getActorUserId() {
        return actorUserId;
    }

    public String getActorEmail() {
        return actorEmail;
    }

    public Long getTargetUserId() {
        return targetUserId;
    }

    public String getTargetEmail() {
        return targetEmail;
    }

    public Role getPreviousRole() {
        return previousRole;
    }

    public Role getNewRole() {
        return newRole;
    }

    public LocalDateTime getChangedAt() {
        return changedAt;
    }

    public void setChangedAt(LocalDateTime changedAt) {
        this.changedAt = changedAt;
    }
}
