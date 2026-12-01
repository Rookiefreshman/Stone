package com.stone.warehouse.infrastructure;

import java.time.LocalDateTime;

class LedgerEntity {
    String id;
    String warehouseId;
    String taskId;
    String locationId;
    String lotId;
    String reason;
    String batchCode;
    long deltaOnHand;
    long deltaReserved;
    LocalDateTime createdAt;
}
