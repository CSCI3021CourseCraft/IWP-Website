package coursecraft.web;

import java.io.IOException;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.annotation.WebFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

/** Sends logged-out users to the login page for pages that need a login. The /api servlets already return 401 JSON. */
@WebFilter(urlPatterns = {"/agent.html", "/courses.html", "/notes.html"})
public class AuthFilter implements Filter {

    @Override
    public void doFilter(ServletRequest req, ServletResponse resp, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest request = (HttpServletRequest) req;
        HttpSession session = request.getSession(false);
        if (session == null || session.getAttribute("userId") == null) {
            ((HttpServletResponse) resp).sendRedirect(request.getContextPath() + "/index.html");
            return;
        }
        chain.doFilter(req, resp);
    }
}
