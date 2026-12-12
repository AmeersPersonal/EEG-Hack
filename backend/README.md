# Backend: Bilt Concierge

## Run backend + frontend together

```bash
cd frontend
npm install
npm run dev        # starts the backend too, then open http://localhost:5173
```

`npm run dev` checks `http://127.0.0.1:8080/health`. If nothing answers, it runs `./mvnw spring-boot:run` in `backend/` (using a Java 23+ found by `/usr/libexec/java_home` on a Mac) and prints its output with a `[backend]` prefix. The first run downloads Maven and the dependencies, so give it a minute or two. Ctrl-C stops both.

To run the backend yourself instead: `cd backend && ./mvnw spring-boot:run`, then `SKIP_BACKEND=1 npm run dev`.

Needs Java 23+ (Spring Boot 4.2). The backend reads `backend/.env` itself (see `.env.example`) and listens on 127.0.0.1:8080 only.

See the root `README.md`, `CLAUDE.md` and each module's `.spec.md` for the API and rules.
