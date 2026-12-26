package com.lifekit.backend.life.repository;

import com.lifekit.backend.life.entity.LifeEntry;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface LifeEntryRepository extends JpaRepository<LifeEntry, Long> {

    List<LifeEntry> findAllByOwnerIdOrderByIdAsc(Long ownerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<LifeEntry> findByPublicIdAndOwnerId(
            String publicId, Long ownerId);
}
