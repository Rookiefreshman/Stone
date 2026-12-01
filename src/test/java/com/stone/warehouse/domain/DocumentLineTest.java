package com.stone.warehouse.domain;

import com.stone.warehouse.domain.WarehouseModel.Document;
import com.stone.warehouse.domain.WarehouseModel.DocumentState;
import com.stone.warehouse.domain.WarehouseModel.Kind;
import com.stone.warehouse.domain.WarehouseModel.Line;
import com.stone.warehouse.domain.WarehouseModel.Lot;
import com.stone.warehouse.domain.WarehouseModel.Master;
import com.stone.warehouse.domain.WarehouseModel.MasterType;
import org.junit.jupiter.api.Test;

import static com.stone.warehouse.domain.WarehouseModel.MAX_LINE_QUANTITY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DocumentLineTest {
    @Test
    void countPlanStoresZeroAndOutboundQuantityMustStayWithinItsLimit() {
        Master sku = sku();
        Lot lot = Lot.register("lot", sku.id, "B1", null);
        Document count = Document.draft("count", "warehouse", Kind.COUNT, "COUNT-1", null, "hash");
        Line countLine = count.createLine("count-line", 1, sku, lot, "source", null, null);
        assertThat(countLine.quantity).isZero();

        Document outbound = Document.draft("outbound", "warehouse", Kind.OUTBOUND, "OUT-1", null, "hash");
        Line outboundLine = outbound.createLine("outbound-line", 1, sku, null, null, null, 1L);
        assertThat(outboundLine.lotId).isNull();
        WarehouseProblem zero = assertThrows(WarehouseProblem.class,
                () -> outbound.createLine("zero", 2, sku, null, null, null, 0L));
        assertThat(zero.getCode()).isEqualTo("INVALID_QUANTITY");
        WarehouseProblem excessive = assertThrows(WarehouseProblem.class,
                () -> outbound.createLine("excessive", 2, sku, null, null, null, MAX_LINE_QUANTITY + 1));
        assertThat(excessive.getCode()).isEqualTo("INVALID_QUANTITY");
    }

    @Test
    void rejectsAnotherSkusBatchAndPreservesAcceptedLineIdentity() {
        Master sku = sku();
        Document inbound = Document.draft("inbound", "warehouse", Kind.INBOUND, "IN-1", null, "hash");
        Lot otherSkuLot = Lot.register("other-lot", "other-sku", "B1", null);

        WarehouseProblem problem = assertThrows(WarehouseProblem.class,
                () -> inbound.createLine("invalid-line", 1, sku, otherSkuLot, null, "destination", 3L));

        assertThat(problem.getCode()).isEqualTo("INVALID_DOCUMENT");
        Lot correctLot = Lot.register("lot", sku.id, "batch-1", null);
        Line line = inbound.createLine("line", 1, sku, correctLot, null, "destination", 3L);
        inbound.approve();
        assertThat(line.documentId).isEqualTo(inbound.id);
        assertThat(line.skuId).isEqualTo(sku.id);
        assertThat(line.lotId).isEqualTo(correctLot.id);
        assertThat(line.batchCode).isEqualTo("BATCH-1");
        assertThat(line.quantity).isEqualTo(3);
    }

    @Test
    void returnMustFitRemainingShippedQuantityAndReferenceAShippedOrderInTheSameWarehouse() {
        Document returns = Document.draft("returns", "warehouse", Kind.RETURN, "RMA-1", "outbound", "hash");
        Line line = Line.restore("line", returns.id, 1, "sku", "lot", "B1", null, "quarantine", 4);
        assertDoesNotThrow(() -> returns.validateReturnAllowance(line, 6, 2));
        WarehouseProblem excessive = assertThrows(WarehouseProblem.class,
                () -> returns.validateReturnAllowance(line, 6, 3));
        assertThat(excessive.getCode()).isEqualTo("RETURN_EXCEEDS_SHIPMENT");

        Document shipped = Document.restore("outbound", "warehouse", Kind.OUTBOUND, "OUT-1", null, "hash",
                DocumentState.COMPLETED, null);
        assertDoesNotThrow(() -> returns.validateReturnSource(shipped));
        Document unshipped = Document.restore("outbound", "warehouse", Kind.OUTBOUND, "OUT-1", null, "hash",
                DocumentState.PACKED, null);
        WarehouseProblem pending = assertThrows(WarehouseProblem.class,
                () -> returns.validateReturnSource(unshipped));
        assertThat(pending.getCode()).isEqualTo("INVALID_RETURN");
        Document foreign = Document.restore("outbound", "other-warehouse", Kind.OUTBOUND, "OUT-1", null, "hash",
                DocumentState.COMPLETED, null);
        WarehouseProblem wrongWarehouse = assertThrows(WarehouseProblem.class,
                () -> returns.validateReturnSource(foreign));
        assertThat(wrongWarehouse.getCode()).isEqualTo("INVALID_RETURN");
    }

    private Master sku() {
        return Master.create("sku", "warehouse", MasterType.SKU, "SKU-1", "商品", null, null);
    }
}
