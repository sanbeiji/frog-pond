# FrogPond: Dockerized Android NDK Cross-Compilation Pipeline for GNU LilyPond 2.24+ (Cairo Backend)
# Adapts termux-packages recipes to build LilyPond 2.24.4 with -dbackend=cairo (eliminating Ghostscript)
# for arm64-v8a (aarch64-linux-android) and x86_64 (x86_64-linux-android), targeting minSdk = 30.

FROM ubuntu:24.04

ENV DEBIAN_FRONTEND=noninteractive
ENV ANDROID_NDK_VERSION=r27c
ENV LILYPOND_VERSION=2.24.4

RUN apt-get update && apt-get install -y \
    build-essential \
    clang \
    cmake \
    curl \
    flex \
    bison \
    gettext \
    git \
    gperf \
    libtool-bin \
    meson \
    ninja-build \
    pkg-config \
    python3 \
    texinfo \
    unzip \
    xz-utils \
    zstd \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /workspace
COPY scripts/build-lilypond-ndk.sh /workspace/build-lilypond-ndk.sh
RUN chmod +x /workspace/build-lilypond-ndk.sh

ENTRYPOINT ["/workspace/build-lilypond-ndk.sh"]
