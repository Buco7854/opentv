# OpenTV web server: same domain layer as the Android app (:core + :data),
# plus REST API, stream proxy and the web client.
#
# Authentication is built in. Password authentication requires a persistent
# OPENTV_AUTH_ENCRYPTION_KEY at runtime; internet-facing deployments also
# require an HTTPS OPENTV_PUBLIC_URL or a correctly configured TLS proxy.

# Keep the Node 26 LTS build image aligned with .node-version.
FROM node:26.15.1-trixie-slim AS webapp
RUN apt-get update && apt-get upgrade -y && \
    rm -rf /var/lib/apt/lists/*

WORKDIR /webapp
COPY server/webapp/package.json server/webapp/package-lock.json ./
RUN npm ci
COPY server/webapp/ ./
RUN WEBAPP_OUT=/webapp/dist npm run build

# Use the Temurin 25.0.5.1 images published before the December 24 Adoptium incident.
FROM eclipse-temurin:25-jdk-resolute@sha256:0b7981c0306dc94e3ecb33daa687a2c0f6f9b8f47b099c0b5f808e2cd84ebbd2 AS build
# Require the Ubuntu security updates from USN-9884-1, USN-9886-1, USN-9923-1 and USN-9925-1.
RUN apt-get update && apt-get upgrade -y && \
    apt-get install -y --no-install-recommends curl unzip && \
    dpkg --compare-versions "$(dpkg-query -W -f='${Version}' perl-base)" ge 5.40.1-7ubuntu0.7 && \
    dpkg --compare-versions "$(dpkg-query -W -f='${Version}' curl)" ge 8.18.0-1ubuntu2.9 && \
    dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libc6)" ge 2.43-2ubuntu2.9 && \
    dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libexpat1)" ge 2.7.4-1ubuntu0.6 && \
    rm -rf /var/lib/apt/lists/*

# The Android Gradle plugin needs an SDK just to configure the :app/:core/:data
# modules, even though only the JVM server is compiled here.
ENV ANDROID_HOME=/opt/android-sdk
RUN mkdir -p $ANDROID_HOME/cmdline-tools && \
    curl -sSLo /tmp/tools.zip https://dl.google.com/android/repository/commandlinetools-linux-15859902_latest.zip && \
    unzip -q /tmp/tools.zip -d $ANDROID_HOME/cmdline-tools && \
    mv $ANDROID_HOME/cmdline-tools/cmdline-tools $ANDROID_HOME/cmdline-tools/latest && \
    yes | $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --licenses > /dev/null && \
    $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "platforms;android-37.0" > /dev/null && \
    rm /tmp/tools.zip

WORKDIR /src

COPY settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle gradle
COPY gradlew ./
COPY core/build.gradle.kts core/
COPY data/build.gradle.kts data/
COPY server-data/build.gradle.kts server-data/
COPY server/build.gradle.kts server/
COPY app/build.gradle.kts app/
RUN ./gradlew --no-daemon -PwebappPrebuilt :server:dependencies --configuration runtimeClasspath > /dev/null || true

COPY . .
COPY --from=webapp /webapp/dist server/src/main/resources/web
RUN ./gradlew --no-daemon -PwebappPrebuilt :server:installDist

FROM eclipse-temurin:25-jre-resolute@sha256:1e7c7628a7039379d9c207e91f9532e13cfae43482c2f5c82b6efc901a0d853f AS runtime-base
RUN apt-get update && apt-get upgrade -y && \
    apt-get install -y --no-install-recommends curl && \
    dpkg --compare-versions "$(dpkg-query -W -f='${Version}' perl-base)" ge 5.40.1-7ubuntu0.7 && \
    dpkg --compare-versions "$(dpkg-query -W -f='${Version}' curl)" ge 8.18.0-1ubuntu2.9 && \
    dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libc6)" ge 2.43-2ubuntu2.9 && \
    dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libexpat1)" ge 2.7.4-1ubuntu0.6 && \
    rm -rf /var/lib/apt/lists/*

FROM runtime-base AS ffmpeg
ARG TARGETARCH
RUN apt-get update && \
    apt-get install -y --no-install-recommends xz-utils && \
    rm -rf /var/lib/apt/lists/*

# Ubuntu's FFmpeg fixes require ESM Apps. Use the checksum-pinned Linux GPL
# builds linked by ffmpeg.org to retain libx264 and hardware encoder support.
# This snapshot includes the fixes for CVE-2026-156392 through CVE-2026-156418
# as well as the DNxHD frame-size and fragmented MP4 timestamp overflow fixes.
RUN set -eu; \
    case "$TARGETARCH" in \
      amd64) build_arch=linux64; checksum=ff049ec81f3e142ef51dd0f7d3ee7d5ea1a98be3661f25cf4980dc0735963e2d ;; \
      arm64) build_arch=linuxarm64; checksum=1e88c4078f700d59980dbcaa648c54890d8d88a58fd0c1c36d3b39b4ea58e9d2 ;; \
      *) echo "Unsupported FFmpeg architecture: $TARGETARCH" >&2; exit 1 ;; \
    esac; \
    archive="ffmpeg-N-131092-gd54a7f7220-${build_arch}-gpl"; \
    curl -fsSL --retry 3 "https://github.com/FFmpeg-Builds/FFmpeg-Builds/releases/download/autobuild-2026-12-29-12-42/${archive}.tar.xz" -o /tmp/ffmpeg.tar.xz; \
    echo "$checksum  /tmp/ffmpeg.tar.xz" | sha256sum -c -; \
    mkdir /ffmpeg; \
    tar -xJf /tmp/ffmpeg.tar.xz -C /ffmpeg --strip-components=2 \
      "$archive/bin/ffmpeg" "$archive/bin/ffprobe"; \
    tar -xJOf /tmp/ffmpeg.tar.xz "$archive/LICENSE.txt" > /ffmpeg-LICENSE.txt; \
    rm /tmp/ffmpeg.tar.xz

FROM runtime-base
COPY --from=ffmpeg /ffmpeg/ /usr/local/bin/
COPY --from=ffmpeg /ffmpeg-LICENSE.txt /usr/local/share/doc/ffmpeg/LICENSE.txt
RUN ffmpeg -version && ffprobe -version

RUN useradd --system --uid 10001 --create-home opentv && \
    mkdir /data && chown opentv /data

COPY --from=build /src/server/build/install/server /opt/opentv

USER opentv
ENV OPENTV_DATA=/data \
    PORT=8080
VOLUME /data
EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=40s --retries=3 \
    CMD curl -fsS http://127.0.0.1:${PORT}/health/ready || exit 1

ENTRYPOINT ["/opt/opentv/bin/server"]
