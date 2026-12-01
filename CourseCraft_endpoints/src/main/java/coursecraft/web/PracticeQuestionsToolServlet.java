package coursecraft.web;

import coursecraft.service.ToolException;
import coursecraft.service.ToolService;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

/** Tool: generate_practice_questions.  GET /api/tools/generate_practice_questions?course_id=1&count=5 */
@WebServlet("/api/tools/generate_practice_questions")
public class PracticeQuestionsToolServlet extends BaseApiServlet {

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Integer userId = requireUser(req, resp);
        if (userId == null) {
            return;
        }
        Integer courseId = positiveInt(req.getParameter("course_id"));
        Integer count = req.getParameter("count") == null ? Integer.valueOf(5) : positiveInt(req.getParameter("count"));
        if (courseId == null || count == null) {
            send(resp, 400, error("course_id and count must be positive integers"));
            return;
        }
        try {
            send(resp, 200, ToolService.generatePracticeQuestions(userId, courseId, count));
        } catch (ToolException e) {
            send(resp, e.getStatus(), error(e.getMessage()));
        }
    }
}
