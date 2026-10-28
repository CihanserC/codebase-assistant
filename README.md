# Codebase Assistant

**Ask questions about any codebase in plain language and get answers grounded in the actual code, with links to the exact files and lines they came from.**

![Java 21](https://img.shields.io/badge/Java-21-orange?logo=openjdk)
![Spring Boot 4.1](https://img.shields.io/badge/Spring%20Boot-4.1-6DB33F?logo=springboot&logoColor=white)
![Spring AI 2.0](https://img.shields.io/badge/Spring%20AI-2.0-6DB33F?logo=spring&logoColor=white)
![React 19](https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black)
![PostgreSQL + pgvector](https://img.shields.io/badge/PostgreSQL-pgvector-4169E1?logo=postgresql&logoColor=white)
![Ollama](https://img.shields.io/badge/LLM-Ollama%20(local)-black?logo=ollama)

![Codebase Assistant answering a question about Spring PetClinic, with cited source snippets](docs/screenshot.jpg)

Point it at a Git repository or a local folder. It indexes Java code, Markdown docs and OpenAPI specs into a vector database, and answers questions with a **local LLM** using Retrieval-Augmented Generation (RAG). Nothing leaves your machine.

## Features

- **Index any repo:** a public Git URL (shallow clone) or a local folder. Indexing runs in the background and the UI shows live progress.
- **Structure-aware chunking:** Java is split by class and method using an AST, Markdown by heading, and OpenAPI specs by endpoint and schema.
- **Streaming answers:** tokens appear as they are generated over server-sent events, the sources are shown before the first token, and a stop button cancels generation.
- **Cited answers:** every answer lists its sources with file path, line range, symbol and similarity score. Citations like `[2]` are clickable and open the snippet with line numbers, plus an "Open on GitHub/GitLab" link to the exact lines.
- **Layered guardrails:** off-topic questions ("What is the capital of Turkey?") are rejected instead of being answered from the model's general knowledge.
- **Scoped search:** ask across all repositories or just one.
- **Versioned prompts:** prompts are files, and every answer reports which prompt version produced it.
- **Comfortable UI:** light and dark themes, chat history kept in the browser, copy buttons for answers and code blocks, retry, and live indexing progress.

## How it works

```mermaid
flowchart LR
    subgraph Indexing ["Indexing (async, once per repo)"]
        A[Git URL / folder] --> B[RepoLoader<br/>JGit clone, file filter]
        B --> C[ChunkingService<br/>Java AST · Markdown · OpenAPI]
        C --> D[Embedding<br/>nomic-embed-text]
        D --> E[(PostgreSQL<br/>+ pgvector)]
    end

    subgraph Answering ["Answering (per question)"]
        Q[Question] --> R[Similarity search<br/>top-k + threshold]
        E -.-> R
        R --> G1{Any chunk<br/>above threshold?}
        G1 -- no --> N[Not found]
        G1 -- yes --> G2{Topic guard<br/>CODE or OTHER?}
        G2 -- OTHER --> N
        G2 -- CODE --> L[LLM answer<br/>qwen2.5-coder]
        L --> ANS[Answer + cited sources]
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

### Similarity is not relevance: layered guardrails
Measuring top similarity scores on the indexed Spring PetClinic repo showed something surprising:

| Question | Top score |
|---|---|
| How do I run this project with MySQL? *(on-topic)* | 0.655 |
| Which REST endpoints does this project expose? *(on-topic)* | 0.555 |
| **Türkiye'nin başkenti neresi?** *(off-topic, Turkish)* | **0.581** |
| What is the capital of France? *(off-topic)* | 0.413 |

The off-topic Turkish question matched `messages_tr.properties`, a Turkish translation file, with a higher score than a real question about the code. The embedding model encodes language more strongly than topic, so **no similarity threshold can separate these cases.** The assistant uses three layers instead:

1. **Similarity threshold:** if nothing is close enough, it answers "not found" without calling the LLM.
2. **Topic guard** (`prompts/topic-guard-v1.st`): a cheap one-word `CODE` / `OTHER` classification. It receives the retrieved file paths as a hint about the project's domain, so "Where does the vet list come from?" counts as a code question.
   - Without the hint: 11/12 correct on the test set. With the hint: **12/12 correct**, adding about 1–2 s per question.
3. **Grounded answer prompt:** answer only from the numbered snippets, cite them, never use general knowledge or invent code, and treat snippet content as data, not instructions (a basic prompt-injection defence).

Putting the relevance check into the answer prompt itself ("reply NO_ANSWER if…") was tried first. With a 3B model it rejected valid questions and still hallucinated a method, so the check was moved into its own step.

## Tech stack

| Layer | Technology |
|---|---|
| Backend | Java 21, Spring Boot 4.1, Spring AI 2.0, Spring JDBC |
| LLM / embeddings | [Ollama](https://ollama.com): `qwen2.5-coder:3b` (chat), `nomic-embed-text` (768-dim embeddings) |
| Vector store | PostgreSQL 17 + pgvector (HNSW index, cosine distance) |
| Parsing | JavaParser (AST), SnakeYAML (OpenAPI), JGit (cloning) |
| Frontend | React 19, TypeScript, Vite, react-markdown |
| Infrastructure | Docker Compose |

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

Open http://localhost:5173, paste a repository URL such as `https://github.com/spring-projects/spring-petclinic.git` into the sidebar, and press **Index**.

> **Performance note:** On CPU only, indexing PetClinic (105 files, 559 chunks) takes about 7 minutes and an answer takes 30–60 seconds. A GPU, or switching to a hosted model such as Azure OpenAI, makes both much faster.

## Configuration

All settings are in [`backend/src/main/resources/application.properties`](backend/src/main/resources/application.properties).

| Property | Default | Description |
|---|---|---|
| `spring.ai.ollama.chat.model` | `qwen2.5-coder:3b` | Chat model |
| `spring.ai.ollama.embedding.model` | `nomic-embed-text` | Embedding model (changing it requires re-indexing) |
| `assistant.retrieval.top-k` | `6` | Chunks passed to the LLM |
| `assistant.retrieval.similarity-threshold` | `0.45` | Minimum cosine similarity |
| `assistant.prompt.system` | `prompts/system-v2.st` | Answer prompt |
| `assistant.prompt.topic-guard` | `prompts/topic-guard-v1.st` | Off-topic classifier prompt |
| `assistant.ingestion.max-files` | `3000` | Maximum number of files per repository |
| `assistant.ingestion.max-file-bytes` | `300000` | Larger files are skipped |

## API

| Method | Path | Body / description |
|---|---|---|
| `GET` | `/api/sources` | List repositories with status, file and chunk counts |
| `POST` | `/api/sources` | `{"location": "<git url or folder>"}` starts indexing (`202 Accepted`) |
| `POST` | `/api/sources/{id}/reindex` | Re-index a repository |
| `DELETE` | `/api/sources/{id}` | Remove a repository and its chunks |
| `POST` | `/api/chat` | `{"question": "...", "sourceId": 1}`, where `sourceId` is optional |
| `POST` | `/api/chat/stream` | Same body; server-sent events `meta` (sources), `token` (`{"text": "..."}`) and `done` (`{"latencyMs": ...}`) |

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
      "snippet": "@PostMapping(\"/owners/new\") ..."
    }
  ],
  "grounded": true,
  "promptVersion": "system-v2",
  "latencyMs": 41900
}
```

## Project structure

```
backend/src/main/java/dev/codebase/assistant/
├── source/          # Repositories: REST API, status tracking (repo_source table)
├── ingestion/       # Indexing pipeline: clone, walk files, embed, store
│   └── chunking/    # Java (AST), Markdown, OpenAPI and plain-text chunkers
└── chat/            # RAG: retrieval, guardrails, prompt, answer with sources
backend/src/main/resources/prompts/   # Versioned prompts
frontend/src/                         # React UI (sources sidebar + chat)
docker-compose.yml                    # PostgreSQL + pgvector, Ollama
```

## Testing

```bash
cd backend
./mvnw test
```

Unit tests cover the chunkers: Java outline and method splitting with exact line ranges, fallback for unparsable Java, Markdown headings with code blocks, OpenAPI endpoints and schemas, and splitting of oversized chunks.

## Roadmap

- [ ] Evaluation set (question → expected file) with retrieval hit rate measured in CI
- [ ] Hybrid search: vector + PostgreSQL full-text search, then re-ranking
- [x] Streaming answers
- [ ] Observability dashboard (latency, token usage, guard rejections) using Micrometer and Spring AI observations
- [ ] Azure OpenAI profile, Docker image, deployment to AKS with a GitLab CI pipeline
