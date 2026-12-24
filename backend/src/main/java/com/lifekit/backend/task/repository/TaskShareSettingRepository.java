package com.lifekit.backend.task.repository;

import com.lifekit.backend.task.entity.TaskShareSetting;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TaskShareSettingRepository
        extends JpaRepository<TaskShareSetting, Long> {

    Optional<TaskShareSetting> findByTaskTemplateId(Long taskTemplateId);
}
