package coursecraft.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import coursecraft.util.DbUtil;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;

/**
 * Imports a course's assignments, quizzes and modules from the Canvas REST API into canvas_items.
 * The student's Canvas token is used for this one request and never stored or logged.
 */
public final class CanvasService {

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private CanvasService() {
    }

    public static JsonObject importCourse(int userId, int courseId, String canvasUrl, String token) throws ToolException {
        // shortcut: only https://<school>.instructure.com is accepted, which also blocks server-side request forgery; widen for self-hosted Canvas
        if (canvasUrl == null || !canvasUrl.trim().matches("https://[a-zA-Z0-9-]+(\\.[a-zA-Z0-9-]+)*\\.instructure\\.com/?")) {
            throw new ToolException(400, "canvas_url must look like https://school.instructure.com");
        }
        if (token == null || token.trim().isEmpty() || token.length() > 300) {
            throw new ToolException(400, "token is required");
        }
        String base = canvasUrl.trim().replaceAll("/$", "");
        Connection conn = null;
        try {
            conn = DbUtil.getConnection();
            String canvasId = null;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT canvas_course_id FROM courses WHERE id = ? AND user_id = ?")) {
                ps.setInt(1, courseId);
                ps.setInt(2, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new ToolException(403, "Course not found or not yours");
                    }
                    canvasId = rs.getString(1);
                }
            }
            if (canvasId == null) {
                throw new ToolException(400, "This course has no Canvas course id. Add it when creating the course.");
            }
            int added = 0;
            added += load(conn, courseId, token.trim(), base + "/api/v1/courses/" + canvasId + "/assignments?per_page=50", "assignment", "name");
            added += load(conn, courseId, token.trim(), base + "/api/v1/courses/" + canvasId + "/quizzes?per_page=50", "quiz", "title");
            added += load(conn, courseId, token.trim(), base + "/api/v1/courses/" + canvasId + "/modules?per_page=50", "module", "name");
            JsonObject out = new JsonObject();
            out.addProperty("success", true);
            out.addProperty("imported", added);
            return out;
        } catch (SQLException e) {
            e.printStackTrace();
            throw new ToolException(500, "Database error");
        } finally {
            DbUtil.close(conn);
        }
    }

    private static int load(Connection conn, int courseId, String token, String url, String type, String titleKey)
            throws SQLException, ToolException {
        JsonArray items;
        try {
            HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
                    .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 401) {
                throw new ToolException(401, "Canvas rejected the token");
            }
            if (r.statusCode() == 404) {
                // Canvas answers 404 for a wrong course id, and also when a course hides its Quizzes or Modules tab
                if (type.equals("assignment")) {
                    throw new ToolException(404, "Canvas does not know that course id for this token. Check the id in the course URL and that you are enrolled.");
                }
                return 0;
            }
            if (r.statusCode() != 200) {
                throw new ToolException(502, "Canvas returned HTTP " + r.statusCode());
            }
            items = JsonParser.parseString(r.body()).getAsJsonArray();
        } catch (IOException | RuntimeException e) {
            if (e instanceof ToolException) {
                throw (ToolException) e;
            }
            throw new ToolException(502, "Could not read from Canvas");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException(500, "Interrupted");
        }
        int added = 0;
        for (JsonElement el : items) {
            JsonObject o = el.getAsJsonObject();
            String title = str(o, titleKey);
            if (title == null) {
                continue;
            }
            title = title.length() > 200 ? title.substring(0, 200) : title;
            try (PreparedStatement ps = conn.prepareStatement(     // skip what is already imported
                    "INSERT INTO canvas_items (course_id, type, title, due_date, body) "
                    + "SELECT ?, ?, ?, ?, ? WHERE NOT EXISTS "
                    + "(SELECT 1 FROM canvas_items WHERE course_id = ? AND type = ? AND title = ?)")) {
                String due = str(o, "due_at");
                String body = str(o, "description");
                ps.setInt(1, courseId);
                ps.setString(2, type);
                ps.setString(3, title);
                ps.setDate(4, due == null || due.length() < 10 ? null : Date.valueOf(due.substring(0, 10)));
                ps.setString(5, body == null || body.length() <= 2000 ? body : body.substring(0, 2000));
                ps.setInt(6, courseId);
                ps.setString(7, type);
                ps.setString(8, title);
                added += ps.executeUpdate();
            }
        }
        return added;
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? null : e.getAsString();
    }
}
