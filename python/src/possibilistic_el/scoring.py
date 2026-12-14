"""Get probabilities for all candidate answers in one prediction of the next token"""

from typing import Sequence

from .possibility import normalized_scores

CANDIDATE_SETTINGS = dict(logprobs_mode="processed_logits",
                          logits_processors=["possibilistic_el.candidate_logits:CandidateLogprobs"])


def encode_answers(tokenizer, prefix: str, answers: Sequence[str]) -> tuple[list[int], list[list[int]]]:
    """Check that each answer adds one token and leaves the prompt tokens unchanged"""
    prefix_ids = tokenizer.encode(prefix, add_special_tokens=False)
    completions = [tokenizer.encode(prefix + answer, add_special_tokens=False) for answer in answers]
    if not prefix_ids or any(ids[:-1] != prefix_ids for ids in completions):
        raise ValueError("Each candidate must extend the rendered prefix by one contextual token")
    return prefix_ids, completions


def score_candidates(engine, tokenizer, prefixes, answers):
    """Yield the prompt tokens, answer tokens and log probabilities in answer order"""
    from vllm import SamplingParams, TokensPrompt

    requests = []
    answer_ids = []
    for prefix in prefixes:
        prefix_ids, completions = encode_answers(tokenizer, prefix, answers)
        ids = [tokens[-1] for tokens in completions]
        if len(set(ids)) != len(ids):
            raise ValueError("Answers must have distinct next-token IDs")
        if answer_ids and ids != answer_ids:
            raise ValueError("Answer token IDs differ within a batch")
        answer_ids = ids
        requests.append(TokensPrompt(prompt_token_ids=prefix_ids))

    if not requests:
        return

    params = SamplingParams(temperature=0, max_tokens=1, logprobs=len(answers), detokenize=False,
                            extra_args={"candidate_ids": answer_ids})
    outputs = engine.generate(requests, params, use_tqdm=False)
    for request, output in zip(requests, outputs, strict=True):
        if output.prompt_token_ids != request["prompt_token_ids"]:
            raise ValueError("vLLM did not echo the submitted prefix")
        step = output.outputs[0].logprobs[0]
        yield output.prompt_token_ids, answer_ids, tuple(step[token].logprob for token in answer_ids)


class YesNoScorer:
    def __init__(self, llm, tokenizer, *, enable_thinking: bool | None = False):
        self.llm = llm
        self.tokenizer = tokenizer
        self.chat_options = {} if enable_thinking is None else {"enable_thinking": enable_thinking}

    def _render(self, prompt: str) -> str:
        return self.tokenizer.apply_chat_template(
            [{"role": "user", "content": prompt}], tokenize=False, add_generation_prompt=True, **self.chat_options
        )

    def score(self, prompts: Sequence[str], *, include_tokens: bool = False) -> list[dict]:
        """Send each prompt once and read the scores for both answers"""
        prefixes = (self._render(prompt) for prompt in prompts)
        batch = score_candidates(self.llm, self.tokenizer, prefixes, ("Yes", "No"))
        scores = []
        for prefix_ids, (yes_id, no_id), (logp_yes, logp_no) in batch:
            p_yes, p_no, log_pair_mass = normalized_scores(logp_yes, logp_no)
            score: dict = dict(logp_yes=logp_yes, logp_no=logp_no, p_yes=p_yes, p_no=p_no)
            if include_tokens:
                score.update(log_pair_mass=log_pair_mass, prefix_token_ids=prefix_ids,
                             yes_token_id=yes_id, no_token_id=no_id)
            scores.append(score)
        return scores
