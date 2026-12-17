# Mindustry economy agent

An autonomous economy and logistics builder for [Mindustry](https://github.com/Anuken/Mindustry) (Serpulo, v8 / build 160).
It decides **what to build, in what order, and where the belts go**, then builds it with its own builder unit.

It is not greedy: it searches build *sequences*, so it will buy something that pays nothing now (a belt to a far
field, a pneumatic upgrade, a graphite press) because of what it unlocks later. It is also not "mathematically
optimal" – nothing that runs in a game frame budget can claim that – so the project is built to **measure** the gap
instead of asserting it (see [Results](#results)).

```
core/   pure Java 17 library, no game dependency: economy model, planner, layout, router, unit tests
mod/    Mindustry integration: engine adapter, headless benchmark harness, the loadable mod
```

## Quick start

```bash
scripts/fetch-mindustry.sh                  # downloads the v160.8 headless server jar into libs/ (gitignored)
gradle :core:test                           # unit tests (no engine needed)
gradle :core:run --args="60"                # abstract benchmark: 60 random instances, incl. exact-optimum gap
gradle :mod:modJar                          # mod/build/libs/economy-agent.jar -> drop into Mindustry's mods/ folder
# real-engine benchmarks (planner vs baselines on a real map, real alpha, real belts, real drills)
gradle :mod:compileJava && mkdir -p run && cd run
CP=../mod/build/classes/java/main:../core/build/classes/java/main:../libs/server-release.jar
java -Xmx3g -cp $CP econ.mod.EngineBench serpulo/frozenForest 900 200   # [map] [seconds] [start copper] [beam]
java -Xmx3g -cp $CP econ.mod.EngineBench sweep 420,600 100,200          # [horizons] [start copper] [maps]
java -Xmx3g -cp $CP econ.mod.LiveTest serpulo/groundZero 420 2 200      # the real mod code path, paced at 2x real time
java -Xmx3g -cp $CP econ.mod.Latency                                    # drill-to-core delivery latency experiment
```

In game (or server console): `econ on` starts the agent for your team, `econ status`, `econ off`.
`econ on copper lead` restricts it to those resources. The agent never starts by itself.

## Do I accept the Gemini recommendations?

Partly. The decomposition is sound; most of the numbers and the heavy machinery are not what you want here.

| Gemini said | Verdict | Why |
|---|---|---|
| Split into layers: macro economy / build order / spatial placement / routing | **Accept** | This is the architecture used. The layers have different time scales and different solvers; one monolithic search would be hopeless. |
| Rolling-horizon replanning | **Accept** | Used. The planner re-decides after every build from the *observed* core inventory, so model error cannot accumulate. |
| Capacity-aware A* with bridges and junctions | **Accept** | Used: `route/Router.java` (state = cell × incoming direction; junction crossings, bridges of range 4, no U-turns, foreign-belt-injection ban). |
| Calibrate the model against the real game | **Accept, and went further** | The model is checked against the real engine, which changed it (below). |
| Reserve core-perimeter slots, robustness buffers | **Accept** | Router penalises the core perimeter; graphite presses are placed touching the core. |
| Global time-expanded MILP / Benders / Gurobi | **Reject** | Cannot run inside a frame budget (Gemini concedes this itself), needs a commercial solver, and the model is non-convex (build order changes income). An event-driven closed-form model + beam search gets within a fraction of a percent of the exact optimum on instances small enough to solve exactly. |
| NP-hard / PSPACE / EXPTIME classification | **Ignore** | Unproven for this problem and not decision-relevant: it does not tell you what to implement. |
| "15–25 % denser layouts", "titanium conveyor 11/s, basic 4.2/s" | **Don't trust** | Invented or wrong. Measured in the engine: basic conveyor **4.90 items/s**, titanium **11.25 items/s** (the source's *displayed* values are 5 and 10). |
| Offline CP-SAT schematic generation as a first-order gain | **Defer** | Heavy dependency; the measured gain from better *ordering* is far larger than anything layout compaction could give at this stage. |
| "Unloader hub" crafting | **Mid-game only** | An unloader costs 25 titanium + 30 silicon, so early crafting has to be inline on the belt (that is what the graphite press does here). |

Things I corrected from the source rather than from a model of the game: drill rate is `60·ore / (drillTime + 50·hardness)`;
a bridge spans at most 4 tiles; upgrading a mechanical drill to a pneumatic one in place **refunds nothing**
(I had assumed 50 %; the engine disagreed); building within 27.5 tiles of the builder needs no flight time.

## How it works

1. **Economy model** (`model/`, `plan/Model.java`). Income depends only on the *built structure*, so between two
   builds every stock moves linearly (clipped at the core cap). The planner therefore never simulates ticks: a
   state is `(t, stock[], drills built per field, pneumatic count per field)` and a build is an O(1) closed-form
   transition ("wait until affordable, pay, build for `cost/buildSpeed` seconds, income rises"). Verified against a
   1 ms numeric replay in the tests.
2. **Investment planner** (`plan/Planner.java`) – the non-greedy part. Beam search over build sequences.
   *Exact Pareto-dominance pruning* (same structure, not later, at least as much of everything ⇒ dominated) is
   lossless; with an unbounded beam the search **is** an exact solver. Candidates are scored by a **greedy rollout**
   from them, so the search sees what an action unlocks. By construction it can never do worse than its greedy base
   policy.
3. **Spatial layout** (`layout/LanePlanner.java`). Drill *lanes*: a straight belt with 2×2 drills on both sides.
   The best set of drill positions along a lane is a 1-D weighted-interval problem, solved exactly by DP.
   Candidate lanes are ranked by an estimate and the top few are then routed exactly. Coal lanes get an inline
   graphite press touching the core. `LayoutValidator` independently traces every drill's items to the core.
4. **Router** (`route/Router.java`). A* over (cell, incoming direction) with junction crossings, bridge jumps,
   no U-turns, and bans on injecting into someone else's belt.
5. **Execution** (`mod/`). Every decision reads the **real** core inventory and buildings, asks the planner,
   waits until the real core can pay, hands `BuildPlan`s to a real `alpha` running `BuilderAI`. If a build never
   completes the field is blocked and the plan routes around it. In the live mod the planner runs on a worker
   thread and plans the *next* build from the predicted post-build state while the current one is under
   construction, so the builder does not wait on the planner.

## Results

All numbers below are produced by code in this repository (commands in [Quick start](#quick-start)); nothing is
hand-edited. "Value" is the core's stock weighted by mining effort (drill-seconds per item, copper = 1; crafted goods
are worth their inputs), i.e. "how much mined tonnage is in the core". All strategies use the **same drill-lane
layouts, the same router, the same real alpha and the same belt physics**; only the *investment order* differs. So
this measures the planner, not the spatial layer.

**Baselines.** `greedy-roi` is a strong payback-greedy (and the planner's own rollout policy; it carries a liveness
guard I had to add after watching it spend its last copper on lead and die). `naive-order` is the usual player
opening: finish the best field (ranked by my layout planner), then the next, upgrade when graphite allows.

### Real Mindustry v160.8, headless, real build times/belts/drills

Planner = beam 32 with greedy rollouts. One deterministic run per cell. `T` = horizon, `cu0` = starting copper.

| map | T | cu0 | planner | greedy-roi | naive-order | planner / greedy | planner / naive |
|---|---|---|---|---|---|---|---|
| Ground Zero | 300 | 200 | 2781 | 2290 | 2652 | 1.21 | 1.05 |
| Ground Zero | 420 | 100 | 4257 | 3126 | 4412 | 1.36 | **0.96** |
| Ground Zero | 420 | 200 | 5127 | 4012 | 5186 | 1.28 | **0.99** |
| Ground Zero | 600 | 100 | 6635 | 5150 | 6290 | 1.29 | 1.06 |
| Ground Zero | 600 | 200 | 6887 | 5194 | 6504 | 1.33 | 1.06 |
| Ground Zero | 1200 | 100/200 | 8000 | 8000 | 8000 | 1.00 | 1.00 (core cap reached by all) |
| Frozen Forest | 420 | 200 | 3172 | 1824 | 1312 | 1.74 | 2.42 |
| Frozen Forest | 600 | 200 | 6183 | 4338 | 1876 | 1.43 | 3.30 |
| Frozen Forest | 1200 | 200 | 10376 | 7897 | 3760 | 1.31 | 2.76 |
| Frozen Forest | 420-1200 | 100 | 2517-10096 | 378-1026 | 749-2189 | 6.7-10.2 | 3.4-5.0 |

How to read it, including what is **not** flattering:

- **Against greedy the planner never loses** in any of the runs (1.2-1.4x on Ground Zero, 1.3-1.7x on Frozen Forest
  from 200 copper). The 6-10x rows (100 starting copper on Frozen Forest) are mostly the baselines failing to
  bootstrap, not a fair measure of planning skill; use the 200-copper rows.
- **Against the naive best-field-first order the planner is not uniformly better.** On Ground Zero, a small map
  with a few near, rich fields, that order is already close to optimal: the planner is 1-4 % *behind* it at 360-420 s
  horizons, +5-6 % ahead at 600 s, and tied once everything hits the core cap. On Frozen Forest, where the order
  matters (coal/press, far lead), the planner is 2.4-3.3x ahead.
- **"Faster to a milestone" is not the same as "more at the horizon".** The planner maximises stock at its horizon.
  Time to first reach value 4000 on Ground Zero is 0-16 % *later* than naive (e.g. 423 s vs 364 s at T=600, cu0=200)
  because it spends longer investing; on Frozen Forest the planner gets there when the baselines mostly never do
  or later (485 s vs 570 s / never), with one exception (T=1200, cu0=200: 597 s vs greedy 585 s). If a milestone time is what you care about, plan to that milestone's horizon.
- **Model fidelity.** First prediction vs. what the engine delivered: the model is now *conservative* by 5-17 %
  (the engine delivers more than predicted). Before I measured and added drill-to-core latency it was optimistic by
  6-26 % at short horizons, and the planner over-valued far fields. This is the most useful thing the engine
  harness found; it is in `Latency.java` (a drill's output reaches the core ~3.6 s + 0.44 s per belt tile after it
  is finished, so a 100-tile trunk costs ~47 s of production).
- Small sample: 2 maps, 3 horizons, 2 starting-copper values, one run each (the engine is deterministic, so
  repeating a cell gives the same number; it is not a confidence interval).

### Live mod path (worker-thread planner, pipelined)

`LiveTest` drives the shipped mod code (`LiveAgent` + `Driver`) with the planner on a real thread, paced at 2x real
time so planner latency costs more game time than it would in a real game, and compares it with the zero-latency
benchmark under identical settings:

| map | T | live mod (2x real time) | benchmark (planning free) | difference |
|---|---|---|---|---|
| Ground Zero | 420 | 5035 | 5127 | -1.8 % |
| Frozen Forest | 420 | 3143 | 3172 | -0.9 % |

Planner CPU per decision: mean ~0.3 s, worst ~1.5 s for 10 fields (beam 32, rollouts), off the game thread.
The packaged `economy-agent.jar` was also loaded by Mindustry's own mod loader in a headless server and run with
`econ on` on Glacier and Fork (maps I did not tune on): fields planned, builds proceeded, 0 blocked fields. That
was a smoke test, not a measurement.

### Abstract benchmark and exact-optimum gap (no engine; `gradle :core:run`)

60 random instances (seed 12345), value at horizon relative to greedy:

| planner | mean | median | min | max | win / tie / loss |
|---|---|---|---|---|---|
| beam 32 + rollout (default) | x1.095 | x1.024 | x1.000 | x1.776 | 43 / 17 / 0 |
| beam 256 + rollout | x1.103 | x1.041 | x1.000 | x1.873 | 43 / 17 / 0 |
| beam 64, no rollout | x1.050 | x1.005 | x0.720 | x1.413 | 31 / 14 / 15 |
| naive fixed order | x0.316 | x0.283 | x0.094 | x0.686 | 0 / 0 / 60 |

Beam 32 reaches 99.3 % of what beam 256 gets at one seventh of the time (mean 0.3 s vs 2.2 s), and the rollout is
what makes the beam safe (without it the planner loses to greedy in 15 of 60 instances).

On instances small enough to solve **exactly** (3 fields, up to 4 slots each, 30 instances) the exact solver gives the
true optimum: greedy reaches 96.3 % of it on average (worst case **25.6 %**), beam 32 reaches **99.99 %** (worst
99.74 %). Caveat: those instances are tiny, so near-exactness there is weak evidence about large instances; that is
why the real-engine comparison above exists.

### Tests

`gradle :core:test`: 17 tests, all pass. They include: exact search == brute force; closed-form transition ==
1 ms numeric replay (with delayed income); the planner never loses to its own base policy; beam >= 99 % of exact;
router bridging/junction/pure-line rules; lane DP == exhaustive search; synthetic worlds pass the independent
`LayoutValidator`. The engine experiments (`Probe`, `Calibrate`, `Latency`) are programs that print, not asserts, and
are not part of `gradle test`.

## Scope and limitations (v1, stated plainly)

- **What it builds:** raw drill lanes (mechanical, upgraded to pneumatic in place) and one inline graphite press per
  coal field. No silicon smelting, power, unloader hubs, water boost, core upgrades, titanium conveyor, multiple
  builders, or defences. Its notion of "value" is effort-weighted tonnage of what the core holds; it is not a
  full-game strategy.
- **Layouts are planned once** when the agent starts, on a snapshot of the map. If you build over a planned lane
  the agent notices the stalled build, blocks that field and re-plans around it; it does not re-lay-out.
- **One dedicated trunk belt per field.** There is no trunk merging, so very many fields eventually cost more in
  belts than a merged network would.
- **Only Serpulo ground-level resources** (copper, lead, sand, coal, titanium). Scrap is excluded by default.
- **Model gaps I know about.** Delivery latency is a fitted linear model (3.6 s + 0.44 s per belt tile, 16 fields on
  two maps) and is applied as a lump debit on the stock, which is exact once the delay has elapsed but conservative
  inside it; that is why predictions now run 5-17 % low. Bridges and junctions are counted as ordinary belt tiles for
  latency. Items are not simulated individually, so belt congestion between fields that share a path is not modelled
  (v1 gives every field its own trunk to avoid exactly that).
- Verified on Mindustry v160.8 only (compile-only against the server jar). Tested maps: Ground Zero, Frozen Forest.
  The Android/iOS build path (dex) is untested.
- The mod's in-engine routes use junctions and bridges (covered by unit tests), but I did not instrument the two
  test maps to confirm that the chosen routes happened to need them.
