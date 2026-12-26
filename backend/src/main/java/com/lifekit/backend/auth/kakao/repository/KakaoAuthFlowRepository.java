package com.lifekit.backend.auth.kakao.repository;

import com.lifekit.backend.auth.kakao.entity.KakaoAuthFlow;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface KakaoAuthFlowRepository
        extends JpaRepository<KakaoAuthFlow, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<KakaoAuthFlow> findByCookieHash(String cookieHash);
}
