FROM eclipse-temurin:17-jdk-jammy AS build
WORKDIR /workspace

COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw dependency:go-offline -B

COPY src src
RUN if [ ! -f src/main/resources/keystore.p12 ]; then \
      keytool -genkeypair -alias exam-dev -keyalg RSA -keysize 2048 \
        -storetype PKCS12 -keystore src/main/resources/keystore.p12 \
        -validity 3650 -storepass examdevpass \
        -dname "CN=localhost,OU=ExamSystem,O=DoAn,L=Hanoi,C=VN"; \
    fi \
    && ./mvnw package -DskipTests -B

FROM eclipse-temurin:17-jre-jammy
WORKDIR /app

RUN useradd --system --create-home examapp \
    && mkdir -p /data/faces \
    && chown -R examapp:examapp /app /data/faces

COPY --from=build /workspace/target/*.jar /app/app.jar
USER examapp

EXPOSE 8080 8443
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
