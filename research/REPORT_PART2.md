# Part II: building the proposed system (binary programs, whole-program search, linking, JNZ machine code)

**Status: not a breakthrough, but this part does test your proposal, which Part I did not.** Part I (`REPORT.md`) ran existing methods and said nothing about your architecture. Part II builds a version of it and measures it, with predictions written before the runs (`PROTOCOL.md` A15, A16; results and every deviation in A17, A18). Everything that is *searched* is discrete (bits, LUT gates, jumps). Floating point appears only in the gradient-trained baselines. Scale is still tiny (≤ ~130-bit programs, bit-serial arithmetic and stream tasks, CPU only).

## What was built

- **Programs are raw bitstrings.** `bfn/bitcode.py` and `bfn/isa.py` are total decoders: every bitstring of the right length is a valid program. Search runs over the bits.
- **Decoder 1, a clocked binary function network:** registers plus 2-input LUT gates wired by pointers; recurrence comes from the clock, and a loop is simply a register whose next-value pointer depends on itself. A 5-gate, 1-register serial adder is 52 bits.
- **Decoder 2, your JNZ machine code:** 4 instruction types (LUT, IN, OUT, JNZ), 1-bit registers, a constant-1 register so `JNZ r3,t` is a jump. Loops exist only if search finds a backward jump.
- **Search:** shortest-first enumeration over bitstrings (numba, up to ~35 bits); SAT whole-program synthesis with counterexample-guided refinement; and a **library-linking search** (bottom-up closure over behaviours with observational-equivalence pruning) where a program is a few *calls* to stored modules with pointer arguments.
- **Turing completeness:** the finite network is only a finite-state machine, so unbounded memory behind binary pointers is added; checked by compiling random 2-counter machines into LUT gates with counters held as ripple-carry bit lists (E0).

## Summary of results

1. **Binary programs are searchable, and loops get found.** Shortest-first search over raw bitstrings finds running parity at 10 bits (1.3k programs scanned), a 3-phase clock at 14, a mod-4 counter's high bit at 35 bits (3.6×10¹⁰ programs). 7 of the 8 network programs found contain a register-feedback loop; all 5 JNZ programs contain a backward jump. No loop construct was supplied. Brute force stops near 35–40 bits (mod-3 counting was not found within 37). SAT synthesis goes much further (52-bit serial adder in 1.8k conflicts) and then hits a budget wall near 100–130 bits, as in Part I.
2. **Turing completeness holds by construction and the compile check agrees:** 300/300 random 2-counter machines reproduce the reference trace exactly (93k steps, mean 72 gates). The check detects corrupted gates only when the run exercises them (54 of 100 mutants), so it is a sanity check, not a proof.
3. **Linking is where the gain is, as you predicted.** Programs of 2–3 calls (10–18 bits of wiring) solve tasks whose flat circuits are 42–128 bits. Flat whole-program SAT with the given sizes solved 1 of the 7 gate-heavy tasks within 2×10⁶ conflicts; the linking search solved 6 of those 7 (all but MUXAS) in ≤ 377k candidate applications, every solution exact on exhaustive short and random long streams (0 errors in 46 reported solutions).
4. **But reuse is not free.** On deep chains the accumulated library is 25× (7a) and 110× (15a) cheaper than a library of leaf modules only, yet on 6 of 15 comparable tasks accumulation made search *slower* (up to 9×). Distractor modules cost only ∝ N^0.56, much milder than I predicted, but a usage-ranked working set (the "knowledge loaded into RAM") lost the needed module 2 times out of 15 when that module had not been used before. The closure search hits a wall at about 5 calls: MUXAS (needs 5) was not found, even with 3M behaviours.
5. **Pointers into any neuron (your "no hierarchy" version):** on 13 ordinary tasks they cost 1.6–6.6× more candidates than interface-only pointers and never less. On the two tasks whose target *is* an internal signal (the carry or borrow stream) they find a 1-call program in 60–76 applications versus 6k–33k. So neither version dominates; the evidence supports having both, with interface pointers tried first and internal pointers as a relaxation.
6. **JNZ machine code versus the clocked network:** for per-symbol stream tasks the network is the better prior (network solved 7 of 9 tasks within 28 bits; JNZ code 3 of 9 within 30 bits). For tasks the network cannot express at all (changing the output rate) JNZ code solves 2 of 3 in 19 bits (`IN; OUT; OUT; JNZ` doubles every bit). It also solved "all ones so far" with *no state register*: the program counter held the state. The right substrate probably needs both.
7. **Gradient baselines are strong on small finite-state arithmetic.** An LSTM trained on 8-tick streams extrapolates exactly to 64 ticks on 7 of 11 tasks (≥ 0.996), nearly on one (0.969), and fails on 7a, 13a and 3a+5b (≤ 0.003) despite fitting them at the training length. It needed about 10× more labelled ticks than SAT synthesis for the adder (1,024 vs 109). My transformer never trained (chance loss), which is a training failure and not a finding about transformers.
8. **What this still does not show:** that the system matches deep learning on noisy or natural data (not run), that libraries and curricula can be *learned* (the task order, the gate set and the specifications are mine), or that linking works inside the JNZ decoder (linking was only built for the network decoder).

## II.1 Whole-program search over bitstrings

### Network decoder: shortest-first search over raw bitstrings (single input stream)
| task | bits found | (regs, gates) | feedback loop found | programs scanned (upper bound) |
|---|---|---|---|---|
| RUNPAR | 10 | (1, 1) | yes | 1.3e+03 |
| SEEN1 | 10 | (1, 1) | yes | 1.3e+03 |
| ALLONE | 18 | (1, 2) | yes | 2.8e+05 |
| DIFF | 10 | (1, 1) | no (pure delay) | 1.3e+03 |
| MOD3Z | **not found** within 37 bits | | | 3.57e+10 |
| MOD4HI | 35 | (2, 3) | yes | 3.6e+10 |
| CLK3 | 14 | (2, 1) | yes | 1.8e+04 |
| CLK2XOR | 18 | (1, 2) | yes | 2.8e+05 |
| NEG1 | 18 | (1, 2) | yes | 2.8e+05 |

Seven of the eight programs found contain a feedback loop (a register that depends on itself) with no loop primitive; DIFF is a pure delay. The 35-bit MOD4HI result took 3.6×10¹⁰ programs (about 6 minutes on 4 cores). Brute force is therefore a ~35–40-bit tool. SAT synthesis found the 52-bit serial adder in 1,809 conflicts, the 52-bit serial subtractor in 5,149 and 18-bit negation in 35. These counts are exploratory (seen before the pre-registration, A15).

## II.2 Turing completeness (E0)

Random 2-counter machines (3–10 states, counters 0–5, ≤ 500 steps) compiled to 2-input LUT networks plus ripple-carry counters (16-bit here; width is a resource, not part of the program). 300/300 traces identical to a reference simulator; 115 machines halted; no overflow trap. Corrupting a single random gate changed the trace in 54 of 100 cases. Counters are an *added unbounded-memory primitive built from the same gates*; I did not search for the counter itself in Part II.

## II.3 JNZ machine code versus the clocked network (A16)

### JNZ machine code (ISA) vs clocked network, same tasks, same shortest-first protocol
| task | network bits | ISA bits | ISA program | backward JNZ |
|---|---|---|---|---|
| RUNPAR | 10 | 27 | `IN r1; r0=lut0110(r1,r0); OUT r0; JNZ r3,0` | yes |
| SEEN1 | 10 | 27 | `IN r1; r0=lut1110(r1,r0); OUT r0; JNZ r3,0` | yes |
| ALLONE | 18 | 26 | `IN r1; OUT r1; JNZ r1,0; IN r0; JNZ r3,1` | yes |
| DIFF | 10 | **not found** within 30 | | |
| MOD3Z | not found (≤37) | **not found** within 30 | | |
| MOD4HI | 35 | **not found** within 30 | | |
| CLK3 | 14 | **not found** within 30 | | |
| CLK2XOR | 18 | **not found** within 30 | | |
| NEG1 | 18 | **not found** within 30 | | |
| DOUBLE | cannot express (1 output per input tick) | 19 | `IN r0; OUT r0; OUT r0; JNZ r3,0` | yes |
| PAIRXOR | cannot express (1 output per input tick) | **not found** within 30 | | |
| DROPODD | cannot express (1 output per input tick) | 19 | `IN r0; OUT r0; IN r0; JNZ r3,0` | yes |

Reading it: the ISA needs 1.4×–2.7× the bits on the three shared tasks it solves and ≥ 1.7×–3× on four it does not solve within 30 bits (the cap was reduced from 34 to 30 for compute, so MOD3Z and MOD4HI, which the network needs 35+ bits for, are uninformative). The clocked network cannot express the three rate-changing tasks at all; the ISA solves two in 19 bits. The third, PAIRXOR, was not found, but its natural program (`IN; IN; LUT; OUT; JNZ`) is 12+4+4+4+7 = 31 bits, one bit beyond the lowered cap, so that miss is a cap effect and not evidence about the ISA. My pre-registered "≥ 2× bits on every shared task" was false (ALLONE 26 vs 18). The program for ALLONE keeps its state in the program counter, a trick the register-only network cannot use.

## II.4 Library linking (E1, A15)

Leaves (SAT, whole-program): serial ADD (1.8k conflicts), SUB (5.1k), NEG (35 conflicts), plus a delay D and 4 gates. A composite task is a wiring of calls to library modules. Three regimes: **leaf** (library = leaves only), **interface** (accumulating library, pointers to module outputs only), **internal** (same library, pointers to any internal register or gate). Cost = candidate applications evaluated before the exact program appears; flat cost = SAT conflicts with the pre-registered (m,g).

### E1: apps (candidate applications) / calls to find an exact program; flat = SAT conflicts at the pre-registered (m,g)
| task | flat SAT (m,g): conflicts | leaf library | accumulating library (interface) | accumulating + pointers into any neuron |
|---|---|---|---|---|
| T3 | (2,5): 3,067 | 181 / 2c | 181 / 2c | 295 / 2c |
| T5 | (3,5): 26,909 | 1,161 / 3c | 1,745 / 3c | 7,699 / 3c |
| T6 | (3,5): 5,941 | 1,035 / 3c | 230 / 2c | 550 / 2c |
| T7 | (4,5): 27,861 | 7,619 / 4c | 304 / 2c | 684 / 2c |
| T9 | (4,5): 109,808 | 7,619 / 4c | 465 / 2c | 1,167 / 2c |
| T10 | (4,5): 232,675 | 6,890 / 4c | 335 / 2c | 863 / 2c |
| T13 | (5,10): **budget (2M)** | 51,692 / 5c | 5,747 / 3c | 37,620 / 3c |
| T15 | (5,5): 161,258 | 69,893 / 5c | 636 / 2c | 1,743 / 2c |
| LIN21 | (2,5): 29,066 | 580 / 2c | 1,212 / 2c | 3,587 / 2c |
| LIN32 | (4,10): **budget (2M)** | 6,915 / 3c | 2,428 / 2c | 7,902 / 2c |
| T3mB | (3,10): 230,059 | 6,915 / 3c | 1,992 / 2c | 7,602 / 2c |
| ADD3 | (2,10): **budget (2M)** | 1,391 / 2c | 3,614 / 2c | 15,053 / 2c |
| ADD4 | (3,15): **budget (2M)** | 66,150 / 3c | 377,082 / 3c | **fail** (mem, 215k apps) |
| DOT35 | (6,15): **budget (2M)** | **fail** (mem, 926k apps) | 3,756 / 2c | 15,240 / 2c |
| MUXAS | (2,13): **budget (2M)** | **fail** (mem, 848k apps) | **fail** (mem, 643k apps) | **fail** (mem, 172k apps) |
| CARRY | (1,4): 1,797 | 3,640 / 3c | 33,006 / 3c | 60 / 1c |
| BORROW | (1,4): 388 | 3,640 / 3c | 5,964 / 2c | 76 / 1c |

Programs found by the interface regime (accumulating library):
- T3: `ADD(x, D(x))`
- T5: `ADD(x, D(D(x)))`
- T6: `D(T3(x))`
- T7: `ADD(x, T6(x))`
- T9: `T3(T3(x))`
- T10: `D(T5(x))`
- T13: `ADD(x, D(T6(x)))`
- T15: `T3(T5(x))`
- LIN21: `ADD(x, ADD(x, y))`
- LIN32: `LIN21(x, LIN21(y, x))`
- T3mB: `SUB(T3(x), y)`
- ADD3: `ADD(x, ADD(y, z))`
- ADD4: `ADD(x, ADD(y, ADD(z, w)))`
- DOT35: `LIN32(ADD(x, y), y)`
- CARRY: `XOR(x, XOR(y, ADD(x, y)))`
- BORROW: `CARRY(y, XOR(x, 1))`

Notes: (1) "c" = calls. (2) The wiring sizes (10–18 bits) exclude the bits of the library modules themselves (18–128 bits each, amortized). (3) Several found programs are shorter than my hand-built references: `2a+b` is `ADD(x, ADD(x, y))` (adding a stream to itself doubles it), and a size scan found 3a as a flat (2 registers, 3 gates) circuit in 1,044 conflicts, so my "oracle sizes" for flat SAT were not minimal. (4) MUXAS = `s ? a+b : a−b` needs 5 calls; the behaviour table overflowed 350k (and 3M) entries.

## II.5 The knowledge store: bloat and a working set (E3)

### E3: library bloat (apps to find 7a; 3 seeds)
| distractor modules N | library size | mean apps | ×N=0 |
|---|---|---|---|
| 0 | 11 | 304 | 1.0 |
| 8 | 19 | 500 | 1.6 |
| 16 | 27 | 558 | 1.8 |
| 32 | 43 | 761 | 2.5 |
| 64 | 75 | 1,220 | 4.0 |

Working set (top-k by past usage, random tie-break; 3 seeds × 5 values of N = 15 runs per row):
| task | k | found | median apps among found |
|---|---|---|---|
| T7 | 8 | 15/15 | 458 |
| T7 | 12 | 15/15 | 735 |
| T3mB | 8 | 13/15 | 1,210 |
| T3mB | 12 | 15/15 | 2,088 |

Bloat is mild here (∝ N^0.56) because the distractors are random small circuits that rarely compose into anything the target needs, and the target takes only 2 calls; a deeper target or adversarial distractors would hurt more. A working set of 8 modules chosen by past usage is about 1.5× the cost of the clean library but is **not safe**: the needed module (SUB) had never been used, and 2 of 15 runs missed it. This is a cost-versus-recall tradeoff. The random-ranking control (run afterwards, A17 addendum) shows how much the ranking is worth: with 64 distractors a *random* 8-module working set contains what is needed only 5 times in 30 (17%), against 15/15 (7a) and 13/15 (3a−b) for the usage-ranked set.

## II.6 Gradient-trained baselines (E2)

### E2: gradient-trained baselines (train on 8-tick streams, 3000 steps, 20,000-sequence pool); fraction of random streams with ALL outputs right
| task | model | @8 | @16 | @32 | @64 |
|---|---|---|---|---|---|
| ADD | lstm | 1.000 | 1.000 | 1.000 | 1.000 |
| ADD | tf | 0.005 | 0.000 | 0.000 | 0.000 |
| SUB | lstm | 1.000 | 1.000 | 1.000 | 1.000 |
| NEG | lstm | 1.000 | 1.000 | 1.000 | 1.000 |
| T3 | lstm | 1.000 | 1.000 | 1.000 | 1.000 |
| T3 | tf | 0.010 | 0.000 | 0.000 | 0.000 |
| T5 | lstm | 1.000 | 1.000 | 1.000 | 1.000 |
| T7 | lstm | 1.000 | 0.751 | 0.183 | 0.003 |
| T7 | tf | 0.004 | 0.000 | 0.000 | 0.000 |
| T13 | lstm | 1.000 | 0.230 | 0.021 | 0.000 |
| LIN32 | lstm | 1.000 | 0.998 | 0.989 | 0.969 |
| ADD3 | lstm | 1.000 | 1.000 | 1.000 | 1.000 |
| ADD3 | tf | 0.004 | 0.000 | 0.000 | 0.000 |
| ADD4 | lstm | 1.000 | 1.000 | 0.998 | 0.996 |
| DOT35 | lstm | 0.995 | 0.301 | 0.001 | 0.000 |

Sample efficiency, LSTM on ADD (n distinct 8-tick training sequences → exact@64, 2 seeds):
| n sequences | training ticks | exact@64 |
|---|---|---|
| 8 | 64 | [0.0, 0.0] |
| 16 | 128 | [0.0, 0.0] |
| 32 | 256 | [0.0, 0.0] |
| 64 | 512 | [0.0, 0.0] |
| 128 | 1024 | [0.9355, 1.0] |
| 512 | 4096 | [0.8935, 0.9975] |
| 2048 | 16384 | [1.0, 0.9925] |

What the table says:
- **LSTM** (2 layers, hidden 128; 3,000 steps on a 20,000-sequence pool of 8-tick streams; 1 seed) fits every task at the training length (≥ 0.995 all-outputs-correct) and **extrapolates exactly to 64 ticks on ADD, SUB, NEG, 3a, 5a, a+b+c and a+b+c+d (≥ 0.996)**, and nearly on 3a+2b (0.969). It **fails to extrapolate on 7a (0.003), 13a (0.000) and 3a+5b (0.000)**. Those are tasks needing more carry/delay state, and (7a aside) the same tasks that flat SAT could not solve within budget (13a, 3a+5b) but linking solved in 5,747 and 3,756 applications. So plain gradient descent on a recurrent net is a strong baseline on small finite-state arithmetic, and the failure point is state size, not "algebra" as such. Both facts are single-seed, fixed-budget observations.
- **Transformer** (causal, sinusoidal positions, d=128, 3 layers, lr 3×10⁻³, 3,000 steps) stayed at chance loss on ADD, 3a, 7a and a+b+c (loss 0.57–0.69, 0% exact). This is a **training failure** (the same as in Part I), not evidence about what transformers can learn; I did not tune it, and it ran on 4 tasks only.
- **Sample efficiency** (LSTM on ADD): 0 of 8 runs at ≤ 64 training sequences (≤ 512 labelled ticks) generalized; at 128 sequences (1,024 ticks) two runs reached 0.94 and 1.00; noisy above that. The SAT synthesizer found the exact 52-bit adder from **109 labelled ticks** (24 sequences of length 6, one SAT call). So the search needs about 10× fewer labelled ticks (5× fewer sequences), not the ≥ 100× I predicted. Rough compute: SAT 0.1–0.5 s per leaf, LSTM 40–110 s per task (measured under contention, indicative only).

## II.7 Scorecard (A15, A16; details and deviations in A17)

| id | prediction | outcome |
|---|---|---|
| E0 | 100% trace agreement | **true** (300/300) |
| E1-a | ≤ 6-gate tasks ≤ 2×10⁵ conflicts (flat); ≤ 2 of 7 heavy solved | light: **false by 16%** (T10 232,675); heavy: **true** (1 of 7) |
| E1-b | library finds all 17 exactly, ≤ 5 calls, ≤ 10⁶ applications | **false**: MUXAS unsolved (16 of 17); no validation errors |
| E1-c | accumulation ≥ 3× fewer candidates (median) | **true** (3.99×), but slower on 6 of 15 tasks |
| E1-d | internal pointers ≥ 3× costlier on ≥ 80% of ordinary tasks; 1-call vs ≥ 3 calls on carry/borrow | **half**: costlier on 13/13 but ≥ 3× on only 6/13; carry 1 vs 3 calls ✓, borrow 1 vs 2 calls ✗ |
| E1-e | ≥ ×5 candidates per extra call | **marginally false** (×4.7 geometric mean) |
| E1-f | unknown (m,g) costs ≥ 10× on ≥ half | **false/inconclusive** (T3 cheaper; T7 ≈ 72×; MUXAS both budget) |
| E3-a | bloat ≥ N^1.5 | **false** (N^0.56) |
| E3-b | usage-ranked top-8 within 2× of clean library | **true for k = 8** (1.5×), false for k = 12 (2.4×); 2/15 recall misses |
| ISA-a | ISA ≥ 2× bits on every shared task | **false** (ALLONE 1.4×) |
| ISA-b | ISA solves ≤ 5 of 9 within the cap | **true** (3 of 9, at 30 bits) |
| ISA-c | ISA solves DOUBLE and DROPODD; network cannot express any | **true for 2 of 3**; PAIRXOR not found within 30 bits |
| ISA-d | every ISA solution contains a backward JNZ | **true** (5/5) |
| E2-a | LSTM ≥ 0.99 on ≥ 3 of {ADD, SUB, NEG, 3a, 5a}; < 0.90 on ≥ 2 of {13a, 3a+2b, a+b+c+d, 3a+5b} | **true** (5 of 5; 13a and 3a+5b at 0.000) |
| E2-b | transformer < 0.5 everywhere except possibly ADD/NEG; ≥ 0.9 on 3a, 7a or a+b+c would falsify | **true but uninformative**: it never trained (chance loss) |
| E2-c | LSTM needs ≥ 100× the examples of the search for 0.99 on ADD | **false**: ≈ 10× labelled ticks (≈ 1,024 vs 109) |

## II.8 What this means for the thesis

- **Supported (on these tasks):** programs as bitstrings searched without algebra; loops found rather than supplied; reuse by linking collapsing both the length and the search cost of programs flat search cannot reach; value of pointers into internals when the target is internal; JNZ-style control flow for tasks the clocked network cannot express.
- **Supported against your wording, by my measurement:** a loop-free, per-tick network is a much better search prior for streaming tasks than explicit jumps (7/9 vs 3/9 within the cap); pointers into every neuron cost more in the general case; unconstrained library growth needs retrieval, and retrieval costs recall.
- **My predictions that were wrong:** that flat search fails on shift-register-heavy multiplications (it did not; SAT solves them in ≤ 2.3×10⁵ conflicts); that library bloat would be steep; that I could name carry/borrow program sizes in advance; and the exact ×5-per-call branching.
- **Untested:** matching deep learning on noisy or natural data; learned (not curated) libraries and curricula; linking inside machine code (CALL/RET); more than ~130-bit programs; whether the closure wall at ~5 calls moves with learned guidance.

## II.9 Related work and what is new

OOPS (Schmidhuber, *Machine Learning* 54, 2004) is the same loop: Levin-style search over programs on a universal machine, with solutions to earlier tasks stored and callable by later ones, with an optimality argument. DreamCoder learns such libraries from task streams. Bottom-up enumeration with observational-equivalence pruning is standard in program synthesis (e.g. Probe, OOPSLA 2020). SAT exact synthesis of logic networks and finite-state transducers is established. I did a short, snippet-level web check of OOPS and bottom-up synthesis, not a literature review, so "I did not find it" is weak evidence. **I do not claim novelty for the architecture**; what may be new is only the particular measurements here (interface versus internal pointers, network versus JNZ decoder on the same tasks, usage-ranked working set), and I did not search for prior versions of those.

## II.10 Limitations

Hand-picked task order, gate set and specifications; bit-serial arithmetic only; behaviour equality by random testing (validated afterwards); every cost count depends on my bit-accounting and test-suite size; the closure search holds behaviours in memory (350k cap); 1 seed for DL baselines and flat SAT; gradient baselines are lightly tuned; wall-clock was measured under contention and is not used; JNZ search limited to 30 bits and 3 mutable 1-bit registers.

## II.11 Next steps

1. CALL/RET and a pointer-addressed store inside the JNZ decoder, so linking and control flow are one system.
2. Learn the library and curriculum order instead of supplying them (compression-driven module extraction).
3. A tiered pointer policy: interface first, internal on failure; and 3-input control modules (a mux) to get past the 5-call wall.
4. A noise/MDL objective and a DL-turf task, the real test of "match or beat".
5. Put the counter (unbounded memory) inside the searched library and search a task that needs it.

## II.12 Reproduce

`source /root/sandbox/env.sh; cd bfn`. Code: `mealy.py`, `bitcode.py`, `isa.py`, `sat_transducer.py`, `link_search.py`, `tc_check.py`, `dl_baseline.py`; runners `run_bitsearch.py`, `run_isa_search.py`, `run_E1_flat.py`, `run_E1.py`, `run_E1_muxas.py`, `run_E1f.py`, `run_E3.py`, `tc_check.py`; tables from raw results by `make_tables.py`; raw data `results/bfn_*.jsonl`.
