package krikbuzz_backend.service;

import krikbuzz_backend.config.PersistedTimestampConfig;
import krikbuzz_backend.dto.RoleChangeResponse;
import krikbuzz_backend.dto.UserResponse;
import krikbuzz_backend.entity.Role;
import krikbuzz_backend.entity.RoleChangeAudit;
import krikbuzz_backend.entity.User;
import krikbuzz_backend.repository.RoleChangeAuditRepository;
import krikbuzz_backend.repository.UserRepository;
import krikbuzz_backend.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class AdminUserService {

    private static final Logger log = LoggerFactory.getLogger(AdminUserService.class);

    private final UserRepository userRepository;
    private final RoleChangeAuditRepository auditRepository;
    private final Clock persistedTimestampClock;

    public AdminUserService(
            UserRepository userRepository,
            RoleChangeAuditRepository auditRepository,
            @Qualifier(PersistedTimestampConfig.BEAN_NAME) Clock persistedTimestampClock) {
        this.userRepository = userRepository;
        this.auditRepository = auditRepository;
        this.persistedTimestampClock = persistedTimestampClock;
    }

    @Transactional(readOnly = true)
    public List<UserResponse> listUsers() {
        return userRepository.findAllByOrderByIdAsc().stream()
                .map(AuthService::toUserResponse)
                .toList();
    }

    @Transactional
    public RoleChangeResponse promoteToAdmin(Long targetUserId, AuthenticatedUser actor) {
        requireActor(actor);

        User target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));

        if (target.getRole() == Role.ADMIN) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "User is already an ADMIN");
        }

        Role previousRole = target.getRole();
        target.setRole(Role.ADMIN);
        User savedTarget = userRepository.saveAndFlush(target);

        RoleChangeAudit auditEntry = new RoleChangeAudit(
                actor.id(),
                actor.email(),
                savedTarget.getId(),
                savedTarget.getEmail(),
                previousRole,
                Role.ADMIN
        );
        auditEntry.setChangedAt(LocalDateTime.now(persistedTimestampClock));
        RoleChangeAudit audit = auditRepository.saveAndFlush(auditEntry);

        log.info("Role change: actorId={} targetId={} {} -> {}",
                actor.id(), savedTarget.getId(), previousRole, Role.ADMIN);

        return new RoleChangeResponse(
                AuthService.toUserResponse(savedTarget),
                previousRole.name(),
                Role.ADMIN.name(),
                actor.id(),
                actor.email(),
                audit.getChangedAt()
        );
    }

    @Transactional
    public RoleChangeResponse demoteToFan(Long targetUserId, AuthenticatedUser actor) {
        requireActor(actor);

        // Serialize concurrent demotions by locking all current ADMIN rows.
        List<User> currentAdmins = userRepository.findByRoleForUpdate(Role.ADMIN);

        User target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));

        if (target.getRole() == Role.FAN) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "User is already a FAN");
        }

        if (currentAdmins.size() <= 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Cannot demote the last remaining ADMIN"
            );
        }

        Role previousRole = target.getRole();
        target.setRole(Role.FAN);
        User savedTarget = userRepository.saveAndFlush(target);

        RoleChangeAudit auditEntry = new RoleChangeAudit(
                actor.id(),
                actor.email(),
                savedTarget.getId(),
                savedTarget.getEmail(),
                previousRole,
                Role.FAN
        );
        auditEntry.setChangedAt(LocalDateTime.now(persistedTimestampClock));
        RoleChangeAudit audit = auditRepository.saveAndFlush(auditEntry);

        log.info("Role change: actorId={} targetId={} {} -> {}",
                actor.id(), savedTarget.getId(), previousRole, Role.FAN);

        return new RoleChangeResponse(
                AuthService.toUserResponse(savedTarget),
                previousRole.name(),
                Role.FAN.name(),
                actor.id(),
                actor.email(),
                audit.getChangedAt()
        );
    }

    private void requireActor(AuthenticatedUser actor) {
        if (actor == null || actor.id() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
    }
}
