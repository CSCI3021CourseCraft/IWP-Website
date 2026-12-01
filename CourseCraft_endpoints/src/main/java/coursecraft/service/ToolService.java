package coursecraft.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import coursecraft.util.DbUtil;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import coursecraft.llm.GroqClient;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * The agent's tools. The REST servlets AND the AgentServlet both call these methods,
 * so the agent can never do more than a logged in student can do.
 * Every method takes the userId from the SESSION, never from the model or the request.
 */
public class ToolService {

    private static final Set<String> ITEM_TYPES =
            new HashSet<>(Arrays.asList("assignment", "module", "quiz", "file"));
    private static final int MAX_PLAN_LENGTH = 5000;
    private static final double WEAK_PERCENT = 70.0;
    private static final int MAX_LOG_LENGTH = 20000;

    // ---------- helpers ----------
    private static JsonObject ok() {
        JsonObject o = new JsonObject();
        o.addProperty("success", true);
        return o;
    }

    private static ToolException dbError(SQLException e) {
        e.printStackTrace();// details go to the server log only
        return new ToolException(500, "Database error");
    }

    /** Throws 403 unless the course exists and belongs to this user. */
    private static void requireOwnedCourse(Connection conn, int userId, int courseId)
            throws SQLException, ToolException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM courses WHERE id = ? AND user_id = ?")) {
            ps.setInt(1, courseId);
            ps.setInt(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new ToolException(403, "Course not found or not yours");
                }
            }
        }
    }

    public static void assertOwnsCourse(int userId, int courseId) throws ToolException {
        Connection conn = null;
        try {
            conn = DbUtil.getConnection();
            requireOwnedCourse(conn, userId, courseId);
        } catch (SQLException e) {
            throw dbError(e);
        } finally {
            DbUtil.close(conn);
        }
    }

    // ---------- tool 1: read ----------
    public static JsonObject getCourseNotes(int userId, int courseId) throws ToolException {
        Connection conn = null;
        PreparedStatement ps = null;
        ResultSet rs = null;
        try {
            conn = DbUtil.getConnection();
            requireOwnedCourse(conn, userId, courseId);
            ps = conn.prepareStatement(
                    "SELECT id, title, body, updated_at FROM notes WHERE course_id = ? ORDER BY updated_at DESC");
            ps.setInt(1, courseId);
            rs = ps.executeQuery();
            JsonArray notes = new JsonArray();
            while (rs.next()) {
                JsonObject n = new JsonObject();
                n.addProperty("id", rs.getInt("id"));
                n.addProperty("title", rs.getString("title"));
                n.addProperty("body", rs.getString("body"));
                n.addProperty("updated_at", rs.getString("updated_at"));
                notes.add(n);
            }
            JsonObject out = ok();
            out.addProperty("course_id", courseId);
            out.add("notes", notes);
            return out;
        } catch (SQLException e) {
            throw dbError(e);
        } finally {
            DbUtil.close(rs, ps, conn);
        }
    }

    // ---------- tool 2: read ----------
    public static JsonObject getCourseMaterials(int userId, int courseId, String type) throws ToolException {
        boolean filter = type != null && !type.isEmpty();
        if (filter && !ITEM_TYPES.contains(type)) {
            throw new ToolException(400, "type must be one of: assignment, module, quiz, file");
        }
        Connection conn = null;
        PreparedStatement ps = null;
        ResultSet rs = null;
        try {
            conn = DbUtil.getConnection();
            requireOwnedCourse(conn, userId, courseId);
            String sql = "SELECT id, type, title, due_date, body FROM canvas_items WHERE course_id = ?"
                    + (filter ? " AND type = ?" : "")
                    + " ORDER BY due_date IS NULL, due_date";
            ps = conn.prepareStatement(sql);
            ps.setInt(1, courseId);
            if (filter) {
                ps.setString(2, type);
            }
            rs = ps.executeQuery();
            JsonArray items = new JsonArray();
            while (rs.next()) {
                JsonObject it = new JsonObject();
                it.addProperty("id", rs.getInt("id"));
                it.addProperty("type", rs.getString("type"));
                it.addProperty("title", rs.getString("title"));
                it.addProperty("due_date", rs.getString("due_date"));
                it.addProperty("body", rs.getString("body"));
                items.add(it);
            }
            JsonObject out = ok();
            out.addProperty("course_id", courseId);
            out.add("items", items);
            return out;
        } catch (SQLException e) {
            throw dbError(e);
        } finally {
            DbUtil.close(rs, ps, conn);
        }
    }

    // ---------- tool 3: read ----------
    /** Quiz scores per topic (from the student's quizzes), each flagged weak if under 70%. */
    public static JsonObject getQuizResults(int userId, int courseId) throws ToolException {
        Connection conn = null;
        PreparedStatement ps = null;
        ResultSet rs = null;
        try {
            conn = DbUtil.getConnection();
            requireOwnedCourse(conn, userId, courseId);
            ps = conn.prepareStatement(
                    "SELECT ci.title AS quiz_title, ci.due_date, q.topic, q.score, q.max_score "
                    + "FROM quiz_results q JOIN canvas_items ci ON q.item_id = ci.id "
                    + "WHERE ci.course_id = ? ORDER BY ci.due_date, q.topic");
            ps.setInt(1, courseId);
            rs = ps.executeQuery();
            JsonArray results = new JsonArray();
            while (rs.next()) {
                double score = rs.getDouble("score");
                double max = rs.getDouble("max_score");
                double pct = max > 0 ? Math.round(1000.0 * score / max) / 10.0 : 0;
                JsonObject r = new JsonObject();
                r.addProperty("quiz", rs.getString("quiz_title"));
                r.addProperty("topic", rs.getString("topic"));
                r.addProperty("score", score);
                r.addProperty("max_score", max);
                r.addProperty("percent", pct);
                r.addProperty("weak", pct < WEAK_PERCENT);
                results.add(r);
            }
            JsonObject out = ok();
            out.addProperty("course_id", courseId);
            out.add("results", results);
            return out;
        } catch (SQLException e) {
            throw dbError(e);
        } finally {
            DbUtil.close(rs, ps, conn);
        }
    }

    // ---------- tool 4: WRITE (changes application state) ----------
    public static JsonObject saveStudyPlan(int userId, int courseId, String planText) throws ToolException {
        if (planText == null || planText.trim().isEmpty()) {
            throw new ToolException(400, "plan_text is required");
        }
        if (planText.length() > MAX_PLAN_LENGTH) {
            throw new ToolException(400, "plan_text is too long (max " + MAX_PLAN_LENGTH + " characters)");
        }
        Connection conn = null;
        PreparedStatement ps = null;
        ResultSet keys = null;
        try {
            conn = DbUtil.getConnection();
            requireOwnedCourse(conn, userId, courseId);
            ps = conn.prepareStatement(
                    "INSERT INTO study_plans (course_id, plan_text) VALUES (?, ?)",
                    new String[] {"id"});
            ps.setInt(1, courseId);
            ps.setString(2, planText.trim());
            ps.executeUpdate();
            keys = ps.getGeneratedKeys();
            JsonObject out = ok();
            out.addProperty("course_id", courseId);
            if (keys.next()) {
                out.addProperty("plan_id", keys.getInt(1));
            }
            return out;
        } catch (SQLException e) {
            throw dbError(e);
        } finally {
            DbUtil.close(keys, ps, conn);
        }
    }

    // ---------- courses list (for the page) ----------
    public static JsonObject listCourses(int userId) throws ToolException {
        Connection conn = null;
        PreparedStatement ps = null;
        ResultSet rs = null;
        try {
            conn = DbUtil.getConnection();
            ps = conn.prepareStatement("SELECT id, name FROM courses WHERE user_id = ? ORDER BY name");
            ps.setInt(1, userId);
            rs = ps.executeQuery();
            JsonArray arr = new JsonArray();
            while (rs.next()) {
                JsonObject c = new JsonObject();
                c.addProperty("id", rs.getInt("id"));
                c.addProperty("name", rs.getString("name"));
                arr.add(c);
            }
            JsonObject out = ok();
            out.add("courses", arr);
            return out;
        } catch (SQLException e) {
            throw dbError(e);
        } finally {
            DbUtil.close(rs, ps, conn);
        }
    }

    // ---------- tool 5: read + LLM (generate_practice_questions) ----------
    public static JsonObject generatePracticeQuestions(int userId, int courseId, int count) throws ToolException {
        count = Math.max(1, Math.min(10, count));
        StringBuilder ctx = new StringBuilder();
        for (JsonElement e : getCourseNotes(userId, courseId).getAsJsonArray("notes")) {
            JsonObject n = e.getAsJsonObject();
            ctx.append("NOTE ").append(n.get("title").getAsString()).append(": ")
               .append(n.get("body").getAsString()).append("\n");
        }
        for (JsonElement e : getQuizResults(userId, courseId).getAsJsonArray("results")) {
            JsonObject r = e.getAsJsonObject();
            if (r.has("weak") && r.get("weak").getAsBoolean()) {
                ctx.append("WEAK TOPIC: ").append(r.get("topic").getAsString()).append("\n");
            }
        }
        if (ctx.length() == 0) {
            throw new ToolException(400, "No notes or weak topics to build questions from");
        }
        String material = ctx.length() > 6000 ? ctx.substring(0, 6000) : ctx.toString();
        JsonArray msgs = new JsonArray();
        msgs.add(msg("system", "You write study questions. Use only the material given. Reply with a numbered list of "
                + count + " practice questions and no answers."));
        msgs.add(msg("user", material));
        try {
            JsonObject reply = GroqClient.chat(msgs, new JsonArray());
            JsonObject out = ok();
            out.addProperty("course_id", courseId);
            out.addProperty("questions", reply.get("content").getAsString());
            return out;
        } catch (IOException e) {
            throw new ToolException(502, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException(500, "Interrupted");
        } catch (RuntimeException e) {
            throw new ToolException(502, "The LLM returned no questions");
        }
    }

    private static JsonObject msg(String role, String content) {
        JsonObject m = new JsonObject();
        m.addProperty("role", role);
        m.addProperty("content", content);
        return m;
    }

    // ---------- notes: create / update / delete (REST page only; delete is NOT an agent tool) ----------
    private static String clean(String s, String field, int max) throws ToolException {
        if (s == null || s.trim().isEmpty()) {
            throw new ToolException(400, field + " is required");
        }
        if (s.trim().length() > max) {
            throw new ToolException(400, field + " is too long (max " + max + " characters)");
        }
        return s.trim();
    }

    public static JsonObject createNote(int userId, int courseId, String title, String body) throws ToolException {
        title = clean(title, "title", 200);
        body = clean(body, "body", 20000);
        Connection conn = null;
        PreparedStatement ps = null;
        ResultSet keys = null;
        try {
            conn = DbUtil.getConnection();
            requireOwnedCourse(conn, userId, courseId);
            ps = conn.prepareStatement("INSERT INTO notes (course_id, title, body) VALUES (?, ?, ?)", new String[] {"id"});
            ps.setInt(1, courseId);
            ps.setString(2, title);
            ps.setString(3, body);
            ps.executeUpdate();
            keys = ps.getGeneratedKeys();
            JsonObject out = ok();
            if (keys.next()) {
                out.addProperty("note_id", keys.getInt(1));
            }
            return out;
        } catch (SQLException e) {
            throw dbError(e);
        } finally {
            DbUtil.close(keys, ps, conn);
        }
    }

    /** Update or delete one note; the join on courses.user_id makes it impossible to touch another student's note. */
    private static JsonObject changeNote(String sql, int userId, int noteId, String title, String body) throws ToolException {
        Connection conn = null;
        PreparedStatement ps = null;
        try {
            conn = DbUtil.getConnection();
            ps = conn.prepareStatement(sql);
            int i = 1;
            if (title != null) {
                ps.setString(i++, title);
                ps.setString(i++, body);
            }
            ps.setInt(i++, noteId);
            ps.setInt(i, userId);
            if (ps.executeUpdate() == 0) {
                throw new ToolException(403, "Note not found or not yours");
            }
            return ok();
        } catch (SQLException e) {
            throw dbError(e);
        } finally {
            DbUtil.close(ps, conn);
        }
    }

    public static JsonObject updateNote(int userId, int noteId, String title, String body) throws ToolException {
        return changeNote("UPDATE notes SET title = ?, body = ? WHERE id = ? "
                + "AND course_id IN (SELECT id FROM courses WHERE user_id = ?)",
                userId, noteId, clean(title, "title", 200), clean(body, "body", 20000));
    }

    public static JsonObject deleteNote(int userId, int noteId) throws ToolException {
        return changeNote("DELETE FROM notes WHERE id = ? AND course_id IN (SELECT id FROM courses WHERE user_id = ?)",
                userId, noteId, null, null);
    }

    // ---------- courses: add ----------
    public static JsonObject createCourse(int userId, String name, String canvasCourseId) throws ToolException {
        name = clean(name, "name", 200);
        if (canvasCourseId != null && !canvasCourseId.trim().isEmpty() && !canvasCourseId.trim().matches("\\d{1,20}")) {
            throw new ToolException(400, "canvas_course_id must be digits");
        }
        Connection conn = null;
        PreparedStatement ps = null;
        ResultSet keys = null;
        try {
            conn = DbUtil.getConnection();
            ps = conn.prepareStatement("INSERT INTO courses (user_id, canvas_course_id, name) VALUES (?, ?, ?)",
                    new String[] {"id"});
            ps.setInt(1, userId);
            ps.setString(2, canvasCourseId == null || canvasCourseId.trim().isEmpty() ? null : canvasCourseId.trim());
            ps.setString(3, name);
            ps.executeUpdate();
            keys = ps.getGeneratedKeys();
            JsonObject out = ok();
            if (keys.next()) {
                out.addProperty("course_id", keys.getInt(1));
            }
            return out;
        } catch (SQLException e) {
            throw dbError(e);
        } finally {
            DbUtil.close(keys, ps, conn);
        }
    }

    // ---------- the agent's dispatcher ----------
    public static boolean isKnownTool(String name) {
        return "get_course_notes".equals(name) || "get_course_materials".equals(name)
                || "get_quiz_results".equals(name) || "save_study_plan".equals(name)
                || "generate_practice_questions".equals(name);
    }

    /** Runs a tool the model asked for. Only whitelisted tools; userId always comes from the session. */
    public static JsonObject executeTool(int userId, String tool, JsonObject input) throws ToolException {
        if (!isKnownTool(tool)) {
            throw new ToolException(400, "Unknown tool: " + tool);
        }
        switch (tool) {
            case "get_course_notes":
                return getCourseNotes(userId, intArg(input, "course_id"));
            case "get_course_materials":
                return getCourseMaterials(userId, intArg(input, "course_id"), strArg(input, "type", false));
            case "get_quiz_results":
                return getQuizResults(userId, intArg(input, "course_id"));
            case "generate_practice_questions":
                return generatePracticeQuestions(userId, intArg(input, "course_id"),
                        input.has("count") && !input.get("count").isJsonNull() ? intArg(input, "count") : 5);
            default:
                return saveStudyPlan(userId, intArg(input, "course_id"), strArg(input, "plan_text", true));
        }
    }

    private static int intArg(JsonObject input, String name) throws ToolException {
        JsonElement e = input.get(name);
        if (e == null || e.isJsonNull()) {
            throw new ToolException(400, name + " is required");
        }
        int v;
        try {
            v = e.getAsInt();
        } catch (RuntimeException ex) {
            throw new ToolException(400, name + " must be a positive integer");
        }
        if (v <= 0) {
            throw new ToolException(400, name + " must be a positive integer");
        }
        return v;
    }

    private static String strArg(JsonObject input, String name, boolean required) throws ToolException {
        JsonElement e = input.get(name);
        if (e == null || e.isJsonNull()) {
            if (required) {
                throw new ToolException(400, name + " is required");
            }
            return null;
        }
        try {
            return e.getAsString();
        } catch (RuntimeException ex) {
            throw new ToolException(400, name + " must be text");
        }
    }

    // ---------- agent log: one row per tool call the agent makes ----------
    /** Never throws: a logging problem must not break the request. */
    public static void logCall(int userId, String toolName, String input, String output, boolean success) {
        Connection conn = null;
        PreparedStatement ps = null;
        try {
            conn = DbUtil.getConnection();
            ps = conn.prepareStatement(
                    "INSERT INTO agent_log (user_id, tool_name, input, output, success) VALUES (?, ?, ?, ?, ?)");
            ps.setInt(1, userId);
            ps.setString(2, toolName == null ? "(none)" : toolName);
            ps.setString(3, input == null ? "{}" : input);
            ps.setString(4, output == null || output.length() <= MAX_LOG_LENGTH
                    ? output : output.substring(0, MAX_LOG_LENGTH));
            ps.setBoolean(5, success);
            ps.executeUpdate();
        } catch (SQLException e) {
            e.printStackTrace();
        } finally {
            DbUtil.close(ps, conn);
        }
    }
}
