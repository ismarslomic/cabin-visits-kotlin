# syntax=docker/dockerfile:1
# Multi-arch Dockerfile that builds the GraalVM native image per-target platform

# --- Builder stage: build native image with GraalVM ---
FROM ghcr.io/graalvm/native-image-community:25i6-25.0.5.1-ol10 AS builder

WORKDIR /workspace

# Leverage Docker layer caching for dependencies
COPY gradle gradle
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
# Install xargs (provided by findutils) required by Gradle wrapper
RUN microdnf install -y findutils && microdnf clean all
RUN chmod +x gradlew && ./gradlew --no-daemon --version

# Copy sources
COPY src src
COPY META-INF META-INF
COPY README.md README.md

# Build the native image (glibc-based to avoid musl toolchain issues)
# You can tweak nativeBuildArgs via the Gradle property if needed
RUN ./gradlew nativeCompile --no-daemon

# --- Runtime stage: minimal distroless with glibc ---
FROM gcr.io/distroless/cc-debian13:nonroot@sha256:46bae1955087b0be4992274c775bbc94896c664fad4a45c0ab0cbbb6d4cf47ea

WORKDIR /
# Copy the native binary
COPY --from=builder /workspace/build/native/nativeCompile/graalvm-server /graalvm-server
# Provide zlib (libz) required by the binary at runtime. Distroless images don't include it.
# Copy both the symlink and the actual file from the builder image and place them under a standard search path.
COPY --from=builder /usr/lib64/libz.so.1* /lib/

EXPOSE 8079
USER nonroot
ENTRYPOINT ["/graalvm-server"]
