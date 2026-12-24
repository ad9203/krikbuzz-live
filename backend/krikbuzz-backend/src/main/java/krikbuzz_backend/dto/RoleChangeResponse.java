package krikbuzz_backend.dto;

import java.time.LocalDateTime;

public record RoleChangeResponse(
        UserResponse user,
        String previousRole,
        String newRole,
        Long changedByUserId,
        String changedByEmail,
        LocalDateTime changedAt
) {}
