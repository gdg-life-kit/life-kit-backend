package com.lifekit.backend.handover.repository;

import com.lifekit.backend.handover.entity.HandoverTask;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface HandoverTaskRepository extends JpaRepository<HandoverTask, Long> {

    List<HandoverTask> findAllByRecipientHandoverIdOrderByIdAsc(Long handoverId);

    // LINK-02/04에서 상태 확인과 변경을 같은 트랜잭션 안에서 직렬화한다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<HandoverTask> findByPublicId(String publicId);
}
