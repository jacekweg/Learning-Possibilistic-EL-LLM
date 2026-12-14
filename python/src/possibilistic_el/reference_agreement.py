"""Check agreement with HermiT's reference labels before and after closure"""

import gzip
import hashlib
import json
from pathlib import Path

from .possibility import necessity_from_binary_probability


def read_reference(directory: Path):
    metadata = json.loads((directory / "metadata.json").read_bytes())
    with gzip.open(directory / "scored-positive-ids.txt.gz", "rb") as stream:
        data = stream.read()

    positives = set(data.decode("ascii").splitlines())
    expected = metadata["scored"]
    if len(positives) != expected["entailed"] or hashlib.sha256(data).hexdigest() != expected["positive_ids_sha256"]:
        raise ValueError(f"Reference labels do not match their metadata in {directory}")
    return metadata, positives


def read_scores(path: Path) -> tuple[dict[str, float], str]:
    probabilities = {}
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for line in stream:
            digest.update(line)
            row = json.loads(line)
            axiom_id = row["axiom_id"]
            if axiom_id in probabilities:
                raise ValueError(f"Duplicate score for {axiom_id} in {path}")
            probabilities[axiom_id] = row["p_yes"]
    return probabilities, digest.hexdigest()


def verify_inputs(report, probabilities, score_digest, metadata, reference_ids, queries):

    if score_digest != report["scores_sha256"]:
        raise ValueError("Scores differ from those used to build the target")
    
    if metadata["admitted_sha256"] != report["source_ontology_sha256"]:
        raise ValueError("Reference labels and target use different source ontologies")

    pool = metadata["scored"]
    if pool["pool_sha256"] != report["scored_pool_sha256"] or len(probabilities) != pool["rows"]:
        raise ValueError("Reference labels and scores must cover the same pool")
    
    if probabilities.keys() != queries.keys() or not reference_ids.issubset(probabilities):
        raise ValueError("The scored queries must cover all scores and reference-positive IDs")

    levels = [cut["alpha"] for cut in report["cuts"]]
    if report["n"] != 1 or levels != [0.75, 0.50, 0.25]:
        raise ValueError("Expected thresholds 0.75, 0.50 and 0.25 at n=1")


def reference_rows(run: Path, model: str, dataset: str, *, queries, targets, score_data, reference):
    """count how many inclusions we accept and how many the reference confirms"""
    report = json.loads((run / "targets" / model / dataset / "targets_report.json").read_bytes())
    probabilities, score_digest = score_data
    metadata, reference_ids = reference
    verify_inputs(report, probabilities, score_digest, metadata, reference_ids, queries)

    scores = {axiom_id: necessity_from_binary_probability(p_yes) for axiom_id, p_yes in probabilities.items()}

    for cut in report["cuts"]:
        alpha = cut["alpha"]
        # a query below the threshold can still follow from the accepted inclusions
        direct = {axiom_id for axiom_id, score in scores.items() if score >= alpha}
        closed = {axiom_id for axiom_id, query in queries.items() if targets[alpha].entails(*query)}
        if len(direct) != cut["raw_cut_size"] or not direct <= closed:
            raise ValueError(f"Direct cut and closed target disagree for {model}/{dataset} at {alpha}")

        yield dict(model=model, dataset=dataset, n=report["n"], alpha=alpha,
                   raw_target_size=len(direct), closed_target_size=len(closed),
                   raw_tp=len(direct & reference_ids), closed_tp=len(closed & reference_ids),
                   reference_positives=len(reference_ids))
