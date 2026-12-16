package com.datamine.dialect.jdbc;

import com.datamine.dialect.ConnectionSpec;

import java.util.Properties;

/** Sensible per-engine driver defaults (timeouts, batching, readable errors); user properties win. */
public final class DriverProperties {

    private DriverProperties() {}

    public static Properties forSpec(ConnectionSpec spec, int connectTimeoutSeconds) {
        Properties p = new Properties();
        switch (spec.type()) {
            case ORACLE -> {
                p.setProperty("oracle.net.CONNECT_TIMEOUT", String.valueOf(connectTimeoutSeconds * 1000));
                p.setProperty("oracle.jdbc.ReadTimeout", "0");
                p.setProperty("defaultRowPrefetch", "500");
                // LONG values (such as column defaults in the dictionary) come with the row, so they can be read
                // in any order.
                p.setProperty("oracle.jdbc.useFetchSizeWithLongColumn", "true");
            }
            case SQLSERVER -> {
                p.setProperty("loginTimeout", String.valueOf(connectTimeoutSeconds));
                p.setProperty("applicationName", "DataMine");
            }
            case POSTGRESQL -> {
                p.setProperty("connectTimeout", String.valueOf(connectTimeoutSeconds));
                p.setProperty("loginTimeout", String.valueOf(connectTimeoutSeconds));
                p.setProperty("ApplicationName", "DataMine");
                p.setProperty("reWriteBatchedInserts", "true");
            }
            case DB2 -> {
                p.setProperty("loginTimeout", String.valueOf(connectTimeoutSeconds));
                p.setProperty("retrieveMessagesFromServerOnGetMessage", "true");
                p.setProperty("clientProgramName", "DataMine");
            }
        }
        spec.properties().forEach(p::setProperty);
        return p;
    }
}
