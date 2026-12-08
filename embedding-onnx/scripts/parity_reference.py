"""Python reference vectors for the multilingual-e5-small parity test (design 3.1).

Run with the uv environment outside the repo (torch CPU, transformers):
    ~/doclens-ops/venv-parity/.venv/bin/python -I embedding-onnx/scripts/parity_reference.py <model_dir> <out_dir>

model_dir is the Hugging Face snapshot at the pinned revision (config.json, model.safetensors, tokenizer files).
Writes <out_dir>/reference.json: 50 fixed inputs (Korean, English, emoji, identifiers, whitespace,
511/512/513 tokens, with and without the e5 prefix) with the token ids, the pre-truncation token count and the
vector: mean pooling over attention mask 1 of last_hidden_state, then L2 normalization, all float32.
Each input runs alone (batch of 1), torch uses one thread.

Tokens come from the pinned tokenizer.json through the Hugging Face `tokenizers` library, the same file whose
SHA-256 is in the embedding contract. transformers 5 AutoTokenizer rebuilds the XLM-R pipeline from its class
definition (WhitespaceSplit + Metaspace) and drops a trailing whitespace token that tokenizer.json keeps, so its
ids are recorded per case as autoTokenizerIds and counted in meta, not used for the vectors.
"""
import json, platform, sys
from pathlib import Path

import torch
import torch.nn.functional as F
import transformers
from tokenizers import Tokenizer
from transformers import AutoModel, AutoTokenizer

MAX_TOKENS = 512
SELFTEST = "query: DocLens selftest"

KOREAN = ["스프링 부트에서 데이터소스 URL은 어떻게 설정하나요?", "액추에이터 health 엔드포인트를 외부에 노출하는 방법",
          "프로파일별로 다른 설정 파일을 쓰려면", "로그 레벨을 패키지마다 바꾸는 설정",
          "내장 톰캣 포트를 8081로 바꾸기", "테스트에서 웹 서버 없이 MockMvc 쓰기",
          "구성 속성 바인딩이 실패할 때 확인할 것", "가상 스레드를 켜는 속성은 무엇인가"]
ENGLISH = ["How do I configure the datasource URL in Spring Boot?", "Expose the actuator health endpoint over HTTP",
           "Profile-specific configuration files and their precedence", "Set the logging level for a package",
           "Change the embedded Tomcat port", "Use MockMvc in a test without starting a server",
           "Why does configuration property binding fail?", "Enable virtual threads with a property"]
EMOJI = ["🙂 스프링 부트 🚀", "health check ✅ or ❌?", "👩‍💻 developer tools 🛠️", "🇰🇷 한국어 문서 📚"]
IDENTIFIERS = ["spring.datasource.url", "@ConfigurationProperties(prefix = \"app\")",
               "management.endpoints.web.exposure.include=*", "SpringApplication.run(App.class, args);",
               "spring.threads.virtual.enabled", "server.port=${PORT:8080}"]
WHITESPACE = ["", "   ", "\n\n", "a\tb", "  leading and trailing  "]


def length_cases(counter):
    cases = []
    for prefix, word in (("passage: ", "spring"), ("query: ", "boot")):
        for target in (511, 512, 513):
            k = 1
            while len(counter.encode(prefix + " ".join([word] * k)).ids) < target:
                k += 1
            text = prefix + " ".join([word] * k)
            assert len(counter.encode(text).ids) == target, (prefix, target)
            cases.append(text)
    cases.append("passage: Getting Started > Installing\n\n" + " ".join(KOREAN + ENGLISH) * 8)
    return cases


def inputs(counter):
    base = KOREAN + ENGLISH + EMOJI + IDENTIFIERS + WHITESPACE
    prefixed = []
    for index, text in enumerate(base):
        prefixed.append(("query: ", "passage: ", "")[index % 3] + text)
    result = [SELFTEST] + prefixed + length_cases(counter)
    while len(result) < 50:
        result.append("passage: " + KOREAN[len(result) % 8] + "\n\n" + ENGLISH[len(result) % 8])
    return result[:50]


def main(model_dir, out_dir):
    torch.set_num_threads(1)
    counter = Tokenizer.from_file(str(Path(model_dir) / "tokenizer.json"))
    truncator = Tokenizer.from_file(str(Path(model_dir) / "tokenizer.json"))
    truncator.enable_truncation(MAX_TOKENS)
    auto = AutoTokenizer.from_pretrained(model_dir)
    model = AutoModel.from_pretrained(model_dir, dtype=torch.float32).eval()
    cases = []
    with torch.no_grad():
        for text in inputs(counter):
            encoded = truncator.encode(text)
            ids = torch.tensor([encoded.ids])
            mask_ids = torch.tensor([encoded.attention_mask])
            hidden = model(input_ids=ids, attention_mask=mask_ids).last_hidden_state
            mask = mask_ids.unsqueeze(-1).to(hidden.dtype)
            pooled = (hidden * mask).sum(dim=1) / mask.sum(dim=1)
            vector = F.normalize(pooled, p=2, dim=1)[0]
            cases.append({"input": text, "ids": encoded.ids, "mask": encoded.attention_mask,
                          "tokenCount": len(counter.encode(text).ids),
                          "autoTokenizerIds": auto(text, truncation=True, max_length=MAX_TOKENS)["input_ids"],
                          "vector": [float(v) for v in vector.to(torch.float32)]})
    out = Path(out_dir)
    out.mkdir(parents=True, exist_ok=True)
    meta = {"python": platform.python_version(), "torch": torch.__version__, "transformers": transformers.__version__,
            "platform": platform.platform(), "threads": 1, "modelDir": str(model_dir), "maxTokens": MAX_TOKENS,
            "tokenizer": "tokenizers " + __import__("tokenizers").__version__ + " from tokenizer.json",
            "autoTokenizerDiffers": sum(case["autoTokenizerIds"] != case["ids"] for case in cases)}
    (out / "reference.json").write_text(json.dumps({"meta": meta, "cases": cases}, ensure_ascii=False) + "\n")
    print(json.dumps(meta), len(cases), "cases")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
