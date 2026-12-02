#!/usr/bin/env bash
set -euo pipefail

WORK_DIR="$(cd "$(dirname "$0")" && pwd)"
ST_DIR="$WORK_DIR/seatunnel"
ST_VERSION="2.3.13"
TARBALL="$WORK_DIR/apache-seatunnel-${ST_VERSION}-bin.tar.gz"

if [ ! -x "$ST_DIR/bin/seatunnel.sh" ]; then
  if [ ! -f "$TARBALL" ]; then
    echo "[INFO] Downloading apache-seatunnel-${ST_VERSION}-bin.tar.gz..."
    rm -f "${TARBALL}.part"
    for url in \
      "https://mirrors.aliyun.com/apache/seatunnel/${ST_VERSION}/apache-seatunnel-${ST_VERSION}-bin.tar.gz" \
      "https://mirrors.tuna.tsinghua.edu.cn/apache/seatunnel/${ST_VERSION}/apache-seatunnel-${ST_VERSION}-bin.tar.gz" \
      "https://dlcdn.apache.org/seatunnel/${ST_VERSION}/apache-seatunnel-${ST_VERSION}-bin.tar.gz" \
      "https://archive.apache.org/dist/seatunnel/${ST_VERSION}/apache-seatunnel-${ST_VERSION}-bin.tar.gz"; do
      echo "[INFO] Trying $url"
      if curl -fSL --connect-timeout 15 "$url" -o "${TARBALL}.part"; then
        mv "${TARBALL}.part" "$TARBALL"
        break
      fi
    done
  fi
  rm -rf "$ST_DIR"
  mkdir -p "$ST_DIR"
  tar -xzf "$TARBALL" -C "$ST_DIR" --strip-components=1
fi

mkdir -p "$ST_DIR/connectors" "$ST_DIR/lib"

for conn in connector-doris connector-jdbc; do
  jar="$ST_DIR/connectors/${conn}-${ST_VERSION}.jar"
  if [ ! -f "$jar" ]; then
    echo "[INFO] Downloading ${conn}-${ST_VERSION}.jar..."
    curl -fSL "https://repo1.maven.org/maven2/org/apache/seatunnel/${conn}/${ST_VERSION}/${conn}-${ST_VERSION}.jar" -o "$jar"
  fi
done

MYSQL_JAR="${HOME}/.m2/repository/com/mysql/mysql-connector-j/8.0.33/mysql-connector-j-8.0.33.jar"
PG_JAR="${HOME}/.m2/repository/org/postgresql/postgresql/42.7.8/postgresql-42.7.8.jar"
cp -f "$MYSQL_JAR" "$ST_DIR/lib/"
cp -f "$PG_JAR" "$ST_DIR/lib/"

echo "[OK] SeaTunnel ${ST_VERSION} ready at $ST_DIR"
ls -la "$ST_DIR/connectors/" "$ST_DIR/lib/" | grep -E "connector-|mysql-|postgresql-"
