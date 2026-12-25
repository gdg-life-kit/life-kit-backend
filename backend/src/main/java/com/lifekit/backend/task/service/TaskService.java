package com.lifekit.backend.task.service;

import com.lifekit.backend.auth.service.AuthException;
import com.lifekit.backend.delegation.entity.Delegation;
import com.lifekit.backend.delegation.entity.DelegationStatus;
import com.lifekit.backend.delegation.repository.DelegationRepository;
import com.lifekit.backend.life.entity.LifeEntry;
import com.lifekit.backend.life.repository.LifeEntryRepository;
import com.lifekit.backend.task.dto.TaskListResponse;
import com.lifekit.backend.task.dto.TaskPermissionRequest;
import com.lifekit.backend.task.dto.TaskPermissionResponse;
import com.lifekit.backend.task.dto.TaskRequest;
import com.lifekit.backend.task.dto.TaskResponse;
import com.lifekit.backend.task.entity.Contact;
import com.lifekit.backend.task.entity.DelegationPermission;
import com.lifekit.backend.task.entity.TaskShareField;
import com.lifekit.backend.task.entity.TaskShareSetting;
import com.lifekit.backend.task.entity.TaskTemplate;
import com.lifekit.backend.task.repository.ContactRepository;
import com.lifekit.backend.task.repository.DelegationPermissionRepository;
import com.lifekit.backend.task.repository.TaskShareFieldRepository;
import com.lifekit.backend.task.repository.TaskShareSettingRepository;
import com.lifekit.backend.task.repository.TaskTemplateRepository;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TaskService {

    private static final ZoneId KOREA_ZONE = ZoneId.of("Asia/Seoul");

    private final UserRepository userRepository;
    private final ContactRepository contactRepository;
    private final TaskTemplateRepository taskRepository;
    private final TaskShareSettingRepository settingRepository;
    private final TaskShareFieldRepository fieldRepository;
    private final LifeEntryRepository lifeEntryRepository;
    private final DelegationRepository delegationRepository;
    private final DelegationPermissionRepository permissionRepository;
    private final TaskUsageGuard taskUsageGuard;

    public TaskService(
            UserRepository userRepository,
            ContactRepository contactRepository,
            TaskTemplateRepository taskRepository,
            TaskShareSettingRepository settingRepository,
            TaskShareFieldRepository fieldRepository,
            LifeEntryRepository lifeEntryRepository,
            DelegationRepository delegationRepository,
            DelegationPermissionRepository permissionRepository,
            TaskUsageGuard taskUsageGuard) {

        this.userRepository = userRepository;
        this.contactRepository = contactRepository;
        this.taskRepository = taskRepository;
        this.settingRepository = settingRepository;
        this.fieldRepository = fieldRepository;
        this.lifeEntryRepository = lifeEntryRepository;
        this.delegationRepository = delegationRepository;
        this.permissionRepository = permissionRepository;
        this.taskUsageGuard = taskUsageGuard;
    }

    // 목록의 허용 여부와 연결 버전은 하나의 스냅샷으로 반환한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TaskListResponse getTasks(String userId) {

        User owner = getOwner(userId);

        List<TaskResponse> items = taskRepository
                .findAllByUserIdAndDeletedAtIsNullOrderByIdDesc(owner.getId())
                .stream()
                .map(this::toResponse)
                .toList();

        var active = delegationRepository.findOneByOwnerIdAndStatus(owner.getId(), DelegationStatus.ACTIVE)
                .map(link -> new TaskListResponse.ActiveDelegation(
                        link.getPublicId(), link.getDelegateName(), link.getSettingsVersion(),
                        items.stream().filter(item -> !item.allowDelegate()).count()))
                .orElse(null);
        return new TaskListResponse(items, active);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TaskPermissionResponse setPermission(
            String userId, String taskId, TaskPermissionRequest request) {
        User owner = getOwner(userId);
        // 기존 업무 수정과 같은 순서로 연결과 업무를 잠근다. 재연결 시 버전이 같아도 대상이 달라진다.
        Delegation link = getActiveDelegation(owner);
        TaskTemplate task = findOwnedTask(owner, taskId);
        if (link == null) {
            throw new AuthException(409, "NO_ACTIVE_DELEGATE", "승인된 대리인이 없습니다.");
        }
        if (!link.getPublicId().equals(request.delegationId())
                || !link.getSettingsVersion().equals(request.settingsVersion())) {
            throw new AuthException(409, "SETTINGS_CHANGED", "대리인과 업무 설정을 다시 확인해 주세요.");
        }

        boolean allowed = request.allowDelegate();
        boolean current = permissionRepository.existsByDelegationIdAndTaskTemplateIdAndRevokedAtIsNull(
                link.getId(), task.getId());
        if (current != allowed) {
            taskUsageGuard.assertNotInUse(task.getId());
            if (allowed) {
                LocalDateTime until = getSetting(task).getShareUntil();
                if (until == null || !until.isAfter(LocalDateTime.now(ZoneOffset.UTC))) {
                    throw new AuthException(409, "SHARE_DATE_PASSED", "공유 종료일을 먼저 설정해 주세요.");
                }
            }
            // 권한만 갱신한다. 담당자, 공유 항목, 기한과 진행 중인 인계 사본은 변경하지 않는다.
            updatePermission(task, link, allowed);
            link.increaseSettingsVersion();
        }
        return new TaskPermissionResponse(task.getPublicId(), link.getPublicId(), link.getSettingsVersion(), allowed);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TaskResponse create(String userId, TaskRequest request) {

        User owner = getOwner(userId);

        Delegation delegation = getActiveDelegation(owner);

        validateDelegate(request, delegation);

        List<LifeEntry> entries =
                getOwnedEntries(owner, request.sharedEntryIds());

        LocalDateTime shareUntil = toShareUntil(request.shareEndDate());

        Contact contact = saveContact(owner, request);

        TaskTemplate task = taskRepository.save(new TaskTemplate(
                owner,
                contact,
                request.category(),
                request.title().strip()));

        TaskShareSetting setting = settingRepository.save(
                new TaskShareSetting(task, shareUntil));

        saveFields(setting, entries);

        updatePermission(task, delegation, request.allowDelegate());

        increaseVersion(delegation);

        return toResponse(task);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TaskResponse update(
            String userId, String taskId, TaskRequest request) {

        User owner = getOwner(userId);

        Delegation delegation = getActiveDelegation(owner);

        TaskTemplate task = findOwnedTask(owner, taskId);

        taskUsageGuard.assertNotInUse(task.getId());

        validateDelegate(request, delegation);

        List<LifeEntry> entries =
                getOwnedEntries(owner, request.sharedEntryIds());

        LocalDateTime shareUntil = toShareUntil(request.shareEndDate());

        Contact contact = task.getContact();

        if (!contact.getName().equals(request.assigneeName().strip())
                || !contact.getPhoneNumber().equals(request.assigneePhone())) {
            contact = saveContact(owner, request);
        }

        task.update(
                contact,
                request.category(),
                request.title().strip());

        TaskShareSetting setting = getSetting(task);

        setting.updateShareUntil(shareUntil);

        fieldRepository.deleteByShareSettingId(setting.getId());
        fieldRepository.flush();

        saveFields(setting, entries);

        updatePermission(task, delegation, request.allowDelegate());

        increaseVersion(delegation);

        return toResponse(task);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String userId, String taskId) {

        User owner = getOwner(userId);

        Delegation delegation = getActiveDelegation(owner);

        TaskTemplate task = findOwnedTask(owner, taskId);

        taskUsageGuard.assertNotInUse(task.getId());

        TaskShareSetting setting = getSetting(task);

        fieldRepository.deleteByShareSettingId(setting.getId());

        setting.clearShareUntil();

        revokePermissions(task);

        task.delete();

        increaseVersion(delegation);
    }

    private User getOwner(String userId) {

        User user = userRepository.findByPublicId(userId)
                .filter(member -> member.getStatus() == UserStatus.ACTIVE)
                .orElseThrow(() -> new AuthException(
                        401, "AUTH_REQUIRED", "로그인 정보가 유효하지 않습니다."));

        if (user.getAccountType() != AccountType.GENERAL) {
            throw new AuthException(
                    403, "FORBIDDEN", "일반 회원만 업무를 관리할 수 있습니다.");
        }

        return user;
    }

    private TaskTemplate findOwnedTask(User owner, String taskId) {

        if (taskId == null || !taskId.matches("^[A-Za-z0-9_-]{1,64}$")) {
            throw new AuthException(
                    400, "INVALID_INPUT", "업무 ID를 확인해 주세요.");
        }

        return taskRepository
                .findByPublicIdAndUserIdAndDeletedAtIsNull(
                        taskId, owner.getId())
                .orElseThrow(() -> new AuthException(
                        404, "NOT_FOUND", "업무를 찾을 수 없습니다."));
    }

    private Delegation getActiveDelegation(User owner) {
        return delegationRepository
                .findByOwnerIdAndStatus(owner.getId(), DelegationStatus.ACTIVE)
                .orElse(null);
    }

    private void validateDelegate(
            TaskRequest request, Delegation delegation) {

        if (Boolean.TRUE.equals(request.allowDelegate())
                && delegation == null) {
            throw new AuthException(
                    409, "NO_ACTIVE_DELEGATE", "승인된 대리인이 없습니다.");
        }
    }

    private List<LifeEntry> getOwnedEntries(
            User owner, List<String> entryIds) {

        if (entryIds == null || entryIds.isEmpty()
                || new HashSet<>(entryIds).size() != entryIds.size()) {
            throw new AuthException(
                    400, "INVALID_INPUT", "공유 항목을 확인해 주세요.");
        }

        return entryIds.stream()
                .sorted()
                .map(entryId -> lifeEntryRepository
                        .findByPublicIdAndOwnerId(entryId, owner.getId())
                        .orElseThrow(() -> new AuthException(
                                400, "INVALID_INPUT", "공유할 수 없는 생활 정보입니다.")))
                .toList();
    }

    private Contact saveContact(User owner, TaskRequest request) {

        return contactRepository.save(new Contact(
                owner,
                request.assigneeName().strip(),
                request.assigneePhone()));
    }

    private TaskShareSetting getSetting(TaskTemplate task) {

        return settingRepository.findByTaskTemplateId(task.getId())
                .orElseThrow(() -> new AuthException(
                        500, "INTERNAL_ERROR", "업무 공유 설정을 찾을 수 없습니다."));
    }

    private void saveFields(
            TaskShareSetting setting, List<LifeEntry> entries) {

        List<TaskShareField> fields = entries.stream()
                .map(entry -> new TaskShareField(setting, entry))
                .toList();

        fieldRepository.saveAll(fields);
    }

    private void updatePermission(
            TaskTemplate task, Delegation delegation, boolean allowed) {

        revokePermissions(task);

        if (allowed) {
            permissionRepository.save(
                    new DelegationPermission(delegation, task));
        }
    }

    private void revokePermissions(TaskTemplate task) {

        permissionRepository
                .findAllByTaskTemplateIdAndRevokedAtIsNull(task.getId())
                .forEach(DelegationPermission::revoke);
    }

    private void increaseVersion(Delegation delegation) {
        if (delegation != null) {
            delegation.increaseSettingsVersion();
        }
    }

    private LocalDateTime toShareUntil(LocalDate shareEndDate) {

        if (shareEndDate == null) {
            return null;
        }

        if (shareEndDate.isBefore(LocalDate.now(KOREA_ZONE))
                || shareEndDate.isAfter(LocalDate.of(9999, 12, 30))) {
            throw new AuthException(
                    400, "INVALID_INPUT", "공유 종료일을 확인해 주세요.");
        }

        return shareEndDate.plusDays(1)
                .atStartOfDay(KOREA_ZONE)
                .withZoneSameInstant(ZoneOffset.UTC)
                .toLocalDateTime();
    }

    private LocalDate toShareEndDate(LocalDateTime shareUntil) {

        if (shareUntil == null) {
            return null;
        }

        return shareUntil.atOffset(ZoneOffset.UTC)
                .atZoneSameInstant(KOREA_ZONE)
                .toLocalDate()
                .minusDays(1);
    }

    private TaskResponse toResponse(TaskTemplate task) {

        TaskShareSetting setting = getSetting(task);

        List<String> entryIds = fieldRepository
                .findAllByShareSettingIdOrderByIdAsc(setting.getId())
                .stream()
                .map(field -> field.getLifeEntry().getPublicId())
                .toList();

        boolean allowed = permissionRepository
                .findAllByTaskTemplateIdAndRevokedAtIsNull(task.getId())
                .stream()
                .anyMatch(DelegationPermission::isActive);

        return new TaskResponse(
                task.getPublicId(),
                task.getCategory(),
                task.getTitle(),
                task.getContact().getName(),
                task.getContact().getPhoneNumber(),
                entryIds,
                allowed,
                toShareEndDate(setting.getShareUntil()));
    }
}
