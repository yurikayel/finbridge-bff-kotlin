FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /workspace
COPY gradlew gradlew.bat settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
COPY contracts-proto contracts-proto
COPY core-banking-grpc core-banking-grpc
COPY bff-service/build.gradle.kts bff-service/build.gradle.kts
RUN chmod +x gradlew && ./gradlew :core-banking-grpc:installDist --no-daemon

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S finbridge && adduser -S finbridge -G finbridge
WORKDIR /app
COPY --from=build /workspace/core-banking-grpc/build/install/core-banking-grpc ./
USER finbridge
EXPOSE 9090
ENTRYPOINT ["/app/bin/core-banking-grpc"]
