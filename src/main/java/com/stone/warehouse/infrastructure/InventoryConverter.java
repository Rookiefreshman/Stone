package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.InventoryReconciliation;
import com.stone.warehouse.domain.WarehouseModel.Ledger;
import com.stone.warehouse.domain.WarehouseModel.Stock;

final class InventoryConverter {
    private InventoryConverter() {}

    static InventoryReconciliation toDomain(InventoryReconciliationRow row) {
        return new InventoryReconciliation(row.locationId, row.lotId, row.balancePresent, row.ledgerPresent,
                row.onHand, row.reserved, row.ledgerOnHand.toBigIntegerExact(), row.ledgerReserved.toBigIntegerExact());
    }

    static Stock toDomain(StockEntity row) {
        Stock stock = new Stock(row.locationId, row.lotId, row.onHand, row.reserved);
        stock.locationCode = row.locationCode;
        stock.locationType = row.locationType;
        stock.skuId = row.skuId;
        stock.skuCode = row.skuCode;
        stock.batchCode = row.batchCode;
        stock.expiresOn = row.expiresOn;
        return stock;
    }

    static StockEntity toEntity(Stock stock) {
        StockEntity row = new StockEntity();
        row.locationId = stock.locationId;
        row.lotId = stock.lotId;
        row.onHand = stock.getOnHand();
        row.reserved = stock.getReserved();
        return row;
    }

    static Ledger toDomain(LedgerEntity row) {
        Ledger ledger = new Ledger();
        ledger.id = row.id;
        ledger.warehouseId = row.warehouseId;
        ledger.taskId = row.taskId;
        ledger.locationId = row.locationId;
        ledger.lotId = row.lotId;
        ledger.reason = row.reason;
        ledger.batchCode = row.batchCode;
        ledger.deltaOnHand = row.deltaOnHand;
        ledger.deltaReserved = row.deltaReserved;
        ledger.createdAt = row.createdAt;
        return ledger;
    }

    static LedgerEntity toEntity(Ledger ledger) {
        LedgerEntity row = new LedgerEntity();
        row.id = ledger.id;
        row.warehouseId = ledger.warehouseId;
        row.taskId = ledger.taskId;
        row.locationId = ledger.locationId;
        row.lotId = ledger.lotId;
        row.reason = ledger.reason;
        row.deltaOnHand = ledger.deltaOnHand;
        row.deltaReserved = ledger.deltaReserved;
        return row;
    }
}
