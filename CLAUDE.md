If User has to ask you to read CLAUDE.md, you failed. Your number one step with any new chat, cleared chat, or compacted chat, should be to read and follow explicit instructions.

## BEFORE ANY ACTION - MANDATORY CHECKLIST

STOP. Before writing code, building, or deploying, answer these out loud:

[ ] Did I read this CLAUDE.md completely?
[ ] Is this a DATABASE/REDIS/HTTP call? → MUST be ASYNC
[ ] Is this BUKKIT ENTITY MANIPULATION (effects, teleport, show/hide)? → MUST be SYNC (main thread via runTask)
[ ] Did the user warn me about something? → STOP. Repeat it back. Confirm understanding.
[ ] Am I saying "test" or "try"? → NO. Be CERTAIN or ask first.

BUILD: mvn clean package
DEPLOY: cp to Plugin_Deploy/SharedDB.jar

This is PRODUCTION. Paying members. Every restart is DOWNTIME.

# SharedDB Development Rules

## ASYNC-FIRST - MANDATORY

**NOTIFY THE USER IMMEDIATELY if you see ANY blocking database/Redis call.**

SharedDB provides connection pools - but callers must still use async patterns.

### Every database operation MUST be async:
```java
// CORRECT
CompletableFuture<Result> queryAsync(String sql);
void executeAsync(String sql);  // fire-and-forget

// WRONG
Result query(String sql);
```

### Red flags - STOP and notify immediately:
- Sync methods that callers might use on main thread
- Missing async variants of public API methods

### Sync vs Async - what actually blocks:
- **BLOCKS (never sync):** Network I/O (Redis, MySQL), Disk I/O
- **Does NOT block (OK sync):** RAM reads, object cloning, serialization

## USE COMMON SENSE - THREADING RULES

**These servers are TRANSATLANTIC. Database/Redis calls can block for SECONDS and crash the server.**

| Operation | Where to run | Why |
|-----------|--------------|-----|
| Database/Redis/HTTP | ASYNC only | Network I/O - transatlantic latency |
| Bukkit entity manipulation | MAIN THREAD only | Bukkit API requirement |
| RAM reads (inventory, location) | Either (prefer sync) | Microseconds, no blocking |

**If calling Bukkit API from async context, WRAP IN runTask():**
```java
// From async thread - WRONG
player.addPotionEffect(effect);  // CRASHES

// From async thread - CORRECT
Bukkit.getScheduler().runTask(plugin, () -> {
    player.addPotionEffect(effect);
});
```

### Build
```
mvn clean package
```
Copy jar to `Plugin_Deploy/SharedDB.jar`
