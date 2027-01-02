import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

// Task Manager REST API in Java, using only the JDK's built-in HTTP server.
// Run:  java TaskApi [port]      Then open http://localhost:8080
// save
public class TaskApi {

    private static final String BASE = "/api/tasks";
    private static final int MAX_BODY = 10_000;
    private static final int MAX_TITLE = 100;

    record Task(int id, String title, boolean done) {
        String toJson() {
            return "{\"id\":" + id + ",\"title\":\"" + escape(title) + "\",\"done\":" + done + "}";
        }
    }

    // An error that is sent back to the client with an HTTP status code
    static class ApiException extends RuntimeException {
        final int status;

        ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    // ------------------------------------------------------------ storage

    static class TaskStore {
        private final Map<Integer, Task> tasks = new TreeMap<>();
        private final Path file;
        private int nextId = 1;

        TaskStore(Path file) {
            this.file = file;
            load();
        }

        // All methods are synchronized because the server handles requests on several threads
        synchronized List<Task> list(Boolean done) {
            return tasks.values().stream()
                    .filter(t -> done == null || t.done() == done)
                    .collect(Collectors.toList());
        }

        synchronized Optional<Task> get(int id) {
            return Optional.ofNullable(tasks.get(id));
        }

        synchronized Task add(String title) {
            Task task = new Task(nextId++, title, false);
            tasks.put(task.id(), task);
            save();
            return task;
        }

        // Null arguments mean "leave this field unchanged"
        synchronized Optional<Task> update(int id, String title, Boolean done) {
            Task old = tasks.get(id);
            if (old == null) return Optional.empty();
            Task updated = new Task(id,
                    title != null ? title : old.title(),
                    done != null ? done : old.done());
            tasks.put(id, updated);
            save();
            return Optional.of(updated);
        }

        synchronized boolean delete(int id) {
            boolean removed = tasks.remove(id) != null;
            if (removed) save();
            return removed;
        }

        private void save() {
            String json = tasks.values().stream().map(Task::toJson)
                    .collect(Collectors.joining(",\n", "[\n", "\n]"));
            try {
                Files.writeString(file, json, StandardCharsets.UTF_8);
            } catch (IOException ex) {
                System.err.println("Could not save tasks: " + ex.getMessage());
            }
        }

        private void load() {
            if (!Files.exists(file)) return;
            try {
                String json = Files.readString(file, StandardCharsets.UTF_8);
                Matcher m = OBJECT.matcher(json);
                while (m.find()) {
                    String obj = m.group();
                    Integer id = intField(obj, "id");
                    String title = stringField(obj, "title");
                    Boolean done = boolField(obj, "done");
                    if (id == null || title == null) continue;
                    tasks.put(id, new Task(id, title, Boolean.TRUE.equals(done)));
                    nextId = Math.max(nextId, id + 1);
                }
            } catch (IOException ex) {
                System.err.println("Could not read " + file + ": " + ex.getMessage());
            }
        }
    }

    // ------------------------------------------------- tiny JSON helpers
    // Enough for this API. A real project would use a library such as Jackson or Gson.

    private static final Pattern OBJECT =
            Pattern.compile("\\{(?:\"(?:\\\\.|[^\"\\\\])*\"|[^{}\"])*\\}");

    static String stringField(String json, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key)
                + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").matcher(json);
        return m.find() ? unescape(m.group(1)) : null;
    }

    static Boolean boolField(String json, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(true|false)").matcher(json);
        return m.find() ? Boolean.valueOf(m.group(1)) : null;
    }

    static Integer intField(String json, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(\\d{1,9})").matcher(json);
        return m.find() ? Integer.valueOf(m.group(1)) : null;
    }

    static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.toString();
    }

    static String unescape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) {
                sb.append(c);
                continue;
            }
            char next = s.charAt(++i);
            switch (next) {
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'u' -> {
                    if (i + 4 < s.length() && s.substring(i + 1, i + 5).matches("[0-9a-fA-F]{4}")) {
                        sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                        i += 4;
                    } else {
                        sb.append('u');
                    }
                }
                default -> sb.append(next);   // handles \" \\ \/
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ server

    private static TaskStore store;

    private static void send(HttpExchange ex, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void sendJson(HttpExchange ex, int status, String json) throws IOException {
        send(ex, status, "application/json", json);
    }

    private static String readBody(HttpExchange ex) throws IOException {
        byte[] bytes = ex.getRequestBody().readNBytes(MAX_BODY + 1);
        if (bytes.length > MAX_BODY) throw new ApiException(413, "Request body is too large");
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String checkTitle(String title) {
        if (title == null) throw new ApiException(400, "\"title\" is required");
        title = title.trim();
        if (title.isEmpty()) throw new ApiException(400, "\"title\" can't be empty");
        if (title.length() > MAX_TITLE) {
            throw new ApiException(400, "\"title\" must be at most " + MAX_TITLE + " characters");
        }
        return title;
    }

    private static int parseId(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ex) {
            throw new ApiException(400, "Invalid task id: " + text);
        }
    }

    private static void handleTasks(HttpExchange ex) throws IOException {
        try {
            route(ex);
        } catch (ApiException e) {
            sendJson(ex, e.status, "{\"error\":\"" + escape(e.getMessage()) + "\"}");
        } catch (RuntimeException e) {
            e.printStackTrace();
            sendJson(ex, 500, "{\"error\":\"Internal server error\"}");
        } finally {
            ex.close();
        }
    }

    private static void route(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String rest = ex.getRequestURI().getPath().substring(BASE.length());   // "", "/", "/5"
        if (!rest.isEmpty() && !rest.startsWith("/")) throw new ApiException(404, "Not found");
        if (rest.startsWith("/")) rest = rest.substring(1);

        // /api/tasks
        if (rest.isEmpty()) {
            switch (method) {
                case "GET" -> {
                    Boolean filter = null;
                    String query = ex.getRequestURI().getQuery();
                    if (query != null) {
                        for (String pair : query.split("&")) {
                            if (pair.equals("done=true")) filter = true;
                            if (pair.equals("done=false")) filter = false;
                        }
                    }
                    sendJson(ex, 200, store.list(filter).stream().map(Task::toJson)
                            .collect(Collectors.joining(",", "[", "]")));
                }
                case "POST" -> {
                    String title = checkTitle(stringField(readBody(ex), "title"));
                    Task task = store.add(title);
                    ex.getResponseHeaders().set("Location", BASE + "/" + task.id());
                    sendJson(ex, 201, task.toJson());
                }
                default -> throw new ApiException(405, "Method not allowed");
            }
            return;
        }

        // /api/tasks/{id}
        int id = parseId(rest);
        switch (method) {
            case "GET" -> sendJson(ex, 200, store.get(id)
                    .orElseThrow(() -> new ApiException(404, "Task not found")).toJson());
            case "PUT" -> {
                String body = readBody(ex);
                String title = stringField(body, "title");
                if (title != null) title = checkTitle(title);
                Boolean done = boolField(body, "done");
                if (title == null && done == null) {
                    throw new ApiException(400, "Send \"title\" and/or \"done\"");
                }
                sendJson(ex, 200, store.update(id, title, done)
                        .orElseThrow(() -> new ApiException(404, "Task not found")).toJson());
            }
            case "DELETE" -> {
                if (!store.delete(id)) throw new ApiException(404, "Task not found");
                ex.sendResponseHeaders(204, -1);
            }
            default -> throw new ApiException(405, "Method not allowed");
        }
    }

    public static void main(String[] args) throws IOException {
        int port = 8080;
        if (args.length > 0) {
            try {
                port = Integer.parseInt(args[0]);
            } catch (NumberFormatException ex) {
                System.err.println("Invalid port: " + args[0]);
                System.exit(1);
            }
        }

        store = new TaskStore(Path.of("tasks.json"));

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.createContext(BASE, TaskApi::handleTasks);
        server.createContext("/", ex -> {
            try {
                if (ex.getRequestURI().getPath().equals("/")) {
                    send(ex, 200, "text/html", PAGE);
                } else {
                    sendJson(ex, 404, "{\"error\":\"Not found\"}");
                }
            } finally {
                ex.close();
            }
        });

        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(1)));
        server.start();
        System.out.println("Task API running at http://localhost:" + port + "  (Ctrl+C to stop)");
    }

    // ------------------------------------------------------ web page

    private static final String PAGE = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
            <meta charset="UTF-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>Task Manager</title>
            <style>
              body { font-family: system-ui, sans-serif; max-width: 480px; margin: 40px auto; padding: 0 16px; background: #f4f5fb; color: #1b1f3a; }
              h1 { font-size: 1.5rem; }
              form { display: flex; gap: 8px; }
              input[type=text] { flex: 1; padding: 12px; font-size: 16px; border: 1px solid #ccd; border-radius: 10px; }
              button { padding: 12px 16px; font-size: 16px; border: 0; border-radius: 10px; background: #4b3fd6; color: #fff; cursor: pointer; }
              ul { list-style: none; padding: 0; }
              li { display: flex; align-items: center; gap: 10px; background: #fff; padding: 10px 12px; margin-top: 8px; border-radius: 10px; }
              li span { flex: 1; word-break: break-word; }
              li span.done { text-decoration: line-through; color: #889; }
              li button { background: transparent; color: #c33; padding: 4px 10px; font-size: 20px; }
              #empty { color: #889; text-align: center; }
            </style>
            </head>
            <body>
              <h1>Task Manager</h1>
              <form id="form">
                <input type="text" id="title" placeholder="New task" maxlength="100" required>
                <button>Add</button>
              </form>
              <ul id="list"></ul>
              <p id="empty" hidden>No tasks yet.</p>
            <script>
              const list = document.getElementById('list');
              const empty = document.getElementById('empty');
              const json = { 'Content-Type': 'application/json' };

              async function api(path, options) {
                const res = await fetch(path, options);
                if (res.status === 204) return null;
                const data = await res.json();
                if (!res.ok) { alert(data.error); throw new Error(data.error); }
                return data;
              }

              async function load() {
                const tasks = await api('/api/tasks');
                list.innerHTML = '';
                for (const t of tasks) {
                  const li = document.createElement('li');
                  const box = document.createElement('input');
                  box.type = 'checkbox';
                  box.checked = t.done;
                  box.onchange = async () => {
                    await api('/api/tasks/' + t.id, { method: 'PUT', headers: json, body: JSON.stringify({ done: box.checked }) });
                    load();
                  };
                  const text = document.createElement('span');
                  text.textContent = t.title;
                  if (t.done) text.className = 'done';
                  const del = document.createElement('button');
                  del.textContent = '\\u00d7';
                  del.onclick = async () => { await api('/api/tasks/' + t.id, { method: 'DELETE' }); load(); };
                  li.append(box, text, del);
                  list.append(li);
                }
                empty.hidden = tasks.length > 0;
              }

              document.getElementById('form').onsubmit = async (e) => {
                e.preventDefault();
                const input = document.getElementById('title');
                await api('/api/tasks', { method: 'POST', headers: json, body: JSON.stringify({ title: input.value }) });
                input.value = '';
                load();
              };
              load();
            </script>
            </body>
            </html>
            """;
}
