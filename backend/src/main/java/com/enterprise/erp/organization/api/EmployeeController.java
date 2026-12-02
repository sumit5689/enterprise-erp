package com.enterprise.erp.organization.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/employees")
public class EmployeeController {
    private static final Set<String> STATUSES = Set.of("ACTIVE", "INACTIVE", "ON_LEAVE", "TERMINATED");
    private static final Set<String> TYPES = Set.of("FULL_TIME", "PART_TIME", "CONTRACT", "INTERN", "CONSULTANT");
    private final JdbcTemplate jdbc;

    public EmployeeController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping
    @PreAuthorize("hasAuthority('employee:read')")
    public EmployeePage list(HttpServletRequest request,
                             @RequestParam(defaultValue = "0") int page,
                             @RequestParam(defaultValue = "20") int size,
                             @RequestParam(required = false) String search,
                             @RequestParam(required = false) String status,
                             @RequestParam(required = false) UUID companyId,
                             @RequestParam(required = false) UUID branchId,
                             @RequestParam(required = false) String department) {
        UUID tenantId = tenantId(request);
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        StringBuilder where = new StringBuilder(" WHERE e.tenant_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        if (search != null && !search.isBlank()) {
            where.append(" AND (e.employee_code ILIKE ? OR e.first_name ILIKE ? OR COALESCE(e.last_name, '') ILIKE ? OR COALESCE(e.work_email, '') ILIKE ?)");
            String term = "%" + search.trim() + "%";
            args.add(term); args.add(term); args.add(term); args.add(term);
        }
        String normalizedStatus = normalizeOptional(status);
        if (normalizedStatus != null) {
            requireChoice(normalizedStatus, STATUSES, "Unsupported employee status");
            where.append(" AND e.employment_status = ?");
            args.add(normalizedStatus);
        }
        if (companyId != null) { where.append(" AND e.company_id = ?"); args.add(companyId); }
        if (branchId != null) { where.append(" AND e.branch_id = ?"); args.add(branchId); }
        String normalizedDepartment = normalizeOptional(department);
        if (normalizedDepartment != null) {
            where.append(" AND lower(e.department) = lower(?)");
            args.add(normalizedDepartment);
        }
        Long total = jdbc.queryForObject("SELECT count(*) FROM employees e" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(safeSize);
        pageArgs.add((long) safePage * safeSize);
        List<EmployeeView> items = jdbc.query(selectSql() + where
                + " ORDER BY e.created_at DESC, e.employee_code LIMIT ? OFFSET ?",
                this::mapEmployee, pageArgs.toArray());
        return new EmployeePage(items, total == null ? 0 : total, safePage, safeSize);
    }

    @GetMapping("/{employeeId}")
    @PreAuthorize("hasAuthority('employee:read')")
    public EmployeeView get(HttpServletRequest request, @PathVariable UUID employeeId) {
        return findOne(tenantId(request), employeeId);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('employee:manage')")
    @Transactional
    public EmployeeView create(HttpServletRequest request, @Valid @RequestBody EmployeeRequest body) {
        UUID tenantId = tenantId(request);
        validateReferences(tenantId, body.companyId(), body.branchId(), body.membershipId(), body.managerId(), null);
        String type = normalizeChoice(body.employmentType() == null ? "FULL_TIME" : body.employmentType(),
                TYPES, "Unsupported employment type");
        String status = normalizeChoice(body.status() == null ? "ACTIVE" : body.status(),
                STATUSES, "Unsupported employee status");
        try {
            UUID id = jdbc.queryForObject("""
                    INSERT INTO employees(tenant_id, employee_code, first_name, last_name, work_email,
                        phone, department, designation, employment_type, employment_status, hire_date,
                        company_id, branch_id, membership_id, manager_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                    """, UUID.class, tenantId, body.employeeCode().trim().toUpperCase(),
                    body.firstName().trim(), clean(body.lastName()), clean(body.workEmail()),
                    clean(body.phone()), clean(body.department()), clean(body.designation()), type, status,
                    body.hireDate(), body.companyId(), body.branchId(), body.membershipId(), body.managerId());
            return findOne(tenantId, id);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Employee code or work email already exists in this tenant");
        }
    }

    @PatchMapping("/{employeeId}")
    @PreAuthorize("hasAuthority('employee:manage')")
    @Transactional
    public EmployeeView update(HttpServletRequest request, @PathVariable UUID employeeId,
                               @Valid @RequestBody EmployeeRequest body) {
        UUID tenantId = tenantId(request);
        findOne(tenantId, employeeId);
        validateReferences(tenantId, body.companyId(), body.branchId(), body.membershipId(), body.managerId(), employeeId);
        String type = normalizeChoice(body.employmentType() == null ? "FULL_TIME" : body.employmentType(),
                TYPES, "Unsupported employment type");
        String status = normalizeChoice(body.status() == null ? "ACTIVE" : body.status(),
                STATUSES, "Unsupported employee status");
        try {
            jdbc.update("""
                    UPDATE employees SET employee_code = ?, first_name = ?, last_name = ?, work_email = ?,
                        phone = ?, department = ?, designation = ?, employment_type = ?, employment_status = ?,
                        hire_date = ?, company_id = ?, branch_id = ?, membership_id = ?, manager_id = ?,
                        updated_at = NOW()
                    WHERE tenant_id = ? AND id = ?
                    """, body.employeeCode().trim().toUpperCase(), body.firstName().trim(),
                    clean(body.lastName()), clean(body.workEmail()), clean(body.phone()),
                    clean(body.department()), clean(body.designation()), type, status, body.hireDate(),
                    body.companyId(), body.branchId(), body.membershipId(), body.managerId(), tenantId, employeeId);
            return findOne(tenantId, employeeId);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Employee code or work email already exists in this tenant");
        }
    }

    @PatchMapping("/{employeeId}/status")
    @PreAuthorize("hasAuthority('employee:manage')")
    @Transactional
    public EmployeeView updateStatus(HttpServletRequest request, @PathVariable UUID employeeId,
                                     @Valid @RequestBody StatusRequest body) {
        UUID tenantId = tenantId(request);
        String status = normalizeChoice(body.status(), STATUSES, "Unsupported employee status");
        int changed = jdbc.update("""
                UPDATE employees SET employment_status = ?, updated_at = NOW()
                WHERE tenant_id = ? AND id = ?
                """, status, tenantId, employeeId);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee not found");
        return findOne(tenantId, employeeId);
    }

    @DeleteMapping("/{employeeId}")
    @PreAuthorize("hasAuthority('employee:delete')")
    @Transactional
    public void delete(HttpServletRequest request, @PathVariable UUID employeeId) {
        int changed = jdbc.update("DELETE FROM employees WHERE tenant_id = ? AND id = ?",
                tenantId(request), employeeId);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee not found");
    }

    private void validateReferences(UUID tenantId, UUID companyId, UUID branchId,
                                    UUID membershipId, UUID managerId, UUID currentEmployeeId) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM companies WHERE tenant_id = ? AND id = ?",
                Integer.class, tenantId, companyId);
        if (count == null || count != 1)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Company does not belong to this tenant");
        if (branchId != null) {
            count = jdbc.queryForObject("""
                    SELECT count(*) FROM branches WHERE tenant_id = ? AND company_id = ? AND id = ?
                    """, Integer.class, tenantId, companyId, branchId);
            if (count == null || count != 1)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Branch must belong to the selected company and tenant");
        }
        if (membershipId != null) {
            count = jdbc.queryForObject("SELECT count(*) FROM tenant_memberships WHERE tenant_id = ? AND id = ?",
                    Integer.class, tenantId, membershipId);
            if (count == null || count != 1)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Linked user membership does not belong to this tenant");
        }
        if (managerId != null) {
            if (managerId.equals(currentEmployeeId))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "An employee cannot manage themselves");
            count = jdbc.queryForObject("SELECT count(*) FROM employees WHERE tenant_id = ? AND id = ?",
                    Integer.class, tenantId, managerId);
            if (count == null || count != 1)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Manager does not belong to this tenant");
        }
    }

    private EmployeeView findOne(UUID tenantId, UUID employeeId) {
        List<EmployeeView> rows = jdbc.query(selectSql() + " WHERE e.tenant_id = ? AND e.id = ?",
                this::mapEmployee, tenantId, employeeId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee not found");
        return rows.get(0);
    }

    private String selectSql() {
        return """
                SELECT e.id, e.employee_code, e.first_name, e.last_name, e.work_email, e.phone,
                       e.department, e.designation, e.employment_type, e.employment_status,
                       e.hire_date, e.company_id, c.name AS company_name, e.branch_id,
                       b.name AS branch_name, e.membership_id, e.manager_id, e.created_at, e.updated_at
                FROM employees e
                JOIN companies c ON c.tenant_id = e.tenant_id AND c.id = e.company_id
                LEFT JOIN branches b ON b.tenant_id = e.tenant_id AND b.id = e.branch_id
                """;
    }

    private EmployeeView mapEmployee(ResultSet rs, int row) throws SQLException {
        Date hireDate = rs.getDate("hire_date");
        return new EmployeeView(rs.getObject("id", UUID.class), rs.getString("employee_code"),
                rs.getString("first_name"), rs.getString("last_name"), rs.getString("work_email"),
                rs.getString("phone"), rs.getString("department"), rs.getString("designation"),
                rs.getString("employment_type"), rs.getString("employment_status"),
                hireDate == null ? null : hireDate.toLocalDate(), rs.getObject("company_id", UUID.class),
                rs.getString("company_name"), rs.getObject("branch_id", UUID.class), rs.getString("branch_name"),
                rs.getObject("membership_id", UUID.class), rs.getObject("manager_id", UUID.class),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    }

    private static UUID tenantId(HttpServletRequest request) {
        try { return UUID.fromString(String.valueOf(request.getAttribute("tenantId"))); }
        catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Tenant context is missing");
        }
    }
    private static String clean(String value) { return value == null || value.isBlank() ? null : value.trim(); }
    private static String normalizeOptional(String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase();
    }
    private static String normalizeChoice(String value, Set<String> allowed, String message) {
        String normalized = normalizeOptional(value);
        requireChoice(normalized, allowed, message);
        return normalized;
    }
    private static void requireChoice(String value, Set<String> allowed, String message) {
        if (value == null || !allowed.contains(value))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    public record EmployeeRequest(
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9._/-]{1,59}$") String employeeCode,
            @NotBlank String firstName, String lastName, String workEmail, String phone,
            String department, String designation, String employmentType, String status,
            LocalDate hireDate, @NotNull UUID companyId, UUID branchId, UUID membershipId, UUID managerId) {}
    public record StatusRequest(@NotBlank String status) {}
    public record EmployeeView(UUID id, String employeeCode, String firstName, String lastName,
                               String workEmail, String phone, String department, String designation,
                               String employmentType, String status, LocalDate hireDate,
                               UUID companyId, String companyName, UUID branchId, String branchName,
                               UUID membershipId, UUID managerId, Instant createdAt, Instant updatedAt) {}
    public record EmployeePage(List<EmployeeView> items, long total, int page, int size) {}
}
