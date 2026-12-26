package com.lifekit.backend.handover.repository;

import com.lifekit.backend.handover.entity.TaskProgressLog;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TaskProgressLogRepository extends JpaRepository<TaskProgressLog, Long> {

    List<TaskProgressLog> findAllByHandoverTaskIdOrderByCreatedAtAscIdAsc(Long handoverTaskId);
}
