FROM maven:3.9.11-eclipse-temurin-21@sha256:6fdc855a6ed81d288ca7ca37ac6ff5e9308b612485c0801d70b25a858c83d237 AS build
WORKDIR /src
COPY pom.xml .
COPY backend backend
COPY simulators simulators
ARG MODULE=backend/wallet-app
RUN mvn -B -ntp -pl ${MODULE} -am package -DskipTests && cp ${MODULE}/target/*-1.0.0.jar /app.jar
FROM eclipse-temurin:21-jre@sha256:d77e090ae1f6970c047b443c6f0a6c1358b0426d44432bb5a7753408cd43de0d
WORKDIR /app
COPY --from=build /app.jar app.jar
ENTRYPOINT ["java","-XX:MaxRAMPercentage=70","-jar","app.jar"]
