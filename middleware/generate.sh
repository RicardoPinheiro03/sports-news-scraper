#!/bin/sh
# Writes the Go code of contracts/normalizer again. Needs Go and Python. The versions are fixed.
set -eu
cd "$(dirname "$0")"
tools=$(mktemp -d)
trap 'rm -rf "$tools"' EXIT
python3 -m venv "$tools/venv"
"$tools/venv/bin/pip" install -q grpcio-tools==1.86.1
GOBIN="$tools" go install google.golang.org/protobuf/cmd/protoc-gen-go@v1.36.12
GOBIN="$tools" go install google.golang.org/grpc/cmd/protoc-gen-go-grpc@v1.6.2
PATH="$tools:$PATH" "$tools/venv/bin/python" -m grpc_tools.protoc -I ../contracts/normalizer/v1 \
  --go_out=internal/normalizerpb --go_opt=paths=source_relative \
  --go-grpc_out=internal/normalizerpb --go-grpc_opt=paths=source_relative \
  normalizer.proto
