# Mindustry economy agent

An autonomous economy and logistics builder for [Mindustry](https://github.com/Anuken/Mindustry) (Serpulo, v8 / build 160).
It decides **what to build, in what order, and where the belts go**, then builds it with its own builder unit.

It is not greedy: it searches build *sequences*, so it will buy something that pays nothing now (a belt to a far
field, a pneumatic upgrade, a titanium belt, a silicon smelter, the Foundation core) because of what it unlocks later.

There are two layers on top of each other:

1. **The full-economy model with an exact solver** (`plan/Model`, `plan/Planner`). Drills, pneumatic upgrades, titanium
   belts, smelter/kiln production modules and the core upgrade, all as closed-form event-driven transitions. With an
   unbounded beam and lossless dominance pruning the search *is* an exact solver of that model; on instances small
   enough to finish, it proves optimality.
2. **Heuristics for finite compute** (`plan/Anytime`). A budgeted, anytime stack (greedy incumbent -> warm start from the
   previous plan -> beam widening -> exact pass if it fits) that returns the best plan found when the clock runs out,
   and is never worse than its incumbent. The gap to the exact optimum is **measured**, not asserted
   (see [Results](#results)).

"Full game" here means *the whole Serpulo resource economy up to and including the Foundation core*, not the whole of
Mindustry (no defences, no unit factories, no power networks beyond one generator per module, no water boost). That is
the scope I could model, solve exactly and check against the real engine; see [Scope](#scope-and-limitations).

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
java -Xmx3g -cp $CP econ.mod.Plants                                     # E6-E8: smelter module, titanium belts, Foundation upgrade
java -Xmx3g -cp $CP econ.mod.MapScan                                    # which bundled maps have copper+lead+sand+coal+titanium
java -Xmx3g -cp $CP econ.mod.LaneProbe serpulo/facility32m reserve      # builds each planned lane in the engine, compares delivery
java -Xmx3g -cp $CP econ.mod.EngineFull serpulo/facility32m 4200 mid 50 2000 v   # full economy in the engine, one map
java -Xmx3g -cp $CP econ.mod.EngineFull sweep 3600                      # ... 3 maps x planning budgets (slow: ~30 min)
java -Xmx3g -cp $CP econ.mod.Replay serpulo/facility32m 1500 4200 rec    # record an engine run (the server jar cannot render) ...
python3 ../scripts/render_replay.py rec ../results/gameplay-facility32m.mp4 20   # ... and draw it (needs ffmpeg + Pillow)
java -Xmx3g -cp $CP econ.mod.Replay serpulo/frontier 1800 4200 recf 50 2000   # same for Frontier -> results/gameplay-frontier.mp4
# the REAL game: runs the mod inside the Mindustry desktop client (Xvfb + software OpenGL) and records what it draws
scripts/record_ingame.sh serpulo/frontier 1800 results/ingame-frontier.mp4    # needs Xvfb, ffmpeg, Mesa; ~2 min wall for 1800 game-seconds
# full-economy benchmark in the abstract model (12 random instances; ~15 min): value of the extras, quality vs compute,
# closed-loop re-planning, gap to the exact optimum.  Output of one run: results/fullbench-12x2400.txt
java -Xmx4g -cp ../core/build/classes/java/main econ.bench.FullBench 12 2400
```

In game (or server console): `econ on` starts the drills-only agent for your team, **`econ full`** the full economy
(smelter module, titanium belts, Foundation, anytime planner at 50 ms per decision), `econ status`, `econ off`.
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
   builds every stock moves linearly (clipped at the core capacity). The planner therefore never simulates ticks: a
   state is `(t, stock[], drills per field, pneumatic count, titanium-belt flag, modules per spec, core tier)` and a
   build is an O(1) closed-form transition ("wait until affordable, pay, build for `cost/buildSpeed` seconds, income
   changes"). Verified against a 1 ms numeric replay in the tests. The action set is:

   | action | what it models | engine-checked |
   |---|---|---|
   | `DRILL` | next 2x2 drill of a lane plus the belt tiles it needs; delivery latency 3.6 s + 0.44 s/tile | yes (`Latency`) |
   | `UPGRADE` | mechanical -> pneumatic in place (no refund) | yes (`Calibrate`) |
   | `TIBELT` | whole lane to titanium conveyor: cap 4.9 -> 11.25 items/s, travel time / 2.29 | yes (`Plants` E7) |
   | `PLANT` | smelter module (silicon) or kiln module (metaglass); *hub* modules take coal/sand from the core's income through unloaders, *inline* modules are fed by dedicated lanes | hub smelter yes (E6) |
   | `COREUP` | Shard -> Foundation: 3000 Cu + 3000 Pb + 2000 Si, capacity 4000 -> 9000, faster builder | yes (E8: instant, full cost up front) |

   Modules convert *income flows*, never the stockpile, so rates stay a function of structure alone. That is
   slightly conservative (a real hub module also drains stock; see limitations).
2. **Investment planner** (`plan/Planner.java`) – the non-greedy part. Beam search over build sequences.
   *Exact Pareto-dominance pruning* (same structure key, not later, at least as much of everything => dominated) is
   lossless; with an unbounded beam the search **is** an exact solver of the model (tested equal to brute force
   over the full action set). Candidates are scored by a **greedy rollout** from them, so the search sees what an
   action unlocks, and a state is scored `max(stop now, greedy continuation)`: scoring by a continuation that is worse
   than simply stopping once made the beam miss optima (found by the exact-gap benchmark, fixed).
3. **Finite-compute stack** (`plan/Anytime.java`) – what you run with a clock. Every tier is a valid plan, each can
   only improve on the previous, and the deadline can hit at any point:
   1. greedy payback incumbent (microseconds, so a zero budget still gives a sensible plan);
   2. warm start: the unexecuted rest of the previous plan, replayed from the newly observed state and completed
      greedily (a re-plan can never be worse than "carry on as planned");
   3. beam widening 1, 2, 4, ... with greedy-rollout scoring; a pass cut off by the deadline still contributes its
      last complete layer;
   4. an unbounded exact pass if the beams finished early, which can return `optimal = true`.
   A search-depth cap (look 12 builds ahead, value the rest by rollout) turned out to be **worse** than full depth at
   equal budget, so it is off by default (measured below).
4. **Spatial layout** (`layout/LanePlanner.java`). Drill *lanes*: a straight belt with 2x2 drills on both sides.
   The best set of drill positions along a lane is a 1-D weighted-interval problem, solved exactly by DP.
   Candidate lanes are ranked by an estimate and the top few are routed exactly. Every wanted resource gets its best
   lane before any resource gets a second one (a sand-rich map otherwise fills all slots with sand), at most 3 lanes
   per resource, and **every committed lane is checked by the independent `LayoutValidator` and rolled back if it
   fails**. Coal can be delivered raw (for smelters) or through an inline graphite press.
5. **Router** (`route/Router.java`). A* over (cell, incoming direction) with junction crossings, bridge jumps,
   no U-turns, and bans on injecting into someone else's belt.
6. **Execution** (`mod/`). Every decision reads the **real** core inventory and buildings, asks the planner, waits
   until the real core can pay, hands `BuildPlan`s to a real builder running `BuilderAI` (an alpha, swapped for a
   beta when the Foundation lands). If a build never completes the action is blocked and the plan routes around it.
   In the live mod the planner runs on a worker thread and plans the *next* build from the predicted post-build state
   while the current one is under construction. The hub smelter module (smelter, combustion generator, two
   unloaders; the layout I measured in E6) is reserved in the grid *before* the lanes are planned, so lanes route
   around it; before the Foundation upgrade the agent deconstructs the few belt tiles the larger core will cover.

## Results

All numbers are produced by code in this repository (commands in [Quick start](#quick-start)); nothing is
hand-edited. "Value" is the core's stock weighted by mining effort (drill-seconds per item, copper = 1; crafted goods
are worth their inputs), i.e. "how much mined tonnage is in the core". Budgeted planners depend on wall-clock time,
so repeated runs differ by a few percent; every table is a single run on a 4-core machine, one planner at a time.

### 1. Full economy, abstract model (`FullBench`, log in `results/fullbench-12x2400.txt`)

12 random instances (3 copper, 2 lead, 2 coal, 2 sand, 1 titanium lane; inline and hub smelter modules; Foundation),
half cold start (200 copper), half mid-game start (1500 Cu, 800 Pb, 200 graphite, 150 Ti, 150 Si), horizon 2400 s.

**What the extra actions are worth** (full action set vs drills-and-upgrades only, both beam 32): x1.66 mean
(min 1.37, median 1.86). *Most of that is the Foundation's storage*: with stock clipped at the Shard's 4000 per item
the ratio is x1.04 mean (min 0.91, median 1.13). Plans used a production module in 12/12 instances, the Foundation in
12/12, titanium belts in 4/12.

**Quality vs compute.** Value relative to the best plan found (beam 128), anytime planner, per-decision budget:

| planner | mean | worst |
|---|---|---|
| greedy incumbent only | 0.698 | 0.650 |
| anytime 5 ms (look-ahead capped at 12 builds) | 0.702 | 0.650 |
| anytime 50 ms (cap 12) | 0.923 | 0.708 |
| anytime 500 ms (cap 12) | 0.956 | 0.900 |
| anytime 5 s (cap 12) | 0.961 | 0.922 |
| **anytime 500 ms, full depth** | **0.987** | 0.974 |
| **anytime 5 s, full depth** | **0.992** | 0.975 |
| beam 32 + rollout, full depth (mean 10 s per plan) | 0.990 | 0.971 |

A look-ahead cap *hurts* at equal budget (0.956 vs 0.987 at 500 ms), so the shipped default is full depth.

**Closed loop** (what the agent actually does: re-plan before every build, warm-started from the previous plan),
value relative to the same best-known plan (beam 128, or the best of the run):

| per-decision budget | mean | worst | Foundation built |
|---|---|---|---|
| 5 ms | 1.013 | 0.983 | 12/12, mean t = 1240 s |
| 25 ms | 1.001 | **0.839** | 12/12, 1296 s |
| 100 ms | 0.997 | 0.983 | 12/12, 1275 s |
| 5 ms + 2 s for the first decision | 1.001 | 0.975 | 12/12, 1259 s |
| 25 ms + 2 s first | 1.008 | 0.975 | 12/12, 1264 s |
| 100 ms + 2 s first | 1.003 | 0.980 | 12/12, 1266 s |

Re-planning with warm starts matches the single 10-second beam (0.990 above) at 5-100 ms per decision; values above
1 are possible because the reference is a single-shot plan and the closed loop gets to re-plan from the state it ends up in. The 0.839 is one instance where a cheap *first* decision made an
irreversible early mistake; spending 2 s on the first decision removes it (worst 0.975). That is the one place where
extra compute is worth much.

**Gap to the exact optimum** (3 lanes x 3 slots, inline smelter, Foundation, horizon 7000 s, silicon in hand; 16
instances; the unbounded exact search proves the optimum of the model):

| planner | mean of optimum | worst |
|---|---|---|
| greedy | 0.936 | 0.900 |
| anytime 5 ms | 0.945 | 0.900 |
| anytime 50 ms | 0.993 | 0.943 |
| anytime 500 ms (exact pass completes) | **1.000** | **1.000** |
| beam 32 | 0.985 | 0.943 |

Earlier abstract benchmark (`gradle :core:run --args=60`, drills-only instances, re-run after the changes):
60 random instances, value relative to greedy:

| planner | mean | median | min | max | win / tie / loss |
|---|---|---|---|---|---|
| beam 32 + rollout | x1.097 | x1.026 | x1.000 | x1.887 | 45 / 15 / 0 |
| beam 256 + rollout | x1.105 | x1.037 | x1.000 | x1.908 | 45 / 15 / 0 |
| beam 64, no rollout | x1.041 | x1.002 | x0.720 | x1.413 | 30 / 14 / 16 |
| naive fixed order | x0.315 | x0.283 | x0.094 | x0.686 | 0 / 0 / 60 |

On the 30 small instances (3 fields, <= 4 slots) solved exactly, greedy reaches 96.3 % of the optimum on average
(worst 25.6 %) and beam 32 reaches 99.99 % (worst 99.74 %).

### 2. Full economy in the real engine

**Physics calibration** (`Plants`, `LaneProbe`; engine number vs the model's):

| experiment | engine | model |
|---|---|---|
| E6 hub smelter module (smelter + combustion generator + coal and sand unloaders next to the core) | 1.500 Si/s, 2.000 coal/s, 3.000 sand/s, power 1.00 | 1.50, 2.00, 3.00 |
| E7 titanium-belt delivery latency, 42-tile lane | 12.4 s (plain 22.9 s) | 11.6 s (plain 21.9 s) |
| E7 same, 87-tile lane | 19.1 s (plain 40.9 s) | 20.2 s (plain 41.5 s) |
| E8 Foundation over the Shard | instant (one tick), full 3000 Cu / 3000 Pb / 2000 Si charged up front, capacity 9000 | same (I first modelled it as a 173 s build; the engine disagreed) |
| every planned lane of Facility 32 M, built alone and fully equipped (sand, lead, copper, coal, sand, sand) | 4.800, 2.955, 2.860, 1.715, 4.800, 4.800 items/s | 4.900, 2.954, 2.862, 1.714, 4.900, 4.900 |

**Planning budgets, three maps** (value at 3600 s, mid-game start 1500 Cu / 800 Pb / 200 graphite / 150 Ti / 150 Si;
one run per cell; the same lanes and module position in every column, planning is "free" game-time-wise, i.e.
decisions land instantly). "No extras" = no smelter module, no Foundation (drills, pneumatic upgrades, titanium belts).

| map | greedy | anytime 5 ms | anytime 50 ms (+2 s first) | anytime 250 ms | no extras, anytime 50 ms | no extras, greedy |
|---|---|---|---|---|---|---|
| Facility 32 M | 34 656 | 41 794 | **43 080** | 42 923 | 21 678 | 18 594 |
| Overgrowth | 47 080 | 48 081 | 45 881 | 45 870 | 32 036 | 32 449 |
| Frontier | 44 453 | 47 230 | **47 777** | 47 803 | 21 243 | 20 756 |

Read honestly:

- **Facility 32 M** and **Frontier**: the anytime planner beats greedy by +21-24 % and +6-8 %, and nearly all of
  that is already there at 5 ms per decision; 50 ms is the knee, 250 ms adds nothing. The model predicted the first
  plan's value within **+0.8 %** on Facility 32 M (engine 43 080 vs predicted 42 739; with a 4200 s horizon the module
  went up at 26 s and the Foundation at 1342 s, predicted 46 906 vs engine 47 085).
- **Overgrowth**: anytime is *not* better than greedy (-2.6 % to +2.1 %). The map has a base that delivers ~1.1
  silicon/s which the model knows nothing about (first-plan prediction off by +111 %). With that told to the model
  (a diagnostic `-Decon.oracleSilicon=1.09`) the prediction error falls to +1.2 % and anytime ties greedy (-1 %). The
  online background-income estimator finds 1.10-1.20/s after ~60 s, but did not close the remaining gap in a 3600 s
  run; I did not chase it further.
- **Value of the extras** (anytime, uncapped): x1.99, x1.43, x2.25. With stock clipped at the Shard cap, so the
  Foundation's room does not count: Facility 32 M 27 852 vs 21 678 (x1.28), Frontier 30 244 vs 21 243 (x1.42),
  **Overgrowth 25 853 vs 32 014 (x0.81)**: there the 3000/3000/2000 the Foundation costs is worth more than the
  storage it buys inside this horizon, so whether the extras help depends on the map and on whether you value the
  room. The smelter module is what pays on the first two (silicon 1.5/s).
- Model first-prediction vs engine: Facility 32 M +0.8 %, Frontier +30 % (the model was conservative; I did not
  investigate - same suspicion as Overgrowth, unmodelled map income), Overgrowth +111 %.

**Live mod path** (`LiveTest`: worker-thread planner, pipelined planning, build watching; paced faster than real time
so planning latency costs more game time than in a real game): `econ full` on Facility 32 M, 1800 s at 4x real time,
mid-game start: value **23 035** vs 23 156 for the zero-latency benchmark (-0.5 %), 79 builds, 0 blocked, 404
decisions, 22 s of planner CPU in total.

### In-game footage (the real client)

`results/ingame-frontier.mp4` and `results/ingame-facility32m.mp4` are recorded from the **real Mindustry v8 desktop
client** (build 160.8, the actual renderer, HUD, builder beams and map), not from the schematic renderer behind
`gameplay-*.mp4`. `econ.mod.AutoPlay` (inert unless `-Decon.autoplay=<map>` is set) loads the map, applies the same
rules and mid-game start loadout as the headless benchmark, starts the `econ full` agent (`LiveAgent`, anytime planner
at 50 ms/decision, 4200 s planning horizon) and reads every frame back from the GL back buffer into ffmpeg.

What is and is not faithful:

- The game itself is the real one: the agent places real build plans, its own `BuilderAI` unit builds them with the real
  costs and beams, belts carry real items, and the core HUD (top) shows the real stock.
- **Time-lapse.** The simulation is stepped by a fixed number of ticks per rendered frame, not in real time (software
  OpenGL renders ~10 frames/s): 7 ticks/frame (HUD "x3.5" at 30 fps) while a build is in flight or the builder is
  constructing, 301 ticks/frame (x150) while the agent waits for resources. A decision that goes in flight ends the fast
  batch early so the next frame shows it at x3.5 (that is how the Foundation upgrade is visible).
- **Planning costs zero game time** (`Latency.NONE`, the same as the headless benchmark and the schematic videos). In a
  1x game a 50 ms plan is ~3 ticks, and the threaded path measured -0.5 % against this (section 2), but under a x150
  time-lapse a worker thread's wall-clock latency would be inflated to many game seconds, so I did not use it.
  Without the 4200 s horizon (`LiveAgent`'s default is `now + 900 s`) the first recording never built the Foundation.
- Cosmetic edits: the map's own tutorial objectives and markers are cleared, the camera follows the builder (overview of
  the whole base while idle), a text overlay (bottom left) shows game time, core tier and the current build, and the
  mouse pointer is parked on the minimap so no hover tooltip appears. The dark patches are the map's solid rock (the
  game draws deep walls black), not fog.
- Recorded runs: Frontier module at 25.6 s, titanium belts at 20.2/51.6/59.4 s, Foundation at 1318.7 s, 82 builds, final
  stock value 33 762 at 1800 s (the headless recording had 33 107 at 1770 s); Facility 32 M module at 33.9 s, titanium
  belts from 65.2 s, Foundation at 1349.8 s. Event times differ by a few seconds between recordings of the same map (the
  planner is wall-clock budgeted), and a run's final stock value dips right after the Foundation because it costs
  3000 copper + 3000 lead + 2000 silicon.

### 3. Drills-only agent against baselines, real engine (re-run on the final code)

`greedy-roi` is a strong payback-greedy (and the planner's own rollout policy). `naive-order` is the usual player
opening: finish the best field, then the next, upgrade when graphite allows. All use the same lanes, router, builder
and belt physics; only the investment order differs. Planner = beam 32 + rollouts. `T` = horizon, `cu0` = starting copper.

| map | T | cu0 | planner | greedy-roi | naive-order | planner / greedy | planner / naive |
|---|---|---|---|---|---|---|---|
| Ground Zero | 420 | 100 | 3913 | 3130 | 3918 | 1.25 | 1.00 |
| Ground Zero | 420 | 200 | 4586 | 3499 | 4519 | 1.31 | 1.02 |
| Ground Zero | 600 | 100 | 6603 | 5396 | 6533 | 1.22 | 1.01 |
| Ground Zero | 600 | 200 | 6901 | 5492 | 6744 | 1.26 | 1.02 |
| Ground Zero | 1200 | 100 / 200 | 8000 | 8000 | 8000 | 1.00 | 1.00 (all hit the core cap) |
| Frozen Forest | 420 | 200 | 3290 | 1808 | 1736 | 1.82 | 1.90 |
| Frozen Forest | 600 | 200 | 5527 | 3847 | 3417 | 1.44 | 1.62 |
| Frozen Forest | 1200 | 200 | 11 280 | 9170 | 7704 | 1.23 | 1.46 |
| Frozen Forest | 420 / 600 / 1200 | 100 | 2440 / 4790 / 11 099 | 376 / 526 / 1024 | 612 / 878 / 1764 | 6.5 / 9.1 / 10.8 | 4.0 / 5.5 / 6.3 |

- The planner never loses to greedy. The 100-copper Frozen Forest rows are mostly the baselines failing to bootstrap;
  use the 200-copper rows.
- On Ground Zero the naive best-field-first order is already near-optimal: the planner is within +-2.3 % of it
  (a tie), and "time to reach value 4000" is 384 s vs 388 s (T = 420), but 419 s vs 388 s at T = 600 (the planner
  invests longer for a higher value at the horizon). On Frozen Forest, where order matters, it is 1.5-1.9x ahead.
- Model first-prediction vs engine: Ground Zero engine +5 % to +9 % above the prediction; Frozen Forest +11 % to +21 %
  above at 420 s but 3-8 % *below* at 600-1200 s. The model is no longer uniformly conservative on Frozen Forest.
- Small sample: 2 maps, 3 horizons, 2 starting-copper values, one run each.

**Live mod path, drills-only agent** (`LiveTest`, planner on a real thread, paced at 2x real time) against the
zero-latency benchmark above with identical settings: Ground Zero 420 s: 4532 vs 4586 (-1.2 %); Frozen Forest 420 s:
3106 vs 3290 (-5.6 %; an earlier version of this code measured -0.9 %). The packaged `economy-agent.jar` was loaded by
Mindustry's own mod loader in a headless server and run with `econ on` on Glacier and Fork (maps I did not tune on) in
an earlier version: fields planned, builds proceeded, 0 blocked fields. That was a smoke test, not a measurement, and
I did not repeat it for `econ full`.

### Tests

`gradle :core:test`: 30 tests, all pass. They include: exact search == brute force over the full action set (depth-capped
brute force); closed-form transition == 1 ms numeric replay (delayed income, hub conversion, titanium belts, core
upgrade); the anytime planner is never worse than greedy, is monotone in budget, respects its deadline, proves
optimality on a small instance and a warm start is never worse than carrying on; router bridging/junction/pure-line
rules; lane DP == exhaustive search; every resource gets a lane before any gets a third; synthetic worlds pass the
independent `LayoutValidator`; background income makes the Foundation reachable. The engine experiments (`Probe`,
`Calibrate`, `Latency`, `Plants`, `LaneProbe`, `EngineFull`) are programs that print, not asserts.

## Scope and limitations (stated plainly)

**What "full game" covers and what it does not.**

- *In the model and solved exactly (small instances) / near-exactly (large):* copper, lead, sand, coal, titanium
  drilling; mechanical and pneumatic drills; basic and titanium belts; graphite press; silicon smelter modules
  (hub and inline) and the kiln module; the Shard -> Foundation upgrade. Order, timing, belt tier and core tier of
  all of them are searched jointly, with the real build times, costs and flows.
- *Not modelled:* defences and waves, unit factories, power networks beyond the one generator inside a module,
  water-boosted drills, thorium and other tier-4+ ore, plastanium/surge/phase chains, Nucleus, multiple builders,
  logic. "PSPACE" in the task name is a statement about *general* Mindustry-planning, which I did not try to solve
  or prove anything about; what this repository solves exactly is the closed-form economy model above, on instances
  small enough for the exact pass to finish, and it measures the gap on larger ones.
- *The objective* is effort-weighted stock held at a horizon (mining effort per item, crafted goods worth their
  inputs). Most of the Foundation's measured value is its larger storage cap (9000 vs 4000 per item): with stock
  clipped at the Shard cap the full action set is worth only ~4 % on average in the abstract benchmark. If you care
  about a different objective (e.g. silicon by a deadline, or a specific unit), change `Model.weights`.

**Model gaps I know about.**

- Hub modules convert *income flows* only, never the stockpile; a real hub module also drains whatever sits in the core
  (conservative: the model undercounts silicon when the core holds a coal/sand stockpile).
- Unknown income. A map can feed the core with things the model has never heard of: on Overgrowth the core gains
  ~1.1 silicon/s with no smelter of ours, so the map evidently ships a working base. The executor estimates this *background income* online
  (`Model.background`, from stock changes no modelled structure explains, >= 60 s after the start), but the very
  first plan is blind to it; see the Overgrowth row.
- Delivery latency is a fitted linear model (3.6 s + 0.44 s per belt tile) applied as a lump debit; it matches the
  engine to ~1 s on 42- and 87-tile lanes with plain belts and ~1 s with titanium belts (E7).
- Titanium belts are modelled per whole lane; bridges and junctions in a lane are not upgraded and could cap it
  below 11.25 items/s.
- The Foundation's faster builder (beta) is assumed from the moment the core swaps (the agent respawns its builder).
- **Not implemented in the engine executor:** *inline* modules (they exist in the model and the exact solver, and the
  silicon bootstrap they provide is what the abstract benchmark's cold starts use) and kilns. The engine agent builds
  only the *hub* smelter module, so it needs 150 silicon and 50 titanium in the core at the start (the mid-game
  loadout); from a cold start with no silicon it will not build it. The kiln has no consumer in the objective, so the
  planner never has a reason to build one.
- The module template (smelter + combustion generator + two unloaders, from experiment E6) is reserved on one side of
  the core *before* lanes are planned, which costs the lanes about 5 of the 12 core-perimeter entrances. On some maps
  no side is free and the agent runs without the module (Overgrowth).
- Before the Foundation upgrade the agent deconstructs the few belt tiles the 4x4 core will cover; it re-checks
  that income continues (the engine runs show it does), but a lane whose route leaves and re-enters that ring could
  lose delivery. A drill or press inside the ring disables the upgrade.

**Spatial layer.**

- Layouts are planned once, on a snapshot. If you build over a planned lane the agent notices the stalled build,
  blocks the action and re-plans around it; it does not re-lay-out.
- One dedicated trunk belt per field, no merging. Maps with very long trunks (100+ tiles) work (Facility 32 M) but are
  slow to pay back.
- Derelict blocks left on a map count as terrain; a derelict conveyor facing another way is replaced, not skipped
  (this was a real bug on Facility 32 M: three lanes that the validator accepted delivered nothing in the engine until
  `built()` learned about teams and rotation).
- Bridge output ends dumping straight into another bridge's input end are rejected by the independent validator
  (it cannot be sure the engine accepts that), which is conservative: such lanes are rolled back, not built.

**Verification scope.** Mindustry v160.8 only (compile-only against the server jar). Engine-tested maps: Ground Zero,
Frozen Forest (drills only), Facility 32 M, Overgrowth, Frontier (full economy). The Android/iOS build path (dex) is
untested. The engine is deterministic given the plan, but plans depend on wall-clock budgets, so repeated runs of
budgeted planners differ by up to a few percent; tables show single runs.
