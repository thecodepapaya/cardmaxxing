# Project notes

Last updated: 2026-12-25

Conclusions from idea, context and brainstorming sessions. Skim these to get up to speed, or hand them to an agent as context.

## Index

| Note | What it holds |
|---|---|
| [product-scope.md](product-scope.md) | What the app does, and the backlog of feature ideas |
| [system-design.md](system-design.md) | Mermaid diagrams of the whole system, build and release, the nightly pipeline, card discovery, SMS parsing and sender admission |
| [architecture.md](architecture.md) | How the system is put together, and why, including "Any bank, any card" (P34 to P41) |
| [decisions.md](decisions.md) | What is decided (D1 to D100), what is only proposed (P1 to P44, P46), what is still open (Q1 to Q25) |
| [existing-apps.md](existing-apps.md) | Apps that already cover parts of this, and the gap |
| [user-cards.md](user-cards.md) | The cards the user holds (product names only), which seed the catalog; every other card comes from `discover`. Not sensitive; stays in the repo (decisions.md D69) |

Binding contracts between components are not notes: they live in [docs/specs/](../specs/README.md).

## Conventions

- One note per topic, not per session. Update the existing note when a conclusion changes.
- Record conclusions and the reasons for them, not the discussion that led there.
- Every note starts with a "Last updated" date.
- A choice is only "decided" when the user has said so. Recommendations go under "proposed" in [decisions.md](decisions.md).
- Add a new note to the index above.
- Keep these notes current. A change to the project is not finished until the notes match it.
