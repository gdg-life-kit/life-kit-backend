package com.lifekit.backend.auth.service;

import com.lifekit.backend.auth.dto.LoginRequest;
import com.lifekit.backend.auth.dto.LoginResponse;
import com.lifekit.backend.auth.dto.ProfileResponse;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LoginService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService jwtTokenService;
    private final String dummyPasswordHash;

    public LoginService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtTokenService jwtTokenService) {

        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenService = jwtTokenService;
        this.dummyPasswordHash =
                passwordEncoder.encode(UUID.randomUUID().toString());
    }

    @Transactional(readOnly = true)
    public LoginResponse login(LoginRequest request) {
        User user = userRepository
                .findByPhoneNumber(request.phone())
                .orElse(null);

        String passwordHash =
                user != null && user.getPasswordHash() != null
                        ? user.getPasswordHash()
                        : dummyPasswordHash;

        boolean passwordMatches =
                passwordEncoder.matches(request.password(), passwordHash);

        if (user == null
                || user.getStatus() != UserStatus.ACTIVE
                || user.getAccountType() != AccountType.GENERAL
                || user.getPasswordHash() == null
                || !passwordMatches) {

            throw new AuthException(
                    401,
                    "INVALID_CREDENTIALS",
                    "휴대폰 번호 또는 비밀번호가 올바르지 않습니다.");
        }

        Jwt jwt = jwtTokenService.issue(user.getPublicId());

        ProfileResponse member = new ProfileResponse(
                user.getPublicId(),
                user.getName(),
                maskPhone(user.getPhoneNumber()),
                user.getAccountType());

        return new LoginResponse(
                jwt.getTokenValue(),
                jwt.getExpiresAt().atOffset(ZoneOffset.ofHours(9)),
                member);
    }

    private String maskPhone(String phone) {
        return phone.substring(0, 3)
                + "-****-"
                + phone.substring(phone.length() - 4);
    }
}
