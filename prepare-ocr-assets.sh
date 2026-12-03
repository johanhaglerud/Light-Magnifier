#!/usr/bin/env bash
set -euo pipefail

project="$(cd -- "$(dirname -- "$0")" && pwd)"
assets=$1
models="${LIGHT_OCR_MODEL_DIR:-$project/.build/ocr-models}"
mkdir -p -- "$assets" "$models"

prepare() {
    local name=$1 checksum=$2 url=$3 file
    file="$models/$name"
    if ! printf '%s  %s\n' "$checksum" "$file" | sha256sum --check --status; then
        local download
        download="$(mktemp "$models/$name.XXXXXX")"
        if ! curl --fail --silent --show-error --location --retry 2 -o "$download" "$url" ||
            ! printf '%s  %s\n' "$checksum" "$download" | sha256sum --check --status; then
            rm -f -- "$download"
            printf 'Could not verify OCR model %s\n' "$name" >&2
            return 1
        fi
        mv -- "$download" "$file"
    fi
    split --bytes=8M --numeric-suffixes=0 --suffix-length=2 -- "$file" "$assets/$name.part"
    local parts=("$assets/$name.part"[0-9][0-9])
    printf '%s\n' "${parts[@]##*/}" > "$assets/$name.parts"
}

prepare layout 800db25f046af9395f7acde36c51a93fe2fce8019cfbb1bacb5a663d83a4c233 \
    https://huggingface.co/omnidoc/PP-DocLayoutV4/resolve/daf41c7860f2318ffe123ca15a896663bfe7148c/PP-DocLayoutV4.onnx
prepare det d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e \
    https://huggingface.co/PaddlePaddle/PP-OCRv6_small_det_onnx/resolve/28fe5895c24fd108c19eb3e8479f4ab385fbfc62/inference.onnx
prepare rec 5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634 \
    https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx/resolve/b8f84f0b80c529de40b4fbb3544b84fa7233a513/inference.onnx
