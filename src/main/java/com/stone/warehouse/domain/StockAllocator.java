package com.stone.warehouse.domain;

import com.stone.warehouse.domain.WarehouseModel.Stock;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.stone.warehouse.domain.WarehouseModel.MAX_LINE_QUANTITY;
import static com.stone.warehouse.domain.WarehouseProblem.require;

/** 同一会话按行消耗合格候选的可用量，候选顺序由调用方确定。 */
public final class StockAllocator {
    private final Map<Dimension, Long> planned = new HashMap<>();

    public Plan allocate(long requestedQuantity, List<Stock> orderedEligibleCandidates) {
        require(requestedQuantity > 0 && requestedQuantity <= MAX_LINE_QUANTITY,
                "INVALID_QUANTITY", "分配数量须为 1 至 10 亿");
        long remaining = requestedQuantity;
        List<Pick> allocations = new ArrayList<>();
        for (Stock candidate : orderedEligibleCandidates) {
            Dimension dimension = new Dimension(candidate.locationId, candidate.lotId);
            long consumed = planned.getOrDefault(dimension, 0L);
            long available = candidate.available();
            if (available <= consumed) {
                continue;
            }
            long quantity = Math.min(remaining, available - consumed);
            allocations.add(new Pick(candidate, quantity));
            planned.put(dimension, consumed + quantity);
            remaining -= quantity;
            if (remaining == 0) {
                break;
            }
        }
        return new Plan(requestedQuantity - remaining, remaining, allocations);
    }

    public static final class Plan {
        public final long allocatedQuantity;
        public final long shortageQuantity;
        public final List<Pick> allocations;

        private Plan(long allocatedQuantity, long shortageQuantity, List<Pick> allocations) {
            this.allocatedQuantity = allocatedQuantity;
            this.shortageQuantity = shortageQuantity;
            this.allocations = Collections.unmodifiableList(new ArrayList<>(allocations));
        }
    }

    public static final class Pick {
        public final String locationId;
        public final String locationCode;
        public final String lotId;
        public final String batchCode;
        public final LocalDate expiresOn;
        public final long quantity;

        private Pick(Stock candidate, long quantity) {
            this.locationId = candidate.locationId;
            this.locationCode = candidate.locationCode;
            this.lotId = candidate.lotId;
            this.batchCode = candidate.batchCode;
            this.expiresOn = candidate.expiresOn;
            this.quantity = quantity;
        }
    }

    private static final class Dimension {
        private final String locationId;
        private final String lotId;

        private Dimension(String locationId, String lotId) {
            this.locationId = locationId;
            this.lotId = lotId;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Dimension)) {
                return false;
            }
            Dimension dimension = (Dimension) other;
            return Objects.equals(locationId, dimension.locationId) && Objects.equals(lotId, dimension.lotId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(locationId, lotId);
        }
    }
}
