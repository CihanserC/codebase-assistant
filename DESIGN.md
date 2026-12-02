---
name: Codebase Assistant
description: Ask a repository questions and follow the answer into its code map, signed like a transit system.
colors:
  ink: "#111111"
  on-ink: "#ffffff"
  on-ink-muted: "#b9b9b4"
  band: "#111111"
  on-band: "#ffffff"
  band-muted: "#a8a8a3"
  ground: "#ffffff"
  rail: "#f1f1ef"
  surface: "#f7f7f5"
  rule: "#e2e2de"
  rule-strong: "#c4c4bf"
  text: "#111111"
  muted: "#5a5a56"
  signal-yellow: "#fccc0a"
  focus: "#111111"
  danger: "#c8221a"
  warn: "#b35900"
  ok: "#00933c"
  dark-ground: "#121211"
  dark-rail: "#1a1a19"
  dark-surface: "#1f1f1d"
  dark-rule: "#2d2d2a"
  dark-rule-strong: "#45453f"
  dark-text: "#f2f2ee"
  dark-muted: "#a6a69f"
  dark-ink: "#f2f2ee"
  dark-on-ink: "#111111"
  dark-on-ink-muted: "#4a4a46"
  dark-band: "#000000"
  dark-focus: "#f2f2ee"
  dark-danger: "#ff6b5e"
  dark-warn: "#ffa94d"
  line-green: "#00933c"
  line-blue: "#0039a6"
  line-orange: "#ff6319"
  line-purple: "#b933ad"
  line-red: "#ee352e"
  line-grey: "#808183"
  line-cyan: "#00add0"
  line-brown: "#996633"
  line-lime: "#6cbe45"
  line-magenta: "#e5007e"
  line-slate: "#4d5357"
  line-other: "#a7a9ac"
typography:
  display:
    fontFamily: "Archivo, system-ui, sans-serif"
    fontSize: "32px"
    fontWeight: 800
    lineHeight: 1.15
    letterSpacing: "-0.025em"
  headline:
    fontFamily: "Archivo, system-ui, sans-serif"
    fontSize: "22px"
    fontWeight: 800
    letterSpacing: "-0.01em"
  title:
    fontFamily: "Archivo, system-ui, sans-serif"
    fontSize: "17px"
    fontWeight: 800
    letterSpacing: "-0.01em"
  body:
    fontFamily: "Archivo, system-ui, sans-serif"
    fontSize: "15px"
    fontWeight: 400
    lineHeight: 1.55
    fontFeature: "\"tnum\" 1"
  reading:
    fontFamily: "Archivo, system-ui, sans-serif"
    fontSize: "16px"
    fontWeight: 400
    lineHeight: 1.62
  control:
    fontFamily: "Archivo, system-ui, sans-serif"
    fontSize: "13.5px"
    fontWeight: 700
  label:
    fontFamily: "Archivo, system-ui, sans-serif"
    fontSize: "12px"
    fontWeight: 700
    letterSpacing: "0.04em"
  stamp:
    fontFamily: "Archivo, system-ui, sans-serif"
    fontSize: "11px"
    fontWeight: 800
    lineHeight: 1.4
    letterSpacing: "0.04em"
  mono:
    fontFamily: "JetBrains Mono, Consolas, ui-monospace, monospace"
    fontSize: "13px"
    fontWeight: 400
    lineHeight: 1.6
  mono-path:
    fontFamily: "JetBrains Mono, Consolas, ui-monospace, monospace"
    fontSize: "12.5px"
    fontWeight: 600
rounded:
  hair: "2px"
  xs: "3px"
  sm: "4px"
  md: "6px"
  pill: "10px"
  full: "50%"
spacing:
  "1": "4px"
  "2": "8px"
  "3": "12px"
  "4": "16px"
  "6": "24px"
  "8": "32px"
  "10": "40px"
components:
  button-primary:
    backgroundColor: "{colors.ink}"
    textColor: "{colors.on-ink}"
    typography: "{typography.control}"
    rounded: "{rounded.sm}"
    padding: "0 16px"
    height: "38px"
  button-primary-hover:
    backgroundColor: "#3c3c3c"
  button-danger:
    backgroundColor: "{colors.danger}"
    textColor: "#ffffff"
    rounded: "{rounded.sm}"
  button-ghost:
    backgroundColor: "{colors.ground}"
    textColor: "{colors.text}"
    rounded: "{rounded.sm}"
    padding: "6px 12px"
  button-ghost-hover:
    backgroundColor: "{colors.ink}"
    textColor: "{colors.on-ink}"
  button-band:
    backgroundColor: "{colors.on-band}"
    textColor: "{colors.ink}"
    typography: "{typography.control}"
    rounded: "{rounded.sm}"
    padding: "7px 14px"
  button-band-hover:
    backgroundColor: "{colors.signal-yellow}"
  button-icon:
    textColor: "{colors.muted}"
    rounded: "{rounded.sm}"
    padding: "5px"
  button-icon-hover:
    backgroundColor: "{colors.rail}"
    textColor: "{colors.text}"
  input:
    backgroundColor: "{colors.ground}"
    textColor: "{colors.text}"
    rounded: "{rounded.sm}"
    padding: "8px 12px"
  composer:
    backgroundColor: "{colors.ground}"
    rounded: "{rounded.md}"
    padding: "7px 7px 7px 16px"
    width: "880px"
  band:
    backgroundColor: "{colors.band}"
    textColor: "{colors.on-band}"
    padding: "0 20px"
    height: "56px"
  view-tab:
    textColor: "{colors.band-muted}"
    padding: "0 14px"
  view-tab-active:
    textColor: "{colors.on-band}"
  repository-plate:
    backgroundColor: "{colors.ground}"
    textColor: "{colors.text}"
    rounded: "{rounded.md}"
    padding: "10px 12px"
  repository-plate-selected:
    backgroundColor: "{colors.ink}"
    textColor: "{colors.on-ink}"
  question-sign:
    backgroundColor: "{colors.ink}"
    textColor: "{colors.on-ink}"
    rounded: "{rounded.md}"
    padding: "12px 18px"
  route-bullet:
    rounded: "{rounded.full}"
    size: "24px"
  route-bullet-small:
    rounded: "{rounded.full}"
    size: "20px"
  bullet-ink:
    backgroundColor: "{colors.ink}"
    textColor: "{colors.on-ink}"
    rounded: "{rounded.full}"
    size: "24px"
  citation-disc:
    backgroundColor: "{colors.ink}"
    textColor: "{colors.on-ink}"
    rounded: "{rounded.pill}"
    height: "20px"
    padding: "0 5px"
  citation-disc-hover:
    backgroundColor: "{colors.signal-yellow}"
    textColor: "{colors.ink}"
  stamp:
    textColor: "{colors.text}"
    typography: "{typography.stamp}"
    rounded: "{rounded.xs}"
    padding: "1px 6px"
  segmented-active:
    backgroundColor: "{colors.ink}"
    textColor: "{colors.on-ink}"
    rounded: "{rounded.xs}"
    padding: "4px 10px"
  chip:
    textColor: "{colors.muted}"
    rounded: "{rounded.sm}"
    padding: "4px 9px"
  chip-checked:
    textColor: "{colors.text}"
  graph-card:
    backgroundColor: "{colors.ground}"
    rounded: "{rounded.md}"
    width: "300px"
  graph-card-header:
    backgroundColor: "{colors.band}"
    textColor: "{colors.on-band}"
    padding: "12px 10px 12px 14px"
  legend-row-active:
    backgroundColor: "{colors.signal-yellow}"
    textColor: "{colors.ink}"
    rounded: "{rounded.sm}"
---

# Design System: Codebase Assistant

## Overview

**Creative North Star: "The Transit Standards Manual"**

Codebase Assistant is signed like a city transit system. A solid black sign band runs across the top as the shell, the working ground is plain white with a cool grey rail beside it, and the only saturated colour belongs to folder categories, drawn as flat enamel "line" colours in lettered round route bullets. The same category is the same bullet in an answer's source row, in the graph's folder box and in the graph legend, so the eye can follow one line from a cited answer into the code map. Everything else is ink and paper: black primary buttons, hairline rules, a 3px black rule heading every table, tracked uppercase labels like a sign's header.

The density is that of a working instrument for long reading sessions. Type is a single grotesk (Archivo) with heavy weights for signs and a plain 15–16px reading body; JetBrains Mono carries paths, line numbers, scores and the graph's live readout. Ink does the actions; signal yellow marks what is selected, found or answering a click. States stamp themselves onto the thing they happened to (a bordered uppercase stamp: FAILED, STOPPED, OFF TOPIC) rather than replacing it.

The system is flat. Depth appears only where a panel floats over the graph canvas. The dark theme inverts the ground to near-black and the ink to near-white while the band stays pure black and the line colours stay exactly the same.

**Key Characteristics:**
- Black sign band shell (56px) with white type and a white underline bar on the active tab.
- White ground, grey rail (#f1f1ef), hairline rules; 3px ink rule over every table-like list.
- Flat enamel line colours, reserved for folder categories and drawn as lettered round bullets.
- Ink for every primary action and for selection floods; signal yellow for selected, matched and just-cited.
- Archivo for everything spoken, JetBrains Mono for everything read off the code.
- Stamped states, not disappearing ones.

## Colors

Ink on paper, one black band, and a transit-map set of flat line colours that only folder categories may wear.

### Primary
- **Sign Ink** (ink): the colour of every primary action (Index, Ask), the question sign, selected repository plates, active segmented options, citation discs, score bars and progress bars. Flips to near-white in dark (dark-ink) so actions always read as the strongest contrast on the ground.
- **Sign Band** (band): the shell header and the header of the graph detail card. Pure black in dark (dark-band) so it stays a band even on a near-black ground.

### Secondary
- **Signal Yellow** (signal-yellow): selection and discovery only. Hover on the band's New chat button, hover on citation discs, the active legend row, the unlocked graph lock, the underlay behind selected and search-matched graph nodes, the flash on a source row a citation just opened, and text selection. Always carries ink (#111111) lettering, in both themes.
- **Focus Ink** (focus, dark-focus): the 2px focus outline and the 25–28% focus halo around inputs and the composer, in ink (#111111, #f2f2ee in dark). Blue and yellow belong to lines and selection, so focus takes neither; on the band it turns Signal Yellow.

### Tertiary: the line colours
Flat enamel hues assigned to folder categories in order of size, largest first (ties alphabetical): line-green, line-blue, line-orange, line-purple, line-red, line-grey, line-cyan, line-brown, line-lime, line-magenta, line-slate. A repository with up to eleven categories uses all eleven; with more, the ten largest keep their colours and the rest merge into "other", which wears line-other (Transit Grey). Lettering on a bullet is ink (#111111) on the light lines (grey, lime, cyan, orange, other grey) and white on the rest. In the graph a line colour rings each node (3px border on a white stop), tints its folder box (6–9% fill, 4px solid border at the top level, dashed and lighter below) and colours the bundled arrows between boxes.

### Status
- **Danger Red** (danger, dark-danger): FAILED stamps, the confirm-delete icon button (border plus 10% tint), the Stop button, error text, blocked-injection stamps.
- **Caution Amber** (warn, dark-warn): OFF TOPIC stamps, cycle warnings (2px border), test nodes in the graph (dotted border), the hosted-model pulse.
- **Go Green** (ok): the local-model pulse dot. It is the same hex as line-green, which is also the green in the logo mark.

### Neutral
- **Paper** (ground / dark-ground): the main working ground for chat and graph, inputs and floating graph panels.
- **Rail Grey** (rail / dark-rail): the repositories sidebar, row hover, open source rows, inline code.
- **Snippet Grey** (surface / dark-surface): code blocks, the snippet toolbar, the graph's inspect panel.
- **Hairline** (rule / dark-rule): row dividers, panel borders, track of progress and score bars.
- **Strong Hairline** (rule-strong / dark-rule-strong): input borders, toolbar and chip borders, the graph's 24px dot grid, scrollbar thumbs.
- **Text** (text / dark-text) and **Muted** (muted / dark-muted): body copy and secondary copy. Muted is the default for metadata, counts, hints and labels.
- **On-Ink Muted** (on-ink-muted / dark-on-ink-muted): metadata on an ink-flooded plate or question sign.
- **Band Muted** (band-muted): inactive tabs and the scope label on the band.

### Named Rules
**The Lines Belong to Folders Rule.** Line colours mark folder categories and nothing else. Repositories and scopes are places, not lines: their bullets are ink, and a selected repository plate floods in ink, never in a line colour.

**The Ink Acts, Yellow Answers Rule.** Every action is ink; signal yellow is the response to the person (selected, matched, unlocked, just cited, hovered on a sign). Yellow never labels a primary action at rest.

**The Same Line Everywhere Rule.** A category's colour and letter are computed once per repository and shared by the source rows, the graph boxes and the legend; a category never changes colour between views.

## Typography

**Display Font:** Archivo (with system-ui, sans-serif), self-hosted variable woff2, weights 100–900 and widths 62–125%
**Body Font:** Archivo
**Label/Mono Font:** JetBrains Mono (with Consolas, ui-monospace, monospace), self-hosted variable woff2, weights 100–800

**Character:** One grotesk speaks in two registers, heavy (700–800) for signs, plain (400–600) for reading; the mono is the voice of the code itself. Numbers are tabular throughout (`font-variant-numeric: tabular-nums` on body).

### Hierarchy
- **Display** (800, 32px, 1.15, -0.025em; 26px under 760px): the empty-chat heading, max 24ch, balanced wrap.
- **Headline** (800, 22px, -0.01em): the graph's empty and error states.
- **Title** (800, 17px): the product name on the band, answer markdown headings; 16px/800 for the graph card title.
- **Body** (400, 15px, 1.55): the root size for the whole interface.
- **Reading** (400, 16px, 1.62): answer prose, max 72ch; questions are set 16px/600 on the ink sign.
- **Control** (700, 13.5–14.5px): buttons and tabs; view tabs 14.5px, Send 14px, Index and New chat 13.5px, ghost and segmented buttons 13px/600.
- **Label** (700, 12px, 80% width, 0.04em, uppercase): section labels (ADD A REPOSITORY, REPOSITORIES, SOURCES, LINES IN …), the example titles of the directory board (12px/800).
- **Stamp** (800, 11px, 80% width, 0.04em, uppercase, 1.4): state stamps.
- **Mono** (400, 13px, 1.6): code and pre; 12.5px/600 for source paths (folder part muted), 12px for scores, timings, the answer meta line and the graph readout, 11.5px for counts.

### Named Rules
**The Sign Voice Rule.** Uppercase only appears semi-condensed (font-stretch 80%), tracked at 0.04em and heavy (700–800) at 10.5–12px, as on a sign header: section labels, stamps, match badges, edge kinds. The one large exception is the 26px/800 title over a top-level folder box in the graph, which must stay readable with the whole map in view. Never uppercase body or button text.

**The Code Speaks Mono Rule.** Anything read off the repository (paths, line numbers, symbols in the card, scores, elapsed time, prompt version, the graph readout) is JetBrains Mono; everything the interface says is Archivo.

## Layout

A fixed app shell: a 56px band row over a two-column layout, a 304px rail and the working area (`grid-template-columns: 304px minmax(0, 1fr)`), filling 100vh. The rail stacks the add form, the repository plates and a footer with the model status, gapped 24px, padded 24px 16px 14px.

The chat is a single centred column, max 880px, padded 32px; questions sit right-aligned up to 80% width, answers run full width with prose capped at 72ch. Exchanges are separated by 40px. The composer is pinned to the bottom under a hairline, sharing the 880px column. Source snippets indent 60px to line up under the path.

The graph fills the working area over a dot grid of 1px Strong Hairline dots every 24px (three 8px modules). Its controls float: the toolbar top-left at 16px, the detail card top-right (300px wide), the legend bottom-left, the mono readout bottom-right. With the card open the toolbar wraps beside it rather than under it.

Spacing is built on a 4px step with an 8px module: 4, 8, 12, 16, 24, 32, 40px recur as gaps and paddings. Controls use tighter optical values (5–7px, 9–10px, 14px) inside that module.

Responsive: under 960px the graph hint hides. Under 760px the shell fills the dynamic viewport (100dvh) and the chat or graph owns everything below the band; the band wraps with the scope row below a 16% white rule, brand text hides behind the logo, tabs take 48px touch height, and a Repositories button in the band (icon only under 400px) opens the rail as a drawer over the main area, which closes on a choice or on Escape. Gutters drop to 16px, the directory board collapses to two columns, symbols, folder paths and the composer hint hide (a cited file name shortens at its end instead), and the graph card docks to the bottom as a sheet (max 55% height).

## Elevation & Depth

Flat by default. Surfaces separate by tone (white ground, grey rail, snippet grey) and by hairline rules, never by shadow. A single shadow exists, and it is structural: it lifts the panels that float over the graph canvas (toolbar, legend, detail card) so they read above the map.

### Shadow Vocabulary
- **Float** (`box-shadow: 0 2px 10px rgba(17,17,17,0.08), 0 1px 2px rgba(17,17,17,0.06)`; dark `0 2px 12px rgba(0,0,0,0.45), 0 1px 2px rgba(0,0,0,0.4)`): graph toolbar, graph legend, graph detail card only.

Focus halos (`0 0 0 3px` of focus ink at 25–28%) are rings, not elevation.

### Named Rules
**The Only Floats Float Rule.** A shadow means the panel sits over the graph canvas. Plates, cards, the composer and the question sign in the document flow stay flat and use borders.

## Shapes

Gently squared signage. Controls take a 4px radius, plates and panels 6px, small tags 3px, bars 2px. The route bullet is the one true circle (24px, 20px small) and the logo is a bullet too; citation discs are 20px pills (10px radius) so two-digit numbers fit. Borders carry weight: 1px hairlines for structure, 2px ink for the composer, hint card and stamps, 3px ink rule over the sources table and the directory board, 4px underline bar under the active tab. A file with no category is a hollow stop: a 20px circle with a 2px Strong Hairline ring. In the graph a node is a rounded white station ringed in its line colour; kind is coded by silhouette (rounded rectangle class, ellipse interface, hexagon enum, diamond record, tag annotation, cut rectangle module).

## Components

### Buttons
Tactile signage: heavy labels, square-ish corners, colour change only, no lift.
- **Shape:** gently squared (4px).
- **Primary (Index, Ask/Send):** ink fill, on-ink text, 13.5–14px/700. Send is 38px high with 0 16px 0 12px padding. Hover mixes 18% of the ground into the ink (`color-mix(in srgb, ink 82%, ground)`). Disabled drops to 0.4 opacity.
- **Stop:** the Send button turns Danger Red with ground-coloured text (white in light, near-black in dark) while an answer streams.
- **Band button (New chat):** white on the black band, ink text, 7px 14px; hover turns Signal Yellow; disabled 0.35.
- **Ghost (Explain, Open on GitHub, Show in graph):** paper fill, 1px ink border, 6px 12px, 13px/600; hover floods ink with on-ink text.
- **Icon button:** transparent, muted, 5px padding; hover fills rail and darkens to text. The confirm-delete state is a danger border with a 10% danger tint and bold danger text. On an ink plate it uses on-ink-muted and a 14% on-ink hover.
- **Link button:** bold text, 1px underline offset 3px, thickening to 2px on hover.
- **Focus:** 2px focus outline, offset 2px. On the band it turns Signal Yellow, inset -4px.
- **Motion:** background and colour transitions at 0.15s.

### Chips (graph filters)
- **Style:** 1px Strong Hairline border, 4px radius, 4px 9px, 13px/600 muted, with a native checkbox tinted ink.
- **State:** checked chips take an ink border and text colour; focus shows the focus ring around the whole chip.

### Segmented control (graph views, direction, depth)
A 2px-padded track with a Strong Hairline border; options are muted 13px/600, the active option floods ink with on-ink text (3px inner radius). A small variant runs 12px with 3px 9px padding.

### Cards / Containers
- **Repository plate:** 1px hairline, 6px radius, paper fill, 10px 12px padding. Same facts in the same order every time: ink bullet with the repository's letter, bold name, muted meta line (files · chunks · age), re-index and remove at top right. Hover strengthens the border. Selected floods the plate in ink (the bullet inverts, meta goes on-ink-muted). Indexing adds a 4px indeterminate ink progress bar; failure adds a danger stamp.
- **Graph detail card:** 300px floating panel, 6px radius, Strong Hairline border, Float shadow; a black band header with an uppercase kind badge and a 16px/800 title, then facts and actions at 12px 14px.
- **Hint card:** 2px ink border, 6px radius, 14px 16px.
- **Inspect panel:** snippet-grey fill, hairline, 4px radius, 10px padding.

### Inputs / Fields
- **Style:** paper fill, 1px Strong Hairline border, 4px radius, 8px 12px, muted placeholder.
- **Focus:** border turns ink, plus a 3px focus halo at 25%.
- **Composer:** a 2px ink box, 6px radius, the textarea borderless inside it at 15.5px; focus-within adds the 28% focus halo.
- **Graph search:** an inline field with a search icon, Strong Hairline border, ink border and halo on focus.

### Navigation
- **The band:** black, 56px, the logo bullet and product name (17px/800), then the Chat and Graph tabs (14.5px/700, icon + word). Inactive tabs are band-muted, hover goes white, the active tab gets a white 4px bottom bar. The scope sits beside them as "Asking" / "Map of" plus a white disc bullet and the repository name. Under 760px the scope row wraps below a faint white rule.

### Route Bullet (signature)
The system's emblem. A 24px circle (20px small) with one heavy letter (13px/800; 11px small). Line bullets carry the category's line colour with ink or white lettering per the light-line set; ink bullets name repositories and scopes and invert to a white disc on the band and on an ink plate. A file with no category shows a hollow stop. A repository shows the lines that serve it as a strip of 16px bullets (largest first, "+n" past eight on a plate, six on the band; hidden on the band under 760px), under its facts on the plate and beside its name in the band scope. With one repository in scope, the empty chat lists its lines as a board (bullet, folder, type count in mono, arrow); a row opens the graph with that category highlighted.

### Sources table and citation discs
Answers end in a sources list under a 3px ink rule, headed by a SOURCES label and count. Each row (min 42px) reads: citation number as an ink disc, the category's small route bullet, the mono path (truncated from the left so the file name survives, folder muted), the line range, the symbol (muted), an uppercase match badge, and a mono score with a 44px ink score bar. Rows hover and open to the rail colour; the open row shows the snippet in a hairline frame with a snippet-grey toolbar. Inline citation discs match the row numbers, raise 2px, and turn Signal Yellow on hover; the cited row flashes yellow and settles over 1.4s.

### Stamps
A bordered uppercase stamp (2px currentColor border, 3px radius, 11px/800, 80% width, 0.04em) that marks a state on the thing it happened to: FAILED on a plate (danger), STOPPED and ERROR on an answer, guardrail outcomes on a blocked answer (danger for injection, warn for off-topic). On an ink plate the stamp turns on-ink.

### Graph canvas
White stations ringed 3px in the line colour, 14px/500 Archivo labels below on a 75% paper backing (about 11px on screen at a typical fitted zoom; package nodes 15px/600). Folder titles sit on a patch of ground so bundled arrows do not cut through them. Folder boxes tint in the line colour; top-level boxes carry 26px/800 uppercase titles above them. Plain references are muted at 32% opacity; extends is solid ink with a hollow arrow, implements dashed ink with a hollow arrow; bundled arrows between boxes take the source category's colour at 80%. Selected node: 4px ink border on a Signal Yellow underlay at 85%. Search match: 3px ink border on a 70% yellow underlay. Hover dims everything unconnected to 12% and strengthens the node's own edges to ink. Test types wear a dotted amber border.

## Do's and Don'ts

### Do:
- **Do** give every folder category its line colour and letter from the shared palette, in the same order (largest category first), so the bullet in a source row matches the graph box and the legend.
- **Do** use ink (#111111 light, #f2f2ee dark) for every primary action and for selection floods, including selected repository plates.
- **Do** use Signal Yellow (#fccc0a) with ink lettering for selected, matched, unlocked and just-cited states. It is never a line colour.
- **Do** put a 3px ink rule over any table-like list (sources, the example directory board) and 1px hairlines between its rows.
- **Do** mark states with a stamp on the affected element (FAILED, STOPPED, OFF TOPIC) and keep the element in place.
- **Do** set paths, line numbers, scores and timings in JetBrains Mono, and labels in semi-condensed uppercase Archivo at 11–12px.
- **Do** keep transitions at 0.15s for colour and 0.2–0.22s with `cubic-bezier(0.22, 1, 0.36, 1)` for movement, and drop all motion under `prefers-reduced-motion`.

### Don't:
- **Don't** use a line colour for anything that is not a folder category: not for repositories, buttons, links, or a selection flood.
- **Don't** add shadows to anything that does not float over the graph canvas.
- **Don't** introduce a second accent hue for actions; actions are ink.
- **Don't** let a state replace its element; a failed repository stays a plate with a stamp on it.
- **Don't** change a line colour between light and dark themes; only the neutrals and status colours shift.
