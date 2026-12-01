package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.WarehouseModel.DocumentState;
import com.stone.warehouse.domain.WarehouseModel.Kind;

import java.time.LocalDateTime;

final class DocumentRows {
    private DocumentRows() {}

    static class DocumentRow {
        String id;
        String warehouseId;
        Kind kind;
        String externalRef;
        String sourceDocumentId;
        DocumentState state;
        String requestHash;
        LocalDateTime createdAt;
    }

    static class LineRow {
        String id;
        String documentId;
        int lineNo;
        String skuId;
        String lotId;
        String batchCode;
        String sourceId;
        String destinationId;
        long quantity;
    }

    static class AuditRow {
        String id;
        String warehouseId;
        String documentId;
        String taskId;
        String action;
        String detail;
        LocalDateTime createdAt;
    }
}
