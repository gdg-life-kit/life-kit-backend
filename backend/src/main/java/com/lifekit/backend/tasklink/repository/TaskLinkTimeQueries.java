package com.lifekit.backend.tasklink.repository;

import com.lifekit.backend.tasklink.repository.TaskAccessTokenRepository.CurrentAccess;
import java.time.LocalDateTime;
import java.util.Optional;

interface TaskLinkTimeQueries {

    Optional<LocalDateTime> lockPendingDeadline(long taskId);

    Optional<CurrentAccess> findAccessForWrite(long tokenId, long taskId);

    Optional<CurrentAccess> lockCurrentAccess(long tokenId, long taskId);
}
