package krikbuzz_backend.dto;

public record AuthResponse(
    String token,
    UserResponse user
) {}
