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

FROM eclipse-temurin:25-jre-resolute

# Ubuntu 26.04 LTS supplies current ffmpeg/curl packages. ffmpeg must support
# -readrate and -readrate_initial_burst (6.1+) for bounded provider prefetch.
RUN apt-get update && apt-get upgrade -y && \
    apt-get install -y --no-install-recommends ffmpeg curl && \
    rm -rf /var/lib/apt/lists/*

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
