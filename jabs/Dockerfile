FROM maven:3-eclipse-temurin-25

ARG user=appuser
ARG group=appuser
ARG uid=225893
ARG gid=513

RUN groupadd -g ${gid} ${group} && useradd -u ${uid} -g ${gid} ${user}

WORKDIR /app

COPY pom.xml ./
RUN mvn -B dependency:go-offline
