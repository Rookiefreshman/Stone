package com.stone.warehouse.application;

import com.stone.warehouse.domain.DocumentRepository;
import com.stone.warehouse.domain.ExecutionRepository;
import com.stone.warehouse.domain.OutboundAllocationPreview;
import com.stone.warehouse.domain.StockAllocator;
import com.stone.warehouse.domain.WarehouseModel.Document;
import com.stone.warehouse.domain.WarehouseModel.Line;
import com.stone.warehouse.domain.WarehouseModel.Wave;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static com.stone.warehouse.domain.WarehouseProblem.found;
import static com.stone.warehouse.domain.WarehouseProblem.require;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class OutboundAllocationService {
    private final DocumentRepository documents;
    private final ExecutionRepository execution;
    private final InventoryService inventory;

    public OutboundAllocationService(DocumentRepository documents, ExecutionRepository execution,
                                     InventoryService inventory) {
        this.documents = documents;
        this.execution = execution;
        this.inventory = inventory;
    }

    public OutboundAllocationPreview preview(String warehouseId, String documentId) {
        Instant observedAt = Instant.now();
        LocalDate checkedOn = observedAt.atOffset(ZoneOffset.UTC).toLocalDate();
        Document document = found(documents.document(documentId), "单据");
        require(warehouseId.equals(document.warehouseId), "NOT_FOUND", "单据不存在");
        OutboundAllocationPreview.requireSupported(document);
        Wave wave = execution.activeWave(documentId);
        StockAllocator allocator = new StockAllocator();
        List<OutboundAllocationPreview.LineAllocation> lines = new ArrayList<>();
        for (Line line : documents.lines(documentId)) {
            StockAllocator.Plan plan = allocator.allocate(line.quantity,
                    inventory.eligibleCandidates(warehouseId, line, checkedOn));
            lines.add(new OutboundAllocationPreview.LineAllocation(line, plan));
        }
        return OutboundAllocationPreview.create(document, checkedOn, observedAt,
                wave == null ? null : wave.id, lines);
    }
}
