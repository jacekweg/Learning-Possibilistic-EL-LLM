"""Get log probabilities for all candidate answers in one vLLM pass"""

import torch
from vllm.v1.sample.logits_processor.interface import LogitsProcessor


class CandidateLogprobs(LogitsProcessor):
    def __init__(self, vllm_config, device, is_pin_memory):
        self.device = device
        self.candidate_ids = None
        self.device_ids = None

    def is_argmax_invariant(self):
        return False

    def update_state(self, batch_update):
        if batch_update is None:
            return

        for _, params, _, _ in batch_update.added:
            candidate_ids = (params.extra_args or {}).get("candidate_ids")
            if candidate_ids is None:
                continue  # vLLM sends dummy requests during profiling

            if self.candidate_ids is None:
                self.candidate_ids = candidate_ids
                self.device_ids = torch.tensor(candidate_ids, device=self.device, dtype=torch.long)
            elif self.candidate_ids != candidate_ids:
                raise ValueError("Contextual candidate token IDs changed within this model instance")

    def apply(self, logits):
        if self.device_ids is None:
            return logits

        # use the full vocabulary so we can check how much probability Yes and No get together
        candidate_logits = logits.index_select(1, self.device_ids)
        log_probs = candidate_logits - torch.logsumexp(logits, dim=1, keepdim=True)

        # hide other tokens so vLLM returns even the least likely answer
        return logits.fill_(float("-inf")).index_copy_(1, self.device_ids, log_probs)
