package coursecraft.web;

import coursecraft.service.CanvasService;
import coursecraft.service.ToolException;
import coursecraft.service.ToolService;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

/** POST /api/canvas/import with course_id, canvas_url, token: pulls Canvas items into the student's course. */
@WebServlet("/api/canvas/import")
public class CanvasImportServlet extends BaseApiServlet {

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Integer userId = requireUser(req, resp);
        if (userId == null) {
            return;
        }
        Integer courseId = positiveInt(req.getParameter("course_id"));
        if (courseId == null) {
            send(resp, 400, error("course_id must be a positive integer"));
            return;
        }
        try {
            send(resp, 200, CanvasService.importCourse(userId, courseId, req.getParameter("canvas_url"), req.getParameter("token")));
        } catch (ToolException e) {
            send(resp, e.getStatus(), error(e.getMessage()));
        }
    }
}
