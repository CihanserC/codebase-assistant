---
version: 1
slug: "frontend-src-app-tsx"
primary_target: "frontend/src/App.tsx"
related_targets: ["frontend/src/index.css","frontend/src/components/ChatPanel.tsx","frontend/src/components/GraphPanel.tsx","frontend/src/components/SourcesPanel.tsx"]
---

# Surface: Codebase Assistant app (chat + graph)

Scope: the whole single-page app in `frontend/` (sources rail, chat view, graph view). Visitor mode: Operate.
Audience and job: a developer entering an unfamiliar repository, asking questions and moving between answers and the code map for long sessions.
Constraints: every feature and English copy preserved; light and dark not mandatory but kept where cheap.
Memorable moment: a folder category is the same coloured route bullet in the source row, the graph box and the legend, so the eye follows a "line" from an answer into the map.
Open: none.

## Direction contract

THESIS: The codebase signed like a transit system: each folder category is a line with its own colour and lettered bullet, and the UI is wayfinding signage. Refuses the category default of a grey/dark chat app with one violet accent and rounded cards.

OWN-WORLD: White ground and a cool grey rail (#f1f1ef), a solid black sign band as the shell header, enamel-flat line colours (green #00933c, blue #0039a6, orange #ff6319, red #ee352e, purple #b933ad, yellow #fccc0a, lime #6cbe45, brown #996633, grey #a7a9ac) used only for categories, selection and state. Archivo grotesk, semi-condensed uppercase labels; JetBrains Mono for paths and code. Round bullets, 4–6px radii, black primary buttons, hairline rules, a 3px black rule heading tables. 8px module. Dark theme inverts ground to near-black, band stays black with a white rule.

STORY: The developer sees which repository and scope they are asking, reads a cited answer, follows a numbered black disc to its source row, and jumps from a category bullet into the graph where the same colour marks the folder box.

FIRST VIEWPORT: 60px black band: product name, Chat/Graph tabs with white underline bar, scope as a route bullet + repository name, New chat. 312px grey rail: add repository (input + black Index), repository plates (selected flooded in its line colour, indexing with black progress bar, failed with red stamp), model status at foot. Main: 880px answer column, user question as a black sign panel, answer prose 16px, sources table under a 3px black rule with citation disc, category bullet, mono path, symbol, match tag, score. Composer with 2px black border at the bottom; primary action Send/Index in black.

FORM: Transit Standards Manual (1970 NYC Transit graphic standards), position 5 of 7 on the ordered list; seed:2100178f33e4755d. Signature move: folder categories as lettered route bullets shared by sources, graph boxes and legend; raises: fixed name plates, stamped states, colour-flood selection, one 8px module, mono live readout in the graph.

FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance
