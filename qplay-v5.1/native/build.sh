#!/bin/sh
set -eu
cd "$(dirname "$0")"
tools=${LLVM_BIN:-"$HOME/Library/Android/sdk/ndk/27.0.12077973/toolchains/llvm/prebuilt/darwin-x86_64/bin"}
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
"$tools/clang" --target=armv7-linux-gnueabi -c offset.S -o "$tmp/offset.o"
"$tools/ld.lld" -T offset.ld "$tmp/offset.o" -o "$tmp/offset.elf"
for section in seek select; do
 "$tools/llvm-objcopy" -j ".$section" -O binary "$tmp/offset.elf" "$section.bin"
done
"$tools/llvm-objdump" --triple=armv7-linux-gnueabi -d "$tmp/offset.elf"
