package com.stone.warehouse.application;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

import com.stone.warehouse.domain.InventoryRepository;
import com.stone.warehouse.domain.StockMovement;
import com.stone.warehouse.domain.StockAllocator;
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
        StockAllocator allocator = new StockAllocator();
        long remaining = line.quantity;
        for (Stock stock : inventoryRepository.candidates(document.warehouseId, line.skuId, line.lotId,
                line.sourceId, LocalDate.now(ZoneOffset.UTC))) {
            if (!sourceUnfrozen(document.warehouseId, stock)) {
                continue;
            }
            StockAllocator.Plan plan = allocator.allocate(remaining, Collections.singletonList(stock));
            for (StockAllocator.Pick pick : plan.allocations) {
                if (line.destinationId != null) {
                    ensureUnfrozen(document.warehouseId, line.destinationId, pick.lotId);
                }
                Task task = createTask(document, line, pick.lotId, pick.locationId, pick.quantity);
                post(task, RESERVE);
            }
            remaining = plan.shortageQuantity;
            if (remaining == 0) {
                return;
            }
        }
        require(false, "INSUFFICIENT_STOCK", "第 " + line.lineNo + " 行的合格可用库存不足");
    }

    List<Stock> eligibleCandidates(String warehouseId, Line line, LocalDate today) {
        List<Stock> eligible = new ArrayList<>();
        for (Stock stock : inventoryRepository.candidates(warehouseId, line.skuId, line.lotId, line.sourceId, today)) {
            if (sourceUnfrozen(warehouseId, stock)) {
                eligible.add(stock);
            }
        }
        return eligible;
    }

    private boolean sourceUnfrozen(String warehouseId, Stock stock) {
        return executionRepository.activeCount(warehouseId, stock.locationId, stock.lotId) == 0;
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
