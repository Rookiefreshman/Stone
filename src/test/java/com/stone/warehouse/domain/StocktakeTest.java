package com.stone.warehouse.domain;

import com.stone.warehouse.domain.WarehouseModel.Document;
import com.stone.warehouse.domain.WarehouseModel.DocumentState;
import com.stone.warehouse.domain.WarehouseModel.Kind;
import com.stone.warehouse.domain.WarehouseModel.Ledger;
import com.stone.warehouse.domain.WarehouseModel.Line;
import com.stone.warehouse.domain.WarehouseModel.Stock;
import com.stone.warehouse.domain.WarehouseModel.Task;
import com.stone.warehouse.domain.WarehouseModel.TaskState;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StocktakeTest {
    @Test
    void plansZeroInventoryCountAndRejectsReservationsWithoutActiveTasks() {
        Document document = document(DocumentState.EXECUTING);
        Line line = Line.restore("line", document.id, 1, "sku", "lot", "BATCH",
                "source", null, 0);

        Task planned = document.planCountTask("task", line, null, 0);

        assertThat(planned.quantity).isZero();
        assertThat(planned.getState()).isEqualTo(TaskState.READY);
        assertThat(planned.sourceId).isEqualTo("source");
        Stock reserved = new Stock("source", "lot", 5, 1);
        WarehouseProblem problem = assertThrows(WarehouseProblem.class,
                () -> document.planCountTask("reserved-task", line, reserved, 0));
        assertThat(problem.getCode()).isEqualTo("COUNT_SCOPE_BUSY");
        assertThat(reserved.getOnHand()).isEqualTo(5);
        assertThat(reserved.getReserved()).isEqualTo(1);
    }

    @Test
    void checksSnapshotEvenWhenDifferenceIsZeroAndPostsValidDifference() {
        Document document = document(DocumentState.COUNTED);
        Task unchangedObservation = countedTask(5, 5L);
        Stock drifted = new Stock("source", "lot", 6, 0);

        WarehouseProblem problem = assertThrows(WarehouseProblem.class,
                () -> drifted.adjustToCount(document, unchangedObservation));

        assertThat(problem.getCode()).isEqualTo("COUNT_SNAPSHOT_CHANGED");
        assertThat(drifted.getOnHand()).isEqualTo(6);
        assertThat(drifted.getReserved()).isZero();

        Stock counted = new Stock("source", "lot", 5, 0);
        Ledger entry = counted.adjustToCount(document, countedTask(5, 3L));
        assertThat(counted.getOnHand()).isEqualTo(3);
        assertThat(counted.getReserved()).isZero();
        assertThat(entry.reason).isEqualTo("COUNT_ADJUST");
        assertThat(entry.deltaOnHand).isEqualTo(-2);
        assertThat(entry.deltaReserved).isZero();
        assertThat(entry.locationId).isEqualTo("source");
        assertThat(entry.lotId).isEqualTo("lot");
    }

    @Test
    void rejectsMissingHistoricalObservationAndMismatchedInventoryScope() {
        Document document = document(DocumentState.COUNTED);
        Stock balance = new Stock("source", "lot", 5, 0);
        Task missingObservation = countedTask(5, null);

        WarehouseProblem observationProblem = assertThrows(WarehouseProblem.class,
                () -> balance.adjustToCount(document, missingObservation));

        assertThat(observationProblem.getCode()).isEqualTo("INVALID_OBSERVATION");
        Stock otherLocation = new Stock("other-location", "lot", 5, 0);
        WarehouseProblem scopeProblem = assertThrows(WarehouseProblem.class,
                () -> otherLocation.adjustToCount(document, countedTask(5, 3L)));
        assertThat(scopeProblem.getCode()).isEqualTo("STOCK_CONFLICT");
        assertThat(balance.getOnHand()).isEqualTo(5);
        assertThat(otherLocation.getOnHand()).isEqualTo(5);
    }

    private Document document(DocumentState state) {
        return Document.restore("count", "warehouse", Kind.COUNT, "COUNT-1", null,
                "request-hash", state, null);
    }

    private Task countedTask(long snapshot, Long observation) {
        return Task.restore("task", "warehouse", "count", "line", "lot", "BATCH",
                "source", null, snapshot, TaskState.DONE, 1, observation);
    }
}
