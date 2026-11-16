# FrogPond: Dockerized Android NDK Cross-Compilation Pipeline for GNU LilyPond 2.24.4 (Cairo Backend)
# Executes the modular scripts under scripts/lilypond-android/ on an x86_64 Linux host
# for arm64-v8a (aarch64-linux-android30) and x86_64 (x86_64-linux-android30).

FROM --platform=linux/amd64 ubuntu:24.04

ENV DEBIAN_FRONTEND=noninteractive
ENV ANDROID_NDK_VERSION=r27c
ENV ANDROID_API=30
ENV LILYPOND_VERSION=2.24.4
ENV GUILE_VERSION=3.0.11

RUN apt-get update && apt-get install -y \
    autoconf \
    automake \
    autopoint \
    bison \
    build-essential \
    clang \
    cmake \
    curl \
    flex \
    gettext \
    git \
    gperf \
    libffi-dev \
    libgc-dev \
    libglib2.0-dev-bin \
    libgmp-dev \
    libltdl-dev \
    libtool-bin \
    libunistring-dev \
    meson \
    ninja-build \
    pkg-config \
    python3 \
    python3-packaging \
    texinfo \
    unzip \
    xz-utils \
    zstd \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /workspace
COPY scripts/lilypond-android/ /workspace/scripts/lilypond-android/
RUN chmod +x /workspace/scripts/lilypond-android/*.sh

ENTRYPOINT ["/workspace/scripts/lilypond-android/build-all.sh"]
CMD ["smoke"]
