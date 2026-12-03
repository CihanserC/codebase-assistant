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

![Demo: a question about Spring PetClinic with a cited answer, the endpoints and their routes, what a change reaches, hotspots, a branch comparison, the guided tour and the code graph](docs/demo.gif)

<sub>The same demo as a video with sharper text: [docs/demo.mp4](docs/demo.mp4). The wait for the local model is sped up, and marked so.</sub>

<p>
  <img src="docs/screenshot.jpg" alt="An answer about Spring PetClinic with its cited sources, one opened at the exact lines" width="49%">
  <img src="docs/impact.jpg" alt="What a change to OwnerRepository.save reaches: three POST endpoints and 16 tests, 12 of them MockMvc tests that request an endpoint" width="49%">
</p>
<p>
  <img src="docs/changes.jpg" alt="The spring-ai branch compared with main: 2 commits, 37 files, 22 methods, 2 endpoints and 6 tests reached, and 2 hotspots touched" width="49%">
  <img src="docs/graph.jpg" alt="The code graph of Spring PetClinic: one box per category with the folders inside, and one arrow per pair of boxes" width="49%">
</p>

Point it at a Git repository or a local folder. It indexes the code (Java, Kotlin, C#, TypeScript, JavaScript, Python, Go, Rust, PHP, Ruby, Swift and more), Markdown docs and OpenAPI specs into a vector database, builds a dependency graph of the code, and answers questions with a **local LLM** using Retrieval-Augmented Generation (RAG). By default nothing leaves your machine; a hosted model is optional (see below).

## Features

- **Index any repo:** a Git URL (shallow clone) or a local folder, on its default branch or on a **branch or tag** you choose from a list, and **private repositories** with an access token. The same URL on another branch or tag is its own repository in the list. Indexing runs in the background and the UI shows live progress. A re-index is incremental: a file whose content, chunking and embedding model are unchanged keeps its vectors (they are copied in the database), and the previous index stays searchable until the new one is complete.
- **Structure-aware chunking:** Java is split by class and method using an AST; Go, Rust, PHP, Ruby and Swift with tree-sitter syntax trees; Kotlin, C#, TypeScript, JavaScript and Python by type, method and top-level function; Markdown by heading, and OpenAPI specs by endpoint and schema.
- **Hybrid search:** vector similarity plus PostgreSQL full-text search for identifiers such as `processCreationForm` or `owner_id`, merged with Reciprocal Rank Fusion. Each source shows whether it was found by meaning, by name, or both.
- **Streaming answers:** tokens appear as they are generated over server-sent events, the sources are shown before the first token, and a stop button cancels generation.
- **Cited answers:** every answer lists its sources with file path, line range, symbol and similarity score. Citations like `[2]` are clickable and open the snippet with line numbers, plus an "Open on GitHub/GitLab" link to the exact lines.
- **Code graph for eleven languages:** an interactive map of the types (extends / implements / uses) or of the packages of Java, Kotlin, C#, TypeScript, JavaScript, Python, Go, Rust, PHP, Ruby and Swift, in a layered folder diagram with categories, nested boxes and one arrow per pair of boxes (or as a force-directed map), with search, dependency direction and depth, dependency-cycle detection, an optional view of test classes, right-drag panning and a lock for rearranging nodes. Files without classes (React components, scripts, function libraries) appear as module nodes. "Show in graph" jumps from a cited source to its type, and "Explain" asks the assistant about the selected node.
- **Repository overview:** an **Overview** tab that shows what a repository is made of, read from its files while indexing: languages, build files and frameworks, infrastructure from Compose files, entry points, the HTTP endpoints (Spring, JAX-RS, Express, NestJS, FastAPI, Flask, Django, ASP.NET, Gin/Echo), each with its route through the code (controller -> service -> repository -> entity), and the data model (JPA, SQL, Django, SQLAlchemy, Prisma, Entity Framework) as a table and an entity-relationship diagram. Structure metrics from the code graph point at the types most used, most dependent and largest, the coupling of each package and the cycles between packages. The overview is also indexed as one more chunk, so "what does this project use?" can be answered.
- **Architecture rules:** layers (by type name, package or path) and rules such as `repository must not use controller, service` or `controller may only use service, entity`, written in YAML and edited in the Overview tab. They are checked against the code graph, with every breaking reference and a link to it. Until a repository has its own rules, defaults keep lower layers from depending on higher ones, and ask controllers to go through services only where the repository has services.
- **Call graph for eleven languages:** Java, Go, Rust, PHP, Ruby and Swift from their syntax trees; Kotlin, C#, TypeScript, JavaScript and Python from their text. Find a method and see who calls it, what it calls, and what a change to it reaches: the HTTP endpoints, the tests whose calls lead to it, and the tests that send a request to one of those endpoints (MockMvc, WebTestClient, RestTemplate, RestAssured, supertest, test clients). Calls through an interface count for its implementations, and a method a repository type inherits from a library (Spring Data's `save`) is part of the graph.
- **Package summaries:** the chat model summarizes each package from its types, methods and relations, from the deepest packages up so each builds on its subpackages, and then the whole repository. Summaries are stored with a hash of what the model was given, so writing them again only asks about the packages that changed (and those above them).
- **Hotspots:** files that are both complex and often changed, from the Git history: commits, authors and lines changed per file (following renames, without merge commits), times a complexity count of the code, with the most complex method of each file.
- **Guided tour and onboarding guide:** a **Tour** tab walks a newcomer through the repository in eight stops: what it is, where it starts, how the code is laid out, the types everything depends on, one request followed through the code, the data model, the tests and the code that changes most. It downloads as a Markdown onboarding guide with links to the files.
- **Branch and pull request analysis:** a **Changes** tab compares a branch, tag, commit or GitHub pull request (`#12`) with where it branched off: the methods it adds, changes and removes, the endpoints and tests they reach, the packages that depend on them, the architecture rules it breaks or repairs, the package cycles it closes and the hotspots it touches. Both sides are parsed from Git, so the branch needs no indexing.
- **Agent that investigates:** with a hosted model, a switch in the chat lets the model use tools instead of answering from one search: it searches, reads files, follows the calls and the type relations, and cites what it read. Every tool call is shown as a step above the answer.
- **MCP server:** the index is also a tool set for Claude Code, Claude Desktop, Cursor, VS Code and any other MCP client: search the code, read the overview, find a method and what a change to it reaches, check the architecture rules, read the hotspots and the tour, and review a branch or pull request. The client's own model does the reasoning; see [Use it from Claude Code and other MCP clients](#use-it-from-claude-code-and-other-mcp-clients).
- **Layered guardrails:** prompt-injection attempts are blocked, and off-topic questions ("What is the capital of Turkey?") are rejected instead of being answered from the model's general knowledge.
- **Scoped search:** ask across all repositories or just one.
- **Follow-up questions:** "and where is it saved?" is rewritten into a standalone question from the last turns before the search, and the answer shows what was searched for.
- **Graph-aware context:** the types the found code extends or uses most (`OwnerController` → `OwnerRepository`) are added to the context through the code graph, marked as *related*.
- **Versioned prompts:** prompts are files, and every answer reports which prompt version produced it.
- **Local or hosted model:** answers come from a local model by default; one setting switches the chat model to OpenAI (or any OpenAI-compatible server) or Anthropic for answers in seconds. The embeddings and the index always stay local.
- **Metrics:** answer latency, time to first token, retrieval time and guard rejections as Micrometer metrics, with a Prometheus endpoint.
- **One command:** `docker compose up --build` starts the database, the models, the backend and the frontend.
- **Comfortable UI:** light and dark themes, chat history kept in the browser, copy buttons for answers and code blocks, retry, and live indexing progress.

## How it works

```mermaid
flowchart LR
    subgraph Indexing ["Indexing (async, once per repo)"]
        A[Git URL / folder] --> B[RepoLoader<br/>JGit clone, file filter]
        B --> C[ChunkingService<br/>Java AST · Markdown · OpenAPI]
        B --> GR[Graph extractors<br/>Java · Kotlin · C# · TS/JS · Python<br/>Go · Rust · PHP · Ruby · Swift (tree-sitter)]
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
| Go, Rust, PHP, Ruby, Swift | The same, from the declarations of their syntax trees (a Go method is a chunk of its own, a Rust `impl` block an outline plus one chunk per function). Comments right above a declaration stay with it. | `OwnerService#Register` |
| Kotlin, C#, TypeScript, JavaScript, Python | One chunk per type; a large type becomes an outline plus one chunk per method. Top-level functions and multi-line declarations get a chunk each, the remaining lines (imports, constants) one more. The types and their lines come from the code graph's readers | `OrderService#create`, `useLineMap` |
| Markdown | One chunk per heading section, keeping the heading path | `Setup > Docker` |
| OpenAPI / Swagger | One chunk per endpoint and one per schema | `POST /owners` |
| Anything else | Overlapping 60-line windows | — |

Chunks larger than about 700 tokens are split again on line boundaries. Each chunk is embedded with a short `File:` / `Symbol:` header, so a method body can still be found by its class or file name.

### Embeddings are weak at exact names: hybrid search
"What does `processCreationForm` do?" may rank a similar method of another class first, because embeddings capture meaning rather than spelling. When a question contains identifiers (camelCase, snake_case, or anything in backticks), the assistant also runs a PostgreSQL full-text search with the `simple` configuration, which keeps `processCreationForm` as a single token. Chunks that *define* a name are ranked above chunks that only call it, and both result lists are merged with Reciprocal Rank Fusion (k = 60).

Keyword matches alone never make a question answerable: at least one chunk must pass the similarity threshold, so the "not found" guardrail keeps working. `GET /api/search?mode=vector|hybrid` returns the retrieved chunks without calling the model, which makes the two modes easy to compare.

### One code graph for eleven languages
Java is read with JavaParser (a full AST). For the other languages there is no parser dependency: small readers blank out comments and strings (so a class named in a comment is not a reference), find the declarations and where each one ends (braces, or the indentation in Python), and collect the names a type uses. Every language produces the same structure with Java-like names (`package.Type`), so the graph builder, the API and the UI work the same for all of them.

| Language | Nodes | References are found through |
|---|---|---|
| Java | classes, interfaces, enums, records, annotations | imports, package, nested types (AST) |
| Kotlin | classes, interfaces, objects, enums, data classes | package and imports; a supertype with constructor arguments is the superclass |
| C# | classes, interfaces, structs, enums, records | namespaces and `using`; by naming rule, `IName` is an interface |
| TypeScript, JavaScript | classes, interfaces, enums, and a **module** node for each file without them (React components, function libraries) | relative imports, `@/` alias, `require`, barrel files (`export { A } from './a'`) |
| Python | classes (nested ones too), enums, protocols, and a **module** node for each file without classes | relative and absolute `from … import`, `import … as` |
| Go | structs and interfaces; one **module** node per package for its functions | the folder is the package, so types see each other without imports; an import is any tail of its module path (`github.com/acme/shop/internal/repository` is the folder `internal/repository`); embedded types extend |
| Rust | structs, enums, traits; a **module** node per file with functions | the path below `src` names the module; `use crate::…`, `self::`, `super::` and groups; `impl Trait for Type` implements, supertraits extend |
| PHP | classes, interfaces, traits, enums | namespaces and `use` (with `as`), the way PHP names classes; used traits are supertypes |
| Ruby | classes and modules that hold methods or mixins (a module that only holds classes is a namespace) | nesting: a constant is looked up in the modules around the class; `include` and `extend` are supertypes |
| Swift | classes, structs, enums, protocols (an `extension` gives its methods to the type) | the target (`Sources/Core/…` is `Core`) is the package, `import Core` makes it visible; one **module** node per package for free functions |

![The code graph of a TypeScript project in the folder view: one coloured box per folder category, with the categories listed in the legend](docs/graph-typescript.jpg)

An import can point to a type of a file, or to the file itself (a module of functions), and a reader cannot always tell which, so an import resolves to several candidate names and the repository decides. Imports that match nothing in the repository (libraries) are dropped; an import through a base folder (`components/Button`) is accepted when exactly one type ends with that name. Test files are recognized by folder and file name in every language and hidden by default; minified code and vendored or served files (`vendor/`, `public/`, `static/`, `assets/`) are skipped.

### tree-sitter for Go, Rust, PHP, Ruby and Swift
These five languages are read with [tree-sitter](https://tree-sitter.github.io), which gives a real syntax tree for each: the declarations, their members and every call are found by what they are, not by how they look, and a file that does not fully parse still gives what is readable. One shared base turns the trees into the same raw form the other readers produce, so the code graph, the call graph, the endpoint routes and the chunker need no knowledge of them. The parsers and their native libraries come from the `io.github.bonede` Maven artifacts (Windows, Linux and macOS, x86-64 and ARM, except Windows ARM); where they cannot load, these languages fall back to plain text windows and the other languages are unaffected. The ranges tree-sitter reports are bytes, which the wrapper turns back into text, so non-ASCII source is handled.

Calls are resolved the way Java's are: a receiver is `this`, a field of the type, a parameter or local whose type is declared (or built by `Type::new`, `new Type`, `Type.new`, `Type{}`, `Type()`), a type, or the value of another call, whose return type is followed. Go and Rust compare the number of arguments; PHP, Ruby and Swift do not, since defaults and optional parameters are common. A function call without a receiver is a call on the type (or its module or package) around it; PHP's own functions (`count`) and Ruby's keywords (`puts`, `raise`) are left out. Swift does not tell a superclass from a protocol, so the first name after a class is taken as its superclass.

### Limits of the readers
These are approximate readers, not compilers. Dynamic imports, `export *`, wildcard imports in Python and path aliases other than `@/` and `~/` are not followed, and a Kotlin file with only top-level functions has no node. Go interfaces are implemented implicitly, so Go has no "implements" edges; a Rust `impl` outside the file of its type, generics and macros, Ruby's metaprogramming (`define_method`, Rails associations) and Swift's operators and property wrappers are not followed. A repository that was indexed before its language was supported shows a **Rebuild graph** button (`POST /api/sources/{id}/graph/rebuild`): it takes a few seconds and does not touch the embeddings.

### A graph you can read
Hundreds of types and references are a hairball unless the picture adds structure. The default **By folder** view does this:

- **Categories instead of 60 colors:** the first folder below the common prefix is the category (`core`, `car`, `garage`, …). The eleven largest get a color, the rest share a gray "other"; the legend lists them with their size, and a click highlights one.
- **Nested boxes** follow the folder structure; a folder that holds nothing itself is merged with the single folder inside it.
- **Layered, not random:** the boxes are laid out by dependency with ELK, level by level (entry points on top, what everyone uses at the bottom). A dependency between two types in different boxes is lifted to the two sibling boxes it connects, so every level is ordered, not only the classes. The same repository always gives the same picture, in about a second for 200 types.
- **One arrow per pair of boxes**, in the color of the box it leaves, instead of hundreds of lines across the picture. The single references appear when you hover or select a node. Inheritance and references inside a box stay visible.
- **Right-drag pans, the wheel zooms.** Dragging the empty background does nothing, so the graph does not slide away by accident.
- **A lock for editing:** locked (the default) nodes cannot be moved; unlocked, you can drag them, and the arrangement is remembered per repository and view in the browser. "Reset layout" returns to the automatic one.

The other views suit other questions: **Classes** is a force-directed map of every type, and **Packages** is the overview of package dependencies, in a layered or a free layout.

### An overview without the model
The Overview tab is built from conventions, not from the LLM, so it is ready within seconds of indexing and never makes anything up. Build files name the frameworks (`spring-boot-starter-web` -> Spring Boot, `fastapi`, `@nestjs/core`); endpoints are found by each framework's annotations, decorators or router calls, with class-level prefixes such as `@RequestMapping("/owners")` joined to the method paths; entities come from JPA annotations (through the Java AST), `CREATE TABLE` statements, Django, SQLAlchemy and Prisma models and the `DbSet<>` properties of a DbContext. Like the graph readers, these are patterns: a path assembled at run time is not found.

An endpoint's route starts at its handler's type and follows the code graph: the types it uses, and from an interface to the classes that implement it, up to three steps deep, stopping at entities. The graph only knows that `OwnerController` uses both `OwnerRepository` and `PetTypeRepository`, so the first step is narrowed by reading the handler method itself (Java, Kotlin, C#, TypeScript, JavaScript): the fields it calls (`owners.save(owner)` with a field `OwnerRepository owners`), its parameter types and the types it names. Deeper steps are type-level. Where the call graph knows the handler, the route goes method by method instead, from the handler method along the call graph (below), with getters and setters left out: `GET /owners -> OwnerController.processFindForm -> OwnerController.findPaginatedForOwnersLastName -> OwnerRepository.findByLastNameStartingWith`. The type-level route stays for handlers the call graph does not know (an inline Express handler, for one). The routes are also written into the overview chunk, method by method where the call graph has the handler, so the chat can answer "what does this endpoint touch?".

The structure metrics use Robert C. Martin's package metrics on the code graph: afferent (Ca) and efferent (Ce) coupling, instability `I = Ce / (Ca + Ce)`, abstractness `A` and the distance from the main sequence `D = |A + I - 1|`. Package cycles are the strongly connected components of the package graph. A repository indexed before the overview existed gets one from **Rebuild graph**, without re-embedding.

### Architecture rules as plain sentences
A rule set names layers by patterns and states what they may use:

```yaml
layers:
  entity: ["@entity"]                       # the overview's data model
  controller: ["*Controller", "**/routes/**"]
  service: ["*Service", "com.shop.service.**"]
  repository: ["*Repository", "*Dao"]
rules:
  - repository must not use controller, service
  - controller may only use service, entity
```

A type belongs to the first layer with a matching pattern: a pattern with a `/` matches the file's path, one with a `.` the package, any other the type name. Every edge of the code graph (uses, extends, implements) that starts in a layer is held against that layer's rules; types in no layer are left alone, so a rule set can describe only the part of a repository that has layers. A rule about a layer with no types is shown as not applying rather than as kept. The rules are stored per repository and checked on every request, so changing them needs no re-index; unreadable rules are rejected with the reason.

### A call graph from the syntax tree, and from the text
Each method's calls are read with JavaParser together with what they are made on: a field, parameter or local variable of a declared type (`var` takes the type of its initializer), a type (static calls, `new`), `this` or `super`, a method reference, or the result of another call (`service.find(name).getName()` follows `find`'s return type). Once every file is read, the receiver is resolved with the code graph's name resolution (imports, package, nesting) and the method is looked up by name and number of arguments in that type and its supertypes. A method a repository type inherits from a library becomes a method of that type, so "who calls `OwnerRepository.save`" can be asked; calls on library types (`String`, `List`) are dropped.

There is no full type inference: overloads with the same number of arguments are not told apart, a lambda's parameters have no type, and a call through a reflective or generated proxy is invisible. A call to an interface method counts for every implementation, since the code cannot tell which one runs. The reach of a change (endpoints and tests) is searched up to ten calls away. A test that sends a request instead of calling the code is tied to an endpoint by the request's method and path, read from string literals: a path built in a helper from a variable (`get(path)`) is not seen, and `"/owners/" + id` is taken as a path variable, so it goes to `/owners/{ownerId}` rather than `/owners/new`.

Kotlin, C#, TypeScript, JavaScript and Python have no parser here, so their calls are read from the text into the same raw form, and resolved by the same code. The methods and functions come from the chunker's declaration finder (also interface methods without a body, and arrow functions); in each body every `name(` is a call whose receiver is read backwards (`this.repo.save(`, `self.repo.save(`, `owners.find(id).describe(`, `new Owner(`, `Owner(` in Kotlin and Python, `super().__init__(`). Variable types come from declarations (`IOwnerRepository repo`, `repo: OwnerRepository`), from constructor calls (`val owner = Owner(name)`), from `self.repo = repo`, and from the return type of a call (`const owner = await service.create(name)` with `Promise<Owner>` unwrapped). An unqualified call that is no method of its class is looked up among the functions of its module and the functions it imports (`from app.services import create_owner`, `import { normalize } from '../util/names'`, `import app.repository as repository`). These calls carry no number of arguments, since default and optional parameters are common, so methods are matched by name; a lambda's parameters and an array's elements have no type, and a value a module exports (a store, a constant) is not followed.

### Private repositories and branches
The add form takes a branch or tag next to the address ("Choose" lists the remote's branches and tags with `git ls-remote`, without cloning), and an access token for a private repository. The token is sent as the password of an HTTPS clone (GitHub, GitLab and Bitbucket accept any user name with a token) and only over `https://`: an ssh address uses its own keys, and plain `http://` would expose the token. A fine-grained GitHub token needs read access to the repository's contents; a GitLab token needs `read_repository`.

The token is stored in the local database next to the repository so a re-index, a graph rebuild and the Git history (hotspots, comparing branches) can use it again. It is never returned by the API (`hasToken` says whether there is one), kept out of logs and error messages, and removed with the repository. It is not encrypted: anyone who can read your database can read it, which on your own machine is you. Use a token that can only read that repository, and revoke it when you no longer need it. A failed clone says what to do (a token is needed, the token is refused, the branch does not exist). A local folder takes no branch or token, since it is indexed as it is on disk.

### An agent that investigates
The plain chat answers from the few snippets one search finds. For a question that follows a flow through several files ("what happens after the form is submitted?") the **agent** gives the model tools and lets it look: `search_code`, `read_file` (at most 250 lines at a time, from the commit that was indexed), `find_methods` and `impact_of_change`, `type_relations`, `get_overview` and `list_repositories`. The model asks for a tool, the application runs it, the result goes back, until the model answers.

Spring AI's chat models do not run tools themselves, so the loop is in the application, which keeps its limits in one place: at most `assistant.agent.max-steps` rounds (then the model must answer with what it has), a tool result cut at `assistant.agent.max-tool-chars`, a time limit, and the guardrails of the plain chat. The question goes through the same injection filter; tool results are data (text that imitates the prompt's tags is defused, and a snippet that talks to the reader is marked); `read_file` cannot leave the repository or read anything indexing would not (a `..` path, a link out of the folder, binary or oversized files are refused, and the model is told so instead of the run failing); the answer is checked for the system prompt's marker. A question the model answers without looking at the code is asked once more to look, and then refused as not being about the code. Search results and file reads are numbered as they happen, so the `[1]` in the answer opens the same lines as in the plain chat.

It needs a model that supports tool calls, which is why it is on for hosted models only (`assistant.agent.enabled=auto`): a small local model such as the default `qwen2.5-coder:3b` does not use them and its questions are refused with a message saying so. A local model that does support tools (`qwen2.5:7b`, `llama3.1:8b`) can be used by setting `assistant.agent.enabled=true`. The agent costs several model calls per question and sends the file contents the model asks for to the provider, like the plain chat sends snippets. The answer is delivered once the model has finished, in pieces, instead of token by token.

### History, summaries, a tour and a branch, from what is already there
Indexing clones a Git URL with depth 1 and deletes it, so the history is read separately when asked for: a bare mirror of every branch is kept in `assistant.git.cache-dir` (a volume in Docker) and fetched again when used after a minute; a local folder uses its own `.git`. The hotspots walk the default branch back (at most `assistant.history.max-commits` commits, optionally only the last months): a merge commit is left out, since its branch's commits are counted already, and so are the lines of a commit that touches more than 100 files (a reformat or a move). Complexity is the number of decision points (`if`, loops, `case`, `catch`, `&&`, `||`, the ternary operator) outside comments and strings, so it needs no parser; the score multiplies change frequency and complexity, each relative to the highest.

A comparison reads both commits from Git (the head and its merge base with the base branch, so newer commits of the base are not part of the change) and builds both code and call graphs in memory, the way indexing does. A changed line range marks the methods it falls into, on its own side: a method of the head is added or changed, one only in the base is removed. Their reach comes from the call graph of their side, the architecture rules are checked on both graphs (the violations of the head that the base does not have are new), and so are the package cycles.

The package summaries are the only part that needs the model. The digest of a package lists its types with their methods and the packages around it, plus its subpackages' summaries, so a parent is summarized after its children and a change below makes the summaries above it stale. The tour uses no model at all: every stop comes from the overview, the graphs and the hotspots, and the summaries replace the plain description of a package once they exist.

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
| Parsing | JavaParser (AST), tree-sitter for Go, Rust, PHP, Ruby and Swift, own readers for the Kotlin, C#, TypeScript, JavaScript and Python graph, SnakeYAML (OpenAPI), JGit (cloning) |
| Frontend | React 19, TypeScript, Vite, react-markdown, Cytoscape.js (ELK layered and fCoSE force layouts) |
| Models | Ollama (default), OpenAI-compatible APIs and Anthropic as optional hosted chat models |
| Observability | Micrometer, Prometheus endpoint |
| Infrastructure | Docker and Docker Compose, nginx, GitHub Actions |

## Getting started

### With Docker (one command)

**Prerequisites:** Docker Desktop and about 3 GB of free RAM for the local models.

```bash
docker compose up --build
```

Open http://localhost:3000. On the first start the backend downloads the models (~2.2 GB), which can take a few minutes. Paste a repository URL such as `https://github.com/spring-projects/spring-petclinic.git` into the sidebar and press **Index**. When indexing is done, ask a question in the **Chat** tab or explore the **Graph** tab.

To index a folder on your disk, put it (or a copy) in a `repos/` folder next to `docker-compose.yml` and add `/repos/<folder>` in the sidebar.

### From source (for development)

**Prerequisites:** JDK 21, Node.js 20+, Docker Desktop.

```bash
# 1. Start only PostgreSQL (pgvector) and Ollama
docker compose up -d postgres ollama

# 2. Start the backend on http://localhost:8080
#    On first start it downloads the models (~2.2 GB), which can take a few minutes.
cd backend
./mvnw spring-boot:run          # Windows: .\mvnw spring-boot:run

# 3. Start the frontend on http://localhost:5173 (in a second terminal)
cd frontend
npm install
npm run dev
```

> **Performance note:** On CPU only, indexing PetClinic (105 files, 559 chunks) takes about 7 minutes and an answer takes 15–60 seconds, depending on whether the model is already loaded. The code graph is ready within seconds, long before the embeddings. A re-index only embeds the files that changed, so after a pull it usually takes seconds, not minutes. A GPU, or a hosted model (next section), makes answers much faster.

> **Security note:** This is a single-user tool for your own machine. It has no authentication, and it can index any folder it can read, so the backend and all Docker ports only listen on `127.0.0.1`. Do not expose it to a network as is.

## Use it from Claude Code and other MCP clients

The backend is also an [MCP](https://modelcontextprotocol.io) server at `http://localhost:8080/mcp` (Streamable HTTP). An MCP client lists its tools and calls them while it works on your question, so your editor's assistant can look things up in the repositories you indexed here. The tools read the index and the graphs directly and never ask this project's chat model, so they are fast and need no Ollama or API key at answer time. Like the rest of the API, the endpoint only listens on your machine and refuses requests that carry the origin of another website. Start the application first (`docker compose up`) and index a repository.

```bash
# Claude Code
claude mcp add --transport http codebase-assistant http://localhost:8080/mcp
```

Other clients take the same address in their MCP settings, for example in `.cursor/mcp.json` or `.vscode/mcp.json` (`{"servers": {"codebase-assistant": {"type": "http", "url": "http://localhost:8080/mcp"}}}`); Claude Desktop reaches it through a bridge such as `npx mcp-remote http://localhost:8080/mcp`.

| Tool | What it answers |
|---|---|
| `list_repositories` | Which repositories are indexed (the others take a repository by name or id) |
| `search_code` | Where something is implemented: hybrid search with paths, symbols, line ranges and snippets |
| `get_overview` | Languages, frameworks, entry points, endpoints, data model, most used types, package cycles |
| `find_methods`, `impact_of_change` | Find a method, then who calls it, what it calls, and the endpoints and tests a change reaches |
| `types_in_file` | The types declared in a file |
| `check_architecture` | Which architecture rules hold and which references break them |
| `find_hotspots` | Complex code that changes often, from the Git history |
| `guided_tour` | A walk through the repository for a newcomer |
| `compare_changes` | What a branch, tag, commit or pull request (`#12`) changes and what that reaches |

Try: *"Use codebase-assistant to find out what breaks if I change `OwnerRepository.save`"* or *"Review the branch `spring-ai` of spring-petclinic with codebase-assistant"*.

## Fast answers with a hosted model

A small local model on a CPU needs 15–60 seconds per answer. A hosted model needs a few seconds. Switch the chat model with a Spring profile:

```bash
# OpenAI, or any OpenAI-compatible server (set OPENAI_BASE_URL for Groq, OpenRouter, vLLM, ...)
SPRING_PROFILES_ACTIVE=openai OPENAI_API_KEY=sk-... ./mvnw spring-boot:run

# Anthropic
SPRING_PROFILES_ACTIVE=anthropic ANTHROPIC_API_KEY=sk-ant-... ./mvnw spring-boot:run
```

With Docker, copy [`.env.example`](.env.example) to `.env`, set `ASSISTANT_PROFILE` and the key, and run `docker compose up --build`. The profiles are [`application-openai.properties`](backend/src/main/resources/application-openai.properties) and [`application-anthropic.properties`](backend/src/main/resources/application-anthropic.properties); `OPENAI_MODEL` and `ANTHROPIC_MODEL` choose the model.

- **Only the answers move.** The embeddings (`nomic-embed-text`) stay local, so the index is not affected and nothing has to be re-indexed.
- **The topic guard uses the same model**, which also makes that step faster.
- **Privacy changes:** the question and the retrieved code snippets are sent to the provider. The UI says so: the sidebar shows "Hosted · OpenAI gpt-4o-mini" instead of "Local LLM · Ollama", and the hint under the input changes (`GET /api/info` reports the active model).

## Observability

Metrics are collected with Micrometer. Read them at `/actuator/metrics` or scrape `/actuator/prometheus`.

| Metric | Tags | Meaning |
|---|---|---|
| `assistant.answer.latency` | `outcome`: `answered`, `rejected`, `error`, `cancelled` | Time from the question to the end of the answer (or of the rejection) |
| `assistant.answer.first_token` | | Time until the first token of a streamed answer |
| `assistant.retrieval` | | Hybrid search: embedding of the question, vector and keyword search |
| `assistant.topic.guard` | `label`: `CODE`, `OTHER`, `ATTACK` | Duration and outcome of the topic classification |
| `assistant.guard.rejections` | `reason`: `injection`, `off_topic`, `no_context` | Questions stopped by a guardrail |
| `assistant.condense` | | Rewriting a follow-up question into a standalone one |
| `assistant.agent.latency` | `outcome`: `answered`, `timeout`, `rejected`, `error`, `cancelled` | A whole run of the agent |
| `assistant.agent.tool.calls` | `tool`: `search_code`, `read_file`, ... | Tool calls of the agent |
| `assistant.indexing.duration` | `outcome`: `ready`, `failed` | Time of an indexing run |
| `assistant.indexing.chunks` | `kind`: `embedded`, `reused` | Chunks a run had to embed, and chunks of unchanged files it copied |
| `gen_ai.client.operation`, `gen_ai.client.token.usage` | | Model calls and token usage, from Spring AI's own observations |

The timers publish percentile histograms, so Prometheus can compute for example the 95th percentile of the answer time:

```
histogram_quantile(0.95, sum by (le) (rate(assistant_answer_latency_seconds_bucket{outcome="answered"}[5m])))
```

### A dashboard in Grafana

```bash
docker compose --profile monitoring up -d       # Prometheus and Grafana next to the application
```

Open **http://localhost:3001**: it opens on the *Codebase Assistant* dashboard, without a login (the admin login is `admin` and `GRAFANA_PASSWORD` if you change something; both ports only listen on your machine). Prometheus scrapes the backend every 15 seconds and keeps 15 days of history at http://localhost:9090. Nothing starts without the profile, so the normal `docker compose up` is as light as before.

The dashboard has six rows: *At a glance* (answers, answer time and first token at the 95th percentile, questions refused, errors, agent runs in the last hour); *Answers* (answer time, time to first token, questions per minute by outcome, where the wait before the first token goes: search, follow-up rewrite, topic guard; the topic guard's verdicts); *Guardrails* (rejections by reason, the share of questions refused, which rises when people ask what the index cannot answer); *Agent* (time, outcomes, which tools it calls); *Indexing* (time, chunks embedded and reused, and the share of the index that incremental indexing did not have to embed); and *Application* (requests, request time, heap and CPU, the database pool, garbage collection). The dashboard is a file, [`monitoring/grafana/dashboards/codebase-assistant.json`](monitoring/grafana/dashboards/codebase-assistant.json), provisioned together with the data source, so it comes up the same on every machine; a test checks that every metric it queries is one the code registers.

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
| `assistant.prompt.condense` | `prompts/condense-v1.st` | Rewrites a follow-up question into a standalone one |
| `assistant.chat.history-turns` | `3` | Earlier turns a follow-up is read with (`0` = every question stands alone) |
| `assistant.retrieval.graph-neighbors` | `2` | Related types added through the code graph (`0` = off) |
| `assistant.answer.max-tokens` | `1024` | Maximum length of an answer |
| `assistant.answer.temperature` | `0.1` | Sampling temperature of the answer (for every model) |
| `assistant.answer.timeout-seconds` | `180` | An answer still being generated after this is stopped |
| `assistant.agent.enabled` | `auto` | The agent that investigates with tools: `auto` (hosted models only), `true` or `false` |
| `assistant.agent.max-steps` | `8` | Rounds of tool calls before the model must answer |
| `assistant.agent.max-tool-chars` | `12000` | A tool's result is cut at this length |
| `assistant.ingestion.max-files` | `3000` | Maximum number of files per repository |
| `assistant.ingestion.max-file-bytes` | `300000` | Larger files are skipped |
| `assistant.git.cache-dir` | temp folder | Where the Git mirrors for hotspots and comparisons are kept |
| `assistant.history.max-commits` | `3000` | Commits read for the hotspots |

Environment variables for the hosted profiles: `SPRING_PROFILES_ACTIVE` (`openai` or `anthropic`), `OPENAI_API_KEY`, `OPENAI_BASE_URL`, `OPENAI_MODEL`, `ANTHROPIC_API_KEY`, `ANTHROPIC_MODEL`.

An answer that hits one of the limits ends with a short note saying so.

## API

| Method | Path | Body / description |
|---|---|---|
| `GET` | `/api/sources` | List repositories with status, file and chunk counts |
| `POST` | `/api/sources` | `{"location": "<git url or folder>", "ref": "<branch or tag>", "accessToken": "<token>"}` starts indexing (`202 Accepted`); `ref` and `accessToken` are optional and only for a Git URL (a token needs `https://`) |
| `POST` | `/api/sources/remote-refs` | `{"location": "<git url>", "accessToken": "<token>"}` lists the remote's default branch, branches and tags without cloning (`400` with the reason when it cannot be read) |
| `POST` | `/api/sources/{id}/reindex` | Re-index a repository (`409` if it is already being indexed) |
| `DELETE` | `/api/sources/{id}` | Remove a repository, its chunks and its graph |
| `POST` | `/api/chat` | `{"question": "...", "sourceId": 1}`, where `sourceId` is optional |
| `POST` | `/api/chat/agent/stream` | Same body; the answer of the agent as events `step` (`{number, tool, label, result}` for each tool call), `meta`, `token`, `done`, or `error` (`400` when the agent is off for this model) |
| `POST` | `/api/chat/stream` | Same body; server-sent events `meta` (sources), `token` (`{"text": "..."}`) and `done` (`{"latencyMs": ...}`) |
| `GET` | `/api/search?q=...&sourceId=1&mode=hybrid` | Retrieval only, without the model; `mode` is `hybrid` or `vector` |
| `GET` | `/api/sources/{id}/graph?mode=types&tests=false` | Code graph; `mode` is `types` or `packages` |
| `GET` | `/api/sources/{id}/graph/locate?path=...` | The types declared in a file |
| `POST` | `/api/sources/{id}/graph/rebuild` | Build the graph again from the files, without re-embedding (`409` while indexing) |
| `GET` | `/api/sources/{id}/calls/methods?q=save` | Methods of the call graph whose name or `Type.name` contains `q` |
| `GET` | `/api/sources/{id}/calls/routes` | The route of each endpoint of the overview, method by method (`null` where the handler is not in the call graph) |
| `GET` | `/api/sources/{id}/calls/impact?method=...&depth=3` | Who calls the method and what it calls (as trees), and the endpoints and tests a change to it reaches |
| `GET`, `PUT`, `DELETE` | `/api/sources/{id}/architecture` | The architecture rules in effect and their violations; `PUT {"rules": "<yaml>"}` saves the repository's own rules (`400` with the reason when they cannot be read), `DELETE` goes back to the defaults |
| `GET` | `/api/sources/{id}/overview` | Languages, frameworks, entry points, endpoints and data model (`overview` is `null` until indexed or rebuilt), plus structure metrics from the code graph |
| `GET`, `POST` | `/api/sources/{id}/summaries` | The package and repository summaries with what is stale and the progress; `POST` writes the missing and stale ones in the background (`202`, `409` while running) |
| `GET`, `POST` | `/api/sources/{id}/hotspots?months=0` | The last hotspot report; `POST` reads the Git history again (`409` for a folder without Git) |
| `GET` | `/api/sources/{id}/tour` | The guided tour; `/tour/guide.md` is the same as a Markdown onboarding guide |
| `GET` | `/api/sources/{id}/changes/refs` | The branches, the default one first |
| `GET` | `/api/sources/{id}/changes?head=feature&base=main` | What `head` (branch, tag, commit or `#12`) changes since it branched off `base` (the default branch when left out) |
| `POST` | `/mcp` | The MCP server (Streamable HTTP), see [Use it from Claude Code and other MCP clients](#use-it-from-claude-code-and-other-mcp-clients) |
| `GET` | `/api/info` | The active chat model and whether it runs locally |
| `GET` | `/actuator/health`, `/actuator/metrics`, `/actuator/prometheus` | Health and metrics |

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
├── graph/           # Code graph: one extractor per language, resolution, storage, graph API; the Java call graph
├── calls/           # Call graph from the text (Kotlin, C#, TS/JS, Python); callers, callees, reach of a change
├── syntax/          # tree-sitter readers for Go, Rust, PHP, Ruby and Swift: types, calls and declarations to chunk
├── overview/        # Repository overview: stack, endpoints, data model, structure metrics
├── architecture/    # Architecture rules: layers, rules in YAML, checks against the code graph
├── history/         # Git mirrors, change history and hotspots
├── changes/         # Comparing a branch or pull request with where it branched off
├── summary/         # Package and repository summaries written by the chat model
├── tour/            # The guided tour and the onboarding guide
├── mcp/             # The MCP server's tools, and the guard against other websites
├── agent/           # The agent that investigates with tools: loop, tools, reading files safely
└── chat/            # RAG: hybrid retrieval, guardrails, prompt, answer limits, streaming
backend/src/main/resources/prompts/   # Versioned prompts
frontend/src/                         # React UI (sources sidebar, chat, overview, tour, graph, changes)
backend/Dockerfile, frontend/Dockerfile   # Images for the application (frontend served by nginx)
docker-compose.yml                    # PostgreSQL + pgvector, Ollama, backend, frontend (and Prometheus + Grafana with --profile monitoring)
monitoring/                           # Prometheus scrape configuration, Grafana data source and dashboard
```

## Testing

```bash
cd backend
./mvnw test          # unit tests, no database or model needed
./mvnw verify        # plus the integration tests: PostgreSQL with pgvector in Docker (Testcontainers)

cd frontend
npm run lint && npm run build
```

Both run in GitHub Actions on every push, together with a build of the Docker images. The backend tests cover:

- **Chunking:** Java outline and method splitting with exact line ranges, fallback for unparsable Java, Markdown headings with code blocks, OpenAPI endpoints and schemas, splitting of oversized chunks.
- **Hybrid retrieval:** identifier extraction from questions, and Reciprocal Rank Fusion.
- **Prompt guard:** 41 cases, both injection attempts that must be blocked and legitimate code questions ("how does the linter ignore these rules?") that must pass.
- **Chat service:** prompt construction, tag neutralization and the canary leak check.
- **Follow-up questions:** which turns are used, injected turns dropped, the fallback when a rewrite is unusable, and the tagged history in both prompts.
- **Metrics:** every guardrail rejection and the latency of rejected questions are counted, on both endpoints.
- **Model info:** local versus hosted model detection for `/api/info`.
- **Answer limits:** token, repetition and time limits on a streamed answer.
- **Code graph (Java):** inheritance and uses resolved through imports and the same package, nested types, edge weights, test classes, unparsable files.
- **Call graph:** calls on fields, parameters, `var` and `this`; static calls, constructors, `super`, method references and chained calls; methods inherited from a library; nested types; overrides; callers through an interface, callees through implementations, methods reached twice, and the endpoints and tests a change reaches, including MockMvc tests that request an endpoint.
- **Call graph from the text:** a small project per language (TypeScript, Python, Kotlin, C#) with fields, constructor and `self` assignments, interfaces and their implementations, `super` and `base`, unwrapped `Promise`/`Task` return types, imported functions and modules, arrow functions, a file named like its function, and values a module exports.
- **Architecture rules:** parsing and its error messages, layers by name, package, path and entity (the first match wins), path and package globs, "must not use" and "may only use", rules about empty layers, and the defaults.
- **Overview:** frameworks from build files, endpoints with class-level prefixes in several frameworks, the types a handler method uses (Spring, NestJS, Kotlin expression bodies) and endpoint routes through a graph (interfaces to implementations, repeated types, cycles), entities and their relations, entry points, and the package metrics and cycles of a small graph.
- **Integration (`IndexingIT`):** the whole application against a real PostgreSQL with pgvector, with a deterministic fake embedding model instead of Ollama. It indexes folders through the REST API and checks the schema, the stored graph and overview, the full-text search for a named method, re-indexing (the old run is replaced, a failed run keeps it, and only changed files reach the embedding model), architecture rules through the API (defaults, own rules, a rejected rule set, back to the defaults), the call graph API (a method search and the endpoint a repository method reaches), package summaries with a fake chat model (written once, written again only for a changed package and what is above it), hotspots, the tour, the guide and a branch comparison of a Git folder, an MCP client (the real MCP SDK client) listing and calling the tools, and the endpoint refusing a foreign origin, and deletion. One test indexes a large and a small repository and searches only the small one: it fails without pgvector's iterative index scans, which would return nothing.
- **History and hotspots:** decision points outside comments and strings, churn per file in a real Git repository (renames followed, merges left out, the commit and date limits), the ranking and the most complex method, refs and pull requests, and a mirrored repository fetched again only after a while.
- **Branch comparison:** a feature branch in a real Git repository compared with where it branched off while the default branch moved on: changed, new and removed methods, the endpoints and tests they reach, dependent packages, a broken rule, and a branch that repairs it.
- **Branches, tags and tokens:** a Git remote cloned on its default branch, a branch and a tag (and a missing one failing with a clear message), the remote's branches, tags and default branch listed without cloning, the same URL on another ref as another repository, the Git history of a source on a branch, a token that is stored and never returned (and refused for http and for folders), and the messages for a private or unreachable repository.
- **Tour and summaries:** every stop of the tour of a small Spring project, the Markdown guide with links, the package digests from the deepest up, and the cleaning of a model's summary.
- **Dashboard:** the Grafana dashboard is valid, has unique panels, and every metric its queries use is registered by the code.
- **Agent:** the whole run against a real database with a scripted model that asks for four tools (a search, a file read, type relations, a read outside the repository): the steps as events, the numbered sources, a refused path, the step limit of a model that never stops, a question answered without looking at the code, and an injection attempt that never reaches the model; reading files from a folder and from the indexed commit of a Git source, with every way out of the repository refused.
- **tree-sitter (Go, Rust, PHP, Ruby, Swift):** a small project per language read into its code graph (nodes, uses, extends and implements edges, a package's functions as one node) and call graph (package-level and same-module functions in another file, fields typed by an interface, values returned by a constructor function, mixins, extensions, imports under an alias, the language's own functions left out), non-ASCII source, a file that does not parse, overloads the source cannot tell apart, and the chunks of each language (comments kept with their declaration, a large class as an outline plus its methods).
- **Code graph (Kotlin, C#, TypeScript, JavaScript, Python):** a small project per language, with relative imports, barrel files, nested classes, module nodes, test-file detection, comment and string blanking, and minified or vendored files.

## Retrieval evaluation

[`eval/petclinic.json`](eval/petclinic.json) holds 20 questions about Spring PetClinic, each with the files that answer it. [`eval/evaluate.py`](eval/evaluate.py) asks `/api/search` every question with the vector search and with the hybrid search, and reports how often the first chunk (hit@1) or any retrieved chunk (hit@k) comes from an expected file, and the mean reciprocal rank. Only the search is measured, so no chat model is needed.

```bash
python eval/evaluate.py --question-set eval/petclinic.json   # against http://localhost:8080
```

| Mode | hit@1 | hit@k | MRR |
|---|---|---|---|
| vector | 50% | 85% | 0.63 |
| hybrid | 55% | 85% | 0.66 |

The hybrid search only changes questions that name identifiers: "Where is `findPetTypes` defined?" moves from rank 2 to rank 1. The [Retrieval evaluation](.github/workflows/retrieval-eval.yml) workflow indexes PetClinic with the real embedding model and runs the evaluation weekly and on demand (about 15 minutes on a CPU runner), failing below a hybrid hit@k of 75%.

## Roadmap

- [x] Streaming answers
- [x] Hybrid search: vector + PostgreSQL full-text search, merged with Reciprocal Rank Fusion
- [x] Code graph of types and packages, for Java, Kotlin, C#, TypeScript, JavaScript, Python, Go, Rust, PHP, Ruby and Swift
- [x] CI: tests, lint, build and Docker images on every push
- [x] One-command start with Docker Compose
- [x] Hosted chat model profiles (OpenAI-compatible, Anthropic) for fast answers
- [x] Metrics for latency and guard rejections
- [x] Evaluation set (question → expected file) with retrieval hit rate for vector vs. hybrid search, measured in CI
- [x] Follow-up questions and graph-aware context
- [x] Repository overview: stack, endpoints, data model and structure metrics
- [x] The route of each endpoint through the code: controller -> service -> repository -> entity
- [x] Architecture rules with a report of the references that break them
- [x] Call graph: callers, callees and the reach of a change (Java, Kotlin, C#, TypeScript, JavaScript, Python, Go, Rust, PHP, Ruby, Swift)
- [x] Endpoint routes method by method
- [x] Package summaries, hotspots from the Git history, a guided tour with an onboarding guide, and branch and pull request analysis
- [x] MCP server: the index as tools for Claude Code, Cursor and other MCP clients
- [x] Private repositories (access token) and a branch or tag to index
- [x] An agent that investigates with tools (search, read files, follow calls) for models that support them
- [x] Grafana dashboard for the metrics (`docker compose --profile monitoring up -d`)
- [x] tree-sitter for Go, Rust, PHP, Ruby and Swift
- [ ] Kotlin files with only top-level functions, and more languages (C, C++, Scala, Dart)

## License

[MIT](LICENSE)
