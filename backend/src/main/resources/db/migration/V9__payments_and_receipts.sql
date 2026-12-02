-- Receipts and supplier payments with invoice-level allocation.
INSERT INTO permissions(code, description) VALUES
 ('payment:read', 'View customer receipts and vendor payments'),
 ('payment:manage', 'Create draft receipts and vendor payments'),
 ('payment:post', 'Post receipts and vendor payments')
ON CONFLICT (code) DO NOTHING;

CREATE TABLE payments (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    payment_type VARCHAR(10) NOT NULL,
    payment_number VARCHAR(50) NOT NULL,
    partner_id UUID NOT NULL,
    fiscal_period_id UUID NOT NULL,
    payment_date DATE NOT NULL,
    currency_code CHAR(3) NOT NULL,
    amount NUMERIC(19,4) NOT NULL,
    method VARCHAR(20) NOT NULL,
    reference VARCHAR(100),
    status VARCHAR(12) NOT NULL DEFAULT 'DRAFT',
    journal_entry_id UUID,
    notes VARCHAR(1000),
    created_by VARCHAR(255) NOT NULL,
    posted_by VARCHAR(255),
    posted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_payment_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_payment_number UNIQUE (tenant_id, payment_type, payment_number),
    CONSTRAINT fk_payment_partner FOREIGN KEY (tenant_id, partner_id)
        REFERENCES business_partners(tenant_id, id),
    CONSTRAINT fk_payment_period FOREIGN KEY (tenant_id, fiscal_period_id)
        REFERENCES fiscal_periods(tenant_id, id),
    CONSTRAINT fk_payment_journal FOREIGN KEY (tenant_id, journal_entry_id)
        REFERENCES journal_entries(tenant_id, id),
    CONSTRAINT chk_payment_type CHECK (payment_type IN ('RECEIPT','PAYMENT')),
    CONSTRAINT chk_payment_status CHECK (status IN ('DRAFT','POSTED','VOID')),
    CONSTRAINT chk_payment_amount CHECK (amount > 0),
    CONSTRAINT chk_payment_method CHECK (method IN ('CASH','BANK_TRANSFER','CHEQUE','CARD','UPI','OTHER'))
);
CREATE TABLE payment_allocations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    payment_id UUID NOT NULL,
    invoice_id UUID NOT NULL,
    allocated_amount NUMERIC(19,4) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_allocation_payment FOREIGN KEY (tenant_id, payment_id)
        REFERENCES payments(tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_allocation_invoice FOREIGN KEY (tenant_id, invoice_id)
        REFERENCES invoices(tenant_id, id),
    CONSTRAINT uq_payment_invoice_allocation UNIQUE (payment_id, invoice_id),
    CONSTRAINT chk_allocation_amount CHECK (allocated_amount > 0)
);
CREATE INDEX idx_payment_tenant_date ON payments(tenant_id, payment_type, payment_date DESC);
CREATE INDEX idx_payment_tenant_partner ON payments(tenant_id, partner_id, status);
CREATE INDEX idx_allocations_tenant_invoice ON payment_allocations(tenant_id, invoice_id);
CREATE INDEX idx_allocations_tenant_payment ON payment_allocations(tenant_id, payment_id);

DO $$
DECLARE tbl TEXT;
BEGIN
    FOREACH tbl IN ARRAY ARRAY['payments','payment_allocations']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', tbl);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', tbl);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::uuid) WITH CHECK (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::uuid)',
            tbl
        );
    END LOOP;
END $$;

INSERT INTO role_permissions(tenant_id, role_id, permission_id)
SELECT r.tenant_id, r.id, p.id
FROM roles r CROSS JOIN permissions p
WHERE r.name = 'TENANT_ADMIN'
  AND p.code IN ('payment:read','payment:manage','payment:post')
ON CONFLICT (role_id, permission_id) DO NOTHING;
