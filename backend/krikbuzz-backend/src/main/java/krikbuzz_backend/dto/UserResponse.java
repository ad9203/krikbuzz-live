package krikbuzz_backend.dto;

public record UserResponse(
    Long id,
    String email,
    String name,
    String role
) {}
