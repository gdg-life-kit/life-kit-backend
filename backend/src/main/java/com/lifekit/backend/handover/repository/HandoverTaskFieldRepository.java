package com.lifekit.backend.handover.repository;

import com.lifekit.backend.handover.entity.HandoverTaskField;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface HandoverTaskFieldRepository extends JpaRepository<HandoverTaskField, Long> {

    List<HandoverTaskField> findAllByHandoverTaskIdOrderByIdAsc(Long handoverTaskId);
}
