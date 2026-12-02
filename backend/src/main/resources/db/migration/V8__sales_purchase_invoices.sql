-- Sales and purchase invoice lifecycle with immutable posted accounting references.
INSERT INTO permissions(code, description) VALUES
 ('invoice:read', 'View sales and purchase invoices'),
 ('invoice:manage', 'Create and update draft invoices'),
 ('invoice:post', 'Post invoices and generate accounting journals')
ON CONFLICT (code) DO NOTHING;

CREATE TABLE invoices (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    invoice_type VARCHAR(10) NOT NULL,
    invoice_number VARCHAR(50) NOT NULL,
    partner_id UUID NOT NULL,
    fiscal_period_id UUID NOT NULL,
    invoice_date DATE NOT NULL,
    due_date DATE NOT NULL,
    currency_code CHAR(3) NOT NULL DEFAULT 'INR',
    subtotal NUMERIC(19,4) NOT NULL,
    tax_total NUMERIC(19,4) NOT NULL,
    grand_total NUMERIC(19,4) NOT NULL,
    status VARCHAR(12) NOT NULL DEFAULT 'DRAFT',
    journal_entry_id UUID,
    notes VARCHAR(1000),
    created_by VARCHAR(255) NOT NULL,
    posted_by VARCHAR(255),
    posted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_invoice_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_invoice_number UNIQUE (tenant_id, invoice_type, invoice_number),
    CONSTRAINT fk_invoice_partner FOREIGN KEY (tenant_id, partner_id)
        REFERENCES business_partners(tenant_id, id),
    CONSTRAINT fk_invoice_period FOREIGN KEY (tenant_id, fiscal_period_id)
        REFERENCES fiscal_periods(tenant_id, id),
    CONSTRAINT fk_invoice_journal FOREIGN KEY (tenant_id, journal_entry_id)
        REFERENCES journal_entries(tenant_id, id),
    CONSTRAINT chk_invoice_type CHECK (invoice_type IN ('SALES','PURCHASE')),
    CONSTRAINT chk_invoice_status CHECK (status IN ('DRAFT','POSTED','VOID')),
    CONSTRAINT chk_invoice_dates CHECK (due_date >= invoice_date),
    CONSTRAINT chk_invoice_amounts CHECK (subtotal >= 0 AND tax_total >= 0 AND grand_total = subtotal + tax_total)
);
CREATE TABLE invoice_lines (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    invoice_id UUID NOT NULL,
    line_number INTEGER NOT NULL,
    description VARCHAR(300) NOT NULL,
    quantity NUMERIC(19,4) NOT NULL,
    unit_price NUMERIC(19,4) NOT NULL,
    tax_rate NUMERIC(7,4) NOT NULL DEFAULT 0,
    line_subtotal NUMERIC(19,4) NOT NULL,
    tax_amount NUMERIC(19,4) NOT NULL,
    line_total NUMERIC(19,4) NOT NULL,
    CONSTRAINT fk_invoice_line_invoice FOREIGN KEY (tenant_id, invoice_id)
        REFERENCES invoices(tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_invoice_line_number UNIQUE (invoice_id, line_number),
    CONSTRAINT chk_invoice_line_values CHECK (
        quantity > 0 AND unit_price >= 0 AND tax_rate BETWEEN 0 AND 100
        AND line_subtotal >= 0 AND tax_amount >= 0 AND line_total = line_subtotal + tax_amount
    )
);
CREATE INDEX idx_invoice_tenant_type_date ON invoices(tenant_id, invoice_type, invoice_date DESC);
CREATE INDEX idx_invoice_tenant_partner ON invoices(tenant_id, partner_id, status);
CREATE INDEX idx_invoice_tenant_status ON invoices(tenant_id, status, created_at DESC);
CREATE INDEX idx_invoice_lines_tenant_invoice ON invoice_lines(tenant_id, invoice_id);

DO $$
DECLARE tbl TEXT;
BEGIN
    FOREACH tbl IN ARRAY ARRAY['invoices','invoice_lines']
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
  AND p.code IN ('invoice:read','invoice:manage','invoice:post')
ON CONFLICT (role_id, permission_id) DO NOTHING;
