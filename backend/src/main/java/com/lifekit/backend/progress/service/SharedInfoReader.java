package com.lifekit.backend.progress.service;

import com.lifekit.backend.progress.dto.WorkResponse.SharedField;
import java.util.List;

// LINK-03과 동일한 공개 범위로 해당 인계 업무의 사본만 조회한다.
@FunctionalInterface
public interface SharedInfoReader {
    List<SharedField> read(long tokenId, long handoverTaskId);
}
