#!/bin/bash
# Loads the DataMine sample into FREEPDB1. The gvenzl/oracle-free image runs this once, when it creates the
# database (scripts in /container-entrypoint-initdb.d are sourced as the oracle user; SQL runs as SYS).
echo "DataMine: loading the sample schemas into FREEPDB1 ..."
sqlplus -s / as sysdba <<SQL
WHENEVER SQLERROR EXIT SQL.SQLCODE
ALTER SESSION SET CONTAINER = FREEPDB1;
DEFINE dm_password = "${DATAMINE_SAMPLE_PASSWORD:-DataMine2026}"
@/opt/datamine/init.sql
EXIT
SQL
echo "DataMine: Oracle sample finished (exit code $?)."
