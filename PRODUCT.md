# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

## Users

Developers entering an unfamiliar codebase: someone who just joined a team, inherited a service, or has to change a repository they did not write. They work in long sessions, moving back and forth between asking questions and looking at how the code is structured, and they need to trust what they read enough to act on it.

## Product Purpose

Codebase Assistant indexes a Git repository or local folder and lets the developer ask questions about it in plain language. Answers are grounded in retrieved code, cite the exact files and line ranges they came from, and link into a dependency graph of the code. Success means the developer builds a correct mental model of an unknown codebase faster than by reading it file by file.

## Positioning

The code map is the differentiator: chat and an interactive dependency graph live in one tool and point at each other. A cited source jumps to its type in the graph ("Show in graph"), and a node in the graph can be explained by the assistant ("Explain"). The graph covers Java, Kotlin, C#, TypeScript, JavaScript and Python, as a layered folder diagram (categories, nested folder boxes, one arrow per pair of boxes), a class view, a package view, or a force-directed map.

## Operating Context

- Self-hosted with `docker compose up --build`; the frontend is a single-page React app served by nginx, talking to a Spring Boot backend.
- Answers come from a local LLM via Ollama by default; a hosted chat model (OpenAI-compatible or Anthropic) is optional. Embeddings and the index always stay local.
- Indexing runs in the background with live progress; answers stream token by token over server-sent events, with sources shown before the first token.

## Capabilities and Constraints

Must be preserved exactly (redesign changes the look and layout, not function):

- Add a repository by Git URL or local folder; list, re-index and delete repositories; live indexing progress; scope questions to one repository or all.
- Streaming chat with stop, retry, copy, new chat; chat history kept in the browser.
- Sources per answer: file path, line range, symbol, score, and whether found by meaning, by name, or both; clickable `[n]` citations opening the snippet with line numbers; "Open on GitHub/GitLab"; "Show in graph".
- Guardrail outcomes (blocked injection, off-topic, not found) shown as distinct answer states; prompt version and model reported per answer.
- Code graph: Classes / By folder / Packages views, force-directed alternative, search, extends / implements / uses filters, tests toggle, dependency direction and depth, cycle detection, fullscreen, lock, right-drag pan, "Explain" on a node.
- Terminology: repository, chunk, source, citation, index / indexing, graph, type, module, package.

Interface copy stays in English.

## Brand Commitments

- Product name: Codebase Assistant.
- The existing logo, colours and themes are not binding; light and dark themes are not a hard requirement.

## Evidence on Hand

- `docs/screenshot.jpg`, `docs/graph.jpg`, `docs/demo.gif`, `docs/demo.mp4`: the current UI against Spring PetClinic.
- No users, testimonials, benchmarks or adoption figures exist; none may be invented.

## Product Principles

1. Every claim is traceable: an answer is only as good as the file and line it points to, so sources are first-class content, never a footnote.
2. Chat and map are one instrument: moving between a question and the structure it touches must be one action in either direction.
3. Built for long reading sessions: code, paths and symbols are read closely and for hours; legibility beats decoration.
4. Honest states: indexing, streaming, stopped, blocked, off-topic and not-found are different situations and look different.
