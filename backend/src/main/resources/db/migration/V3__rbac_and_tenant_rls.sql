-- Tenant-scoped role-permission assignments and a starter permission catalogue.
ALTER TABLE role_permissions ADD COLUMN tenant_id UUID;
UPDATE role_permissions rp SET tenant_id = r.tenant_id FROM roles r WHERE r.id = rp.role_id;
ALTER TABLE role_permissions ALTER COLUMN tenant_id SET NOT NULL;
ALTER TABLE role_permissions DROP CONSTRAINT IF EXISTS role_permissions_role_id_fkey;
ALTER TABLE role_permissions ADD CONSTRAINT fk_role_permissions_tenant_role
    FOREIGN KEY (tenant_id, role_id) REFERENCES roles(tenant_id, id) ON DELETE CASCADE;
ALTER TABLE role_permissions ADD CONSTRAINT fk_role_permissions_permission
    FOREIGN KEY (permission_id) REFERENCES permissions(id) ON DELETE CASCADE;

INSERT INTO permissions(code, description) VALUES
 ('company:read', 'View companies'),
 ('company:manage', 'Create and update companies'),
 ('company:delete', 'Delete companies'),
 ('branch:read', 'View branches'),
 ('branch:manage', 'Create and update branches'),
 ('branch:delete', 'Delete branches'),
 ('user:manage', 'Manage tenant users and memberships'),
 ('rbac:manage', 'Manage tenant roles and permission assignments'),
 ('subscription:read', 'View tenant subscription')
ON CONFLICT (code) DO NOTHING;

-- PostgreSQL Row Level Security is the final guard against accidental cross-tenant
-- reads/writes on tenant-owned business tables. The request filter sets app.tenant_id
-- transaction-locally from the verified JWT, never from a client-supplied header.
DO $$
DECLARE table_name TEXT;
BEGIN
    FOREACH table_name IN ARRAY ARRAY['companies', 'branches', 'subscriptions']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', table_name);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', table_name);
        EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON %I', table_name);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::uuid) WITH CHECK (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::uuid)',
            table_name
        );
    END LOOP;
END $$;
