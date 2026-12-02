package com.stone.warehouse.domain;

import com.stone.warehouse.domain.WarehouseModel.Stock;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class StockAllocatorTest {
    @Test
    void sharesAvailabilityAcrossLinesWithoutChangingBalances() {
        Stock first = new Stock("A01", "LOT-1", 5, 1);
        Stock second = new Stock("A02", "LOT-2", 6, 2);
        StockAllocator allocator = new StockAllocator();

        StockAllocator.Plan firstLine = allocator.allocate(6, Arrays.asList(first, second));
        StockAllocator.Plan secondLine = allocator.allocate(4, Arrays.asList(first, second));

        assertThat(firstLine.allocatedQuantity).isEqualTo(6);
        assertThat(firstLine.shortageQuantity).isZero();
        assertThat(firstLine.allocations).extracting(pick -> pick.quantity).containsExactly(4L, 2L);
        assertThat(secondLine.allocatedQuantity).isEqualTo(2);
        assertThat(secondLine.shortageQuantity).isEqualTo(2);
        assertThat(secondLine.allocations).hasSize(1);
        assertThat(secondLine.allocations.get(0).locationId).isEqualTo("A02");
        assertThat(first.getOnHand()).isEqualTo(5);
        assertThat(first.getReserved()).isEqualTo(1);
        assertThat(second.getOnHand()).isEqualTo(6);
        assertThat(second.getReserved()).isEqualTo(2);
    }

    @Test
    void tracksLocationAndLotTogetherAndDoesNotDoubleAllocateDuplicateCandidates() {
        StockAllocator allocator = new StockAllocator();
        StockAllocator.Plan firstLine = allocator.allocate(10, Arrays.asList(
                new Stock("A01", "LOT-1", 5, 0), new Stock("A01", "LOT-1", 5, 0),
                new Stock("A01", "LOT-2", 3, 0), new Stock("A02", "LOT-1", 2, 0)));

        StockAllocator.Plan secondLine = allocator.allocate(1, Arrays.asList(
                new Stock("A01", "LOT-1", 5, 0), new Stock("A01", "LOT-2", 3, 0),
                new Stock("A02", "LOT-1", 2, 0)));

        assertThat(firstLine.allocatedQuantity).isEqualTo(10);
        assertThat(firstLine.shortageQuantity).isZero();
        assertThat(firstLine.allocations).hasSize(3);
        assertThat(firstLine.allocations).extracting(pick -> pick.quantity).containsExactly(5L, 3L, 2L);
        assertThat(secondLine.allocatedQuantity).isZero();
        assertThat(secondLine.shortageQuantity).isEqualTo(1);
        assertThat(secondLine.allocations).isEmpty();
    }
}
