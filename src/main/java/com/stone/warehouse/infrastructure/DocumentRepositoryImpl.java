package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.DocumentRepository;
import com.stone.warehouse.domain.WarehouseModel.Audit;
import com.stone.warehouse.domain.WarehouseModel.Document;
import com.stone.warehouse.domain.WarehouseModel.DocumentState;
import com.stone.warehouse.domain.WarehouseModel.Kind;
import com.stone.warehouse.domain.WarehouseModel.Line;
import com.stone.warehouse.infrastructure.DocumentRows.DocumentRow;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.stream.Collectors;

import static com.stone.warehouse.domain.WarehouseProblem.require;

@Repository
class DocumentRepositoryImpl implements DocumentRepository {
    private final DocumentMapper mapper;

    DocumentRepositoryImpl(DocumentMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Document document(String id) {
        DocumentRow row = mapper.document(id);
        return row == null ? null : DocumentConverter.toDomain(row);
    }

    @Override
    public Document documentByRef(String warehouseId, Kind kind, String externalRef) {
        DocumentRow row = mapper.documentByRef(warehouseId, kind, externalRef);
        return row == null ? null : DocumentConverter.toDomain(row);
    }

    @Override
    public List<Document> documents(String warehouseId, int limit, int offset) {
        return mapper.documents(warehouseId, limit, offset).stream()
                .map(DocumentConverter::toDomain).collect(Collectors.toList());
    }

    @Override
    public void insertDocument(Document document) {
        mapper.insertDocument(DocumentConverter.toEntity(document));
    }

    @Override
    public void updateState(Document document, DocumentState previousState) {
        int changed = mapper.updateState(document.id, document.warehouseId, document.getState(), previousState);
        require(changed == 1, "INVALID_STATE", "单据状态已变化，请刷新后重试");
    }

    @Override
    public void insertLine(Line line) {
        mapper.insertLine(DocumentConverter.toEntity(line));
    }

    @Override
    public List<Line> lines(String documentId) {
        return mapper.lines(documentId).stream().map(DocumentConverter::toDomain).collect(Collectors.toList());
    }

    @Override
    public long shipped(String documentId, String lotId) {
        return mapper.shipped(documentId, lotId);
    }

    @Override
    public long returning(String sourceDocumentId, String lotId) {
        return mapper.returning(sourceDocumentId, lotId);
    }

    @Override
    public List<Document> waveDocuments(String waveId) {
        return mapper.waveDocuments(waveId).stream().map(DocumentConverter::toDomain).collect(Collectors.toList());
    }

    @Override
    public void insertAudit(Audit audit) {
        mapper.insertAudit(DocumentConverter.toEntity(audit));
    }

    @Override
    public List<Audit> audits(String documentId) {
        return mapper.audits(documentId).stream().map(DocumentConverter::toDomain).collect(Collectors.toList());
    }
}
