package com.c3smp.shareddb;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.sql.Connection;
import java.sql.SQLException;

public class DatabaseManager {

    private HikariDataSource readDataSource;
    private HikariDataSource writeDataSource;
    private boolean readAvailable = false;
    private boolean writeAvailable = false;
    private String lastReadError = null;
    private String lastWriteError = null;

    public DatabaseManager(SharedDB plugin) {
        String username = plugin.getConfig().getString("database.username", "root");
        String password = plugin.getConfig().getString("database.password", "");
        String parameters = plugin.getConfig().getString("database.parameters", "");

        // Pool settings (shared between read and write)
        int maxPoolSize = plugin.getConfig().getInt("database.pool.maximum-size", 20);
        int minIdle = plugin.getConfig().getInt("database.pool.minimum-idle", 5);
        long connectionTimeout = plugin.getConfig().getLong("database.pool.connection-timeout", 10000);
        long maxLifetime = plugin.getConfig().getLong("database.pool.max-lifetime", 1800000);
        long idleTimeout = plugin.getConfig().getLong("database.pool.idle-timeout", 300000);
        long keepaliveTime = plugin.getConfig().getLong("database.pool.keepalive-time", 30000);

        // Initialize READ pool (local replica)
        String readHost = plugin.getConfig().getString("database.read.host",
                plugin.getConfig().getString("database.host", "localhost"));
        int readPort = plugin.getConfig().getInt("database.read.port",
                plugin.getConfig().getInt("database.port", 3306));

        try {
            readDataSource = createPool("SharedDB-ReadPool", readHost, readPort,
                    username, password, parameters,
                    maxPoolSize, minIdle, connectionTimeout, maxLifetime, idleTimeout, keepaliveTime);

            try (Connection conn = readDataSource.getConnection()) {
                if (conn.isValid(5)) {
                    readAvailable = true;
                    plugin.getLogger().info("Database READ pool created: " + readHost + ":" + readPort);
                }
            }
        } catch (Exception e) {
            lastReadError = e.getMessage();
            readAvailable = false;
            plugin.getLogger().severe("Failed to initialize database READ pool: " + e.getMessage());
        }

        // Initialize WRITE pool (primary)
        String writeHost = plugin.getConfig().getString("database.write.host",
                plugin.getConfig().getString("database.host", "localhost"));
        int writePort = plugin.getConfig().getInt("database.write.port",
                plugin.getConfig().getInt("database.port", 3306));

        try {
            writeDataSource = createPool("SharedDB-WritePool", writeHost, writePort,
                    username, password, parameters,
                    maxPoolSize, minIdle, connectionTimeout, maxLifetime, idleTimeout, keepaliveTime);

            try (Connection conn = writeDataSource.getConnection()) {
                if (conn.isValid(5)) {
                    writeAvailable = true;
                    plugin.getLogger().info("Database WRITE pool created: " + writeHost + ":" + writePort);
                }
            }
        } catch (Exception e) {
            lastWriteError = e.getMessage();
            writeAvailable = false;
            plugin.getLogger().severe("Failed to initialize database WRITE pool: " + e.getMessage());
        }

        if (readAvailable && writeAvailable) {
            plugin.getLogger().info("Database pool sizes: read=" + maxPoolSize + ", write=" + maxPoolSize);
        }
    }

    private HikariDataSource createPool(String poolName, String host, int port,
            String username, String password, String parameters,
            int maxPoolSize, int minIdle, long connectionTimeout,
            long maxLifetime, long idleTimeout, long keepaliveTime) {

        HikariConfig config = new HikariConfig();

        String jdbcUrl = "jdbc:mariadb://" + host + ":" + port + "/" + parameters;
        config.setJdbcUrl(jdbcUrl);
        config.setDriverClassName("com.c3smp.shareddb.libs.mariadb.jdbc.Driver");
        config.setUsername(username);
        config.setPassword(password);

        config.setMaximumPoolSize(maxPoolSize);
        config.setMinimumIdle(minIdle);
        config.setConnectionTimeout(connectionTimeout);
        config.setMaxLifetime(maxLifetime);
        config.setIdleTimeout(idleTimeout);
        config.setKeepaliveTime(keepaliveTime);

        config.setConnectionTestQuery("SELECT 1");
        config.setValidationTimeout(5000);
        config.setPoolName(poolName);

        return new HikariDataSource(config);
    }

    /**
     * Check if the read (replica) connection pool is available
     */
    public boolean isReadAvailable() {
        return readAvailable && readDataSource != null && !readDataSource.isClosed();
    }

    /**
     * Check if the write (primary) connection pool is available
     */
    public boolean isWriteAvailable() {
        return writeAvailable && writeDataSource != null && !writeDataSource.isClosed();
    }

    /**
     * Check if both pools are available (backward compatibility)
     */
    public boolean isAvailable() {
        return isWriteAvailable();
    }

    /**
     * Get the last read pool error message
     */
    public String getLastReadError() {
        return lastReadError;
    }

    /**
     * Get the last write pool error message
     */
    public String getLastWriteError() {
        return lastWriteError;
    }

    /**
     * Get the last error (backward compatibility - returns write error)
     */
    public String getLastError() {
        return lastWriteError;
    }

    /**
     * Get a READ connection from the replica pool
     * Use for SELECT queries
     * @throws SQLException if pool is unavailable or connection fails
     */
    public Connection getReadConnection() throws SQLException {
        if (!isReadAvailable()) {
            throw new SQLException("SharedDB database READ pool is not available. " +
                    (lastReadError != null ? "Error: " + lastReadError : "Check server logs."));
        }
        return readDataSource.getConnection();
    }

    /**
     * Get a WRITE connection from the primary pool
     * Use for INSERT/UPDATE/DELETE queries
     * @throws SQLException if pool is unavailable or connection fails
     */
    public Connection getWriteConnection() throws SQLException {
        if (!isWriteAvailable()) {
            throw new SQLException("SharedDB database WRITE pool is not available. " +
                    (lastWriteError != null ? "Error: " + lastWriteError : "Check server logs."));
        }
        return writeDataSource.getConnection();
    }

    /**
     * Get a connection from the pool (backward compatibility - returns WRITE connection)
     * @throws SQLException if pool is unavailable or connection fails
     */
    public Connection getConnection() throws SQLException {
        return getWriteConnection();
    }

    /**
     * Get current pool statistics
     */
    public String getStats() {
        StringBuilder sb = new StringBuilder();

        if (readDataSource == null || readDataSource.isClosed()) {
            sb.append("Read: CLOSED");
        } else {
            sb.append(String.format("Read: active=%d, idle=%d, waiting=%d",
                    readDataSource.getHikariPoolMXBean().getActiveConnections(),
                    readDataSource.getHikariPoolMXBean().getIdleConnections(),
                    readDataSource.getHikariPoolMXBean().getThreadsAwaitingConnection()));
        }

        sb.append(" | ");

        if (writeDataSource == null || writeDataSource.isClosed()) {
            sb.append("Write: CLOSED");
        } else {
            sb.append(String.format("Write: active=%d, idle=%d, waiting=%d",
                    writeDataSource.getHikariPoolMXBean().getActiveConnections(),
                    writeDataSource.getHikariPoolMXBean().getIdleConnections(),
                    writeDataSource.getHikariPoolMXBean().getThreadsAwaitingConnection()));
        }

        return sb.toString();
    }

    public void close() {
        if (readDataSource != null && !readDataSource.isClosed()) {
            readDataSource.close();
            readAvailable = false;
        }
        if (writeDataSource != null && !writeDataSource.isClosed()) {
            writeDataSource.close();
            writeAvailable = false;
        }
    }
}
