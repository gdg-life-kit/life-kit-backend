package com.lifekit.backend.task.repository;

import com.lifekit.backend.task.entity.TaskTemplate;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface TaskTemplateRepository
        extends JpaRepository<TaskTemplate, Long> {

    List<TaskTemplate> findAllByUserIdAndDeletedAtIsNullOrderByIdDesc(
            Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<TaskTemplate> findByPublicIdAndUserIdAndDeletedAtIsNull(
            String publicId, Long userId);
}
