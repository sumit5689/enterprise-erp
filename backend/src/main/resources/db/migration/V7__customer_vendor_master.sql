-- Tenant-scoped customer and vendor master data.
INSERT INTO permissions(code, description) VALUES
 ('partner:read', 'View customer and vendor master records'),
 ('partner:manage', 'Create and update customer and vendor master records')
ON CONFLICT (code) DO NOTHING;

CREATE TABLE business_partners (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    company_id UUID,
    partner_code VARCHAR(40) NOT NULL,
    partner_type VARCHAR(12) NOT NULL,
    partner_name VARCHAR(180) NOT NULL,
    display_name VARCHAR(180),
    contact_person VARCHAR(160),
    email VARCHAR(254),
    phone VARCHAR(30),
    tax_identifier VARCHAR(40),
    billing_address TEXT,
    shipping_address TEXT,
    payment_terms_days INTEGER NOT NULL DEFAULT 0,
    currency_code CHAR(3) NOT NULL DEFAULT 'INR',
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_partner_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_partner_tenant_code UNIQUE (tenant_id, partner_code),
    CONSTRAINT fk_partner_company FOREIGN KEY (tenant_id, company_id)
        REFERENCES companies(tenant_id, id),
    CONSTRAINT chk_partner_type CHECK (partner_type IN ('CUSTOMER','VENDOR','BOTH')),
    CONSTRAINT chk_partner_payment_terms CHECK (payment_terms_days BETWEEN 0 AND 365),
    CONSTRAINT chk_partner_currency CHECK (currency_code ~ '^[A-Z]{3}$')
);
CREATE INDEX idx_partner_tenant_type_name
    ON business_partners(tenant_id, partner_type, partner_name);
CREATE INDEX idx_partner_tenant_active
    ON business_partners(tenant_id, is_active, updated_at DESC);
CREATE INDEX idx_partner_tenant_company
    ON business_partners(tenant_id, company_id);

ALTER TABLE business_partners ENABLE ROW LEVEL SECURITY;
ALTER TABLE business_partners FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON business_partners
USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

INSERT INTO role_permissions(tenant_id, role_id, permission_id)
SELECT r.tenant_id, r.id, p.id
FROM roles r CROSS JOIN permissions p
WHERE r.name = 'TENANT_ADMIN'
  AND p.code IN ('partner:read','partner:manage')
ON CONFLICT (role_id, permission_id) DO NOTHING;
