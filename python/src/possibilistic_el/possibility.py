import math


def normalized_scores(logp_yes: float, logp_no: float) -> tuple[float, float, float]:
    """Normalize Yes and No and keep the original log(P(Yes) + P(No))"""
    if not math.isfinite(logp_yes) or not math.isfinite(logp_no):
        raise ValueError("Both log-likelihoods must be finite")

    # subtract the larger score so the weights can't both round to zero
    offset = max(logp_yes, logp_no)
    yes_weight = math.exp(logp_yes - offset)
    no_weight = math.exp(logp_no - offset)
    total_weight = yes_weight + no_weight
    p_yes = yes_weight / total_weight
    log_pair_mass = offset + math.log(total_weight)
    return p_yes, 1.0 - p_yes, log_pair_mass


def necessity_from_binary_probability(p_yes: float) -> float:
    """The experiments use n=1. The Java target builder also handles other values of n."""
    if isinstance(p_yes, bool) or not 0.0 <= p_yes <= 1.0:
        raise ValueError(f"p_yes must be in [0, 1], got {p_yes}")
    return max(0.0, 2.0 * p_yes - 1.0)
