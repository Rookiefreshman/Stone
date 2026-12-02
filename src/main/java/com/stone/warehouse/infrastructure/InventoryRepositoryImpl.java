package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.InventoryRepository;
import com.stone.warehouse.domain.InventoryReconciliation;
import com.stone.warehouse.domain.WarehouseModel.Ledger;
import com.stone.warehouse.domain.WarehouseModel.Stock;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

import static com.stone.warehouse.domain.WarehouseProblem.require;

@Repository
class InventoryRepositoryImpl implements InventoryRepository {
    private final InventoryMapper mapper;

    InventoryRepositoryImpl(InventoryMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Stock stock(String locationId, String lotId) {
        StockEntity row = mapper.stock(locationId, lotId);
        return row == null ? null : InventoryConverter.toDomain(row);
    }

    @Override
    public List<Stock> stocks(String warehouseId, int limit, int offset) {
        return mapper.stocks(warehouseId, limit, offset).stream()
                .map(InventoryConverter::toDomain).collect(Collectors.toList());
    }

    @Override
    public List<Stock> candidates(String warehouseId, String skuId, String lotId, String sourceId, LocalDate today) {
        return mapper.candidates(warehouseId, skuId, lotId, sourceId, today).stream()
                .map(InventoryConverter::toDomain).collect(Collectors.toList());
    }

    @Override
    public void insertStock(Stock stock) {
        int inserted = mapper.insertStock(InventoryConverter.toEntity(stock));
        require(inserted == 1, "STOCK_CONFLICT", "库存余额不满足记账约束");
    }

    @Override
    public void updateStock(Stock stock, long previousOnHand, long previousReserved) {
        int updated = mapper.updateStock(InventoryConverter.toEntity(stock), previousOnHand, previousReserved);
        require(updated == 1, "STOCK_CONFLICT", "库存余额已变化或不满足记账约束");
    }

    @Override
    public void insertLedger(Ledger ledger) {
        mapper.insertLedger(InventoryConverter.toEntity(ledger));
    }

    @Override
    public List<Ledger> ledger(String warehouseId, int limit, int offset) {
        return mapper.ledger(warehouseId, limit, offset).stream()
                .map(InventoryConverter::toDomain).collect(Collectors.toList());
    }

    @Override
    public List<InventoryReconciliation> reconciliation(String warehouseId, int limit, int offset) {
        return mapper.reconciliation(warehouseId, limit, offset).stream()
                .map(InventoryConverter::toDomain).collect(Collectors.toList());
    }
}
