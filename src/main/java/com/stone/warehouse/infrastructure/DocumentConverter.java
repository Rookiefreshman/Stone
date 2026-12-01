package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.WarehouseModel.Audit;
import com.stone.warehouse.domain.WarehouseModel.Document;
import com.stone.warehouse.domain.WarehouseModel.Line;
import com.stone.warehouse.infrastructure.DocumentRows.AuditRow;
import com.stone.warehouse.infrastructure.DocumentRows.DocumentRow;
import com.stone.warehouse.infrastructure.DocumentRows.LineRow;

final class DocumentConverter {
    private DocumentConverter() {}

    static Document toDomain(DocumentRow row) {
        return Document.restore(row.id, row.warehouseId, row.kind, row.externalRef, row.sourceDocumentId,
                row.requestHash, row.state, row.createdAt);
    }

    static DocumentRow toEntity(Document document) {
        DocumentRow row = new DocumentRow();
        row.id = document.id;
        row.warehouseId = document.warehouseId;
        row.kind = document.kind;
        row.externalRef = document.externalRef;
        row.sourceDocumentId = document.sourceDocumentId;
        row.state = document.getState();
        row.requestHash = document.requestHash;
        return row;
    }

    static Line toDomain(LineRow row) {
        return Line.restore(row.id, row.documentId, row.lineNo, row.skuId, row.lotId, row.batchCode,
                row.sourceId, row.destinationId, row.quantity);
    }

    static LineRow toEntity(Line line) {
        LineRow row = new LineRow();
        row.id = line.id;
        row.documentId = line.documentId;
        row.lineNo = line.lineNo;
        row.skuId = line.skuId;
        row.lotId = line.lotId;
        row.sourceId = line.sourceId;
        row.destinationId = line.destinationId;
        row.quantity = line.quantity;
        return row;
    }

    static Audit toDomain(AuditRow row) {
        Audit audit = new Audit();
        audit.id = row.id;
        audit.warehouseId = row.warehouseId;
        audit.documentId = row.documentId;
        audit.taskId = row.taskId;
        audit.action = row.action;
        audit.detail = row.detail;
        audit.createdAt = row.createdAt;
        return audit;
    }

    static AuditRow toEntity(Audit audit) {
        AuditRow row = new AuditRow();
        row.id = audit.id;
        row.warehouseId = audit.warehouseId;
        row.documentId = audit.documentId;
        row.taskId = audit.taskId;
        row.action = audit.action;
        row.detail = audit.detail;
        return row;
    }
}
