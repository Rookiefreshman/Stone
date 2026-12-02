package com.stone.warehouse.domain;

import com.stone.warehouse.domain.WarehouseModel.Ledger;
import com.stone.warehouse.domain.WarehouseModel.Stock;

import java.time.LocalDate;
import java.util.List;

public interface InventoryRepository {
    Stock stock(String locationId, String lotId);
    List<Stock> stocks(String warehouseId, int limit, int offset);
    List<Stock> candidates(String warehouseId, String skuId, String lotId, String sourceId, LocalDate today);
    void insertStock(Stock stock);
    void updateStock(Stock stock, long previousOnHand, long previousReserved);
    void insertLedger(Ledger ledger);
    List<Ledger> ledger(String warehouseId, int limit, int offset);
    List<InventoryReconciliation> reconciliation(String warehouseId, int limit, int offset);
}
