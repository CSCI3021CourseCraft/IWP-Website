package coursecraft.web;

import coursecraft.service.ToolException;
import coursecraft.service.ToolService;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * Notes CRUD for the page. POST /api/notes with action=create|update|delete.
 * Deleting is irreversible, so it needs confirm=true (the page asks the student first).
 * Delete is deliberately NOT an agent tool: the agent cannot remove data.
 */
@WebServlet("/api/notes")
public class NotesServlet extends BaseApiServlet {

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Integer userId = requireUser(req, resp);
        if (userId == null) {
            return;
        }
        String action = req.getParameter("action");
        try {
            if ("create".equals(action)) {
                Integer courseId = positiveInt(req.getParameter("course_id"));
                if (courseId == null) {
                    send(resp, 400, error("course_id must be a positive integer"));
                    return;
                }
                send(resp, 200, ToolService.createNote(userId, courseId, req.getParameter("title"), req.getParameter("body")));
                return;
            }
            Integer noteId = positiveInt(req.getParameter("note_id"));
            if (noteId == null) {
                send(resp, 400, error("note_id must be a positive integer"));
            } else if ("update".equals(action)) {
                send(resp, 200, ToolService.updateNote(userId, noteId, req.getParameter("title"), req.getParameter("body")));
            } else if ("delete".equals(action)) {
                if (!"true".equals(req.getParameter("confirm"))) {
                    send(resp, 400, error("Deleting needs confirm=true"));
                    return;
                }
                send(resp, 200, ToolService.deleteNote(userId, noteId));
            } else {
                send(resp, 400, error("action must be create, update or delete"));
            }
        } catch (ToolException e) {
            send(resp, e.getStatus(), error(e.getMessage()));
        }
    }
}
