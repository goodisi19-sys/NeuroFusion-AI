#!/usr/bin/env bash
set -euo pipefail
export GENIEX_COMMIT=071f609995470bdb0e0769ab964754adfaab7e47
export LLAMA_COMMIT=19cce6919992fdffd92e0ac152caaf1e2b8f254e
src="$PWD/geniex-source"
git init "$src"
git -C "$src" remote add origin https://github.com/qualcomm/GenieX.git
git -C "$src" fetch --depth 1 origin "$GENIEX_COMMIT"
git -C "$src" checkout --detach FETCH_HEAD
test "$(git -C "$src" rev-parse HEAD)" = "$GENIEX_COMMIT"
git -C "$src" submodule update --init --depth 1 third-party/llama.cpp
test "$(git -C "$src/third-party/llama.cpp" rev-parse HEAD)" = "$LLAMA_COMMIT"
python3 scripts/patch-opencl-proof.py "$src/third-party/llama.cpp"
# No QAIRT source submodule, no Hexagon build, no vendor binaries distributed.
docker run --rm --platform linux/amd64 -v "$src:/workspace" -w /workspace \
  -e HOST_UID="$(id -u)" -e HOST_GID="$(id -g)" \
  docker.io/qualcomm/geniex-toolchain-android:v0.2.0@sha256:15ee49683b054763f0173eed3b5e7bae9bfb0f90ccb4609d5a8a0b05d77259fc \
  bash -eux -c '
    git config --global --add safe.directory "*"
    cmake -S sdk --preset arm64-android-snapdragon-release \
      -DGENIEX_VERSION=v0.10.0 -DGENIEX_PLUGIN_QAIRT=OFF \
      -DGGML_HEXAGON=OFF -DGGML_OPENCL=ON -DGENIEX_BENCHMARK=OFF
    cmake --build sdk/build-arm64-android-snapdragon-release -j 2
    cmake --install sdk/build-arm64-android-snapdragon-release --prefix sdk/pkg-geniex
    chown -R "$HOST_UID:$HOST_GID" sdk third-party
  '
(cd "$src/bindings/android" && ./gradlew --no-daemon assembleRelease)
mkdir -p app/libs
cp "$src/bindings/android/app/build/outputs/aar/app-release.aar" app/libs/geniex-android-opencl-v0.10.0.aar
sha256sum app/libs/geniex-android-opencl-v0.10.0.aar > app/libs/opencl-SHA256SUMS
