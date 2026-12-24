package krikbuzz_backend.security;

import krikbuzz_backend.entity.Role;

public record AuthenticatedUser(
        Long id,
        String email,
        String name,
        Role role
) {}
