package com.lifekit.backend.auth.service;

import com.lifekit.backend.auth.dto.ProfileResponse;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MemberProfileService {

    private final UserRepository userRepository;

    public MemberProfileService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public ProfileResponse getProfile(String userId) {
        User user = userRepository.findByPublicId(userId)
                .filter(member -> member.getStatus() == UserStatus.ACTIVE)
                .orElseThrow(() -> new AuthException(
                        401,
                        "AUTH_REQUIRED",
                        "로그인 정보가 유효하지 않습니다."));

        return new ProfileResponse(
                user.getPublicId(),
                user.getName(),
                maskPhone(user.getPhoneNumber()),
                user.getAccountType());
    }

    private String maskPhone(String phone) {
        return phone.substring(0, 3)
                + "-****-"
                + phone.substring(phone.length() - 4);
    }
}
