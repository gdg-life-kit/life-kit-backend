package com.lifekit.backend.auth.kakao.repository;

import com.lifekit.backend.auth.kakao.entity.KakaoAccount;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface KakaoAccountRepository
        extends JpaRepository<KakaoAccount, Long> {

    Optional<KakaoAccount> findByKakaoUserId(Long kakaoUserId);

    boolean existsByUser_Id(Long userId);

    boolean existsByKakaoUserId(Long kakaoUserId);
}
