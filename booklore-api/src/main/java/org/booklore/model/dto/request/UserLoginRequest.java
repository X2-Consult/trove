package org.booklore.model.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class UserLoginRequest {
    // Longer than any stored username (VARCHAR 255) can't match; refuse it before any work is done.
    @NotBlank(message = "Username must not be blank")
    @Size(max = 255, message = "Username is too long")
    private String username;

    @NotBlank(message = "Password must not be blank")
    @Size(max = 4096, message = "Password is too long")
    private String password;
}
