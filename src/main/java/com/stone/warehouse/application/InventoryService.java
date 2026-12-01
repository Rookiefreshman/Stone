package com.stone.warehouse.application;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.stereotype.Service;

import com.stone.warehouse.domain.InventoryRepository;
import com.stone.warehouse.domain.StockMovement;
import com.stone.warehouse.domain.ExecutionRepository;
import com.stone.warehouse.domain.WarehouseRepository;
import static com.stone.warehouse.domain.StockMovement.RESERVE;
import static com.stone.warehouse.domain.WarehouseModel.*;
import static com.stone.warehouse.domain.WarehouseProblem.*;

@Service
class InventoryService {
    private final WarehouseRepository repository;
    private final ExecutionRepository executionRepository;
    private final InventoryRepository inventoryRepository;

    InventoryService(WarehouseRepository repository, ExecutionRepository executionRepository,
                     InventoryRepository inventoryRepository) {
        this.repository = repository;
        this.executionRepository = executionRepository;
        this.inventoryRepository = inventoryRepository;
    }

    void ensureEligibleBatch(Task task) {
        Lot lot = found(repository.lotById(task.lotId), "商品批次");
        lot.requireEligibleOn(LocalDate.now(ZoneOffset.UTC));
    }

    void ensureUnfrozen(String warehouseId, String locationId, String lotId) {
        require(executionRepository.activeCount(warehouseId, locationId, lotId) == 0,
                "COUNT_LOCKED", "该库位批次正处于盘点冻结");
    }

    void reserve(Document document, Line line) {
        long remaining = line.quantity;
        for (Stock stock : inventoryRepository.candidates(line.skuId, line.lotId, line.sourceId,
                LocalDate.now(ZoneOffset.UTC))) {
            if (executionRepository.activeCount(document.warehouseId, stock.locationId, stock.lotId) > 0) {
                continue;
            }
            if (line.destinationId != null) {
                ensureUnfrozen(document.warehouseId, line.destinationId, stock.lotId);
            }
            long quantity = Math.min(remaining, stock.available());
            Task task = createTask(document, line, stock.lotId, stock.locationId, quantity);
            post(task, RESERVE);
            remaining -= quantity;
            if (remaining == 0) {
                return;
            }
        }
        require(false, "INSUFFICIENT_STOCK", "第 " + line.lineNo + " 行的合格可用库存不足");
    }

    Task createTask(Document document, Line line, String lotId, String sourceId, long quantity) {
        Task task = Task.ready(UUID.randomUUID().toString(), document, line, lotId, sourceId, quantity);
        executionRepository.insertTask(task);
        return task;
    }

    void createCountTask(Document document, Line line) {
        Stock stock = inventoryRepository.stock(line.sourceId, line.lotId);
        int activeWork = executionRepository.activeWork(document.warehouseId, line.sourceId, line.lotId);
        Task task = document.planCountTask(UUID.randomUUID().toString(), line, stock, activeWork);
        executionRepository.insertTask(task);
    }

    void acceptCount(Document document, Task task) {
        Stock stock = inventoryRepository.stock(task.sourceId, task.lotId);
        boolean newStock = stock == null;
        if (newStock) {
            stock = new Stock(task.sourceId, task.lotId, 0, 0);
        }
        long previousOnHand = stock.getOnHand();
        long previousReserved = stock.getReserved();
        Ledger entry = stock.adjustToCount(document, task);
        if (entry != null) {
            persist(task, stock, entry, newStock, previousOnHand, previousReserved);
        }
    }

    void post(Task task, StockMovement movement) {
        String locationId = movement.locationOf(task);
        Stock stock = inventoryRepository.stock(locationId, task.lotId);
        boolean newStock = stock == null;
        if (newStock) {
            stock = new Stock(locationId, task.lotId, 0, 0);
        }
        long previousOnHand = stock.getOnHand();
        long previousReserved = stock.getReserved();
        Ledger entry = stock.apply(movement, task.quantity);
        persist(task, stock, entry, newStock, previousOnHand, previousReserved);
    }

    private void persist(Task task, Stock stock, Ledger entry, boolean newStock,
                         long previousOnHand, long previousReserved) {
        if (newStock) {
            inventoryRepository.insertStock(stock);
        } else {
            inventoryRepository.updateStock(stock, previousOnHand, previousReserved);
        }
        entry.id = UUID.randomUUID().toString();
        entry.warehouseId = task.warehouseId;
        entry.taskId = task.id;
        inventoryRepository.insertLedger(entry);
    }
}
