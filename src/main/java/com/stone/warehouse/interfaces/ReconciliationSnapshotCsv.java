package com.stone.warehouse.interfaces;

import com.stone.warehouse.application.ReconciliationSnapshotService;
import com.stone.warehouse.domain.InventoryReconciliation;
import com.stone.warehouse.domain.ReconciliationSnapshotLine;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.List;

final class ReconciliationSnapshotCsv {
    private static final int BATCH_SIZE = 200;
    private static final String HEADER = "locationId,lotId,locationCode,skuCode,batchCode,balancePresent,"
            + "ledgerPresent,onHand,reserved,ledgerOnHand,ledgerReserved,differenceOnHand,differenceReserved,consistent\r\n";

    private ReconciliationSnapshotCsv() {}

    static void write(ReconciliationSnapshotService service, String warehouseId, String snapshotId,
                      boolean differencesOnly, OutputStream output) throws IOException {
        Writer writer = new OutputStreamWriter(output, StandardCharsets.UTF_8);
        writer.write(HEADER);
        String afterLocationId = null;
        String afterLotId = null;
        while (true) {
            List<ReconciliationSnapshotLine> lines =
                    service.linesAfter(warehouseId, snapshotId, afterLocationId, afterLotId, BATCH_SIZE,
                            differencesOnly);
            for (ReconciliationSnapshotLine line : lines) {
                InventoryReconciliation item = line.reconciliation;
                writeRow(writer, item.locationId, item.lotId, line.locationCode, line.skuCode, line.batchCode,
                        Boolean.toString(item.balancePresent), Boolean.toString(item.ledgerPresent),
                        Long.toString(item.onHand), Long.toString(item.reserved),
                        item.ledgerOnHand.toString(), item.ledgerReserved.toString(),
                        item.differenceOnHand().toString(), item.differenceReserved().toString(),
                        Boolean.toString(item.consistent()));
            }
            if (lines.size() < BATCH_SIZE) {
                break;
            }
            InventoryReconciliation last = lines.get(lines.size() - 1).reconciliation;
            afterLocationId = last.locationId;
            afterLotId = last.lotId;
        }
        writer.flush();
    }

    private static void writeRow(Writer writer, String... values) throws IOException {
        for (int index = 0; index < values.length; index++) {
            if (index > 0) {
                writer.write(',');
            }
            writer.write('"');
            if (values[index] != null) {
                writer.write(values[index].replace("\"", "\"\""));
            }
            writer.write('"');
        }
        writer.write("\r\n");
    }
}
