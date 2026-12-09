"""Generates the tiny 384-dim ONNX model and tokenizer used by embedding-onnx tests in CI.

Run with the uv environment outside the repo (onnx, numpy, tokenizers):
    ~/doclens-ops/venv-onnx/.venv/bin/python embedding-onnx/scripts/make_tiny_model.py

Writes into embedding-onnx/src/testFixtures/resources/tiny-e5/:
    onnx/model.onnx   inputs input_ids, attention_mask, token_type_ids (int64 [batch, seq]),
                      output last_hidden_state = tanh(E[input_ids] + T[token_type_ids]) * attention_mask
    tokenizer.json    WordLevel, whitespace split, "<s> $A </s>" template, same special ids as XLM-R
    contract.json     EmbeddingContract values: file SHA-256s and the selftest vector
    expected.json     numpy reference: token ids, token counts and vectors for a few inputs
    wrong-output/onnx/model.onnx  same inputs, output named pooler_output (output name check)
The output is deterministic: running it twice gives identical bytes.
"""
import hashlib, json
from pathlib import Path

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper
from tokenizers import Tokenizer

OUT = Path(__file__).resolve().parents[1] / "src/testFixtures/resources/tiny-e5"
HIDDEN, MAX_TOKENS = 384, 512
SPECIAL = ["<s>", "<pad>", "</s>", "<unk>"]
WORDS = ["query:", "passage:", "DocLens", "selftest", "spring", "boot", "actuator", "health", "endpoint",
         "datasource", "url", "server", "port", "logging", "level", "bean", "profile", "test", "web", "security",
         "스프링", "부트", "설정", "포트", "로그", "🙂", "Section", ">", "Getting", "Started", "the", "a", "of", "to",
         "and", "is", "in", "for", "with", "on"]
VOCAB = {token: index for index, token in enumerate(SPECIAL + WORDS)}


def tokenizer_json():
    special = [{"id": VOCAB[t], "content": t, "single_word": False, "lstrip": False, "rstrip": False,
                "normalized": False, "special": True} for t in SPECIAL]
    template = {"type": "TemplateProcessing",
                "single": [{"SpecialToken": {"id": "<s>", "type_id": 0}}, {"Sequence": {"id": "A", "type_id": 0}},
                           {"SpecialToken": {"id": "</s>", "type_id": 0}}],
                "pair": [{"SpecialToken": {"id": "<s>", "type_id": 0}}, {"Sequence": {"id": "A", "type_id": 0}},
                         {"SpecialToken": {"id": "</s>", "type_id": 0}}, {"Sequence": {"id": "B", "type_id": 0}},
                         {"SpecialToken": {"id": "</s>", "type_id": 0}}],
                "special_tokens": {t: {"id": t, "ids": [VOCAB[t]], "tokens": [t]} for t in ("<s>", "</s>")}}
    return {"version": "1.0", "truncation": None, "padding": None, "added_tokens": special, "normalizer": None,
            "pre_tokenizer": {"type": "WhitespaceSplit"}, "post_processor": template, "decoder": None,
            "model": {"type": "WordLevel", "vocab": VOCAB, "unk_token": "<unk>"}}


def model(embeddings, types):
    graph = helper.make_graph(
        [helper.make_node("Gather", ["E", "input_ids"], ["tokens"]),
         helper.make_node("Gather", ["T", "token_type_ids"], ["kinds"]),
         helper.make_node("Add", ["tokens", "kinds"], ["sum"]),
         helper.make_node("Tanh", ["sum"], ["hidden"]),
         helper.make_node("Cast", ["attention_mask"], ["maskf"], to=TensorProto.FLOAT),
         helper.make_node("Unsqueeze", ["maskf", "axis"], ["mask3"]),
         helper.make_node("Mul", ["hidden", "mask3"], ["last_hidden_state"])],
        "tiny_e5",
        [helper.make_tensor_value_info(name, TensorProto.INT64, ["batch_size", "sequence_length"])
         for name in ("input_ids", "attention_mask", "token_type_ids")],
        [helper.make_tensor_value_info("last_hidden_state", TensorProto.FLOAT, ["batch_size", "sequence_length", HIDDEN])],
        [numpy_helper.from_array(embeddings, "E"), numpy_helper.from_array(types, "T"),
         numpy_helper.from_array(np.array([2], dtype=np.int64), "axis")])
    built = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 17)], producer_name="doclens-fixture")
    built.ir_version = 8
    onnx.checker.check_model(built)
    return built


def wrong_output_model():
    graph = helper.make_graph(
        [helper.make_node("Cast", ["input_ids"], ["idsf"], to=TensorProto.FLOAT),
         helper.make_node("Unsqueeze", ["idsf", "axis"], ["pooler_output"])],
        "wrong_output",
        [helper.make_tensor_value_info(name, TensorProto.INT64, ["batch_size", "sequence_length"])
         for name in ("input_ids", "attention_mask", "token_type_ids")],
        [helper.make_tensor_value_info("pooler_output", TensorProto.FLOAT, ["batch_size", "sequence_length", 1])],
        [numpy_helper.from_array(np.array([2], dtype=np.int64), "axis")])
    built = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 17)], producer_name="doclens-fixture")
    built.ir_version = 8
    onnx.checker.check_model(built)
    return built


def reference(text, embeddings, types):
    content = [VOCAB.get(word, VOCAB["<unk>"]) for word in text.split()]
    ids = [VOCAB["<s>"]] + content[:MAX_TOKENS - 2] + [VOCAB["</s>"]]
    hidden = np.tanh(embeddings[ids] + types[0])
    pooled = hidden.mean(axis=0, dtype=np.float32)
    vector = (pooled / np.linalg.norm(pooled)).astype(np.float32)
    return {"input": text, "ids": ids, "tokenCount": len(content) + 2, "vector": [float(v) for v in vector]}


def sha256(path):
    return "sha256:" + hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    rng = np.random.default_rng(20261209)
    embeddings = rng.normal(0, 0.5, (len(VOCAB), HIDDEN)).astype(np.float32)
    types = rng.normal(0, 0.1, (2, HIDDEN)).astype(np.float32)
    (OUT / "onnx").mkdir(parents=True, exist_ok=True)
    onnx.save(model(embeddings, types), OUT / "onnx/model.onnx")
    (OUT / "wrong-output/onnx").mkdir(parents=True, exist_ok=True)
    onnx.save(wrong_output_model(), OUT / "wrong-output/onnx/model.onnx")
    (OUT / "tokenizer.json").write_text(json.dumps(tokenizer_json(), ensure_ascii=False, indent=1) + "\n")

    inputs = ["query: DocLens selftest", "passage: spring boot actuator health endpoint",
              "passage: Getting Started > Section\n\n스프링 부트 설정 🙂 unknownword", "query: " + "spring " * 600]
    expected = [reference(text, embeddings, types) for text in inputs]
    counter = Tokenizer.from_file(str(OUT / "tokenizer.json"))
    truncator = Tokenizer.from_file(str(OUT / "tokenizer.json"))
    truncator.enable_truncation(MAX_TOKENS)
    for case in expected:
        assert len(counter.encode(case["input"]).ids) == case["tokenCount"], case["input"][:40]
        assert truncator.encode(case["input"]).ids == case["ids"], case["input"][:40]

    contract = {"model": "doclens/tiny-e5-fixture", "revision": "fixture-1",
                "files": {"onnx/model.onnx": sha256(OUT / "onnx/model.onnx"), "tokenizer.json": sha256(OUT / "tokenizer.json")},
                "dimension": HIDDEN, "queryPrefix": "query: ", "passagePrefix": "passage: ", "pooling": "mean",
                "normalization": "l2", "maxTokens": MAX_TOKENS, "truncation": "head-512", "inputFormatVersion": 1,
                "selftestVector": expected[0]["vector"]}
    (OUT / "contract.json").write_text(json.dumps(contract, indent=1) + "\n")
    (OUT / "expected.json").write_text(json.dumps(expected, ensure_ascii=False) + "\n")
    print(json.dumps(contract["files"], indent=1))


if __name__ == "__main__":
    main()
