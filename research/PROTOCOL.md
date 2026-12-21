# Research protocol: where does "ML as program search" actually hit a wall?

Status: PRE-REGISTERED before any experiment was run (predictions in §4 were written first;
results are in REPORT.md and must be compared against this file, not reinterpreted).

## 1. Question

Learning = finding a program consistent with data. The standing worry is that program search is
exponentially expensive, while gradient descent (GD) over continuous parameters is cheap but
gives up loops/iteration and (we suspect) the shortest explanation.

Target quantity (Levin-style): for a task T, find the program P minimizing
`Kt(P) = |P| + log(runtime)` that fits the data, and measure the **search cost** paid to find it.

Concrete question: **as the size of the true program grows, how does search cost grow for
different search procedures, and does the found program generalize beyond the training lengths?**

This replaces the vague "is there a better framework" with something measurable:
(search cost) vs (description length) vs (out-of-distribution generalization), per method.

## 2. Why this is the right first cut (reasoning, not proof)

- Credit assignment is the crux. GD gets ~N numbers per backward pass; naive discrete search gets
  ~1 bit per evaluation. A competing method must supply *some* credit signal:
  gradient (relaxation), conflict-driven clause learning (SAT/CDCL), or population statistics
  (evolution). These are the three candidates compared.
- The smallest class with iteration + state is the finite-state machine (DFA/Moore machine).
  It is a loop with a tiny state, exactly the structure parity/counting/addition have, and
  exact synthesis is a well-studied NP-hard problem, so "huge search space" is real, not assumed.
- Non-regular tasks (Dyck-1) are included as a boundary case: they test whether the *primitive set*
  (the prior) matters more than search power.

## 3. Setup

Tasks (sequence -> class), train on lengths 1..12, test at 24, 48, 96, 200:
| task | true program | min size |
|---|---|---|
| parity | DFA | 2 states |
| mod3 | DFA | 3 states |
| window3 (oldest of last 3 bits) | DFA | 8 states |
| random DFA, K=3..16 | DFA | K states (scaling study) |
| Dyck-1 balanced parens | 1-counter machine (NOT a DFA) | 1 state + counter |
| a^n b^n | 2-state counter machine | 2 states + counter |

Methods:
- `transformer`: small, sinusoidal positions, trained by GD on fresh samples (most favorable data regime).
- `lstm`: same budget.
- `softfsm`: differentiable DFA (softmax transition tensors), GD, then discretize. "Relaxed program with a loop".
- `sat`: exact minimal Moore-machine identification via CDCL (pysat/Glucose4), K increasing.
- `hill`: (1+1) evolutionary hill climbing on DFA tables with restarts ("brute-force-like").
- `counter-enum`: exhaustive enumeration of 1/2-state counter machines (primitive-set experiment).

Metrics: ID accuracy; OOD accuracy per length; exact-equivalence to target (DFA tasks);
program size in bits; cost = SAT conflicts / hill-climb evaluations / GD steps x tokens, plus wall seconds
(4 CPU cores, no GPU); success rate over seeds.

Sample regime: nets get fresh unlimited data; program-search methods get N training strings (N varied).
The data-efficiency gap is therefore *upper-bounded in the nets' favor* on data, but the DFA hypothesis
class is a far stronger prior than a transformer's. Both facts are reported; neither is hidden.

## 4. Predictions (written before running anything)

- P1. Transformer/LSTM: ID acc >= 95% on parity, mod3; OOD (4x length and up) clearly degraded for the
  transformer (parity/mod3 <= 70%); LSTM better but not reliably 100% across seeds.
- P2. SAT recovers the exact target (equivalence=True) for parity, mod3, window3 with <= ~300 samples,
  in < 10 s, and hence OOD acc = 100%.
- P3. softfsm at K = true size: succeeds on parity/mod3 in most seeds; success rate falls as K grows
  (< 50% at K >= 8) from local minima / symmetry.
- P4. hill climbing works for K <= 3, fails (within 1e6 evaluations) for K >= 6.
- P5. Scaling study (random DFA): SAT cost grows super-polynomially in K and becomes the wall somewhere
  around K ~ 12-20 (conflict budget exhausted); softfsm wall arrives earlier; hill earliest.
- P6. Dyck-1: every DFA-class method (sat, softfsm, hill) fits train perfectly but fails OOD
  (<= 60% at 4x length with balanced classes) because the minimal *consistent* DFA is a depth-bounded counter.
  Nets also degrade OOD. `counter-enum` finds the 1-state counter machine instantly and gets 100% OOD.
- P7 (headline). The ranking by "cost to reach OOD-correct program" will depend more on the
  *hypothesis class (primitives)* than on the search algorithm: right class + dumb search beats
  wrong class + powerful search.

## 5. What would change my mind (falsifiers)

- P2/P3 false in the opposite direction (softfsm matches sat cost at K>=12) => relaxation is more
  competitive than assumed; then the gradient-credit argument is not the whole story.
- P6/P7 false (a DFA-class method generalizes on Dyck-1, or counter-enum is not clearly cheaper)
  => primitive choice matters less than I think.
- If sat time is polynomial in K up to K=20 on random DFAs => "search space is huge" overstates the
  problem for this class.

## 6. Threats to validity (acknowledged up front)

- DFA/counter tasks are tiny and fully specified; success here does not imply success on language.
- The comparison is not compute-matched across paradigms (conflicts vs GD steps); wall time is reported as the common axis.
- Nets' OOD failure depends on positional encoding choice; one standard choice (sinusoidal) is tested.
- Seeds: 5 for stochastic methods; random DFAs: 10 per K. Small-sample CIs are wide and will be stated.

---
# AMENDMENTS (appended in order; nothing above was edited)

## A1. Bug found during setup (before any pre-registered result was computed)
Training sets lacked the empty string's label, so the start state's output was unconstrained and
exact-equivalence checks gave false negatives on ~half of window3 runs. Verified: the "wrong" machines had
start_out=1 and 0 disagreements on all 32,766 non-empty strings of length <=14. Fix: the empty string is
always included in training sets (`core.sample_strings`).

## A2. Post-hoc change (flagged): counter-machine primitive set
First version of the counter-machine class had no way to enter a dead state while the counter was non-zero,
so a^n b^n was unrepresentable at K=2 (search returned "none"). I added an explicit `dead` transition option
AFTER seeing this failure. This is a researcher degree of freedom: the primitive set was adjusted by hand to fit
the task. P6/P7 results for a^n b^n must be read with that in mind (Dyck-1 was found before the change, K=1).

## A3. Exploratory observations seen in smoke tests (NOT part of the formal runs)
- hill climbing solved window3 (K=8) in ~5e4 evaluations: contradicts the spirit of P4. To be re-tested properly
  on random (unstructured) machines in the scaling study before any conclusion.
- LSTM reached 100% OOD parity at 400 steps (contradicts the "not reliably 100%" part of P1 for parity at least);
  sinusoidal transformer stayed at chance OOD on parity.

## A4. Literature check (web search, standard mode, snippets only, not full-text)
- HRM (27M params) and TRM (~7M params; 45% ARC-AGI-1, 8% ARC-AGI-2 as reported by authors); independent analyses
  attribute much of the gain to deep supervision and heavy data augmentation. arXiv 2510.04871.
- SAT-based minimal FSM identification from examples is established (fbSAT arXiv 1907.03285; Ulyantsev et al. arXiv 1601.06945).
  SAT exact synthesis of logic networks is established (EPFL, Soeken et al.).
- Recurrent differentiable logic gate networks exist (RDDLGN, arXiv 2508.06097; evaluated on translation, not on
  exact length generalization).
- I did NOT find work on: SAT/CDCL-style search over a *hardware-primitive* program class (registers + gates) for
  learning algorithmic functions from few examples, compared head-to-head with GD models on exact length generalization
  AS A FUNCTION OF description length. Absence in a few snippet searches is weak evidence, not proof of novelty.
  Expect this to be incremental unless the scaling result is surprising.

## A5. Phase C hypotheses (written BEFORE implementing/running the circuit class)
Program class C_flat = Moore machine table (K states). Program class C_circ = sequential circuit: m 1-bit registers
(init 0), g 2-input gates (any of 16 Boolean functions) over wires {input bit, registers, earlier gates},
register next-state and output each = a selected wire. Both express the same machines; they differ in description
length: a task with 2^k flat states can have a circuit with ~k registers + O(k) gates.
Task families: window-k (shift register readout, flat K=2^k), mod-2^k counter of ones (flat K=2^k),
CRC-k style linear feedback checksum (flat K=2^k), and a negative control: random flat machines with K=2^k states.
- H8. SAT over C_circ recovers the exact structured target (equivalence on all strings up to length 16 and 0 errors at
  length 200) from <= 200 training strings for k up to at least 8, while flat SAT/softfsm/hill hit a wall (budget
  exhausted or inexact) by k = 5 (K=32). Cost for C_circ grows polynomially in k; flat grows exponentially.
- H9 (control). On random unstructured machines with K = 2^k flat states, C_circ gives NO advantage over C_flat
  (needs ~K log K gates; budget exhausted at the same K or earlier). If C_circ wins here too, then H8's win is
  not about structure and I misunderstand the mechanism.
- H10. LSTM/transformer trained by GD will fail exact OOD on CRC-k and counter-2^k for k >= 4 even though the
  circuit is tiny; if LSTM succeeds up to k=8 on CRC, "GD can't do this" is false for the recurrent class and the
  advantage of discrete search is only sample/time efficiency, which I will then quantify instead.
- H11 (Levin/MDL selection). A dovetailed search over {C_flat, C_circ, counter machines} with doubling budgets selects the
  correct class automatically (counter on Dyck/anbn; flat or circuit on the regular tasks), with total cost
  <= ~3x the cost of the best single class given an oracle choice.
Kill criteria: H8 false if circuit SAT does not beat flat at k>=5; H9 false (surprising) if circuit wins on unstructured too.

## A6. Test-distribution flaw found in review of Phase 1 (post-hoc fix, flagged)
The a^n b^n test negatives were single flips/swaps of 0^n 1^n; a DFA that merely checks the shape 0*1* scores ~99.9%
on them (one SAT run reported 0.999 OOD at length 200 with a 10-state DFA, which is impossible for the true language).
Fix: 1/3 of negatives are now near-misses 0^i 1^(l-i), i != l/2. The flawed a^n b^n rows are kept in
results/phase1_v1_anbn_flawed.jsonl for transparency; a^n b^n is re-run as results/phase1_anbn_v2.jsonl and only v2 is reported.
Dyck-1 negatives (flips, rotations, swaps) do not have this issue: a bounded-height DFA is not fooled by them at depth > bound.
Phase 1 outcome vs predictions (see REPORT.md): P1-LSTM FALSIFIED (LSTM 100% OOD on all regular tasks, 5/5 seeds, <=200 steps);
P4 FALSIFIED on structured task (hill solves window3 K=8, 5/5); P3 partly falsified (softfsm parity only 2/5 at 1500 steps).

## A7. Proposed Phase D (from discussion, NOT yet run; written down so it can't be tuned to results)
Idea (user): binary-only processor + separate fact store (disk -> RAM working memory); crystallized vs fluid split.
MDL reading: two-part code  |processor program| + |store data|. Incompressible facts belong in the store; compressible
regularities belong in the program. Task family: N random key->value facts plus a k-step rule over retrieved values
(e.g. XOR / compare / chain of k lookups). Predictions to test: (i) processor bits independent of N and exact for new N;
(ii) monolithic nets need parameters growing ~linearly in N (capacity ~2 bits/param is known, so this part is a replication,
not a discovery); (iii) the interesting unknown is the INTERFACE: can a binary processor learn to form addresses for
fuzzy/paraphrased queries (semantic hashing) with exact-match store? Falsifier: if exact-match addressing collapses under
query noise at modest noise rates, the binary-only store needs a learned similarity layer and the "pure binary" claim weakens.
Also pending: tune transformer baseline (ID acc was only 57-70% at 4000 steps, so its OOD failure is under-training,
not evidence about length generalization), and test whether a loop primitive rediscovers convolution/attention cheaply.

## A8. Phase E (pre-registered DISAGREEMENT with the user, not yet run): does composition need abstraction?
User hypothesis: novelty/creativity = synthesis of two distant procedures; therefore minimal hierarchy and pure dynamic
linking (pointers between procedures/neuron clusters, no layers) is best.
Assistant hypothesis: combination is cheap but SELECTION is expensive; with n procedures there are n^2 pairs / n^L chains,
and abstraction (types/interfaces, ranked reuse) is what prunes them. Layer order should be dynamic (agreed), abstraction should not be minimal.
Test: tasks = compositions of two procedures drawn from a library of primitive procedures (DFA/circuit/counter modules).
Conditions: (a) flat primitives only, no library; (b) learned library (compression-selected reusable modules) with typed/ranked linking;
(c) pure untyped dynamic linking: any module may feed any other. Metrics: search cost (SAT conflicts / evaluations) to an exact,
length-generalizing composed program; fraction of candidate links that are useful; library size vs n.
Predictions (assistant): cost(b) < cost(c) < cost(a), and the gap (b) vs (c) widens as library size n grows (n^2 pairs).
Predictions (user): cost(c) <= cost(b). Whichever is wrong is reported as wrong.
Caveat: "typed linking" is itself a hierarchy (interface compatibility); if (c) with learned similarity-ranking matches (b), then
the disagreement dissolves into definitions and I will say so.

## A9. Post-hoc finding from Phase C and its PRE-REGISTERED out-of-sample test (written before the test is run)
Observation (exploratory, found AFTER seeing Phase C data; NOT a confirmed result): over 53 exact SAT runs from the structured
families, log10(conflicts) ~ 0.0454*bits + 0.83 (joint, r=0.84); per class: circuit x10 per ~20 bits (r=0.86, n=44), flat table x10 per
~23 bits (r=0.98, n=9, but only 3 distinct bit values). Known weak points: wide scatter at fixed bits (up to ~170x), the flat slope rests
on 3 clusters, my bit-count formulas are ad hoc, and counter4 (98 bits) exceeds the budget of 2e6 although the fit predicts ~2e5.
FROZEN FIT (will not be refit before the test): log10(conflicts_pred) = 0.0454*bits + 0.83.
Test (Phase F): 16 random irredundant circuits, m in 2..5, g in 1..7, 200 training strings (len<=14), SAT with the TRUE (m,g) known,
budget 2e6 conflicts (budget-exhausted runs are censored at 2e6 and counted as residual >= observed lower bound).
Support criteria (all must hold to say "cost tracks program bits across random circuits"):
  (i) >= 70% of runs have |log10(obs) - log10(pred)| <= 1.0 ;  (ii) Spearman(bits, conflicts) >= 0.6.
Rejection: median |residual| > 1.5 orders of magnitude, or Spearman < 0.4 => the pattern only describes the families I hand-picked.
Even if supported, what it would show is empirical regularity for SAT-based exact synthesis at <= ~120 bits, not a law of learning.

## A10. Bug in the Phase C control (flat side), found during review of results
For random unstructured machines the empty string was labelled 0 regardless of the machine's true start-state output, so
the training data could contradict the target (two k=3 runs reported "unsat_all" for the true K=8: impossible). Structured-family
tasks were unaffected (their convention is empty -> 0). The circuit side drops empty strings and is unaffected.
Fix: label the empty string with machine.out[0]; flat control re-run as results/control_flat_v2.jsonl; only v2 is reported for flat.

## A11. Phase G (user's staged hybrid; pre-registered before running)
Hypothesis (user): train by gradient descent in a restricted class (no recurrence needed to fit the training range), then search a richer
class (loops/counters) for a compact program that reproduces the network, gaining speed and better extrapolation. Not guaranteed.
Miniature test: tasks Dyck-1 and a^n b^n (where nets fit train lengths <=12 but fail OOD). Train LSTM and transformer (seeds 0-2),
label 300 training-range strings with the NET's predictions (not ground truth), run the class-selection search (flat / circuit / counter),
evaluate the selected program against GROUND TRUTH at lengths 24-200 and compare with the net's own OOD accuracy.
Predictions: (i) when the net's agreement with ground truth on the distillation strings is >= 99%, the selected program is the counter
machine and scores >= 99% at length 200 (net itself ~0.4-0.5); (ii) when agreement is < 99% (label noise), exact consistency search
fails or returns a wrong program, showing the need for a noise-tolerant search; (iii) per-token operation count of the program is
>= 10^3 times lower than the net's. Falsifiers: program matches the net's OOD failure (distillation inherits the net's errors), or
exact search is not robust to a few wrong labels even at 99% agreement.

## A12. Phase G result so far + post-hoc extension (noise-tolerant search), predictions written BEFORE running G2
Phase G (exact consistency): in all 9 completed runs (the 3 remaining a^n b^n-transformer jobs were stopped to free CPU; LSTM and transformer on Dyck-1/a^n b^n, net-vs-truth agreement 90.3%-99.3% on the
300 distillation strings) the exact class-selection search returned NO program. The pre-registered falsifier fired:
exact search is NOT robust to a few wrong labels even at 99% agreement (prediction (i) fails as stated; (ii) holds).
Extension (post-hoc, flagged): fewest-mismatch counter-machine search (MDL with a noise term), error budget 5% of labels.
G2 predictions: (a) for nets with agreement >= 95% the fewest-mismatch counter machine has OOD accuracy >= 99% at length 200
(vs the net's ~0.4-0.5); (b) a flat-table baseline found by hill climbing on the same noisy labels inherits the OOD failure (<= 0.6 at 200);
(c) estimated per-token cost of the counter machine is >= 1000x below the net. Falsifier: the best-fit counter machine is a degenerate/
wrong machine whose OOD accuracy is no better than the flat baseline.

## A13. Correction of my reading of the user's "hybrid", and a pre-registered test of the ACTUAL proposal
User clarification: the hybrid is NOT "train by gradient descent, then distill". It is progressive relaxation of the program space: start in a
restricted class (as deep learning effectively does by skipping recurrence and most of the program space), then remove the restriction in steps
to gain capability/speed. The user personally prefers a non-hybrid design; this ladder involves no gradients, so it is pure program search with a
curriculum over classes. Phase G/G2 (net-as-label-oracle + program search) tested a DIFFERENT design and is reported as such, not as evidence for this one.
Ladder (cheapest first): S1 no recurrence = function of the last w bits (w = 1..6, a lookup table, translation-invariant like a convolution);
S2 finite state = flat Moore machine via SAT (K <= 10, 200k conflicts per K); S3 counter machine (K <= 2, enumeration).
Tasks: parity, mod3-is-0, window3, xorwin4, lfsr4, dyck1, a^n b^n (2 seeds). Metrics: stage that first yields a consistent program, CPU seconds spent
in failed earlier stages (overhead), CPU seconds of solving directly in the stage that succeeds, OOD accuracy at length 200 of the found program.
Predictions: (i) the ladder returns an OOD-exact program for every task whose target lies in some stage; (ii) when the target is in S1 (window3 only)
the ladder solves it >= 10x faster (CPU seconds) than direct flat SAT; (iii) total overhead from failed earlier stages is < 25% of the final stage's
cost for every task. Falsifier: a restricted-stage program that fits the training lengths but fails OOD (e.g. S1 window fit that generalizes wrongly) is
accepted by the ladder; then "restrict first" would lock in a wrong answer and the ladder needs a held-out length check before accepting a stage.

## A14. Result of A13 and a pre-registered remedy
A13 outcome: (ii) TRUE (window3 solved in S1 at ~0 CPU s vs ~0.3 s for flat SAT); (i) FALSE: on Dyck-1 the ladder accepted the first consistent program
(flat K=7, S2) which fails OOD (falsifier fired: "restrict first" locks in a wrong answer); lfsr4 found nothing (S2 capped at K<=10 but it needs 16);
(iii) FALSE for a^n b^n (failed S2 attempt cost ~10 CPU s vs ~3.4 s for the successful S3). Also noted: window_k and xorwin_k tasks are finite-window
functions (no recurrence needed; S1 solves xorwin4 at w=4), so the genuinely recurrent families in Phase C are lfsr and counter only.
Remedy (pre-registered before running): accept a stage only if its program scores >= 99% on a held-out validation set of LONGER strings
(lengths 14-24, labelled by the task) than any training string. Prediction: the validated ladder returns an OOD-exact program (>= 99% at length 200)
for window3, xorwin4, parity, mod3-is-0, Dyck-1 and a^n b^n; Dyck-1 is rejected at S2 and solved at S3. The overhead criterion (iii) will still fail for
a^n b^n (refuting S2 costs more than solving S3). Caveat stated in advance: this needs labelled longer strings, which is an extra assumption.

---
## A15 (Part II): build the user's actual proposal. Written BEFORE the E0/E1/E2/E3 main runs. (Never edit above; append only.)

**Why Part II exists.** Phases 1–G2 (A1–A14) ran existing methods (LSTM, SAT, hill climbing, soft FSM, counter-machine enumeration) on toy tasks. They did not build the user's proposal, so they say nothing for or against it. The user then asked for the proposal itself: *binary function networks, Turing complete, whole-program search (or approximation / shortest way to find), pointers and pure dynamic linking instead of layers, a knowledge store loaded to RAM, progressive relaxation; "it will find loops; binary code represents a program".* Part II builds that, and records where my judgment departs from the user's wording.

**Definition (the machine).** A program is a raw bitstring. A fixed total decoder (`bfn/bitcode.py`; every bitstring of the right length decodes to a valid network) turns it into a *clocked binary function network*: n_in input bits per tick, m 1-bit registers (init 0), g 2-input LUT gates (any of 16 functions) wired by pointers (wire indices) to inputs, registers or earlier gates; each register's next value and the output are pointers to wires. No loop construct exists; a loop is a register whose next-value pointer depends on that register, iterated by the clock. Unbounded memory (needed for Turing completeness) is added by memory/counters addressed by binary pointers (E0).

**Judgment calls where I depart from the user's wording (each one is testable and will be reported either way):**
1. *A fixed finite network is a finite-state machine, not Turing complete.* Turing completeness needs unbounded memory behind pointers. E0 checks this by compilation.
2. *Explicit-loop binary tape machines (Brainfuck-like) are a bad substrate for search*, because description length is the exponent of search cost (A9: ×10 per ~22 bits). By hand, parity needs about 11 instructions (~50 bits) on a loop-and-tape machine, versus 10 bits in the clocked network. So recurrence is supplied by the clock, not by loop instructions; loops themselves are still *found* (feedback pointers).
3. *Whole-program search alone is exponential in program length.* The only route past that wall is reuse (the user's library / dynamic linking). E1 measures it directly, including how much reuse helps and what it costs.
4. *Untyped pointers into any neuron vs interface-level linking* is a live disagreement (A8): user predicts pure untyped pointers are at least as good; I predict they cost more to search and rarely give shorter programs, except when the target itself is an internal signal.

**Exploratory results already seen before this pre-registration (disclosed, not predictions):**
- A hand-built 5-gate, 1-register serial adder is 52 bits and decodes/encodes exactly (round-trip tests pass).
- Shortest-first enumeration over raw bitstrings (≤ 28 bits, 10 classes), single input stream: found running parity, "seen a 1", "all ones so far", XOR of last two, a 3-phase clock (autonomous loop), `a xor (t mod 2)` and bit-serial negation, all at 10–18 bits; found neither mod-3 count nor mod-4 high bit within 28 bits (a 37-bit run was in progress). Every one except DIFF contained a feedback register (cycle). Results: `results/bfn_bitsearch.jsonl`.
- The SAT transducer synthesizer (CEGIS) found the 52-bit serial adder in ~1.8k conflicts, serial subtractor ~5k, negation 35.
- Calibration probes of the flat baseline with true (m,g): 3a (2,5): 3,067 conflicts; 7a=8a−a (4,5): 27,861; a+b+c (2,10): budget exhausted at 10⁶ conflicts. `results/bfn_probe_flat.jsonl`. These show flat search is *cheap* for shift-register-heavy tasks and expensive for gate-heavy ones. My original expectation (flat fails on 5a/7a) was wrong.

**E0: Turing completeness by compilation.** Compile random 2-counter (Minsky) machines to a binary-only network: LUT-gate control + state registers + two counters stored as binary bit-lists updated only by ripple gates (increment/decrement/zero test); unbounded width in principle, W=64 bits here with an overflow trap. Compare full traces (state, both counters) against a reference simulator for T ≤ 500 steps on 300 random machines.
- Prediction E0: 100% trace agreement on every machine that does not overflow W=64 (a failure means a compilation bug, to be fixed and logged, not a result).

**E1: library linking on a bit-serial arithmetic curriculum.** Streams are LSB-first, one bit per tick per input; outputs per tick; specs in `bfn/tasks.py`. Leaves (found by SAT whole-program search, oracle sizes): ADD, SUB, NEG, plus delay D. Composite tasks: T3, T5, T6, T7, T9, T10, T13, T15 (multipliers by constants), LIN21, LIN32, T3mB, ADD3, ADD4, DOT35, MUXAS, and two internal-signal tasks, CARRY and BORROW (the carry/borrow-in stream, which is an internal register of ADD/SUB). Reference sizes (m,g) for the flat baseline = flattened reference wiring, minimal by gates: T3 (2,5), T5 (3,5), T6 (3,5), T7 (4,5), T9 (4,5), T10 (4,5), T13 (5,10), T15 (5,5), LIN21 (2,5), LIN32 (4,10), T3mB (3,10), ADD3 (2,10), ADD4 (3,15), DOT35 (6,15), MUXAS (2,13), CARRY (1,4), BORROW (1,4).
Search methods on identical tasks:
 - (F) flat SAT with the reference (m,g) (oracle sizes; favours flat), budget 2×10⁶ conflicts; total CEGIS conflicts counted.
 - (R_iface) closure search over wirings of library modules with observational-equivalence dedupe; library = primitive gates {AND, OR, XOR, x∧¬y} + consts {0,1} + D + leaves + all previously solved composites (accumulating library, in the order above); only module outputs can be pointed at; size = number of calls; cap 6 calls and 5×10⁶ candidate applications.
 - (R_internal) same, but every internal register/gate signal of every leaf instance is also a pointer target (pointers to any neuron).
 - (R_leaf) as R_iface but the library holds only leaves (no accumulation).
Validation of every claimed solution: all sequences of length ≤ 8 (≤ 2 inputs) or ≤ 5 (3 inputs), ≤ 4 (4 inputs), plus 3,000 random sequences of length 48–64; "exact" = zero errors.
Predictions:
 - E1-a (flat): the 10 tasks with ≤ 6 reference gates are solved exactly with ≤ 2×10⁵ conflicts each; of the 7 tasks with ≥ 10 reference gates, at most 2 are solved within 2×10⁶ conflicts. Falsifier: ≥ 3 of the 7 gate-heavy tasks solved, or any light task above 2×10⁵.
 - E1-b (library, interface level): all 17 composite tasks (including the internal-signal ones, via ≥ 3 calls) are found exactly, each with ≤ 5 calls and ≤ 10⁶ candidate applications. Falsifier: any task unsolved at the cap, or any validation error.
 - E1-c (accumulation): R_iface needs a median ≥ 3× fewer candidates than R_leaf on the tasks whose R_leaf program needs ≥ 3 calls. Falsifier: ratio < 3.
 - E1-d (the disagreement, A8): R_internal costs ≥ 3× more candidates than R_iface on ≥ 80% of the non-internal tasks (user predicts ≤, I predict >). On CARRY and BORROW, R_internal finds a 1-call program and R_iface needs ≥ 3 calls (user's advantage, which I expect to be real). Falsifier of mine: R_internal ≤ R_iface cost on more than 20% of non-internal tasks.
 - E1-e (branching): candidates grow ≥ ×5 per additional call (extra size level). Falsifier: < ×5 (would be good news for the library idea).
 - E1-f (flat with unknown size): scanning (m,g) in increasing size, instead of oracle sizes, costs ≥ 10× the oracle-size cost on at least half of the tasks tested (3 tasks: T3, T7, MUXAS), counted in conflicts including unsat proofs. (Cheap to refute.)

**E2: deep-learning baselines on the same tasks.** LSTM (hidden 128, 2 layers) and a causal transformer (d=128, 3 layers), per-tick output, trained on ≤ 8-tick streams (≤ 20,000 sequences, ≤ 3,000 steps), tested on 64-tick streams; metric = fraction of sequences with all outputs correct ("seq-exact @64"); also count training sequences used. Tasks: ADD, SUB, NEG, T3, T5, T7, T13, LIN32, ADD3, ADD4, DOT35.
 - E2-a: LSTM seq-exact @64 ≥ 0.99 on at least 3 of {ADD, SUB, NEG, T3, T5} and < 0.90 on at least 2 of {T13, LIN32, ADD4, DOT35}. Falsifier: either fails.
 - E2-b: transformer seq-exact @64 < 0.5 on every task except possibly NEG/ADD. Falsifier: ≥ 0.9 on any of T3, T7, ADD3.
 - E2-c (sample efficiency): the search-based programs use ≤ ~300 training sequences (trie nodes) while the LSTM needs ≥ 100× more sequences to reach 0.99 on ADD. Falsifier: LSTM reaches 0.99 within 3× the search's examples.

**E3: library size and the knowledge store.** Fix the target T7 and add N ∈ {0, 8, 16, 32, 64} distractor modules (random 1-register, 3-gate Mealy circuits with matching arity) to the library.
 - E3-a: candidates grow at least ∝ N^1.5 for N ≥ 16 (library bloat). Falsifier: slower than N^1.0.
 - E3-b (working set = "load to RAM"): ranking the library by past usage (frequency of use in earlier solutions) and searching only the top-k (k = 8) keeps the cost within 2× of N = 0 and still finds T7; ranking at random finds it with probability ≤ k/(N+library) per needed module. This is a cost-versus-recall tradeoff, not a free gain.

**Not planned, stated now so the omission is on record:** a DL-turf comparison (noisy or statistical data, natural data) is *not* run in this part. The BFN class fits exact programs; real noisy data needs a noise/MDL model and more compute than 4 CPUs allow. "Matches or beats deep learning" remains untested.

---
## A16 (Part II): the user's machine-code (JNZ) substrate, measured against the clocked network. Written BEFORE the ISA run.

**User's instruction (mid-turn):** binary code should be what we use; jump instructions such as JNZ belong in the model; program finding instead of hand-written rules; focus on 1s and 0s, not continuous algebra. I accept this and add it as a second decoder rather than defending my loop-free design, whose "50 bits for parity on a tape machine" was a hand count, not a measurement.

**ISA (`bfn/isa.py`), total decoder, variable-length prefix code, 3 mutable 1-bit registers r0..r2 (all 0 at start) plus r3 = constant 1:**
- `00 d a b tt` LUT: r[d] = tt(r[a], r[b])  (2+2+2+2+4 = 12 bits; writes to r3 ignored)
- `01 d` IN: r[d] = next input bit; if the input is exhausted the machine halts (4 bits)
- `10 a` OUT: append r[a] to the output (4 bits)
- `11 a t` JNZ: if r[a] != 0 jump to instruction t mod n (2+2+3 = 7 bits); `JNZ r3, t` is an unconditional jump
- a bitstring of B bits decodes left to right; a trailing fragment too short for its instruction is ignored; running off the end halts. Success = the OUT sequence equals the spec exactly when the input is exhausted. Step limit 300 per sequence.
No loop is supplied: loops exist only if search finds a backward JNZ.

**Tasks, same single-stream specs as the clocked-network bitstring search (RUNPAR, SEEN1, ALLONE, DIFF, MOD3Z, MOD4HI, NEG1, CLK3, CLK2XOR) plus rate-changing ones the clocked network cannot express (it is 1 output per input tick):** DOUBLE (each input bit output twice), PAIRXOR (out_k = a_2k xor a_2k+1), DROPODD (out_k = a_2k).
Search: shortest-first over all bitstrings of length B = 4, 5, ..., 34 (cumulative), numba, exact verification on 4,096 exhaustive length-12 sequences plus 2,000 random length-40 sequences with the reference Python interpreter.

Predictions (my judgment call #2 from A15, now made falsifiable):
- ISA-a: on every task that both decoders solve within their caps, the ISA needs at least 2× the bits of the clocked network (observed network bits: RUNPAR 10, SEEN1 10, ALLONE 18, DIFF 10, CLK3 14, CLK2XOR 18, NEG1 18). Falsifier: ISA needs < 1.5× on at least half of the shared tasks.
- ISA-b: within 34 bits the ISA solves at most 5 of the 9 shared tasks (the network solved 7 of 9 within 28 bits). Falsifier: ≥ 7 of 9.
- ISA-c (where the user's substrate should win): the ISA solves DOUBLE and DROPODD within 34 bits; the clocked network cannot express any of the three rate-changing tasks. Falsifier: the ISA fails DOUBLE or DROPODD within 34 bits.
- ISA-d ("it will find loops"): every ISA solution contains a backward JNZ (a loop found by search, not supplied). Falsifier: any solution without one on a task that needs iteration.
If ISA-a and ISA-b hold, the conclusion is only: for per-symbol streaming tasks the clocked decoder is the better search prior; for rate-changing and data-dependent iteration the ISA is. Neither decoder is "correct": the decoder is the prior, and the choice is empirical.

---
## A17 (Part II): results of E0, E1, E1-f, E3 and the ISA run; deviations from A15/A16 (E2 follows in A18). Raw data: results/bfn_*.jsonl.

**Deviations and post-hoc changes (all of them):**
1. ISA bit cap lowered from 34 to 30 for compute. Consequence: a task the ISA "did not find" means "needs > 30 bits"; the comparison to the network is therefore only valid where the network needed ≤ 30 bits (MOD3Z and MOD4HI, which need > 37 and 35 bits on the network side, say nothing about the ISA).
2. The closure engine has a memory cap of 350,000 distinct behaviours (set to bound RAM). Runs that hit it are reported as failures ("mem") with the number of applications reached. MUXAS failed this way under all three regimes (0.17M–0.85M applications). Post-hoc extension (`run_E1_muxas.py`, cap 3,000,000 behaviours): still not found (5.3M and 4.3M applications; interface and internal regimes).
3. First E3 run broke usage ties by library order, which let the leaf modules (including SUB) into the top-8 working set with distractors always excluded. That is a flaw, not a result: file kept as `bfn_E3_tiebreak_by_library_order.jsonl`; E3 was rerun with random tie-breaking (`bfn_E3.jsonl`). The "random ranking" control from A15 E3-b was not run.
4. Transformer baselines restricted to ADD, T3, T7, ADD3 (the A15 falsifier tasks) for compute.
5. The 37-bit network bitstring search was run only for MOD3Z and MOD4HI after the 28-bit run left them unsolved. Later lines in `bfn_bitsearch.jsonl` supersede earlier lines for the same task.
6. The flat-baseline reference sizes (m,g) were my hand-built wirings, not minima: the size scan (E1-f) found 3a in (2 registers, 3 gates), smaller than the (2,5) used as "oracle". "Oracle-size" conflicts for flat SAT are therefore not best-case for every task.
7. Wall-clock times were taken with 2–4 jobs in parallel and are not used as costs. Costs are SAT conflicts and candidate applications.
8. Behaviour equality in the closure search is tested on 512 random 12-tick streams; every solution it reported was then validated on exhaustive short streams plus 3,000 random 48–60-tick streams. 0 validation errors across all 46 reported solutions.

**Results against predictions:**
- **E0 (TC by compilation): true.** 300/300 random 2-counter machines agree with the reference on the full trace (93,130 steps, 115 machines halted, mean 72 and max 161 LUT gates, W=16, no overflow). Sensitivity check: corrupting one random gate changed the trace in 54 of 100 cases (the rest sit on paths those runs never take), so the comparison detects compile errors but is not exhaustive.
- **E1-a (flat SAT, oracle sizes): half true.** Of 10 light tasks, 9 solved in ≤ 2×10⁵ conflicts; T10 needed 232,675 (falsifier hit by 16%). Of 7 heavy tasks (≥ 10 reference gates), 1 solved (T3mB, 230,059); T13, LIN32, ADD3, ADD4, DOT35, MUXAS exhausted 2×10⁶ conflicts (prediction ≤ 2 solved: true).
- **E1-b (library finds all 17): false.** 16 of 17 found by the accumulating-library interface regime (≤ 3 calls, ≤ 377,082 applications); MUXAS found by none, even post-hoc at 3M behaviours. Leaf-only library: 15/17. Internal pointers: 15/17 (ADD4 and MUXAS failed on memory).
- **E1-c (accumulation ≥ 3× fewer candidates, median): true as stated, but misleading alone.** Median leaf/interface ratio 3.99 over the 12 tasks whose leaf-library program needs ≥ 3 calls; range 0.1×–110×. Accumulation made the search slower on 6 of 15 comparable tasks (T5, LIN21, ADD3, ADD4 by 5.7×, CARRY by 9×, BORROW).
- **E1-d (pointers to any internal neuron, the disagreement from A8): direction mine, magnitude over-claimed, second half half-wrong.** Internal pointers cost more than interface linking on 13 of 13 ordinary tasks (1.6×–6.6×) but ≥ 3× on only 6 of 13 (46%, prediction ≥ 80%). On the two internal-signal tasks the user's version wins by a very large factor: CARRY found with 1 call in 60 applications (interface: 3 calls, 33,006), BORROW 1 call in 76 (interface: 5,964, 2 calls because CARRY was by then in the library, so my "≥ 3 calls" claim for BORROW is false).
- **E1-e (≥ ×5 per call): marginally false.** Median applications with a fixed library by program size: 580 (2 calls), 3,640 (3), 7,619 (4), 60,792 (5): ratios 6.3, 2.1, 8.0; geometric mean ×4.7.
- **E1-f (unknown (m,g) costs ≥ 10× oracle on ≥ half): false/inconclusive.** T3: found at (2,3) in 1,044 conflicts total, *cheaper* than the oracle (3,067). T7: budget of 2×10⁶ spent without success (≈ 72× the oracle's 27,861, at least). MUXAS: both budget, ratio undefined.
- **E3-a (bloat ≥ N^1.5): false.** Applications to find 7a grow with distractors as N^0.56 (N = 0, 8, 16, 32, 64 → 304, 500, 558, 761, 1,220; library 11 → 75 modules).
- **E3-b (usage-ranked working set): true for k = 8, false for k = 12, with a recall cost.** T7 found 15/15 with median 458 applications (1.5× N=0 baseline); k = 12: 735 (2.4×, claim false). T3mB (needs SUB, unused by earlier tasks): found 13/15 at k = 8 (2 recall failures), 15/15 at k = 12.
- **ISA-a (≥ 2× bits on every shared task): false.** RUNPAR 27 vs 10 bits, SEEN1 27 vs 10, ALLONE 26 vs 18 (1.4×). The falsifier (< 1.5× on at least half the shared tasks) was not met (1 of 3).
- **ISA-b (≤ 5 of 9 within the cap): true, under the reduced 30-bit cap.** ISA solved 3 of 9 (RUNPAR, SEEN1, ALLONE); the network 7 of 9 within 28 bits and 8 of 9 within 37 (MOD3Z not found). Tasks the network solves in 10–18 bits (DIFF, CLK3, CLK2XOR, NEG1) were not found by the ISA within 30 (≥ 1.7× to ≥ 3× the network's bits).
- **ISA-c (rate-changing tasks): 2 of 3.** DOUBLE and DROPODD each in 19 bits (4 instructions) in < 0.5 s; PAIRXOR not found within 30 bits. The clocked network cannot express any of the three.
- **ISA-d (loops are found): true.** All 5 ISA solutions contain a backward JNZ that the search chose (RUNPAR, SEEN1, ALLONE, DOUBLE, DROPODD). Exploratory network search: 7 of the 8 programs found contain a register-feedback cycle (the exception, DIFF, is a pure delay; MOD3Z was not found).
- **Unplanned observation:** the ISA solved ALLONE with no state register at all: `IN r1; OUT r1; JNZ r1,0; IN r0; JNZ r3,1`; the program counter holds the state ("all ones so far" vs "seen a zero").

**A17 addendum (post-hoc completion of an A15 control that was missing from the first E3 run):** working set of k modules drawn *at random* from the full library (`run_E3_random.py`, 30 draws per cell, `results/bfn_E3_random.jsonl`). With no distractors, a random 8-module set still finds the target 27/30 (7a and 3a−b); with 64 distractors it finds it only 5/30 (17%) at k = 8 and 8/30 (27%) at k = 12, for both tasks. The usage-ranked set found 7a 15/15 and 3a−b 13/15 across all N. So the retrieval ranking carries nearly all of the benefit; its failure mode (needed module never used before) is real, but random retrieval fails far more often.

---
## A18 (Part II): results of E2 (gradient-trained baselines). Raw data: results/bfn_E2.jsonl.

Setup as in A15 (LSTM hidden 128 × 2 layers; causal transformer d=128 × 3 layers; Adam lr 3×10⁻³; 3,000 steps; batch ≤ 256; trained on 8-tick streams from a 20,000-sequence pool; tested on 2,000 random streams per length; 1 seed). Deviation: the transformer was run on ADD, 3a, 7a, a+b+c only.
- **E2-a: true.** LSTM all-outputs-correct at 64 ticks: ADD 1.000, SUB 1.000, NEG 1.000, 3a 1.000, 5a 1.000 (≥ 0.99 on 5 of 5), a+b+c 1.000, a+b+c+d 0.996, 3a+2b 0.969, 7a 0.003, 13a 0.000, 3a+5b 0.000. Two of {13a, 3a+2b, a+b+c+d, 3a+5b} are below 0.90 (13a and 3a+5b). Every task is fit at the training length (≥ 0.995).
- **E2-b: true but uninformative.** Transformer stayed at chance loss (0.57–0.69), exact@64 = 0 on ADD, 3a, 7a and a+b+c. A training failure with an untuned recipe, as in Part I; it says nothing about what a tuned transformer can learn.
- **E2-c: false.** LSTM on ADD: 0 of 8 runs generalized with ≤ 64 training sequences; 0.94 and 1.00 with 128 (1,024 labelled ticks); 0.89/0.998 at 512 and 1.0/0.99 at 2,048. The SAT search used 109 labelled ticks (24 sequences) for ADD and SUB, 61 for 3a and 7a. So ≈ 10× the labelled ticks, not ≥ 100×.

**A17 addendum 2:** PAIRXOR's natural ISA program (IN, IN, LUT, OUT, JNZ) is 4+4+12+4+7 = 31 bits, one bit over the 30-bit cap I introduced (deviation 1). The ISA-c miss on PAIRXOR is therefore a consequence of my cap reduction, not a result about the ISA; it was not rerun at 31 bits.

---
## A19 (Part III): what replaces brute force? Written BEFORE the S1/S2/S3 runs.

**User's direction (mid-conversation):** brute force is why program search is called computationally too expensive and why people use deep learning; iterate on what to replace it with.

**Where brute force stands (Part II, measured):** enumeration over bitstrings reaches about 35 bits (3.6×10¹⁰ programs); SAT reaches ~50–130 bits (cost ×10 per ~22 bits, Part I) versus ×10 per 3.3 bits for enumeration; the library closure grows ×4.7 per added call. So replacements already exist, and the question is how far each one reaches and why.

**Hypothesis (from the Part I / Part II evidence, written before testing):** local search and gradients get their power from *partial credit* (a nearby wrong program scores nearly as well). XOR/parity/carry structure gives none: a wire that is a XOR of two of three inputs agrees with the XOR of all three only half the time, the same as chance, until the structure is complete. Constraint solving (CDCL) assigns credit logically over *all* examples at once and does not need partial credit. So: local search should fail exactly where the structure is XOR/carry-like; SAT should not.

**S1 (network decoder, same bitstring programs as the brute-force runs; true (m,g) given to every method; test set 64 random sequences × 12 ticks = 768 output bits; final candidates verified exactly on exhaustive short + random long streams).** Tasks and sizes: RUNPAR (1,1), SEEN1 (1,1), DIFF (1,1), CLK3 (2,1), ALLONE (1,2), CLK2XOR (1,2), NEG1 (1,2), MOD4HI (2,3), MOD3Z (2,4), plus the multi-stream leaves ADD (1,5), SUB (1,5) and 3a (2,5). Methods: (BF) brute-force numbers from Part II; (HC) (1+1) bit-flip hill climbing on the code bits with random restarts after 20,000 non-improving evaluations, fitness = number of wrong output bits; (CD) coordinate descent with exact per-field resynthesis (for a random gate, evaluate every (pointer, pointer, truth table) option on the data and take the best; same for register-next and output pointers; restart after a full sweep without improvement); (SAT) the CEGIS solver from Part II. Budget: 5×10⁷ evaluations per run, 5 seeds. Cost unit for HC/CD/BF: one full evaluation of a candidate program on the test set; SAT reports conflicts and seconds.
- S1-a: HC succeeds (≥ 4 of 5 seeds) on RUNPAR, SEEN1, DIFF and CLK3, and succeeds in ≤ 1 of 5 seeds on at least 3 of {MOD4HI, MOD3Z, ADD, SUB, 3a}. Falsifier: HC succeeds on ≥ 3 of those 5 tasks.
- S1-b: CD uses ≥ 10× fewer evaluations than HC on the tasks both solve, and still fails (≤ 1 of 5 seeds) on ADD and SUB. Falsifier: CD solves ADD or SUB in ≥ 3 of 5 seeds.
- S1-c: SAT solves all 12 tasks (including MOD3Z, which brute force did not find within 37 bits) within 10⁶ conflicts each. Falsifier: any task unsolved.
- S1-d (the claim behind the hypothesis): fitness landscape check on ADD at the true program: the 5-gate adder's sum output with its XOR gate swapped for a partial structure (e.g. only a⊕b, without the carry) agrees with the target on 50% ± 3% of output bits, i.e. no partial credit. Falsifier: ≥ 60%.

**S2 (user's JNZ machine code, SMT instead of enumeration).** Encode a program of n instructions (n = 4..8) as symbolic fields, unroll execution on 12 training sequences of length 6 for ≤ 40 steps each, with the same semantics as `isa.py`, and solve with z3; verify results with the reference interpreter. Tasks: the 12 from A16. Wall-clock cap 10 minutes per task.
- S2-a: z3 finds the known programs (RUNPAR, SEEN1, ALLONE, DOUBLE, DROPODD) each in < 60 s, finds PAIRXOR (31 bits, which enumeration could not reach under the 30-bit cap), and finds ≥ 2 of {DIFF, CLK3, CLK2XOR, NEG1, MOD3Z, MOD4HI}. Falsifier: z3 fails PAIRXOR within 10 minutes.
- S2-b: solve time grows by ≥ ×5 per added instruction.

**S3 (knowledge store = memoized semantics).** Enumerate every program of the network classes (1,1), (1,2), (2,2), (1,3) with n_in = 1, record the number of *distinct behaviours* on a fixed test suite. Prediction: distinct behaviours ≤ 5% of programs for (1,3), so a store indexed by behaviour needs a small fraction of the memory and answers any task in the class by lookup. Falsifier: > 25%.

---
## A20 (Part III): S1 results (run after A19; code `bfn/search_local.py`, `bfn/run_S1.py`, `bfn/analyze_S1.py`, `bfn/landscape.py`; raw `results/bfn_S1.jsonl`, `results/bfn_S1d_landscape.json`)

Run exactly as in A19 (64 random sequences × 12 ticks per seed, true (m,g), 5 seeds, 5×10⁷-evaluation budget for HC/CD, 10⁶-conflict budget for SAT, exact verification of every reported success on exhaustive + random streams; zero false positives). Cost: HC/CD in evaluations (≈0.7 µs each for g=4), SAT in conflicts.

| task | (m,g) | bits | HC ok / median evals | CD ok / median evals | SAT ok / median conflicts |
|---|---|---|---|---|---|
| RUNPAR | (1,1) | 10 | 5/5, 59 | 5/5, 89 | 5/5, 0 |
| SEEN1 | (1,1) | 10 | 5/5, 119 | 5/5, 88 | 5/5, 0 |
| DIFF | (1,1) | 10 | 5/5, 59 | 5/5, 70 | 5/5, 0 |
| CLK3 | (2,1) | 14 | 5/5, 5,969 | 5/5, 1,392 | 5/5, 11 |
| ALLONE | (1,2) | 18 | 5/5, 783 | 5/5, 504 | 5/5, 40 |
| CLK2XOR | (1,2) | 18 | 5/5, 131 | 5/5, 270 | 5/5, 0 |
| NEG1 | (1,2) | 18 | 5/5, 351 | 5/5, 1,449 | 5/5, 3 |
| MOD4HI | (2,3) | 35 | 5/5, 157,124 | 5/5, 159,455 | 5/5, 631 |
| MOD3Z | (2,4) | 45 | 0/5 | 0/5 | 0/5 (**UNSAT**, proved in 57k–77k conflicts, ≈1 s) |
| ADD | (1,5) | 52 | 5/5, 26,151 (7,236–63,276) | 5/5, 1,536,366 | 5/5, 3,268 |
| SUB | (1,5) | 52 | 5/5, 82,013 | 5/5, 261,744 | 5/5, 3,286 |
| 3a (T3) | (2,5) | 55 | 5/5, 29,685 | 5/5, 172,411 | 5/5, 826 |

**Verdicts on A19 (stated against the pre-registered falsifiers):**
- S1-a **FALSIFIED.** HC solved 4 of the 5 listed hard tasks (MOD4HI, ADD, SUB, 3a; all 5/5 seeds). The falsifier was "≥3 of those 5". The easy-task clause held (5/5 on RUNPAR, SEEN1, DIFF, CLK3). My hypothesis that XOR/carry structure leaves local search without credit is wrong for these tasks at these sizes.
- S1-b **FALSIFIED.** CD solved ADD and SUB in 5/5 seeds, and CD used *more* evaluations than HC (ADD 59×, SUB 3.2×, 3a 5.8×), not ≥10× fewer. Exact per-slot resynthesis is a worse use of evaluations than blind bit flips here.
- S1-c **FAILED as written, for a reason that is my error, not the solver's.** MOD3Z at (m,g) = (2,4) is infeasible: SAT proved UNSAT (all five seeds; the proof uses a subset of the examples, so it is sound for the full spec). The other 11 tasks were solved by SAT within ≤ 6,509 conflicts. Consequence: MOD3Z's minimal size is unknown (> (2,4)); handled in A21. Note what this shows: SAT can also *prove that a size is too small*; HC and CD cannot (they simply fail).
- S1-d **band missed, falsifier not met.** The partial structure a⊕b (no carry) agrees with a+b on 58.4% of output bits over 12 ticks (not 50%±3%): it is 100% at tick 0, 74.8% at tick 1, and 50% from about tick 7. My band ignored the start-up transient. It is below the 60% falsifier. Post-hoc extra (not pre-registered; `bfn_S1d_landscape.json`): flipping any single code bit of a found adder gives mean output error 29.6% (random programs: 50.0%); 13.5% of the 52 single-bit neighbours are still exactly correct (neutral), and none lies between 0 and 10% error. Same pattern for SUB, 3a, MOD4HI.

**What this changes.** Part II treated enumeration as the baseline and SAT as the only escape (A19 hypothesis: no other method reaches XOR/carry structure). That was wrong: a plain (1+1) bit-flip hill climber finds a verified 52-bit adder in a median 2.6×10⁴ evaluations out of 4.5×10¹⁵ programs. A plausible mechanism (untested): flipping one truth-table bit changes a gate's output on only the rows where its inputs take that combination, so the error changes by a fraction of the test set; and neutral mutations are abundant. **Not yet known** (and tested in A21): (1) how much of this is the search and how much is that the solution density of this program space is high (random-sampling control); (2) whether it scales with program size; (3) whether a genuinely credit-free task (k-tap parity) defeats it; (4) whether exact (m,g) matters; (5) tasks that defeated flat SAT in Part II (T13, LIN32, ADD3, ADD4, DOT35, MUXAS).

---
## A21 (Part III): five follow-ups after the S1 surprise. Written BEFORE any of them was run.

Code added before running (all additive): `bfn/search_local.py` gets array-coded HC `hc_arr` (same rule as `hc_run`, codes wider than 62 bits), random-sampling control `rs_arr`; `bfn/tasks.py` gets `PAR2..PAR9` (k-tap window parity y_t = x_t ⊕ … ⊕ x_{t-k+1}; PAR2 = DIFF, checked against the spec; a proper subset of taps agrees with the full parity exactly 50% of the time, so this family has no partial credit by construction). Same protocol as A19 (64 sequences × 12 ticks, 5 seeds, 5×10⁷-evaluation budget, exact verification, SAT budget 10⁶ conflicts unless stated). S1 above already killed my "no partial credit for XOR" claim for adders; PAR_k is the cleaner test of it.

- **X1 random-sampling control (RS)** on ALLONE (18 bits), CLK3 (14), MOD4HI (35), ADD, SUB, 3a (52–55), 5×10⁷ uniform random codes per seed. Prediction: RS 5/5 on ALLONE and CLK3; ≤ 1/5 on MOD4HI; 0/5 on ADD, SUB, 3a. Falsifier: RS solves ADD or SUB in ≥ 3/5 seeds (then HC's success on S1 is just a high density of solutions, not search).
- **X2 MOD3Z size** (A20 showed (2,4) is UNSAT). SAT sweep over m ∈ {2,3}, g ∈ 4…8 (2×10⁶-conflict budget each), then HC and CD at the smallest feasible size (5 seeds). Prediction: smallest feasible has m = 2 and g ≤ 6; HC median cost at that size is ≥ 10× its MOD4HI cost (157,124). Falsifier of the second part: HC median < 10× that.
- **X3 PAR_k, k = 3…7, size (m,g) = (k−1, k−1)** (shift register of k−1 registers + k−1 XOR gates; 94 bits at k=7), HC (array) / CD / SAT, 5 seeds each.
  - X3-a: HC median cost at PAR6 ≥ 500× its cost at PAR3, and HC solves PAR7 in ≤ 1/5 seeds. Falsifier: HC solves PAR7 in ≥ 3/5 seeds.
  - X3-b: SAT solves every PAR3…PAR7 in 5/5 seeds within 10⁶ conflicts. Falsifier: any task < 5/5.
  - X3-c: CD solves PAR6 and PAR7 in ≤ 1/5 seeds each.
- **X4 the Part II task set at the oracle sizes of `run_E1_flat.py` (REF), HC array.** Tasks (n_in,m,g): T5 (1,3,5), T6 (1,3,5), T7 (1,4,5), T9 (1,4,5), T10 (1,4,5), T15 (1,5,5), LIN21 (2,2,5), CARRY (2,1,4), BORROW (2,1,4) — all solved by flat SAT in Part II — and T13 (1,5,10), LIN32 (2,4,10), ADD3 (3,2,10), ADD4 (4,3,15), DOT35 (2,6,15), MUXAS (3,2,13) — all exhausted 2×10⁶ conflicts of flat SAT in Part II (T3mB (2,3,10) was solved by SAT with 230,059 conflicts and is added as a seventh "hard" one).
  - X4-a: HC solves ≥ 6 of the 9 SAT-solved tasks in ≥ 3/5 seeds.
  - X4-b: HC solves ≥ 2 of the 6 SAT-exhausted tasks in ≥ 1/5 seeds. Falsifier: 0 of 6 (then local search gives no reach beyond flat SAT).
- **X5 size slack: ADD with oversized (m,g) = (2,6), (3,8), (4,10)**, HC array. Prediction: median cost within [0.3×, 5×] of the exact-size cost (26,151) at each size, and 5/5 solved. Falsifier: any size ≥ 10× or < 5/5. Also a sanity check of the array implementation: HC-array at exact (1,5) has median within 3× of 26,151.
- What would tell me search is the wrong direction: X1 falsifier, or X3-a falsifier together with X4-b falsifier.

---
## A22 (Part III): transient-free control for HC. Written BEFORE it was run, AFTER I had seen X1, X2, X3, X5 and part of X4 (so this is a post-hoc mechanism test, not a prediction made blind).

**Why.** A21's X3 refuted my "no partial credit" claim for PAR_k: HC solved PAR7 (96 bits) in 5/5 seeds. But PAR_k is not credit-free in *my training data*: the first k−1 ticks of each stream have a short window (registers start at 0), so y_t = x_0 ⊕ … ⊕ x_t for t < k−1, i.e. the stream itself contains PAR_1, PAR_2, …, PAR_k as an implicit curriculum. A partial program that XORs the first j taps is exactly right on tick j−1. ADD also has a start-up transient (a⊕b is 100% right at tick 0, 75% at tick 1, 50% from tick ~7).
**Control.** Run each stream for 20 ticks and score only ticks 8…19 (12 scored ticks × 64 sequences = the same 768 labelled bits). Verification still exact on full streams (a program fitting the scored ticks but wrong in the transient counts as a false positive and the search continues; false positives are logged). Code: `bfn/search_local_b.py`, `bfn/run_A22.py`. HC array, 5 seeds, 5×10⁷ budget, tasks PAR5 (4,4), PAR6 (5,5), PAR7 (6,6), ADD (1,5), MOD4HI (2,3).
**Prediction.** If the transient curriculum explains HC's PAR_k success, median HC cost on PAR6 and PAR7 rises ≥ 5× against the T=12 numbers of X3 (1,259,297 and 323,627) or HC fails (≤ 2/5). ADD changes by < 3×. Falsifier of the curriculum explanation: PAR6 and PAR7 both stay within 3× of their T=12 cost (then the mechanism is something else: solution density or neutral drift, not curriculum).

---
## A23 (Part III): iterating on the hill climber. Written BEFORE it was run, after seeing X1–X3, X5 and X4 for every task except the last three (ADD4, DOT35, MUXAS).

**Why this lever.** X4 showed HC's cost grows with program size and that ADD3 (124 bits) was solved in only 1/5 seeds; HC's only free parameter is the restart patience (20,000 non-improving evaluations, an unexamined choice from A19). Restarts discard progress; no restarts risk being stuck on a plateau. This is the cheapest tuning of the replacement, and the place where I expect the largest gain.
**Design.** `run_S1x.py --patience P`: P ∈ {2,000; 20,000; 200,000; 2,000,000} on T13 (5,10), LIN32 (4,10), ADD3 (2,10), PAR6 (5,5), MOD3Z (2,5); 5 seeds, 5×10⁷ evaluations. (The P = 20,000 numbers for T13, LIN32, ADD3, PAR6 are X3/X4's; the others are new, MOD3Z at its smallest feasible size.)
**Prediction.** (a) At P = 200,000, median cost on T13 and LIN32 is ≥ 2× lower than at P = 20,000, and ADD3 is solved in ≥ 3/5 seeds. (b) At P = 2,000, LIN32 costs ≥ 2× more than at P = 20,000 (or fails). Falsifier: P = 20,000 is within 2× of the best patience on both T13 and LIN32 (then the restart policy is not the lever and this tuning stops).

---
## A25 (Part III): the frontier tasks with long restart patience. Written BEFORE it was run, after seeing A23 (patience sweep) and A22.

**What I had seen:** at P = 20,000 HC solved ADD3 in 1/5 seeds and ADD4, DOT35, MUXAS in 0/5. A23 (P = 2,000 / 200,000 / 2,000,000): ADD3 solved 0/5, 4/5 (median 20.6M), 5/5 (median 4.2M); T13 and LIN32 are fastest at 200,000; P = 2,000 solves none of T13, LIN32, ADD3.
**Design.** ADD4 (3,15), DOT35 (6,15), MUXAS (2,13), ADD3 (2,10, reference): patience 2,000,000 and 50,000,000 (= never restart within the 5×10⁷ budget), 5 seeds, 5×10⁷ evaluations, array HC, same exact verification.
**Prediction.** (a) ADD4 is solved in ≥ 1/5 seeds under at least one of the two patience settings. (b) DOT35 and MUXAS: ≤ 1/5 each under both settings (I expect the budget, not the patience, to be the limit). (c) ADD3 with no restarts has median cost ≤ 2× its P = 2,000,000 median (4.2M). Falsifier of (a): ADD4 solved 0/10 (then the 20,000-evaluation default was not what stopped it, and the frontier here is the budget/landscape, not restarts).

---
## A27 (Part III): last iteration on the two unsolved tasks. Written BEFORE it was run, after seeing A25 (ADD3 5/5 and MUXAS 5/5 at patience 2,000,000; ADD4 and DOT35 0/5 at both patience settings).

**Design.** ADD4 (3,15; 206 bits) and DOT35 (6,15; 225 bits), HC array, patience 2,000,000, budget 5×10⁸ evaluations (10× larger), 5 seeds, exact verification. Compute: ≈ 7 min per run.
**Prediction.** ADD4 solved in ≥ 1/5 seeds (≈ 55% confidence from the scaling ADD3 4.2M → T13/LIN32 4.6–10M at 134–138 bits; ADD4 has 80 more bits and 5 more gates); DOT35 solved in ≤ 1/5 seeds. Falsifier of the first part: ADD4 0/5. A result of 0/5 on both would put the HC frontier of this program space at roughly 130–165 bits / 10–13 gates at 5×10⁷–10⁸ evaluations, which I would report as the limit of the method as tested rather than of the idea.

---
## A28 (Part III): the user's challenge: "These are still pure search … consider evolution of neural-network-like algorithms. If you used these algorithms on neural networks you would also get extreme computational barriers. Also we can approximate too." Written BEFORE the runs below, after one exploratory look (disclosed).

**Concession first.** HC is a (1+1) evolution strategy over discrete bits, i.e. in the family of Cartesian-genetic-programming-style circuit evolution (neutral drift is the known ingredient; literature found by web search: Kalkreuth 2022 on (1+λ) CGP with neutral drift, Vasicek et al. EuroGP 2015 on neutral mutations in circuit evolution; SAT-based exact synthesis is the other known route and a Springer chapter reports that purely SAT-driven approximation lags evolutionary approximation; I read only search-result snippets). So "HC works" is a re-finding of known behaviour on a new program space, not a new algorithm. The user's three points are testable:
1. Evolution proper (population + crossover) rather than one-parent search.
2. The same kind of evolution applied to a real-valued neural network, to check the claim that it hits the same or worse barrier.
3. Approximation: tolerate error (noisy labels, non-exact fit).

**What I had already seen when writing this (exploratory, not blind):** a timing run of (1+1)-ES with the 1/5 rule on a 6-unit tanh RNN reached 0 training errors on ADD in 1,963 evaluations (seed 0 only) and a population GA with crossover (N = 64) solved ADD (seed 0) in 1,544,698 evaluations; I then checked 10 ES runs (5 seeds ADD, 5 seeds SUB, H = 6, budget 2×10⁵): all reached 0 training errors in 1.6k–9.6k evaluations, but only 1 of 10 is exactly correct on the exhaustive+random verification (per-bit accuracy on random length-48 streams 99.6–100%). That one-sided look is why predictions below concern *other* tasks and the exactness gap, not cost on ADD/SUB.

**E-B neuroevolution (1+1)-ES, 1/5 rule, tanh RNN with H = 8 hidden units, cross-entropy fitness, same 64 × 12 labelled bits, budget 3×10⁵ evaluations, 5 seeds** on RUNPAR, PAR4 (3,3), MOD4HI, MOD3Z, ADD, SUB, T3 (3a). Success_train = 0 wrong bits on the training set (thresholded at 0); success_exact = exactly equal to the spec on the same exhaustive + random verification streams used for programs. Also report per-bit accuracy on random length-48 streams.
- ES-a: success_train in ≥ 4/5 seeds on RUNPAR, ADD, SUB, T3, and success_exact in ≤ 1/5 seeds on each of ADD, SUB, T3, PAR4, MOD4HI. Falsifier: success_exact in ≥ 3/5 seeds on at least 2 of those 5 tasks.
- ES-b: success_train on PAR4 in ≤ 2/5 seeds (parity gives a real-valued network no partial credit either).
- ES-c (the user's barrier claim, stated as a comparison): wherever ES reaches success_exact, its median cost is ≥ the bit-program HC median for that task (HC: ADD 26,151; SUB 82,013; 3a 29,685; MOD4HI 157,124). Falsifier: ES exact at a lower median cost on any task.

**E-A population GA with crossover** (N = 64, tournament 3, uniform crossover with prob 0.9, bit-flip mutation 1/B, elitism 1; every offspring evaluation counted) on ADD (1,5), T13 (5,10), LIN32 (4,10), ADD3 (2,10), PAR6 (5,5), MOD3Z (2,5), MUXAS (2,13); 5 seeds, 5×10⁷ budget, compared against the best-patience HC median on the same task (A23/A25/S1/X3).
- GA-a: GA is ≥ 2× cheaper than HC on ≤ 1 of the 7 tasks, and fails or costs ≥ 3× HC on ≥ 5 of 7. Falsifier: GA ≥ 2× cheaper than HC on ≥ 3 of 7 (then population/crossover is a real improvement over (1+1)).

**E-C approximation by tolerance.** Flip each of the 768 training label bits with probability 0.05 (per seed); HC array (patience 20,000) stops when training mismatches ≤ 0.07 × 768 = 53; the returned program is scored on clean data: per-bit accuracy on random length-48 streams and exact verification. Tasks ADD (1,5), T3 (2,5), MOD4HI (2,3), PAR5 (4,4); 5 seeds; 5×10⁷ budget.
- AP-a: ≥ 95% clean per-bit accuracy is returned in ≥ 4/5 seeds on every task, at a cost within 3× of the noise-free median. AP-b: exactly-correct programs are returned in ≤ 3/5 seeds on every task (tolerance admits near-solutions). Falsifier of AP-b: exact in 5/5 on ≥ 3 of 4 tasks.
- Not tested here (stated so it is not mistaken for a result): NEAT-style topology growth ("complexification" / progressive relaxation), speciation, and neuroevolution at scale.

---
## A26 (Part III): results and verdicts for X1–X5, A22, A23, A25, S2 and S3. Raw data: `results/bfn_A21_*.jsonl`, `bfn_A22.jsonl`, `bfn_A23.jsonl`, `bfn_A25.jsonl`, `bfn_S2_*.jsonl`, `bfn_S3.json`; tables regenerated by `bfn/analyze_A21.py` into `results/part3_tables.md`. Every reported success was verified exactly (zero false positives reported as success; in A22 false positives are counted and listed).

**X1 random sampling (RS), 5×10⁷ samples/seed:** ALLONE 5/5 (median 822), CLK3 5/5 (778) ✔; MOD4HI **5/5** (median 4.39M; predicted ≤ 1/5) ✘; ADD 0/5, SUB 0/5 ✔ (falsifier "RS solves ADD or SUB in ≥ 3/5" not met); 3a (2,5) **5/5** (median 1.77M; predicted 0/5) ✘ — (2,5) is far above 3a's minimal size (2,3), so the space is dense with solutions. Against HC the gain is ×28 on MOD4HI (157k vs 4.39M), ×60 on 3a (29.7k vs 1.77M), and ≥ ×600 / ×1,900 on ADD / SUB (RS did not finish in 5×10⁷; lower bound). Density matters a lot, and HC's gain over blind sampling grows with how rare solutions are.
**X2 MOD3Z:** (2,4) UNSAT [A20]; (2,5) SAT (7,412 conflicts); (3,4) UNSAT; larger sizes SAT. Smallest feasible size m = 2 ⇒ g = 5 ✔ (predicted g ≤ 6). HC at (2,5): 5/5, median 285,884 (≈ 1.8× its MOD4HI cost, predicted ≥ 10×) ✘; CD 5/5, median 6.67M.
**X3 PAR_k:** HC 5/5 on every k = 3…7 (medians 1,940 / 47,848 / 101,888 / 1,259,297 / 323,627); X3-a: first clause (PAR6/PAR3 = 649× ≥ 500×) ✔, but PAR7 solved 5/5 (falsifier ≥ 3/5) ✘ — cost is not monotone in k with 5 seeds (within-task spread up to 20×). X3-b SAT 5/5 on all (medians 20 / 436 / 2,827 / 8,527 / 73,764 conflicts) ✔. X3-c CD solves PAR6 in 4/5 (predicted ≤ 1/5) ✘, PAR7 in 1/5 ✔.
**X4 (oracle sizes, patience 20,000):** all 9 tasks flat SAT solved in Part II are solved 5/5 by HC (X4-a ✔). Of the six that exhausted flat SAT's 2×10⁶ conflicts (120–260 s each): T13 5/5 (median 13.6M evals, ≈ 9 s), LIN32 5/5 (22.4M, ≈ 15 s), ADD3 1/5, ADD4 0/5, DOT35 0/5, MUXAS 0/5; T3mB 5/5 (1.58M) (X4-b ✔). So blind bit-flip search reaches beyond flat SAT in these two cases.
**X5 size slack on ADD:** (1,5) 25,166 (sanity: within 3× of 26,151 ✔); (2,6) 16,396; (3,8) 31,603; (4,10) 15,460 (5/5 each; all within [0.3×, 5×] of 26,151) ✔. Oversized networks (up to 134 bits) cost no more.
**A22 transient-free control** (first 8 ticks unscored): PAR5 5/5 (median 85,631), PAR6 5/5 (316,113; ×0.25 of T=12), PAR7 5/5 (4,545,504; ×14), ADD 5/5 (47,630; ×1.9), MOD4HI 4/5 (211,376). False positives (programs fitting the scored window but failing the transient) 7 / 21 / 27 / 1 / 0. Prediction (curriculum explains it: PAR6 and PAR7 both ≥ 5× or fail): neither outcome holds cleanly: PAR7 rose ×14, PAR6 fell ×4, and every task is still solved 5/5. **Conclusion: the start-up transient is not necessary for HC to find parity programs**; the mechanism of its PAR_k success is not explained by my curriculum hypothesis and remains open (candidates: neutral drift plus many equivalent solutions; not tested).
**A23 patience:** at 200,000 T13 costs 4.56M (×3.0 lower than at 20,000) and LIN32 9.97M (×2.25 lower), ADD3 4/5 (median 20.6M) ✔; at 2,000 T13, LIN32 and ADD3 are all 0/5 (LIN32 ≥ 2× worse or fails ✔). At 2,000,000: ADD3 5/5 median 4.23M, LIN32 7.13M, T13 16.7M. PAR6 and MOD3Z are best at small patience (MOD3Z 285,884 at 20,000 vs 4.08M at 2,000,000): the best patience is task-dependent, and the 20,000 default I fixed in A19 was a mistake for the larger programs.
**A25 frontier:** MUXAS **5/5** at patience 2,000,000 (median 3.70M; predicted ≤ 1/5 under both settings) ✘, ADD3 5/5 (4.23M) and 2/5 with no restarts (the other 3 stuck for 5×10⁷ evaluations; (c) ✘); ADD4 0/10 and DOT35 0/10 across both settings (a ✘ — falsifier met; the A25 "(a) ADD4 solved" prediction was wrong). MUXAS (165 bits; add-or-subtract selected by a third input) was unsolved by flat SAT in Part II and by HC at patience 20,000, and is solved in ≈ 4 s once the restart patience is large enough. Caveat: patience was tuned *after* seeing results on the same tasks; the tuned numbers are optimistic.
**S2 (z3, `bfn/isa_smt.py`, CEGIS, 600 s cap per task, n = 4…8 instructions):** found and independently re-verified by the reference interpreter (`verify_S2.py`: exhaustive length ≤ 12 + 2,000 random length-40 streams): RUNPAR (n=4, 4.3 s), SEEN1 (3.6 s), ALLONE (n=5, 9.2 s), DOUBLE (3.8 s), DROPODD (8.3 s), DIFF (n=5, 9.9 s), CLK3 (8.9 s), CLK2XOR (8.7 s), NEG1 (9.1 s), PAIRXOR (n=5, 31-bit program, 11.5 s), MOD4HI (n=6, 175.6 s); **MOD3Z not found** (n=4 UNSAT in 4.6 s, n=5 UNSAT in 32.3 s, n=6 undecided at the 564 s mark). Of the 12 A16 tasks, enumeration (≤ 30 bits) found 5; z3 found 11, all containing a backward JNZ. **Deviation/bug:** the first PAIRXOR run timed out because my counterexample generator added odd-length sequences, for which the PAIRXOR spec is undefined (numpy broadcasting), making the instance spuriously UNSAT at n = 5; I restricted PAIRXOR counterexamples to even lengths and reran (`bfn_S2_pairxor_fixed.jsonl`); the first attempt is kept in `bfn_S2_a.jsonl`. S2-a ✔ (all known programs < 60 s; PAIRXOR found; 5 of 6 listed tasks found). S2-b ✔ for UNSAT proofs: n = 4→5 cost grew ×7 (MOD3Z) and ×17 (MOD4HI, 5.2 s → 89.1 s), MOD3Z n=5→6 ≥ ×17; finding easy satisfiable programs does not grow (4–5 s at n = 4 and 5). Times include ≈ 4 s of Python term construction. z3 returns a program with the fewest *instructions*, not bits (e.g. 39 bits for DIFF, where a shorter-in-bits program may exist).
**S3 (`bfn/s3_behaviours.py`, 64 sequences × 16 ticks + a second suite):** distinct behaviours / programs: (1,1) 36 / 1,024 (3.5%); (1,2) 148 / 262,144 (0.056%); (2,2) 2,306 / 33,554,432 (0.0069%); (1,3) 148 / 268,435,456 (5.5×10⁻⁷). Prediction ≤ 5% for (1,3) ✔ (and ≤ 25% falsifier far off). Observations: (1,3) has the *same* 148 behaviours as (1,2) — with one register the machine has two states, so the number of behaviours is bounded by the state count, not by the gate count; the store grows with registers (m = 2: 2,306), not with gates. The first suite alone gave identical counts, so the suite is not under-counting. A behaviour-indexed store therefore compresses *programs* enormously but only answers tasks whose behaviour lies in the class.

---
## A29 (Part III): user's two further points. Written BEFORE the runs. A27 and A28 (GA part) were still running when this was written; their results are in A30.

**User:** "Some algorithms produce exactly the same thing but one is faster, such as sorting or search. So this is a thing to consider. Maybe the neural network's initial state redesigns itself after some point and consciously does learning."
**My reading, and a disagreement.** (1) Correctness-only search ignores cost: programs with identical behaviour differ in time (and size). That is Levin's Kt (length + log time) and what OOPS optimises; S3 already shows that thousands of programs share one behaviour, so the speed/size choice lives *inside* a behaviour class. A sorting-vs-sorting asymptotic difference cannot be tested with my decoders (3 registers, no memory, streaming), so I test the part I can: constant-factor speed vs program size for the JNZ code, by SMT. I do not claim anything about asymptotic classes. (2) "Initial state redesigns itself / consciously learns" I operationalise at the two places where my own results show a hand-set, task-tuned choice that matters: the restart schedule (patience was tuned after seeing results, a validity leak) and the starting program (transfer from earlier learning). "Consciously" I take as: the search adapts itself from its own history, with no per-task tuning.

**T1 speed–size trade-off (SMT, JNZ code).** Steps are counted as executed instructions including the final halting IN. A solver call allows at most ⌈a·L⌉ + 2 steps on a sequence of length L, with a ∈ {4, 3.5, 3} (the default in S2 was 6.7), n ≤ 8 instructions, 120 s per (task, a), CEGIS as in S2; tasks RUNPAR, SEEN1, DROPODD, DIFF. Prediction: RUNPAR and SEEN1 are feasible at a = 4 with n = 4, feasible at a = 3.5 only with larger programs (loop unrolling: n ≥ 7), and infeasible (UNSAT or undecided) at a = 3. Falsifier: a = 3.5 feasible with n ≤ 6, or a = 3 feasible.
**T2 parameter-free restart schedule (Luby, `bfn/evo.py:hc_arr_luby`).** HC with restart threshold unit × luby(i), unit = 2,000 non-improving evaluations, no per-task tuning; ADD (1,5), T13, LIN32, ADD3, PAR6, MOD3Z (2,5), MUXAS; 5 seeds, 5×10⁷. Prediction: median within 2× of the best fixed patience found in A23/A25/X3/X2 on every task and 5/5 on ADD3 and MUXAS. Falsifier: > 2× worse than the best fixed patience on ≥ 3 of the 7 tasks (then a self-scheduled restart does not remove the tuning dependence).
**T3 warm start from a previously learned program (`hc_arr_w`).** Initial bits = a verified solution of a related task of the same class (found by cold HC with the same seed index), later restarts random. Pairs: ADD→SUB, SUB→ADD (1,5), T5→T6 (3,5), T7→T10, T7→T9, T10→T9 (4,5); 5 seeds, 5×10⁷, cost compared with cold start (S1 / X4 medians). Prediction: ≥ 5× cheaper for ADD↔SUB (they differ by negating one input) and ≥ 2× cheaper on ≥ 2 of the four other pairs. Falsifier: no pair ≥ 2× cheaper.

---
## A30 (Part III): results and verdicts for A27, A28 and A29. Raw data: `results/bfn_A27.jsonl`, `bfn_A28_{ES,GA,AP}.jsonl`, `bfn_A29_{speed,luby,warm}.jsonl`, `bfn_X6_RS.jsonl`.

**A27 (5×10⁸ evaluations, patience 2×10⁶):** ADD4 (206 bits) **0/5** (prediction ≥ 1/5 ✘, falsifier met); DOT35 (225 bits, 6 registers, 15 gates) **3/5** at 1.76×10⁸, 2.09×10⁸ and 4.41×10⁸ evaluations (prediction ≤ 1/5 ✘). So DOT35, unsolved by flat SAT and by every ≤ 5×10⁷ setting, is within HC's reach at 10× the budget; ADD4 is not.
**X6 random-sampling density (post-hoc, no prediction), 5×10⁷ samples:** PAR4 5/5 (median 811,649), PAR5 0/5, PAR6 1/5, PAR7 0/5, MOD3Z (2,5) 0/5 (HC: 286k), T6 4/5 (10.4M; HC 4,049), T13 0/5. Random sampling finds the small / slack tasks and fails on the rest where HC succeeds.
**A28 evolution and approximation:**
- ES-RNN (H = 8, 3×10⁵ evaluations, 5 seeds): training fit reached in 3/5 (RUNPAR), 1/5 (PAR4), 2/5 (MOD4HI), 3/5 (MOD3Z), 5/5 (ADD, median 4,557 evals), 3/5 (SUB), 3/5 (3a); exactly correct on verification: ADD 1/5 (2,647 evals), SUB 1/5 (1,040), all others 0/5; per-bit accuracy on length-48 streams, median over seeds: ADD 99.97%, SUB 99.8%, 3a 99.1%, RUNPAR 94.5%, PAR4 88.7%, MOD3Z 80.9%, MOD4HI 62.4%. ES-a: first clause (train-fit ≥ 4/5 on RUNPAR, ADD, SUB, 3a) ✘ (only ADD); second clause (exact ≤ 1/5 on ADD, SUB, 3a, PAR4, MOD4HI) ✔. ES-b (PAR4 train-fit ≤ 2/5) ✔ (1/5). ES-c (ES never exact at a lower cost than HC) ✘: ES was exact in 1/5 seeds on ADD at 2,647 evaluations and on SUB at 1,040, below HC's medians (26,151; 82,013); caveat: 1 success of 5, and effective cost per exact success is ≈ 5 runs × 4–7k ≈ 22–37k evaluations, the same order as HC.
- GA with crossover (N = 64, 5×10⁷): solved ADD 3/5, T13 0/5, LIN32 0/5, ADD3 0/5, PAR6 3/5, MOD3Z 5/5 (median 4.02M, HC 286k), MUXAS 1/5. It was ≥ 2× cheaper than the best HC on 0 of 7 tasks and failed or cost ≥ 3× on 7 of 7. GA-a ✔. (Default GA settings, untuned; HC's were tuned; so this is an upper bound on how well the GA could have done only if its settings were bad.)
- AP (5% label noise, stop at ≤ 53 of 768 training errors): exactly-correct program returned in **5/5 seeds on all four tasks** (ADD median 34,296 evaluations vs 26,151 clean; 3a 6,229 vs 29,685; MOD4HI 311,265 vs 157,124; PAR5 117,703 vs 101,888). AP-a ✔ (≥ 95% accuracy in ≥ 4/5, cost within 3×); AP-b ✘ (falsifier met: exact in 5/5 on ≥ 3 of 4).
**A29:**
- T1 speed–size trade-off (SMT, step budget ⌈a·L⌉+2, 120 s per call): RUNPAR a = 4 → n = 4 (27 bits, 4.08 steps/input); a = 3.5 → n = 7 (47 bits, 3.58 steps/input; n = 4, 5, 6 UNSAT, found by unrolling the loop twice); a = 3 → n = 4–7 UNSAT, n = 8 undecided. SEEN1: the same, and a = 3 UNSAT up to n = 8. DIFF: a = 4 and 3.5 both need n = 7 (47 bits) — its n = 5 program from S2 takes 5 steps/input; a = 3 undecided at n = 7. DROPODD (which consumes 2 inputs per iteration): 2.08 steps/input at 19 bits for all a. Independent re-verification ✔. Prediction ✔ (RUNPAR/SEEN1: a = 3.5 only with n ≥ 7, a = 3 not feasible). Same function, different programs: the faster program is longer (27 → 47 bits for 4.08 → 3.58 steps/input, i.e. 12% fewer steps for 74% more code), and the SMT solver can search that trade-off directly. This is only constant-factor speed; asymptotic differences (sorting) are untested because the decoders cannot express them.
- T2 Luby restarts (no tuning, unit 2,000): ADD 5/5 median 78,472 (best fixed ≈ 25k: ×3.1); T13 5/5 13.5M (best fixed 4.56M: ×3.0); LIN32 4/5, 13.6M (7.1M: ×1.9); ADD3 3/5, 40.8M (4.2M: ×9.7); PAR6 5/5 576,516 (fixed best 1.26M: better); MOD3Z 5/5 218,351 (285,884: better); MUXAS 5/5 17.6M (3.7M: ×4.8). More than 2× worse than the best fixed patience on 4 of 7 tasks (falsifier ≥ 3) ✘; ADD3 not 5/5 ✘. Still: with *no task-specific tuning* it solves 6 of 7 tasks 5/5 or 4/5, including MUXAS, which the default patience never solved. The best-fixed numbers are tuned post hoc, so the real gap is smaller than the table suggests.
- T3 warm start (initial bits = solution of a related task, cold = same seed from random): ADD→SUB 2,407 vs 48,133 (×20); SUB→ADD 22,121 vs 25,166 (×1.1); T5→T6 12,128 vs 4,049 (×0.33, worse); T7→T10 227,452 vs 655,483 (×2.9); T7→T9 685,590 vs 983,608 (×1.4); T10→T9 405,687 vs 983,608 (×2.4). "≥ 5× for ADD↔SUB" ✘ (only one direction), "≥ 2× on ≥ 2 of 4 other pairs" ✔ (T7→T10, T10→T9); falsifier not met. Transfer through the initial state is real but asymmetric, and can hurt.
