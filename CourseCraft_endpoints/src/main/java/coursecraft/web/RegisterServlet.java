package coursecraft.web;

import coursecraft.util.DbUtil;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.regex.Pattern;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.mindrot.jbcrypt.BCrypt;

/** POST /register with email + password + confirm. Creates the user, then sends them to the login page. */
@WebServlet("/register")
public class RegisterServlet extends HttpServlet {

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        String email = request.getParameter("email");
        String password = request.getParameter("password");
        String confirm = request.getParameter("confirm");
        String ctx = request.getContextPath();

        email = email == null ? "" : email.trim().toLowerCase();
        if (email.length() > 255 || !EMAIL.matcher(email).matches()) {
            response.sendRedirect(ctx + "/register.html?error=email");
            return;
        }
        // bcrypt only uses the first 72 bytes, so cap the length
        if (password == null || password.length() < 8 || password.length() > 72) {
            response.sendRedirect(ctx + "/register.html?error=password");
            return;
        }
        if (!password.equals(confirm)) {
            response.sendRedirect(ctx + "/register.html?error=confirm");
            return;
        }

        Connection conn = null;
        PreparedStatement ps = null;
        try {
            conn = DbUtil.getConnection();
            ps = conn.prepareStatement("INSERT INTO users (email, password_hash) VALUES (?, ?)");
            ps.setString(1, email);
            ps.setString(2, BCrypt.hashpw(password, BCrypt.gensalt()));
            ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {      // unique_violation on users.email
                response.sendRedirect(ctx + "/register.html?error=exists");
                return;
            }
            e.printStackTrace();
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Database error");
            return;
        } finally {
            DbUtil.close(null, ps, conn);
        }
        response.sendRedirect(ctx + "/index.html?registered=1");
    }
}
