package com.stone.warehouse.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.stone.warehouse.domain.WarehouseModel.Document;
import static com.stone.warehouse.domain.WarehouseModel.DocumentState;
import static com.stone.warehouse.domain.WarehouseModel.Kind;
import static com.stone.warehouse.domain.WarehouseModel.Line;
import static com.stone.warehouse.domain.WarehouseProblem.require;

public final class OutboundAllocationPreview {
    public final String documentId;
    public final String warehouseId;
    public final DocumentState documentState;
    public final LocalDate checkedOn;
    public final Instant observedAt;
    public final boolean stockSufficient;
    public final boolean canRelease;
    public final String waveId;
    public final List<String> blockers;
    public final List<LineAllocation> lines;

    private OutboundAllocationPreview(Document document, LocalDate checkedOn, Instant observedAt,
                                      String waveId, List<LineAllocation> lines) {
        this.documentId = document.id;
        this.warehouseId = document.warehouseId;
        this.documentState = document.getState();
        this.checkedOn = checkedOn;
        this.observedAt = observedAt;
        this.waveId = waveId;
        this.lines = Collections.unmodifiableList(new ArrayList<>(lines));
        this.stockSufficient = lines.stream().allMatch(line -> line.shortageQuantity == 0);
        List<String> reasons = new ArrayList<>();
        if (documentState != DocumentState.APPROVED) {
            reasons.add("NOT_APPROVED");
        }
        if (waveId != null) {
            reasons.add("WAVE_ASSIGNED");
        }
        if (!stockSufficient) {
            reasons.add("INSUFFICIENT_STOCK");
        }
        this.blockers = Collections.unmodifiableList(reasons);
        this.canRelease = reasons.isEmpty();
    }

    public static void requireSupported(Document document) {
        require(document.kind == Kind.OUTBOUND, "PREVIEW_UNSUPPORTED", "仅出库单支持库存分配预检");
        require(document.getState() == DocumentState.DRAFT || document.getState() == DocumentState.APPROVED,
                "INVALID_STATE", "仅草稿或已审核的出库单支持库存分配预检");
    }

    public static OutboundAllocationPreview create(Document document, LocalDate checkedOn, Instant observedAt,
                                                    String waveId, List<LineAllocation> lines) {
        requireSupported(document);
        return new OutboundAllocationPreview(document, checkedOn, observedAt, waveId, lines);
    }

    public static final class LineAllocation {
        public final String lineId;
        public final int lineNo;
        public final String skuId;
        public final String lotId;
        public final String sourceId;
        public final long quantity;
        public final long allocatedQuantity;
        public final long shortageQuantity;
        public final List<StockAllocator.Pick> allocations;

        public LineAllocation(Line line, StockAllocator.Plan plan) {
            this.lineId = line.id;
            this.lineNo = line.lineNo;
            this.skuId = line.skuId;
            this.lotId = line.lotId;
            this.sourceId = line.sourceId;
            this.quantity = line.quantity;
            this.allocatedQuantity = plan.allocatedQuantity;
            this.shortageQuantity = plan.shortageQuantity;
            this.allocations = Collections.unmodifiableList(new ArrayList<>(plan.allocations));
        }
    }
}
