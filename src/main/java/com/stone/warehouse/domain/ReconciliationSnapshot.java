package com.stone.warehouse.domain;

import java.time.LocalDateTime;
import java.util.Locale;

import static com.stone.warehouse.domain.WarehouseProblem.require;

public final class ReconciliationSnapshot {
    public final String id;
    public final String warehouseId;
    public final String requestKey;
    public final LocalDateTime createdAt;
    public final long rowCount;
    public final long differenceCount;

    public ReconciliationSnapshot(String id, String warehouseId, String requestKey, LocalDateTime createdAt,
                                  long rowCount, long differenceCount) {
        this.id = id;
        this.warehouseId = warehouseId;
        this.requestKey = requestKey;
        this.createdAt = createdAt;
        this.rowCount = rowCount;
        this.differenceCount = differenceCount;
    }

    public static String normalizeRequestKey(String key) {
        require(key != null && key.matches("[A-Za-z0-9._:/-]{1,64}"),
                "INVALID_INPUT", "快照请求标识须为 1 至 64 个字母、数字或 ._:/- 字符");
        return key.toUpperCase(Locale.ROOT);
    }
}
