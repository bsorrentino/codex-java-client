#!/bin/sh
# Package the MCP server and its JavaScript dependencies for Node.js 22+.
# The native Codex CLI is supplied separately at runtime; run builds serially.
set -eu

# Resolve paths from this script so direct invocation works from any directory.
cd "$(dirname "$0")"

# Remove the previous multi-file distribution before emitting the single entry point.
rm -rf dist-bundle
# The banner supplies require for bundled CommonJS dependencies inside the ESM output.
./node_modules/.bin/esbuild src/index.ts \
  --bundle \
  --platform=node \
  --format=esm \
  --target=node22 \
  --outfile=dist-bundle/index.js \
  --banner:js='import { createRequire as bundleCreateRequire } from "node:module"; const require = bundleCreateRequire(import.meta.url);'

mkdir -p dist-bundle/node_modules/@openai
cp -r node_modules/@openai dist-bundle/node_modules
