import argparse
import csv
import json
import sys
from pathlib import Path
from typing import Any

from experiment import MODELS, PROMPT_DIR, ROOT, read_manifest

sys.path.insert(0, str(ROOT / "python/src"))
from possibilistic_el.io import atomic_output, read_csv
from possibilistic_el.scoring import CANDIDATE_SETTINGS, encode_answers, score_candidates

FIELDS = ("comparison", "model", "prompt", "axiom_id", "logp_positive", "logp_negative")
PROMPTS = {"wording": ("current", "universal", "truth", "curation", "direction"),
           "ecai": ("current", "ecai_question", "ecai_simple", "ecai_advanced")}


def _render_prefix(tokenizer, template, question, chat_options):
    messages = [{**message, "content": message["content"].format_map(question)} for message in template]
    return tokenizer.apply_chat_template(messages, tokenize=False, add_generation_prompt=True, **chat_options)


def wording_scores(engine, tokenizer, prefixes):
    from vllm import SamplingParams, TokensPrompt

    # the first comparison scored Yes and No in separate requests
    sequences = []
    for prefix in prefixes:
        _, completions = encode_answers(tokenizer, prefix, ("Yes", "No"))
        sequences.extend(TokensPrompt(prompt_token_ids=ids) for ids in completions)

    params = SamplingParams(temperature=0, max_tokens=1, prompt_logprobs=1, seed=42)
    outputs = engine.generate(sequences, params, use_tqdm=False)

    # each prompt gives us two scores in order, Yes then No
    answer_log_probs = [out.prompt_logprobs[-1][out.prompt_token_ids[-1]].logprob for out in outputs]
    return zip(answer_log_probs[::2], answer_log_probs[1::2], strict=True)


def ecai_scores(engine, tokenizer, prefixes, variant):
    batch = score_candidates(engine, tokenizer, prefixes, ("Yes", "No", "True", "False"))
    
    # only the two ECAI system prompts ask for True or False
    true_false = variant in ("ecai_simple", "ecai_advanced")
    return [logps[2:] if true_false else logps[:2] for _, _, logps in batch]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("comparison", choices=PROMPTS)
    parser.add_argument("model", choices=["qwen3_8b", "llama_3_1_8b_instruct"])
    parser.add_argument("output", type=Path, help="new CSV for this model and comparison")
    parser.add_argument("--models-dir", type=Path, help="local snapshots organized by model key")
    args = parser.parse_args()

    from vllm import LLM

    model = next(row for row in read_manifest(MODELS) if row["model_key"] == args.model)

    compare_wordings = args.comparison == "wording"
    settings: dict[str, Any]
    if compare_wordings:
        settings = dict(max_model_len=2048, gpu_memory_utilization=0.90)
    else:
        settings = dict(max_model_len=512, max_num_seqs=32, max_num_batched_tokens=512,
                        gpu_memory_utilization=0.94, **CANDIDATE_SETTINGS)

    engine = LLM(model=str(args.models_dir / args.model) if args.models_dir else model["hub_id"],
                 revision=model["revision"], tokenizer_revision=model["revision"], dtype="bfloat16",
                 tensor_parallel_size=1, seed=42, enforce_eager=True, enable_prefix_caching=not compare_wordings,
                 **settings)
    tokenizer = engine.get_tokenizer()
    chat_options = {"enable_thinking": False} if model["model_family"] == "qwen" else {}

    templates = json.loads((PROMPT_DIR / "templates.json").read_text())
    records = read_csv(PROMPT_DIR / "questions.csv")
    with atomic_output(args.output, overwrite=False) as stream:
        writer = csv.writer(stream, lineterminator="\n")
        writer.writerow(FIELDS)
        for prompt in PROMPTS[args.comparison]:
            for start in range(0, len(records), 32):
                batch = records[start:start + 32]
                prefixes = [_render_prefix(tokenizer, templates[prompt], row, chat_options) for row in batch]
                scores = (wording_scores(engine, tokenizer, prefixes) if compare_wordings else
                          ecai_scores(engine, tokenizer, prefixes, prompt))
                for row, (logp_positive, logp_negative) in zip(batch, scores, strict=True):
                    writer.writerow([args.comparison, args.model, prompt, row["axiom_id"], logp_positive, logp_negative])


if __name__ == "__main__":
    main()
