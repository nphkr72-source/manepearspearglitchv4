# Ghost Spear (Fabric, Minecraft 1.21.11, Java 21)

- /ghostspear (operators): gives a diamond spear named "Ghost Spear". Enchant it with Lunge III
  (for example hold it and run /enchant @s minecraft:lunge 3).
- Lunge once: a frozen mannequin copy of you is left where you lunged and you turn invisible (ghost mode).
  The server keeps your body at that spot (your movement is ignored), so mobs, bots, commands and other mods
  only see the frozen body. You can walk around freely, but only as far as the chunks around your body.
  Nothing about you is visible to anyone else: the server stops sending your player to other clients at all
  (no body, no armor, no held item). You see yourself normally. Others only see the frozen clone.
- Lunge again: the server catches up to where you really are, the clone is removed, ghost mode ends.
- Hit something with the spear charge attack (hold right-click and run into it): ghost mode ends, you snap to
  your real position and the target takes 200 + 20 per block you were away from your body.
- data/minecraft/enchantment/lunge.json is vanilla Lunge plus one extra effect that runs data/ghostspear/function/lunge_hook.
  Other mods that also replace lunge.json will conflict with this one.

Build: push to GitHub; the workflow builds the jar (Actions tab -> Artifacts).
