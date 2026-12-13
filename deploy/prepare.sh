#!/bin/sh
# Assembles deploy/build/, the Docker build context: backend from this checkout, frontend from
# origin/integration (override with FRONTEND_REF). Git-ignored files such as .env are never copied.
set -eu
cd "$(dirname "$0")/.."
out=deploy/build
# Keep .vercel/ (the project link) between runs
rm -rf "$out/backend" "$out/lava-mock" "$out/mock-data" "$out/frontend"
mkdir -p "$out"
git ls-files -co --exclude-standard -- backend/pom.xml backend/src lava-mock/src \
    mock-data/bilt_identity.sql mock-data/lava_fans.json | while IFS= read -r file; do
    mkdir -p "$out/$(dirname "$file")"
    cp "$file" "$out/$file"
done
git archive "${FRONTEND_REF:-origin/integration}" frontend | tar -x -C "$out"
cp deploy/Dockerfile.vercel "$out/"
echo "Build context ready in $out"
