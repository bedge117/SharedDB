package com.c3smp.shareddb;

import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.async.RedisAsyncCommands;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public class SharedDB extends JavaPlugin {

    // Connection tracking per caller
    private static final Map<String, AtomicLong> dbReadCounts = new ConcurrentHashMap<>();
    private static final Map<String, AtomicLong> dbWriteCounts = new ConcurrentHashMap<>();
    private static final Map<String, AtomicLong> redisReadCounts = new ConcurrentHashMap<>();
    private static final Map<String, AtomicLong> redisWriteCounts = new ConcurrentHashMap<>();
    private static final Map<String, AtomicLong> pubsubCounts = new ConcurrentHashMap<>();
    private static boolean debugLogging = false;

    private static SharedDB instance;
    private DatabaseManager databaseManager;
    private RedisManager redisManager;
    private boolean initialized = false;

    @Override
    public void onEnable() {
        instance = this;
        saveDefaultConfig();

        getLogger().info("===========================================");
        getLogger().info("SharedDB v" + getDescription().getVersion() + " starting...");
        getLogger().info("===========================================");

        // Initialize database (won't crash if unavailable)
        databaseManager = new DatabaseManager(this);

        // Initialize Redis (won't crash if unavailable)
        redisManager = new RedisManager(this);

        // Check overall status
        boolean dbReadOk = databaseManager.isReadAvailable();
        boolean dbWriteOk = databaseManager.isWriteAvailable();
        boolean redisReadOk = redisManager.isReadAvailable();
        boolean redisWriteOk = redisManager.isWriteAvailable();

        if (!dbReadOk) {
            getLogger().warning("Database READ is UNAVAILABLE - read operations will fail");
        }
        if (!dbWriteOk) {
            getLogger().warning("Database WRITE is UNAVAILABLE - write operations will fail");
        }
        if (!redisReadOk) {
            getLogger().warning("Redis read is UNAVAILABLE - read operations will fail");
        }
        if (!redisWriteOk) {
            getLogger().warning("Redis write is UNAVAILABLE - write operations will fail");
        }

        initialized = true;

        getLogger().info("===========================================");
        getLogger().info("SharedDB Status:");
        getLogger().info("  Database Read: " + (dbReadOk ? "OK" : "UNAVAILABLE"));
        getLogger().info("  Database Write: " + (dbWriteOk ? "OK" : "UNAVAILABLE"));
        getLogger().info("  Redis Read: " + (redisReadOk ? "OK" : "UNAVAILABLE"));
        getLogger().info("  Redis Write: " + (redisWriteOk ? "OK" : "UNAVAILABLE"));
        getLogger().info("===========================================");

        if (dbReadOk && dbWriteOk && redisReadOk && redisWriteOk) {
            getLogger().info("SharedDB fully initialized - all connections ready");
        } else {
            getLogger().warning("SharedDB partially initialized - some features unavailable");
        }

        // Register command
        var cmd = getCommand("shareddb");
        if (cmd != null) {
            SharedDBCommand commandHandler = new SharedDBCommand(this);
            cmd.setExecutor(commandHandler);
            cmd.setTabCompleter(commandHandler);
        }
    }

    @Override
    public void onDisable() {
        getLogger().info("SharedDB shutting down...");

        if (redisManager != null) {
            redisManager.close();
        }
        if (databaseManager != null) {
            databaseManager.close();
        }

        initialized = false;
        instance = null;

        getLogger().info("SharedDB shutdown complete");
    }

    // ==================== STATUS CHECKS ====================

    /**
     * Check if SharedDB is initialized and ready
     */
    public static boolean isReady() {
        return instance != null && instance.initialized;
    }

    /**
     * Check if database WRITE connection pool is available (backward compatibility)
     */
    public static boolean isDatabaseAvailable() {
        return isDatabaseWriteAvailable();
    }

    /**
     * Check if database READ connection pool is available
     */
    public static boolean isDatabaseReadAvailable() {
        return instance != null && instance.databaseManager != null && instance.databaseManager.isReadAvailable();
    }

    /**
     * Check if database WRITE connection pool is available
     */
    public static boolean isDatabaseWriteAvailable() {
        return instance != null && instance.databaseManager != null && instance.databaseManager.isWriteAvailable();
    }

    /**
     * Check if Redis read connection is available
     */
    public static boolean isRedisReadAvailable() {
        return instance != null && instance.redisManager != null && instance.redisManager.isReadAvailable();
    }

    /**
     * Check if Redis write connection is available
     */
    public static boolean isRedisWriteAvailable() {
        return instance != null && instance.redisManager != null && instance.redisManager.isWriteAvailable();
    }

    /**
     * Get status summary string
     */
    public static String getStatus() {
        if (instance == null) {
            return "SharedDB: NOT LOADED";
        }
        if (!instance.initialized) {
            return "SharedDB: INITIALIZING";
        }

        StringBuilder sb = new StringBuilder("SharedDB Status:\n");
        sb.append("  Database Read: ").append(isDatabaseReadAvailable() ? "OK" : "UNAVAILABLE").append("\n");
        sb.append("  Database Write: ").append(isDatabaseWriteAvailable() ? "OK" : "UNAVAILABLE");
        if (instance.databaseManager != null) {
            sb.append(" (").append(instance.databaseManager.getStats()).append(")");
        }
        sb.append("\n");
        sb.append("  Redis: ").append(instance.redisManager != null ? instance.redisManager.getStats() : "NOT INITIALIZED");
        return sb.toString();
    }

    // ==================== CALLER TRACKING ====================

    /**
     * Identify the calling plugin from the stack trace
     */
    private static String identifyCaller() {
        StackTraceElement[] stack = Thread.currentThread().getStackTrace();
        for (StackTraceElement element : stack) {
            String className = element.getClassName();
            // Skip java internals, SharedDB itself, and reflection
            if (className.startsWith("java.") ||
                className.startsWith("jdk.") ||
                className.startsWith("sun.") ||
                className.startsWith("com.c3smp.shareddb.") ||
                className.contains("$Proxy") ||
                className.startsWith("org.bukkit.") ||
                className.startsWith("net.minecraft.")) {
                continue;
            }
            // Extract plugin name from package (first part after common prefixes)
            String[] parts = className.split("\\.");
            if (parts.length >= 2) {
                // Try to get meaningful name: com.pluginname -> pluginname, org.author.plugin -> plugin
                if (parts.length >= 3) {
                    return parts[2] + " (" + element.getClassName() + ":" + element.getLineNumber() + ")";
                }
                return parts[1] + " (" + element.getClassName() + ":" + element.getLineNumber() + ")";
            }
            return className + ":" + element.getLineNumber();
        }
        return "Unknown";
    }

    private static void trackCall(Map<String, AtomicLong> map, String type) {
        String caller = identifyCaller();
        map.computeIfAbsent(caller, k -> new AtomicLong(0)).incrementAndGet();
        if (debugLogging && instance != null) {
            instance.getLogger().info("[DEBUG] " + type + " request from: " + caller);
        }
    }

    /**
     * Enable/disable debug logging for connection tracking
     */
    public static void setDebugLogging(boolean enabled) {
        debugLogging = enabled;
        if (instance != null) {
            instance.getLogger().info("SharedDB debug logging " + (enabled ? "ENABLED" : "DISABLED"));
        }
    }

    public static boolean isDebugLogging() {
        return debugLogging;
    }

    /**
     * Get connection usage stats per caller
     */
    public static String getUsageStats() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== SharedDB Usage Stats ===\n");

        sb.append("\nDatabase READ connections:\n");
        if (dbReadCounts.isEmpty()) {
            sb.append("  (none)\n");
        } else {
            dbReadCounts.forEach((caller, count) ->
                sb.append("  ").append(caller).append(": ").append(count.get()).append("\n"));
        }

        sb.append("\nDatabase WRITE connections:\n");
        if (dbWriteCounts.isEmpty()) {
            sb.append("  (none)\n");
        } else {
            dbWriteCounts.forEach((caller, count) ->
                sb.append("  ").append(caller).append(": ").append(count.get()).append("\n"));
        }

        sb.append("\nRedis read calls:\n");
        if (redisReadCounts.isEmpty()) {
            sb.append("  (none)\n");
        } else {
            redisReadCounts.forEach((caller, count) ->
                sb.append("  ").append(caller).append(": ").append(count.get()).append("\n"));
        }

        sb.append("\nRedis write calls:\n");
        if (redisWriteCounts.isEmpty()) {
            sb.append("  (none)\n");
        } else {
            redisWriteCounts.forEach((caller, count) ->
                sb.append("  ").append(caller).append(": ").append(count.get()).append("\n"));
        }

        sb.append("\nPub/Sub connections:\n");
        if (pubsubCounts.isEmpty()) {
            sb.append("  (none)\n");
        } else {
            pubsubCounts.forEach((caller, count) ->
                sb.append("  ").append(caller).append(": ").append(count.get()).append("\n"));
        }

        return sb.toString();
    }

    /**
     * Clear usage stats
     */
    public static void clearUsageStats() {
        dbReadCounts.clear();
        dbWriteCounts.clear();
        redisReadCounts.clear();
        redisWriteCounts.clear();
        pubsubCounts.clear();
    }

    // ==================== DATABASE ====================

    private static void checkInstance() {
        if (instance == null) {
            throw new IllegalStateException("SharedDB is not loaded. Ensure SharedDB is in your plugin.yml depend/softdepend list.");
        }
        if (!instance.initialized) {
            throw new IllegalStateException("SharedDB is not fully initialized yet.");
        }
    }

    private static void checkDatabaseRead() {
        checkInstance();
        if (instance.databaseManager == null) {
            throw new IllegalStateException("SharedDB database manager is not initialized.");
        }
    }

    private static void checkDatabaseWrite() {
        checkInstance();
        if (instance.databaseManager == null) {
            throw new IllegalStateException("SharedDB database manager is not initialized.");
        }
    }

    /**
     * Get a database READ connection from the replica pool
     * Use for SELECT queries - fast local reads
     * @throws SQLException if pool is unavailable or connection fails
     * @throws IllegalStateException if SharedDB is not loaded
     */
    public static Connection getReadConnection() throws SQLException {
        checkDatabaseRead();
        trackCall(dbReadCounts, "DB-Read");
        return instance.databaseManager.getReadConnection();
    }

    /**
     * Get a database READ connection and switch to specific database
     * Use for SELECT queries - fast local reads
     * @throws SQLException if pool is unavailable or connection fails
     * @throws IllegalStateException if SharedDB is not loaded
     */
    public static Connection getReadConnection(String database) throws SQLException {
        checkDatabaseRead();
        trackCall(dbReadCounts, "DB-Read(" + database + ")");
        Connection conn = instance.databaseManager.getReadConnection();
        if (database != null && !database.isEmpty()) {
            conn.setCatalog(database);
        }
        return conn;
    }

    /**
     * Get a database WRITE connection from the primary pool
     * Use for INSERT/UPDATE/DELETE queries
     * @throws SQLException if pool is unavailable or connection fails
     * @throws IllegalStateException if SharedDB is not loaded
     */
    public static Connection getWriteConnection() throws SQLException {
        checkDatabaseWrite();
        trackCall(dbWriteCounts, "DB-Write");
        return instance.databaseManager.getWriteConnection();
    }

    /**
     * Get a database WRITE connection and switch to specific database
     * Use for INSERT/UPDATE/DELETE queries
     * @throws SQLException if pool is unavailable or connection fails
     * @throws IllegalStateException if SharedDB is not loaded
     */
    public static Connection getWriteConnection(String database) throws SQLException {
        checkDatabaseWrite();
        trackCall(dbWriteCounts, "DB-Write(" + database + ")");
        Connection conn = instance.databaseManager.getWriteConnection();
        if (database != null && !database.isEmpty()) {
            conn.setCatalog(database);
        }
        return conn;
    }

    /**
     * Get a database connection from the shared pool (backward compatibility - returns WRITE connection)
     * @throws SQLException if pool is unavailable or connection fails
     * @throws IllegalStateException if SharedDB is not loaded
     * @deprecated Use getReadConnection() for SELECTs or getWriteConnection() for writes
     */
    @Deprecated
    public static Connection getConnection() throws SQLException {
        checkDatabaseWrite();
        trackCall(dbWriteCounts, "DB-Write(legacy)");
        return instance.databaseManager.getWriteConnection();
    }

    /**
     * Get a database connection and switch to specific database (backward compatibility - returns WRITE connection)
     * @throws SQLException if pool is unavailable or connection fails
     * @throws IllegalStateException if SharedDB is not loaded
     * @deprecated Use getReadConnection(database) for SELECTs or getWriteConnection(database) for writes
     */
    @Deprecated
    public static Connection getConnection(String database) throws SQLException {
        checkDatabaseWrite();
        trackCall(dbWriteCounts, "DB-Write(legacy:" + database + ")");
        Connection conn = instance.databaseManager.getWriteConnection();
        if (database != null && !database.isEmpty()) {
            conn.setCatalog(database);
        }
        return conn;
    }

    // ==================== REDIS READ (REPLICA) ====================

    private static void checkRedisRead() {
        checkInstance();
        if (instance.redisManager == null) {
            throw new IllegalStateException("SharedDB Redis manager is not initialized.");
        }
    }

    /**
     * Sync read commands - uses local replica
     * Fast (<1ms local), use for normal gameplay reads
     * @throws IllegalStateException if SharedDB or Redis read is unavailable
     */
    public static RedisCommands<String, String> redis() {
        checkRedisRead();
        trackCall(redisReadCounts, "RedisRead");
        return instance.redisManager.sync();
    }

    /**
     * Async read commands - uses local replica
     * Non-blocking, best performance
     * @throws IllegalStateException if SharedDB or Redis read is unavailable
     */
    public static RedisAsyncCommands<String, String> redisAsync() {
        checkRedisRead();
        trackCall(redisReadCounts, "RedisReadAsync");
        return instance.redisManager.async();
    }

    // ==================== REDIS WRITE (PRIMARY) ====================

    private static void checkRedisWrite() {
        checkInstance();
        if (instance.redisManager == null) {
            throw new IllegalStateException("SharedDB Redis manager is not initialized.");
        }
    }

    /**
     * Sync write commands - uses primary
     * Use for: SET, DEL, writes, and consistent reads on player join
     * @throws IllegalStateException if SharedDB or Redis write is unavailable
     */
    public static RedisCommands<String, String> writeRedis() {
        checkRedisWrite();
        trackCall(redisWriteCounts, "RedisWrite");
        return instance.redisManager.writeSync();
    }

    /**
     * Async write commands - uses primary
     * Non-blocking writes
     * @throws IllegalStateException if SharedDB or Redis write is unavailable
     */
    public static RedisAsyncCommands<String, String> writeRedisAsync() {
        checkRedisWrite();
        trackCall(redisWriteCounts, "RedisWriteAsync");
        return instance.redisManager.writeAsync();
    }

    // ==================== PUB/SUB (PRIMARY) ====================

    /**
     * Create pub/sub connection - always uses primary
     * Connection is tracked and closed on shutdown, but caller should close when done.
     * @throws IllegalStateException if SharedDB or Redis write is unavailable
     */
    public static StatefulRedisPubSubConnection<String, String> pubsub() {
        checkRedisWrite();
        trackCall(pubsubCounts, "PubSub");
        return instance.redisManager.connectPubSub();
    }

    /**
     * Close a pub/sub connection and remove from tracking
     */
    public static void closePubSub(StatefulRedisPubSubConnection<String, String> pubsub) {
        if (instance != null && instance.redisManager != null) {
            instance.redisManager.closePubSub(pubsub);
        } else if (pubsub != null && pubsub.isOpen()) {
            pubsub.close();
        }
    }

    // ==================== ADVANCED REDIS ====================

    /**
     * Direct access to Redis read connection for reactive/advanced use
     * @throws IllegalStateException if SharedDB or Redis read is unavailable
     */
    public static StatefulRedisConnection<String, String> getRedisReadConnection() {
        checkRedisRead();
        return instance.redisManager.getReadConnection();
    }

    /**
     * Direct access to Redis write connection for reactive/advanced use
     * @throws IllegalStateException if SharedDB or Redis write is unavailable
     */
    public static StatefulRedisConnection<String, String> getRedisWriteConnection() {
        checkRedisWrite();
        return instance.redisManager.getWriteConnection();
    }

    public static SharedDB getInstance() {
        return instance;
    }

    // Package-private getters for command access
    DatabaseManager getDatabaseManager() {
        return databaseManager;
    }

    RedisManager getRedisManager() {
        return redisManager;
    }

    // ==================== SIMPLE REDIS API ====================
    // These methods hide Lettuce completely - no classloader issues for plugins

    // --- String Operations (Read) ---

    /**
     * Get a value from Redis (uses read replica)
     * @param key the key
     * @return the value, or null if not found
     */
    public static String redisGet(String key) {
        checkRedisRead();
        trackCall(redisReadCounts, "redisGet");
        return instance.redisManager.sync().get(key);
    }

    /**
     * Check if a key exists (uses read replica)
     * @param key the key
     * @return true if exists
     */
    public static boolean redisExists(String key) {
        checkRedisRead();
        trackCall(redisReadCounts, "redisExists");
        return instance.redisManager.sync().exists(key) > 0;
    }

    /**
     * Check if multiple keys exist (uses read replica)
     * @param keys the keys to check
     * @return count of how many keys exist
     */
    public static long redisExists(String... keys) {
        checkRedisRead();
        trackCall(redisReadCounts, "redisExists");
        if (keys == null || keys.length == 0) return 0;
        return instance.redisManager.sync().exists(keys);
    }

    /**
     * Get keys matching a pattern (uses read replica)
     * @param pattern the pattern (e.g., "prefix:*")
     * @return list of matching keys
     */
    public static java.util.List<String> redisKeys(String pattern) {
        checkRedisRead();
        trackCall(redisReadCounts, "redisKeys");
        return instance.redisManager.sync().keys(pattern);
    }

    // --- String Operations (Write) ---

    /**
     * Set a value in Redis (uses primary)
     * @param key the key
     * @param value the value
     */
    public static void redisSet(String key, String value) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisSet");
        instance.redisManager.writeSync().set(key, value);
    }

    /**
     * Set a value with expiry in Redis (uses primary)
     * @param key the key
     * @param seconds expiry in seconds
     * @param value the value
     */
    public static void redisSetex(String key, long seconds, String value) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisSetex");
        instance.redisManager.writeSync().setex(key, seconds, value);
    }

    /**
     * Delete one or more keys (uses primary)
     * @param keys the keys to delete
     * @return number of keys deleted
     */
    public static long redisDel(String... keys) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisDel");
        return instance.redisManager.writeSync().del(keys);
    }

    /**
     * Set expiry on a key (uses primary)
     * @param key the key
     * @param seconds expiry in seconds
     * @return true if expiry was set
     */
    public static boolean redisExpire(String key, long seconds) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisExpire");
        return instance.redisManager.writeSync().expire(key, seconds);
    }

    /**
     * Atomically increment a key by amount (uses primary)
     * @param key the key
     * @param amount the amount to increment by
     * @return the new value after increment
     */
    public static Long redisIncrby(String key, long amount) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisIncrby");
        return instance.redisManager.writeSync().incrby(key, amount);
    }

    /**
     * Atomically decrement a key by amount (uses primary)
     * @param key the key
     * @param amount the amount to decrement by
     * @return the new value after decrement
     */
    public static Long redisDecrby(String key, long amount) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisDecrby");
        return instance.redisManager.writeSync().decrby(key, amount);
    }

    /**
     * Set a value only if the key does not exist (uses primary)
     * @param key the key
     * @param value the value
     * @return true if the key was set (didn't exist), false if key already exists
     */
    public static boolean redisSetnx(String key, String value) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisSetnx");
        return instance.redisManager.writeSync().setnx(key, value);
    }

    // --- Hash Operations (Read) ---

    /**
     * Get a hash field value (uses read replica)
     * @param key the hash key
     * @param field the field name
     * @return the value, or null if not found
     */
    public static String redisHget(String key, String field) {
        checkRedisRead();
        trackCall(redisReadCounts, "redisHget");
        return instance.redisManager.sync().hget(key, field);
    }

    /**
     * Get all fields and values from a hash (uses read replica)
     * @param key the hash key
     * @return map of field->value
     */
    public static java.util.Map<String, String> redisHgetall(String key) {
        checkRedisRead();
        trackCall(redisReadCounts, "redisHgetall");
        return instance.redisManager.sync().hgetall(key);
    }

    // --- Hash Operations (Write) ---

    /**
     * Set a hash field (uses primary)
     * @param key the hash key
     * @param field the field name
     * @param value the value
     * @return true if field is new, false if updated
     */
    public static boolean redisHset(String key, String field, String value) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisHset");
        return instance.redisManager.writeSync().hset(key, field, value);
    }

    /**
     * Set multiple hash fields at once (uses primary)
     * @param key the hash key
     * @param fieldValues map of field->value
     */
    public static void redisHmset(String key, java.util.Map<String, String> fieldValues) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisHmset");
        instance.redisManager.writeSync().hset(key, fieldValues);
    }

    /**
     * Delete hash fields (uses primary)
     * @param key the hash key
     * @param fields the fields to delete
     * @return number of fields deleted
     */
    public static long redisHdel(String key, String... fields) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisHdel");
        return instance.redisManager.writeSync().hdel(key, fields);
    }

    // --- Pub/Sub ---

    /**
     * Publish a message to a channel (uses primary)
     * @param channel the channel
     * @param message the message
     * @return number of subscribers that received the message
     */
    public static long redisPublish(String channel, String message) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisPublish");
        return instance.redisManager.writeSync().publish(channel, message);
    }

    // --- Set Operations (Read) ---

    /**
     * Get all members of a set (uses read replica)
     * @param key the set key
     * @return set of members
     */
    public static java.util.Set<String> redisSmembers(String key) {
        checkRedisRead();
        trackCall(redisReadCounts, "redisSmembers");
        return instance.redisManager.sync().smembers(key);
    }

    // --- Set Operations (Write) ---

    /**
     * Add members to a set (uses primary)
     * @param key the set key
     * @param members the members to add
     * @return number of members added
     */
    public static long redisSadd(String key, String... members) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisSadd");
        return instance.redisManager.writeSync().sadd(key, members);
    }

    /**
     * Remove members from a set (uses primary)
     * @param key the set key
     * @param members the members to remove
     * @return number of members removed
     */
    public static long redisSrem(String key, String... members) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisSrem");
        return instance.redisManager.writeSync().srem(key, members);
    }

    // --- Sorted Set Operations (Read) ---

    /**
     * Get members from a sorted set by score range (uses read replica)
     * @param key the sorted set key
     * @param min minimum score
     * @param max maximum score
     * @return list of members in score range
     */
    public static java.util.List<String> redisZrangeByScore(String key, double min, double max) {
        checkRedisRead();
        trackCall(redisReadCounts, "redisZrangeByScore");
        return instance.redisManager.sync().zrangebyscore(key,
            io.lettuce.core.Range.create(min, max));
    }

    // --- Sorted Set Operations (Write) ---

    /**
     * Add a member to a sorted set (uses primary)
     * @param key the sorted set key
     * @param score the score
     * @param member the member
     * @return number of members added
     */
    public static long redisZadd(String key, double score, String member) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisZadd");
        return instance.redisManager.writeSync().zadd(key, score, member);
    }

    /**
     * Remove members from a sorted set by score range (uses primary)
     * @param key the sorted set key
     * @param min minimum score
     * @param max maximum score
     * @return number of members removed
     */
    public static long redisZremrangeByScore(String key, double min, double max) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisZremrangeByScore");
        return instance.redisManager.writeSync().zremrangebyscore(key,
            io.lettuce.core.Range.create(min, max));
    }

    // --- Utility ---

    /**
     * Ping Redis to test connection (uses read replica)
     * @return "PONG" if connected
     */
    public static String redisPing() {
        checkRedisRead();
        trackCall(redisReadCounts, "redisPing");
        return instance.redisManager.sync().ping();
    }

    // ==================== BINARY REDIS API ====================
    // For plugins that need to store binary data (e.g., HuskSync with Snappy compression)

    /**
     * Get binary data from Redis (uses read replica)
     * @param key the key as bytes
     * @return the value as bytes, or null if not found
     */
    public static byte[] redisGetBytes(byte[] key) {
        checkRedisRead();
        trackCall(redisReadCounts, "redisGetBytes");
        return instance.redisManager.binarySync().get(key);
    }

    /**
     * Get binary data from Redis using string key (uses read replica)
     * @param key the key as string
     * @return the value as bytes, or null if not found
     */
    public static byte[] redisGetBytes(String key) {
        return redisGetBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * Set binary data in Redis (uses primary)
     * @param key the key as bytes
     * @param value the value as bytes
     */
    public static void redisSetBytes(byte[] key, byte[] value) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisSetBytes");
        instance.redisManager.binaryWriteSync().set(key, value);
    }

    /**
     * Set binary data in Redis using string key (uses primary)
     * @param key the key as string
     * @param value the value as bytes
     */
    public static void redisSetBytes(String key, byte[] value) {
        redisSetBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8), value);
    }

    /**
     * Set binary data with expiry in Redis (uses primary)
     * @param key the key as bytes
     * @param seconds expiry in seconds
     * @param value the value as bytes
     */
    public static void redisSetexBytes(byte[] key, long seconds, byte[] value) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisSetexBytes");
        instance.redisManager.binaryWriteSync().setex(key, seconds, value);
    }

    /**
     * Set binary data with expiry in Redis using string key (uses primary)
     * @param key the key as string
     * @param seconds expiry in seconds
     * @param value the value as bytes
     */
    public static void redisSetexBytes(String key, long seconds, byte[] value) {
        redisSetexBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8), seconds, value);
    }

    /**
     * Delete binary keys (uses primary)
     * @param keys the keys to delete as bytes
     * @return number of keys deleted
     */
    public static long redisDelBytes(byte[]... keys) {
        checkRedisWrite();
        trackCall(redisWriteCounts, "redisDelBytes");
        return instance.redisManager.binaryWriteSync().del(keys);
    }

    /**
     * Delete binary key using string key (uses primary)
     * @param key the key as string
     * @return number of keys deleted (0 or 1)
     */
    public static long redisDelBytes(String key) {
        return redisDelBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
