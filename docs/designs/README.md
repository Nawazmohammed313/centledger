# Designs — centledger

## Source — Creative Edition (primary)

The dashboard design lives in Figma. The **Creative Edition** is the
primary design reference:

- **Figma file (Creative Edition):** [Portfolio Dashboards — Creative Edition](https://www.figma.com/design/FBEvMPzevFP2onNqQLT1qz) (fileKey `FBEvMPzevFP2onNqQLT1qz`)

The earlier edition is kept as a reference:

- **Figma file (earlier edition):** [Portfolio Dashboards — ledgerflow, meterflow, centledger](https://www.figma.com/design/WVL3tofXfwrW1su0IsWdMS) (fileKey `WVL3tofXfwrW1su0IsWdMS`)

The Figma files are the source of truth for the design. This folder
holds only exports of them, for readers who do not have Figma access.

## Exports in this folder

### Creative Edition (primary) — export pending

- `figma-creative-centledger.png` — **not in this folder yet
  (pending re-export)**. Target path:
  `docs/designs/figma-creative-centledger.png`.

The centledger creative dashboard is page 03 of the Creative Edition
Figma file linked above (dark premium dashboard with gradient hero,
KPI cards, bar chart, donut, live stream, tenant switcher, and
dunning timeline). The export could **not** be downloaded yet: the
Figma Starter plan hit its MCP tool-call limit while the export was
being made. Re-export page 03 once the limit resets and add the PNG
at the target path above, then update this README with its size and
dimensions and a description of what it shows. Do **not** substitute
another project's PNG, and do not create a placeholder image — a
missing export, stated plainly, is better than a wrong one.

Until that export lands, the React UI in `frontend/` follows the
Creative Edition direction (dark premium theme, gradient hero, KPI
cards, charts) as seen in the sibling projects' creative exports,
without claiming pixel-perfect parity with the Figma frames — and the
tenant switcher and dunning timeline in the UI are the working
features, not a copy of the Figma frame.

### Earlier edition

- [`figma-centledger.png`](figma-centledger.png)
  — 66,564 bytes, 1440 × 1804 px, exported December 2026.
  MD5 `455e71e2250a60d1165227a88904b399`.

What the PNG shows:

- The centledger Overview dashboard as a desktop frame: Tenants 3 (RLS
  enforced), ledger chain Valid (hash chain verified), dunning queue 2
  (+1d / +3d / +7d), and recent activity (a matched invoice, a trialing
  subscription, a Stripe webhook processed once).
- The same overview as a mobile frame: cards stacked vertically, nav
  collapsed to a menu.

## How to view them

Open a PNG in any image viewer, or open it on GitHub from the repo
root (`docs/designs/figma-centledger.png`). For the editable design
and any other frames, open the Figma files linked above.

## What these are not

These PNGs are Figma design exports. They are **not** screenshots of
the running product — the values in the frames are the synthetic demo
data used by the design, and the live UI is the Next.js app in
`frontend/` (see the main README).

## Keeping the exports current

If the Figma designs change later, re-export the affected frames and
replace the PNG in this folder. Do not leave a stale export in place:
an export that no longer matches the Figma file is worse than no
export, because it silently misdescribes the design. When replacing
a file, update the size / dimensions noted above in this README.
