package com.enterprise.erp.shared.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Establishes the verified JWT tenant on the current database transaction.
 * PostgreSQL RLS policies read this transaction-local setting; clients cannot
 * override it with request headers or query parameters.
 */
public class TenantRlsContextFilter extends OncePerRequestFilter {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public TenantRlsContextFilter(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        Object rawTenantId = request.getAttribute("tenantId");
        if (rawTenantId == null) {
            chain.doFilter(request, response);
            return;
        }

        final String tenantId;
        try {
            tenantId = UUID.fromString(String.valueOf(rawTenantId)).toString();
        } catch (IllegalArgumentException ex) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid tenant claim");
            return;
        }

        try {
            transactions.execute(status -> {
                jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenantId);
                try {
                    chain.doFilter(request, response);
                } catch (IOException | ServletException ex) {
                    throw new FilterChainFailure(ex);
                }
                return null;
            });
        } catch (FilterChainFailure ex) {
            if (ex.getCause() instanceof IOException io) throw io;
            if (ex.getCause() instanceof ServletException servlet) throw servlet;
            throw ex;
        }
    }

    private static final class FilterChainFailure extends RuntimeException {
        private FilterChainFailure(Exception cause) {
            super(cause);
        }
    }
}
