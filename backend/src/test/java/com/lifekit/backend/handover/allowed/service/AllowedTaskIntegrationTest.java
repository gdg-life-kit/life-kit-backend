package com.lifekit.backend.handover.allowed.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.handover.allowed.dto.AllowedTasksResponse.Item;
import com.lifekit.backend.handover.allowed.repository.AllowedTaskRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/allowed/schema.sql")
@Sql("/allowed/data.sql")
class AllowedTaskIntegrationTest {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        // 이 격리 테스트는 V3 이후의 참조 테이블을 전용 SQL로 구성한다.
        properties.add("spring.flyway.target", () -> "3");
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///allowed_tasks");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired AllowedTaskService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired PlatformTransactionManager manager;
    @MockitoBean Clock clock;
    @MockitoSpyBean AllowedTaskRepository repository;

    @BeforeEach
    void prepare() {
        when(clock.instant()).thenReturn(Instant.parse("2026-12-01T00:00:00Z"));
    }

    @Test
    void returnsOnlyCurrentPermissionsAndMatchingOwnersInRegistrationOrder() {
        var result = service.list(2, "dl_A");
        assertThat(json.readTree(json.writeValueAsString(result))).isEqualTo(json.readTree("""
                {"ownerName":"소유자A","delegationId":"dl_A","settingsVersion":3,"items":[
                    {"taskId":"tk_a","title":"업무A","assigneeName":"담당A","shareEndDate":"2027-01-31"},
                    {"taskId":"tk_b","title":"업무B","assigneeName":"담당A","shareEndDate":"2027-01-31"},
                    {"taskId":"tk_c","title":"업무C","assigneeName":"담당B","shareEndDate":"2027-01-31"}]}
                """));
        assertThat(service.list(2, "dl_A")).isEqualTo(result);
        var other = service.list(2, "dl_B");
        assertThat(other.settingsVersion()).isEqualTo(7);
        assertThat(other.ownerName()).isEqualTo("소유자C");
        assertThat(other.items()).extracting(Item::taskId).containsExactly("tk_other");
    }

    @Test
    void emptyListRetainsConnectionAndVersion() {
        assertThat(json.readTree(json.writeValueAsString(service.list(4, "dl_C")))).isEqualTo(json.readTree("""
                {"ownerName":"소유자B","delegationId":"dl_C","settingsVersion":1,"items":[]}
                """));
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 4, 5})
    void rejectsOwnerOtherDelegateAndUnrelatedMember(long member) {
        assertThatThrownBy(() -> service.list(member, "dl_A")).hasMessage("FORBIDDEN");
        verify(repository, never()).findEligible(anyLong(), anyLong(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "PENDING_VERIFICATION", "REVOKED", "REJECTED"})
    void blocksInactiveConnection(String status) {
        jdbc.update("UPDATE delegations SET status=? WHERE id=10", status);
        assertThatThrownBy(() -> service.list(2, "dl_A")).hasMessage("FORBIDDEN");
        verify(repository, never()).findEligible(anyLong(), anyLong(), any());
    }

    @Test
    void distinguishesPreviousConnectionFromUnknownCaseSensitiveId() {
        assertThatThrownBy(() -> service.list(2, "dl_old")).hasMessage("FORBIDDEN");
        assertThatThrownBy(() -> service.list(2, "dl_a")).hasMessage("NOT_FOUND");
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-12-31", "2027-01-31", "2028-02-29"})
    void usesLastKoreanCalendarDayAndExclusiveDeadline(String date) {
        var lastDay = LocalDate.parse(date);
        var end = lastDay.plusDays(1).atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant();
        jdbc.update("UPDATE task_share_settings SET share_until=?", date + " 15:00:00");
        when(clock.instant()).thenReturn(end.minusNanos(1000), end, end.plusNanos(1000));
        assertThat(service.list(2, "dl_A").items()).extracting(Item::shareEndDate)
                .containsExactly(lastDay, lastDay, lastDay);
        assertThat(service.list(2, "dl_A").items()).isEmpty();
        assertThat(service.list(2, "dl_A").items()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE delegation_permissions SET revoked_at=NOW() WHERE task_template_id=11",
            "UPDATE task_templates SET deleted_at=NOW() WHERE id=11",
            "UPDATE task_share_settings SET share_until=NULL WHERE task_template_id=11",
            "UPDATE task_share_settings SET share_until='2026-11-30 15:00:00' WHERE task_template_id=11",
            "UPDATE delegations SET status='REVOKED' WHERE id=10"
    })
    void readsOneVersionThenObservesTheNextCommit(String change) {
        // 연결 조회와 업무 조회 사이에 별도 연결에서 설정 변경과 버전 증가를 함께 커밋한다.
        try (var writer = Executors.newSingleThreadExecutor()) {
            doAnswer(call -> {
                writer.submit(() -> new TransactionTemplate(manager).executeWithoutResult(tx -> {
                    jdbc.update(change);
                    jdbc.update("UPDATE delegations SET settings_version=4 WHERE id=10");
                })).get(10, TimeUnit.SECONDS);
                return call.callRealMethod();
            }).doCallRealMethod().when(repository).findEligible(eq(10L), eq(2L), any());

            var first = service.list(2, "dl_A");
            assertThat(first.settingsVersion()).isEqualTo(3);
            assertThat(first.items()).extracting(Item::taskId).containsExactly("tk_a", "tk_b", "tk_c");
            if (change.startsWith("UPDATE delegations ")) {
                assertThatThrownBy(() -> service.list(2, "dl_A")).hasMessage("FORBIDDEN");
            } else {
                var next = service.list(2, "dl_A");
                assertThat(next.settingsVersion()).isEqualTo(4);
                assertThat(next.items()).extracting(Item::taskId).containsExactly("tk_b", "tk_c");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE delegations SET settings_version=0 WHERE id=10",
            "UPDATE contacts SET name=REPEAT('x',31) WHERE id=1",
            "UPDATE task_templates SET title=REPEAT('x',51) WHERE id=11",
            "UPDATE task_templates SET public_id='bad/id' WHERE id=11"
    })
    void rejectsMalformedStoredData(String change) {
        jdbc.update(change);
        assertThatThrownBy(() -> service.list(2, "dl_A")).isInstanceOf(AllowedTaskException.class)
                .hasMessage("INTERNAL_ERROR").hasNoCause();
    }

    @Test
    void usesTwoSelectsRegardlessOfTaskCount() {
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            long before = selects();
            assertThat(service.list(2, "dl_A").items()).hasSize(3);
            assertThat(selects() - before).isEqualTo(2);
            before = selects();
            assertThat(service.list(2, "dl_B").items()).hasSize(1);
            assertThat(selects() - before).isEqualTo(2);
        });
    }

    private long selects() {
        return jdbc.queryForObject("SHOW SESSION STATUS LIKE 'Com_select'", (rs, row) -> rs.getLong(2));
    }
}
