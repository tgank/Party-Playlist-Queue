FROM --platform=$BUILDPLATFORM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml ./
COPY src ./src
RUN mvn --batch-mode --no-transfer-progress verify

FROM tomcat:10.1.62-jre17-temurin
COPY --from=build /build/target/PartyPlaylistQueue.war /usr/local/tomcat/webapps/
COPY --from=build /root/.m2/repository/com/mysql/mysql-connector-j/8.4.0/mysql-connector-j-8.4.0.jar /usr/local/tomcat/lib/
COPY deploy/server.xml /usr/local/tomcat/conf/server.xml
COPY deploy/PartyPlaylistQueue.xml /usr/local/tomcat/conf/Catalina/localhost/PartyPlaylistQueue.xml
COPY deploy/start.sh /usr/local/bin/upnext-start
RUN chown -R 10001:0 /usr/local/tomcat
USER 10001:0
EXPOSE 8080
ENTRYPOINT ["/bin/sh", "/usr/local/bin/upnext-start"]
