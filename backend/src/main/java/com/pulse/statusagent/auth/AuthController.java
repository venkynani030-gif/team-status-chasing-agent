package com.pulse.statusagent.auth;

import com.pulse.statusagent.security.JwtService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final JwtService jwt;

    public AuthController(JdbcTemplate jdbc, PasswordEncoder encoder, JwtService jwt) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.jwt = jwt;
    }

    @PostMapping("/login")
    public Map<String, Object> login(@Valid @RequestBody LoginRequest request) {
        var users = jdbc.queryForList("SELECT id, display_name, email, password_hash, role, department FROM users WHERE lower(email)=lower(?)",
                request.email());
        if (users.isEmpty() || !encoder.matches(request.password(), (String) users.getFirst().get("password_hash"))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Email or password is incorrect");
        }
        var user = users.getFirst();
        String role = user.get("role").toString();
        return Map.of("token", jwt.issue(((Number) user.get("id")).longValue(), request.email(), role),
                "user", Map.of("id", user.get("id"), "name", user.get("display_name"), "email", user.get("email"),
                        "role", role, "department", user.get("department")));
    }

    public record LoginRequest(@Email @NotBlank String email, @NotBlank String password) {}
}
