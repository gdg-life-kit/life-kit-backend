package com.lifekit.backend.auth.kakao.repository;

import com.lifekit.backend.auth.kakao.entity.KakaoSignupToken;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface KakaoSignupTokenRepository
        extends JpaRepository<KakaoSignupToken, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<KakaoSignupToken> findByTokenHash(String tokenHash);
}
