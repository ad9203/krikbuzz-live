package krikbuzz_backend.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record SignupRequest(
    @NotBlank(message = "email is required")
    @Email(message = "email must be valid")
    @Size(max = 255, message = "email is too long")
    String email,

    @NotBlank(message = "password is required")
    @Size(min = 8, max = 72, message = "password must be between 8 and 72 characters")
    String password,

    @NotBlank(message = "name is required")
    @Size(max = 120, message = "name is too long")
    String name
) {
    public SignupRequest {
        email = email != null ? email.trim() : null;
        name = name != null ? name.trim() : null;
    }
}
