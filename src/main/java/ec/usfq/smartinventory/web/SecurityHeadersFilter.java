package ec.usfq.smartinventory.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Cabeceras de seguridad para una API JSON (hallazgos DAST Z-02..Z-04, docs/security-findings.md).
 * Se aplican antes que autenticacion y rate limit para que tambien viajen en 401/403/429.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class SecurityHeadersFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse resp, FilterChain chain)
            throws ServletException, IOException {
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("Cross-Origin-Resource-Policy", "same-origin");
        if (req.getRequestURI().startsWith("/api/")) {
            resp.setHeader("Cache-Control", "no-store");   // stock y reservas: datos que no deben quedar en caches
        }
        chain.doFilter(req, resp);
    }
}
