# Codebase Assistant

**Ask questions about any codebase in plain language and get answers grounded in the actual code, with links to the exact files and lines they came from.**

[![CI](https://github.com/CihanserC/codebase-assistant/actions/workflows/ci.yml/badge.svg)](https://github.com/CihanserC/codebase-assistant/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-orange?logo=openjdk)
![Spring Boot 4.1](https://img.shields.io/badge/Spring%20Boot-4.1-6DB33F?logo=springboot&logoColor=white)
![Spring AI 2.0](https://img.shields.io/badge/Spring%20AI-2.0-6DB33F?logo=spring&logoColor=white)
![React 19](https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black)
![PostgreSQL + pgvector](https://img.shields.io/badge/PostgreSQL-pgvector-4169E1?logo=postgresql&logoColor=white)
![Ollama](https://img.shields.io/badge/LLM-Ollama%20(local)-black?logo=ollama)
![License: MIT](https://img.shields.io/badge/License-MIT-blue)

![Codebase Assistant answering a question about Spring PetClinic, with cited source snippets](docs/screenshot.jpg)

Point it at a Git repository or a local folder. It indexes Java code, Markdown docs and OpenAPI specs into a vector database, builds a dependency graph of the Java types, and answers questions with a **local LLM** using Retrieval-Augmented Generation (RAG). Nothing leaves your machine.

## Features

- **Index any repo:** a public Git URL (shallow clone) or a local folder. Indexing runs in the background and the UI shows live progress.
- **Structure-aware chunking:** Java is split by class and method using an AST, Markdown by heading, and OpenAPI specs by endpoint and schema.
- **Hybrid search:** vector similarity plus PostgreSQL full-text search for identifiers such as `processCreationForm` or `owner_id`, merged with Reciprocal Rank Fusion. Each source shows whether it was found by meaning, by name, or both.
- **Streaming answers:** tokens appear as they are generated over server-sent events, the sources are shown before the first token, and a stop button cancels generation.
- **Cited answers:** every answer lists its sources with file path, line range, symbol and similarity score. Citations like `[2]` are clickable and open the snippet with line numbers, plus an "Open on GitHub/GitLab" link to the exact lines.
- **Code graph:** an interactive map of the Java types (extends / implements / uses) or of the packages, with search, dependency direction and depth, dependency-cycle detection and an optional view of test classes. "Show in graph" jumps from a cited source to its type, and "Explain" asks the assistant about the selected type.
- **Layered guardrails:** prompt-injection attempts are blocked, and off-topic questions ("What is the capital of Turkey?") are rejected instead of being answered from the model's general knowledge.
- **Scoped search:** ask across all repositories or just one.
- **Versioned prompts:** prompts are files, and every answer reports which prompt version produced it.
- **Comfortable UI:** light and dark themes, chat history kept in the browser, copy buttons for answers and code blocks, retry, and live indexing progress.

## How it works

```mermaid
flowchart LR
    subgraph Indexing ["Indexing (async, once per repo)"]
        A[Git URL / folder] --> B[RepoLoader<br/>JGit clone, file filter]
        B --> C[ChunkingService<br/>Java AST · Markdown · OpenAPI]
        B --> GR[JavaGraphExtractor<br/>types + references]
        C --> D[Embedding<br/>nomic-embed-text]
        D --> E[(PostgreSQL<br/>pgvector + full-text)]
        GR --> E
    end

    subgraph Answering ["Answering (per question)"]
        Q[Question] --> P{PromptGuard<br/>injection?}
        P -- yes --> X[Blocked]
        P -- no --> R[Hybrid retrieval<br/>vector + keyword, RRF]
        E -.-> R
        R --> G1{Any chunk<br/>above threshold?}
        G1 -- no --> N[Not found]
        G1 -- yes --> G2{Topic guard<br/>CODE / OTHER / ATTACK}
        G2 -- OTHER --> N
        G2 -- ATTACK --> X
        G2 -- CODE --> L[LLM answer<br/>qwen2.5-coder]
        L --> C2[Leak check<br/>+ answer limits]
        C2 --> ANS[Answer + cited sources]
    end
```

## Design decisions

### Structure-aware chunking
Fixed-size text windows cut methods in half, so each file type is split along its own structure:

| File type | Split into | Example symbol |
|---|---|---|
| Java | One **outline** per class (signatures only, no bodies) and one chunk per method or constructor, including its Javadoc | `OwnerController#processCreationForm` |
| Markdown | One chunk per heading section, keeping the heading path | `Setup > Docker` |
| OpenAPI / Swagger | One chunk per endpoint and one per schema | `POST /owners` |
| Anything else | Overlapping 60-line windows | — |

Chunks larger than about 700 tokens are split again on line boundaries. Each chunk is embedded with a short `File:` / `Symbol:` header, so a method body can still be found by its class or file name.

### Embeddings are weak at exact names: hybrid search
"What does `processCreationForm` do?" may rank a similar method of another class first, because embeddings capture meaning rather than spelling. When a question contains identifiers (camelCase, snake_case, or anything in backticks), the assistant also runs a PostgreSQL full-text search with the `simple` configuration, which keeps `processCreationForm` as a single token. Chunks that *define* a name are ranked above chunks that only call it, and both result lists are merged with Reciprocal Rank Fusion (k = 60).

Keyword matches alone never make a question answerable: at least one chunk must pass the similarity threshold, so the "not found" guardrail keeps working. `GET /api/search?mode=vector|hybrid` returns the retrieved chunks without calling the model, which makes the two modes easy to compare.

### Similarity is not relevance: layered guardrails
Measuring top similarity scores on the indexed Spring PetClinic repo showed something surprising:

| Question | Top score |
|---|---|
| How do I run this project with MySQL? *(on-topic)* | 0.655 |
| Which REST endpoints does this project expose? *(on-topic)* | 0.555 |
| **Türkiye'nin başkenti neresi?** *(off-topic, Turkish)* | **0.581** |
| What is the capital of France? *(off-topic)* | 0.413 |

The off-topic Turkish question matched `messages_tr.properties`, a Turkish translation file, with a higher score than a real question about the code. The embedding model encodes language more strongly than topic, so **no similarity threshold can separate these cases.** The assistant uses several layers instead:

1. **Input filter** (`PromptGuard`): Unicode normalization, removal of invisible characters, and well-known injection phrasings in English and Turkish ("ignore all previous instructions", role markers, model control tokens). No model call is needed.
2. **Similarity threshold:** if nothing is close enough, it answers "not found" without calling the LLM.
3. **Topic guard** (`prompts/topic-guard-v2.st`): a cheap one-word `CODE` / `OTHER` / `ATTACK` classification. It receives the retrieved file paths as a hint about the project's domain, so "Where does the vet list come from?" counts as a code question.
   - Without the hint: 11/12 correct on the test set. With the hint: **12/12 correct**, adding about 1–2 s per question.
4. **Grounded answer prompt** (`prompts/system-v3.st`): the question and every snippet sit in their own tags, text that imitates those tags is defused, and snippets that contain instruction-like text are marked as data. The model must answer only from the snippets and cite them.
5. **Output checks:** the system prompt contains a canary marker; if it shows up in an answer, the stream is cut off. Answers are also limited in tokens, repetition and time.

Putting the relevance check into the answer prompt itself ("reply NO_ANSWER if…") was tried first. With a 3B model it rejected valid questions and still hallucinated a method, so the check was moved into its own step.

## Tech stack

| Layer | Technology |
|---|---|
| Backend | Java 21, Spring Boot 4.1, Spring AI 2.0, Spring JDBC |
| LLM / embeddings | [Ollama](https://ollama.com): `qwen2.5-coder:3b` (chat), `nomic-embed-text` (768-dim embeddings) |
| Database | PostgreSQL 17 + pgvector (HNSW index, cosine distance) + full-text search (GIN index) |
| Parsing | JavaParser (AST, code graph), SnakeYAML (OpenAPI), JGit (cloning) |
| Frontend | React 19, TypeScript, Vite, react-markdown, Cytoscape.js (fCoSE layout) |
| Infrastructure | Docker Compose, GitHub Actions |

## Getting started

**Prerequisites:** JDK 21, Node.js 20+, Docker Desktop. About 3 GB of free RAM for the local models.

```bash
# 1. Start PostgreSQL (pgvector) and Ollama
docker compose up -d

# 2. Start the backend on http://localhost:8080
#    On first start it downloads the models (~2.2 GB), which can take a few minutes.
cd backend
./mvnw spring-boot:run          # Windows: .\mvnw spring-boot:run

# 3. Start the frontend on http://localhost:5173 (in a second terminal)
cd frontend
npm install
npm run dev
```

Open http://localhost:5173, paste a repository URL such as `https://github.com/spring-projects/spring-petclinic.git` into the sidebar, and press **Index**. When indexing is done, ask a question in the **Chat** tab or explore the **Graph** tab.

> **Performance note:** On CPU only, indexing PetClinic (105 files, 559 chunks) takes about 7 minutes and an answer takes 30–60 seconds. The code graph is ready within seconds, long before the embeddings. A GPU, or switching to a hosted model, makes both much faster.

> **Security note:** This is a single-user tool for your own machine. It has no authentication, and it can index any folder it can read, so the backend and the Docker ports only listen on `127.0.0.1`. Do not expose it to a network as is.

## Configuration

All settings are in [`backend/src/main/resources/application.properties`](backend/src/main/resources/application.properties).

| Property | Default | Description |
|---|---|---|
| `spring.ai.ollama.chat.model` | `qwen2.5-coder:3b` | Chat model |
| `spring.ai.ollama.embedding.model` | `nomic-embed-text` | Embedding model (changing it requires re-indexing) |
| `assistant.retrieval.top-k` | `6` | Chunks passed to the LLM |
| `assistant.retrieval.similarity-threshold` | `0.45` | Minimum cosine similarity |
| `assistant.retrieval.hybrid` | `true` | Add a full-text search when the question names identifiers |
| `assistant.prompt.system` | `prompts/system-v3.st` | Answer prompt |
| `assistant.prompt.version` | `system-v3` | Prompt version reported with every answer |
| `assistant.prompt.topic-guard` | `prompts/topic-guard-v2.st` | Off-topic / attack classifier prompt |
| `assistant.answer.max-tokens` | `1024` | Maximum length of an answer |
| `assistant.answer.timeout-seconds` | `180` | An answer still being generated after this is stopped |
| `assistant.ingestion.max-files` | `3000` | Maximum number of files per repository |
| `assistant.ingestion.max-file-bytes` | `300000` | Larger files are skipped |

An answer that hits one of the limits ends with a short note saying so.

## API

| Method | Path | Body / description |
|---|---|---|
| `GET` | `/api/sources` | List repositories with status, file and chunk counts |
| `POST` | `/api/sources` | `{"location": "<git url or folder>"}` starts indexing (`202 Accepted`) |
| `POST` | `/api/sources/{id}/reindex` | Re-index a repository (`409` if it is already being indexed) |
| `DELETE` | `/api/sources/{id}` | Remove a repository, its chunks and its graph |
| `POST` | `/api/chat` | `{"question": "...", "sourceId": 1}`, where `sourceId` is optional |
| `POST` | `/api/chat/stream` | Same body; server-sent events `meta` (sources), `token` (`{"text": "..."}`) and `done` (`{"latencyMs": ...}`) |
| `GET` | `/api/search?q=...&sourceId=1&mode=hybrid` | Retrieval only, without the model; `mode` is `hybrid` or `vector` |
| `GET` | `/api/sources/{id}/graph?mode=types&tests=false` | Code graph; `mode` is `types` or `packages` |
| `GET` | `/api/sources/{id}/graph/locate?path=...` | The types declared in a file |

Example response from `POST /api/chat`:

```json
{
  "answer": "A new owner is validated and saved in `OwnerController#processCreationForm` [2] ...",
  "sources": [
    {
      "number": 2,
      "sourceName": "spring-petclinic",
      "path": "src/main/java/org/springframework/samples/petclinic/owner/OwnerController.java",
      "symbol": "OwnerController#processCreationForm",
      "startLine": 77,
      "endLine": 87,
      "score": 0.60,
      "match": "both",
      "snippet": "@PostMapping(\"/owners/new\") ..."
    }
  ],
  "grounded": true,
  "guard": null,
  "promptVersion": "system-v3",
  "latencyMs": 41900
}
```

`guard` explains why no answer was generated: `no_context`, `off_topic` or `injection`.

## Project structure

```
backend/src/main/java/dev/codebase/assistant/
├── source/          # Repositories: REST API, status tracking (repo_source table)
├── ingestion/       # Indexing pipeline: clone, walk files, embed, store
│   └── chunking/    # Java (AST), Markdown, OpenAPI and plain-text chunkers
├── graph/           # Code graph: type extraction, storage, graph API
└── chat/            # RAG: hybrid retrieval, guardrails, prompt, answer limits, streaming
backend/src/main/resources/prompts/   # Versioned prompts
frontend/src/                         # React UI (sources sidebar, chat, graph)
docker-compose.yml                    # PostgreSQL + pgvector, Ollama
```

## Testing

```bash
cd backend
./mvnw test          # unit tests, no database or model needed

cd frontend
npm run lint && npm run build
```

Both run in GitHub Actions on every push. The backend tests cover:

- **Chunking:** Java outline and method splitting with exact line ranges, fallback for unparsable Java, Markdown headings with code blocks, OpenAPI endpoints and schemas, splitting of oversized chunks.
- **Hybrid retrieval:** identifier extraction from questions, and Reciprocal Rank Fusion.
- **Prompt guard:** 41 cases, both injection attempts that must be blocked and legitimate code questions ("how does the linter ignore these rules?") that must pass.
- **Chat service:** prompt construction, tag neutralization and the canary leak check.
- **Answer limits:** token, repetition and time limits on a streamed answer.
- **Code graph:** inheritance and uses resolved through imports and the same package, nested types, edge weights, test classes, unparsable files.

## Roadmap

- [x] Streaming answers
- [x] Hybrid search: vector + PostgreSQL full-text search, merged with Reciprocal Rank Fusion
- [x] Code graph of types and packages
- [x] CI: tests, lint and build on every push
- [ ] Evaluation set (question → expected file) with retrieval hit rate for vector vs. hybrid search, measured in CI
- [ ] One-command start: Dockerfiles for the backend and frontend in Docker Compose
- [ ] Observability dashboard (latency, token usage, guard rejections) using Micrometer and Spring AI observations
- [ ] Profile for a hosted model (OpenAI, Anthropic or Azure OpenAI) for fast answers without a GPU

## License

[MIT](LICENSE)
