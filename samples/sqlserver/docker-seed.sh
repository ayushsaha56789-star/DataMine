#!/bin/bash
# Loads the DataMine sample into the SQL Server container, once. The SQL Server image has no init folder, so
# compose.samples.yml runs this in a short-lived second container after the server is healthy. When the sample
# database already exists it does nothing (delete the volume to start over, or run init.sql again by hand).
set -u
SQLCMD=/opt/mssql-tools18/bin/sqlcmd
[ -x "$SQLCMD" ] || SQLCMD=/opt/mssql-tools/bin/sqlcmd
HOST=${SAMPLE_SQLSERVER_HOST:-sqlserver}
run() { "$SQLCMD" -S "$HOST" -U sa -P "$MSSQL_SA_PASSWORD" -C -b "$@"; }

for i in $(seq 1 60); do
  run -Q "SELECT 1" -o /dev/null 2>/dev/null && break
  echo "DataMine: waiting for SQL Server ($i) ..."
  sleep 5
done

exists=$(run -h -1 -W -Q "SET NOCOUNT ON; SELECT CASE WHEN DB_ID(N'sample') IS NULL THEN 0 ELSE 1 END")
if [ "$(echo "$exists" | tr -d '[:space:]')" = "1" ]; then
  echo "DataMine: the sample database already exists; nothing to do."
  exit 0
fi

echo "DataMine: loading the sample database ..."
run -i /opt/datamine/init.sql -v DM_PASSWORD="${DATAMINE_SAMPLE_PASSWORD:-DataMine2026}"
rc=$?
[ $rc -eq 0 ] && echo "DataMine: SQL Server sample loaded." || echo "DataMine: loading the SQL Server sample FAILED ($rc)."
exit $rc
