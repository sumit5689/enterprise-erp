-- Tenant-scoped employee directory. Employees are business profiles and do not
-- require a login account; membership_id optionally links an employee to a tenant user.
ALTER TABLE branches
    ADD CONSTRAINT uq_branch_tenant_company_id UNIQUE (tenant_id, company_id, id);

INSERT INTO permissions(code, description) VALUES
 ('employee:read', 'View employees in the tenant'),
 ('employee:manage', 'Create and update employee profiles'),
 ('employee:delete', 'Delete employee profiles')
ON CONFLICT (code) DO NOTHING;

CREATE TABLE employees (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    employee_code VARCHAR(60) NOT NULL,
    first_name VARCHAR(120) NOT NULL,
    last_name VARCHAR(120),
    work_email VARCHAR(255),
    phone VARCHAR(30),
    department VARCHAR(120),
    designation VARCHAR(120),
    employment_type VARCHAR(30) NOT NULL DEFAULT 'FULL_TIME',
    employment_status VARCHAR(30) NOT NULL DEFAULT 'ACTIVE',
    hire_date DATE,
    company_id UUID NOT NULL,
    branch_id UUID,
    membership_id UUID,
    manager_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_employee_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_employee_tenant_code UNIQUE (tenant_id, employee_code),
    CONSTRAINT fk_employee_company FOREIGN KEY (tenant_id, company_id)
        REFERENCES companies(tenant_id, id),
    CONSTRAINT fk_employee_branch_company FOREIGN KEY (tenant_id, company_id, branch_id)
        REFERENCES branches(tenant_id, company_id, id),
    CONSTRAINT fk_employee_membership FOREIGN KEY (tenant_id, membership_id)
        REFERENCES tenant_memberships(tenant_id, id),
    CONSTRAINT fk_employee_manager FOREIGN KEY (tenant_id, manager_id)
        REFERENCES employees(tenant_id, id),
    CONSTRAINT chk_employee_employment_type CHECK (
        employment_type IN ('FULL_TIME','PART_TIME','CONTRACT','INTERN','CONSULTANT')
    ),
    CONSTRAINT chk_employee_employment_status CHECK (
        employment_status IN ('ACTIVE','INACTIVE','ON_LEAVE','TERMINATED')
    ),
    CONSTRAINT chk_employee_not_self_manager CHECK (manager_id IS NULL OR manager_id <> id)
);

CREATE INDEX idx_employees_tenant_name
    ON employees(tenant_id, lower(first_name), lower(last_name));
CREATE INDEX idx_employees_tenant_company_branch
    ON employees(tenant_id, company_id, branch_id);
CREATE INDEX idx_employees_tenant_status
    ON employees(tenant_id, employment_status, created_at DESC);
CREATE INDEX idx_employees_tenant_department
    ON employees(tenant_id, department);
CREATE UNIQUE INDEX uq_employee_tenant_work_email
    ON employees(tenant_id, lower(work_email)) WHERE work_email IS NOT NULL;

ALTER TABLE employees ENABLE ROW LEVEL SECURITY;
ALTER TABLE employees FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON employees
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

-- Ensure existing tenant administrators receive the new employee permissions.
INSERT INTO role_permissions(tenant_id, role_id, permission_id)
SELECT r.tenant_id, r.id, p.id
FROM roles r
CROSS JOIN permissions p
WHERE r.name = 'TENANT_ADMIN'
  AND p.code IN ('employee:read', 'employee:manage', 'employee:delete')
ON CONFLICT (role_id, permission_id) DO NOTHING;
