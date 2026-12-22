package com.example.gate;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import java.util.*;

public class GatePlugin extends JavaPlugin implements Listener {
    private static final int MAX_BLOCKS = 500;
    private final Map<UUID, Location[]> selections = new HashMap<>();
    private final Set<String> moving = new HashSet<>();

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        // Finish any half-moved gates before shutdown
        for (String name : moving) {
            boolean open = getConfig().getBoolean("gates." + name + ".open");
            for (List<Block> layer : layers(name)) apply(name, layer, open);
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) { sender.sendMessage("Players only."); return true; }
        if (args.length == 0) return false;
        String action = args[0].toLowerCase(Locale.ROOT);

        if (action.equals("pos1") || action.equals("pos2")) {
            Block b = p.getTargetBlockExact(6);
            if (b == null) { p.sendMessage("Look at a block first."); return true; }
            selections.computeIfAbsent(p.getUniqueId(), k -> new Location[2])
                    [action.equals("pos1") ? 0 : 1] = b.getLocation();
            p.sendMessage(action + " set.");
            return true;
        }

        if (args.length < 2) return false;
        String name = args[1].toLowerCase(Locale.ROOT);
        if (!name.matches("[a-z0-9_-]+")) { p.sendMessage("Use letters, numbers, _ or - only."); return true; }
        if (moving.contains(name)) { p.sendMessage("That gate is moving."); return true; }
        boolean exists = getConfig().contains("gates." + name);

        if (action.equals("create")) {
            if (exists) p.sendMessage("Gate already exists. Delete it first.");
            else create(p, name);
            return true;
        }
        if (!exists) { p.sendMessage("No gate called " + name + "."); return true; }

        switch (action) {
            case "open" -> move(name, true);
            case "close" -> move(name, false);
            case "toggle" -> toggle(name);
            case "link" -> {
                Block b = p.getTargetBlockExact(6);
                if (b == null || !isSwitch(b)) { p.sendMessage("Look at a lever or button."); return true; }
                getConfig().set("links." + key(b), name);
                saveConfig();
                p.sendMessage("Linked to " + name + ".");
            }
            case "delete" -> {
                if (getConfig().getBoolean("gates." + name + ".open")) {
                    p.sendMessage("Close the gate before deleting it.");
                    return true;
                }
                getConfig().set("gates." + name, null);
                var links = getConfig().getConfigurationSection("links");
                if (links != null) for (String k : links.getKeys(false))
                    if (name.equals(links.getString(k))) links.set(k, null);
                saveConfig();
                p.sendMessage("Deleted " + name + ".");
            }
            default -> { return false; }
        }
        return true;
    }

    private void create(Player p, String name) {
        Location[] s = selections.get(p.getUniqueId());
        if (s == null || s[0] == null || s[1] == null || s[0].getWorld() != s[1].getWorld()) {
            p.sendMessage("Set pos1 and pos2 in the same world first.");
            return;
        }
        int x1 = Math.min(s[0].getBlockX(), s[1].getBlockX()), x2 = Math.max(s[0].getBlockX(), s[1].getBlockX());
        int y1 = Math.min(s[0].getBlockY(), s[1].getBlockY()), y2 = Math.max(s[0].getBlockY(), s[1].getBlockY());
        int z1 = Math.min(s[0].getBlockZ(), s[1].getBlockZ()), z2 = Math.max(s[0].getBlockZ(), s[1].getBlockZ());
        if ((long) (x2 - x1 + 1) * (y2 - y1 + 1) * (z2 - z1 + 1) > MAX_BLOCKS) {
            p.sendMessage("Too big (max " + MAX_BLOCKS + " blocks).");
            return;
        }
        List<String> blocks = new ArrayList<>();
        for (int y = y1; y <= y2; y++)
            for (int x = x1; x <= x2; x++)
                for (int z = z1; z <= z2; z++) {
                    Block b = s[0].getWorld().getBlockAt(x, y, z);
                    if (b.getType().isAir()) continue;
                    if (b.getState() instanceof TileState) {
                        p.sendMessage("Remove chests, signs etc. from the selection.");
                        return;
                    }
                    blocks.add(x + ";" + y + ";" + z + ";" + b.getBlockData().getAsString());
                }
        getConfig().set("gates." + name + ".world", s[0].getWorld().getName());
        getConfig().set("gates." + name + ".blocks", blocks);
        getConfig().set("gates." + name + ".open", false);
        saveConfig();
        p.sendMessage("Gate " + name + " created with " + blocks.size() + " blocks.");
    }

    private void toggle(String name) {
        move(name, !getConfig().getBoolean("gates." + name + ".open"));
    }

    // Blocks grouped by height, lowest first
    private List<List<Block>> layers(String name) {
        World w = Bukkit.getWorld(getConfig().getString("gates." + name + ".world", ""));
        if (w == null) return List.of();
        TreeMap<Integer, List<Block>> map = new TreeMap<>();
        for (String line : getConfig().getStringList("gates." + name + ".blocks")) {
            String[] a = line.split(";", 4);
            Block b = w.getBlockAt(Integer.parseInt(a[0]), Integer.parseInt(a[1]), Integer.parseInt(a[2]));
            map.computeIfAbsent(b.getY(), k -> new ArrayList<>()).add(b);
        }
        return new ArrayList<>(map.values());
    }

    private void apply(String name, List<Block> layer, boolean open) {
        Map<String, String> saved = new HashMap<>();
        for (String line : getConfig().getStringList("gates." + name + ".blocks")) {
            String[] a = line.split(";", 4);
            saved.put(a[0] + ";" + a[1] + ";" + a[2], a[3]);
        }
        for (Block b : layer) {
            var data = Bukkit.createBlockData(saved.get(b.getX() + ";" + b.getY() + ";" + b.getZ()));
            // Never delete or overwrite something a player changed
            if (open && b.getType() == data.getMaterial()) b.setType(Material.AIR, false);
            else if (!open && b.isReplaceable()) b.setBlockData(data, false);
        }
    }

    private void move(String name, boolean open) {
        if (moving.contains(name) || getConfig().getBoolean("gates." + name + ".open") == open) return;
        List<List<Block>> layers = layers(name);
        if (layers.isEmpty()) return;
        if (!open) Collections.reverse(layers); // close from the top down
        moving.add(name);
        getConfig().set("gates." + name + ".open", open);
        saveConfig();
        new BukkitRunnable() {
            int i = 0;
            @Override
            public void run() {
                List<Block> layer = layers.get(i++);
                apply(name, layer, open);
                Block b = layer.get(0);
                b.getWorld().playSound(b.getLocation(), Sound.BLOCK_PISTON_EXTEND, 1f, 0.6f);
                if (i >= layers.size()) { moving.remove(name); cancel(); }
            }
        }.runTaskTimer(this, 0L, 6L);
    }

    private boolean isSwitch(Block b) {
        return b.getType() == Material.LEVER || Tag.BUTTONS.isTagged(b.getType());
    }

    private String key(Block b) {
        return b.getWorld().getName() + "," + b.getX() + "," + b.getY() + "," + b.getZ();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClick(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND
                || b == null || !isSwitch(b) || e.useInteractedBlock() == Event.Result.DENY) return;
        String name = getConfig().getString("links." + key(b));
        if (name != null && getConfig().contains("gates." + name)) toggle(name);
    }
}
