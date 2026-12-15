# OpenTV web server: same domain layer as the Android app (:core + :data),
# plus REST API, stream proxy and the web client.
#
# Authentication is built in. Password authentication requires a persistent
# OPENTV_AUTH_ENCRYPTION_KEY at runtime; internet-facing deployments also
# require an HTTPS OPENTV_PUBLIC_URL or a correctly configured TLS proxy.

# Stay on the Node 26 LTS line while pulling its current patch on each rebuild.
FROM node:26-trixie-slim AS webapp
RUN apt-get update && apt-get upgrade -y && \
    rm -rf /var/lib/apt/lists/*

WORKDIR /webapp
COPY server/webapp/package.json server/webapp/package-lock.json ./
RUN npm ci
COPY server/webapp/ ./
RUN WEBAPP_OUT=/webapp/dist npm run build

# The wrapper pins Gradle independently of the maintained Java 25 LTS image.
FROM eclipse-temurin:25-jdk-resolute AS build
RUN apt-get update && apt-get upgrade -y && \
    apt-get install -y --no-install-recommends curl unzip && \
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

FROM eclipse-temurin:25-jre-resolute AS runtime-base
RUN apt-get update && apt-get upgrade -y && \
    apt-get install -y --no-install-recommends curl && \
    rm -rf /var/lib/apt/lists/*

FROM runtime-base AS ffmpeg
ARG TARGETARCH
RUN apt-get update && \
    apt-get install -y --no-install-recommends xz-utils && \
    rm -rf /var/lib/apt/lists/*

# Ubuntu's FFmpeg fixes require ESM Apps. Use the checksum-pinned Linux GPL
# builds linked by ffmpeg.org to retain libx264 and hardware encoder support.
RUN set -eu; \
    case "$TARGETARCH" in \
      amd64) build_arch=linux64; checksum=741f52d90de563cca958c24441489720710e0fb7fbcab6e385efec7e3bdaf883 ;; \
      arm64) build_arch=linuxarm64; checksum=c6eca94d5d85a61b7d208eb8b18032e3b5bde1f8886611041153d77c101c5d47 ;; \
      *) echo "Unsupported FFmpeg architecture: $TARGETARCH" >&2; exit 1 ;; \
    esac; \
    archive="ffmpeg-n8.1.4-24-ge1b5b997de-${build_arch}-gpl-8.1"; \
    curl -fsSL --retry 3 "https://github.com/FFmpeg-Builds/FFmpeg-Builds/releases/download/autobuild-2026-12-15-12-47/${archive}.tar.xz" -o /tmp/ffmpeg.tar.xz; \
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
