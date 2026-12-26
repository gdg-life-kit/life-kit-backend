package com.lifekit.backend.handover.repository;

import com.lifekit.backend.handover.entity.HandoverRecipient;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface HandoverRecipientRepository extends JpaRepository<HandoverRecipient, Long> {

    List<HandoverRecipient> findAllByHandoverIdOrderByIdAsc(Long handoverId);
}
