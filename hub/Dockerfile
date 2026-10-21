# MyMusic Hub — home sync for the MyMusic apps. Data lives in /data (map it to a folder on your NAS).
FROM eclipse-temurin:21-jre
WORKDIR /opt/mymusic-hub
COPY build/install/hub/ ./
ENV MYMUSIC_DATA=/data MYMUSIC_MUSIC=/music MYMUSIC_PORT=8723
VOLUME /data /music
EXPOSE 8723
ENTRYPOINT ["./bin/hub"]
