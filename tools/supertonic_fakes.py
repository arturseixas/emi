"""
Gera modelos ONNX minúsculos com as mesmas entradas e saídas do Supertonic 3 e as saídas de
referência calculadas com a lógica de inferência oficial (py/helper.py do repositório
supertone-inc/supertonic, licença MIT), transcrita abaixo em `Ref`.

Os testes do core rodam o motor em Kotlin sobre esses mesmos arquivos e comparam com a referência.
Nenhum peso real é baixado: os modelos aqui são operações simples com pesos aleatórios fixos.

Uso:
  python3 tools/supertonic_fakes.py core/src/test/resources/supertonic
Requer: numpy, onnx, onnxruntime.
"""
import json
import os
import re
import sys
from unicodedata import normalize

import numpy as np
import onnx
from onnx import TensorProto, helper as oh, numpy_helper

out = sys.argv[1]
os.makedirs(out, exist_ok=True)
rng = np.random.default_rng(7)

# Configuração pequena: 1000 Hz, blocos de 8 amostras, compressão 2, latente 3 -> 6 canais.
cfg = {"ae": {"sample_rate": 1000, "base_chunk_size": 8}, "ttl": {"chunk_compress_factor": 2, "latent_dim": 3}}
json.dump(cfg, open(os.path.join(out, "tts.json"), "w"))
SR, BASE, CCF, LDIM = 1000, 8, 2, 3
CH = LDIM * CCF

# Indexador: ASCII imprimível, letras com acento decompostas (marcas combinantes) e reticências.
indexer = [-1] * 65536
n = 1
for cp in list(range(32, 127)) + list(range(0x300, 0x370)) + [0x2026]:
    indexer[cp] = n
    n += 1
VOCAB = n
json.dump(indexer, open(os.path.join(out, "unicode_indexer.json"), "w"))

style = {
    "style_ttl": {"dims": [1, 4, 5], "data": rng.normal(0, 0.1, (1, 4, 5)).round(6).tolist()},
    "style_dp": {"dims": [1, 2, 3], "data": rng.normal(0, 0.1, (1, 2, 3)).round(6).tolist()},
}
json.dump(style, open(os.path.join(out, "voice.json"), "w"))


def const(name, arr):
    return numpy_helper.from_array(np.asarray(arr), name)


def save(graph, name):
    m = oh.make_model(graph, opset_imports=[oh.make_opsetid("", 17)])
    m.ir_version = 8
    onnx.checker.check_model(m)
    onnx.save(m, os.path.join(out, name))


f32, i64 = TensorProto.FLOAT, TensorProto.INT64
ids = oh.make_tensor_value_info("text_ids", i64, [1, "L"])
mask = oh.make_tensor_value_info("text_mask", f32, [1, 1, "L"])

# duration_predictor: dur = 0.05*sum(mask) + 0.1*mean(style_dp) + 1e-4*sum(ids*mask)
save(oh.make_graph([
    oh.make_node("ReduceSum", ["text_mask", "ax12"], ["len"], keepdims=0),
    oh.make_node("ReduceMean", ["style_dp"], ["smean"], axes=[1, 2], keepdims=0),
    oh.make_node("Cast", ["text_ids"], ["idsf"], to=f32),
    oh.make_node("Squeeze", ["text_mask", "ax1"], ["m2"]),
    oh.make_node("Mul", ["idsf", "m2"], ["idm"]),
    oh.make_node("ReduceSum", ["idm", "ax1"], ["idsum"], keepdims=0),
    oh.make_node("Mul", ["len", "k_len"], ["a"]),
    oh.make_node("Mul", ["smean", "k_style"], ["b"]),
    oh.make_node("Mul", ["idsum", "k_ids"], ["c"]),
    oh.make_node("Add", ["a", "b"], ["ab"]),
    oh.make_node("Add", ["ab", "c"], ["dur"]),
], "dp", [ids, oh.make_tensor_value_info("style_dp", f32, [1, 2, 3]), mask],
    [oh.make_tensor_value_info("dur", f32, [1])],
    [const("ax12", np.array([1, 2], np.int64)), const("ax1", np.array([1], np.int64)),
     const("k_len", np.float32(0.05)), const("k_style", np.float32(0.1)), const("k_ids", np.float32(1e-4))]),
    "duration_predictor.onnx")

# text_encoder: emb[b, c, l] = E[ids[b, l], c] * mask + mean(style_ttl)
C = 8
save(oh.make_graph([
    oh.make_node("Gather", ["E", "text_ids"], ["g"], axis=0),
    oh.make_node("Transpose", ["g"], ["gt"], perm=[0, 2, 1]),
    oh.make_node("Mul", ["gt", "text_mask"], ["gm"]),
    oh.make_node("ReduceMean", ["style_ttl"], ["sm"], axes=[1, 2], keepdims=1),
    oh.make_node("Add", ["gm", "sm"], ["text_emb"]),
], "te", [ids, oh.make_tensor_value_info("style_ttl", f32, [1, 4, 5]), mask],
    [oh.make_tensor_value_info("text_emb", f32, [1, C, "L"])],
    [const("E", rng.normal(0, 0.5, (VOCAB, C)).astype(np.float32))]), "text_encoder.onnx")

# vector_estimator: xt' = 0.8*xt + (mean(emb) + mean(style) + step/total) * latent_mask + 0.001*sum(text_mask)
save(oh.make_graph([
    oh.make_node("Mul", ["noisy_latent", "k08"], ["x8"]),
    oh.make_node("ReduceMean", ["text_emb"], ["em"], axes=[1, 2], keepdims=1),
    oh.make_node("ReduceMean", ["style_ttl"], ["sm"], axes=[1, 2], keepdims=1),
    oh.make_node("Div", ["current_step", "total_step"], ["frac"]),
    oh.make_node("Unsqueeze", ["frac", "ax12"], ["frac3"]),
    oh.make_node("Add", ["em", "sm"], ["es"]),
    oh.make_node("Add", ["es", "frac3"], ["esf"]),
    oh.make_node("Mul", ["esf", "latent_mask"], ["drift"]),
    oh.make_node("ReduceSum", ["text_mask"], ["ts"], keepdims=1),
    oh.make_node("Mul", ["ts", "k001"], ["tsk"]),
    oh.make_node("Add", ["x8", "drift"], ["y"]),
    oh.make_node("Add", ["y", "tsk"], ["xt"]),
], "ve", [
    oh.make_tensor_value_info("noisy_latent", f32, [1, CH, "T"]),
    oh.make_tensor_value_info("text_emb", f32, [1, C, "L"]),
    oh.make_tensor_value_info("style_ttl", f32, [1, 4, 5]),
    mask,
    oh.make_tensor_value_info("latent_mask", f32, [1, 1, "T"]),
    oh.make_tensor_value_info("current_step", f32, [1]),
    oh.make_tensor_value_info("total_step", f32, [1]),
], [oh.make_tensor_value_info("xt", f32, [1, CH, "T"])],
    [const("k08", np.float32(0.8)), const("k001", np.float32(0.001)), const("ax12", np.array([1, 2], np.int64))]),
    "vector_estimator.onnx")

# vocoder: wav = tanh(reshape(transpose(latent) @ W, [1, -1]))
save(oh.make_graph([
    oh.make_node("Transpose", ["latent"], ["lt"], perm=[0, 2, 1]),
    oh.make_node("MatMul", ["lt", "W"], ["mm"]),
    oh.make_node("Reshape", ["mm", "shape"], ["r"]),
    oh.make_node("Tanh", ["r"], ["wav"]),
], "voc", [oh.make_tensor_value_info("latent", f32, [1, CH, "T"])],
    [oh.make_tensor_value_info("wav", f32, [1, "N"])],
    [const("W", rng.normal(0, 0.3, (CH, BASE * CCF)).astype(np.float32)), const("shape", np.array([1, -1], np.int64))]),
    "vocoder.onnx")

# ---- Referência: lógica de py/helper.py (supertone-inc/supertonic, MIT), transcrita.
import onnxruntime as ort


class Ref:
    EMOJI = re.compile(
        "[\U0001f600-\U0001f64f\U0001f300-\U0001f5ff\U0001f680-\U0001f6ff\U0001f700-\U0001f77f"
        "\U0001f780-\U0001f7ff\U0001f800-\U0001f8ff\U0001f900-\U0001f9ff\U0001fa00-\U0001fa6f"
        "\U0001fa70-\U0001faff\u2600-\u26ff\u2700-\u27bf\U0001f1e6-\U0001f1ff]+", flags=re.UNICODE)
    REPL = {"–": "-", "‑": "-", "—": "-", "_": " ", "\u201c": '"', "\u201d": '"', "\u2018": "'", "\u2019": "'",
            "´": "'", "`": "'", "[": " ", "]": " ", "|": " ", "/": " ", "#": " ", "→": " ", "←": " "}

    def __init__(self, d):
        self.cfg = json.load(open(os.path.join(d, "tts.json")))
        self.indexer = json.load(open(os.path.join(d, "unicode_indexer.json")))
        o = ort.SessionOptions()
        self.dp, self.te, self.ve, self.voc = [ort.InferenceSession(os.path.join(d, n), o, providers=["CPUExecutionProvider"])
                                               for n in ("duration_predictor.onnx", "text_encoder.onnx", "vector_estimator.onnx", "vocoder.onnx")]

    def preprocess(self, text, lang):
        text = normalize("NFKD", text)
        text = self.EMOJI.sub("", text)
        for k, v in self.REPL.items():
            text = text.replace(k, v)
        text = re.sub(r"[♥☆♡©\\]", "", text)
        for k, v in {"@": " at ", "e.g.,": "for example, ", "i.e.,": "that is, "}.items():
            text = text.replace(k, v)
        for a, b in ((r" ,", ","), (r" \.", "."), (r" !", "!"), (r" \?", "?"), (r" ;", ";"), (r" :", ":"), (r" '", "'")):
            text = re.sub(a, b, text)
        while '""' in text:
            text = text.replace('""', '"')
        while "''" in text:
            text = text.replace("''", "'")
        while "``" in text:
            text = text.replace("``", "`")
        text = re.sub(r"\s+", " ", text).strip()
        if not re.search(r"[.!?;:,'\"')\]}…。」』】〉》›»]$", text):
            text += "."
        return f"<{lang}>" + text + f"</{lang}>"

    def ids(self, text, lang):
        t = self.preprocess(text, lang)
        ids = np.array([[self.indexer[v] for v in np.array([ord(c) for c in t], dtype=np.uint16)]], dtype=np.int64)
        mask = np.ones((1, 1, ids.shape[1]), dtype=np.float32)
        return ids, mask

    def infer(self, text, lang, style_ttl, style_dp, total_step, speed, noise_fn):
        ids, mask = self.ids(text, lang)
        dur, *_ = self.dp.run(None, {"text_ids": ids, "style_dp": style_dp, "text_mask": mask})
        dur = dur / speed
        emb, *_ = self.te.run(None, {"text_ids": ids, "style_ttl": style_ttl, "text_mask": mask})
        sr, base = self.cfg["ae"]["sample_rate"], self.cfg["ae"]["base_chunk_size"]
        ccf, ldim = self.cfg["ttl"]["chunk_compress_factor"], self.cfg["ttl"]["latent_dim"]
        wav_len_max = dur.max() * sr
        wav_lengths = (dur * sr).astype(np.int64)
        chunk = base * ccf
        latent_len = ((wav_len_max + chunk - 1) / chunk).astype(np.int32)
        xt = noise_fn(1, ldim * ccf, latent_len)
        lat_lengths = (wav_lengths + chunk - 1) // chunk
        lmask = (np.arange(0, lat_lengths.max()) < np.expand_dims(lat_lengths, 1)).astype(np.float32).reshape(-1, 1, lat_lengths.max())
        xt = xt * lmask
        total = np.array([total_step], dtype=np.float32)
        for step in range(total_step):
            xt, *_ = self.ve.run(None, {"noisy_latent": xt, "text_emb": emb, "style_ttl": style_ttl, "text_mask": mask,
                                        "latent_mask": lmask, "current_step": np.array([step], dtype=np.float32), "total_step": total})
        wav, *_ = self.voc.run(None, {"latent": xt})
        return wav, dur


def chunk_text(text, max_len=300):
    paragraphs = [p.strip() for p in re.split(r"\n\s*\n+", text.strip()) if p.strip()]
    chunks = []
    for paragraph in paragraphs:
        pattern = (r"(?<!Mr\.)(?<!Mrs\.)(?<!Ms\.)(?<!Dr\.)(?<!Prof\.)(?<!Sr\.)(?<!Jr\.)(?<!Ph\.D\.)(?<!etc\.)(?<!e\.g\.)(?<!i\.e\.)"
                   r"(?<!vs\.)(?<!Inc\.)(?<!Ltd\.)(?<!Co\.)(?<!Corp\.)(?<!St\.)(?<!Ave\.)(?<!Blvd\.)(?<!\b[A-Z]\.)(?<=[.!?])\s+")
        current = ""
        for sentence in re.split(pattern, paragraph):
            if len(current) + len(sentence) + 1 <= max_len:
                current += (" " if current else "") + sentence
            else:
                if current:
                    chunks.append(current.strip())
                current = sentence
        if current:
            chunks.append(current.strip())
    return chunks


ref = Ref(out)
ttl = np.array(style["style_ttl"]["data"], dtype=np.float32).reshape(1, 4, 5)
dp = np.array(style["style_dp"]["data"], dtype=np.float32).reshape(1, 2, 3)
cases = []
texts = [
    "Olá! Tudo bem com você?",
    "São três horas e trinta minutos — hora do café…",
    "A reunião é amanhã às 9h, na sala 2 [ver agenda] / ou online",
]
for i, text in enumerate(texts):
    noises = []

    def noise_fn(*shape):
        z = np.random.default_rng(100 + i).standard_normal(shape).astype(np.float32)
        noises.append(z)
        return z

    wav, dur = ref.infer(text, "pt", ttl, dp, 5, 1.05, noise_fn)
    ids, _ = ref.ids(text, "pt")
    noises[0].astype("<f4").tofile(os.path.join(out, f"noise{i}.bin"))
    wav[0].astype("<f4").tofile(os.path.join(out, f"wav{i}.bin"))
    cases.append({
        "text": text,
        "preprocessed": ref.preprocess(text, "pt"),
        "ids": ids[0].tolist(),
        "duration": float(dur[0]),
        "noise_shape": list(noises[0].shape),
        "samples": int(wav.shape[1]),
    })

long_text = ("O Sr. Silva chegou cedo. Ele trouxe os papéis! Será que dá tempo? " * 6 +
             "\n\nNovo parágrafo aqui. E mais uma frase curta.")
json.dump({
    "cases": cases,
    "chunks": {"text": long_text, "max_len": 120, "expected": chunk_text(long_text, max_len=120)},
}, open(os.path.join(out, "cases.json"), "w"), ensure_ascii=False, indent=1)
print("ok", [c["samples"] for c in cases])
