package com.lifekit.backend.task.repository;

import com.lifekit.backend.task.entity.TaskShareField;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TaskShareFieldRepository
        extends JpaRepository<TaskShareField, Long> {

    List<TaskShareField> findAllByShareSettingIdOrderByIdAsc(
            Long shareSettingId);

    void deleteByShareSettingId(Long shareSettingId);

    boolean existsByLifeEntryId(Long lifeEntryId);

    List<TaskShareField> findAllByLifeEntryId(Long lifeEntryId);
}
