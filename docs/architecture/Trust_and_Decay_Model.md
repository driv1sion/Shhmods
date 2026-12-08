# Trust and Decay Model

Shhmods abandons single-number point reputation systems in favor of **Compartmentalized Behavioral Trust with Exponential Penalty Decay**.

## Trust Compartmentalization
Trust is tracked independently on a unified `[0.0, 1.0]` scale across compartments in `user_trust_snapshot` (`TrustDimension.java`):
* **SPAM:** Posting repetitive links, extreme burst rates, or identical hashes.
* **HARASSMENT:** Using banned keywords, toxic behavior, or targeted attacks.
* **COORDINATION:** Participating in coordinated bursts or brigading.

## Evidence-Volume Uncertainty Gating
Each compartment tracks positive observations ($\alpha \ge 1.0$) and exponentially decayed infraction weight ($\beta \ge 0.0$):

$$\text{Score} = \frac{\alpha}{\alpha + \beta}, \quad \text{Confidence} = 1 - \frac{1}{\sqrt{\alpha + \beta + 1}}$$

- `Confidence` is an evidence-volume saturation heuristic (not a calibrated posterior probability) used to distinguish brand-new low-information accounts ($\text{confidence} < 0.35$) from confirmed repeat offenders.
- **Asymmetric Privilege Gating:** Penalties decay exponentially over time ($W(t) = \beta \cdot e^{-\lambda \Delta t}$), but bypassing URL review requires sustained positive interactions ($\alpha \ge 8$), preventing abusive accounts from recovering sensitive privileges simply by idling.

## Append-Only Trust Events & Appeals
Infractions and reversals are recorded in `trust_event`. When a moderator overturns an enforcement action on appeal, the original infraction is marked `is_contested = TRUE` and a compensating reversal observation is applied via `TrustCalculatorService.compensateFalsePositive()`.
