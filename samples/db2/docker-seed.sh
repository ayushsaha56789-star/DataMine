#!/bin/bash
# Loads the DataMine sample into the Db2 container, once. The Db2 Community image runs the scripts in /var/custom
# (as root) after it has created the instance and the database. When the sample is already loaded (its last
# step, the order totals, is done) it does nothing.
DB=${DBNAME:-SAMPLE}
as_db2() { su - "${DB2INSTANCE:-db2inst1}" -c "$1"; }

loaded=$(as_db2 "db2 connect to $DB >/dev/null && db2 -x \"select count(*) from shop.orders where id = 1 and total > 0\"; db2 terminate >/dev/null")
if [ "$(echo "$loaded" | tr -d '[:space:]')" = "1" ]; then
  echo "DataMine: the sample is already loaded in $DB; nothing to do."
  exit 0
fi

echo "DataMine: loading the sample schemas into $DB ..."
as_db2 "db2 connect to $DB && db2 -td@ -vf /opt/datamine/init.sql > /tmp/datamine-sample.log 2>&1; rc=\$?; db2 terminate >/dev/null; exit \$rc"
rc=$?
# Db2 command line exit codes: 0 ok, 1 no rows, 2 warnings, 4 an SQL error, 8 a system error.
if [ $rc -ge 4 ]; then
  echo "DataMine: loading the Db2 sample FAILED ($rc). Last lines of /tmp/datamine-sample.log:"
  tail -n 40 /tmp/datamine-sample.log
  exit $rc
fi
echo "DataMine: Db2 sample loaded."
