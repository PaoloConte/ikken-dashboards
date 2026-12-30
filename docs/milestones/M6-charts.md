# M6 — Charts

**Reads:** `contracts/02-dashboard-schema.md` §5, `contracts/07-ui-foundations.md` §1 (data palette, themes) + §3
(chart and table styling), ADR 0014, `docs/spikes/0.2a-compose-html.md` (ECharts interop proven there; the `dynamic`
compiler crash), the Findings of `milestones/M5-viewer.md` (panel frame, `DataGrid`, formats, view state) and the
existing `web/` + `e2e/` code.

## Goal
`line` and `bar` panels are drawn as charts from the own typed panel model; nothing outside the chart layer knows
ECharts. The "charts are coming" table fallback disappears.

## Scope
- **Chart layer** in `web` (`ikken.web.chart`): ECharts 6.1.0 from npm behind one `Chart` composable with minimal
  `external` declarations (options built as plain JS objects from Kotlin; no `dynamic` composable parameters).
  Evaluate importing only the needed parts (`echarts/core` + line, bar, grid, legend, tooltip, dataset/axis
  components, canvas renderer) and record the measured bundle size before / after; keep the smaller one if it works.
  Lifecycle: init once per panel, `setOption` on data / option / theme change, `resize` through `ResizeObserver`,
  `dispose` on removal; no leaks when switching tabs (verify).
- **Model → chart mapping** (pure Kotlin, unit-testable without a browser where possible — put the pure part in
  `shared` or a `web` common source set only if tests can actually run there; otherwise cover it through e2e and say
  so): `x`, `y[]`, `series` (long form: exactly one `y`; pivot by series value), `labels`, `stacked` (bars stacked;
  lines as stacked areas), `legend.show` / `position` (top, bottom, left, right), `colors` (palette name or hex),
  `x_axis.label`, `y_axis.label / min / max / format`. X axis kind inferred from the result column type: date /
  datetime → time axis, otherwise category. Nulls are gaps. Series order is stable (by name); unmapped series take
  palette colours in a stable order by series name, so colours do not change when data changes.
- **Result-shape problems** are panel errors with a clear message naming the column: `x` / `y` / `series` column
  missing from the result, non-numeric `y`. Same wording will later be reused by the MCP render tool (`02` §6.3), so
  produce them from one function.
- **Data palette**: fix the exact values of the named colours `blue, orange, green, pink, purple, yellow, red, teal`
  as design tokens for light and dark; they must be distinguishable from each other and have sufficient contrast
  against both panel surfaces (compute and record the contrast ratios; consider common colour-vision deficiencies).
  Hex colours from documents are used as they are.
- **Styling** per `07` §3: horizontal gridlines only, no axis lines, muted tick labels in the UI font, lines ≈1.5 px,
  soft area fill only when stacked, bars with square corners and a small gap, legend with round markers, our own
  tooltip card (all series at the hovered x, values formatted with the panel's `y_axis.format`, time in the user's
  timezone and language), compact axis numbers (`12.4K`, `4.4M`) localised through `Intl`. Time axis labels and
  tooltips use the **preference timezone** (ECharts works in the browser's zone: verify how to render a different zone
  correctly and record the approach). Live re-theme when the theme changes. `prefers-reduced-motion` disables chart
  animation. Charts expose title / description to assistive technology (`07` §8).
- **Number format fix** (M5 open point): an unformatted number must not turn a year into `2,026`. Add
  `grouping: true | false` (default `true`) to the `number` format in the document model, validation and both
  renderers (table + chart); document it in contract-facing Findings. Integer result columns without any `format`
  keep grouping (counts read better), so authors set `grouping: false` for years / ids.
- Remove the table fallback and its catalog strings.

## e2e
Against the real database fixtures: line (time axis), bar (category axis), stacked bar, stacked area, long-form
`series`, wide-form multiple `y`, colour mapping by palette name and hex, legend positions and hidden legend, axis
min / max / labels, currency / percent formats in tooltip and axis in `en` and `it`, nulls as gaps, empty result,
result-shape errors, time axis in a preference timezone different from the browser's, theme switch re-themes without
reload, resize when the sidebar collapses and at 390 px, tab switching does not leak chart instances. Assert through
the chart's accessible description and through ECharts' instance API exposed for tests only in a way that does not
ship a global in production (decide and record), plus screenshots. Screenshots of every chart variant in light / dark
at 1440 and 390 px under the scratchpad `m6-shots/`, reviewed and fixed by the implementer.

## Out of scope
New chart types (`stat`, pie…), zoom / brush, annotations, Explore.

## Findings
Recorded on 2026-09-19. **[T]** = asserted by a test (`shared` `ChartDataTest` / `DashboardDocumentTest`, e2e `ChartsTest`
on real PostgreSQL, real Chrome), **[S]** = read in the source of `echarts` / `zrender` 6.1.0 under `node_modules`
(context7 was not used: the installed source answered every question), **[M]** = measured, **[L]** = looked at in the
screenshots (light / dark, 1440 / 390 px, device pixel ratio 2).

#### Chart layer (`ikken.web.chart`; nothing else names ECharts)
- API: `@Composable Chart(view: ChartView, data: ChartData, title: String, description: String?)`. It builds the option
  (`ChartOption.kt`, plain JS objects), the tooltip card (`ChartTooltip.kt`, DOM), reads the tokens (`ChartTheme.kt`)
  and owns one ECharts instance per composition (`ChartController`): `init` when the element exists **and
  `document.fonts.ready` has resolved** (text measured with the fallback font would keep its widths), `setOption(option,
  notMerge = true)` when view / data / language / time zone / theme change — series carry their name as `id`, so
  ECharts reuses their views and animates from the old shape [S `core/echarts.js` "view will be reused … with
  notMerge"] — `resize()` from a `ResizeObserver` on the element, `dispose()` on removal.
- The Compose HTML part is `ui/ChartFrame.kt`: the element to draw into (`role="img"`, `aria-label` "Line chart:
  <title>", `aria-describedby` → visually hidden text: panel description + "Series: … . X axis from … to …" [T]),
  **the legend and the axis captions as HTML**. Deviation from the scope's import list (no ECharts legend component):
  an HTML legend is sharp, themed by CSS, truncates / scrolls (two rows above or below, a column ≤ 160 px beside) and
  never needs a guessed reserve of plot space; the y caption sits above the plot, left-aligned with the panel
  title, instead of a rotated axis name. The legend is not interactive (no series toggle: not in scope).
- `external` declarations: `init`, `setOption`, `resize`, `dispose`, `ResizeObserver` (`ECharts.kt`, ~25 lines).
- Tick density: the controller sets `splitNumber` from the element's size (one x tick per 88 px, one y tick per
  48 px) and redraws when a resize changes it; `axisLabel.hideOverlap` [S] stays on as a net. Labels are our own
  (`Formats.timeAxisLabel`): year on 1 January, month on a first day, day at midnight, else the time (seconds only when
  not zero); ticks of a higher level use ECharts' `{primary|…}` rich style [S `util/time.js` `leveledFormat`: the
  function's result is a template, `extra.level`]. [T] 3 days → hours + days at 1280 px, days only at 390 px;
  6 months → months. Not tried: 5-minute ranges with real data (the label rule covers seconds).
- The plot lines up with the panel title: `grid.left/right = 12`, `outerBoundsMode: 'same'` — ECharts 6 shrinks the
  grid so that axis labels stay inside those bounds [S `coord/cartesian/GridModel.js`]. [T] at 390 px every text
  shape lies inside the canvas.
- Bars on a time axis get half a step of room at both ends (their outer halves covered the y labels [L]).
- A point between two gaps is drawn by a second, silent series holding only such points (`showSymbol` on the whole
  series drew every point [L]); not in stacks.
- Tooltip: `formatter` returns a DOM element [S `TooltipHTMLContent.setContent`], ours, with the classes of the
  app's popovers; ECharts' own box is made transparent. All series at the hovered x from **our** model (only
  `dataIndex` is taken from ECharts), nulls as "–", stacks listed from the top, values through `y_axis.format`,
  `confine: true` (stays inside the chart; nothing is appended to `<body>`). Text nodes only: series names are data.
- Colors are read at option time from the CSS variables of `<html>`; `ThemeController.dark` is Compose state, so a
  theme change rebuilds the option [T with an emulated `prefers-color-scheme` change, no reload]. zrender parses only
  hex, `rgb()/rgba()/hsl()/hsla()` with commas [S `tool/color.js`] — not `color-mix()` nor `color(srgb …)` — so the
  canvas tokens (`--chart-label`, `--chart-label-strong`, `--chart-grid`, `--chart-pointer`, `--chart-band`) are hex
  values equal to the flattened text / hairline tiers.
- `prefers-reduced-motion` → `animation: false` and no tooltip transition [T]. HiDPI: ECharts uses
  `devicePixelRatio` by default [S]; [T] canvas width = 2 × element width at ratio 2, before and after the sidebar
  collapses.

#### Bundle [M] (`ikken-web.js`, production, bytes raw / gzip)
before M6 1,780,570 / 491,949 · full `echarts` 2,927,314 / 868,855 · **kept: modular 2,324,665 / 673,928**
(+544 KB / +182 KB). Strategy: `web/src/jsMain/resources/echarts.mjs` does the ES imports (`echarts/core`, `LineChart`,
`BarChart`, `GridComponent`, `TooltipComponent`, `CanvasRenderer`) and `use([...])`; Kotlin binds it with
`@JsModule("./echarts.mjs")`. Importing `echarts/core` from Kotlin directly was not tried: Kotlin/JS emits `require`
calls handed to a factory function, which webpack cannot tree-shake.

#### Model → chart mapping: `shared` (`ChartData.kt`, tests run on JVM and JS [T])
`chartData(view, result): Result<ChartData, List<FieldError>>` (itsok, now an `api` dependency of `shared`) and
`seriesColors(names, mapped)`. Choices where `02` is silent:
1. Rows with a null x are left out. Of two rows with the same x and series (long form) the later one counts.
2. Time axes are sorted ascending; category axes keep the query order. Long form: one position per distinct x.
3. Series order: long form by name; wide form in the order of `y` (the document's order is stable already).
4. Unmapped series take, in name order, the palette colors that no mapping uses; the palette starts again after
   eight. A new series can therefore move the colors of the ones after it — "stable by name", as specified; only an
   explicit mapping is stable against that.
5. **Result-shape errors** are `FieldError`s with the path inside the view (`x`, `y[1]`, `series`), codes
   `column_not_in_result` (param `column`) and `column_not_numeric` (`column`, `type`), English texts in
   `FieldErrors`, `en` / `it` in the web catalog; the panel shows "The chart cannot be drawn" + every problem [T].
   The MCP render tool can call the same function. Numeric = `int` / `float` column type.
6. A chart with one series shows no legend whatever `legend.show` says (the title names it) — deviation, to
   keep room for the plot; `legend.position` left / right becomes bottom below 768 px.
7. Lines on a category axis start at the axis ends (`boundaryGap` only for bars). The y axis keeps ECharts' default of
   including zero unless `min` / `max` say otherwise.

#### Preference time zone on the time axis
ECharts computes ticks in the browser's zone or, with `useUTC`, in UTC [S `scale/Time.js`]. Every `datetime` is
converted to the wall clock of the preference zone **written as if it were UTC** (`wallClockMs`, the verified `Intl`
conversion of M5, now with one cached formatter per zone) and the chart runs with `useUTC: true`; labels are formatted
with `timeZone: 'UTC'` on those values, tooltips and the description from the real instants. `date` columns are UTC
midnights, never shifted. [T] preference `Asia/Tokyo`, browser `America/New_York`: tooltip "Mar 1, 2026, 9:00 AM"
for 00:00Z, day ticks exactly at Tokyo's midnights, "12:00 PM" ticks, date axis unshifted. Known limit: at a DST
change the axis shows a one-hour gap or two points on the same x (wall clocks are not monotonic); not tested.

#### Data palette (tokens `--data-*`; WCAG contrast against `--surface` #ffffff / #0f0f10 [M], and against the raised dark surface #18181a in brackets)
| | light | contrast | dark | contrast |
|---|---|---|---|---|
| blue | `#1378f0` | 4.22 | `#187cf4` | 4.77 (4.41) |
| orange | `#f86111` | 3.13 | `#ca5b10` | 4.58 (4.23) |
| green | `#23690d` | 6.78 | `#23ac74` | 6.59 (6.10) |
| pink | `#e65bba` | 3.20 | `#c3399b` | 3.99 (3.70) |
| purple | `#7233bb` | 7.22 | `#724ed8` | 3.46 (3.21) |
| yellow | `#a18c0b` | 3.35 | `#d0a215` | 8.08 (7.48) |
| red | `#b9003d` | 6.71 | `#c81e48` | 3.41 (3.15) |
| teal | `#04a19b` | 3.19 | `#189cb7` | 5.91 (5.47) |

All ≥ 3:1 (WCAG 1.4.11, graphical objects). Found by a search over OKLCH lightness / hue per name with the `dataviz`
skill's validator (Machado 2009 protan / deutan simulation, OKLab ΔE × 100). **Neighbours in palette order** (what
stacks and unmapped series put side by side): worst CVD ΔE 10.4 light / 9.9 dark (target ≥ 8), worst normal-vision ΔE
24.5 / 18.0 (floor 15). **All 28 pairs**: no set of eight passes; worst CVD ΔE 4.2 light (yellow ↔ orange) / 5.6 dark
(teal ↔ pink), worst normal-vision 17.2 light / 12.0 dark (red ↔ pink). Authors who need more than ~4 series
told apart by color alone should map colors explicitly; the tooltip and legend always name the series. Light
"yellow" is a dark gold: a true yellow cannot reach 3:1 on white. Dark yellow is above the validator's lightness
band on purpose (it is the one hue that reads as itself only when light).

#### Number format: `grouping` (contract `02` §5.4 to be updated by the owner)
`format: { kind: number, grouping: false }` — default `true`; `false` is refused for `percent` / `currency`
(`not_allowed_when`) [T]. Table cells and tooltips: `useGrouping: false`; axis ticks: no compact notation either, so
a year stays `2026` [T table]. Without a `format` nothing changed.

#### How tests reach the chart
The chart layer leaves the instance on its element (`element.chart`, removed with the element): no global, nothing
to switch on, but it does ship in production — the e2e tests run the production fat jar, so a development-only hook
could not be tested. Tests read `getOption()`, the axis' `getViewLabels()` (internal API of ECharts, tests only),
`dispatchAction({type: 'showTip'})` + the tooltip DOM, `isDisposed()`. Tab switching [T]: the four instances of the
tab that leaves are disposed, `[_echarts_instance_]` and `canvas` counts stay at four after repeated switching.

#### Changed after looking at the screenshots
Lone-point marks instead of symbols on every point; tick counts from the plot size (390 px showed "12:00 PM · 6:00 AM
· 6:00 AM" with the days hidden); fewer y ticks (48 px); room for the outer bars of a time axis; no legend for a
single series.

#### Open points for the owner
1. HTML legend / captions instead of ECharts' (above); a legend that toggles series is a later option.
2. Single-series legend hidden; left / right legends below the plot under 768 px.
3. The instance on the element ships in production (harmless; the alternative is no instance-level tests).
4. Palette values above — "yellow" in light is gold; all-pairs separation is limited with eight hues.
5. `02` §5.4 (`grouping`), §6.3 (error codes) and `07` "Data palette" (values, "fixed in M6") need the owner's edit.

#### Not done / not verified
- Contracts, `STATUS.md` and the component gallery were not touched. Touch devices (tooltip on tap), Safari, Firefox:
  not tried. 5-minute / sub-minute ranges and DST changes on the axis: not tested. Characters outside Inter's loaded
  subsets may be measured before their font file arrives.
- Two M5 tests of `TimeRangePickerTest` fail when the `e2e` module runs alone and fast, and pass in the clean full
  build (337 tests green): "presets…" when it is the first user of the ClickHouse container — the seed is
  `now() − 3 days` at container start and the query follows within the 10 s truncation step, so "last 3 days" still
  holds that row (observed: `Organic 3`) — and "…keyboard alone…" intermittently at its last assertion. Neither page
  has a chart; not fixed here. When a server does not start within 30 s, `IkkenServer` leaves its process running.
- context7 was not consulted; every ECharts fact above comes from the installed 6.1.0 source or a test.

### Owner decisions (2026-09-19)
- The chart instance left on its element (`element.chart`) for the browser tests may ship in production: accepted.
- Lines are **not** smoothed today (no `smooth` option is set; an earlier reviewer note claiming otherwise was wrong —
  the curves in the screenshots are the seed data). The owner wants smoothing as a per-panel setting: `smooth: true |
  false` on `line` views, default `false`. Added on 2026-09-19 (`LineView.smooth`, ECharts `smooth` + `smoothMonotone: 'x'`; refused on `bar` as an unknown
  field; shared test + browser test).
