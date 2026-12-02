-- Finance foundation: tenant-scoped chart of accounts, fiscal periods and double-entry journals.
INSERT INTO permissions(code, description) VALUES
 ('finance:read', 'View financial accounts, periods and journals'),
 ('finance:manage', 'Manage chart of accounts and draft journals'),
 ('finance:post', 'Post balanced journal entries')
ON CONFLICT (code) DO NOTHING;

CREATE TABLE fiscal_periods (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    name VARCHAR(100) NOT NULL,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'OPEN',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_fiscal_period_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_fiscal_period_name UNIQUE (tenant_id, name),
    CONSTRAINT chk_fiscal_period_dates CHECK (end_date >= start_date),
    CONSTRAINT chk_fiscal_period_status CHECK (status IN ('OPEN','CLOSED'))
);
CREATE INDEX idx_fiscal_period_tenant_dates ON fiscal_periods(tenant_id, start_date, end_date);

CREATE TABLE chart_of_accounts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    account_code VARCHAR(30) NOT NULL,
    account_name VARCHAR(160) NOT NULL,
    account_type VARCHAR(20) NOT NULL,
    normal_balance VARCHAR(6) NOT NULL,
    parent_account_id UUID,
    is_system BOOLEAN NOT NULL DEFAULT FALSE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_coa_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_coa_tenant_code UNIQUE (tenant_id, account_code),
    CONSTRAINT fk_coa_parent FOREIGN KEY (tenant_id, parent_account_id)
        REFERENCES chart_of_accounts(tenant_id, id),
    CONSTRAINT chk_coa_type CHECK (account_type IN ('ASSET','LIABILITY','EQUITY','REVENUE','EXPENSE')),
    CONSTRAINT chk_coa_normal_balance CHECK (normal_balance IN ('DEBIT','CREDIT')),
    CONSTRAINT chk_coa_not_self_parent CHECK (parent_account_id IS NULL OR parent_account_id <> id)
);
CREATE INDEX idx_coa_tenant_type ON chart_of_accounts(tenant_id, account_type, account_code);

CREATE TABLE journal_entries (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    fiscal_period_id UUID NOT NULL,
    journal_number VARCHAR(40) NOT NULL,
    entry_date DATE NOT NULL,
    description VARCHAR(500) NOT NULL,
    reference VARCHAR(100),
    status VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
    created_by VARCHAR(255) NOT NULL,
    posted_by VARCHAR(255),
    posted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_journal_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_journal_tenant_number UNIQUE (tenant_id, journal_number),
    CONSTRAINT fk_journal_period FOREIGN KEY (tenant_id, fiscal_period_id)
        REFERENCES fiscal_periods(tenant_id, id),
    CONSTRAINT chk_journal_status CHECK (status IN ('DRAFT','POSTED','REVERSED'))
);
CREATE INDEX idx_journal_tenant_date ON journal_entries(tenant_id, entry_date DESC);
CREATE INDEX idx_journal_tenant_status ON journal_entries(tenant_id, status, created_at DESC);

CREATE TABLE journal_lines (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    journal_entry_id UUID NOT NULL,
    line_number INTEGER NOT NULL,
    account_id UUID NOT NULL,
    description VARCHAR(300),
    debit NUMERIC(19,4) NOT NULL DEFAULT 0,
    credit NUMERIC(19,4) NOT NULL DEFAULT 0,
    CONSTRAINT fk_journal_line_entry FOREIGN KEY (tenant_id, journal_entry_id)
        REFERENCES journal_entries(tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_journal_line_account FOREIGN KEY (tenant_id, account_id)
        REFERENCES chart_of_accounts(tenant_id, id),
    CONSTRAINT uq_journal_line_number UNIQUE (journal_entry_id, line_number),
    CONSTRAINT chk_journal_line_amounts CHECK (
        debit >= 0 AND credit >= 0 AND
        ((debit > 0 AND credit = 0) OR (credit > 0 AND debit = 0))
    )
);
CREATE INDEX idx_journal_lines_tenant_account ON journal_lines(tenant_id, account_id);

DO $$
DECLARE tbl TEXT;
BEGIN
    FOREACH tbl IN ARRAY ARRAY['fiscal_periods','chart_of_accounts','journal_entries','journal_lines']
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
  AND p.code IN ('finance:read','finance:manage','finance:post')
ON CONFLICT (role_id, permission_id) DO NOTHING;
