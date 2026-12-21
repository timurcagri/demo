# Part III — What replaces brute force? (binary programs, same raw-bit decoder, measured)

Status: research log, not a paper. Every number comes from `results/*.jsonl` (raw), regenerated into `results/part3_tables.md` by `bfn/analyze_A21.py`; every prediction was written to `PROTOCOL.md` (A19, A21–A23, A25, A27–A29) *before* the runs it concerns, and verdicts are in A20, A26 and A30. Part I (existing methods) and Part II (the binary-function-network / JNZ-machine-code proposal, brute force + SAT + library linking) are in `REPORT.md` and `REPORT_PART2.md`.

## III.0 Summary

**Question (from you):** brute force is why people say program search is too expensive; what replaces it?

**Answer measured here:** on the raw-bit programs of Part II (clocked LUT networks and the JNZ machine code), blind local search and constraint solving both replace enumeration by many orders of magnitude, and they are not just fast on toy sizes:

| | what it found | cost |
|---|---|---|
| enumeration (Part II) | programs up to ≈ 35–37 bits | 3.6×10¹⁰ programs, ≈ 6 min |
| SAT (CEGIS) | a 52-bit adder; PAR7 (96 bits) | ≈ 3×10³ and 7×10⁴ conflicts |
| bit-flip hill climbing (HC) | the same adder; 12 of 16 tasks of Part II's set at 42–138 bits with the default setting (15 of 16 with a tuned restart patience and, for DOT35, a 10× budget; ADD4 stays unsolved), incl. T13, LIN32, ADD3, MUXAS and DOT35 that exhausted flat SAT's 2×10⁶ conflicts | adder: median 2.6×10⁴ evaluations (< 0.1 s); T13 / LIN32: 10–15 s |
| z3 for JNZ code | 11 of 12 tasks (enumeration: 5), incl. PAIRXOR and MOD4HI | 4–12 s each, MOD4HI 176 s |

So program search over binary code is not stopped by brute force's wall. That is the supported claim. It is **not** a new algorithm (this is circuit evolution à la Cartesian GP, plus SAT/SMT synthesis; see III.5) and it says nothing yet about noisy natural data, scale beyond ≈ 200 bits, or beating deep learning there.

What I got wrong, which matters as much: I predicted local search would fail on XOR/carry/parity-like tasks (no partial credit). It did not (adder, subtractor, ×3, 3-tap to 7-tap parity, mod-3 and mod-4 counters all solved 5/5). 20 of my 38 pre-registered clauses in this part were wrong (III.4).

## III.1 Setup

Same total decoder as Part II: a bitstring of the right length always decodes to a valid clocked LUT network (or JNZ program). Methods differ only in how they search bitstrings.

- **BF**: shortest-first enumeration (Part II numbers). **RS**: uniform random sampling (control). **HC**: (1+1) bit-flip hill climbing on the code bits (each bit flips with probability 1/B, accept if not worse, random restart after P non-improving evaluations; default P = 20,000, later tuned). **CD**: coordinate descent with exact per-gate resynthesis. **GA**: population 64, tournament, uniform crossover, bit-flip mutation. **SAT**: CEGIS with Glucose (Part II). **SMT**: z3 over symbolic JNZ programs. **ES-RNN**: (1+1)-ES with the 1/5 rule on a real-valued tanh RNN (8 hidden units), the neuroevolution baseline you asked for.
- Training data: 64 random sequences × 12 ticks per seed (768 labelled bits); every reported success is verified exactly on exhaustive short and random longer streams. 5 seeds, budget 5×10⁷ evaluations unless stated. The true register/gate counts (m, g) are given to the methods (X5 and the MOD3Z sweep test what happens otherwise).
- Unit: one evaluation = one run of a candidate on the 768 bits (≈ 1 µs for HC on a 5-gate network because 64 sequences are packed in one machine word). SAT is counted in conflicts; they are not the same unit (seconds are given where it matters).

## III.2 Results

### Local search and constraint solving vs enumeration (S1, A21 X3–X5, A23, A25)

Figure: `figures/part3_cost_vs_bits.png`. Selected rows (medians over 5 seeds; full tables in `results/part3_tables.md`):

| task (bits) | RS | HC (P = 20,000) | HC best P | SAT conflicts |
|---|---|---|---|---|
| MOD4HI (35) | 4.4M (5/5) | 157k | – | 631 |
| ADD (52) | 0/5 at 5×10⁷ | 26k | – | 3,268 |
| SUB (52) | 0/5 | 82k | – | 3,286 |
| 3a = ×3 (55) | 1.8M | 30k | – | 826 |
| MOD3Z at (2,5) (55) | 0/5 | 286k | 286k | 7,412 |
| PAR7 (96) | 0/5 | 324k | – | 73,764 |
| T13 (138) | 0/5 | 13.6M | 4.6M (P = 2×10⁵) | flat SAT: not solved in 2×10⁶ |
| LIN32 (134) | – | 22.4M | 7.1M (P = 2×10⁶) | flat SAT: not solved |
| ADD3 (124) | – | 1/5 | 4.2M (P = 2×10⁶) | flat SAT: not solved |
| MUXAS (165) | – | 0/5 | 3.7M (P = 2×10⁶) | flat SAT: not solved |
| ADD4 (206) | – | 0/5 | 0/10 at 5×10⁷, 0/5 at 5×10⁸ | flat SAT: not solved |
| DOT35 (225) | – | 0/5 | 0/10 at 5×10⁷; **3/5 at 5×10⁸** (1.8–4.4×10⁸ evals) | flat SAT: not solved |

What this shows:

1. **The enumeration wall is not a property of program search.** HC and SAT solve 52-bit programs (4.5×10¹⁵ candidates) in 10³–10⁵ evaluations/conflicts. Random sampling solves the 35- and 55-bit tasks only because their solution density is high (≈ 10⁻⁷–10⁻⁶); on the minimal 52-bit adder and subtractor it fails in 5×10⁷ samples, while HC succeeds in 2.6×10⁴–8×10⁴: the search, not the density, does the work there (gain ≥ 600–1,900×; RS is a lower bound).
2. **Pre-registered claim that failed — "no partial credit for XOR/carry":** the 12-task bake-off (A20) falsified it; CD (exact per-slot resynthesis) is worse than blind bit flips (A20); k-tap parity, which has no partial credit by construction, was solved up to k = 7 (96 bits) by HC 5/5 (X3) and still solved 5/5 when I removed the start-up transient that could have acted as a curriculum (A22). Why HC works on parity is not explained by anything I tested.
3. **SAT is cheaper per solved task and can prove a size infeasible (MOD3Z (2,4) UNSAT in ≈ 1 s), but flat SAT stalls at the 120–260 s / 2×10⁶-conflict point on T13, LIN32, ADD3, ADD4, DOT35, MUXAS; HC with a long enough restart patience solves T13, LIN32, ADD3 and MUXAS.** HC gives no infeasibility proof.
4. **Restart patience is a first-order parameter, and I mis-set it.** P = 20,000 (my A19 choice) solves small tasks and costs 3× (T13) to 6× (ADD3) more than a longer patience on large ones; P = 2,000 fails entirely on T13, LIN32, ADD3; PAR6 and MOD3Z are fastest with *short* patience. The numbers marked "best P" were tuned on the same tasks after seeing results: optimistic.
5. **Size slack costs nothing for ADD (X5):** (2,6), (3,8), (4,10) networks (72–134 bits) are found in 15k–32k evaluations, same as the exact (1,5). The oracle-size requirement is therefore weaker than feared for HC; for SAT, sizes are scanned upward in seconds (MOD3Z's minimal size is (2,5)).
6. **Frontier:** ADD4 (206 bits) and DOT35 (225 bits) were not solved by any variant within 5×10⁷ evaluations. With 10× the budget and patience 2×10⁶, DOT35 was solved in 3/5 seeds (1.8–4.4×10⁸ evaluations, minutes) and ADD4 in 0/5. So the reach of HC in this program space is roughly 130–225 bits (10–15 gates, up to 6 registers) at 10⁷–10⁹ evaluations; beyond that I have no data.

### JNZ machine code by SMT (S2)

z3 finds RUNPAR, SEEN1, ALLONE, DOUBLE, DROPODD, DIFF, CLK3, CLK2XOR, NEG1, PAIRXOR and MOD4HI (11/12; enumeration under a 30-bit cap found 5); MOD3Z is undecided at n = 6 within the 10-minute cap. All programs contain a backward JNZ (the loop is *found*, not given), and each was re-verified by the independent reference interpreter. UNSAT proofs grow ×7–×17 per added instruction (n = 4→5), so the method has the same exponential wall, at ≈ 6 instructions. Report-worthy bug: my first PAIRXOR run failed because my counterexample generator fed it odd-length sequences its spec is undefined on; fixed and rerun (A26).

### Behaviour store (S3)

All programs of the network classes (1,1), (1,2), (2,2), (1,3) collapse into 36, 148, 2,306 and 148 distinct behaviours (3.5%, 0.056%, 0.0069%, 5.5×10⁻⁷ of the programs). (1,3) has the same 148 behaviours as (1,2): with one register the machine has two states and extra gates add nothing. A store indexed by behaviour is therefore tiny relative to the program space, and its size is governed by the number of registers (state), not gates. It answers only tasks whose behaviour lies in the class.

### Your challenge: evolution of neural-network-like algorithms, and approximation (A28)

*GA with crossover (population 64, tournament 3, uniform crossover):* worse than one-parent HC on every task: ADD 3/5 (median over all runs 4.1×10⁷ vs HC 2.6×10⁴), T13, LIN32, ADD3 0/5, PAR6 3/5, MOD3Z 5/5 at 4.0M vs 286k, MUXAS 1/5. Crossover on pointer-coded circuits is destructive here; the useful ingredients of HC are neutral moves and restarts. GA settings were not tuned.

*Neuroevolution baseline (ES-RNN, 8 tanh units, cross-entropy fitness, 3×10⁵ evaluations, 5 seeds):* the evolved RNN reaches 0 training errors on ADD in a median 4.6k evaluations (cheaper than HC's 26k), but only 1 of 5 ADD runs and 1 of 5 SUB runs are exactly correct on the verification streams; none of RUNPAR, PAR4, MOD4HI, MOD3Z, T3 is. Per-bit accuracy on length-48 streams: ADD 99.97% (median) and T3 99.1%, but RUNPAR 94.5%, MOD3Z 80.9%, PAR4 88.7%, MOD4HI 62.4%; training fit itself is reached in only 1–3 of 5 seeds on the counting/parity tasks. **So at this scale evolving a neural network does not hit a compute barrier; it hits an exactness and generalization-over-length barrier**: it is fast at "approximately right on lengths it saw" and fails to become the procedure. That agrees with your original thesis (intuition without procedure) and not with the specific claim that the same barrier in cost would apply; whether neuroevolution hits compute barriers at scale was not tested.

*Approximation (5% label noise, stop at ≤ 7% training error):* HC returned the exactly-correct program in **5/5 seeds on all four tasks** (ADD 34k, 3a 6.2k, MOD4HI 311k, PAR5 118k evaluations; noise-free 26k / 30k / 157k / 102k), i.e. within ×2 of the clean cost. Small discrete programs cannot memorize the noise, so tolerance recovers the exact procedure. This is the clearest evidence in this part for the "approximate" direction. (Not tested: noise that is structured rather than i.i.d., and tasks where no exact program exists.)

*Not tested:* NEAT-style growth of the program ("progressive relaxation"/complexification), speciation, anything at neural-network scale.

### Same function, faster program (your sorting/search point) and self-adapting search (A29)

*Speed vs size.* For the JNZ code I let z3 search under a step budget ⌈a·L⌉+2 (a = executed instructions per input symbol). RUNPAR and SEEN1: a = 4 → 4 instructions, 27 bits, 4.08 steps/input; a = 3.5 → 7 instructions, 47 bits, 3.58 steps/input (the loop unrolled twice; n = 4, 5, 6 UNSAT); a = 3 → UNSAT up to n = 7 for RUNPAR and up to n = 8 for SEEN1. DIFF needs the unrolled 7-instruction form already at a = 4 (its 5-instruction S2 program takes 5 steps/input). So *programs that compute exactly the same function differ in speed, the faster ones are longer, and the solver can search that trade-off directly* (here: 12% fewer steps for 74% more code). I cannot test your sorting example: the decoders have no memory and process streams, so only constant-factor differences exist. The principle (search for the shortest program *and* the fastest, as in Levin's Kt) is sound and measurable, but asymptotic improvement is untested.

*Self-adapting search.* (a) Parameter-free Luby restarts remove the per-task patience choice: ADD 5/5, T13 5/5, LIN32 4/5, ADD3 3/5, PAR6 5/5, MOD3Z 5/5, MUXAS 5/5, but 1.9–9.7× more evaluations than the post-hoc best fixed patience on five of seven tasks (and faster on PAR6 and MOD3Z). My pre-registered claim "within 2× on every task" failed. (b) Warm start, i.e. starting from the program learned on a related task, helps sometimes and is asymmetric: ADD→SUB ×20 cheaper, but SUB→ADD ×1.1, T5→T6 ×0.33 (worse), T7→T10 ×2.9, T10→T9 ×2.4. "A learner whose initial state is rewritten by what it learned" is therefore not free: it gives order-of-magnitude gains when the new task is a small edit of the old one and can hurt otherwise. I did not test a learner that rewrites its own *search operators* (meta-learned proposals) or edits itself during a run.

## III.3 Raw-data pointers

`results/bfn_S1.jsonl` (bake-off), `bfn_S1d_landscape.json`, `bfn_A21_X1…X5*.jsonl`, `bfn_X6_RS.jsonl`, `bfn_A22.jsonl`, `bfn_A23.jsonl`, `bfn_A25.jsonl`, `bfn_A27.jsonl`, `bfn_A29_{speed,luby,warm}.jsonl`, `bfn_S2_*.jsonl`, `bfn_S3.json`, `bfn_A28_{ES,GA,AP}.jsonl`; code in `bfn/` (`search_local.py`, `search_local_b.py`, `evo.py`, `isa_smt.py`, `speed_smt.py`, `run_A29.py`, `s3_behaviours.py`, `run_S1.py`, `run_S1x.py`, `run_A22.py`, `run_A28.py`, `analyze_*.py`, `plot_part3.py`).

## III.4 Scorecard of pre-registered predictions

18 of 38 pre-registered clauses held; 20 did not (each lettered clause counted separately; mixed predictions are split).

| id | prediction | verdict | observed |
|---|---|---|---|
| A19 S1-a | local search fails on XOR/carry tasks (HC ≤1/5 on ≥3 of 5) | ✘ | HC 5/5 on MOD4HI, ADD, SUB, 3a |
| A19 S1-b | CD ≥10× fewer evals than HC, fails ADD/SUB | ✘ | CD 5/5 on both, more evals |
| A19 S1-c | SAT solves all 12 tasks ≤10⁶ conflicts | ✘ | MOD3Z size wrong ((2,4) UNSAT); 11/12 |
| A19 S1-d | a⊕b agrees with a+b on 50±3% | ✘ | 58.4% (start-up transient); <60% falsifier not met |
| A19 S2-a | z3 finds known programs, PAIRXOR, ≥2 of 6 | ✔ | 11/12 (after fixing my PAIRXOR harness bug) |
| A19 S2-b | SMT time ≥×5 per added instruction | ✔ | UNSAT proofs ×7–×17 |
| A19 S3 | (1,3): ≤5% distinct behaviours | ✔ | 5.5×10⁻⁷ |
| A21 X1 (a) | RS 5/5 on ALLONE, CLK3 | ✔ |  |
| A21 X1 (b) | RS ≤1/5 on MOD4HI | ✘ | 5/5 |
| A21 X1 (c) | RS 0/5 on ADD, SUB | ✔ |  |
| A21 X1 (d) | RS 0/5 on 3a (2,5) | ✘ | 5/5 (slack size, dense solutions) |
| A21 X2 (a) | MOD3Z minimal size m=2, g≤6 | ✔ | (2,5) |
| A21 X2 (b) | HC on MOD3Z ≥10× its MOD4HI cost | ✘ | 1.8× |
| A21 X3-a | HC PAR6/PAR3 ≥500× and fails PAR7 | ✘ | 649× but PAR7 solved 5/5 |
| A21 X3-b | SAT solves PAR3–PAR7 5/5 | ✔ |  |
| A21 X3-c | CD ≤1/5 on PAR6, PAR7 | ✘ | PAR6 4/5 |
| A21 X4-a | HC solves ≥6 of 9 SAT-solved tasks | ✔ | 9/9 |
| A21 X4-b | HC solves ≥2 of 6 SAT-exhausted tasks | ✔ | T13, LIN32 (+ADD3 1/5) |
| A21 X5 | slack sizes within [0.3×,5×], 5/5 | ✔ |  |
| A22 | curriculum explains PAR_k (rise ≥5× or fail) | ✘ | PAR6 ×0.25, PAR7 ×14, all 5/5; falsifier not met either |
| A23 (a) | P=200k ≥2× cheaper on T13, LIN32; ADD3 ≥3/5 | ✔ | ×3.0, ×2.25, 4/5 |
| A23 (b) | P=2,000 worse on LIN32 | ✔ | 0/5 |
| A25 (a) | ADD4 solved ≥1/5 | ✘ | 0/10 |
| A25 (b) | DOT35, MUXAS ≤1/5 | ✘ | MUXAS 5/5 |
| A25 (c) | ADD3 no-restart ≤2× of P=2M | ✘ | 2/5 solved |
| A27 (a) | ADD4 ≥1/5 at 5×10⁸ | ✘ | 0/5 |
| A27 (b) | DOT35 ≤1/5 at 5×10⁸ | ✘ | 3/5 |
| A28 ES-a (train) | train-fit ≥4/5 on RUNPAR, ADD, SUB, 3a | ✘ | ADD only |
| A28 ES-a (exact) | exact ≤1/5 on ADD, SUB, 3a, PAR4, MOD4HI | ✔ |  |
| A28 ES-b | PAR4 train-fit ≤2/5 | ✔ | 1/5 |
| A28 ES-c | ES never exact at lower cost than HC | ✘ | ADD 2,647, SUB 1,040 (1/5 seeds each) |
| A28 GA-a | GA ≥2× cheaper on ≤1 of 7 and worse on ≥5 | ✔ | 0 of 7; 7 of 7 |
| A28 AP-a | ≥95% accuracy in ≥4/5, cost within 3× | ✔ |  |
| A28 AP-b | exact in ≤3/5 | ✘ | 5/5 on all four |
| A29 T1 | a=3.5 needs n≥7, a=3 infeasible | ✔ |  |
| A29 T2 | Luby within 2× on all 7, ADD3/MUXAS 5/5 | ✘ | 4 of 7 >2×; ADD3 3/5 |
| A29 T3 (a) | warm start ≥5× for ADD↔SUB | ✘ | ADD→SUB ×20, SUB→ADD ×1.1 |
| A29 T3 (b) | warm start ≥2× on ≥2 of 4 other pairs | ✔ | T7→T10, T10→T9 |

## III.5 Threats to validity and what this does not show

- **Not new algorithms.** HC with neutral moves is the (1+1) evolution strategy with neutral drift that Cartesian GP uses for circuits (literature found by web search; I read result snippets, not the papers: Kalkreuth 2022 on (1+λ) CGP and neutrality; Vasicek et al., EuroGP 2015, on neutral mutations in circuit evolution), and SAT/SMT program synthesis is established. What is new here is only the measurement on this particular decoder and task set, and the counter-evidence to my own hypotheses.
- **Oracle sizes and tasks.** (m,g) was given (X5/MOD3Z weaken this concern for HC and SAT); tasks are exact, noise-free bit-serial functions chosen by me, mostly from Part II. No natural data, no learned libraries.
- **Supervision.** Labelled input/output streams from an exact oracle, 768 bits; programs verified on exhaustive short and random longer streams (not formally).
- **Tuning leak.** Restart patience was tuned after seeing results on the same tasks (A23, A25, A27). Reported "best P" numbers are optimistic. GA and ES were not tuned at all (default settings only), so their comparison to a tuned HC is unfair to them.
- **Small seeds.** 5 seeds; within-task spread is up to ×20 (PAR6, PAR7), so medians between neighbouring tasks are not reliably ordered.
- **Timing.** Several runs shared the 4 CPUs; evaluation counts are exact, seconds are approximate.
- **Scale.** The largest solved program is 138 bits (10 gates, 5 registers); ADD4 (206 bits) and DOT35 were not solved. Nothing here says the method reaches the size of useful models.

## III.6 What this means for the thesis

Supported: program search over raw binary code is not blocked by brute force; the loop (feedback) is found by search, not hand-coded; a search over bits is robust to label noise through its small size; the real-valued RNN gets approximate fits cheaply but does not become the exact procedure at these sizes.

Not supported or refuted: "no partial credit for XOR-like structure" (mine); exact per-slot resynthesis beats blind flips (mine); that hill climbing is a *better learner* than gradient methods in general (untested).

Where I disagree with the framing "pure search vs. evolution": the HC used here already is evolution (without crossover); a population with crossover was *worse* on 7 of 7 tasks (III.2), so the evidence says the useful ingredients are neutral drift and restarts, not population recombination. I did not test the ingredient you may care most about: approximate, relaxed objectives on data with no exact program.

## III.7 Next experiments I would run (not run)

1. HC and SAT over *library-call* programs (Part II's linking) to see whether composition moves the 200-bit frontier.
2. Tasks with no exact program (noisy sources, natural bit streams) under an MDL objective: does a short discrete program still beat the RNN?
3. Progressive relaxation as growth: start at small (m,g), grow when stalled (NEAT-like), compared with fixed oversized (m,g) which X5 showed is free for ADD.
4. Learned proposal distributions over bit flips (the one ingredient of deep learning not yet used).
