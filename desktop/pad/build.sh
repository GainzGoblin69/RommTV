#!/bin/sh
# Builds the Steam Controller files (see xinput.c) into the app's resources. Needs MinGW's gcc, or CC set.
set -e
cd "$(dirname "$0")"
V=3.4.22
SUM=ae41d22d9ce52214e9d691415caaa1205d9e3eedd0a903a87b0202dba73975c0
OUT=../src/main/resources/pad
mkdir -p sdl "$OUT"
[ -f sdl/sdl.tgz ] || curl -fsSL --retry 3 -o sdl/sdl.tgz "https://github.com/libsdl-org/SDL/releases/download/release-$V/SDL3-devel-$V-mingw.tar.gz"
echo "$SUM  sdl/sdl.tgz" | sha256sum -c -
tar xzf sdl/sdl.tgz -C sdl
SDL=sdl/SDL3-$V/x86_64-w64-mingw32
CC=${CC:-gcc}
$CC -O2 -Wall -shared -o "$OUT/xinput1_4.dll" xinput.c xinput.def -I$SDL/include $SDL/lib/libSDL3.dll.a $LIBS
$CC -O2 -Wall -shared -o "$OUT/dinput8.dll" dinput.c $LIBS
cp $SDL/bin/SDL3.dll "$OUT/"
cp sdl/SDL3-$V/LICENSE.txt "$OUT/SDL3-license.txt"
ls -la "$OUT"
