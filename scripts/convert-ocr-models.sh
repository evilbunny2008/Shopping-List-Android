#!/usr/bin/env bash
# Remakes the models in app/src/main/assets/ocr from PaddleOCR's own, in the compact format our
# ONNX Runtime build reads, and lists the operators they use for that build to include. Only
# needed to change models. Needs Python 3.10 or later and an internet connection.
set -euo pipefail

here="$(cd "$(dirname "$0")/.." && pwd)"
assets="$here/app/src/main/assets/ocr"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# Exact revisions by checksum, so what's shipped can be traced to what PaddlePaddle published.
fetch() { # <repo> <file> <sha256> <to>
  curl -sfL -o "$work/$4" "https://huggingface.co/PaddlePaddle/$1/resolve/main/$2"
  echo "$3  $work/$4" | sha256sum --check --quiet
}
mkdir "$work/models"
fetch PP-OCRv6_tiny_det_onnx inference.onnx 193bab7a04fca699a6c82e6abb5b81bdb28177f0abd4062552b04908dafb19f8 models/det.onnx
fetch PP-OCRv6_small_rec_onnx inference.onnx 5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634 models/rec.onnx
fetch PP-OCRv6_small_rec_onnx inference.yml ab078671bb49f06228eadccd34f1bb501e157f7a047095ffb943ba81512c77d1 rec.yml

# 1.23.2 is the converter only, not what the app runs: Microsoft's later builds have telemetry.
python3 -m venv "$work/venv"
"$work/venv/bin/pip" install --quiet onnxruntime==1.23.2 onnx==1.24.0 flatbuffers==26.12.11 pyyaml
"$work/venv/bin/python" -m onnxruntime.tools.convert_onnx_models_to_ort "$work/models" \
  --optimization_style Fixed --enable_type_reduction

mkdir -p "$assets"
cp "$work/models/det.ort" "$work/models/rec.ort" "$assets/"
"$work/venv/bin/python" - "$work/rec.yml" "$assets/characters.txt" <<'PY'
import sys, yaml
with open(sys.argv[1], encoding="utf-8") as f:
    characters = yaml.safe_load(f)["PostProcess"]["character_dict"]
with open(sys.argv[2], "w", encoding="utf-8") as f:
    f.write("\n".join(str(c) for c in characters) + "\n")
PY
{
  echo "# The only operators (and data types) the models in app/src/main/assets/ocr use, so the native"
  echo "# build leaves every other one out. Regenerate it whenever a model changes: scripts/convert-ocr-models.sh"
  grep -v '^#' "$work/models/required_operators_and_types.config"
} > "$here/onnxruntime/required_operators.config"
echo "updated $assets and onnxruntime/required_operators.config"
