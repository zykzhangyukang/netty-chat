# Repository Guidelines

## Project Structure & Module Organization
Java 8 + Netty + MyBatis + SQLite IM server with a plain HTML/JS front end. No Redis or other middleware.
- `src/main/java/demo/chat/`: `ChatServer` (entry point), `net/` (HTTP/WebSocket handlers), `service/` (business logic), `dao/` (MyBatis mappers), `auth/` (pluggable `AuthProvider`), `msg/` (one `MessageTypeHandler` per message type), `model/`.
- `src/main/resources/`: `schema.sql`, `logback.xml`, and `static/` (`index.html`, `app.js`, `app.css`).
- `src/test/java/demo/chat/`: JUnit tests.
- `scripts/smoke.js`: end-to-end smoke test. `target/`, `data/`, `logs/` are generated and git-ignored.

## Build, Test, and Development Commands
- `mvn -o -q compile`: compile (add `-o` when offline).
- `mvn test`: run unit tests against a temporary SQLite file.
- `mvn package`: build the runnable jar, then `java -jar target/netty-chat-1.0.0.jar`.
- Run `demo.chat.ChatServer` from the IDE; it serves http://localhost:8080.
- `node scripts/smoke.js http://localhost:8080`: smoke test against a running server. Use a fresh database, because existing data can break the search assertions.

## Coding Style & Naming Conventions
- Java: 4-space indent, Java 8 syntax only, classes in `PascalCase`, methods and fields in `camelCase`.
- Front end: single-file vanilla JS in `app.js` (ES5 style, `var`, no build step).
- Files use LF line endings and UTF-8. Comments and user-facing text are in Chinese.
- No formatter or linter is configured; match the surrounding code.
- To add a message type, implement `MessageTypeHandler` and register it in `MessageTypeRegistry`. To add an auth method, implement `AuthProvider` and add a branch in `ChatServer.createAuth`.

## Testing Guidelines
- Unit tests use JUnit 4 and are named `*Test.java` (for example `MessageServiceTest`).
- Add tests for service-layer changes such as sending, read cursors, permissions and sync.
- For UI or protocol changes, also run the smoke test and check the behavior in a browser. There is no coverage threshold.

## Commit & Pull Request Guidelines
History is short and uses concise English imperative subjects, for example `Sync all loaded conversations after reconnect and fill seq gaps on live messages`.
- Keep each commit to one logical change.
- PRs should describe the change and how it was tested. Link related issues and include screenshots for UI changes.

## Security & Configuration Tips
- Config comes from an optional `chat.properties` in the working directory, or `-Dkey=value` (see `README.md`: `server.port`, `db.path`, `file.dir`, `auth.provider`).
- Never commit secrets, API keys or database files. Pass keys through environment variables.
- The server caches static files in memory, so restart `ChatServer` after editing `static/` files.
