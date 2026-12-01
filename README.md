# IWP-Website - CourseCraft

Team: Anna Zagrai, Abimael Lozano. 

Course: CSCI 3021, Fall 2026.

Repository: https://github.com/CSCI3021CourseCraft/IWP-Website

Deployed Site: https://coursecraft-nunx.onrender.com/

Test account: `demo@coursecraft.test` / `demo1234`

CourseCraft is a study helper for students. Students keep courses and notes, import assignments and quizzes from Canvas, and ask an AI agent (Groq LLM) to review their notes, materials and quiz scores and then save a study plan.

## Stack
- Java 17 servlets (Jakarta, Tomcat 10.1), JSP-free HTML pages that call JSON endpoints with `fetch`, built with Maven into `CourseCraft.war`.
- Database and tool: Supabase (hosted PostgreSQL), JDBC with `PreparedStatement` everywhere, PostgreSQL driver 42.7.4.
- LLM: Groq (free tier), model `openai/gpt-oss-120b` by default, called through its OpenAI-compatible chat completions API.
- Hosting: Render (Docker, free tier), built from the `Dockerfile` in the repo root.
- Passwords are stored as bcrypt hashes.

## Database
- **Script:** `sql/coursecraft_postgres.sql` creates and fills every table. Paste it into the Supabase SQL Editor and run it. It can be re-run: it drops and rebuilds the tables.

| Table | Purpose | Relationships |
|---|---|---|
| users | student accounts (email, bcrypt password hash) | has many courses and log rows |
| courses | a student's courses (optional Canvas course id) | FK user_id -> users |
| canvas_items | assignments, modules, quizzes, files | FK course_id -> courses |
| quiz_results | per-topic quiz scores | FK item_id -> canvas_items |
| notes | student notes | FK course_id -> courses |
| study_plans | plans saved by the student or the agent | FK course_id -> courses |
| agent_log | one row per agent tool call: log_id, user_id, tool_name, input, output, success, created_at | FK user_id -> users |

All foreign keys use ON DELETE CASCADE. Row level security is enabled on every table so Supabase's public web API cannot read them. The servlets use JDBC.

## Setup and run
1. Create a Supabase project, open the SQL Editor and run `sql/coursecraft_postgres.sql`.
2. Set these environment variables. **The database password and the LLM key are read only from environment variables. They are never in the repository.** (Optionally they can come from `src/main/resources/config.properties`, which is in `.gitignore`; see `config.properties.example`.)

| Variable | Value |
|---|---|
| `DB_URL` | `jdbc:postgresql://<session-pooler-host>:5432/postgres?sslmode=require` (Supabase > Connect > Session pooler) |
| `DB_USER` | `postgres.<project-ref>` |
| `DB_PASSWORD` | the database password |
| `LLM_API_KEY` | the Groq API key |
| `LLM_MODEL` | `openai/gpt-oss-120b` |
| `AGENT_MAX_STEPS` | default maximum 8 |

3. **Locally:** `cd CourseCraft_endpoints`, run `mvn package`, and deploy `target/CourseCraft.war` on Tomcat 10.1 (the app is served at `/`). Open `http://localhost:8080/`. Restart Tomcat or NetBeans after changing environment variables.
4. **Render:** create a Web Service from this repo with the Docker runtime and add the same environment variables.
5. Check the connection at `/dbtest`, then log in with the test account.

## Using the site
1. **Create an account or log in.** Open the site and click "Create an account" (email and a password of 8 to 72 characters), or log in with the test account above. After login you land on the agent page. The links at the top (Courses, Notes, Agent, Log out) work on every page. Pages other than the login and registration pages send you back to the login page if you are logged out.
2. **Add a course.** Open **Courses**, type a course name, optionally add the digits from your Canvas course URL (`https://school.instructure.com/courses/12345` has the id 12345), and click **Add**. The course appears in the list.
3. **Import from Canvas (optional).** On the Courses page, pick the course in the Import form, enter your school's address (`https://school.instructure.com`) and a Canvas access token (Canvas: Account > Settings > New Access Token), then click **Import**. The course needs a Canvas course id for this to work. The page reports how many new assignments, quizzes and modules were added. The token is used for that one request and is never stored.
4. **Write notes.** Open **Notes**, choose a course, enter a title and text, and click **Add note**. Each note has **Edit** and **Delete** buttons; Delete asks for confirmation first.
5. **Ask the study agent.** Open **Agent**, choose a course, type a goal in the box, and click **Ask agent**. The page shows each tool call the agent made and its final answer. Example goal: "Prepare me for the Servlets quiz and save a study plan focused on my weak topics." Quiz scores for the weak-topic check come from the data in `sql/coursecraft_postgres.sql`, so the test account (`demo@coursecraft.test`) has the most to work with, a brand new account has no notes or scores yet.
6. **Save a plan by hand.** On the Agent page, the last form saves your own study plan text to the selected course.
7. **Log out** with the link at the top of any page.

## Pages and endpoints
Pages that need a login (`agent.html`, `courses.html`, `notes.html`) redirect to the login page through `AuthFilter`. Every `/api` endpoint returns 401 JSON if the student is not logged in, validates its input (400), checks that the course or note belongs to the student (403), and returns JSON with `success` or `error`.

| Servlet | URL | Method | Agent tool |
|---|---|---|---|
| RegisterServlet | /register | POST | |
| LoginServlet | /login | POST | creates the session |
| LogoutServlet | /logout | GET | |
| AuthFilter | /agent.html, /courses.html, /notes.html | any | redirects when logged out |
| CoursesServlet | /api/courses | GET (list), POST (create) | |
| NotesServlet | /api/notes | POST (`action` = create, update or delete; delete needs `confirm=true`) | |
| CanvasImportServlet | /api/canvas/import | POST (course_id, canvas_url, token) | |
| NotesToolServlet | /api/tools/get_course_notes | GET | get_course_notes |
| MaterialsToolServlet | /api/tools/get_course_materials | GET | get_course_materials |
| QuizResultsToolServlet | /api/tools/get_quiz_results | GET | get_quiz_results |
| PracticeQuestionsToolServlet | /api/tools/generate_practice_questions | GET | generate_practice_questions |
| SavePlanToolServlet | /api/tools/save_study_plan | POST | save_study_plan (changes data) |
| AgentServlet | /api/agent | POST | runs the agent loop |
| DbTestServlet | /dbtest | GET | connection check (public) |

The Canvas token is used for that one request and is never stored or logged. Only `https://<school>.instructure.com` addresses are accepted.

## The agent
**Goal:** the student types a goal such as "Prepare me for the Servlets quiz and save a study plan focused on my weak topics."

**Tools:** `get_course_notes`, `get_course_materials`, `get_quiz_results`, `generate_practice_questions` (all read-only) and `save_study_plan` (the one tool that changes data).

**Loop:** `AgentServlet` sends the goal, the student's courses and the tool definitions to Groq (`GroqClient`). If the model asks for a tool, the servlet runs it through `ToolService`, writes the call and result to `agent_log`, and feeds the result back to the model. The loop repeats until the model answers in plain text, the LLM returns an error (the steps so far are kept), or the step limit is reached (`AGENT_MAX_STEPS`, at most 8).

**Example scenario (4 tool calls):** notes, then materials, then quiz results (weak topics are flagged under 70%), then save the study plan.

**Guardrails:** tools always run as the logged-in student, whose id comes from the session and never from the model; every tool checks that the course belongs to that student; inputs are validated; tool results are length-limited; every call is logged in `agent_log`; the loop has a fixed step limit. `save_study_plan` only writes a plan to the student's own course and is described to the model as something to call only when the student asks for a plan. Deleting a note needs an explicit confirmation.

## AI tools used
- **Groq** (`openai/gpt-oss-120b`) is the LLM the agent calls at runtime.

## Known limitations
- If Groq returns a rate limit (HTTP 429), the agent shows an error message and the student has to try again.
- The Render free tier sleeps when idle, open the site once before using it.

## Who built what
- **Anna:** I built the SQL database and the AI implementation skeleton. The SQL database was built in SupaBase, since it was easier for us to implement across both of our accounts. The database is able to save Users, their Canvas information (classes by ID and deadlines, for example), Quizzes, Study plans, Notes, the Course materials, as well as the previous Agent prompts. This database layer ensures that persistent user data and structured course records are securely stored, accessed, and managed by the backend application. The AI "carcass" took a lot of programs and lots of trial and error. First off, I realized that we wouldn't be able to integrate Claude due to pricing, so we decided to go with Groq for cost efficiency. Integrated through classes like GroqClient.java and ToolDefs.java, the bot (which we named Gloik) was basically made to be an intelligent study assistant agent and helper. It processes student goals and prompt contexts alongside predefined tool definitions, deciding whether to reply conversationally or trigger specific backend functions (such as fetching notes or quiz details) to assist the user dynamically. The AI implementation relies on AgentServlet.java, which constructs a conversation history containing a system prompt with the student's courses and the user's goal. This message payload is sent to the LLM through GroqClient.java along with JSON tool definitions provided by ToolDefs.java. If the model responds with a tool call instead of plain text, the servlet extracts the function name and arguments. Finally, ToolService.java dispatches these parameters to execute the appropriate backend action and log the result. We managed to get it to work, but it looks more like a terminal at this point. Aesthetics would be another thing I'd look into, if I had time. But for now, the AI is able to retrieve any information from the database, including notes. 


- **Abimael:** I built the tool endpoints, user registration, the login redirect, the courses and notes pages with their endpoints, the Canvas import, the Dockerfile and Render deployment, and the documentation. The five tool servlets (NotesToolServlet, MaterialsToolServlet, QuizResultsToolServlet, PracticeQuestionsToolServlet and SavePlanToolServlet) check that the user is logged in, validate their inputs, and return JSON with a success or error field. They use JDBC PreparedStatements and close their connections in finally blocks. The notes and materials tools only read data. save_study_plan inserts a row into study_plans, so it is the one that changes data. Students can only reach their own courses. RegisterServlet validates the email and password, stores a bcrypt hash, and catches duplicate emails through the database's unique constraint. AuthFilter sends logged-out users to the login page when they open a protected page. I moved the project from Tomcat 9 to Tomcat 10 (Jakarta) and deployed it to Render with a multi-stage Dockerfile. I tested each endpoint against the Supabase database, including the 400, 401 and 403 cases.
