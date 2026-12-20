"""Install the pinned local multilingual E5 encoder. No student data is transmitted."""

import hashlib
from pathlib import Path

import httpx

REV = "761b726dd34fb83930e26aab4e9ac3899aa1fa78"
ROOT = Path(__file__).parent / ".deps" / REV
HASHES = {
    "tokenizer.json": "0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39",
    "model_quantized.onnx": "f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193",
}


def valid(path):
    with path.open("rb") as f:
        return (
            hashlib.file_digest(f, "sha256").hexdigest()
            == HASHES[path.name.removesuffix(".part")]
        )


if __name__ == "__main__":
    ROOT.mkdir(exist_ok=True, parents=True)
    for name in ["tokenizer.json", "onnx/model_quantized.onnx"]:
        target = ROOT / Path(name).name
        if target.exists() and valid(target):
            print(name, "verified")
            continue
        temp = target.with_name(target.name + ".part")
        with httpx.stream(
            "GET",
            f"https://huggingface.co/Xenova/multilingual-e5-small/resolve/{REV}/{name}",
            follow_redirects=True,
            timeout=120,
        ) as response:
            if response.status_code != 200:
                raise RuntimeError(response.status_code)
            with temp.open("wb") as f:
                for chunk in response.iter_bytes():
                    f.write(chunk)
        if not valid(temp):
            raise RuntimeError("模型文件校验失败")
        temp.replace(target)
