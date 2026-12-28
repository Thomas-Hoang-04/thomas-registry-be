# syntax=docker/dockerfile:1
ARG BUILDPLATFORM
# The jar is platform-neutral, so the build stage runs natively on the workstation.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN ./gradlew --no-daemon buildFatJar

# jlink copies the JVM of the platform it runs on, so this stage runs as arm64
FROM eclipse-temurin:21-jdk-alpine AS jre
RUN jlink --add-modules java.base,java.management,java.naming,java.sql,java.logging,jdk.crypto.ec,jdk.jfr,jdk.unsupported \
    --strip-java-debug-attributes --no-man-pages --no-header-files --output /jre

FROM alpine:3.22 AS run
RUN apk upgrade --no-cache
COPY --from=aquasec/trivy:0.77.0 /usr/local/bin/trivy /usr/local/bin/trivy
COPY --from=jre /jre /opt/java
RUN adduser -D -H -u 10001 -s /sbin/nologin hub \
 && install -d -o 10001 -g 10001 /native
COPY --from=build /src/build/libs/*-all.jar /app/hub-api.jar
COPY trivy.yaml /app/
USER 10001
# /tmp is noexec, so sqlite-jdbc and Jansi unpack their native libraries into /native (a tmpfs with exec in compose)
ENV JAVA_TOOL_OPTIONS="-Xmx256m -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError -Dorg.sqlite.tmpdir=/native -Djansi.tmpdir=/native"
EXPOSE 8080 8081
ENTRYPOINT ["/opt/java/bin/java", "-jar", "/app/hub-api.jar"]
