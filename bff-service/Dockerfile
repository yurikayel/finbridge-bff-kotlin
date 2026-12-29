FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /workspace
COPY gradlew gradlew.bat settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
COPY contracts-proto contracts-proto
COPY core-banking-grpc/build.gradle.kts core-banking-grpc/build.gradle.kts
COPY bff-service bff-service
RUN chmod +x gradlew && ./gradlew :bff-service:bootJar --no-daemon

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S finbridge && adduser -S finbridge -G finbridge
WORKDIR /app
COPY --from=build /workspace/bff-service/build/libs/*.jar app.jar
USER finbridge
EXPOSE 8080
ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
