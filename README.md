# ArmyBot (Paper 1.21.11)

A starter Paper plugin project using Citizens player NPCs.

## Requirements
- Minecraft Paper 1.21.11
- Java 21
- Citizens plugin installed on the server

## Build
Run `mvn clean package`. The plugin jar will be at:
`target/ArmyBot-1.0.0.jar`

## Install
1. Install Citizens on the server.
2. Put `ArmyBot-1.0.0.jar` in `plugins/`.
3. Start the server once.
4. Edit `plugins/ArmyBot/config.yml`.
5. Restart the server.

## Null appearance
Citizens player NPCs need a Minecraft skin source. Set `null-skin-player` to the username of a Minecraft account that has the solid-black Null skin you want. The random NPC names are separate from the skin source. The plugin cannot invent a signed Mojang skin texture by itself.

## Commands
- `/armybot create <name>` — saves your current inventory, armour and offhand
- `/armybot spawn <name> <amount>` — spawns that many NPC soldiers
- `/armybot formation line|squad|square`
- `/armybot follow`
- `/armybot attack <player>`
- `/armybot protect <player>`
- `/armybot stop`
- `/armybot dismiss`

All commands require `armybot.admin` (operators receive it by default).

## Important limitations in this first build
- Army templates and spawned NPCs are kept in memory; they reset when the server restarts.
- `/protect` currently creates a moving guard ring. Automatic hostile-player detection and combat response are not implemented yet.
- `/attack` navigates NPCs toward the selected player; Citizens controls NPC movement. It does not yet implement full custom PvP combat logic.
- Very large NPC counts can cause heavy server lag. Start with 5–10 and increase gradually.
- `max-army-size` defaults to 100 for safety/performance. Change it in config only after testing.
