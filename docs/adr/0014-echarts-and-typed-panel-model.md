# 0014 — ECharts behind an own typed panel model

**Status:** accepted (2026-09-19)

## Context
Spike 0.2a compared ECharts, uPlot and Chart.js (see `docs/spikes/0.2a-compose-html.md`) and proved ECharts inside
Compose HTML.

## Decision
- The chart library is Apache ECharts, wrapped in a `Chart` composable with minimal Kotlin `external` declarations
  (options passed as JSON). Nothing outside the `web` chart layer references ECharts.
- Dashboard documents use Ikken's **own typed panel model** (series color mapping, legend position/visibility, axes,
  stacking…), mapped to ECharts options by the `web` module. No raw library options in documents.

## Consequences
- Documents are library-independent and fully validatable; every new chart option must be added to the model
  (`contracts/02-dashboard-schema.md`).
- Bundle cost ~370 KB gzipped for the full ECharts build; tree-shaking via `echarts/core` from Kotlin/JS is unverified
  and can be evaluated later.
