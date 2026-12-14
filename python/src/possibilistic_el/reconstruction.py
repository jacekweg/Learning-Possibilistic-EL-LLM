"""Compare what the learner and the target entail at each level and across all levels"""

from statistics import mean

from .io import require
from .possibility import necessity_from_binary_probability


def layer_disagreement(target, hypothesis, sizes, stage):
    """Count errors at one threshold and keep track of which queries had them"""
    require(target.classes == hypothesis.classes and target.roles == hypothesis.roles,
            "Target and hypothesis signatures differ")

    differences, false_positives = {}, {}
    for family in sizes:
        target_masks = target.family_masks[family]
        learned_masks = hypothesis.family_masks[family]
        # XOR marks all disagreements, a false positive means only the learner says 'yes'
        differences[family] = tuple(expected ^ learned for expected, learned in zip(target_masks, learned_masks))
        false_positives[family] = sum((learned & ~expected).bit_count()
                                      for expected, learned in zip(target_masks, learned_masks))

    wrong = family_counts(differences)
    missed = {family: count - false_positives[family] for family, count in wrong.items()}
    metrics = {
        f"{stage}_error": family_mean(wrong, sizes),
        f"{stage}_false_positive_error": family_mean(false_positives, sizes),
        f"{stage}_missed_positive_error": family_mean(missed, sizes),
        f"{stage}_existential_right_misses": missed["existential_right"],
        f"{stage}_other_family_misses": sum(missed.values()) - missed["existential_right"],
        **family_errors(wrong, sizes, stage),
    }
    return metrics, differences


def family_mean(counts, sizes):
    return mean(counts[family] / size for family, size in sizes.items() if size)


def positive_recall_inputs(target, cumulative, sizes):
    positives = sum(mask.bit_count() for mask in target.family_masks["existential_right"])
    either_yes = {}
    for family in sizes:
        pairs = zip(target.family_masks[family], cumulative.family_masks[family])
        either_yes[family] = sum((expected | learned).bit_count() for expected, learned in pairs)
    return dict(existential_right_target_positives=positives,
                cumulative_both_no=1 - family_mean(either_yes, sizes))


def family_errors(counts, sizes, stage):
    return {f"{stage}_{family}_error": counts[family] / size if size else None
            for family, size in sizes.items()}


def family_counts(family_masks):
    return {family: sum(mask.bit_count() for mask in masks) for family, masks in family_masks.items()}


def grade_summary(model, dataset, seed, cumulative_errors, sizes, positive_role_masks):
    high, middle, low = cumulative_errors
    grade_errors = {}
    for family in sizes:
        level_masks = zip(high[family], middle[family], low[family])
        grade_errors[family] = tuple(top | mid | bottom for top, mid, bottom in level_masks)
    wrong = family_counts(grade_errors)

    def positive_errors(errors):
        pairs = zip(positive_role_masks, errors["existential_right"])
        return sum((positive & wrong_grade).bit_count() for positive, wrong_grade in pairs)

    positives = sum(mask.bit_count() for mask in positive_role_masks)
    return dict(model=model, dataset=dataset, seed=seed, wrong_grade_queries=sum(wrong.values()),
                reconstruction_size=sum(sizes.values()), family_balanced_grade_error=family_mean(wrong, sizes),
                **family_errors(wrong, sizes, "final_grade"),
                existential_right_target_positives=positives,
                existential_right_exact_positive_grade=positives - positive_errors(grade_errors),
                existential_right_zero_for_positive_grade=positive_errors(low))


def grade(query, layers):
    return next((level for level, ontology in layers.items() if ontology.entails(*query)), 0.0)


def role_queries(scored_queries):
    return {axiom_id: query for axiom_id, query in scored_queries if query[0] == "existential_right"}


def role_grade_groups(target_layers, queries, probabilities):
    groups = {"exact_grade_direct": [], "exact_grade_raised_by_closure": []}
    for axiom_id, query in queries.items():
        target_grade = grade(query, target_layers)
        if not target_grade:
            continue

        direct_score = necessity_from_binary_probability(probabilities[axiom_id])
        group = "exact_grade_direct" if direct_score >= target_grade else "exact_grade_raised_by_closure"
        groups[group].append((query, target_grade))
    return groups


def grade_recovery(learned_layers, groups):
    result = {}
    for group, queries in groups.items():
        matched = sum(grade(query, learned_layers) == target_grade for query, target_grade in queries)
        result[group] = matched / len(queries) if queries else None
    return result


def grade_recovery_means(records, cohorts):
    metrics = ("exact_grade_direct", "exact_grade_raised_by_closure")
    groups = {cohort: [] for cohort in cohorts.values()}
    for row in records:
        groups[cohorts[row["dataset"]]].append(row)

    output = []
    for cohort, runs in groups.items():
        averages = {}
        for metric in metrics:
            values = [float(run[metric]) for run in runs if run[metric] not in ("", None)]
            averages[metric] = mean(values) if values else None
        output.append(dict(cohort=cohort, **averages))
    return output
