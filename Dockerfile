FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY CourseCraft_endpoints/pom.xml .
COPY CourseCraft_endpoints/src ./src
RUN mvn -q -DskipTests package

FROM tomcat:10.1-jdk17-temurin
RUN rm -rf /usr/local/tomcat/webapps/*
COPY --from=build /app/target/CourseCraft.war /usr/local/tomcat/webapps/ROOT.war
ENV JAVA_OPTS="-Xmx256m"