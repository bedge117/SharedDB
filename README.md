# SharedDB

Centralized database and Redis connection pooling for Minecraft plugins.

## Purpose

SharedDB provides a single connection pool for database (MariaDB/MySQL) and Redis that multiple plugins can share, reducing resource usage and simplifying configuration.

## Features

- **Database pooling** via HikariCP
- **Redis connections** via Lettuce with read/write split support
- **Simple static API** - plugins call `SharedDB.redisGet()`, `SharedDB.getConnection()` etc.
- **Debug logging** - track which plugins are calling SharedDB
- **Health monitoring** - `/shareddb status`, `/shareddb test`

## Configuration

```yaml
# config.yml
database:
  host: localhost
  port: 3306
  username: minecraft
  password: "password"
  parameters: "?autoReconnect=true&useSSL=false"
  pool:
    maximum-size: 20
    minimum-idle: 5
    connection-timeout: 10000
    max-lifetime: 1800000
    keepalive-time: 30000

redis:
  read:
    host: localhost
    port: 6379
    password: ""
    database: 0
  write:
    host: localhost
    port: 6379
    password: ""
    database: 0
  timeout: 10000
```

## Simple API

SharedDB exposes static methods that hide the underlying Lettuce/JDBC complexity. Plugins use reflection to call these methods to avoid classloader conflicts.

### Database

```java
// Get a connection (caller must close it)
Connection conn = SharedDB.getConnection();
Connection conn = SharedDB.getConnection("database_name");

// Check availability
boolean available = SharedDB.isDatabaseAvailable();
```

### Redis - String Operations

```java
String value = SharedDB.redisGet(key);
SharedDB.redisSet(key, value);
SharedDB.redisSetex(key, seconds, value);
long deleted = SharedDB.redisDel(key1, key2, ...);
boolean exists = SharedDB.redisExists(key);
List<String> keys = SharedDB.redisKeys(pattern);
SharedDB.redisExpire(key, seconds);
```

### Redis - Hash Operations

```java
String value = SharedDB.redisHget(key, field);
boolean isNew = SharedDB.redisHset(key, field, value);
Map<String, String> all = SharedDB.redisHgetall(key);
SharedDB.redisHmset(key, map);
long deleted = SharedDB.redisHdel(key, field1, field2, ...);
```

### Redis - Set Operations

```java
long added = SharedDB.redisSadd(key, member1, member2, ...);
long removed = SharedDB.redisSrem(key, member1, member2, ...);
Set<String> members = SharedDB.redisSmembers(key);
```

### Redis - Sorted Set Operations

```java
long added = SharedDB.redisZadd(key, score, member);
List<String> range = SharedDB.redisZrangeByScore(key, minScore, maxScore);
long removed = SharedDB.redisZremrangeByScore(key, minScore, maxScore);
```

### Redis - Pub/Sub

```java
long receivers = SharedDB.redisPublish(channel, message);
String pong = SharedDB.redisPing();
```

### Redis - Direct Access (for pub/sub listeners)

```java
// For advanced use cases like setting up pub/sub listeners
RedisCommands<String, String> sync = SharedDB.redis();      // read
RedisCommands<String, String> writeSync = SharedDB.writeRedis();  // write
StatefulRedisPubSubConnection pubsub = SharedDB.pubsub();   // pub/sub
```

## Plugin Integration Pattern

Plugins should use reflection to call SharedDB methods to avoid classloader conflicts:

```java
// In your plugin's RedisManager or DatabaseManager
private boolean useSharedDB = false;
private Class<?> sharedDBClass;

private boolean initSharedDB() {
    try {
        Plugin sharedDBPlugin = Bukkit.getPluginManager().getPlugin("SharedDB");
        if (sharedDBPlugin == null || !sharedDBPlugin.isEnabled()) {
            return false;
        }
        sharedDBClass = Class.forName("com.c3smp.shareddb.SharedDB", true,
            sharedDBPlugin.getClass().getClassLoader());

        // Test connection
        String pong = (String) sharedDBClass.getMethod("redisPing").invoke(null);
        getLogger().info("SharedDB Redis connected: " + pong);
        useSharedDB = true;
        return true;
    } catch (Exception e) {
        getLogger().warning("Failed to initialize SharedDB: " + e.getMessage());
        return false;
    }
}

// Helper methods
private String sharedDBGet(String key) {
    try {
        return (String) sharedDBClass.getMethod("redisGet", String.class).invoke(null, key);
    } catch (Exception e) {
        return null;
    }
}

private void sharedDBSetex(String key, long seconds, String value) {
    try {
        sharedDBClass.getMethod("redisSetex", String.class, long.class, String.class)
            .invoke(null, key, seconds, value);
    } catch (Exception e) {
        getLogger().warning("SharedDB redisSetex failed: " + e.getMessage());
    }
}
```

## Commands

| Command | Permission | Description |
|---------|------------|-------------|
| `/shareddb status` | `shareddb.admin` | Show connection status |
| `/shareddb test db` | `shareddb.admin` | Test database connection |
| `/shareddb test redis` | `shareddb.admin` | Test Redis connections |
| `/shareddb test all` | `shareddb.admin` | Test all connections |
| `/shareddb debug on/off` | `shareddb.admin` | Toggle debug logging |
| `/shareddb stats` | `shareddb.admin` | Show which plugins are using SharedDB |
| `/shareddb clearstats` | `shareddb.admin` | Clear usage statistics |

## Technical Notes

### MariaDB Driver Version

SharedDB uses **MariaDB JDBC 2.7.12** (not 3.x) for compatibility with libraries that use `PreparedStatement.setObject()` with Long and Date types. MariaDB 3.x is stricter about these type conversions.

### Why Reflection?

Each Bukkit plugin has its own classloader. When plugins shade libraries (like Lettuce), their shaded classes are incompatible with SharedDB's shaded classes even though they're functionally identical. Using reflection with SharedDB's classloader avoids `ClassCastException` errors.

### Pub/Sub Listeners

For pub/sub subscriptions, plugins need to use SharedDB's shaded Lettuce classes directly. Use `SharedDB.pubsub()` and create listeners using dynamic proxies or reflection.

## Build

```bash
mvn clean package
```

Output: `target/SharedDB-1.0.0.jar`
