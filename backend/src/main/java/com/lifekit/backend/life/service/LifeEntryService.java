
package com.lifekit.backend.life.service;

import com.lifekit.backend.auth.service.AuthException;
import com.lifekit.backend.delegation.entity.Delegation;
import com.lifekit.backend.delegation.entity.DelegationStatus;
import com.lifekit.backend.delegation.repository.DelegationRepository;
import com.lifekit.backend.life.dto.LifeEntryListResponse;
import com.lifekit.backend.life.dto.LifeEntryRequest;
import com.lifekit.backend.life.dto.LifeEntryResponse;
import com.lifekit.backend.life.entity.LifeEntry;
import com.lifekit.backend.life.repository.LifeEntryRepository;
import com.lifekit.backend.task.repository.TaskShareFieldRepository;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LifeEntryService {

    private final LifeEntryRepository lifeEntryRepository;
    private final UserRepository userRepository;
    private final LifeEncryptionService encryptionService;
    private final TaskShareFieldRepository fieldRepository;
    private final DelegationRepository delegationRepository;
    private final LifeEntryUsageGuard usageGuard;

    public LifeEntryService(
            LifeEntryRepository lifeEntryRepository,
            UserRepository userRepository,
            LifeEncryptionService encryptionService,
            TaskShareFieldRepository fieldRepository,
            DelegationRepository delegationRepository,
            LifeEntryUsageGuard usageGuard) {

        this.lifeEntryRepository = lifeEntryRepository;
        this.userRepository = userRepository;
        this.encryptionService = encryptionService;
        this.fieldRepository = fieldRepository;
        this.delegationRepository = delegationRepository;
        this.usageGuard = usageGuard;
    }

    @Transactional(readOnly = true)
    public LifeEntryListResponse getEntries(String userId) {

        User owner = getOwner(userId);

        List<LifeEntryResponse> entries = lifeEntryRepository
                .findAllByOwnerIdOrderByIdAsc(owner.getId())
                .stream()
                .map(this::toResponse)
                .toList();

        return new LifeEntryListResponse(entries);
    }

    @Transactional
    public LifeEntryResponse create(
            String userId, LifeEntryRequest request) {

        User owner = getOwner(userId);
        String entryId = "li_" + UUID.randomUUID();

        LifeEntry entry = new LifeEntry(
                entryId,
                owner,
                request.category(),
                encryptionService.encrypt(
                        request.label(), context(userId, entryId, "label")),
                encryptionService.encrypt(
                        request.value(), context(userId, entryId, "value")));

        return toResponse(lifeEntryRepository.saveAndFlush(entry));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LifeEntryResponse update(
            String userId,
            String entryId,
            LifeEntryRequest request) {

        User owner = getOwner(userId);

        Delegation delegation = getActiveDelegation(owner);

        LifeEntry entry = findOwnedEntry(owner, entryId);

        usageGuard.assertNotShared(entry.getId());

        boolean referenced = fieldRepository.existsByLifeEntryId(entry.getId());

        entry.update(
                request.category(),
                encryptionService.encrypt(
                        request.label(), context(userId, entryId, "label")),
                encryptionService.encrypt(
                        request.value(), context(userId, entryId, "value")));

        if (referenced && delegation != null) {
            delegation.increaseSettingsVersion();
        }

        return toResponse(entry);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String userId, String entryId) {

        User owner = getOwner(userId);

        getActiveDelegation(owner);

        LifeEntry entry = findOwnedEntry(owner, entryId);

        if (fieldRepository.existsByLifeEntryId(entry.getId())
                || usageGuard.isShared(entry.getId())) {
            throw new AuthException(
                    409, "ENTRY_REFERENCED", "업무에 연결된 항목입니다.");
        }

        lifeEntryRepository.delete(entry);
    }

    private Delegation getActiveDelegation(User owner) {

        return delegationRepository
                .findByOwnerIdAndStatus(owner.getId(), DelegationStatus.ACTIVE)
                .orElse(null);
    }

    private User getOwner(String userId) {

        User user = userRepository.findByPublicId(userId)
                .filter(member -> member.getStatus() == UserStatus.ACTIVE)
                .orElseThrow(() -> new AuthException(
                        401, "AUTH_REQUIRED", "로그인 정보가 유효하지 않습니다."));

        if (user.getAccountType() != AccountType.GENERAL) {
            throw new AuthException(
                    403, "FORBIDDEN", "허용되지 않은 작업입니다.");
        }

        return user;
    }

    private LifeEntry findOwnedEntry(User owner, String entryId) {

        if (entryId == null || !entryId.matches("^[A-Za-z0-9_-]{1,64}$")) {
            throw new AuthException(
                    400, "INVALID_INPUT", "입력값을 확인해 주세요.");
        }

        return lifeEntryRepository
                .findByPublicIdAndOwnerId(entryId, owner.getId())
                .orElseThrow(() -> new AuthException(
                        404, "NOT_FOUND", "대상을 찾을 수 없습니다."));
    }

    private LifeEntryResponse toResponse(LifeEntry entry) {

        String userId = entry.getOwner().getPublicId();
        String entryId = entry.getPublicId();

        return new LifeEntryResponse(
                entryId,
                entry.getCategory(),
                encryptionService.decrypt(
                        entry.getLabelCiphertext(),
                        context(userId, entryId, "label")),
                encryptionService.decrypt(
                        entry.getValueCiphertext(),
                        context(userId, entryId, "value")));
    }

    private String context(
            String userId, String entryId, String field) {

        return userId + ":" + entryId + ":" + field;
    }
}
