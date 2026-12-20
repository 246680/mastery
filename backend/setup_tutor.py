"""Provision the P10 Windows x64 local provider. Run separately from the API."""

import hashlib
import io
import zipfile
from pathlib import Path

import httpx
from tutor_provider import REV

ROOT = Path(__file__).resolve().parent / ".deps"
MODEL_SHA = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e"
MODEL_URL = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/91cad51170dc346986eccefdc2dd33a9da36ead9/qwen2.5-1.5b-instruct-q4_k_m.gguf"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def install(extension_only=False):
    ROOT.mkdir(exist_ok=True)
    with httpx.Client(follow_redirects=True, timeout=180) as client:
        upstream = ROOT / ("DeepTutor-" + REV)
        if not (upstream / "deeptutor/reading/quiz.py").exists():
            archive = client.get(
                "https://codeload.github.com/HKUDS/DeepTutor/zip/" + REV
            ).raise_for_status()
            with zipfile.ZipFile(io.BytesIO(archive.content)) as z:
                for name in z.namelist():
                    if name.split("/")[1] in (
                        "deeptutor",
                        "config",
                        "LICENSE",
                        "pyproject.toml",
                    ):
                        z.extract(name, ROOT)
        if extension_only:
            return
        server = ROOT / "llama/llama-server.exe"
        if not server.exists():
            archive = client.get(
                "https://github.com/ggml-org/llama.cpp/releases/download/b6500/llama-b6500-bin-win-cpu-x64.zip"
            ).raise_for_status()
            with zipfile.ZipFile(io.BytesIO(archive.content)) as z:
                z.extractall(server.parent)
        if (
            digest(server)
            != "62e6a5fec588ff3ea6d26a507db4373e56c850db19b39239bd30f5e7d87751cd"
        ):
            raise ValueError("llama-server checksum mismatch")
        model = ROOT / "model.gguf"
        if not model.exists() or digest(model) != MODEL_SHA:
            temp = ROOT / "download.gguf.part"
            with client.stream("GET", MODEL_URL) as response, temp.open("wb") as f:
                response.raise_for_status()
                for chunk in response.iter_bytes():
                    f.write(chunk)
            if digest(temp) != MODEL_SHA:
                raise ValueError("GGUF checksum mismatch")
            temp.replace(model)
    print("DeepTutor", REV, "llama.cpp b6500 and Qwen2.5 ready")


if __name__ == "__main__":
    install()
