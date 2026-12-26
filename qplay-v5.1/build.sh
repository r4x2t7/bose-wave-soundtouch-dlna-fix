#!/bin/sh
set -eu
cd "$(dirname "$0")/bridge"
go vet ./...
go test -race -count=3 ./...
CGO_ENABLED=0 GOOS=linux GOARCH=arm GOARM=7 go build -buildvcs=false -trimpath -ldflags='-s -w' -o ../wave-bridge .
gzip -n -9 -c ../wave-bridge > ../wave-bridge.gz
shasum -a 256 ../wave-bridge ../wave-bridge.gz
