package com.lifekit.backend.handover.history;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ListHistoryTest extends HistoryScenario {

    private static final String LIST = "/api/v1/handovers";

    @ParameterizedTest
    @CsvSource({"1,true", "2,false"})
    void onlyOwnerKeepsHistoryAfterRevocation(long id, boolean byOwner) throws Exception {
        prepare(id);
        // 기존 종료 이력까지 함께 조회해 최근 인계의 중복·누락과 정렬을 검증한다.
        db.update("""
                INSERT INTO handovers(id, public_id, owner_id, initiated_by, handover_type, situation, status, started_at, ended_at)
                VALUES (?, ?, ?, ?, 'SELF', 'OTHER', 'ENDED', UTC_TIMESTAMP() - INTERVAL 2 DAY, UTC_TIMESTAMP() - INTERVAL 1 DAY)
                """, id + 300, "old_" + id, id, id);
        ownerHistory(id, "ACTIVE");
        query(LIST, delegate).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].handoverId").value("ho_" + id))
                .andExpect(jsonPath("$.items[0].myRole").value("DELEGATE"))
                .andExpect(jsonPath("$.items[0].status").value("ACTIVE"));

        revoke(byOwner);
        ownerHistory(id, "ENDED");
        query(LIST, delegate).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());

        reconnect();
        ownerHistory(id, "ENDED");
        query(LIST, delegate).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    private void ownerHistory(long id, String state) throws Exception {
        query(LIST, owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].handoverId").value("ho_" + id))
                .andExpect(jsonPath("$.items[0].myRole").value("OWNER"))
                .andExpect(jsonPath("$.items[0].status").value(state))
                .andExpect(jsonPath("$.items[1].handoverId").value("old_" + id))
                .andExpect(jsonPath("$.items[1].status").value("ENDED"));
    }
}
