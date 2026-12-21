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
