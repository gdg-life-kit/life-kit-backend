package com.lifekit.backend.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase.Replace;
import org.springframework.dao.DataIntegrityViolationException;

@DataJpaTest(properties = {
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true"
})
@AutoConfigureTestDatabase(replace = Replace.NONE)
@EnabledIfEnvironmentVariable(named = "TEST_DB_URL", matches = ".+")
class UserRepositoryTest {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private EntityManager entityManager;

    @Test
    void findByPublicIdReturnsSavedUser() {
        User savedUser = userRepository.saveAndFlush(
                createUser("01000000101"));

        entityManager.clear();

        User foundUser = userRepository
                .findByPublicId(savedUser.getPublicId())
                .orElseThrow();

        assertThat(foundUser.getId()).isEqualTo(savedUser.getId());
        assertThat(foundUser.getPublicId())
                .isEqualTo(savedUser.getPublicId());
        assertThat(foundUser.getPhoneNumber())
                .isEqualTo("01000000101");
    }

    @Test
    void duplicatePhoneNumberThrowsExceptionOnFlush() {
        userRepository.saveAndFlush(createUser("01000000102"));

        assertThatThrownBy(() ->
                userRepository.saveAndFlush(createUser("01000000102")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private User createUser(String phone) {
        return new User(
                "테스트 회원",
                phone,
                "test-password-hash",
                AccountType.GENERAL,
                LocalDateTime.now(ZoneOffset.UTC));
    }
}
