package com.c3smp.shareddb;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.async.RedisAsyncCommands;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.DefaultClientResources;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

public class RedisManager {

    private final SharedDB plugin;
    private ClientResources resources;
    private RedisClient readClient;
    private RedisClient writeClient;
    private StatefulRedisConnection<String, String> readConnection;
    private StatefulRedisConnection<String, String> writeConnection;
    // Binary connections for byte[] data (used by HuskSync for Snappy-compressed data)
    private StatefulRedisConnection<byte[], byte[]> binaryReadConnection;
    private StatefulRedisConnection<byte[], byte[]> binaryWriteConnection;

    private boolean readAvailable = false;
    private boolean writeAvailable = false;
    private String readError = null;
    private String writeError = null;

    // Track pub/sub connections for proper cleanup
    private final Set<StatefulRedisPubSubConnection<String, String>> pubsubConnections = ConcurrentHashMap.newKeySet();

    public RedisManager(SharedDB plugin) {
        this.plugin = plugin;

        // Get configurable thread pool sizes
        int ioThreads = plugin.getConfig().getInt("redis.threads.io", 4);
        int computationThreads = plugin.getConfig().getInt("redis.threads.computation", 4);

        try {
            // Shared thread pool for both clients
            this.resources = DefaultClientResources.builder()
                    .ioThreadPoolSize(ioThreads)
                    .computationThreadPoolSize(computationThreads)
                    .build();

            plugin.getLogger().info("Lettuce thread pools: io=" + ioThreads + ", computation=" + computationThreads);

        } catch (Exception e) {
            plugin.getLogger().severe("Failed to create Lettuce client resources: " + e.getMessage());
            return;
        }

        String password = plugin.getConfig().getString("redis.password", "");
        int timeout = plugin.getConfig().getInt("redis.timeout", 10000);

        // Initialize read connection (local replica)
        initReadConnection(password, timeout);

        // Initialize write connection (primary)
        initWriteConnection(password, timeout);
    }

    private void initReadConnection(String password, int timeout) {
        try {
            String readHost = plugin.getConfig().getString("redis.read.host", "127.0.0.1");
            int readPort = plugin.getConfig().getInt("redis.read.port", 6379);

            RedisURI.Builder readUriBuilder = RedisURI.builder()
                    .withHost(readHost)
                    .withPort(readPort)
                    .withTimeout(Duration.ofMillis(timeout));

            if (password != null && !password.isEmpty()) {
                readUriBuilder.withPassword(password.toCharArray());
            }

            RedisURI readUri = readUriBuilder.build();
            readClient = RedisClient.create(resources, readUri);

            // Enable TCP keepalive to prevent routers from dropping idle connections
            SocketOptions socketOptions = SocketOptions.builder()
                    .keepAlive(true)
                    .tcpNoDelay(true)
                    .build();
            ClientOptions clientOptions = ClientOptions.builder()
                    .socketOptions(socketOptions)
                    .autoReconnect(true)
                    .build();
            readClient.setOptions(clientOptions);

            readConnection = readClient.connect();
            // Also create binary connection for byte[] operations
            binaryReadConnection = readClient.connect(ByteArrayCodec.INSTANCE);

            // Test connection
            String pong = readConnection.sync().ping();
            if ("PONG".equals(pong)) {
                readAvailable = true;
                plugin.getLogger().info("Redis read connection: " + readHost + ":" + readPort + " [OK]");
            }

        } catch (RedisConnectionException e) {
            readError = e.getMessage();
            readAvailable = false;
            plugin.getLogger().severe("Redis read connection failed: " + e.getMessage());
            plugin.getLogger().severe("Read operations will be unavailable.");
        } catch (Exception e) {
            readError = e.getMessage();
            readAvailable = false;
            plugin.getLogger().severe("Redis read initialization error: " + e.getMessage());
        }
    }

    private void initWriteConnection(String password, int timeout) {
        try {
            String writeHost = plugin.getConfig().getString("redis.write.host", "127.0.0.1");
            int writePort = plugin.getConfig().getInt("redis.write.port", 6379);

            RedisURI.Builder writeUriBuilder = RedisURI.builder()
                    .withHost(writeHost)
                    .withPort(writePort)
                    .withTimeout(Duration.ofMillis(timeout));

            if (password != null && !password.isEmpty()) {
                writeUriBuilder.withPassword(password.toCharArray());
            }

            RedisURI writeUri = writeUriBuilder.build();
            writeClient = RedisClient.create(resources, writeUri);

            // Enable TCP keepalive to prevent routers from dropping idle connections
            SocketOptions socketOptions = SocketOptions.builder()
                    .keepAlive(true)
                    .tcpNoDelay(true)
                    .build();
            ClientOptions clientOptions = ClientOptions.builder()
                    .socketOptions(socketOptions)
                    .autoReconnect(true)
                    .build();
            writeClient.setOptions(clientOptions);

            writeConnection = writeClient.connect();
            // Also create binary connection for byte[] operations
            binaryWriteConnection = writeClient.connect(ByteArrayCodec.INSTANCE);

            // Test connection
            String pong = writeConnection.sync().ping();
            if ("PONG".equals(pong)) {
                writeAvailable = true;
                plugin.getLogger().info("Redis write connection: " + writeHost + ":" + writePort + " [OK]");
            }

        } catch (RedisConnectionException e) {
            writeError = e.getMessage();
            writeAvailable = false;
            plugin.getLogger().severe("Redis write connection failed: " + e.getMessage());
            plugin.getLogger().severe("Write operations will be unavailable.");
        } catch (Exception e) {
            writeError = e.getMessage();
            writeAvailable = false;
            plugin.getLogger().severe("Redis write initialization error: " + e.getMessage());
        }
    }

    // ==================== STATUS ====================

    public boolean isReadAvailable() {
        return readAvailable && readConnection != null && readConnection.isOpen();
    }

    public boolean isWriteAvailable() {
        return writeAvailable && writeConnection != null && writeConnection.isOpen();
    }

    public String getReadError() {
        return readError;
    }

    public String getWriteError() {
        return writeError;
    }

    public String getStats() {
        return String.format("Read: %s, Write: %s, PubSub connections: %d",
                isReadAvailable() ? "OK" : "UNAVAILABLE",
                isWriteAvailable() ? "OK" : "UNAVAILABLE",
                pubsubConnections.size());
    }

    // ==================== READ OPERATIONS ====================

    /**
     * Synchronous read commands (local replica)
     * @throws IllegalStateException if read connection is unavailable
     */
    public RedisCommands<String, String> sync() {
        if (!isReadAvailable()) {
            throw new IllegalStateException("SharedDB Redis read connection is not available. " +
                    (readError != null ? "Error: " + readError : "Check server logs."));
        }
        return readConnection.sync();
    }

    /**
     * Async read commands (local replica)
     * @throws IllegalStateException if read connection is unavailable
     */
    public RedisAsyncCommands<String, String> async() {
        if (!isReadAvailable()) {
            throw new IllegalStateException("SharedDB Redis read connection is not available. " +
                    (readError != null ? "Error: " + readError : "Check server logs."));
        }
        return readConnection.async();
    }

    /**
     * Get the read connection directly
     * @throws IllegalStateException if read connection is unavailable
     */
    public StatefulRedisConnection<String, String> getReadConnection() {
        if (!isReadAvailable()) {
            throw new IllegalStateException("SharedDB Redis read connection is not available.");
        }
        return readConnection;
    }

    // ==================== WRITE OPERATIONS ====================

    /**
     * Synchronous write commands (primary)
     * @throws IllegalStateException if write connection is unavailable
     */
    public RedisCommands<String, String> writeSync() {
        if (!isWriteAvailable()) {
            throw new IllegalStateException("SharedDB Redis write connection is not available. " +
                    (writeError != null ? "Error: " + writeError : "Check server logs."));
        }
        return writeConnection.sync();
    }

    /**
     * Async write commands (primary)
     * @throws IllegalStateException if write connection is unavailable
     */
    public RedisAsyncCommands<String, String> writeAsync() {
        if (!isWriteAvailable()) {
            throw new IllegalStateException("SharedDB Redis write connection is not available. " +
                    (writeError != null ? "Error: " + writeError : "Check server logs."));
        }
        return writeConnection.async();
    }

    /**
     * Get the write connection directly
     * @throws IllegalStateException if write connection is unavailable
     */
    public StatefulRedisConnection<String, String> getWriteConnection() {
        if (!isWriteAvailable()) {
            throw new IllegalStateException("SharedDB Redis write connection is not available.");
        }
        return writeConnection;
    }

    // ==================== BINARY OPERATIONS ====================

    /**
     * Synchronous binary read commands (local replica) for byte[] data
     * @throws IllegalStateException if read connection is unavailable
     */
    public RedisCommands<byte[], byte[]> binarySync() {
        if (!isReadAvailable()) {
            throw new IllegalStateException("SharedDB Redis read connection is not available.");
        }
        return binaryReadConnection.sync();
    }

    /**
     * Synchronous binary write commands (primary) for byte[] data
     * @throws IllegalStateException if write connection is unavailable
     */
    public RedisCommands<byte[], byte[]> binaryWriteSync() {
        if (!isWriteAvailable()) {
            throw new IllegalStateException("SharedDB Redis write connection is not available.");
        }
        return binaryWriteConnection.sync();
    }

    // ==================== PUB/SUB ====================

    /**
     * Create a new pub/sub connection (primary)
     * Connection is tracked and will be closed on plugin shutdown.
     * Caller should still close when done to free resources early.
     * @throws IllegalStateException if write connection is unavailable
     */
    public StatefulRedisPubSubConnection<String, String> connectPubSub() {
        if (!isWriteAvailable()) {
            throw new IllegalStateException("SharedDB Redis write connection is not available for pub/sub.");
        }

        StatefulRedisPubSubConnection<String, String> pubsub = writeClient.connectPubSub();
        pubsubConnections.add(pubsub);

        // Remove from tracking when closed
        pubsub.addListener(new io.lettuce.core.pubsub.RedisPubSubAdapter<String, String>() {
            // We'll clean up in close() method
        });

        return pubsub;
    }

    /**
     * Close a pub/sub connection and remove from tracking
     */
    public void closePubSub(StatefulRedisPubSubConnection<String, String> pubsub) {
        if (pubsub != null) {
            pubsubConnections.remove(pubsub);
            if (pubsub.isOpen()) {
                pubsub.close();
            }
        }
    }

    // ==================== LIFECYCLE ====================

    public void close() {
        // Close all tracked pub/sub connections
        for (StatefulRedisPubSubConnection<String, String> pubsub : pubsubConnections) {
            try {
                if (pubsub.isOpen()) {
                    pubsub.close();
                }
            } catch (Exception e) {
                plugin.getLogger().warning("Error closing pub/sub connection: " + e.getMessage());
            }
        }
        pubsubConnections.clear();

        // Close main connections
        if (readConnection != null && readConnection.isOpen()) {
            try {
                readConnection.close();
            } catch (Exception e) {
                plugin.getLogger().warning("Error closing read connection: " + e.getMessage());
            }
        }

        if (binaryReadConnection != null && binaryReadConnection.isOpen()) {
            try {
                binaryReadConnection.close();
            } catch (Exception e) {
                plugin.getLogger().warning("Error closing binary read connection: " + e.getMessage());
            }
        }

        if (writeConnection != null && writeConnection.isOpen()) {
            try {
                writeConnection.close();
            } catch (Exception e) {
                plugin.getLogger().warning("Error closing write connection: " + e.getMessage());
            }
        }

        if (binaryWriteConnection != null && binaryWriteConnection.isOpen()) {
            try {
                binaryWriteConnection.close();
            } catch (Exception e) {
                plugin.getLogger().warning("Error closing binary write connection: " + e.getMessage());
            }
        }

        // Shutdown clients with timeout (don't block forever)
        if (readClient != null) {
            try {
                readClient.shutdown(100, 2000, TimeUnit.MILLISECONDS);
            } catch (Exception e) {
                plugin.getLogger().warning("Error shutting down read client: " + e.getMessage());
            }
        }

        if (writeClient != null && writeClient != readClient) {
            try {
                writeClient.shutdown(100, 2000, TimeUnit.MILLISECONDS);
            } catch (Exception e) {
                plugin.getLogger().warning("Error shutting down write client: " + e.getMessage());
            }
        }

        // Shutdown resources with timeout
        if (resources != null) {
            try {
                resources.shutdown(100, 2000, TimeUnit.MILLISECONDS);
            } catch (Exception e) {
                plugin.getLogger().warning("Error shutting down client resources: " + e.getMessage());
            }
        }

        readAvailable = false;
        writeAvailable = false;
    }
}
