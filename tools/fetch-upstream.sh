#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
revision=cfb42062b61ce769b85d0ea459e4aaa5dfcd8036
if [ ! -d upstream/.git ]; then
  git clone --depth 1 https://github.com/cloudpilot-emu/cloudpilot-emu.git upstream
fi
if [ -n "$(git -C upstream status --porcelain --untracked-files=no)" ] && git -C upstream rev-parse --verify HEAD >/dev/null 2>&1; then
  echo 'Upstream has tracked modifications; refusing to overwrite them.' >&2; exit 1
fi
git -C upstream fetch --depth 1 origin "$revision"
git -C upstream checkout --detach "$revision"
test "$(git -C upstream rev-parse HEAD)" = "$revision"
