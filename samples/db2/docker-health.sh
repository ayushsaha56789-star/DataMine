#!/bin/bash
# Healthy once the database accepts connections and the DataMine sample is loaded (the first start takes a while).
DB=${DBNAME:-SAMPLE}
out=$(su - "${DB2INSTANCE:-db2inst1}" -c "db2 connect to $DB >/dev/null 2>&1 && db2 -x \"select count(*) from shop.orders where id = 1 and total > 0\"; db2 terminate >/dev/null 2>&1")
[ "$(echo "$out" | tr -d '[:space:]')" = "1" ]
