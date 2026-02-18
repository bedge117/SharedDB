package com.c3smp.shareddb;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class SharedDBCommand implements CommandExecutor, TabCompleter {

    private final SharedDB plugin;

    public SharedDBCommand(SharedDB plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("shareddb.admin")) {
            sender.sendMessage("§cYou don't have permission to use this command.");
            return true;
        }

        if (args.length == 0) {
            showHelp(sender);
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "status":
                showStatus(sender);
                break;
            case "test":
                if (args.length < 2) {
                    sender.sendMessage("§eUsage: /shareddb test <db|redis|all>");
                } else {
                    runTest(sender, args[1].toLowerCase());
                }
                break;
            case "debug":
                if (args.length < 2) {
                    sender.sendMessage("§eDebug logging is currently: " + (SharedDB.isDebugLogging() ? "§aENABLED" : "§cDISABLED"));
                    sender.sendMessage("§eUsage: /shareddb debug <on|off>");
                } else {
                    boolean enable = args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("true");
                    SharedDB.setDebugLogging(enable);
                    sender.sendMessage("§eDebug logging " + (enable ? "§aENABLED" : "§cDISABLED"));
                    if (enable) {
                        sender.sendMessage("§7All SharedDB calls will now be logged with caller info.");
                    }
                }
                break;
            case "stats":
                showUsageStats(sender);
                break;
            case "clearstats":
                SharedDB.clearUsageStats();
                sender.sendMessage("§eUsage stats cleared.");
                break;
            case "help":
            default:
                showHelp(sender);
                break;
        }

        return true;
    }

    private void showHelp(CommandSender sender) {
        sender.sendMessage("§6=== SharedDB Commands ===");
        sender.sendMessage("§e/shareddb status §7- Show connection status");
        sender.sendMessage("§e/shareddb test db §7- Test database connection");
        sender.sendMessage("§e/shareddb test redis §7- Test Redis connections");
        sender.sendMessage("§e/shareddb test all §7- Test all connections");
        sender.sendMessage("§e/shareddb debug <on|off> §7- Toggle debug logging");
        sender.sendMessage("§e/shareddb stats §7- Show which plugins are using SharedDB");
        sender.sendMessage("§e/shareddb clearstats §7- Clear usage statistics");
    }

    private void showUsageStats(CommandSender sender) {
        String stats = SharedDB.getUsageStats();
        for (String line : stats.split("\n")) {
            sender.sendMessage("§7" + line);
        }
    }

    private void showStatus(CommandSender sender) {
        sender.sendMessage("§6=== SharedDB Status ===");

        // Database read status
        if (SharedDB.isDatabaseReadAvailable()) {
            sender.sendMessage("§aDatabase Read: §2CONNECTED");
        } else {
            sender.sendMessage("§cDatabase Read: §4UNAVAILABLE");
            if (plugin.getDatabaseManager() != null && plugin.getDatabaseManager().getLastReadError() != null) {
                sender.sendMessage("§7  Error: " + plugin.getDatabaseManager().getLastReadError());
            }
        }

        // Database write status
        if (SharedDB.isDatabaseWriteAvailable()) {
            sender.sendMessage("§aDatabase Write: §2CONNECTED");
        } else {
            sender.sendMessage("§cDatabase Write: §4UNAVAILABLE");
            if (plugin.getDatabaseManager() != null && plugin.getDatabaseManager().getLastWriteError() != null) {
                sender.sendMessage("§7  Error: " + plugin.getDatabaseManager().getLastWriteError());
            }
        }

        // Database pool stats
        if (plugin.getDatabaseManager() != null) {
            sender.sendMessage("§7  " + plugin.getDatabaseManager().getStats());
        }

        // Redis read status
        if (SharedDB.isRedisReadAvailable()) {
            sender.sendMessage("§aRedis Read: §2CONNECTED");
        } else {
            sender.sendMessage("§cRedis Read: §4UNAVAILABLE");
            if (plugin.getRedisManager() != null && plugin.getRedisManager().getReadError() != null) {
                sender.sendMessage("§7  Error: " + plugin.getRedisManager().getReadError());
            }
        }

        // Redis write status
        if (SharedDB.isRedisWriteAvailable()) {
            sender.sendMessage("§aRedis Write: §2CONNECTED");
        } else {
            sender.sendMessage("§cRedis Write: §4UNAVAILABLE");
            if (plugin.getRedisManager() != null && plugin.getRedisManager().getWriteError() != null) {
                sender.sendMessage("§7  Error: " + plugin.getRedisManager().getWriteError());
            }
        }

        // Redis stats
        if (plugin.getRedisManager() != null) {
            sender.sendMessage("§7  " + plugin.getRedisManager().getStats());
        }
    }

    private void runTest(CommandSender sender, String target) {
        boolean testDb = target.equals("db") || target.equals("all");
        boolean testRedis = target.equals("redis") || target.equals("all");

        if (!testDb && !testRedis) {
            sender.sendMessage("§eUsage: /shareddb test <db|redis|all>");
            return;
        }

        sender.sendMessage("§6=== Running Tests ===");

        if (testDb) {
            testDatabase(sender);
        }

        if (testRedis) {
            testRedis(sender);
        }

        sender.sendMessage("§6=== Tests Complete ===");
    }

    private void testDatabase(CommandSender sender) {
        sender.sendMessage("§eTesting database...");

        // Test READ connection (replica)
        if (SharedDB.isDatabaseReadAvailable()) {
            long start = System.currentTimeMillis();
            try (Connection conn = SharedDB.getReadConnection()) {
                boolean valid = conn.isValid(5);
                long elapsed = System.currentTimeMillis() - start;

                if (valid) {
                    sender.sendMessage("§a  Database READ connection: §2OK §7(" + elapsed + "ms)");

                    start = System.currentTimeMillis();
                    try (var stmt = conn.createStatement();
                         var rs = stmt.executeQuery("SELECT 1")) {
                        if (rs.next()) {
                            elapsed = System.currentTimeMillis() - start;
                            sender.sendMessage("§a  READ query test (SELECT 1): §2OK §7(" + elapsed + "ms)");
                        }
                    }
                } else {
                    sender.sendMessage("§c  Database READ connection: §4INVALID");
                }
            } catch (Exception e) {
                long elapsed = System.currentTimeMillis() - start;
                sender.sendMessage("§c  Database READ test failed: §4" + e.getMessage() + " §7(" + elapsed + "ms)");
            }
        } else {
            sender.sendMessage("§c  Database READ pool not available");
        }

        // Test WRITE connection (primary)
        if (SharedDB.isDatabaseWriteAvailable()) {
            long start = System.currentTimeMillis();
            try (Connection conn = SharedDB.getWriteConnection()) {
                boolean valid = conn.isValid(5);
                long elapsed = System.currentTimeMillis() - start;

                if (valid) {
                    sender.sendMessage("§a  Database WRITE connection: §2OK §7(" + elapsed + "ms)");

                    start = System.currentTimeMillis();
                    try (var stmt = conn.createStatement();
                         var rs = stmt.executeQuery("SELECT 1")) {
                        if (rs.next()) {
                            elapsed = System.currentTimeMillis() - start;
                            sender.sendMessage("§a  WRITE query test (SELECT 1): §2OK §7(" + elapsed + "ms)");
                        }
                    }
                } else {
                    sender.sendMessage("§c  Database WRITE connection: §4INVALID");
                }
            } catch (Exception e) {
                long elapsed = System.currentTimeMillis() - start;
                sender.sendMessage("§c  Database WRITE test failed: §4" + e.getMessage() + " §7(" + elapsed + "ms)");
            }
        } else {
            sender.sendMessage("§c  Database WRITE pool not available");
        }
    }

    private void testRedis(CommandSender sender) {
        sender.sendMessage("§eTesting Redis...");

        // Test read connection
        if (SharedDB.isRedisReadAvailable()) {
            long start = System.currentTimeMillis();
            try {
                String pong = SharedDB.redis().ping();
                long elapsed = System.currentTimeMillis() - start;
                sender.sendMessage("§a  Redis read (PING): §2" + pong + " §7(" + elapsed + "ms)");

                // Test a read operation
                start = System.currentTimeMillis();
                String testKey = "shareddb:test:" + System.currentTimeMillis();
                SharedDB.writeRedis().set(testKey, "test");
                String value = SharedDB.redis().get(testKey);
                SharedDB.writeRedis().del(testKey);
                elapsed = System.currentTimeMillis() - start;

                if ("test".equals(value)) {
                    sender.sendMessage("§a  Redis read/write cycle: §2OK §7(" + elapsed + "ms)");
                } else {
                    sender.sendMessage("§c  Redis read/write cycle: §4VALUE MISMATCH");
                }
            } catch (Exception e) {
                sender.sendMessage("§c  Redis read test failed: §4" + e.getMessage());
            }
        } else {
            sender.sendMessage("§c  Redis read: §4UNAVAILABLE");
        }

        // Test write connection
        if (SharedDB.isRedisWriteAvailable()) {
            long start = System.currentTimeMillis();
            try {
                String pong = SharedDB.writeRedis().ping();
                long elapsed = System.currentTimeMillis() - start;
                sender.sendMessage("§a  Redis write (PING): §2" + pong + " §7(" + elapsed + "ms)");
            } catch (Exception e) {
                sender.sendMessage("§c  Redis write test failed: §4" + e.getMessage());
            }
        } else {
            sender.sendMessage("§c  Redis write: §4UNAVAILABLE");
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("shareddb.admin")) {
            return new ArrayList<>();
        }

        if (args.length == 1) {
            return filterStartsWith(Arrays.asList("status", "test", "debug", "stats", "clearstats", "help"), args[0]);
        }

        if (args.length == 2 && args[0].equalsIgnoreCase("test")) {
            return filterStartsWith(Arrays.asList("db", "redis", "all"), args[1]);
        }

        if (args.length == 2 && args[0].equalsIgnoreCase("debug")) {
            return filterStartsWith(Arrays.asList("on", "off"), args[1]);
        }

        return new ArrayList<>();
    }

    private List<String> filterStartsWith(List<String> options, String prefix) {
        List<String> result = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase().startsWith(prefix.toLowerCase())) {
                result.add(option);
            }
        }
        return result;
    }
}
