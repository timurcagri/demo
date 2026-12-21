# Where does "learning = program search" hit a wall? A pre-registered study

**Scope note (added after Part II): this Part I ran *existing* methods (LSTM, SAT over state tables and circuits, hill climbing, soft FSMs, counter machines) on toy tasks. It did not build your proposed system, so its verdicts say nothing for or against it. Part II (`REPORT_PART2.md`) builds and tests the proposal: binary programs, whole-program search, pointer linking, a JNZ machine-code decoder. Part III (`REPORT_PART3.md`) asks what replaces brute force for that search: bit-flip hill climbing, SAT/SMT, population GA, neuroevolution of a small RNN, speed-vs-size trade-offs, restart schedules and warm starts; 18 of 38 pre-registered clauses held.**

**Status (Part I): no breakthrough. A set of measured, mostly small-scale results, several of which contradicted my own predictions.**
Everything here is CPU-only (4 cores), tiny tasks (binary alphabet, programs of ≤ ~120 bits). Read it as a map of where to look next, not as evidence about language models.
Predictions were written before the experiments (`PROTOCOL.md`); every change made after seeing data is logged there as an amendment (A1–A14).

---

## 1. Summary

1. **Loops and state are what matter, not "algebra vs. logic".** A plain LSTM trained by gradient descent generalizes perfectly to length 200 on every regular task I tried (parity, mod-3, window-3; 5/5 seeds, ≤ 200 steps). A small transformer (sinusoidal positions) never even fit the training range in my runs, which is a training failure, not a clean length-generalization failure (see §2.6). Neither generalizes on Dyck-1 or aⁿbⁿ (needs a counter); a 1–2 state counter machine found by brute-force enumeration does, at 100%, in 5/5 seeds.
2. **The program class (the primitives) moves the wall by orders of magnitude, in both directions.**
   - On *structured* tasks (shift registers, XOR chains, LFSRs) a sequential-circuit class (registers + gates) is recovered exactly from 200 strings with 10⁰–10⁶ SAT conflicts (cost rising with size) up to flat-table sizes of 256 states; the flat table needs ~10⁶ conflicts at 16 states and hits the 2×10⁶ budget at 32 (or returns a wrong-but-consistent machine).
   - On *unstructured* random machines the flat table wins by 10³–10⁵×; the circuit class found nothing within ~3–5M conflicts at K = 8 and 16.
   - So: **right class + simple search beats wrong class + powerful search.**
3. **Discrete search has its own exponential wall.** Circuit synthesis cost grew ~×5 per extra register/gate (xorwin: 58 → 516,584 conflicts for k = 3 → 8); counters with 7 gates already exceed the budget. My pre-registered claim that circuit cost grows *polynomially* in k was **wrong**.
4. **Post-hoc pattern, then a pre-registered out-of-sample test:** SAT cost tracks program description length with a similar slope in both classes (~×10 per 20–23 bits). A fit frozen beforehand predicted 16 held-out random circuits within ±1 order of magnitude in 94% of cases (Spearman 0.60, criterion ≥ 0.6, i.e. just passed). This is an interpolation result over ≤ ~100 bits with my own bit-counting, not a law.
5. **Choosing the class by description length worked** (14/14 runs picked an OOD-exact program), but my "total cost ≤ 3× oracle" prediction is **false as implemented** (failing classes burned their full budgets).
6. **My search-method predictions were partly wrong:** simple hill climbing was much stronger than I predicted (exact on random machines up to K = 16, wall between 16 and 32), while the differentiable (relaxed) FSM was the weakest method (fit 1/3 at K = 4, 0/3 at K = 16).
7. **Your staged idea ("restrict first, then relax") works as a search strategy only with an extrapolation check.** On a ladder of no-recurrence → finite-state → counter classes, the naive version accepted a wrong flat machine on Dyck-1; requiring ≥ 99% on held-out *longer* strings fixed it (12/12 OOD-exact). I first misread this idea as "train a network, then distill"; that different design (Phases G/G2) works only with a supplied class and a noise-tolerant search.
8. **Late reframing:** the window and XOR-window families are finite-window functions that a plain lookup solves, so they do not test recurrence; only LFSR and counter do.

![cost vs bits](figures/cost_vs_bits.png)

---

## 2. Results

### 2.1 Phase 1: seven methods on five tasks (train lengths ≤ 12, test up to 200; 5 seeds)

OOD = accuracy on random strings of length 24 / 48 / 96 / 200 (balanced hard negatives for the non-regular tasks). "Exact" = machine-equivalent to the target.

| task | transformer | LSTM | SAT (flat table) | soft FSM (GD) | hill climbing | counter machine |
|---|---|---|---|---|---|---|
| parity (2 states) | fit 0/5, OOD ≈ 0.50 | **5/5, OOD 1.00 @200** | 5/5 exact, 0 conflicts | fit 2/5 | 5/5 exact, median 102 evals | 5/5 |
| mod 3 (3 states) | fit 0/5, OOD ≈ 0.34 | **5/5, 1.00** | 5/5 exact, 0 conflicts | fit 4/5 | 5/5 exact, median 20k evals | n/a (3 classes) |
| window-3 (8 states) | fit 0/5, OOD ≈ 0.5 | **5/5, 1.00** | 5/5 exact, median 4.3k conflicts | fit 2/5 | 5/5 exact, median 47k evals | none |
| Dyck-1 | ID not fit; OOD @48 0.57, @200 0.50 | ID 1.0; OOD @48 0.67, **@200 0.38** | consistent K=7 machine; @48 0.57, @200 0.38 | 0/5 fit (K=8) | fit 5/5; @48 0.58, @200 0.40 | **5/5, 1.00 at all lengths** (1,024 machines) |
| aⁿbⁿ (corrected test set) | ID 0.99–1.0; OOD 0.56 / 0.55 / **0.41** | ID 1.0; OOD 0.42 / 0.40 / **0.41** | **0/5 found** (budget, K=10 reached) | not run | not run | **5/5, 1.00** (9.2×10⁷ machines, ~4 s) |

Notes: the transformer (sinusoidal positions, 2 layers, 4000 steps) did not reach 99.9% in-distribution accuracy on the regular tasks (57–70%), so its OOD numbers are *failure to train*, not evidence about length generalization. See §2.6.

### 2.2 Structured families: circuit class vs flat table (200 training strings, exact = 0 errors on all 32,766 strings of length ≤ 14 and 1,000 random length-200 strings)

SAT conflicts to an exact program, true (registers, gates) given to the circuit solver, true state count given to the flat solver (best case for both). Circuit: median of 2 seeds, all 2/2 exact except counter-4. LSTM: OOD accuracy at length 96, 3 seeds.

| family | k | flat states | circuit (m, g) | circuit conflicts | flat table | LSTM @96 |
|---|---|---|---|---|---|---|
| window (shift register) | 4 | 16 | (3, 0) | 11 | 501k, **not exact** | 1.00 ×3 |
| | 8 | 256 | (7, 0) | 2,026 | not run | 1.00 ×3 |
| xorwin (XOR of last k bits) | 4 | 16 | (3, 3) | 428 | 797k, exact | 1.00 ×3 |
| | 5 | 32 | (4, 4) | 1,840 | **budget (2M)** | n/a |
| | 6 | 64 | (5, 5) | 6,574 | 348k, **not exact** | 1.00 ×3 |
| | 8 | 256 | (7, 7) | 516,584 | not run | 0.94 / 0.93 / 0.96 |
| lfsr (linear feedback) | 4 | 16 | (4, 3) | 9,932 | 1.02M, exact | 0.97 / 0.58 / 0.91 |
| | 6 | 64 | (6, 3) | 72,990 | 778k, **not exact** | **0.47 / 0.52 / 0.48** |
| | 8 | 256 | (8, 3) | 735,557 | not run | **0.49 / 0.50 / 0.48** |
| counter (ones mod 2ᵏ) | 3 | 8 | (3, 5) | 939,980 | 600, exact | 0.86 / 0.99 / 0.31 |
| | 4 | 16 | (4, 7) | **budget, 0/2 exact** | **budget** | **0.38 / 0.65 / 0.45** |

Caveats on this table: (a) at large flat K the 200-string sample under-determines the machine, so "sat, not exact" is a **data-sufficiency** effect mixed with search cost, and those runs can be *cheaper* than smaller exact ones because fewer constraints bind; (b) flat K ≥ 128 was not attempted; (c) the transformer rows (all ≈ 0.5, never fit) are omitted as uninformative.

What the LSTM column shows: gradient descent with a recurrent state handles shift registers and XOR chains up to k = 7–8, but fails on LFSRs (k ≥ 6) and counters (k ≥ 3–4), where the state bits are coupled by feedback or carries. That is consistent with a known explanation (such functions have almost no signal for gradient methods; recalled from the literature, not verified here). **Discrete SAT search succeeded on LFSR-6/8 where the LSTM sits at chance.** It also failed on counter-4 where nothing worked.

### 2.3 Unstructured control (random machines with K = 2ᵏ states, 40K training strings)

| K | flat SAT (conflicts) | circuit SAT | hill climbing | soft FSM (GD) |
|---|---|---|---|---|
| 4 | 3–8, 3/3 exact | 65k–707k conflicts, exact (needs 4–5 gates) | 3/3 exact (≤ 49k evals) | 1/3 |
| 8 | 23–620, 3/3 exact | **not found** in ~5.4M conflicts, 3/3 | 3/3 exact (≤ 27k evals) | 1/3 |
| 16 | 117k–220k, 2/3 exact (1 inexact) | **not found** in 3.1–3.7M, 3/3 | 2/3 exact (one hit the 1M budget) | 0/3 |
| 32 | not run (Python clause generation too heavy) | not run | **0/3** at 5M evals (train acc 72–99.6%) | not run |

(The first version of this control had a labeling bug on the flat side, logged as A10; only the corrected numbers are shown. The circuit side searched m ∈ {k, k+1}, up to ~12 gates, 300k conflicts per attempt, 900 s cap per job, so "not found" means *not found in that range*.)

### 2.4 Search cost vs. program size (post-hoc finding + pre-registered test)

Across the 53 exact SAT runs of §2.2: `log10(conflicts) ≈ 0.0454·bits + 0.83` (r = 0.84). Per class the slopes are nearly equal (circuit ×10 per 20 bits, r = 0.86, n = 44; flat ×10 per 23 bits, r = 0.98 but only three distinct sizes).
This was found **after** seeing the data (A9). I froze the fit and tested it on 16 random irredundant circuits (m 2–5, g 1–7):

- within ±1 order of magnitude: **94%** (criterion ≥ 70%) ✔
- Spearman(bits, conflicts): **0.604** (criterion ≥ 0.6) ✔ (0.82 without one 0-conflict outlier)
- median |residual| 0.31 orders; the two largest circuits (57, 92 bits) were predicted to ~0.1 orders.

Limits: nearly all held-out points are < 60 bits (interpolation); the bit formulas are mine; counter-4 (98 bits) exceeds the budget although the fit predicts ~2×10⁵, so carry structure makes some programs harder than their length suggests; this says nothing about larger programs or other solvers.

### 2.5 Choosing the class by description length (H11)

Run three bounded searches (flat table, circuit, 1/2-state counter machine), keep the consistent programs, select the fewest bits.
Selected program was OOD-exact in **14/14** runs (7 tasks × 2 seeds): parity → flat (6 bits); mod-3-is-0 → flat (20); window-3 → circuit (6 bits vs flat 56); xorwin-4 → circuit (32); lfsr-4 → circuit (45); Dyck-1 → counter (10 bits; the consistent flat machine, 49 bits, scored 0.36–0.45 at length 200); aⁿbⁿ → counter (28 bits; flat table exhausted its budget).
Overhead: failing classes ran to their *fixed* budgets (e.g. circuit class 0.98M conflicts on Dyck vs 1,024 machines for the counter), so the pre-registered "≤ 3× oracle cost" is **false as implemented**; a doubling-budget Levin schedule was not built. A first mod-3 row was invalid (3-class labels fed to a binary-only harness) and was redone as a binary task (A-log).
Also: `flat_kmax = 10` in this harness, so "flat failed" on xorwin-4 (needs 16 states) reflects the cap, not the solver.

### 2.6 Is the transformer baseline just badly tuned? (sweep)

All nine runs (3 configurations × parity / mod-3 / window-3) finished. Configurations: (A) sinusoidal positions, d=128, 3 layers, lr 3e-4; (B) no positional encoding + causal mask, d=128, 3 layers, lr 1e-3; (C) sinusoidal + causal mask, same size; 10,000 steps each, 1 seed.

- None reached 99.9% in-distribution accuracy at length 12 on parity (0.49–0.53) or mod-3 (0.33–0.39), and none generalized past the training length on any task (accuracy at length 200: 0.30–0.53).
- The only in-distribution fits were on window-3, a finite-window function: (B) 0.90–1.0 for lengths 4–12 and (C) 1.0 at all three lengths. Both collapsed immediately past the training range ((C): 0.54 at length 24, 0.49 at length 200). So even where the transformer learned the task, it did not learn the rule in a way that extends.

So the Phase 1 transformer failure is not just under-tuning *within this small sweep*. A larger search (more steps, relative position schemes, scratchpad / chain-of-thought) was not tried and could change this.

### 2.7 Net-as-oracle distillation (Phases G and G2): a different design from the user's proposal

Train a net (LSTM or transformer, 4000 steps) on Dyck-1 or aⁿbⁿ, label 300 training-range strings with the *net's* predictions (agreement with ground truth 0.90–1.00), search for a program, and score it against ground truth. This is **not** the user's staged idea (see A13); it is reported for completeness.

- **Exact consistency search found no program in any of the 9 completed runs**, even at 99.3% agreement (3 jobs were stopped to free CPU). It is not robust to a few wrong labels, so my pre-registered prediction (i) failed.
- **Fewest-mismatch counter-machine search** (G2, a post-hoc extension, A12; 12 runs): the selected machine scored ≥ 0.99 at length 200 in 10 of the 11 runs with agreement ≥ 0.95 (the 11th scored 0.989); at agreement 0.903 it scored 0.675. The networks themselves scored 0.35–0.41 at length 200 (one 0.69). A flat-table hill-climbing baseline on the same labels stayed ≤ 0.6 in 11 of 12 runs (one run reached 0.93).
- **Estimated cost per token:** LSTM ≈ 3×10⁴ multiply-adds, transformer ≈ 2×10⁵ FLOPs (≈ 2 × parameters), counter machine ≈ 10 integer operations, so ≳ 10³–10⁴ lower. This is a rough count, not measured on hardware.

The caveat that matters: the counter-machine class was supplied by me and is known to contain the answer. This shows a network's in-range behaviour can be turned into an extrapolating program *when the right class is available*; it does not show the class can be discovered.

### 2.8 The user's actual proposal: progressive relaxation of the program class (A13, A14)

Ladder, cheapest and most restricted first: **S1** no recurrence (a lookup on the last w ≤ 6 bits) → **S2** finite state (flat machine by SAT, K ≤ 10) → **S3** counter machine (K ≤ 2). Stop at the first stage that yields a consistent program. 7 tasks × 2 seeds.

- **Naive ladder (accept the first consistent program):** window-3 and xorwin-4 are solved at S1 in ≈ 0 CPU seconds (flat SAT ≈ 0.3 s); parity and mod-3-is-0 at S2; aⁿbⁿ at S3. **Dyck-1 was accepted at S2 with a flat 7-state machine that fails beyond the training length (0.35–0.42 at length 200).** Restricting first locked in a wrong answer, which was my pre-registered falsifier.
- **Validated ladder** (accept a stage only if its program scores ≥ 99% on held-out strings *longer* than any training string): 12 of 12 runs on the six tasks whose target lies in a stage returned a program scoring 100% at length 200. Dyck-1 was rejected at S2 (validation accuracy 0.81–0.90) and solved at S3. lfsr-4 was solved at no stage (it needs 16 states or a circuit class that is not on this ladder).
- **Overhead prediction was false:** refuting S2 on aⁿbⁿ cost ≈ 11 CPU seconds, more than the ≈ 3.5 s of the S3 stage that solved it.
- **Reframing of Phase C:** window-k and xorwin-k are finite-window functions, which S1 solves with a plain lookup table. They need neither recurrence nor circuits. Only lfsr and counter are genuinely recurrent in that study, so the circuit-vs-flat gap on window/xorwin is a statement about how compactly two representations encode a finite-window function.

Caveats: the ladder's classes are hand-picked; validation needs labelled strings longer than the training strings, an extra assumption; tasks are tiny.

---

## 3. Scorecard against the pre-registered predictions

| # | prediction | outcome |
|---|---|---|
| P1 | transformer ID ≥ 95% on parity/mod3, degrades OOD; LSTM good but not reliably 100% | transformer never fit (ID 57–70%) → **false**; LSTM 100% in 5/5 seeds on all regular tasks → **false** |
| P2 | SAT recovers parity/mod3/window3 exactly from ≤ 300 samples in < 10 s | **true** (window-3 exact from ≥ 80 strings, 6/6 seeds; 0.3 s) |
| P3 | soft FSM works on parity/mod3 in most seeds; < 50% for K ≥ 8 | parity 2/5 (**false**), mod3 4/5 (true); random K = 8: 1/3, K = 16: 0/3 (true; it is already 1/3 at K = 4) |
| P4 | hill climbing fails for K ≥ 6 | **false**: exact on random K = 8 (3/3) and K = 16 (2/3); wall between 16 and 32 |
| P5 | SAT wall at K≈12–20; soft earlier; hill earliest | SAT: no wall up to K = 16 on random machines (≈ 10⁵ conflicts), K > 16 untested; soft *is* earlier; hill is **not** the earliest → **mostly false/untested** |
| P6 | DFA-class methods fail OOD on Dyck-1, counter machine succeeds | **true** (0.57–0.58 at 4× length vs 1.00); nets degrade too (LSTM 0.38 @200) |
| P7 | class matters more than search algorithm | **supported** (§2.2, §2.3), qualitatively |
| H8 | circuit SAT exact to k ≥ 8 from ≤ 200 strings with polynomial cost; flat hits a wall by k = 5 | exact to k = 8 ✔; flat wall at K≈16–32 ✔; **polynomial cost false** (×5 per step); counter-4 fails |
| H9 | circuit class gives no advantage on unstructured machines | **true, strongly** |
| H10 | LSTM/transformer fail on LFSR/counter for k ≥ 4 | **partly**: LSTM fails LFSR k ≥ 6 and counter k ≥ 3–4, but solves window and xorwin up to k = 7–8 |
| H11 | dovetailed class selection works at ≤ 3× oracle cost | selection works (14/14); cost bound **false** as implemented |
| G (i) | exact search recovers the counter machine from net labels at ≥ 99% agreement | **false**: no program in 9/9 runs |
| G2 (a) | fewest-mismatch search gives ≥ 99% at length 200 when agreement ≥ 95% | 10/11 ≥ 0.99, one 0.989: **mostly true** |
| G2 (b) | flat baseline on the same labels ≤ 0.6 at length 200 | 11/12 true; one run 0.93 |
| G2 (c) | ≥ 1000× fewer operations per token | **estimated true** (≈ 3×10³–2×10⁴; rough count) |
| A13 (i) | ladder returns an OOD-exact program for every task that lies in a stage | **false for the naive ladder** (Dyck-1 locked in a wrong flat machine); **true with held-out-longer validation** (12/12) |
| A13 (ii) | ≥ 10× faster when the target is in S1 | **true** |
| A13 (iii) | overhead of failed earlier stages < 25% | **false** (aⁿbⁿ: failed stage cost ≈ 3× the successful one) |

---

## 4. What is and isn't new (honest assessment)

Web searches were short and snippet-level, so "I didn't find it" is weak evidence.

- **Replication, not discovery:** the architecture-vs-task length-generalization pattern (LSTM good on regular, nothing but structured memory on context-free) matches Delétang et al., *Neural Networks and the Chomsky Hierarchy* (arXiv 2207.02098).
- **Existing building blocks:** SAT-based minimal automata identification (fbSAT, Ulyantsev et al.), SAT exact synthesis of logic networks (EPFL line of work), recurrent differentiable logic gate networks (arXiv 2508.06097), DreamCoder-style library learning (arXiv 2006.08381), and the link between neural nets and Solomonoff induction (Grau-Moya et al., arXiv 2401.14953).
- **Possibly new (unverified):** (a) a head-to-head, exact-length-generalization comparison of *the same SAT solver* over two program classes on the same tasks, with the flat table losing by orders of magnitude on structured tasks and winning on unstructured ones; (b) the cross-class cost-vs-description-length regularity with an out-of-sample test. (b) may well be folklore in SAT synthesis; nothing here suggests it extends beyond ~120 bits.
- **Not new:** "ML as program search", Levin/MDL selection of program classes, the usefulness of recurrence.

## 5. What this means for the original thesis (Part I only; see REPORT_PART2.md for the proposed system itself)

- **Supported:** loops/state are decisive; discrete program search can find *exact, length-generalizing* programs from a few hundred examples when the program is short in the class's primitives; the choice of primitives matters more than the choice of search algorithm; selecting the class by description length works on these tasks.
- **Not supported, or untested:** that gradient descent / "algebra" is the bottleneck (an LSTM trained by GD solved most regular and many structured tasks; the *relaxation* of a discrete machine to continuous form was the *worst* search method here); that "minimal hierarchy + pure dynamic linking" is best (Phase E is pre-registered, not run); that this scales (nothing here is language-like or has more than ~120 bits).
- **"Restrict first, relax later" (the user's staged idea) is supported as a search strategy, with a hazard:** restricted stages are cheap to try and solved window, parity and mod-3 at once, but the first consistent program in a restricted class can be wrong (Dyck-1), and refuting a class can cost more than solving in the next one (aⁿbⁿ). A held-out longer-string check removed the wrong acceptance in these runs.
- **On "it should match or beat deep learning":** nothing here bears on that scale. The circuit class cost 10³–10⁵× more than a flat table on unstructured machines, so generality has a measurable price; matching deep learning would need representations in which real tasks are short, which is not tested.
- **The wall is real and exponential for discrete search** (SAT: ~×10 per 20–23 bits; hill climbing: K between 16 and 32; circuit gates: ~×5 each). A representation that makes real tasks *short* (learned libraries, knowledge stores) is the open problem, which is where the user's ideas (knowledge-driven execution, dynamic linking) point, and exactly what is untested.

## 6. Bugs and post-hoc changes (all logged in `PROTOCOL.md`)

A11–A14: exact distillation not robust to label noise (prediction failed); I first misread the user's hybrid (distillation instead of progressive relaxation), corrected in A13; the naive ladder locked in a wrong program (A14); a print-key crash in the G2 runner was fixed. · A1 empty-string label (false "non-equivalent" results) · A2 counter-machine class edited after a failure · A6 aⁿbⁿ test set too easy (a DFA checking "0*1*" scored 99.9%) + an infinite loop I introduced while fixing it · A9 cost-vs-bits found post-hoc · A10 control-label bug · the H11 binary-label harness bug (mod-3). Several of these were caught only by checking a result that looked too good or too impossible. There may be others.

## 7. Limitations

Tiny tasks and programs; binary alphabet; the classes in the distillation and ladder experiments are hand-supplied and known to contain the answers; held-out-longer validation assumes labelled longer strings; hand-designed program classes and bit-counting; costs are not comparable across paradigms (conflicts vs evaluations vs GD steps; wall-clock times were measured under up to 6 parallel jobs and are unreliable); 2–5 seeds; SAT at flat K ≥ 32 not run; counter machines limited to K ≤ 2; the Levin schedule not implemented; no test beyond ~120 bits of program size.

## 8. Next steps (pre-registered where marked)

1. **Phase E (pre-registered, A8):** does composing procedures need abstraction? Library with typed linking vs pure untyped dynamic linking vs flat primitives.
2. **Phase D (A7):** processor + fact store; test the interface (binary addressing under noisy queries).
3. Real Levin/doubling-budget scheduler to measure the true cost of not knowing the class.
4. Test the cost-vs-bits regularity beyond 120 bits and with other solvers; add symmetry breaking.
5. Put a circuit/LFSR class and a learned library on the ladder; make the stage test automatic; measure the real cost of failed stages with a doubling-budget schedule.
6. Neural-guided search: a small learned proposal ("intuition") ranking which program to verify exactly ("procedure"), the AlphaZero-style split the user's crystallized/fluid idea resembles.

## 9. Reproduce

`source /root/sandbox/env.sh` (venv, Lean not needed here). Code in `src/`; runners `run_phase1.py`, `run_phaseG2.py`, `run_tower2.py`, `rerun_anbn.py`, `run_phaseC.py`, `run_phaseF.py`, `run_H11.py`, `rerun_control_flat.py`, `run_scaling_random.py`, `run_hill_wall.py`, `run_tf_sweep.py`; analysis `analyze_phase1.py`, `analyze_phaseC.py`, `make_figure.py`; raw results in `results/*.jsonl`. The sandbox in `/root/sandbox` is ephemeral: the repo copy of this folder is what persists if committed.
