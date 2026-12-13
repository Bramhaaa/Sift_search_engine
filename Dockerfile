FROM maven:3.9-eclipse-temurin-21-alpine AS builder
WORKDIR /build
COPY pom.xml .
COPY sift-core/pom.xml sift-core/
COPY sift-node/pom.xml sift-node/
COPY sift-broker/pom.xml sift-broker/
COPY sift-benchmarks/pom.xml sift-benchmarks/
COPY sift-core/src sift-core/src
COPY sift-node/src sift-node/src
COPY sift-broker/src sift-broker/src
RUN mvn -q -B -pl sift-node,sift-broker -am package -DskipTests

FROM eclipse-temurin:21-jre-alpine
RUN apk add --no-cache curl
WORKDIR /app
COPY --from=builder /build/sift-node/target/sift-node-*.jar /app/sift-node.jar
COPY --from=builder /build/sift-broker/target/sift-broker-*.jar /app/sift-broker.jar

ENV SIFT_ROLE=node
ENV JAVA_OPTS="-Xmx384m -XX:+UseG1GC"

ENTRYPOINT ["sh", "-c", "if [ \"$SIFT_ROLE\" = \"broker\" ]; then exec java $JAVA_OPTS -jar /app/sift-broker.jar; else exec java $JAVA_OPTS -jar /app/sift-node.jar; fi"]
