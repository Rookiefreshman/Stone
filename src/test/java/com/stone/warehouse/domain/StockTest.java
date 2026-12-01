package com.stone.warehouse.domain;

import com.stone.warehouse.domain.WarehouseModel.Ledger;
import com.stone.warehouse.domain.WarehouseModel.Stock;
import org.junit.jupiter.api.Test;

import static com.stone.warehouse.domain.StockMovement.COUNT_ADJUST;
import static com.stone.warehouse.domain.StockMovement.PUTAWAY;
import static com.stone.warehouse.domain.StockMovement.SHIP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StockTest {
    @Test
    void rejectedShipmentLeavesBothQuantitiesIntact() {
        Stock stock = new Stock("source", "lot", 5, 2);

        WarehouseProblem problem = assertThrows(WarehouseProblem.class, () -> stock.apply(SHIP, 3));

        assertThat(problem.getCode()).isEqualTo("STOCK_CONFLICT");
        assertThat(stock.getOnHand()).isEqualTo(5);
        assertThat(stock.getReserved()).isEqualTo(2);
    }

    @Test
    void overflowIsReportedAsStockConflict() {
        Stock stock = new Stock("destination", "lot", 1, 0);

        WarehouseProblem problem = assertThrows(WarehouseProblem.class, () -> stock.apply(PUTAWAY, Long.MAX_VALUE));

        assertThat(problem.getCode()).isEqualTo("STOCK_CONFLICT");
        assertThat(stock.getOnHand()).isEqualTo(1);
    }

    @Test
    void countLossProducesTheSameDeltaInBalanceAndLedger() {
        Stock stock = new Stock("source", "lot", 5, 0);

        Ledger entry = stock.apply(COUNT_ADJUST, -2);

        assertThat(stock.getOnHand()).isEqualTo(3);
        assertThat(entry.reason).isEqualTo("COUNT_ADJUST");
        assertThat(entry.deltaOnHand).isEqualTo(-2);
        assertThat(entry.deltaReserved).isZero();
    }
}
