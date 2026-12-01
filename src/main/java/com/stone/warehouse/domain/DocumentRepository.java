package com.stone.warehouse.domain;

import com.stone.warehouse.domain.WarehouseModel.Audit;
import com.stone.warehouse.domain.WarehouseModel.Document;
import com.stone.warehouse.domain.WarehouseModel.DocumentState;
import com.stone.warehouse.domain.WarehouseModel.Kind;
import com.stone.warehouse.domain.WarehouseModel.Line;

import java.util.List;

public interface DocumentRepository {
    Document document(String id);
    Document documentByRef(String warehouseId, Kind kind, String externalRef);
    List<Document> documents(String warehouseId, int limit, int offset);
    void insertDocument(Document document);
    void updateState(Document document, DocumentState previousState);
    void insertLine(Line line);
    List<Line> lines(String documentId);
    long shipped(String documentId, String lotId);
    long returning(String sourceDocumentId, String lotId);
    List<Document> waveDocuments(String waveId);
    void insertAudit(Audit audit);
    List<Audit> audits(String documentId);
}
