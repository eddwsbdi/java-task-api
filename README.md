# Java Task API

A task manager REST API written in plain Java. It uses the JDK's built-in HTTP server, so there are no dependencies and no build tool. It includes a small web page for using the API from a browser, and tasks are saved to a JSON file.

## Features
- Full CRUD: create, read, update, and delete tasks
- Filter tasks by status with `?done=true` or `?done=false`
- Partial updates: change only the title or only the status
- Input validation with clear JSON error messages
- Tasks saved to `tasks.json` and restored on startup
- Thread-safe storage
- Built-in web UI at `/`

## Requirements
- Java 17 or newer

## How to Run
```bash
javac TaskApi.java
java TaskApi          # port 8080
java TaskApi 9000     # custom port
```
Open http://localhost:8080 in your browser.

## API Reference
| Method | Endpoint | Description |
|--------|----------|-------------|
| `GET` | `/api/tasks` | List tasks (optional `?done=true` or `?done=false`) |
| `POST` | `/api/tasks` | Create a task: `{"title": "Buy milk"}` |
| `GET` | `/api/tasks/{id}` | Get one task |
| `PUT` | `/api/tasks/{id}` | Update: `{"title": "..."}` and/or `{"done": true}` |
| `DELETE` | `/api/tasks/{id}` | Delete a task |

A task looks like this:
```json
{"id": 1, "title": "Buy milk", "done": false}
```

Errors return a JSON body:
```json
{"error": "\"title\" can't be empty"}
```

## Example
```bash
$ curl -X POST localhost:8080/api/tasks -d '{"title":"Buy milk"}'
{"id":1,"title":"Buy milk","done":false}

$ curl -X PUT localhost:8080/api/tasks/1 -d '{"done":true}'
{"id":1,"title":"Buy milk","done":true}
```

## Limits
- Titles can be up to 100 characters
- Request bodies can be up to 10,000 bytes

## Project Structure
```
java-task-api/
├── TaskApi.java
├── tasks.json        (created automatically)
├── README.md
└── .gitignore
```

## Possible Improvements
- Use Jackson or Gson instead of the built-in JSON helpers
- Due dates and priorities
- Authentication with API keys
- Unit tests with JUnit
- Move to Maven or Gradle and split the code into several classes

## License
MIT
