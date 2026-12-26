package krikbuzz_backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import krikbuzz_backend.validation.ValidEmail;
import krikbuzz_backend.validation.ValidPassword;

public record SignupRequest(
    @NotBlank(message = "email is required")
    @ValidEmail
    @Size(max = 255, message = "email is too long")
    String email,

    @NotBlank(message = "password is required")
    @ValidPassword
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
