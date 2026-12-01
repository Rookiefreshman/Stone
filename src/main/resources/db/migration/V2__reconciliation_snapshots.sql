CREATE TABLE IF NOT EXISTS inventory_reconciliation_snapshot (
    id VARCHAR(36) PRIMARY KEY,
    warehouse_id VARCHAR(36) NOT NULL,
    request_key VARCHAR(64) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (warehouse_id, request_key),
    INDEX ix_reconciliation_snapshot_board (warehouse_id, created_at, id),
    FOREIGN KEY (warehouse_id) REFERENCES warehouse(id)
);

CREATE TABLE IF NOT EXISTS inventory_reconciliation_snapshot_line (
    snapshot_id VARCHAR(36) NOT NULL,
    location_id VARCHAR(36) NOT NULL,
    lot_id VARCHAR(36) NOT NULL,
    location_code VARCHAR(40),
    sku_code VARCHAR(40),
    batch_code VARCHAR(40),
    balance_present BOOLEAN NOT NULL,
    ledger_present BOOLEAN NOT NULL,
    on_hand BIGINT NOT NULL,
    reserved BIGINT NOT NULL,
    ledger_on_hand DECIMAL(65, 0) NOT NULL,
    ledger_reserved DECIMAL(65, 0) NOT NULL,
    PRIMARY KEY (snapshot_id, location_id, lot_id),
    FOREIGN KEY (snapshot_id) REFERENCES inventory_reconciliation_snapshot(id)
);
